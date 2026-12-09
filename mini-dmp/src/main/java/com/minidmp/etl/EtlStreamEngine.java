package com.minidmp.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.cluster.ClusterMonitorService;
import com.minidmp.cluster.TokenBucketRateLimiter;
import com.minidmp.config.DuckDbConfig;
import com.minidmp.datasource.DatasourceService;
import com.minidmp.datasource.model.DatasourceConfig;
import org.duckdb.DuckDBAppender;
import org.duckdb.DuckDBConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Kettle + DataX + SeaTunnel 融合流式 ETL 执行引擎：
 * - 无状态算子恒定批次内存流转（支持 10 亿级），有状态算子内置 OOM 护栏（50 万 Key 熔断提示下推）
 * - 支持 True / False 双路条件分流与红色 Error Hop 脏数据隔离
 * - 支持 DataX 风格 errorLimit 脏数据熔断 + 令牌桶限速 + SeaTunnel 风格表输出自动补列 + 原生方言 UPSERT
 */
@Service
public class EtlStreamEngine {

    private static final Logger log = LoggerFactory.getLogger(EtlStreamEngine.class);
    private static final int MAX_STATE_KEYS = 500_000;
    private static final int MAX_LOOKUP_ROWS = 200_000;
    private static final int MAX_ERROR_SAMPLES = 50;
    private volatile Path exportSandboxDir = Path.of("./data/exports").toAbsolutePath().normalize();

    private final DatasourceService datasourceService;
    private final DuckDbConfig duckDbConfig;
    private final ClusterMonitorService clusterMonitorService;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public EtlStreamEngine(DatasourceService datasourceService,
                           DuckDbConfig duckDbConfig,
                           ClusterMonitorService clusterMonitorService,
                           ObjectMapper objectMapper) {
        this.datasourceService = datasourceService;
        this.duckDbConfig = duckDbConfig;
        this.clusterMonitorService = clusterMonitorService;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Value("${mini-dmp.etl.export-dir:./data/exports}")
    public void setExportSandboxDir(String dir) {
        if (dir != null && !dir.isBlank()) {
            this.exportSandboxDir = Path.of(dir).toAbsolutePath().normalize();
        }
    }

    /**
     * 限制文件输出路径在受控导出目录（exportSandboxDir）或系统临时目录（/tmp / java.io.tmpdir）内，拦截路径穿越。
     */
    public Path resolveSafeExportPath(String rawPath) {
        Path base = this.exportSandboxDir.toAbsolutePath().normalize();
        Path tmpA = Path.of("/tmp").toAbsolutePath().normalize();
        Path tmpB = Path.of(System.getProperty("java.io.tmpdir", "/tmp")).toAbsolutePath().normalize();
        Path candidate = Path.of(rawPath);
        Path resolved = candidate.isAbsolute() ? candidate.toAbsolutePath().normalize() : base.resolve(candidate).normalize();
        if (!resolved.startsWith(base) && !resolved.startsWith(tmpA) && !resolved.startsWith(tmpB)) {
            throw new SecurityException("文件输出路径越权，仅允许写入导出沙箱目录: " + base);
        }
        return resolved;
    }

    public record ExecutionOutcome(
            String status,
            long totalReadRows,
            long totalWrittenRows,
            long totalErrorRows,
            long durationMs,
            String message,
            List<EtlModels.StepMetrics> stepMetrics,
            List<Map<String, Object>> errorSamples,
            String engineUsed,
            String compiledSql
    ) {}

    private static class MutableMetrics {
        final String stepId;
        final String stepName;
        final String stepType;
        final AtomicLong readRows = new AtomicLong(0);
        final AtomicLong writtenRows = new AtomicLong(0);
        final AtomicLong rejectedRows = new AtomicLong(0);
        final AtomicLong errorRows = new AtomicLong(0);
        volatile String status = "READY";
        volatile String message = "";

        MutableMetrics(String id, String name, String type) {
            this.stepId = id;
            this.stepName = name;
            this.stepType = type;
        }

        EtlModels.StepMetrics snapshot(long elapsedMs) {
            long rps = (writtenRows.get() * 1000L) / Math.max(1L, elapsedMs);
            return new EtlModels.StepMetrics(
                    stepId, stepName, stepType,
                    readRows.get(), writtenRows.get(), rejectedRows.get(), errorRows.get(),
                    rps, status, message);
        }
    }

    @SuppressWarnings("unchecked")
    public EtlModels.PreviewResult previewStep(Map<String, Object> graph, String targetStepId, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) graph.getOrDefault("nodes", List.of());
        List<Map<String, Object>> edges = (List<Map<String, Object>>) graph.getOrDefault("edges", List.of());

        Map<String, Map<String, Object>> nodeMap = new LinkedHashMap<>();
        for (Map<String, Object> n : nodes) nodeMap.put(str(n.get("id")), n);
        if (!nodeMap.containsKey(targetStepId)) {
            throw new IllegalArgumentException("未找到预览目标节点: " + targetStepId);
        }

        // 仅保留目标节点的上游子图（含自身）
        Set<String> needed = new HashSet<>();
        collectAncestors(targetStepId, edges, needed);

        List<String> topo = topoSort(nodes, edges).stream().filter(needed::contains).toList();
        Map<String, List<Map<String, Object>>> outEdgesMap = buildOutEdges(edges);
        Map<String, List<Map<String, Object>>> buffers = new HashMap<>();
        Map<String, MutableMetrics> metrics = new LinkedHashMap<>();
        for (String id : topo) {
            Map<String, Object> n = nodeMap.get(id);
            metrics.put(id, new MutableMetrics(id, str(n.get("title")), str(n.get("type")).toUpperCase()));
            buffers.put(id, new ArrayList<>());
        }

        Map<String, Map<String, Map<String, Object>>> lookupCaches = new HashMap<>();
        List<Map<String, Object>> previewOut = new ArrayList<>();
        for (String id : topo) {
            Map<String, Object> node = nodeMap.get(id);
            String type = str(node.get("type")).toUpperCase();
            Map<String, Object> cfg = (Map<String, Object>) node.getOrDefault("cfg", Map.of());
            MutableMetrics m = metrics.get(id);

            List<Map<String, Object>> mainOut = new ArrayList<>();
            List<Map<String, Object>> falseOut = new ArrayList<>();
            List<Map<String, Object>> errOut = new ArrayList<>();

            if ("TABLE_INPUT".equals(type)) {
                List<Map<String, Object>> rows = readTableInputPreview(cfg, safeLimit);
                m.readRows.addAndGet(rows.size());
                m.writtenRows.addAndGet(rows.size());
                mainOut.addAll(rows);
            } else if ("FILE_INPUT".equals(type)) {
                List<Map<String, Object>> rows = readFileInputPreview(cfg, safeLimit);
                m.readRows.addAndGet(rows.size());
                m.writtenRows.addAndGet(rows.size());
                mainOut.addAll(rows);
            } else if ("HTTP_INPUT".equals(type)) {
                List<Map<String, Object>> rows = fetchHttpInputRows(cfg, safeLimit);
                m.readRows.addAndGet(rows.size());
                m.writtenRows.addAndGet(rows.size());
                mainOut.addAll(rows);
            } else {
                List<Map<String, Object>> input = buffers.getOrDefault(id, List.of());
                processBatch(id, type, str(node.get("title")), cfg, input, mainOut, falseOut, errOut, m, new HashSet<>(), new LinkedHashMap<>(), lookupCaches, true);
            }

            if (id.equals(targetStepId)) {
                previewOut = mainOut.size() > safeLimit ? mainOut.subList(0, safeLimit) : mainOut;
                break;
            }
            routeToDownstream(id, outEdgesMap, buffers, mainOut, falseOut, errOut, needed);
        }

        List<String> cols = previewOut.isEmpty() ? List.of() : new ArrayList<>(previewOut.get(0).keySet());
        return new EtlModels.PreviewResult(targetStepId, str(nodeMap.get(targetStepId).get("title")), cols, previewOut, previewOut.size());
    }

    public record UnitTestRunOutcome(
            List<Map<String, Object>> actualRows,
            List<EtlModels.StepMetrics> stepMetrics,
            long durationMs
    ) {}

    /**
     * Apache Hop 风格纯内存画布单元测试执行器：
     * - 用 Mock 输入数据集替换 inputStepId，彻底不连源库
     * - 拦截所有输出算子（TABLE_OUTPUT/FILE_OUTPUT/ERROR_OUTPUT），对真实数仓零副作用
     * - 采集 assertStepId 处的实际输出行及全链路 Step Metrics 供黄金数据集 Diff 断言
     */
    @SuppressWarnings("unchecked")
    public UnitTestRunOutcome runUnitTest(
            Map<String, Object> graph,
            String inputStepId,
            List<Map<String, Object>> mockInputRows,
            String assertStepId) {

        long startMs = System.currentTimeMillis();
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) graph.getOrDefault("nodes", List.of());
        List<Map<String, Object>> edges = (List<Map<String, Object>>) graph.getOrDefault("edges", List.of());

        Map<String, Map<String, Object>> nodeMap = new LinkedHashMap<>();
        for (Map<String, Object> n : nodes) nodeMap.put(str(n.get("id")), n);
        if (!nodeMap.containsKey(inputStepId)) {
            throw new IllegalArgumentException("画布中未找到 Mock 输入节点: " + inputStepId);
        }
        if (!nodeMap.containsKey(assertStepId)) {
            throw new IllegalArgumentException("画布中未找到断言目标节点: " + assertStepId);
        }

        List<String> topo = topoSort(nodes, edges);
        Map<String, List<Map<String, Object>>> outEdgesMap = buildOutEdges(edges);
        Map<String, List<Map<String, Object>>> buffers = new HashMap<>();
        Map<String, MutableMetrics> metrics = new LinkedHashMap<>();
        Map<String, Map<String, Map<String, Object>>> lookupCaches = new HashMap<>();

        for (String id : topo) {
            Map<String, Object> n = nodeMap.get(id);
            metrics.put(id, new MutableMetrics(id, str(n.get("title")), str(n.get("type")).toUpperCase()));
            buffers.put(id, new ArrayList<>());
        }

        List<Map<String, Object>> actualRows = new ArrayList<>();
        for (String id : topo) {
            Map<String, Object> node = nodeMap.get(id);
            String type = str(node.get("type")).toUpperCase();
            Map<String, Object> cfg = (Map<String, Object>) node.getOrDefault("cfg", Map.of());
            MutableMetrics m = metrics.get(id);

            List<Map<String, Object>> mainOut = new ArrayList<>();
            List<Map<String, Object>> falseOut = new ArrayList<>();
            List<Map<String, Object>> errOut = new ArrayList<>();

            if (id.equals(inputStepId)) {
                List<Map<String, Object>> safeMock = mockInputRows == null ? List.of() : mockInputRows;
                for (Map<String, Object> r : safeMock) mainOut.add(new LinkedHashMap<>(r));
                m.readRows.addAndGet(mainOut.size());
                m.writtenRows.addAndGet(mainOut.size());
                m.status = "SUCCESS";
                m.message = "Mock 输入注入";
            } else if ("TABLE_OUTPUT".equals(type) || "ERROR_OUTPUT".equals(type) || "FILE_OUTPUT".equals(type)) {
                List<Map<String, Object>> input = buffers.getOrDefault(id, List.of());
                for (Map<String, Object> r : input) mainOut.add(new LinkedHashMap<>(r));
                m.readRows.addAndGet(mainOut.size());
                m.writtenRows.addAndGet(mainOut.size());
                m.status = "SUCCESS";
                m.message = "Mock 断言拦截（未写库）";
            } else if ("TABLE_INPUT".equals(type) || "FILE_INPUT".equals(type) || "HTTP_INPUT".equals(type)) {
                m.status = "READY";
            } else {
                List<Map<String, Object>> input = buffers.getOrDefault(id, List.of());
                if (!input.isEmpty()) {
                    processBatch(id, type, str(node.get("title")), cfg, input, mainOut, falseOut, errOut, m,
                            new HashSet<>(), new LinkedHashMap<>(), lookupCaches, true);
                }
                m.status = "SUCCESS";
            }

            if (id.equals(assertStepId)) {
                actualRows = mainOut;
            }
            routeToDownstream(id, outEdgesMap, buffers, mainOut, falseOut, errOut, null);
        }

        long costMs = Math.max(1L, System.currentTimeMillis() - startMs);
        List<EtlModels.StepMetrics> stepMetrics = metrics.values().stream().map(m -> m.snapshot(costMs)).toList();
        return new UnitTestRunOutcome(actualRows, stepMetrics, costMs);
    }

    @SuppressWarnings("unchecked")
    public ExecutionOutcome execute(
            Map<String, Object> graph,
            int batchSize,
            long maxRowsPerSec,
            long maxBytesPerSec,
            long maxErrorRecords,
            double maxErrorPct) {

        long startMs = System.currentTimeMillis();
        int safeBatch = Math.max(100, Math.min(batchSize <= 0 ? 2000 : batchSize, 20000));

        List<Map<String, Object>> nodes = (List<Map<String, Object>>) graph.getOrDefault("nodes", List.of());
        List<Map<String, Object>> edges = (List<Map<String, Object>>) graph.getOrDefault("edges", List.of());
        if (nodes.isEmpty()) {
            return new ExecutionOutcome("FAILED", 0, 0, 0, 0, "转换画布为空，请至少添加表输入和表输出算子", List.of(), List.of(), "LOCAL_STREAM", "");
        }

        Map<String, Map<String, Object>> nodeMap = new LinkedHashMap<>();
        for (Map<String, Object> n : nodes) nodeMap.put(str(n.get("id")), n);

        List<String> topo = topoSort(nodes, edges);
        Map<String, List<Map<String, Object>>> outEdgesMap = buildOutEdges(edges);
        Map<String, MutableMetrics> metrics = new LinkedHashMap<>();
        for (String id : topo) {
            Map<String, Object> n = nodeMap.get(id);
            metrics.put(id, new MutableMetrics(id, str(n.get("title")), str(n.get("type")).toUpperCase()));
        }

        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(maxRowsPerSec, maxBytesPerSec);
        AtomicLong globalRead = new AtomicLong(0);
        AtomicLong globalWritten = new AtomicLong(0);
        AtomicLong globalErrors = new AtomicLong(0);
        Set<String> preparedTargets = new HashSet<>();
        Map<String, List<String>> targetColumnsMap = new HashMap<>();
        List<Map<String, Object>> errorSamples = new ArrayList<>();

        // 维护有状态算子与维表查询的跨批次状态（带 OOM 护栏）
        Map<String, Set<String>> uniqueStates = new HashMap<>();
        Map<String, Map<String, Map<String, Object>>> groupStates = new HashMap<>();
        Map<String, Map<String, Map<String, Object>>> lookupCaches = new HashMap<>();
        Map<String, List<Map<String, Object>>> fileOutputBuffers = new LinkedHashMap<>();

        String status = "SUCCESS";
        String message = "可视化 ETL 转换执行完成";

        try {
            List<String> inputNodeIds = topo.stream()
                    .filter(id -> {
                        String t = str(nodeMap.get(id).get("type"));
                        return "TABLE_INPUT".equalsIgnoreCase(t)
                                || "FILE_INPUT".equalsIgnoreCase(t)
                                || "HTTP_INPUT".equalsIgnoreCase(t);
                    })
                    .toList();
            if (inputNodeIds.isEmpty()) {
                throw new IllegalArgumentException("画布中缺少输入算子（TABLE_INPUT / FILE_INPUT / HTTP_INPUT）");
            }

            // 以每个输入源为驱动，按 safeBatch 流式推进整条无状态管道
            for (String inputId : inputNodeIds) {
                Map<String, Object> inputNode = nodeMap.get(inputId);
                String inputType = str(inputNode.get("type")).toUpperCase();
                Map<String, Object> inputCfg = (Map<String, Object>) inputNode.getOrDefault("cfg", Map.of());
                MutableMetrics inMetric = metrics.get(inputId);
                inMetric.status = "RUNNING";

                BatchConsumer consumer = batch -> {
                    inMetric.readRows.addAndGet(batch.size());
                    inMetric.writtenRows.addAndGet(batch.size());
                    globalRead.addAndGet(batch.size());

                    Map<String, List<Map<String, Object>>> batchBuffers = new HashMap<>();
                    routeToDownstream(inputId, outEdgesMap, batchBuffers, batch, List.of(), List.of(), null);

                    // 按拓扑序在当前批次内流转无状态算子与增量输出
                    for (String stepId : topo) {
                        if (stepId.equals(inputId)) continue;
                        List<Map<String, Object>> inRows = batchBuffers.get(stepId);
                        if (inRows == null || inRows.isEmpty()) continue;

                        Map<String, Object> node = nodeMap.get(stepId);
                        String type = str(node.get("type")).toUpperCase();
                        Map<String, Object> cfg = (Map<String, Object>) node.getOrDefault("cfg", Map.of());
                        MutableMetrics m = metrics.get(stepId);
                        m.status = "RUNNING";

                        if ("GROUP_BY".equals(type)) {
                            accumulateGroupBy(cfg, inRows, m, groupStates.computeIfAbsent(stepId, k -> new LinkedHashMap<>()));
                            continue;
                        }

                        if ("TABLE_OUTPUT".equals(type) || "ERROR_OUTPUT".equals(type)) {
                            writeOutputBatch(stepId, type, cfg, inRows, m, preparedTargets, targetColumnsMap, globalWritten);
                            continue;
                        }

                        if ("FILE_OUTPUT".equals(type)) {
                            m.readRows.addAndGet(inRows.size());
                            fileOutputBuffers.computeIfAbsent(stepId, k -> new ArrayList<>()).addAll(inRows);
                            continue;
                        }

                        List<Map<String, Object>> mainOut = new ArrayList<>();
                        List<Map<String, Object>> falseOut = new ArrayList<>();
                        List<Map<String, Object>> errOut = new ArrayList<>();
                        processBatch(stepId, type, str(node.get("title")), cfg, inRows, mainOut, falseOut, errOut, m,
                                uniqueStates.computeIfAbsent(stepId, k -> new HashSet<>()),
                                groupStates.computeIfAbsent(stepId, k -> new LinkedHashMap<>()),
                                lookupCaches,
                                false);

                        if (!errOut.isEmpty()) {
                            for (Map<String, Object> er : errOut) {
                                if (errorSamples.size() < MAX_ERROR_SAMPLES) errorSamples.add(er);
                            }
                            globalErrors.addAndGet(errOut.size());
                            checkErrorLimit(globalRead.get(), globalErrors.get(), maxErrorRecords, maxErrorPct);
                        }
                        routeToDownstream(stepId, outEdgesMap, batchBuffers, mainOut, falseOut, errOut, null);
                    }
                };

                if ("FILE_INPUT".equals(inputType)) {
                    streamFileInput(inputCfg, safeBatch, limiter, consumer);
                } else if ("HTTP_INPUT".equals(inputType)) {
                    streamHttpInput(inputCfg, safeBatch, limiter, consumer);
                } else {
                    streamTableInput(inputCfg, safeBatch, limiter, consumer);
                }
                inMetric.status = "SUCCESS";
            }

            // 发射所有 GROUP_BY 算子累积完成的聚合结果至下游输出
            for (String stepId : topo) {
                Map<String, Object> node = nodeMap.get(stepId);
                if (!"GROUP_BY".equalsIgnoreCase(str(node.get("type")))) continue;
                Map<String, Map<String, Object>> accMap = groupStates.get(stepId);
                if (accMap == null || accMap.isEmpty()) continue;

                Map<String, Object> cfg = (Map<String, Object>) node.getOrDefault("cfg", Map.of());
                List<Map<String, Object>> aggOut = finalizeGroupBy(cfg, accMap);
                MutableMetrics gm = metrics.get(stepId);
                gm.writtenRows.addAndGet(aggOut.size());
                gm.status = "SUCCESS";

                Map<String, List<Map<String, Object>>> tailBuffers = new HashMap<>();
                routeToDownstream(stepId, outEdgesMap, tailBuffers, aggOut, List.of(), List.of(), null);
                for (String downId : topo) {
                    List<Map<String, Object>> rows = tailBuffers.get(downId);
                    if (rows == null || rows.isEmpty()) continue;
                    Map<String, Object> downNode = nodeMap.get(downId);
                    String dType = str(downNode.get("type")).toUpperCase();
                    Map<String, Object> dCfg = (Map<String, Object>) downNode.getOrDefault("cfg", Map.of());
                    MutableMetrics dm = metrics.get(downId);
                    if ("TABLE_OUTPUT".equals(dType) || "ERROR_OUTPUT".equals(dType)) {
                        writeOutputBatch(downId, dType, dCfg, rows, dm, preparedTargets, targetColumnsMap, globalWritten);
                    } else if ("FILE_OUTPUT".equals(dType)) {
                        dm.readRows.addAndGet(rows.size());
                        fileOutputBuffers.computeIfAbsent(downId, k -> new ArrayList<>()).addAll(rows);
                    } else {
                        List<Map<String, Object>> mo = new ArrayList<>(), fo = new ArrayList<>(), eo = new ArrayList<>();
                        processBatch(downId, dType, str(downNode.get("title")), dCfg, rows, mo, fo, eo, dm,
                                uniqueStates.computeIfAbsent(downId, k -> new HashSet<>()), new LinkedHashMap<>(), lookupCaches, false);
                        routeToDownstream(downId, outEdgesMap, tailBuffers, mo, fo, eo, null);
                    }
                }
            }

            for (var entry : fileOutputBuffers.entrySet()) {
                String fStepId = entry.getKey();
                List<Map<String, Object>> fRows = entry.getValue();
                if (fRows.isEmpty()) continue;
                Map<String, Object> fNode = nodeMap.get(fStepId);
                Map<String, Object> fCfg = (Map<String, Object>) fNode.getOrDefault("cfg", Map.of());
                MutableMetrics fm = metrics.get(fStepId);
                writeFileOutput(fStepId, fCfg, fRows, fm, globalWritten);
            }

            for (MutableMetrics m : metrics.values()) {
                if ("RUNNING".equals(m.status) || "READY".equals(m.status)) m.status = "SUCCESS";
            }
        } catch (Exception e) {
            status = "FAILED";
            message = e.getMessage() == null ? "转换执行异常" : e.getMessage();
            log.error("ETL stream execution failed: {}", message);
            for (MutableMetrics m : metrics.values()) {
                if ("RUNNING".equals(m.status)) {
                    m.status = "FAILED";
                    m.message = message;
                }
            }
        }

        long costMs = Math.max(1L, System.currentTimeMillis() - startMs);
        List<EtlModels.StepMetrics> stepMetrics = metrics.values().stream().map(m -> m.snapshot(costMs)).toList();
        return new ExecutionOutcome(status, globalRead.get(), globalWritten.get(), globalErrors.get(), costMs, message, stepMetrics, errorSamples, "LOCAL_STREAM", "");
    }

    private void checkErrorLimit(long totalRead, long totalErrors, long maxErrorRecords, double maxErrorPct) {
        if (maxErrorRecords > 0 && totalErrors > maxErrorRecords) {
            throw new IllegalStateException(
                    String.format("触发脏数据熔断：累计错误行数 %d 超过上限 %d", totalErrors, maxErrorRecords));
        }
        if (maxErrorPct > 0 && totalRead >= 10) {
            double pct = (totalErrors * 100.0) / totalRead;
            if (pct > maxErrorPct) {
                throw new IllegalStateException(
                        String.format("触发脏数据比例熔断：错误率 %.2f%% 超过阈值 %.2f%%", pct, maxErrorPct));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void processBatch(
            String stepId, String type, String stepName, Map<String, Object> cfg,
            List<Map<String, Object>> input,
            List<Map<String, Object>> mainOut,
            List<Map<String, Object>> falseOut,
            List<Map<String, Object>> errOut,
            MutableMetrics m,
            Set<String> uniqueState,
            Map<String, Map<String, Object>> groupState,
            Map<String, Map<String, Map<String, Object>>> lookupCaches,
            boolean isPreview) {

        m.readRows.addAndGet(input.size());
        switch (type) {
            case "SELECT_VALUES" -> {
                List<Map<String, Object>> fields = (List<Map<String, Object>>) cfg.getOrDefault("fields", List.of());
                for (Map<String, Object> row : input) {
                    if (fields.isEmpty()) {
                        mainOut.add(new LinkedHashMap<>(row));
                        continue;
                    }
                    try {
                        Map<String, Object> out = new LinkedHashMap<>();
                        for (Map<String, Object> f : fields) {
                            if (Boolean.FALSE.equals(f.get("enabled"))) continue;
                            String src = str(f.get("sourceField"));
                            String tgt = str(f.get("targetField"));
                            String castType = str(f.get("targetType")).toUpperCase();
                            Object val = row.get(src);
                            Object castVal = castValue(val, castType);
                            out.put(tgt.isBlank() ? src : tgt, castVal);
                        }
                        mainOut.add(out);
                    } catch (Exception ex) {
                        errOut.add(withError(row, stepName, "字段转换失败: " + ex.getMessage()));
                    }
                }
            }
            case "FILTER_ROWS" -> {
                String logic = str(cfg.getOrDefault("logic", "AND")).toUpperCase();
                List<Map<String, Object>> conds = (List<Map<String, Object>>) cfg.getOrDefault("conditions", List.of());
                for (Map<String, Object> row : input) {
                    boolean pass = evalFilter(row, logic, conds);
                    if (pass) {
                        mainOut.add(new LinkedHashMap<>(row));
                    } else {
                        falseOut.add(new LinkedHashMap<>(row));
                        errOut.add(withError(row, stepName, "未满足过滤条件"));
                    }
                }
            }
            case "VALUE_MAPPER" -> {
                String field = str(cfg.get("field"));
                String targetField = str(cfg.get("targetField"));
                String outCol = targetField.isBlank() ? field : targetField;
                String defaultVal = cfg.get("defaultValue") == null ? null : String.valueOf(cfg.get("defaultValue"));
                List<Map<String, Object>> mappings = (List<Map<String, Object>>) cfg.getOrDefault("mappings", List.of());
                Map<String, String> lookup = new HashMap<>();
                for (Map<String, Object> mp : mappings) {
                    lookup.put(str(mp.get("source")), str(mp.get("target")));
                }
                for (Map<String, Object> row : input) {
                    Map<String, Object> copy = new LinkedHashMap<>(row);
                    String raw = row.get(field) == null ? "" : String.valueOf(row.get(field));
                    if (lookup.containsKey(raw)) {
                        copy.put(outCol, lookup.get(raw));
                    } else if (defaultVal != null && !defaultVal.isBlank()) {
                        copy.put(outCol, defaultVal);
                    }
                    mainOut.add(copy);
                }
            }
            case "FORMULA" -> {
                List<Map<String, Object>> formulas = (List<Map<String, Object>>) cfg.getOrDefault("formulas", List.of());
                for (Map<String, Object> row : input) {
                    try {
                        Map<String, Object> copy = new LinkedHashMap<>(row);
                        for (Map<String, Object> fm : formulas) {
                            String tgt = str(fm.get("targetField"));
                            if (tgt.isBlank()) continue;
                            copy.put(tgt, evalSafeFormula(copy, fm));
                        }
                        mainOut.add(copy);
                    } catch (Exception ex) {
                        errOut.add(withError(row, stepName, "表达式计算失败: " + ex.getMessage()));
                    }
                }
            }
            case "UNIQUE_ROWS" -> {
                List<String> keys = (List<String>) cfg.getOrDefault("keyFields", List.of());
                for (Map<String, Object> row : input) {
                    StringBuilder kb = new StringBuilder();
                    for (String k : keys) kb.append(row.get(k)).append('|');
                    String key = kb.toString();
                    if (uniqueState.size() >= MAX_STATE_KEYS) {
                        throw new IllegalStateException("去重算子内存 Key 超过安全上限 (" + MAX_STATE_KEYS + ")，请对亿级大表改用 SQL 下推去重");
                    }
                    if (uniqueState.add(key)) {
                        mainOut.add(new LinkedHashMap<>(row));
                    } else {
                        errOut.add(withError(row, stepName, "主键重复已去重: " + key));
                    }
                }
            }
            case "STREAM_LOOKUP" -> {
                String streamKey = str(cfg.get("streamKey"));
                List<Map<String, Object>> returns = (List<Map<String, Object>>) cfg.getOrDefault("returnFields", List.of());
                Map<String, Map<String, Object>> dimMap = lookupCaches.computeIfAbsent(stepId, k -> loadLookupDimension(cfg));
                for (Map<String, Object> row : input) {
                    Map<String, Object> copy = new LinkedHashMap<>(row);
                    String k = row.get(streamKey) == null ? "" : String.valueOf(row.get(streamKey));
                    Map<String, Object> matched = dimMap.get(k);
                    for (Map<String, Object> r : returns) {
                        String src = str(r.get("sourceField"));
                        String tgt = str(r.get("targetField"));
                        String defVal = r.get("defaultValue") == null ? null : String.valueOf(r.get("defaultValue"));
                        if (src.isBlank()) continue;
                        String outCol = tgt.isBlank() ? src : tgt;
                        Object v = matched != null ? matched.get(src) : null;
                        copy.put(outCol, v != null ? v : (defVal != null && !defVal.isBlank() ? defVal : null));
                    }
                    mainOut.add(copy);
                }
            }
            case "JSON_EXTRACT" -> {
                String sourceField = str(cfg.get("sourceField"));
                List<Map<String, Object>> extractions = (List<Map<String, Object>>) cfg.getOrDefault("extractions", List.of());
                for (Map<String, Object> row : input) {
                    Map<String, Object> copy = new LinkedHashMap<>(row);
                    Object raw = sourceField.isBlank() ? null : row.get(sourceField);
                    String jsonText = raw == null ? "" : String.valueOf(raw).trim();
                    if (jsonText.isBlank()) {
                        for (Map<String, Object> ext : extractions) {
                            String tgt = resolveJsonTargetField(ext);
                            if (tgt.isBlank()) continue;
                            String defVal = ext.get("defaultValue") == null ? "" : String.valueOf(ext.get("defaultValue"));
                            copy.put(tgt, defVal.isBlank() ? null : defVal);
                        }
                        mainOut.add(copy);
                        continue;
                    }
                    try {
                        JsonNode root = objectMapper.readTree(jsonText);
                        for (Map<String, Object> ext : extractions) {
                            String path = str(ext.get("path"));
                            String tgt = resolveJsonTargetField(ext);
                            if (tgt.isBlank()) continue;
                            String defVal = ext.get("defaultValue") == null ? "" : String.valueOf(ext.get("defaultValue"));
                            Object extracted = extractJsonPath(root, path);
                            copy.put(tgt, extracted != null ? extracted : (defVal.isBlank() ? null : defVal));
                        }
                        mainOut.add(copy);
                    } catch (Exception ex) {
                        errOut.add(withError(row, stepName, "JSON 解析失败: " + ex.getMessage()));
                    }
                }
            }
            case "UNION_STREAMS" -> {
                String mode = str(cfg.getOrDefault("mode", "UNION_ALL")).toUpperCase();
                Set<String> allCols = new LinkedHashSet<>();
                for (Map<String, Object> row : input) allCols.addAll(row.keySet());
                for (Map<String, Object> row : input) {
                    Map<String, Object> normalized = new LinkedHashMap<>();
                    for (String col : allCols) normalized.put(col, row.get(col));
                    if ("UNION_DISTINCT".equals(mode)) {
                        String sig = normalized.toString();
                        if (uniqueState.size() >= MAX_STATE_KEYS) {
                            throw new IllegalStateException("多流合并去重内存 Key 超过安全上限 (" + MAX_STATE_KEYS + ")");
                        }
                        if (uniqueState.add(sig)) mainOut.add(normalized);
                    } else {
                        mainOut.add(normalized);
                    }
                }
            }
            case "GROUP_BY" -> {
                if (isPreview) {
                    accumulateGroupBy(cfg, input, m, groupState);
                    mainOut.addAll(finalizeGroupBy(cfg, groupState));
                }
            }
            default -> {
                for (Map<String, Object> row : input) mainOut.add(new LinkedHashMap<>(row));
            }
        }
        m.writtenRows.addAndGet(mainOut.size());
        m.rejectedRows.addAndGet(falseOut.size());
        m.errorRows.addAndGet(errOut.size());
    }

    @SuppressWarnings("unchecked")
    private void accumulateGroupBy(
            Map<String, Object> cfg,
            List<Map<String, Object>> rows,
            MutableMetrics m,
            Map<String, Map<String, Object>> state) {
        m.readRows.addAndGet(rows.size());
        List<String> groupCols = (List<String>) cfg.getOrDefault("groupFields", List.of());
        List<Map<String, Object>> aggs = (List<Map<String, Object>>) cfg.getOrDefault("aggregations", List.of());

        for (Map<String, Object> row : rows) {
            StringBuilder kb = new StringBuilder();
            for (String g : groupCols) kb.append(row.get(g)).append('|');
            String key = kb.toString();

            Map<String, Object> acc = state.get(key);
            if (acc == null) {
                if (state.size() >= MAX_STATE_KEYS) {
                    throw new IllegalStateException("分组聚合算子内存分组数超过安全上限 (" + MAX_STATE_KEYS + ")，请改用 SQL 下推聚合");
                }
                acc = new LinkedHashMap<>();
                for (String g : groupCols) acc.put(g, row.get(g));
                acc.put("__cnt", 0L);
                for (int i = 0; i < aggs.size(); i++) {
                    acc.put("__agg_" + i, 0.0);
                    acc.put("__min_" + i, Double.POSITIVE_INFINITY);
                    acc.put("__max_" + i, Double.NEGATIVE_INFINITY);
                }
                state.put(key, acc);
            }
            acc.put("__cnt", ((Long) acc.get("__cnt")) + 1L);
            for (int i = 0; i < aggs.size(); i++) {
                String col = str(aggs.get(i).get("field"));
                double v = toDouble(row.get(col));
                acc.put("__agg_" + i, ((Double) acc.get("__agg_" + i)) + v);
                acc.put("__min_" + i, Math.min((Double) acc.get("__min_" + i), v));
                acc.put("__max_" + i, Math.max((Double) acc.get("__max_" + i), v));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> finalizeGroupBy(Map<String, Object> cfg, Map<String, Map<String, Object>> state) {
        List<String> groupCols = (List<String>) cfg.getOrDefault("groupFields", List.of());
        List<Map<String, Object>> aggs = (List<Map<String, Object>>) cfg.getOrDefault("aggregations", List.of());
        List<Map<String, Object>> out = new ArrayList<>(state.size());
        for (Map<String, Object> acc : state.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (String g : groupCols) row.put(g, acc.get(g));
            long cnt = (Long) acc.get("__cnt");
            for (int i = 0; i < aggs.size(); i++) {
                String func = str(aggs.get(i).get("func")).toUpperCase();
                String col = str(aggs.get(i).get("field"));
                String alias = str(aggs.get(i).get("alias"));
                String name = !alias.isBlank() ? alias : (func.toLowerCase() + "_" + col);
                double sum = (Double) acc.get("__agg_" + i);
                Object val = switch (func) {
                    case "COUNT" -> cnt;
                    case "AVG" -> cnt == 0 ? 0.0 : Math.round((sum / cnt) * 100.0) / 100.0;
                    case "MIN" -> acc.get("__min_" + i);
                    case "MAX" -> acc.get("__max_" + i);
                    default -> Math.round(sum * 100.0) / 100.0;
                };
                row.put(name, val);
            }
            out.add(row);
        }
        return out;
    }

    private Object evalSafeFormula(Map<String, Object> row, Map<String, Object> fm) {
        String op = str(fm.get("op")).toUpperCase();
        String colA = str(fm.get("fieldA"));
        String colB = str(fm.get("fieldB"));
        String param = fm.get("param") == null ? "" : String.valueOf(fm.get("param"));
        Object valA = colA.isBlank() ? null : row.get(colA);
        Object valB = colB.isBlank() ? null : row.get(colB);

        return switch (op) {
            case "ADD" -> toDouble(valA) + (colB.isBlank() ? toDouble(param) : toDouble(valB));
            case "SUB" -> toDouble(valA) - (colB.isBlank() ? toDouble(param) : toDouble(valB));
            case "MUL" -> Math.round((toDouble(valA) * (colB.isBlank() ? toDouble(param) : toDouble(valB))) * 100.0) / 100.0;
            case "DIV" -> {
                double d = colB.isBlank() ? toDouble(param) : toDouble(valB);
                yield d == 0 ? 0.0 : Math.round((toDouble(valA) / d) * 10000.0) / 10000.0;
            }
            case "TRIM" -> valA == null ? "" : String.valueOf(valA).trim();
            case "UPPER" -> valA == null ? "" : String.valueOf(valA).toUpperCase();
            case "LOWER" -> valA == null ? "" : String.valueOf(valA).toLowerCase();
            case "IF_NULL" -> (valA == null || String.valueOf(valA).isBlank()) ? param : valA;
            case "MASK_PHONE" -> {
                String s = valA == null ? "" : String.valueOf(valA);
                yield s.length() >= 7 ? s.substring(0, 3) + "****" + s.substring(s.length() - 4) : "***";
            }
            case "MASK_NAME" -> {
                String s = valA == null ? "" : String.valueOf(valA);
                yield s.isEmpty() ? "" : s.substring(0, 1) + "***";
            }
            case "CONCAT" -> (valA == null ? "" : String.valueOf(valA)) + param + (valB == null ? "" : String.valueOf(valB));
            case "CONST" -> param;
            default -> valA;
        };
    }

    private boolean evalFilter(Map<String, Object> row, String logic, List<Map<String, Object>> conds) {
        if (conds.isEmpty()) return true;
        boolean isOr = "OR".equals(logic);
        for (Map<String, Object> c : conds) {
            boolean matched = evalSingleCond(row, c);
            if (isOr && matched) return true;
            if (!isOr && !matched) return false;
        }
        return !isOr;
    }

    private boolean evalSingleCond(Map<String, Object> row, Map<String, Object> c) {
        String field = str(c.get("field"));
        String op = str(c.getOrDefault("op", "=")).toUpperCase();
        String expected = c.get("value") == null ? "" : String.valueOf(c.get("value")).trim();
        Object actual = row.get(field);

        return switch (op) {
            case "IS_NULL" -> actual == null || String.valueOf(actual).isBlank();
            case "NOT_NULL" -> actual != null && !String.valueOf(actual).isBlank();
            case "=" -> actual != null && String.valueOf(actual).equals(expected);
            case "!=" -> actual == null || !String.valueOf(actual).equals(expected);
            case ">" -> actual != null && toDouble(actual) > toDouble(expected);
            case ">=" -> actual != null && toDouble(actual) >= toDouble(expected);
            case "<" -> actual != null && toDouble(actual) < toDouble(expected);
            case "<=" -> actual != null && toDouble(actual) <= toDouble(expected);
            case "CONTAINS" -> actual != null && String.valueOf(actual).contains(expected);
            case "IN" -> {
                if (actual == null) yield false;
                String s = String.valueOf(actual);
                for (String item : expected.split(",")) {
                    if (s.equals(item.trim())) yield true;
                }
                yield false;
            }
            default -> true;
        };
    }

    private Object castValue(Object val, String targetType) {
        if (val == null || targetType.isBlank()) return val;
        return switch (targetType) {
            case "STRING", "VARCHAR" -> String.valueOf(val);
            case "LONG", "BIGINT", "INT" -> Long.parseLong(String.valueOf(val).trim());
            case "DOUBLE", "DECIMAL" -> Double.parseDouble(String.valueOf(val).trim());
            case "BOOLEAN" -> Boolean.parseBoolean(String.valueOf(val).trim());
            default -> val;
        };
    }

    private Map<String, Object> withError(Map<String, Object> row, String stepName, String reason) {
        Map<String, Object> copy = new LinkedHashMap<>(row);
        copy.put("_error_step", stepName);
        copy.put("_error_msg", reason);
        copy.put("_error_time", LocalDateTime.now().toString());
        return copy;
    }

    @FunctionalInterface
    private interface BatchConsumer {
        void accept(List<Map<String, Object>> batch) throws Exception;
    }

    private Map<String, Map<String, Object>> loadLookupDimension(Map<String, Object> cfg) {
        String dsCode = str(cfg.getOrDefault("datasourceCode", "ds_local_duckdb"));
        String lookupTable = str(cfg.get("lookupTable"));
        String lookupKey = str(cfg.get("lookupKey"));
        if (lookupTable.isBlank() || lookupKey.isBlank()) {
            throw new IllegalArgumentException("维表流查询 (STREAM_LOOKUP) 必须配置维表名与关联主键");
        }
        List<Map<String, Object>> dimRows = datasourceService.queryByCode(
                dsCode, "SELECT * FROM " + lookupTable + " LIMIT " + (MAX_LOOKUP_ROWS + 1));
        if (dimRows.size() > MAX_LOOKUP_ROWS) {
            throw new IllegalStateException("维表流查询行数超过内存安全上限 (" + MAX_LOOKUP_ROWS + ")，请改用 DuckDB ELT 下推 JOIN");
        }
        Map<String, Map<String, Object>> map = new HashMap<>(dimRows.size() * 2);
        for (Map<String, Object> r : dimRows) {
            Object kv = r.get(lookupKey);
            if (kv != null) map.putIfAbsent(String.valueOf(kv), r);
        }
        return map;
    }

    private String buildFileInputSql(Map<String, Object> cfg) {
        String filePath = str(cfg.get("filePath"));
        String fmt = str(cfg.getOrDefault("format", "CSV")).toUpperCase();
        if (filePath.isBlank()) {
            throw new IllegalArgumentException("文件输入 (FILE_INPUT) 未配置文件路径");
        }
        String escaped = filePath.replace("'", "''");
        return "PARQUET".equals(fmt)
                ? "SELECT * FROM read_parquet('" + escaped + "')"
                : "SELECT * FROM read_csv_auto('" + escaped + "')";
    }

    private List<Map<String, Object>> readFileInputPreview(Map<String, Object> cfg, int limit) {
        String sql = buildFileInputSql(cfg);
        return datasourceService.queryByCode("ds_local_duckdb", "SELECT * FROM (" + sql + ") _etl_fprev LIMIT " + limit);
    }

    private void streamFileInput(
            Map<String, Object> cfg, int batchSize, TokenBucketRateLimiter limiter, BatchConsumer consumer) throws Exception {
        Map<String, Object> virtualCfg = new LinkedHashMap<>();
        virtualCfg.put("datasourceCode", "ds_local_duckdb");
        virtualCfg.put("customSql", buildFileInputSql(cfg));
        streamTableInput(virtualCfg, batchSize, limiter, consumer);
    }

    private void writeFileOutput(
            String stepId, Map<String, Object> cfg, List<Map<String, Object>> rows,
            MutableMetrics m, AtomicLong globalWritten) throws Exception {
        String filePath = str(cfg.get("filePath"));
        String fmt = str(cfg.getOrDefault("format", "PARQUET")).toUpperCase();
        if (filePath.isBlank()) {
            throw new IllegalArgumentException("文件输出 [" + m.stepName + "] 未配置目标文件路径");
        }
        Path p = resolveSafeExportPath(filePath);
        if (p.getParent() != null) Files.createDirectories(p.getParent());

        String tmpTable = "_etl_fout_" + Math.abs((stepId + System.nanoTime()).hashCode());
        List<String> columns = new ArrayList<>(rows.get(0).keySet());
        try (Connection conn = duckDbConfig.openConnection();
             Statement stmt = conn.createStatement()) {
            List<String> defs = new ArrayList<>();
            for (String col : columns) defs.add(col + " " + inferSqlType(rows.get(0).get(col)));
            stmt.execute("CREATE OR REPLACE TABLE main." + tmpTable + " (" + String.join(", ", defs) + ")");
            try {
                DuckDBConnection duckConn = conn.unwrap(DuckDBConnection.class);
                try (DuckDBAppender appender = duckConn.createAppender("main", tmpTable)) {
                    for (Map<String, Object> row : rows) {
                        appender.beginRow();
                        for (String col : columns) appendDuckValue(appender, row.get(col));
                        appender.endRow();
                    }
                    appender.flush();
                }
                String escaped = p.toString().replace("'", "''");
                String opts = "PARQUET".equals(fmt) ? "FORMAT PARQUET" : "FORMAT CSV, HEADER TRUE";
                stmt.execute("COPY (SELECT * FROM main." + tmpTable + ") TO '" + escaped + "' (" + opts + ")");
            } finally {
                try {
                    stmt.execute("DROP TABLE IF EXISTS main." + tmpTable);
                } catch (Exception ignored) {
                }
            }
        }
        m.writtenRows.addAndGet(rows.size());
        globalWritten.addAndGet(rows.size());
    }

    private List<Map<String, Object>> readTableInputPreview(Map<String, Object> cfg, int limit) {
        String dsCode = str(cfg.getOrDefault("datasourceCode", "ds_local_duckdb"));
        String sql = buildInputSql(cfg);
        return datasourceService.queryByCode(dsCode, "SELECT * FROM (" + sql + ") _etl_prev LIMIT " + limit);
    }

    private void streamTableInput(
            Map<String, Object> cfg, int batchSize, TokenBucketRateLimiter limiter, BatchConsumer consumer) throws Exception {
        String dsCode = str(cfg.getOrDefault("datasourceCode", "ds_local_duckdb"));
        String engine = datasourceService.loadEngineType(dsCode);
        DatasourceConfig dsCfg = datasourceService.loadDecryptedConfig(dsCode);
        String sql = buildInputSql(cfg);

        try (Connection conn = openConnection(engine, dsCfg)) {
            if ("postgres".equalsIgnoreCase(engine) || "postgresql".equalsIgnoreCase(engine)) {
                conn.setAutoCommit(false);
            }
            try (Statement stmt = conn.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
                if ("mysql".equalsIgnoreCase(engine) || "mariadb".equalsIgnoreCase(engine)) {
                    stmt.setFetchSize(Integer.MIN_VALUE);
                } else {
                    stmt.setFetchSize(batchSize);
                }
                try (ResultSet rs = stmt.executeQuery(sql)) {
                    ResultSetMetaData meta = rs.getMetaData();
                    int colCount = meta.getColumnCount();
                    List<String> colNames = new ArrayList<>(colCount);
                    for (int i = 1; i <= colCount; i++) colNames.add(meta.getColumnLabel(i));

                    List<Map<String, Object>> batch = new ArrayList<>(batchSize);
                    long batchBytes = 0L;
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>(colCount);
                        for (int i = 1; i <= colCount; i++) {
                            Object v = rs.getObject(i);
                            row.put(colNames.get(i - 1), v);
                            batchBytes += v instanceof String s ? s.length() * 2L : 8L;
                        }
                        batch.add(row);
                        if (batch.size() >= batchSize) {
                            limiter.acquire(batch.size(), batchBytes);
                            clusterMonitorService.recordThroughput(batch.size(), batchBytes);
                            consumer.accept(batch);
                            batch = new ArrayList<>(batchSize);
                            batchBytes = 0L;
                        }
                    }
                    if (!batch.isEmpty()) {
                        limiter.acquire(batch.size(), batchBytes);
                        clusterMonitorService.recordThroughput(batch.size(), batchBytes);
                        consumer.accept(batch);
                    }
                }
            }
        }
    }

    List<Map<String, Object>> fetchHttpInputRows(Map<String, Object> cfg, int limit) {
        String url = str(cfg.get("url"));
        if (url.isBlank()) {
            throw new IllegalArgumentException("HTTP 输入 (HTTP_INPUT) 未配置请求 URL");
        }
        if (url.startsWith("mock://")) {
            List<Map<String, Object>> mockRows = buildMockHttpRows(url);
            return limit > 0 && mockRows.size() > limit ? mockRows.subList(0, limit) : mockRows;
        }
        try {
            String method = str(cfg.getOrDefault("method", "GET")).toUpperCase();
            String headersJson = str(cfg.get("headersJson"));
            String bodyJson = str(cfg.get("bodyJson"));
            String dataPath = str(cfg.get("dataPath"));
            int timeoutSec = 10;
            if (cfg.get("timeoutSec") != null) {
                try {
                    timeoutSec = Math.max(1, Math.min(60, Integer.parseInt(String.valueOf(cfg.get("timeoutSec")).trim())));
                } catch (Exception ignored) {
                }
            }
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(timeoutSec))
                    .header("Accept", "application/json");
            if (!headersJson.isBlank()) {
                JsonNode hNode = objectMapper.readTree(headersJson);
                if (hNode.isObject()) {
                    Iterator<Map.Entry<String, JsonNode>> it = hNode.fields();
                    while (it.hasNext()) {
                        var en = it.next();
                        reqBuilder.header(en.getKey(), en.getValue().asText());
                    }
                }
            }
            if ("POST".equals(method)) {
                reqBuilder.header("Content-Type", "application/json");
                reqBuilder.POST(HttpRequest.BodyPublishers.ofString(bodyJson));
            } else {
                reqBuilder.GET();
            }
            HttpResponse<String> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IllegalStateException("HTTP 请求失败: HTTP " + resp.statusCode() + " - " + resp.body());
            }
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode target = dataPath.isBlank() ? root : navigateJsonNode(root, dataPath);
            List<Map<String, Object>> rows = new ArrayList<>();
            if (target == null || target.isNull() || target.isMissingNode()) {
                return rows;
            }
            if (target.isArray()) {
                for (JsonNode item : target) {
                    rows.add(jsonNodeToRow(item));
                    if (limit > 0 && rows.size() >= limit) break;
                }
            } else {
                rows.add(jsonNodeToRow(target));
            }
            return rows;
        } catch (RuntimeException re) {
            throw re;
        } catch (Exception e) {
            throw new IllegalStateException("HTTP 输入读取异常: " + e.getMessage(), e);
        }
    }

    private void streamHttpInput(
            Map<String, Object> cfg, int batchSize, TokenBucketRateLimiter limiter, BatchConsumer consumer) throws Exception {
        List<Map<String, Object>> allRows = fetchHttpInputRows(cfg, 0);
        for (int i = 0; i < allRows.size(); i += batchSize) {
            List<Map<String, Object>> batch = new ArrayList<>(allRows.subList(i, Math.min(i + batchSize, allRows.size())));
            long bytes = batch.size() * 64L;
            limiter.acquire(batch.size(), bytes);
            clusterMonitorService.recordThroughput(batch.size(), bytes);
            consumer.accept(batch);
        }
    }

    private List<Map<String, Object>> buildMockHttpRows(String url) {
        String lower = url.toLowerCase();
        List<Map<String, Object>> rows = new ArrayList<>();
        if (lower.contains("dirty")) {
            rows.add(new LinkedHashMap<>(Map.of(
                    "order_id", "API-1001", "channel_code", "APP", "pay_amt", 299.5,
                    "payload_json", "{\"customer\":{\"name\":\"Alice\",\"city\":\"Shanghai\"},\"items\":[{\"sku\":\"SKU-101\",\"qty\":2}]}")));
            rows.add(new LinkedHashMap<>(Map.of(
                    "order_id", "API-1002", "channel_code", "MINI", "pay_amt", 188.0,
                    "payload_json", "{\"customer\":{\"name\":\"Bob\",\"city\":\"Beijing\"},\"items\":[{\"sku\":\"SKU-202\",\"qty\":1}]}")));
            rows.add(new LinkedHashMap<>(Map.of(
                    "order_id", "API-BAD-1", "channel_code", "WEB", "pay_amt", 50.0,
                    "payload_json", "{malformed_json_payload")));
            return rows;
        }
        if (lower.contains("users")) {
            rows.add(new LinkedHashMap<>(Map.of("user_id", "U-001", "user_name", "Zhang San", "tier", "VIP", "profile_json", "{\"city\":\"Shenzhen\",\"age\":31}")));
            rows.add(new LinkedHashMap<>(Map.of("user_id", "U-002", "user_name", "Li Si", "tier", "NORMAL", "profile_json", "{\"city\":\"Hangzhou\",\"age\":26}")));
            rows.add(new LinkedHashMap<>(Map.of("user_id", "U-003", "user_name", "Wang Wu", "tier", "VIP", "profile_json", "{\"city\":\"Shanghai\",\"age\":35}")));
            return rows;
        }
        rows.add(new LinkedHashMap<>(Map.of(
                "order_id", "API-2001", "channel_code", "APP", "pay_amt", 320.0,
                "payload_json", "{\"customer\":{\"name\":\"Alice\",\"city\":\"Shanghai\"},\"items\":[{\"sku\":\"SKU-101\",\"qty\":2}]}")));
        rows.add(new LinkedHashMap<>(Map.of(
                "order_id", "API-2002", "channel_code", "MINI", "pay_amt", 159.0,
                "payload_json", "{\"customer\":{\"name\":\"Bob\",\"city\":\"Beijing\"},\"items\":[{\"sku\":\"SKU-202\",\"qty\":1}]}")));
        rows.add(new LinkedHashMap<>(Map.of(
                "order_id", "API-2003", "channel_code", "WEB", "pay_amt", 480.0,
                "payload_json", "{\"customer\":{\"name\":\"Carol\",\"city\":\"Guangzhou\"},\"items\":[{\"sku\":\"SKU-303\",\"qty\":3}]}")));
        return rows;
    }

    private Map<String, Object> jsonNodeToRow(JsonNode node) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> it = node.fields();
            while (it.hasNext()) {
                var en = it.next();
                row.put(en.getKey(), unwrapJsonScalar(en.getValue()));
            }
        } else {
            row.put("value", unwrapJsonScalar(node));
        }
        return row;
    }

    private JsonNode navigateJsonNode(JsonNode root, String path) {
        if (root == null || path == null || path.isBlank()) return root;
        String normalized = path.trim();
        if (normalized.startsWith("$.")) normalized = normalized.substring(2);
        else if (normalized.startsWith("$")) normalized = normalized.substring(1);
        normalized = normalized.replaceAll("\\[(\\d+)\\]", ".$1");
        JsonNode curr = root;
        for (String seg : normalized.split("\\.")) {
            if (seg.isBlank()) continue;
            if (curr == null || curr.isMissingNode() || curr.isNull()) return null;
            if (curr.isArray() && seg.matches("\\d+")) {
                curr = curr.get(Integer.parseInt(seg));
            } else {
                curr = curr.get(seg);
            }
        }
        return curr;
    }

    private Object extractJsonPath(JsonNode root, String path) {
        return unwrapJsonScalar(navigateJsonNode(root, path));
    }

    private Object unwrapJsonScalar(JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) return null;
        if (n.isTextual()) return n.asText();
        if (n.isIntegralNumber()) return n.asLong();
        if (n.isFloatingPointNumber()) return n.asDouble();
        if (n.isBoolean()) return n.asBoolean();
        return n.toString();
    }

    private String resolveJsonTargetField(Map<String, Object> ext) {
        String tgt = str(ext.get("targetField"));
        if (!tgt.isBlank()) return tgt;
        String path = str(ext.get("path"));
        return path.replaceAll("^\\$\\.?", "").replaceAll("[^a-zA-Z0-9_]", "_");
    }

    private void writeOutputBatch(
            String stepId, String type, Map<String, Object> cfg,
            List<Map<String, Object>> rows, MutableMetrics m,
            Set<String> preparedTargets, Map<String, List<String>> targetColumnsMap, AtomicLong globalWritten) throws Exception {

        if (rows.isEmpty()) return;
        m.readRows.addAndGet(rows.size());
        String dsCode = str(cfg.getOrDefault("datasourceCode", "ds_local_duckdb"));
        String targetTable = str(cfg.get("targetTable"));
        if (targetTable.isBlank()) {
            throw new IllegalArgumentException("输出算子 [" + m.stepName + "] 未配置目标表名");
        }
        String writeMode = "ERROR_OUTPUT".equals(type) ? "FULL" : str(cfg.getOrDefault("writeMode", "FULL")).toUpperCase();
        String pkCol = str(cfg.get("primaryKeyCol"));

        String engine = datasourceService.loadEngineType(dsCode);
        DatasourceConfig dsCfg = datasourceService.loadDecryptedConfig(dsCode);
        Set<String> batchColSet = new LinkedHashSet<>();
        for (Map<String, Object> r : rows) batchColSet.addAll(r.keySet());
        List<String> batchColumns = new ArrayList<>(batchColSet);

        try (Connection conn = openConnection(engine, dsCfg)) {
            if (preparedTargets.add(stepId)) {
                prepareAndEvolveTarget(conn, engine, targetTable, batchColumns, rows.get(0), writeMode, pkCol);
                targetColumnsMap.put(stepId, new ArrayList<>(batchColumns));
            } else {
                // 多流合并或后续批次出现新列时自动 Schema Evolution
                List<String> knownCols = targetColumnsMap.computeIfAbsent(stepId, k -> new ArrayList<>(batchColumns));
                Set<String> knownLower = new HashSet<>();
                knownCols.forEach(c -> knownLower.add(c.toLowerCase()));
                for (String col : batchColumns) {
                    if (knownLower.add(col.toLowerCase())) {
                        try (Statement stmt = conn.createStatement()) {
                            Object sampleVal = rows.stream().map(r -> r.get(col)).filter(v -> v != null).findFirst().orElse(null);
                            stmt.execute("ALTER TABLE " + targetTable + " ADD COLUMN " + col + " " + inferSqlType(sampleVal));
                        }
                        knownCols.add(col);
                    }
                }
            }
            List<String> columns = targetColumnsMap.getOrDefault(stepId, batchColumns);

            boolean isDuckDb = "duckdb".equalsIgnoreCase(engine);
            if (isDuckDb && !"UPSERT".equals(writeMode)) {
                String schema = targetTable.contains(".") ? targetTable.substring(0, targetTable.indexOf('.')) : "main";
                String table = targetTable.contains(".") ? targetTable.substring(targetTable.indexOf('.') + 1) : targetTable;
                DuckDBConnection duckConn = conn.unwrap(DuckDBConnection.class);
                try (DuckDBAppender appender = duckConn.createAppender(schema, table)) {
                    for (Map<String, Object> row : rows) {
                        appender.beginRow();
                        for (String col : columns) {
                            appendDuckValue(appender, row.get(col));
                        }
                        appender.endRow();
                    }
                    appender.flush();
                }
            } else {
                String sql = buildDialectInsertSql(engine, targetTable, columns, writeMode, pkCol);
                conn.setAutoCommit(false);
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    for (Map<String, Object> row : rows) {
                        for (int i = 0; i < columns.size(); i++) {
                            ps.setObject(i + 1, row.get(columns.get(i)));
                        }
                        ps.addBatch();
                    }
                    ps.executeBatch();
                    conn.commit();
                }
            }
        }
        m.writtenRows.addAndGet(rows.size());
        if ("TABLE_OUTPUT".equals(type)) {
            globalWritten.addAndGet(rows.size());
        }
    }

    /**
     * 建表 + SeaTunnel 风格 Schema Evolution（表结构自动补列）。
     */
    private void prepareAndEvolveTarget(
            Connection conn, String engine, String targetTable,
            List<String> columns, Map<String, Object> sample, String writeMode, String pkCol) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            if ("duckdb".equalsIgnoreCase(engine) && targetTable.contains(".")) {
                stmt.execute("CREATE SCHEMA IF NOT EXISTS " + targetTable.substring(0, targetTable.indexOf('.')));
            }
            if ("FULL".equals(writeMode)) {
                stmt.execute("DROP TABLE IF EXISTS " + targetTable);
            }
            List<String> defs = new ArrayList<>();
            for (String col : columns) {
                String def = col + " " + inferSqlType(sample.get(col));
                if ("UPSERT".equals(writeMode) && col.equalsIgnoreCase(pkCol)) {
                    def += " PRIMARY KEY";
                }
                defs.add(def);
            }
            stmt.execute("CREATE TABLE IF NOT EXISTS " + targetTable + " (" + String.join(", ", defs) + ")");

            // Schema Evolution：检查已有表缺失的新列，自动 ALTER TABLE ADD COLUMN
            if (!"FULL".equals(writeMode)) {
                Set<String> existingCols = new HashSet<>();
                try (ResultSet rs = stmt.executeQuery("SELECT * FROM " + targetTable + " LIMIT 0")) {
                    ResultSetMetaData meta = rs.getMetaData();
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        existingCols.add(meta.getColumnLabel(i).toLowerCase());
                    }
                }
                for (String col : columns) {
                    if (!existingCols.contains(col.toLowerCase())) {
                        stmt.execute("ALTER TABLE " + targetTable + " ADD COLUMN " + col + " " + inferSqlType(sample.get(col)));
                        log.info("Schema evolution: added column {} to {}", col, targetTable);
                    }
                }
            }
        }
    }

    /**
     * 方言原生幂等 UPSERT（彻底规避 DELETE+INSERT 在多线程 MySQL/PG 下的死锁）。
     */
    private String buildDialectInsertSql(String engine, String targetTable, List<String> cols, String writeMode, String pkCol) {
        String placeholders = String.join(", ", cols.stream().map(c -> "?").toList());
        String base = "INSERT INTO " + targetTable + " (" + String.join(", ", cols) + ") VALUES (" + placeholders + ")";
        if (!"UPSERT".equals(writeMode) || pkCol.isBlank()) {
            return base;
        }
        List<String> nonPk = cols.stream().filter(c -> !c.equalsIgnoreCase(pkCol)).toList();
        if (nonPk.isEmpty()) return base;

        String lower = engine == null ? "" : engine.toLowerCase();
        if (lower.contains("mysql") || lower.contains("doris") || lower.contains("starrocks")) {
            String updates = String.join(", ", nonPk.stream().map(c -> c + " = VALUES(" + c + ")").toList());
            return base + " ON DUPLICATE KEY UPDATE " + updates;
        }
        // PostgreSQL / DuckDB 原生 ON CONFLICT DO UPDATE
        String updates = String.join(", ", nonPk.stream().map(c -> c + " = EXCLUDED." + c).toList());
        return base + " ON CONFLICT (" + pkCol + ") DO UPDATE SET " + updates;
    }

    private String buildInputSql(Map<String, Object> cfg) {
        String customSql = str(cfg.get("customSql"));
        if (!customSql.isBlank()) {
            return customSql.replaceAll(";+\\s*$", "");
        }
        String table = str(cfg.get("tableName"));
        if (table.isBlank()) {
            throw new IllegalArgumentException("表输入算子未配置源表或自定义 SQL");
        }
        String where = str(cfg.get("whereClause"));
        return "SELECT * FROM " + table + (where.isBlank() ? "" : " WHERE " + where);
    }

    private Connection openConnection(String engine, DatasourceConfig cfg) throws SQLException {
        if ("duckdb".equalsIgnoreCase(engine)) {
            String url = cfg == null ? null : cfg.getJdbcUrl();
            if (url == null || url.isBlank() || url.endsWith("dmp_dw.duckdb")) {
                return duckDbConfig.openConnection();
            }
            return DriverManager.getConnection(url);
        }
        if (cfg.getUsername() == null || cfg.getUsername().isBlank()) {
            return DriverManager.getConnection(cfg.getJdbcUrl());
        }
        return DriverManager.getConnection(cfg.getJdbcUrl(), cfg.getUsername(), cfg.getPassword() == null ? "" : cfg.getPassword());
    }

    private void appendDuckValue(DuckDBAppender appender, Object val) throws SQLException {
        if (val == null) appender.append((String) null);
        else if (val instanceof Integer v) appender.append(v);
        else if (val instanceof Long v) appender.append(v);
        else if (val instanceof Double v) appender.append(v);
        else if (val instanceof Float v) appender.append(v);
        else if (val instanceof Boolean v) appender.append(v);
        else if (val instanceof java.math.BigDecimal v) appender.append(v.doubleValue());
        else appender.append(String.valueOf(val));
    }

    private void routeToDownstream(
            String fromId,
            Map<String, List<Map<String, Object>>> outEdgesMap,
            Map<String, List<Map<String, Object>>> buffers,
            List<Map<String, Object>> mainOut,
            List<Map<String, Object>> falseOut,
            List<Map<String, Object>> errOut,
            Set<String> allowedIds) {
        for (Map<String, Object> edge : outEdgesMap.getOrDefault(fromId, List.of())) {
            String to = str(edge.get("to"));
            if (allowedIds != null && !allowedIds.contains(to)) continue;
            String hopType = str(edge.getOrDefault("hopType", "MAIN")).toUpperCase();
            List<Map<String, Object>> payload = switch (hopType) {
                case "FALSE" -> falseOut;
                case "ERROR" -> errOut;
                default -> mainOut;
            };
            if (!payload.isEmpty()) {
                buffers.computeIfAbsent(to, k -> new ArrayList<>()).addAll(payload);
            }
        }
    }

    private void collectAncestors(String targetId, List<Map<String, Object>> edges, Set<String> visited) {
        if (!visited.add(targetId)) return;
        for (Map<String, Object> e : edges) {
            if (targetId.equals(str(e.get("to")))) {
                collectAncestors(str(e.get("from")), edges, visited);
            }
        }
    }

    private Map<String, List<Map<String, Object>>> buildOutEdges(List<Map<String, Object>> edges) {
        Map<String, List<Map<String, Object>>> map = new HashMap<>();
        for (Map<String, Object> e : edges) {
            map.computeIfAbsent(str(e.get("from")), k -> new ArrayList<>()).add(e);
        }
        return map;
    }

    private List<String> topoSort(List<Map<String, Object>> nodes, List<Map<String, Object>> edges) {
        Map<String, Integer> indeg = new LinkedHashMap<>();
        Map<String, List<String>> adj = new HashMap<>();
        for (Map<String, Object> n : nodes) {
            String id = str(n.get("id"));
            indeg.put(id, 0);
            adj.put(id, new ArrayList<>());
        }
        for (Map<String, Object> e : edges) {
            String f = str(e.get("from"));
            String t = str(e.get("to"));
            if (indeg.containsKey(f) && indeg.containsKey(t)) {
                adj.get(f).add(t);
                indeg.put(t, indeg.get(t) + 1);
            }
        }
        List<String> q = new ArrayList<>();
        for (var en : indeg.entrySet()) if (en.getValue() == 0) q.add(en.getKey());
        List<String> topo = new ArrayList<>();
        while (!q.isEmpty()) {
            String curr = q.remove(0);
            topo.add(curr);
            for (String nxt : adj.get(curr)) {
                int d = indeg.get(nxt) - 1;
                indeg.put(nxt, d);
                if (d == 0) q.add(nxt);
            }
        }
        if (topo.size() < nodes.size()) {
            throw new IllegalArgumentException("ETL 转换画布存在环路，请检查连线");
        }
        return topo;
    }

    private String inferSqlType(Object sample) {
        if (sample instanceof Integer || sample instanceof Long) return "BIGINT";
        if (sample instanceof Float || sample instanceof Double || sample instanceof java.math.BigDecimal) return "DOUBLE";
        if (sample instanceof Boolean) return "BOOLEAN";
        if (sample instanceof java.sql.Date || sample instanceof java.time.LocalDate) return "DATE";
        if (sample instanceof java.sql.Timestamp || sample instanceof java.time.LocalDateTime) return "TIMESTAMP";
        return "VARCHAR(512)";
    }

    private double toDouble(Object v) {
        if (v == null) return 0.0;
        if (v instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(v).trim());
        } catch (Exception e) {
            return 0.0;
        }
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
