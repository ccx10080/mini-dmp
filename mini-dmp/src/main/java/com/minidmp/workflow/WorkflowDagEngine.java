package com.minidmp.workflow;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.common.DmpExecutorPools;
import com.hazelcast.core.HazelcastInstance;
import com.minidmp.cluster.DistributedTaskDispatcher;
import com.minidmp.config.HazelcastConfig;
import com.minidmp.engine.DuckDbQueryEngine;
import com.minidmp.etl.EtlTransformService;
import com.minidmp.governance.DqcRuleEngine;
import com.minidmp.governance.LineageParserService;
import com.minidmp.scheduler.AlertNotificationService;
import com.minidmp.scheduler.JobScheduleRequest;
import com.minidmp.scheduler.JobSchedulerService;
import com.minidmp.sync.DataIntegrationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 数据研发工作台 DAG 拓扑编排引擎：
 * - Kahn 拓扑分层并行调度 + 强节点失败阻断下游
 * - 支持节点失败自动重试（工作流默认 + 节点覆盖）、按日期区间一键补数（Backfill ${biz_date}）及飞书/钉钉失败告警
 */
@Service
public class WorkflowDagEngine {

    private static final Logger log = LoggerFactory.getLogger(WorkflowDagEngine.class);
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final JdbcTemplate metaJdbc;
    private final ObjectMapper objectMapper;
    private final DataIntegrationService dataIntegrationService;
    private final DataCleanExecutor dataCleanExecutor;
    private final DuckDbQueryEngine duckDbQueryEngine;
    private final DqcRuleEngine dqcRuleEngine;
    private final LineageParserService lineageParserService;
    private final HazelcastInstance hazelcastInstance;
    private final JobSchedulerService jobSchedulerService;
    private final DistributedTaskDispatcher distributedTaskDispatcher;
    private final EtlTransformService etlTransformService;
    private final AlertNotificationService alertNotificationService;

    @Value("${mini-dmp.duckdb.db-path:./data/dmp_dw.duckdb}")
    private String duckDbPath;

    public WorkflowDagEngine(JdbcTemplate metaJdbc,
                             ObjectMapper objectMapper,
                             DataIntegrationService dataIntegrationService,
                             DataCleanExecutor dataCleanExecutor,
                             DuckDbQueryEngine duckDbQueryEngine,
                             DqcRuleEngine dqcRuleEngine,
                             LineageParserService lineageParserService,
                             HazelcastInstance hazelcastInstance,
                             JobSchedulerService jobSchedulerService,
                             DistributedTaskDispatcher distributedTaskDispatcher,
                             EtlTransformService etlTransformService,
                             AlertNotificationService alertNotificationService) {
        this.metaJdbc = metaJdbc;
        this.objectMapper = objectMapper;
        this.dataIntegrationService = dataIntegrationService;
        this.dataCleanExecutor = dataCleanExecutor;
        this.duckDbQueryEngine = duckDbQueryEngine;
        this.dqcRuleEngine = dqcRuleEngine;
        this.lineageParserService = lineageParserService;
        this.hazelcastInstance = hazelcastInstance;
        this.jobSchedulerService = jobSchedulerService;
        this.distributedTaskDispatcher = distributedTaskDispatcher;
        this.etlTransformService = etlTransformService;
        this.alertNotificationService = alertNotificationService;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void seedDefaultWorkflow() {
        try {
            try {
                metaJdbc.execute("ALTER TABLE dmp_workflow ADD COLUMN IF NOT EXISTS max_retries INT DEFAULT 1");
                metaJdbc.execute("ALTER TABLE dmp_workflow ADD COLUMN IF NOT EXISTS retry_interval_sec INT DEFAULT 2");
                metaJdbc.execute("ALTER TABLE dmp_workflow_instance ALTER COLUMN trigger_type VARCHAR(64)");
            } catch (Exception ignored) {
            }
            Long cnt = metaJdbc.queryForObject("SELECT COUNT(*) FROM dmp_workflow", Long.class);
            if (cnt != null && cnt == 0) {
                Map<String, Object> dag = new LinkedHashMap<>();
                dag.put("nodes", List.of(
                        Map.of("id", "n1", "type", "INGEST", "title", "交易订单入仓采集", "x", 40, "y", 60,
                                "cfg", Map.of("syncTaskCode", "ingest_order_ods")),
                        Map.of("id", "n2", "type", "CLEAN", "title", "订单清洗与脏数据分流", "x", 300, "y", 60,
                                "cfg", Map.of(
                                        "sourceTable", "ods.ods_order_snapshot",
                                        "targetTable", "dwd.dwd_order_cleaned",
                                        "dirtyTable", "ods.ods_order_dirty",
                                        "dedupKey", "order_id",
                                        "rules", List.of(
                                                Map.of("type", "NOT_NULL", "column", "order_id", "value", ""),
                                                Map.of("type", "NON_NEGATIVE", "column", "pay_amt", "value", "")
                                        ))),
                        Map.of("id", "n3", "type", "DQC", "title", "DWD 强规则质量校验", "x", 560, "y", 60,
                                "cfg", Map.of("tableId", 1)),
                        Map.of("id", "n4", "type", "SQL_ETL", "title", "交易日汇总 DWS 加工", "x", 560, "y", 210,
                                "cfg", Map.of(
                                        "targetTable", "dws.dws_trade_order_1d",
                                        "sql", "CREATE OR REPLACE TABLE dws.dws_trade_order_1d AS\n" +
                                                "SELECT t.pay_date, s.region_name, t.channel_code AS channel,\n" +
                                                "SUM(t.pay_amt) AS pay_amount, COUNT(DISTINCT t.order_id) AS paid_order_cnt\n" +
                                                "FROM dwd.dwd_trade_order_detail t\n" +
                                                "LEFT JOIN dim.dim_store s ON t.store_id = s.store_id\n" +
                                                "WHERE t.order_status IN ('PAID', 'COMPLETED')\n" +
                                                "GROUP BY t.pay_date, s.region_name, t.channel_code")),
                        Map.of("id", "n5", "type", "SHARE", "title", "交易汇总对外共享", "x", 830, "y", 210,
                                "cfg", Map.of("syncTaskCode", "share_trade_summary"))
                ));
                dag.put("edges", List.of(
                        Map.of("from", "n1", "to", "n2"),
                        Map.of("from", "n2", "to", "n3"),
                        Map.of("from", "n3", "to", "n4"),
                        Map.of("from", "n4", "to", "n5")
                ));

                Map<String, Object> wf = new LinkedHashMap<>();
                wf.put("workflowCode", "wf_trade_daily");
                wf.put("workflowName", "交易域日加工全链路");
                wf.put("description", "入仓采集 → 脏数据分流清洗 → DQC 强校验 → DWS 汇总 → 对外共享");
                wf.put("cronExpression", "0 0 2 * * ?");
                wf.put("maxRetries", 1);
                wf.put("retryIntervalSec", 2);
                wf.put("dag", dag);
                saveWorkflow(wf);
                log.info("Seeded default DAG workflow wf_trade_daily.");
            }
        } catch (Exception e) {
            log.warn("Skipped default workflow seed: {}", e.getMessage());
        }
    }

    public List<Map<String, Object>> listWorkflows() {
        List<Map<String, Object>> rows = metaJdbc.queryForList("SELECT * FROM dmp_workflow ORDER BY id ASC");
        return rows.stream().map(r -> {
            Map<String, Object> out = new LinkedHashMap<>(r);
            out.put("dag", parseMap(String.valueOf(r.get("dag_json"))));
            return out;
        }).toList();
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> saveWorkflow(Map<String, Object> body) {
        String code = str(body.get("workflowCode"));
        String name = str(body.get("workflowName"));
        if (code.isBlank() || name.isBlank()) {
            throw new IllegalArgumentException("workflowCode 与 workflowName 不能为空");
        }
        String desc = str(body.get("description"));
        String cron = str(body.get("cronExpression"));
        int maxRetries = body.get("maxRetries") instanceof Number n ? Math.max(0, Math.min(n.intValue(), 5)) : 1;
        int retryIntervalSec = body.get("retryIntervalSec") instanceof Number n ? Math.max(0, Math.min(n.intValue(), 60)) : 2;
        Map<String, Object> dag = (Map<String, Object>) body.getOrDefault("dag", Map.of("nodes", List.of(), "edges", List.of()));
        validateAcyclic(dag);

        String dagJson = toJson(dag);
        List<Long> existing = metaJdbc.queryForList("SELECT id FROM dmp_workflow WHERE workflow_code = ?", Long.class, code);
        if (!existing.isEmpty()) {
            metaJdbc.update(
                    "UPDATE dmp_workflow SET workflow_name = ?, description = ?, dag_json = ?, cron_expression = ?, max_retries = ?, retry_interval_sec = ?, updated_at = CURRENT_TIMESTAMP WHERE workflow_code = ?",
                    name, desc, dagJson, cron, maxRetries, retryIntervalSec, code);
        } else {
            metaJdbc.update(
                    "INSERT INTO dmp_workflow (workflow_code, workflow_name, description, dag_json, cron_expression, max_retries, retry_interval_sec, status) VALUES (?, ?, ?, ?, ?, ?, ?, 'active')",
                    code, name, desc, dagJson, cron, maxRetries, retryIntervalSec);
        }

        if (!cron.isBlank()) {
            try {
                JobScheduleRequest jobReq = new JobScheduleRequest();
                jobReq.setJobName("wf_" + code);
                jobReq.setJobType("WORKFLOW");
                jobReq.setCronExpression(cron);
                jobReq.setTargetRef(code);
                jobReq.setDescription("研发工作台总调度: " + name);
                jobSchedulerService.saveCronJob(jobReq);
            } catch (Exception e) {
                log.warn("Failed to bind Quartz schedule for workflow {}: {}", code, e.getMessage());
            }
        }
        return listWorkflows().stream().filter(w -> code.equals(w.get("workflow_code"))).findFirst().orElse(Map.of("workflow_code", code));
    }

    public void deleteWorkflow(String code) {
        metaJdbc.update("DELETE FROM dmp_workflow WHERE workflow_code = ?", code);
        try {
            jobSchedulerService.deleteJob("wf_" + code);
        } catch (Exception ignored) {
        }
    }

    public List<Map<String, Object>> listInstances(String workflowCode, int limit) {
        int safe = Math.min(Math.max(limit, 1), 100);
        List<Map<String, Object>> rows = metaJdbc.queryForList(
                "SELECT * FROM dmp_workflow_instance WHERE workflow_code = ? ORDER BY id DESC LIMIT ?", workflowCode, safe);
        return rows.stream().map(r -> {
            Map<String, Object> out = new LinkedHashMap<>(r);
            out.put("nodeStates", parseMap(String.valueOf(r.get("node_states_json"))));
            return out;
        }).toList();
    }

    public Map<String, Object> executeWorkflow(String workflowCode, String triggerType) {
        return executeWorkflowInternal(workflowCode, triggerType, 0, LocalDate.now().toString());
    }

    /**
     * 按日期区间一键补数（Backfill）：逐日注入 ${biz_date} / ${ds} 变量并串行回跑流水线。
     */
    public Map<String, Object> backfillWorkflow(String workflowCode, String startDate, String endDate, boolean stopOnError) {
        LocalDate start = LocalDate.parse(startDate.trim());
        LocalDate end = LocalDate.parse(endDate.trim());
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("结束日期不能早于开始日期");
        }
        long days = ChronoUnit.DAYS.between(start, end) + 1;
        if (days > 60) {
            throw new IllegalArgumentException("单次补数跨度不能超过 60 天（当前 " + days + " 天）");
        }

        List<Map<String, Object>> dailyResults = new ArrayList<>();
        int successDays = 0;
        int failedDays = 0;
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            String bizDate = d.toString();
            Map<String, Object> dayRun = executeWorkflowInternal(workflowCode, "BF:" + bizDate, 0, bizDate);
            boolean ok = "SUCCESS".equals(dayRun.get("status"));
            if (ok) successDays++; else failedDays++;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("bizDate", bizDate);
            item.put("status", dayRun.get("status"));
            item.put("durationMs", dayRun.get("durationMs"));
            dailyResults.add(item);
            if (!ok && stopOnError) break;
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("workflowCode", workflowCode);
        out.put("startDate", startDate);
        out.put("endDate", endDate);
        out.put("totalDays", days);
        out.put("executedDays", dailyResults.size());
        out.put("successDays", successDays);
        out.put("failedDays", failedDays);
        out.put("dailyResults", dailyResults);
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> executeWorkflowInternal(String workflowCode, String triggerType, int depth, String bizDate) {
        if (depth > 3) {
            throw new IllegalStateException("子工作流嵌套深度超过限制 (max=3)");
        }
        long startAll = System.currentTimeMillis();
        Map<String, Object> wf = metaJdbc.queryForMap("SELECT * FROM dmp_workflow WHERE workflow_code = ?", workflowCode);
        int wfMaxRetries = wf.get("max_retries") instanceof Number n ? Math.max(0, n.intValue()) : 1;
        int wfRetrySec = wf.get("retry_interval_sec") instanceof Number n ? Math.max(0, n.intValue()) : 2;
        String dagRaw = String.valueOf(wf.get("dag_json"))
                .replace("${biz_date}", bizDate)
                .replace("${ds}", bizDate);
        Map<String, Object> dag = parseMap(dagRaw);
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) dag.getOrDefault("nodes", List.of());
        List<Map<String, Object>> edges = (List<Map<String, Object>>) dag.getOrDefault("edges", List.of());

        Map<String, Map<String, Object>> nodeMap = new LinkedHashMap<>();
        Map<String, Integer> indegree = new HashMap<>();
        Map<String, List<String>> parentsMap = new HashMap<>();
        Map<String, List<String>> childrenMap = new HashMap<>();

        for (Map<String, Object> n : nodes) {
            String id = str(n.get("id"));
            nodeMap.put(id, n);
            indegree.put(id, 0);
            parentsMap.put(id, new ArrayList<>());
            childrenMap.put(id, new ArrayList<>());
        }
        for (Map<String, Object> e : edges) {
            String from = str(e.get("from"));
            String to = str(e.get("to"));
            if (nodeMap.containsKey(from) && nodeMap.containsKey(to)) {
                indegree.put(to, indegree.get(to) + 1);
                parentsMap.get(to).add(from);
                childrenMap.get(from).add(to);
            }
        }

        List<String> logs = new ArrayList<>();
        Map<String, Map<String, Object>> nodeStates = new ConcurrentHashMap<>();
        Set<String> failedOrBlocked = ConcurrentHashMap.newKeySet();
        Set<String> remaining = new HashSet<>(nodeMap.keySet());

        boolean localDuckDbAffinity = duckDbPath != null && !":memory:".equalsIgnoreCase(duckDbPath.trim());
        java.util.concurrent.atomic.AtomicReference<String> workflowAffinityNodeId = new java.util.concurrent.atomic.AtomicReference<>(null);

        appendLog(logs, "启动流水线 [" + workflowCode + "]（触发=" + triggerType + "，业务日=" + bizDate + "，共 " + nodes.size() + " 节点，默认重试=" + wfMaxRetries + "次）");
        java.util.concurrent.Semaphore dagGate = new java.util.concurrent.Semaphore(Math.max(1, Math.min(nodes.size(), 6)));
        ExecutorService pool = DmpExecutorPools.workflowDagPool();
        int layer = 1;
            while (!remaining.isEmpty()) {
                List<String> ready = remaining.stream().filter(id -> indegree.get(id) == 0).toList();
                if (ready.isEmpty()) {
                    appendLog(logs, "[ERROR] 检测到 DAG 环路，终止执行！");
                    break;
                }
                appendLog(logs, "--- 拓扑第 " + (layer++) + " 层并行调度: " + ready + " ---");

                List<CompletableFuture<Void>> futures = new ArrayList<>();
                for (String nodeId : ready) {
                    Map<String, Object> node = nodeMap.get(nodeId);
                    boolean parentFailed = parentsMap.get(nodeId).stream().anyMatch(failedOrBlocked::contains);
                    if (parentFailed) {
                        failedOrBlocked.add(nodeId);
                        nodeStates.put(nodeId, Map.of("status", "BLOCKED", "durationMs", 0, "attempts", 0, "message", "上游节点失败已自动阻断"));
                        appendLog(logs, "[BLOCKED] " + str(node.get("title")) + " (" + nodeId + ") 因上游异常阻断");
                        continue;
                    }

                    Map<String, Object> cfg = (Map<String, Object>) node.getOrDefault("cfg", Map.of());
                    int nodeMaxRetries = cfg.get("maxRetries") instanceof Number n ? Math.max(0, Math.min(n.intValue(), 5)) : wfMaxRetries;
                    int nodeRetrySec = cfg.get("retryIntervalSec") instanceof Number n ? Math.max(0, Math.min(n.intValue(), 60)) : wfRetrySec;
                    String preferredNodeId = localDuckDbAffinity ? workflowAffinityNodeId.get() : null;

                    futures.add(CompletableFuture.runAsync(() -> {
                        dagGate.acquireUninterruptibly();
                        try {
                        long t0 = System.currentTimeMillis();
                        int attempts = 0;
                        Exception lastEx = null;
                        while (attempts <= nodeMaxRetries) {
                            attempts++;
                            try {
                                DistributedTaskDispatcher.DispatchResult dr = distributedTaskDispatcher.dispatchDagNode(node, depth, preferredNodeId);
                                if (localDuckDbAffinity) {
                                    workflowAffinityNodeId.compareAndSet(null, dr.executedNodeId());
                                }
                                long cost = System.currentTimeMillis() - t0;
                                nodeStates.put(nodeId, Map.of(
                                        "status", "SUCCESS",
                                        "durationMs", cost,
                                        "attempts", attempts,
                                        "executedNode", dr.executedNode(),
                                        "message", dr.message()));
                                synchronized (logs) {
                                    appendLog(logs, "[SUCCESS] [" + dr.executedNode() + "] " + str(node.get("title")) +
                                            " (第" + attempts + "次, " + cost + "ms): " + dr.message());
                                }
                                lastEx = null;
                                break;
                            } catch (Exception ex) {
                                lastEx = ex;
                                if (attempts <= nodeMaxRetries) {
                                    synchronized (logs) {
                                        appendLog(logs, "[RETRY " + attempts + "/" + nodeMaxRetries + "] " + str(node.get("title")) +
                                                " 失败（" + ex.getMessage() + "），" + nodeRetrySec + "s 后自动重试...");
                                    }
                                    if (nodeRetrySec > 0) {
                                        try {
                                            Thread.sleep(nodeRetrySec * 1000L);
                                        } catch (InterruptedException ie) {
                                            Thread.currentThread().interrupt();
                                            break;
                                        }
                                    }
                                }
                            }
                        }
                        if (lastEx != null) {
                            long cost = System.currentTimeMillis() - t0;
                            failedOrBlocked.add(nodeId);
                            String errMsg = lastEx.getMessage() == null ? "执行失败" : lastEx.getMessage();
                            nodeStates.put(nodeId, Map.of("status", "FAILED", "durationMs", cost, "attempts", attempts, "message", errMsg));
                            synchronized (logs) {
                                appendLog(logs, "[FAILED] " + str(node.get("title")) + " (重试耗尽共" + attempts + "次, " + cost + "ms): " + errMsg);
                            }
                        }
                        } finally {
                            dagGate.release();
                        }
                    }, pool));
                }
                CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

                for (String nodeId : ready) {
                    remaining.remove(nodeId);
                    for (String child : childrenMap.get(nodeId)) {
                        indegree.put(child, indegree.get(child) - 1);
                    }
                }
            }

        long totalMs = System.currentTimeMillis() - startAll;
        String finalStatus = failedOrBlocked.isEmpty() ? "SUCCESS" : "FAILED";
        appendLog(logs, "流水线结束 [" + finalStatus + "]，总耗时 " + totalMs + "ms");

        if ("FAILED".equals(finalStatus)) {
            List<String> failedSummary = new ArrayList<>();
            for (var e : nodeStates.entrySet()) {
                if ("FAILED".equals(e.getValue().get("status"))) {
                    failedSummary.add(e.getKey() + ": " + e.getValue().get("message"));
                }
            }
            alertNotificationService.notifyFailure(
                    "WORKFLOW",
                    workflowCode,
                    "[mini-dmp 告警] 流水线执行失败：" + workflowCode,
                    "触发方式：" + triggerType + "\n业务日期：" + bizDate + "\n耗时：" + totalMs + "ms\n失败节点：" + String.join("; ", failedSummary));
        }

        String statesJson = toJson(nodeStates);
        String logsText = String.join("\n", logs);

        metaJdbc.update(
                "INSERT INTO dmp_workflow_instance (workflow_code, trigger_type, status, node_states_json, logs_text, duration_ms, finished_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)",
                workflowCode, triggerType == null ? "MANUAL" : triggerType, finalStatus, statesJson, logsText, totalMs);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("workflowCode", workflowCode);
        res.put("bizDate", bizDate);
        res.put("status", finalStatus);
        res.put("durationMs", totalMs);
        res.put("nodeStates", nodeStates);
        res.put("logs", logs);
        return res;
    }

    @SuppressWarnings("unchecked")
    public String executeSingleNodeLocally(Map<String, Object> node, int depth) {
        String type = str(node.get("type")).toUpperCase();
        Map<String, Object> cfg = (Map<String, Object>) node.getOrDefault("cfg", Map.of());

        return switch (type) {
            case "INGEST", "SHARE" -> {
                String taskCode = str(cfg.get("syncTaskCode"));
                Map<String, Object> r = dataIntegrationService.executeTask(taskCode, "WORKFLOW");
                yield "同步完成 读=" + r.get("readRows") + " 写=" + r.get("writtenRows") + " (" + r.get("rowsPerSec") + "行/秒)";
            }
            case "CLEAN" -> {
                Map<String, Object> r = dataCleanExecutor.execute(cfg);
                yield "清洗完成 合格=" + r.get("cleanRows") + "行, 脏数据隔离=" + r.get("dirtyRows") + "行 (" + r.get("dirtyTable") + ")";
            }
            case "ETL_TRANSFORM" -> {
                String code = str(cfg.get("transformCode"));
                Map<String, Object> r = etlTransformService.executeTransform(code, "WORKFLOW");
                if (!"SUCCESS".equals(r.get("status"))) {
                    throw new IllegalStateException("ETL 转换 [" + code + "] 执行失败: " + r.get("message"));
                }
                yield "ETL 转换完成 读=" + r.get("totalReadRows") + " 写=" + r.get("totalWrittenRows") + " 错=" + r.get("totalErrorRows");
            }
            case "SQL_ETL" -> {
                String sql = str(cfg.get("sql"));
                String targetTable = str(cfg.get("targetTable"));
                duckDbQueryEngine.executeUpdate(sql);
                if (!targetTable.isBlank()) {
                    try {
                        lineageParserService.parseAndPersist(sql, targetTable, "workflow:" + str(node.get("id")));
                    } catch (Exception ignored) {
                    }
                }
                hazelcastInstance.getMap(HazelcastConfig.METRIC_QUERY_CACHE).clear();
                yield "SQL 加工完成并已刷新缓存 (" + targetTable + ")";
            }
            case "DQC" -> {
                long tableId = cfg.get("tableId") instanceof Number n ? n.longValue() : Long.parseLong(str(cfg.get("tableId")));
                List<Map<String, Object>> r = dqcRuleEngine.runRulesForTable(tableId);
                yield "DQC 全部通过（共 " + r.size() + " 条规则）";
            }
            case "SUB_FLOW" -> {
                String subCode = str(cfg.get("subWorkflowCode"));
                Map<String, Object> subRes = executeWorkflowInternal(subCode, "SUB_FLOW", depth + 1, LocalDate.now().toString());
                if (!"SUCCESS".equals(subRes.get("status"))) {
                    throw new IllegalStateException("子工作流 " + subCode + " 执行失败");
                }
                yield "子工作流 [" + subCode + "] 执行成功";
            }
            default -> throw new IllegalArgumentException("不支持的节点类型: " + type);
        };
    }

    @SuppressWarnings("unchecked")
    private void validateAcyclic(Map<String, Object> dag) {
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) dag.getOrDefault("nodes", List.of());
        List<Map<String, Object>> edges = (List<Map<String, Object>>) dag.getOrDefault("edges", List.of());
        Map<String, Integer> indeg = new HashMap<>();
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
                indeg.put(t, indegreeOrZero(indeg, t) + 1);
            }
        }
        int visited = 0;
        List<String> q = new ArrayList<>();
        for (var entry : indeg.entrySet()) {
            if (entry.getValue() == 0) q.add(entry.getKey());
        }
        while (!q.isEmpty()) {
            String curr = q.remove(0);
            visited++;
            for (String nxt : adj.get(curr)) {
                int d = indeg.get(nxt) - 1;
                indeg.put(nxt, d);
                if (d == 0) q.add(nxt);
            }
        }
        if (visited < nodes.size()) {
            throw new IllegalArgumentException("DAG 流水线存在循环依赖（环路），请检查连线");
        }
    }

    private int indegreeOrZero(Map<String, Integer> map, String key) {
        return map.getOrDefault(key, 0);
    }

    private void appendLog(List<String> logs, String msg) {
        logs.add("[" + LocalTime.now().format(TIME_FMT) + "] " + msg);
    }

    private Map<String, Object> parseMap(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return "{}";
        }
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
