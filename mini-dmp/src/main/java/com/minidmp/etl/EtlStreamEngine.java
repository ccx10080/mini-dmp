package com.minidmp.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.cdc.CdcEngineService;
import com.minidmp.cluster.ClusterMonitorService;
import com.minidmp.cluster.TokenBucketRateLimiter;
import com.minidmp.config.DuckDbConfig;
import com.minidmp.datasource.DatasourceService;
import com.minidmp.datasource.model.DatasourceConfig;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.duckdb.DuckDBAppender;
import org.duckdb.DuckDBConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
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
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 流批一体微批 DAG 执行引擎（融合 Kettle + DataX + SeaTunnel + DataY FlowFile 理念）：
 * - 统一数据帧（DataBatch + DataRecord + RowKind）：批读取与 CDC 实时变更共用同一条算子管道
 * - 读写异步解耦与有界背压队列（BoundedChannel）：Source 生产线程与 Transform/Sink 消费线程并发流转，队列满自动背压
 * - 支持 CDC_INPUT 算子直连底层 MySQL Binlog / PG 逻辑复制 / Oracle LogMiner / 模拟器，并在 TABLE_OUTPUT 自动按 RowKind 执行有序 UPSERT 与 DELETE
 * - 保留 True / False 双路条件分流、红色 Error Hop 脏数据隔离、errorLimit 熔断、令牌桶限速、Schema Evolution 与方言原生 UPSERT
 */
@Service
public class EtlStreamEngine {

    private static final Logger log = LoggerFactory.getLogger(EtlStreamEngine.class);
    private static final int MAX_STATE_KEYS = 500_000;
    private static final int MAX_LOOKUP_ROWS = 200_000;
    private static final int MAX_ERROR_SAMPLES = 50;
    private static final int DEFAULT_CHANNEL_CAPACITY = 16;
    private volatile Path exportSandboxDir = Path.of("./data/exports").toAbsolutePath().normalize();

    private final DatasourceService datasourceService;
    private final DuckDbConfig duckDbConfig;
    private final ClusterMonitorService clusterMonitorService;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private CdcEngineService cdcEngineService;
    private EtlCheckpointService checkpointService;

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

    @Autowired(required = false)
    public void setCdcEngineService(CdcEngineService cdcEngineService) {
        this.cdcEngineService = cdcEngineService;
    }

    @Autowired(required = false)
    public void setCheckpointService(EtlCheckpointService checkpointService) {
        this.checkpointService = checkpointService;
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
            String compiledSql,
            Map<String, Object> runtimeStats
    ) {
        public ExecutionOutcome(
                String status,
                long totalReadRows,
                long totalWrittenRows,
                long totalErrorRows,
                long durationMs,
                String message,
                List<EtlModels.StepMetrics> stepMetrics,
                List<Map<String, Object>> errorSamples,
                String engineUsed,
                String compiledSql) {
            this(status, totalReadRows, totalWrittenRows, totalErrorRows, durationMs, message,
                    stepMetrics, errorSamples, engineUsed, compiledSql, Map.of());
        }
    }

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
            } else if ("CDC_INPUT".equals(type)) {
                List<Map<String, Object>> rows = readCdcInputPreview(cfg, safeLimit);
                m.readRows.addAndGet(rows.size());
                m.writtenRows.addAndGet(rows.size());
                mainOut.addAll(rows);
            } else if ("KAFKA_INPUT".equals(type)) {
                List<Map<String, Object>> rows = readKafkaInputPreview(cfg, safeLimit);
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
            } else if (isInputType(type)) {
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

    public ExecutionOutcome execute(
            Map<String, Object> graph,
            int batchSize,
            long maxRowsPerSec,
            long maxBytesPerSec,
            long maxErrorRecords,
            double maxErrorPct) {
        return executeWithCheckpoint(null, graph, batchSize, maxRowsPerSec, maxBytesPerSec, maxErrorRecords, maxErrorPct);
    }

    @SuppressWarnings("unchecked")
    public ExecutionOutcome executeWithCheckpoint(
            String transformCode,
            Map<String, Object> graph,
            int batchSize,
            long maxRowsPerSec,
            long maxBytesPerSec,
            long maxErrorRecords,
            double maxErrorPct) {

        long startMs = System.currentTimeMillis();
        int safeBatch = Math.max(1, Math.min(batchSize <= 0 ? 2000 : batchSize, 20000));
        int channelCapacity = graph.get("channelCapacity") instanceof Number n
                ? Math.max(1, Math.min(n.intValue(), 256))
                : DEFAULT_CHANNEL_CAPACITY;
        long consumerDelayMs = graph.get("consumerDelayMs") instanceof Number n
                ? Math.max(0L, Math.min(n.longValue(), 5000L))
                : 0L;
        long flushIntervalMs = graph.get("flushIntervalMs") instanceof Number n
                ? Math.max(0L, Math.min(n.longValue(), 60_000L))
                : 0L;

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
        AtomicLong changelogInserts = new AtomicLong(0);
        AtomicLong changelogUpdates = new AtomicLong(0);
        AtomicLong changelogDeletes = new AtomicLong(0);
        AtomicLong flushCount = new AtomicLong(0);
        AtomicLong timeTriggeredFlushes = new AtomicLong(0);
        AtomicLong sizeTriggeredFlushes = new AtomicLong(0);
        AtomicBoolean checkpointPersisted = new AtomicBoolean(false);
        AtomicReference<String> lastCheckpointOffset = new AtomicReference<>("");
        List<Map<String, Object>> channelStatsList = new ArrayList<>();

        Set<String> preparedTargets = new HashSet<>();
        Map<String, List<String>> targetColumnsMap = new HashMap<>();
        List<Map<String, Object>> errorSamples = new ArrayList<>();

        // 维护有状态算子与维表查询的跨批次状态（带 OOM 护栏）
        Map<String, Set<String>> uniqueStates = new HashMap<>();
        Map<String, Map<String, Map<String, Object>>> groupStates = new HashMap<>();
        Map<String, Map<String, Map<String, Object>>> lookupCaches = new HashMap<>();
        Map<String, List<Map<String, Object>>> fileOutputBuffers = new LinkedHashMap<>();

        String status = "SUCCESS";
        String message = "流批一体微批转换执行完成";

        try {
            List<String> inputNodeIds = topo.stream()
                    .filter(id -> isInputType(str(nodeMap.get(id).get("type"))))
                    .toList();
            if (inputNodeIds.isEmpty()) {
                throw new IllegalArgumentException("画布中缺少输入算子（TABLE_INPUT / FILE_INPUT / HTTP_INPUT / CDC_INPUT / KAFKA_INPUT）");
            }

            // 以每个输入源为驱动，通过 BoundedChannel 异步解耦 Source 生产与 Transform/Sink 消费
            for (String inputId : inputNodeIds) {
                Map<String, Object> inputNode = nodeMap.get(inputId);
                String inputType = str(inputNode.get("type")).toUpperCase();
                Map<String, Object> inputCfg = (Map<String, Object>) inputNode.getOrDefault("cfg", Map.of());
                MutableMetrics inMetric = metrics.get(inputId);
                inMetric.status = "RUNNING";

                int nodeChanCap = inputCfg.get("channelCapacity") instanceof Number n
                        ? Math.max(1, Math.min(n.intValue(), 256))
                        : channelCapacity;
                long nodeFlushIntervalMs = inputCfg.get("flushIntervalMs") instanceof Number n
                        ? Math.max(0L, Math.min(n.longValue(), 60_000L))
                        : flushIntervalMs;

                // 若关联了持久化 Checkpoint 表且算子未显式覆盖 lastOffset，自动断点续传
                String resumedOffset = str(inputCfg.get("lastOffset"));
                if (resumedOffset.isBlank() && transformCode != null && !transformCode.isBlank()
                        && checkpointService != null
                        && ("CDC_INPUT".equals(inputType) || "KAFKA_INPUT".equals(inputType))) {
                    resumedOffset = checkpointService.getCheckpointOffset(transformCode, inputId);
                }
                final String startOffset = resumedOffset;

                BoundedChannel channel = new BoundedChannel(inputId + ":" + inputType, nodeChanCap);
                AtomicBoolean aborted = new AtomicBoolean(false);
                AtomicReference<Throwable> producerError = new AtomicReference<>();
                AtomicReference<String> sourceLastOffset = new AtomicReference<>(startOffset);

                DataBatchProducer emitter = batch -> {
                    if (aborted.get()) return;
                    if (!batch.checkpointOffset().isBlank()) {
                        sourceLastOffset.set(batch.checkpointOffset());
                    }
                    channel.put(batch);
                };

                Thread producerThread = new Thread(() -> {
                    try {
                        switch (inputType) {
                            case "FILE_INPUT" -> streamFileInput(inputId, inputCfg, safeBatch, limiter, emitter, aborted);
                            case "HTTP_INPUT" -> streamHttpInput(inputId, inputCfg, safeBatch, limiter, emitter, aborted);
                            case "CDC_INPUT" -> streamCdcInput(inputId, inputCfg, startOffset, safeBatch, limiter, emitter, aborted);
                            case "KAFKA_INPUT" -> streamKafkaInput(inputId, inputCfg, startOffset, safeBatch, limiter, emitter, aborted);
                            default -> streamTableInput(inputId, inputCfg, safeBatch, limiter, emitter, aborted);
                        }
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        if (!aborted.get()) {
                            producerError.compareAndSet(null, ie);
                        }
                    } catch (Throwable t) {
                        producerError.compareAndSet(null, t);
                    } finally {
                        if (!aborted.get()) {
                            try {
                                channel.put(DataBatch.eof(inputId, sourceLastOffset.get()));
                            } catch (InterruptedException ignored) {
                                Thread.currentThread().interrupt();
                            }
                        }
                    }
                }, "etl-source-" + inputId);
                producerThread.setDaemon(true);
                producerThread.start();

                long sourceIns = 0, sourceUpd = 0, sourceDel = 0, sourceBatches = 0, sourceRows = 0;
                try {
                    List<DataRecord> pendingWindow = new ArrayList<>();
                    String pendingOffset = "";
                    long windowStartMs = System.currentTimeMillis();

                    while (true) {
                        DataBatch dataBatch;
                        if (nodeFlushIntervalMs > 0) {
                            long elapsed = System.currentTimeMillis() - windowStartMs;
                            long waitMs = Math.max(5L, nodeFlushIntervalMs - elapsed);
                            dataBatch = channel.poll(waitMs);
                        } else {
                            dataBatch = channel.take();
                        }

                        boolean eofReached = (dataBatch != null && dataBatch.endOfStream());
                        if (dataBatch != null && !eofReached) {
                            if (!dataBatch.records().isEmpty()) {
                                if (pendingWindow.isEmpty()) {
                                    windowStartMs = System.currentTimeMillis();
                                }
                                pendingWindow.addAll(dataBatch.records());
                            }
                            if (!dataBatch.checkpointOffset().isBlank()) {
                                pendingOffset = dataBatch.checkpointOffset();
                            }
                        } else if (eofReached && !dataBatch.checkpointOffset().isBlank()) {
                            pendingOffset = dataBatch.checkpointOffset();
                            lastCheckpointOffset.set(pendingOffset);
                        }

                        boolean sizeReached = pendingWindow.size() >= safeBatch;
                        boolean timeReached = nodeFlushIntervalMs > 0
                                && !pendingWindow.isEmpty()
                                && (System.currentTimeMillis() - windowStartMs) >= nodeFlushIntervalMs;
                        boolean immediateFlush = nodeFlushIntervalMs <= 0 && !pendingWindow.isEmpty();
                        boolean shouldFlush = !pendingWindow.isEmpty() && (eofReached || sizeReached || timeReached || immediateFlush);

                        if (shouldFlush) {
                            if (consumerDelayMs > 0) {
                                Thread.sleep(consumerDelayMs);
                            }
                            List<DataRecord> records = new ArrayList<>(pendingWindow);
                            pendingWindow.clear();
                            windowStartMs = System.currentTimeMillis();

                            flushCount.incrementAndGet();
                            if (sizeReached) {
                                sizeTriggeredFlushes.incrementAndGet();
                            } else if (timeReached) {
                                timeTriggeredFlushes.incrementAndGet();
                            }

                            sourceBatches++;
                            sourceRows += records.size();
                            inMetric.readRows.addAndGet(records.size());
                            inMetric.writtenRows.addAndGet(records.size());
                            globalRead.addAndGet(records.size());

                            for (DataRecord rec : records) {
                                switch (rec.kind()) {
                                    case INSERT -> {
                                        changelogInserts.incrementAndGet();
                                        sourceIns++;
                                    }
                                    case UPDATE_AFTER -> {
                                        changelogUpdates.incrementAndGet();
                                        sourceUpd++;
                                    }
                                    case DELETE -> {
                                        changelogDeletes.incrementAndGet();
                                        sourceDel++;
                                    }
                                    default -> {
                                    }
                                }
                            }
                            if (!pendingOffset.isBlank()) {
                                lastCheckpointOffset.set(pendingOffset);
                            }

                            Map<String, List<DataRecord>> batchBuffers = new HashMap<>();
                            routeRecordsToDownstream(inputId, outEdgesMap, batchBuffers, records, List.of(), List.of(), null);

                            // 按拓扑序在当前微批内流转算子链与 RowKind-aware Sink
                            for (String stepId : topo) {
                                if (stepId.equals(inputId)) continue;
                                List<DataRecord> inRecs = batchBuffers.get(stepId);
                                if (inRecs == null || inRecs.isEmpty()) continue;

                                Map<String, Object> node = nodeMap.get(stepId);
                                String type = str(node.get("type")).toUpperCase();
                                Map<String, Object> cfg = (Map<String, Object>) node.getOrDefault("cfg", Map.of());
                                MutableMetrics m = metrics.get(stepId);
                                m.status = "RUNNING";

                                if ("GROUP_BY".equals(type)) {
                                    List<Map<String, Object>> activeRows = inRecs.stream()
                                            .filter(r -> !r.kind().isRetract())
                                            .map(DataRecord::fields)
                                            .toList();
                                    accumulateGroupBy(cfg, activeRows, m, groupStates.computeIfAbsent(stepId, k -> new LinkedHashMap<>()));
                                    continue;
                                }

                                if ("TABLE_OUTPUT".equals(type) || "ERROR_OUTPUT".equals(type)) {
                                    writeOutputRecordBatch(stepId, type, cfg, inRecs, m, preparedTargets, targetColumnsMap, globalWritten);
                                    continue;
                                }

                                if ("FILE_OUTPUT".equals(type)) {
                                    List<Map<String, Object>> activeRows = inRecs.stream()
                                            .filter(r -> !r.kind().isRetract())
                                            .map(DataRecord::fields)
                                            .toList();
                                    m.readRows.addAndGet(activeRows.size());
                                    fileOutputBuffers.computeIfAbsent(stepId, k -> new ArrayList<>()).addAll(activeRows);
                                    continue;
                                }

                                List<DataRecord> mainOut = new ArrayList<>();
                                List<DataRecord> falseOut = new ArrayList<>();
                                List<DataRecord> errOut = new ArrayList<>();
                                processRecordBatch(stepId, type, str(node.get("title")), cfg, inRecs, mainOut, falseOut, errOut, m,
                                        uniqueStates.computeIfAbsent(stepId, k -> new HashSet<>()),
                                        groupStates.computeIfAbsent(stepId, k -> new LinkedHashMap<>()),
                                        lookupCaches,
                                        false);

                                if (!errOut.isEmpty()) {
                                    for (DataRecord er : errOut) {
                                        if (errorSamples.size() < MAX_ERROR_SAMPLES) errorSamples.add(er.fields());
                                    }
                                    globalErrors.addAndGet(errOut.size());
                                    checkErrorLimit(globalRead.get(), globalErrors.get(), maxErrorRecords, maxErrorPct);
                                }
                                routeRecordsToDownstream(stepId, outEdgesMap, batchBuffers, mainOut, falseOut, errOut, null);
                            }
                        }

                        if (eofReached) {
                            break;
                        }
                    }
                } catch (Exception consumerEx) {
                    aborted.set(true);
                    producerThread.interrupt();
                    throw consumerEx;
                } finally {
                    try {
                        producerThread.join(5000);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                    channelStatsList.add(channel.statsMap());
                }

                Throwable pErr = producerError.get();
                if (pErr != null) {
                    if (pErr instanceof Exception ex) throw ex;
                    throw new RuntimeException(pErr);
                }

                String committedOff = sourceLastOffset.get();
                // 若 CDC_INPUT 绑定了注册通道，且下游 Sink 全部成功，提交位点到 dmp_cdc_stream
                if ("CDC_INPUT".equals(inputType) && cdcEngineService != null) {
                    String boundStream = str(inputCfg.get("streamCode"));
                    if (!boundStream.isBlank() && !committedOff.isBlank() && !Boolean.FALSE.equals(inputCfg.get("commitOffset"))) {
                        cdcEngineService.commitExternalOffset(boundStream, committedOff, sourceIns, sourceUpd, sourceDel);
                    }
                }

                // 持久化位点与运行时指标到独立 Checkpoint 状态表（dmp_etl_checkpoint）
                if (transformCode != null && !transformCode.isBlank() && checkpointService != null
                        && ("CDC_INPUT".equals(inputType) || "KAFKA_INPUT".equals(inputType))) {
                    long bpEvents = channel.statsMap().get("backpressureEvents") instanceof Number n ? n.longValue() : 0L;
                    checkpointService.recordCheckpoint(
                            transformCode, inputId, inputType, committedOff,
                            sourceBatches, sourceRows, sourceIns, sourceUpd, sourceDel, bpEvents, "ACTIVE");
                    checkpointPersisted.set(true);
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

                Map<String, List<DataRecord>> tailBuffers = new HashMap<>();
                List<DataRecord> aggRecs = aggOut.stream().map(DataRecord::insert).toList();
                routeRecordsToDownstream(stepId, outEdgesMap, tailBuffers, aggRecs, List.of(), List.of(), null);
                for (String downId : topo) {
                    List<DataRecord> recs = tailBuffers.get(downId);
                    if (recs == null || recs.isEmpty()) continue;
                    Map<String, Object> downNode = nodeMap.get(downId);
                    String dType = str(downNode.get("type")).toUpperCase();
                    Map<String, Object> dCfg = (Map<String, Object>) downNode.getOrDefault("cfg", Map.of());
                    MutableMetrics dm = metrics.get(downId);
                    if ("TABLE_OUTPUT".equals(dType) || "ERROR_OUTPUT".equals(dType)) {
                        writeOutputRecordBatch(downId, dType, dCfg, recs, dm, preparedTargets, targetColumnsMap, globalWritten);
                    } else if ("FILE_OUTPUT".equals(dType)) {
                        List<Map<String, Object>> rows = recs.stream().map(DataRecord::fields).toList();
                        dm.readRows.addAndGet(rows.size());
                        fileOutputBuffers.computeIfAbsent(downId, k -> new ArrayList<>()).addAll(rows);
                    } else {
                        List<DataRecord> mo = new ArrayList<>(), fo = new ArrayList<>(), eo = new ArrayList<>();
                        processRecordBatch(downId, dType, str(downNode.get("title")), dCfg, recs, mo, fo, eo, dm,
                                uniqueStates.computeIfAbsent(downId, k -> new HashSet<>()), new LinkedHashMap<>(), lookupCaches, false);
                        routeRecordsToDownstream(downId, outEdgesMap, tailBuffers, mo, fo, eo, null);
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

        Map<String, Object> runtimeStats = new LinkedHashMap<>();
        runtimeStats.put("engineMode", "UNIFIED_STREAM_BATCH");
        runtimeStats.put("channelCapacity", channelCapacity);
        runtimeStats.put("flushIntervalMs", flushIntervalMs);
        runtimeStats.put("flushCount", flushCount.get());
        runtimeStats.put("timeTriggeredFlushes", timeTriggeredFlushes.get());
        runtimeStats.put("sizeTriggeredFlushes", sizeTriggeredFlushes.get());
        runtimeStats.put("checkpointPersisted", checkpointPersisted.get());
        runtimeStats.put("channels", channelStatsList);
        runtimeStats.put("lastCheckpointOffset", lastCheckpointOffset.get());
        runtimeStats.put("changelogCounts", Map.of(
                "insert", changelogInserts.get(),
                "update", changelogUpdates.get(),
                "delete", changelogDeletes.get()
        ));

        return new ExecutionOutcome(status, globalRead.get(), globalWritten.get(), globalErrors.get(),
                costMs, message, stepMetrics, errorSamples, "LOCAL_STREAM", "", runtimeStats);
    }

    private boolean isInputType(String type) {
        return "TABLE_INPUT".equalsIgnoreCase(type)
                || "FILE_INPUT".equalsIgnoreCase(type)
                || "HTTP_INPUT".equalsIgnoreCase(type)
                || "CDC_INPUT".equalsIgnoreCase(type)
                || "KAFKA_INPUT".equalsIgnoreCase(type);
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

    /**
     * 保留 RowKind 语义的统一算子执行入口：
     * - 对普通 INSERT / UPDATE_AFTER 记录执行完整转换并透传 RowKind 与 offset
     * - 对 CDC DELETE 墓碑记录在 FILTER_ROWS / FORMULA 等算子中安全透传（除非显式开启 filterDeletes=true），防止下游目标表残留脏行
     */
    @SuppressWarnings("unchecked")
    private void processRecordBatch(
            String stepId, String type, String stepName, Map<String, Object> cfg,
            List<DataRecord> input,
            List<DataRecord> mainOut,
            List<DataRecord> falseOut,
            List<DataRecord> errOut,
            MutableMetrics m,
            Set<String> uniqueState,
            Map<String, Map<String, Object>> groupState,
            Map<String, Map<String, Map<String, Object>>> lookupCaches,
            boolean isPreview) {

        m.readRows.addAndGet(input.size());
        switch (type) {
            case "SELECT_VALUES" -> {
                List<Map<String, Object>> fields = (List<Map<String, Object>>) cfg.getOrDefault("fields", List.of());
                for (DataRecord rec : input) {
                    Map<String, Object> row = rec.fields();
                    if (fields.isEmpty()) {
                        mainOut.add(rec.copy());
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
                            Object castVal = (rec.kind().isDelete() && val == null) ? null : castValue(val, castType);
                            out.put(tgt.isBlank() ? src : tgt, castVal);
                        }
                        mainOut.add(rec.withFields(out));
                    } catch (Exception ex) {
                        errOut.add(rec.withFields(withError(row, stepName, "字段转换失败: " + ex.getMessage())));
                    }
                }
            }
            case "FILTER_ROWS" -> {
                String logic = str(cfg.getOrDefault("logic", "AND")).toUpperCase();
                boolean filterDeletes = Boolean.TRUE.equals(cfg.get("filterDeletes"));
                List<Map<String, Object>> conds = (List<Map<String, Object>>) cfg.getOrDefault("conditions", List.of());
                for (DataRecord rec : input) {
                    if (rec.kind().isDelete() && !filterDeletes) {
                        mainOut.add(rec.copy());
                        continue;
                    }
                    boolean pass = evalFilter(rec.fields(), logic, conds);
                    if (pass) {
                        mainOut.add(rec.copy());
                    } else {
                        falseOut.add(rec.copy());
                        errOut.add(rec.withFields(withError(rec.fields(), stepName, "未满足过滤条件")));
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
                for (DataRecord rec : input) {
                    if (rec.kind().isDelete()) {
                        mainOut.add(rec.copy());
                        continue;
                    }
                    Map<String, Object> copy = new LinkedHashMap<>(rec.fields());
                    String raw = copy.get(field) == null ? "" : String.valueOf(copy.get(field));
                    if (lookup.containsKey(raw)) {
                        copy.put(outCol, lookup.get(raw));
                    } else if (defaultVal != null && !defaultVal.isBlank()) {
                        copy.put(outCol, defaultVal);
                    }
                    mainOut.add(rec.withFields(copy));
                }
            }
            case "FORMULA" -> {
                List<Map<String, Object>> formulas = (List<Map<String, Object>>) cfg.getOrDefault("formulas", List.of());
                for (DataRecord rec : input) {
                    if (rec.kind().isDelete()) {
                        mainOut.add(rec.copy());
                        continue;
                    }
                    try {
                        Map<String, Object> copy = new LinkedHashMap<>(rec.fields());
                        for (Map<String, Object> fm : formulas) {
                            String tgt = str(fm.get("targetField"));
                            if (tgt.isBlank()) continue;
                            copy.put(tgt, evalSafeFormula(copy, fm));
                        }
                        mainOut.add(rec.withFields(copy));
                    } catch (Exception ex) {
                        errOut.add(rec.withFields(withError(rec.fields(), stepName, "表达式计算失败: " + ex.getMessage())));
                    }
                }
            }
            case "UNIQUE_ROWS" -> {
                List<String> keys = (List<String>) cfg.getOrDefault("keyFields", List.of());
                for (DataRecord rec : input) {
                    if (rec.kind().isDelete()) {
                        mainOut.add(rec.copy());
                        continue;
                    }
                    Map<String, Object> row = rec.fields();
                    StringBuilder kb = new StringBuilder();
                    for (String k : keys) kb.append(row.get(k)).append('|');
                    String key = kb.toString();
                    if (uniqueState.size() >= MAX_STATE_KEYS) {
                        throw new IllegalStateException("去重算子内存 Key 超过安全上限 (" + MAX_STATE_KEYS + ")，请对亿级大表改用 SQL 下推去重");
                    }
                    if (uniqueState.add(key)) {
                        mainOut.add(rec.copy());
                    } else {
                        errOut.add(rec.withFields(withError(row, stepName, "主键重复已去重: " + key)));
                    }
                }
            }
            case "STREAM_LOOKUP" -> {
                String streamKey = str(cfg.get("streamKey"));
                List<Map<String, Object>> returns = (List<Map<String, Object>>) cfg.getOrDefault("returnFields", List.of());
                Map<String, Map<String, Object>> dimMap = lookupCaches.computeIfAbsent(stepId, k -> loadLookupDimension(cfg));
                for (DataRecord rec : input) {
                    if (rec.kind().isDelete()) {
                        mainOut.add(rec.copy());
                        continue;
                    }
                    Map<String, Object> copy = new LinkedHashMap<>(rec.fields());
                    String k = copy.get(streamKey) == null ? "" : String.valueOf(copy.get(streamKey));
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
                    mainOut.add(rec.withFields(copy));
                }
            }
            case "JSON_EXTRACT" -> {
                String sourceField = str(cfg.get("sourceField"));
                List<Map<String, Object>> extractions = (List<Map<String, Object>>) cfg.getOrDefault("extractions", List.of());
                for (DataRecord rec : input) {
                    if (rec.kind().isDelete()) {
                        mainOut.add(rec.copy());
                        continue;
                    }
                    Map<String, Object> row = rec.fields();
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
                        mainOut.add(rec.withFields(copy));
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
                        mainOut.add(rec.withFields(copy));
                    } catch (Exception ex) {
                        errOut.add(rec.withFields(withError(row, stepName, "JSON 解析失败: " + ex.getMessage())));
                    }
                }
            }
            case "UNION_STREAMS" -> {
                String mode = str(cfg.getOrDefault("mode", "UNION_ALL")).toUpperCase();
                Set<String> allCols = new LinkedHashSet<>();
                for (DataRecord rec : input) allCols.addAll(rec.fields().keySet());
                for (DataRecord rec : input) {
                    Map<String, Object> normalized = new LinkedHashMap<>();
                    for (String col : allCols) normalized.put(col, rec.fields().get(col));
                    if ("UNION_DISTINCT".equals(mode) && !rec.kind().isDelete()) {
                        String sig = normalized.toString();
                        if (uniqueState.size() >= MAX_STATE_KEYS) {
                            throw new IllegalStateException("多流合并去重内存 Key 超过安全上限 (" + MAX_STATE_KEYS + ")");
                        }
                        if (uniqueState.add(sig)) mainOut.add(rec.withFields(normalized));
                    } else {
                        mainOut.add(rec.withFields(normalized));
                    }
                }
            }
            case "GROUP_BY" -> {
                if (isPreview) {
                    List<Map<String, Object>> activeRows = input.stream()
                            .filter(r -> !r.kind().isRetract())
                            .map(DataRecord::fields)
                            .toList();
                    accumulateGroupBy(cfg, activeRows, m, groupState);
                    for (Map<String, Object> agg : finalizeGroupBy(cfg, groupState)) {
                        mainOut.add(DataRecord.insert(agg));
                    }
                }
            }
            default -> {
                for (DataRecord rec : input) mainOut.add(rec.copy());
            }
        }
        m.writtenRows.addAndGet(mainOut.size());
        m.rejectedRows.addAndGet(falseOut.size());
        m.errorRows.addAndGet(errOut.size());
    }

    /**
     * 兼容预览与单元测试调用的 Map 行批次处理包装器。
     */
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
        List<DataRecord> inRecs = new ArrayList<>(input.size());
        for (Map<String, Object> row : input) {
            inRecs.add(DataRecord.insert(row));
        }
        List<DataRecord> mo = new ArrayList<>();
        List<DataRecord> fo = new ArrayList<>();
        List<DataRecord> eo = new ArrayList<>();
        processRecordBatch(stepId, type, stepName, cfg, inRecs, mo, fo, eo, m, uniqueState, groupState, lookupCaches, isPreview);
        for (DataRecord r : mo) mainOut.add(r.fields());
        for (DataRecord r : fo) falseOut.add(r.fields());
        for (DataRecord r : eo) errOut.add(r.fields());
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
    private interface DataBatchProducer {
        void emit(DataBatch batch) throws Exception;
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
            String inputId, Map<String, Object> cfg, int batchSize, TokenBucketRateLimiter limiter,
            DataBatchProducer emitter, AtomicBoolean aborted) throws Exception {
        Map<String, Object> virtualCfg = new LinkedHashMap<>();
        virtualCfg.put("datasourceCode", "ds_local_duckdb");
        virtualCfg.put("customSql", buildFileInputSql(cfg));
        streamTableInput(inputId, virtualCfg, batchSize, limiter, emitter, aborted);
    }

    /**
     * 供画布预览与字段推导使用：从 CDC_INPUT 拉取样本变更事件并附加 _row_kind 标识。
     */
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> readCdcInputPreview(Map<String, Object> cfg, int limit) {
        List<DataRecord> recs = loadCdcMockRecords(cfg);
        if (recs == null) {
            if (cdcEngineService == null) {
                throw new IllegalStateException("CDC_INPUT 未注入 CdcEngineService，无法拉取实时变更事件");
            }
            CdcEngineService.LogPollBatch poll = cdcEngineService.pollRawEventsForEtl(cfg, null);
            recs = convertCdcEventsToRecords(poll.events());
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (DataRecord r : recs) {
            Map<String, Object> copy = new LinkedHashMap<>(r.fields());
            copy.putIfAbsent("_row_kind", r.kind().shortSymbol());
            if (!r.offset().isBlank()) copy.putIfAbsent("_cdc_offset", r.offset());
            out.add(copy);
            if (limit > 0 && out.size() >= limit) break;
        }
        return out;
    }

    /**
     * CDC_INPUT 统一流式输入算子：
     * - 支持内联 mockEvents（离线测试/快速编排）
     * - 支持复用 CdcEngineService 的全协议栈（MYSQL_BINLOG / PG_LOGICAL / ORACLE_LOGMINER / ORACLE_SCN / JDBC_POLLING / ORACLE_SIMULATOR）
     * - 将每次拉取的变更事件按 RowKind 封装为 DataBatch 推入 BoundedChannel
     */
    private void streamCdcInput(
            String inputId, Map<String, Object> cfg, String resumedOffset, int batchSize, TokenBucketRateLimiter limiter,
            DataBatchProducer emitter, AtomicBoolean aborted) throws Exception {
        long producerDelayMs = cfg.get("producerDelayMs") instanceof Number n
                ? Math.max(0L, Math.min(n.longValue(), 2000L))
                : 0L;
        List<DataRecord> mockRecords = loadCdcMockRecords(cfg);
        if (mockRecords != null) {
            for (int i = 0; i < mockRecords.size() && !aborted.get(); i += batchSize) {
                List<DataRecord> sub = new ArrayList<>(mockRecords.subList(i, Math.min(i + batchSize, mockRecords.size())));
                String lastOff = sub.stream().map(DataRecord::offset).filter(o -> !o.isBlank()).reduce((a, b) -> b).orElse("");
                long bytes = sub.size() * 64L;
                limiter.acquire(sub.size(), bytes);
                if (clusterMonitorService != null) clusterMonitorService.recordThroughput(sub.size(), bytes);
                emitter.emit(DataBatch.of(inputId, sub, lastOff));
                if (producerDelayMs > 0) Thread.sleep(producerDelayMs);
            }
            return;
        }

        if (cdcEngineService == null) {
            throw new IllegalStateException("CDC_INPUT 未注入 CdcEngineService，无法执行实时日志捕获");
        }
        int maxPolls = cfg.get("maxPollBatches") instanceof Number n
                ? Math.max(1, Math.min(n.intValue(), 50))
                : 1;
        String currentOffset = !str(resumedOffset).isBlank() ? str(resumedOffset) : str(cfg.get("lastOffset"));
        for (int p = 0; p < maxPolls && !aborted.get(); p++) {
            CdcEngineService.LogPollBatch poll = cdcEngineService.pollRawEventsForEtl(
                    cfg, currentOffset.isBlank() ? null : currentOffset);
            if (poll.nextOffset() != null && !poll.nextOffset().isBlank()) {
                currentOffset = poll.nextOffset();
            }
            List<DataRecord> recs = convertCdcEventsToRecords(poll.events());
            if (recs.isEmpty()) {
                continue;
            }
            for (int i = 0; i < recs.size() && !aborted.get(); i += batchSize) {
                List<DataRecord> sub = new ArrayList<>(recs.subList(i, Math.min(i + batchSize, recs.size())));
                String batchOff = sub.stream().map(DataRecord::offset).filter(o -> !o.isBlank()).reduce((a, b) -> b).orElse(currentOffset);
                long bytes = sub.size() * 64L;
                limiter.acquire(sub.size(), bytes);
                if (clusterMonitorService != null) clusterMonitorService.recordThroughput(sub.size(), bytes);
                emitter.emit(DataBatch.of(inputId, sub, batchOff));
                if (producerDelayMs > 0) Thread.sleep(producerDelayMs);
            }
        }
    }

    /**
     * 供画布预览与字段推导使用：从 KAFKA_INPUT 拉取样本消息（支持 mockMessages / SIMULATOR / 真实 KafkaConsumer）。
     */
    List<Map<String, Object>> readKafkaInputPreview(Map<String, Object> cfg, int limit) {
        int safeLimit = Math.max(1, Math.min(limit <= 0 ? 10 : limit, 100));
        List<DataRecord> recs = pollKafkaRecords(cfg, "", safeLimit);
        List<Map<String, Object>> out = new ArrayList<>(recs.size());
        for (DataRecord r : recs) {
            Map<String, Object> copy = new LinkedHashMap<>(r.fields());
            copy.putIfAbsent("_row_kind", r.kind().shortSymbol());
            if (!r.offset().isBlank()) copy.putIfAbsent("_kafka_offset", r.offset());
            out.add(copy);
            if (out.size() >= safeLimit) break;
        }
        return out;
    }

    /**
     * KAFKA_INPUT 统一流式输入算子：
     * - 支持内联 mockMessages（离线单测/快速编排）
     * - 支持 SIMULATOR 模式按增量 offset 持续生成含 +I/+U/-D 语义的 JSON 订单事件流
     * - 支持真实 KAFKA 模式（通过已注册 kafkaDsCode 或 bootstrapServers 创建 KafkaConsumer 拉取并解析 JSON）
     */
    private void streamKafkaInput(
            String inputId, Map<String, Object> cfg, String resumedOffset, int batchSize, TokenBucketRateLimiter limiter,
            DataBatchProducer emitter, AtomicBoolean aborted) throws Exception {
        long producerDelayMs = cfg.get("producerDelayMs") instanceof Number n
                ? Math.max(0L, Math.min(n.longValue(), 2000L))
                : 0L;
        int emitChunkSize = cfg.get("emitChunkSize") instanceof Number n
                ? Math.max(1, Math.min(n.intValue(), batchSize))
                : batchSize;
        int maxPolls = cfg.get("maxPollBatches") instanceof Number n
                ? Math.max(1, Math.min(n.intValue(), 50))
                : 1;
        int maxRecordsPerPoll = cfg.get("maxRecordsPerPoll") instanceof Number n
                ? Math.max(1, Math.min(n.intValue(), 5000))
                : Math.min(batchSize, 500);

        String currentOffset = !str(resumedOffset).isBlank() ? str(resumedOffset) : str(cfg.get("lastOffset"));
        for (int p = 0; p < maxPolls && !aborted.get(); p++) {
            List<DataRecord> recs = pollKafkaRecords(cfg, currentOffset, maxRecordsPerPoll);
            if (recs.isEmpty()) {
                if (p == 0 && cfg.get("mockMessages") instanceof List<?>) break;
                continue;
            }
            for (int i = 0; i < recs.size() && !aborted.get(); i += emitChunkSize) {
                List<DataRecord> sub = new ArrayList<>(recs.subList(i, Math.min(i + emitChunkSize, recs.size())));
                String batchOff = sub.stream().map(DataRecord::offset).filter(o -> !o.isBlank()).reduce((a, b) -> b).orElse(currentOffset);
                if (!batchOff.isBlank()) currentOffset = batchOff;
                long bytes = sub.size() * 96L;
                limiter.acquire(sub.size(), bytes);
                if (clusterMonitorService != null) clusterMonitorService.recordThroughput(sub.size(), bytes);
                emitter.emit(DataBatch.of(inputId, sub, batchOff));
                if (producerDelayMs > 0) Thread.sleep(producerDelayMs);
            }
            if (cfg.get("mockMessages") instanceof List<?>) break;
        }
    }

    private List<DataRecord> pollKafkaRecords(Map<String, Object> cfg, String lastOffset, int maxRecords) {
        String topic = str(cfg.getOrDefault("topic", "ods_trade_events"));
        if (topic.isBlank()) topic = "ods_trade_events";

        Object rawMock = cfg.get("mockMessages");
        if (rawMock instanceof List<?> list) {
            long baseOff = parseTrailingOffset(lastOffset);
            List<DataRecord> out = new ArrayList<>(list.size());
            long idx = 0;
            for (Object item : list) {
                idx++;
                long curOff = baseOff + idx;
                String offStr = topic + ":0:" + curOff;
                DataRecord rec = parseKafkaPayloadToRecord(item, offStr);
                if (rec != null) out.add(rec);
                if (out.size() >= maxRecords) break;
            }
            return out;
        }

        String mode = str(cfg.getOrDefault("sourceMode", "")).toUpperCase();
        String kafkaDsCode = str(cfg.get("kafkaDsCode"));
        String bootstrap = str(cfg.get("bootstrapServers"));
        if (bootstrap.isBlank() && !kafkaDsCode.isBlank() && datasourceService != null) {
            try {
                DatasourceConfig dsCfg = datasourceService.loadDecryptedConfig(kafkaDsCode);
                if (dsCfg != null && dsCfg.getJdbcUrl() != null) {
                    bootstrap = dsCfg.getJdbcUrl().replaceFirst("^kafka://", "").trim();
                }
            } catch (Exception e) {
                log.warn("Resolve kafkaDsCode {} failed, fallback to SIMULATOR: {}", kafkaDsCode, e.getMessage());
            }
        }
        if (mode.isBlank()) {
            mode = bootstrap.isBlank() ? "SIMULATOR" : "KAFKA";
        }

        if ("KAFKA".equals(mode) && !bootstrap.isBlank()) {
            String groupId = str(cfg.getOrDefault("groupId", "mini-dmp-etl-consumer"));
            String autoOffsetReset = str(cfg.getOrDefault("autoOffsetReset", "earliest"));
            long pollTimeoutMs = cfg.get("pollTimeoutMs") instanceof Number n
                    ? Math.max(200L, Math.min(n.longValue(), 10_000L))
                    : 1500L;
            Properties props = new Properties();
            props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
            props.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
            props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
            props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
            props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, autoOffsetReset);
            props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "true");
            props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, String.valueOf(Math.max(1, maxRecords)));
            List<DataRecord> out = new ArrayList<>();
            try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
                consumer.subscribe(List.of(topic));
                ConsumerRecords<String, String> polled = consumer.poll(Duration.ofMillis(pollTimeoutMs));
                for (ConsumerRecord<String, String> cr : polled) {
                    String offStr = cr.topic() + ":" + cr.partition() + ":" + cr.offset();
                    DataRecord rec = parseKafkaPayloadToRecord(cr.value(), offStr);
                    if (rec != null) out.add(rec);
                    if (out.size() >= maxRecords) break;
                }
            } catch (Exception e) {
                throw new IllegalStateException("Kafka 消费失败 (" + bootstrap + " / " + topic + "): " + e.getMessage(), e);
            }
            return out;
        }

        long baseOff = parseTrailingOffset(lastOffset);
        int count = Math.min(maxRecords, cfg.get("simBatchSize") instanceof Number n ? Math.max(1, Math.min(n.intValue(), 200)) : 5);
        String[] channels = {"APP", "WEB", "MINI"};
        List<DataRecord> out = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            long off = baseOff + i;
            long orderSeq = 5000 + ((off - 1) % 200);
            RowKind kind = (off % 5 == 0) ? RowKind.UPDATE_AFTER : (off % 7 == 0 ? RowKind.DELETE : RowKind.INSERT);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("order_id", "KFK-" + orderSeq);
            row.put("channel_code", channels[(int) (off % channels.length)]);
            row.put("pay_amt", Math.round((120.0 + (off % 17) * 35.5) * 100.0) / 100.0);
            row.put("order_status", kind == RowKind.DELETE ? "CANCELLED" : "PAID");
            row.put("event_ts", LocalDateTime.now().toString());
            out.add(DataRecord.of(kind, row, topic + ":0:" + off));
        }
        return out;
    }

    private DataRecord parseKafkaPayloadToRecord(Object payload, String defaultOffset) {
        if (payload == null) return null;
        try {
            Map<String, Object> map = new LinkedHashMap<>();
            if (payload instanceof Map<?, ?> rawMap) {
                for (var en : rawMap.entrySet()) {
                    map.put(String.valueOf(en.getKey()), en.getValue());
                }
            } else {
                JsonNode node = objectMapper.readTree(String.valueOf(payload));
                map.putAll(jsonNodeToRow(node));
            }
            String op = map.containsKey("_op") ? String.valueOf(map.remove("_op"))
                    : (map.containsKey("opType") ? String.valueOf(map.remove("opType"))
                    : (map.containsKey("rowKind") ? String.valueOf(map.remove("rowKind")) : "INSERT"));
            String off = map.containsKey("_offset") ? String.valueOf(map.remove("_offset")) : defaultOffset;
            return DataRecord.of(RowKind.fromCdcOp(op), map, off);
        } catch (Exception e) {
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("raw_payload", String.valueOf(payload));
            return DataRecord.of(RowKind.INSERT, fallback, defaultOffset);
        }
    }

    private long parseTrailingOffset(String offset) {
        if (offset == null || offset.isBlank()) return 0L;
        int idx = offset.lastIndexOf(':');
        String tail = idx >= 0 ? offset.substring(idx + 1) : offset;
        try {
            return Long.parseLong(tail.trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    @SuppressWarnings("unchecked")
    private List<DataRecord> loadCdcMockRecords(Map<String, Object> cfg) {
        Object raw = cfg.get("mockEvents");
        if (!(raw instanceof List<?> list)) return null;
        List<DataRecord> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) continue;
            String op = m.get("opType") != null ? String.valueOf(m.get("opType"))
                    : (m.get("rowKind") != null ? String.valueOf(m.get("rowKind")) : "INSERT");
            String offset = m.get("offsetPos") != null ? String.valueOf(m.get("offsetPos"))
                    : (m.get("offset") != null ? String.valueOf(m.get("offset")) : "");
            Map<String, Object> row = new LinkedHashMap<>();
            if (m.get("row") instanceof Map<?, ?> rm) {
                for (var en : rm.entrySet()) {
                    row.put(String.valueOf(en.getKey()), en.getValue());
                }
            }
            out.add(DataRecord.of(RowKind.fromCdcOp(op), row, offset));
        }
        return out;
    }

    private List<DataRecord> convertCdcEventsToRecords(List<CdcEngineService.CdcEvent> events) {
        List<DataRecord> out = new ArrayList<>(events.size());
        for (CdcEngineService.CdcEvent ev : events) {
            Map<String, Object> row = new LinkedHashMap<>(ev.row() == null ? Map.of() : ev.row());
            out.add(DataRecord.of(RowKind.fromCdcOp(ev.opType()), row, ev.offsetPos()));
        }
        return out;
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
            String inputId, Map<String, Object> cfg, int batchSize, TokenBucketRateLimiter limiter,
            DataBatchProducer emitter, AtomicBoolean aborted) throws Exception {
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
                    long totalEmitted = 0L;
                    while (rs.next() && !aborted.get()) {
                        Map<String, Object> row = new LinkedHashMap<>(colCount);
                        for (int i = 1; i <= colCount; i++) {
                            Object v = rs.getObject(i);
                            row.put(colNames.get(i - 1), v);
                            batchBytes += v instanceof String s ? s.length() * 2L : 8L;
                        }
                        batch.add(row);
                        if (batch.size() >= batchSize) {
                            limiter.acquire(batch.size(), batchBytes);
                            if (clusterMonitorService != null) clusterMonitorService.recordThroughput(batch.size(), batchBytes);
                            totalEmitted += batch.size();
                            emitter.emit(DataBatch.fromLegacyRows(inputId, batch, "row:" + totalEmitted));
                            batch = new ArrayList<>(batchSize);
                            batchBytes = 0L;
                        }
                    }
                    if (!batch.isEmpty() && !aborted.get()) {
                        limiter.acquire(batch.size(), batchBytes);
                        if (clusterMonitorService != null) clusterMonitorService.recordThroughput(batch.size(), batchBytes);
                        totalEmitted += batch.size();
                        emitter.emit(DataBatch.fromLegacyRows(inputId, batch, "row:" + totalEmitted));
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
            String inputId, Map<String, Object> cfg, int batchSize, TokenBucketRateLimiter limiter,
            DataBatchProducer emitter, AtomicBoolean aborted) throws Exception {
        List<Map<String, Object>> allRows = fetchHttpInputRows(cfg, 0);
        for (int i = 0; i < allRows.size() && !aborted.get(); i += batchSize) {
            List<Map<String, Object>> batch = new ArrayList<>(allRows.subList(i, Math.min(i + batchSize, allRows.size())));
            long bytes = batch.size() * 64L;
            limiter.acquire(batch.size(), bytes);
            if (clusterMonitorService != null) clusterMonitorService.recordThroughput(batch.size(), bytes);
            emitter.emit(DataBatch.fromLegacyRows(inputId, batch, "http:" + Math.min(i + batchSize, allRows.size())));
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

    /**
     * RowKind-aware 统一表输出：
     * - 忽略 UPDATE_BEFORE（仅保留终态 UPDATE_AFTER）
     * - 按连续的 DELETE / UPSERT 分段顺序执行，严格保证同一主键在同批次内的 INSERT -> UPDATE -> DELETE 因果顺序
     * - 当检测到流式变更（UPDATE_AFTER / DELETE）且配置了 primaryKeyCol 时，自动切换为原生方言 UPSERT + DELETE
     */
    private void writeOutputRecordBatch(
            String stepId, String type, Map<String, Object> cfg,
            List<DataRecord> records, MutableMetrics m,
            Set<String> preparedTargets, Map<String, List<String>> targetColumnsMap, AtomicLong globalWritten) throws Exception {

        if (records.isEmpty()) return;
        List<DataRecord> effectiveRecords = records.stream()
                .filter(r -> r.kind() != RowKind.UPDATE_BEFORE)
                .toList();
        if (effectiveRecords.isEmpty()) return;

        m.readRows.addAndGet(effectiveRecords.size());
        String dsCode = str(cfg.getOrDefault("datasourceCode", "ds_local_duckdb"));
        String targetTable = str(cfg.get("targetTable"));
        if (targetTable.isBlank()) {
            throw new IllegalArgumentException("输出算子 [" + m.stepName + "] 未配置目标表名");
        }
        String configuredWriteMode = "ERROR_OUTPUT".equals(type) ? "FULL" : str(cfg.getOrDefault("writeMode", "FULL")).toUpperCase();
        String pkCol = str(cfg.get("primaryKeyCol"));

        boolean hasChangelog = effectiveRecords.stream().anyMatch(r -> r.kind() == RowKind.UPDATE_AFTER || r.kind() == RowKind.DELETE);
        String effectiveWriteMode = (hasChangelog && !pkCol.isBlank() && !"ERROR_OUTPUT".equals(type))
                ? "UPSERT"
                : configuredWriteMode;

        String engine = datasourceService.loadEngineType(dsCode);
        DatasourceConfig dsCfg = datasourceService.loadDecryptedConfig(dsCode);

        // 汇总本批次非删除行的完整列集合（供建表与 Schema Evolution 使用）
        Set<String> batchColSet = new LinkedHashSet<>();
        Map<String, Object> sampleRow = null;
        for (DataRecord r : effectiveRecords) {
            if (r.kind().isDelete()) continue;
            batchColSet.addAll(r.fields().keySet());
            if (sampleRow == null && !r.fields().isEmpty()) {
                sampleRow = r.fields();
            }
        }
        List<String> batchColumns = new ArrayList<>(batchColSet);

        try (Connection conn = openConnection(engine, dsCfg)) {
            if (!batchColumns.isEmpty()) {
                if (preparedTargets.add(stepId)) {
                    prepareAndEvolveTarget(conn, engine, targetTable, batchColumns, sampleRow, effectiveWriteMode, pkCol);
                    targetColumnsMap.put(stepId, new ArrayList<>(batchColumns));
                } else {
                    List<String> knownCols = targetColumnsMap.computeIfAbsent(stepId, k -> new ArrayList<>(batchColumns));
                    Set<String> knownLower = new HashSet<>();
                    knownCols.forEach(c -> knownLower.add(c.toLowerCase()));
                    for (String col : batchColumns) {
                        if (knownLower.add(col.toLowerCase())) {
                            try (Statement stmt = conn.createStatement()) {
                                Object sampleVal = effectiveRecords.stream()
                                        .filter(r -> !r.kind().isDelete())
                                        .map(r -> r.fields().get(col))
                                        .filter(v -> v != null)
                                        .findFirst().orElse(null);
                                stmt.execute("ALTER TABLE " + targetTable + " ADD COLUMN " + col + " " + inferSqlType(sampleVal));
                            }
                            knownCols.add(col);
                        }
                    }
                }
            }
            List<String> columns = targetColumnsMap.getOrDefault(stepId, batchColumns);

            // 按相邻操作类型分段，严格保持同主键因果顺序
            int idx = 0;
            while (idx < effectiveRecords.size()) {
                boolean isDelSeg = effectiveRecords.get(idx).kind().isDelete();
                int end = idx + 1;
                while (end < effectiveRecords.size() && effectiveRecords.get(end).kind().isDelete() == isDelSeg) {
                    end++;
                }
                List<DataRecord> seg = effectiveRecords.subList(idx, end);
                idx = end;

                if (isDelSeg) {
                    if (pkCol.isBlank()) {
                        log.warn("TABLE_OUTPUT [{}] received {} DELETE records without primaryKeyCol; skipped.", m.stepName, seg.size());
                        continue;
                    }
                    String delSql = "DELETE FROM " + targetTable + " WHERE " + pkCol + " = ?";
                    boolean origAuto = conn.getAutoCommit();
                    conn.setAutoCommit(false);
                    try (PreparedStatement ps = conn.prepareStatement(delSql)) {
                        for (DataRecord rec : seg) {
                            Object pkVal = lookupFieldIgnoreCase(rec.fields(), pkCol);
                            if (pkVal == null) continue;
                            ps.setObject(1, pkVal);
                            ps.addBatch();
                        }
                        ps.executeBatch();
                        conn.commit();
                    } catch (SQLException e) {
                        try {
                            conn.rollback();
                        } catch (SQLException ignored) {
                        }
                        String err = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
                        if (!(err.contains("does not exist") || err.contains("catalog"))) {
                            throw e;
                        }
                    } finally {
                        try {
                            conn.setAutoCommit(origAuto);
                        } catch (SQLException ignored) {
                        }
                    }
                } else {
                    List<Map<String, Object>> rows = new ArrayList<>(seg.size());
                    for (DataRecord rec : seg) rows.add(rec.fields());
                    boolean isDuckDb = "duckdb".equalsIgnoreCase(engine);
                    if (isDuckDb && !"UPSERT".equals(effectiveWriteMode)) {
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
                        String sql = buildDialectInsertSql(engine, targetTable, columns, effectiveWriteMode, pkCol);
                        boolean origAuto = conn.getAutoCommit();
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
                        } finally {
                            try {
                                conn.setAutoCommit(origAuto);
                            } catch (SQLException ignored) {
                            }
                        }
                    }
                }
            }
        }
        m.writtenRows.addAndGet(effectiveRecords.size());
        if ("TABLE_OUTPUT".equals(type)) {
            globalWritten.addAndGet(effectiveRecords.size());
        }
    }

    private Object lookupFieldIgnoreCase(Map<String, Object> row, String fieldName) {
        if (row.containsKey(fieldName)) return row.get(fieldName);
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey().equalsIgnoreCase(fieldName)) return e.getValue();
        }
        return null;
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

    private void routeRecordsToDownstream(
            String fromId,
            Map<String, List<Map<String, Object>>> outEdgesMap,
            Map<String, List<DataRecord>> buffers,
            List<DataRecord> mainOut,
            List<DataRecord> falseOut,
            List<DataRecord> errOut,
            Set<String> allowedIds) {
        for (Map<String, Object> edge : outEdgesMap.getOrDefault(fromId, List.of())) {
            String to = str(edge.get("to"));
            if (allowedIds != null && !allowedIds.contains(to)) continue;
            String hopType = str(edge.getOrDefault("hopType", "MAIN")).toUpperCase();
            List<DataRecord> payload = switch (hopType) {
                case "FALSE" -> falseOut;
                case "ERROR" -> errOut;
                default -> mainOut;
            };
            if (!payload.isEmpty()) {
                buffers.computeIfAbsent(to, k -> new ArrayList<>()).addAll(payload);
            }
        }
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
