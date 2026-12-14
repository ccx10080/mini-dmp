package com.minidmp.workflow;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hazelcast.core.HazelcastInstance;
import com.minidmp.cluster.ClusterMonitorService;
import com.minidmp.cluster.DistributedTaskDispatcher;
import com.minidmp.common.DmpExecutorPools;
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
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 数据研发工作台 DAG 拓扑编排引擎：
 * - Kahn 拓扑分层并行调度 + 强节点失败阻断下游
 * - 支持 6 态实时持久化（WAITING / RUNNING / SUCCESS / FAILED / TIMEOUT / INTERRUPTED）
 * - 支持跨工作流/跨任务上游依赖检查、节点与工作流两级超时强杀、集群跨节点主动停止
 * - 支持节点失败自动重试、按日期区间一键补数（Backfill ${biz_date}）及飞书/钉钉失败告警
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
    private final ClusterMonitorService clusterMonitorService;
    private final WorkflowExecutionRegistry executionRegistry;
    private final WorkflowDependencyService dependencyService;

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
                             AlertNotificationService alertNotificationService,
                             ClusterMonitorService clusterMonitorService,
                             WorkflowExecutionRegistry executionRegistry,
                             WorkflowDependencyService dependencyService) {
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
        this.clusterMonitorService = clusterMonitorService;
        this.executionRegistry = executionRegistry;
        this.dependencyService = dependencyService;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void seedDefaultWorkflow() {
        try {
            migrateSchemaIdempotently();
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
                wf.put("timeoutSec", 0);
                wf.put("nodeTimeoutSec", 0);
                wf.put("dag", dag);
                saveWorkflow(wf);
                log.info("Seeded default DAG workflow wf_trade_daily.");
            }
        } catch (Exception e) {
            log.warn("Skipped default workflow seed: {}", e.getMessage());
        }
    }

    private void migrateSchemaIdempotently() {
        String[] ddls = {
                "ALTER TABLE dmp_workflow ADD COLUMN IF NOT EXISTS max_retries INT DEFAULT 1",
                "ALTER TABLE dmp_workflow ADD COLUMN IF NOT EXISTS retry_interval_sec INT DEFAULT 2",
                "ALTER TABLE dmp_workflow ADD COLUMN IF NOT EXISTS timeout_sec INT DEFAULT 0",
                "ALTER TABLE dmp_workflow ADD COLUMN IF NOT EXISTS node_timeout_sec INT DEFAULT 0",
                "ALTER TABLE dmp_workflow_instance ALTER COLUMN trigger_type VARCHAR(64)",
                "ALTER TABLE dmp_workflow_instance ADD COLUMN IF NOT EXISTS biz_date VARCHAR(16)",
                "ALTER TABLE dmp_workflow_instance ADD COLUMN IF NOT EXISTS executed_node VARCHAR(128)",
                "ALTER TABLE dmp_workflow_instance ADD COLUMN IF NOT EXISTS waiting_reason TEXT",
                "ALTER TABLE dmp_workflow_instance ADD COLUMN IF NOT EXISTS timeout_at TIMESTAMP",
                "ALTER TABLE dmp_workflow_instance ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP",
                "CREATE TABLE IF NOT EXISTS dmp_workflow_dependency (" +
                        "id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, " +
                        "workflow_code VARCHAR(64) NOT NULL, " +
                        "upstream_type VARCHAR(24) NOT NULL DEFAULT 'WORKFLOW', " +
                        "upstream_code VARCHAR(64) NOT NULL, " +
                        "window_minutes INT NOT NULL DEFAULT 1440, " +
                        "enabled BOOLEAN NOT NULL DEFAULT TRUE, " +
                        "created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, " +
                        "CONSTRAINT uk_wf_dep UNIQUE (workflow_code, upstream_type, upstream_code))",
                "CREATE INDEX IF NOT EXISTS idx_wf_inst_code_status ON dmp_workflow_instance (workflow_code, status, finished_at)",
                "CREATE INDEX IF NOT EXISTS idx_wf_inst_status_started ON dmp_workflow_instance (status, started_at)",
                "CREATE INDEX IF NOT EXISTS idx_wf_dep_workflow ON dmp_workflow_dependency (workflow_code, enabled)"
        };
        for (String ddl : ddls) {
            try {
                metaJdbc.execute(ddl);
            } catch (Exception ignored) {
            }
        }
    }

    public List<Map<String, Object>> listWorkflows() {
        List<Map<String, Object>> rows = metaJdbc.queryForList("SELECT * FROM dmp_workflow ORDER BY id ASC");
        return rows.stream().map(r -> {
            Map<String, Object> out = new LinkedHashMap<>(r);
            out.put("dag", parseMap(String.valueOf(r.get("dag_json"))));
            out.put("dependencies", dependencyService.listDependencies(String.valueOf(r.get("workflow_code"))));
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
        int timeoutSec = body.get("timeoutSec") instanceof Number n ? Math.max(0, Math.min(n.intValue(), 86400)) : 0;
        int nodeTimeoutSec = body.get("nodeTimeoutSec") instanceof Number n ? Math.max(0, Math.min(n.intValue(), 86400)) : 0;
        Map<String, Object> dag = (Map<String, Object>) body.getOrDefault("dag", Map.of("nodes", List.of(), "edges", List.of()));
        validateAcyclic(dag);

        String dagJson = toJson(dag);
        List<Long> existing = metaJdbc.queryForList("SELECT id FROM dmp_workflow WHERE workflow_code = ?", Long.class, code);
        if (!existing.isEmpty()) {
            metaJdbc.update(
                    "UPDATE dmp_workflow SET workflow_name = ?, description = ?, dag_json = ?, cron_expression = ?, " +
                    "max_retries = ?, retry_interval_sec = ?, timeout_sec = ?, node_timeout_sec = ?, updated_at = CURRENT_TIMESTAMP " +
                    "WHERE workflow_code = ?",
                    name, desc, dagJson, cron, maxRetries, retryIntervalSec, timeoutSec, nodeTimeoutSec, code);
        } else {
            metaJdbc.update(
                    "INSERT INTO dmp_workflow (workflow_code, workflow_name, description, dag_json, cron_expression, " +
                    "max_retries, retry_interval_sec, timeout_sec, node_timeout_sec, status) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'active')",
                    code, name, desc, dagJson, cron, maxRetries, retryIntervalSec, timeoutSec, nodeTimeoutSec);
        }

        if (body.get("dependencies") instanceof List<?> depList) {
            dependencyService.saveDependencies(code, (List<Map<String, Object>>) depList);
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
        metaJdbc.update("DELETE FROM dmp_workflow_dependency WHERE workflow_code = ? OR (upstream_type = 'WORKFLOW' AND upstream_code = ?)", code, code);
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
        return rows.stream().map(this::enrichInstanceRow).toList();
    }

    public Map<String, Object> getInstance(long instanceId) {
        List<Map<String, Object>> rows = metaJdbc.queryForList(
                "SELECT * FROM dmp_workflow_instance WHERE id = ?", instanceId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("工作流运行实例不存在: " + instanceId);
        }
        return enrichInstanceRow(rows.get(0));
    }

    private Map<String, Object> enrichInstanceRow(Map<String, Object> r) {
        Map<String, Object> out = new LinkedHashMap<>(r);
        out.put("nodeStates", parseMap(String.valueOf(r.get("node_states_json"))));
        String logsText = r.get("logs_text") == null ? "" : String.valueOf(r.get("logs_text"));
        out.put("logs", logsText.isBlank() ? List.of() : List.of(logsText.split("\n")));
        return out;
    }

    public Map<String, Object> executeWorkflow(String workflowCode, String triggerType) {
        return executeWorkflow(workflowCode, triggerType, false);
    }

    public Map<String, Object> executeWorkflow(String workflowCode, String triggerType, boolean skipDependencies) {
        String bizDate = LocalDate.now().toString();
        if (!skipDependencies) {
            List<String> unmet = dependencyService.checkUnmetDependencies(workflowCode);
            if (!unmet.isEmpty()) {
                return createWaitingInstance(workflowCode, triggerType, bizDate, unmet);
            }
        }
        Map<String, Object> wf = metaJdbc.queryForMap("SELECT * FROM dmp_workflow WHERE workflow_code = ?", workflowCode);
        int wfTimeoutSec = wf.get("timeout_sec") instanceof Number n ? Math.max(0, n.intValue()) : 0;
        long instanceId = insertInitialInstance(workflowCode, triggerType, bizDate, "RUNNING", null, wfTimeoutSec);
        return runWorkflowInstance(instanceId, workflowCode, triggerType, 0, bizDate);
    }

    /**
     * 异步提交工作流：立即返回 instanceId（WAITING 或 RUNNING），供前端按 instanceId 轮询实时进度与停止。
     */
    public Map<String, Object> submitWorkflowAsync(String workflowCode, String triggerType, boolean skipDependencies) {
        String bizDate = LocalDate.now().toString();
        if (!skipDependencies) {
            List<String> unmet = dependencyService.checkUnmetDependencies(workflowCode);
            if (!unmet.isEmpty()) {
                return createWaitingInstance(workflowCode, triggerType, bizDate, unmet);
            }
        }
        Map<String, Object> wf = metaJdbc.queryForMap("SELECT * FROM dmp_workflow WHERE workflow_code = ?", workflowCode);
        int wfTimeoutSec = wf.get("timeout_sec") instanceof Number n ? Math.max(0, n.intValue()) : 0;
        long instanceId = insertInitialInstance(workflowCode, triggerType, bizDate, "RUNNING", null, wfTimeoutSec);

        DmpExecutorPools.workflowOrchestratorPool().submit(() -> {
            try {
                runWorkflowInstance(instanceId, workflowCode, triggerType, 0, bizDate);
            } catch (Exception e) {
                log.error("Async workflow [{}] instance {} failed unexpectedly: {}", workflowCode, instanceId, e.getMessage(), e);
            }
        });

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("instanceId", instanceId);
        res.put("workflowCode", workflowCode);
        res.put("bizDate", bizDate);
        res.put("status", "RUNNING");
        res.put("executedNode", safeLocalNodeLabel());
        return res;
    }

    /**
     * 供 WAITING 补偿器或人工强制拉起调用：恢复已抢占为 RUNNING 的实例。
     */
    public void resumeWaitingInstanceAsync(long instanceId, String workflowCode, String triggerType, String bizDate) {
        String effectiveBizDate = (bizDate == null || bizDate.isBlank()) ? LocalDate.now().toString() : bizDate;
        metaJdbc.update(
                "UPDATE dmp_workflow_instance SET executed_node = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                safeLocalNodeLabel(), instanceId);
        DmpExecutorPools.workflowOrchestratorPool().submit(() -> {
            try {
                runWorkflowInstance(instanceId, workflowCode, triggerType, 0, effectiveBizDate);
            } catch (Exception e) {
                log.error("Resumed waiting workflow [{}] instance {} failed: {}", workflowCode, instanceId, e.getMessage(), e);
            }
        });
    }

    /**
     * 主动停止工作流实例：WAITING 直接置为 INTERRUPTED；RUNNING 通过 Hazelcast ITopic 全集群广播中断。
     */
    public Map<String, Object> stopInstance(long instanceId) {
        Map<String, Object> inst = getInstance(instanceId);
        String status = str(inst.get("status")).toUpperCase();
        if ("WAITING".equals(status)) {
            int updated = metaJdbc.update(
                    "UPDATE dmp_workflow_instance SET status = 'INTERRUPTED', finished_at = CURRENT_TIMESTAMP, " +
                    "updated_at = CURRENT_TIMESTAMP, waiting_reason = COALESCE(waiting_reason, '') || ' [人工取消等待]', " +
                    "logs_text = COALESCE(logs_text, '') || '\n[" + LocalTime.now().format(TIME_FMT) + "] [INTERRUPTED] 人工取消等待中的工作流实例' " +
                    "WHERE id = ? AND status = 'WAITING'", instanceId);
            if (updated == 1) {
                return getInstance(instanceId);
            }
            // 可能刚被补偿器抢占为 RUNNING，继续走 RUNNING 中断
            status = str(getInstance(instanceId).get("status")).toUpperCase();
        }
        if (!"RUNNING".equals(status)) {
            throw new IllegalStateException("仅 WAITING 或 RUNNING 状态的实例允许停止，当前状态: " + status);
        }
        executionRegistry.broadcastStop(instanceId, false);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("instanceId", instanceId);
        out.put("status", "INTERRUPTING");
        out.put("message", "已向集群广播中断信号，正在停止运行中的节点");
        return out;
    }

    /**
     * 人工跳过上游依赖，立即强制拉起处于 WAITING 状态的实例。
     */
    public Map<String, Object> forceRunWaitingInstance(long instanceId) {
        Map<String, Object> inst = getInstance(instanceId);
        int updated = metaJdbc.update(
                "UPDATE dmp_workflow_instance SET status = 'RUNNING', waiting_reason = '人工跳过依赖强制运行', " +
                "updated_at = CURRENT_TIMESTAMP WHERE id = ? AND status = 'WAITING'", instanceId);
        if (updated != 1) {
            throw new IllegalStateException("仅 WAITING 状态的实例支持强制运行，当前状态: " + inst.get("status"));
        }
        String wfCode = str(inst.get("workflow_code"));
        String triggerType = str(inst.get("trigger_type"));
        String bizDate = str(inst.get("biz_date"));
        resumeWaitingInstanceAsync(instanceId, wfCode, triggerType.isBlank() ? "MANUAL" : triggerType, bizDate);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("instanceId", instanceId);
        out.put("workflowCode", wfCode);
        out.put("status", "RUNNING");
        out.put("message", "已跳过上游依赖并拉起执行");
        return out;
    }

    /**
     * 按日期区间一键补数（Backfill）：逐日注入 ${biz_date} / ${ds} 变量并串行回跑流水线（跳过日常跨任务依赖）。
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

        Map<String, Object> wf = metaJdbc.queryForMap("SELECT * FROM dmp_workflow WHERE workflow_code = ?", workflowCode);
        int wfTimeoutSec = wf.get("timeout_sec") instanceof Number n ? Math.max(0, n.intValue()) : 0;

        List<Map<String, Object>> dailyResults = new ArrayList<>();
        int successDays = 0;
        int failedDays = 0;
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            String bizDate = d.toString();
            long instId = insertInitialInstance(workflowCode, "BF:" + bizDate, bizDate, "RUNNING", null, wfTimeoutSec);
            Map<String, Object> dayRun = runWorkflowInstance(instId, workflowCode, "BF:" + bizDate, 0, bizDate);
            boolean ok = "SUCCESS".equals(dayRun.get("status"));
            if (ok) successDays++; else failedDays++;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("instanceId", instId);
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

    private Map<String, Object> createWaitingInstance(String workflowCode, String triggerType, String bizDate, List<String> unmet) {
        Map<String, Object> wf = metaJdbc.queryForMap("SELECT * FROM dmp_workflow WHERE workflow_code = ?", workflowCode);
        int wfTimeoutSec = wf.get("timeout_sec") instanceof Number n ? Math.max(0, n.intValue()) : 0;
        String reason = "等待上游完成: " + String.join("; ", unmet);
        long instanceId = insertInitialInstance(workflowCode, triggerType, bizDate, "WAITING", reason, wfTimeoutSec);

        List<String> logs = new ArrayList<>();
        appendLog(logs, "工作流 [" + workflowCode + "] 上游依赖未满足，进入 WAITING 状态（每 20 秒自动扫描恢复）：" + reason);
        metaJdbc.update("UPDATE dmp_workflow_instance SET logs_text = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                String.join("\n", logs), instanceId);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("instanceId", instanceId);
        res.put("workflowCode", workflowCode);
        res.put("bizDate", bizDate);
        res.put("status", "WAITING");
        res.put("waitingReason", reason);
        res.put("durationMs", 0L);
        res.put("nodeStates", Map.of());
        res.put("logs", logs);
        return res;
    }

    private long insertInitialInstance(String workflowCode,
                                       String triggerType,
                                       String bizDate,
                                       String status,
                                       String waitingReason,
                                       int timeoutSec) {
        String trig = (triggerType == null || triggerType.isBlank()) ? "MANUAL" : triggerType;
        Timestamp timeoutAt = timeoutSec > 0 ? Timestamp.from(Instant.now().plusSeconds(timeoutSec)) : null;
        String nodeLabel = safeLocalNodeLabel();

        KeyHolder kh = new GeneratedKeyHolder();
        metaJdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO dmp_workflow_instance (workflow_code, trigger_type, biz_date, status, executed_node, waiting_reason, timeout_at, node_states_json, logs_text, duration_ms, started_at, updated_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, '{}', '', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                    new String[]{"id"});
            ps.setString(1, workflowCode);
            ps.setString(2, trig);
            ps.setString(3, bizDate);
            ps.setString(4, status);
            ps.setString(5, nodeLabel);
            ps.setString(6, waitingReason);
            ps.setTimestamp(7, timeoutAt);
            return ps;
        }, kh);
        Map<String, Object> keys = kh.getKeys();
        if (keys != null) {
            Object idVal = keys.get("id") != null ? keys.get("id") : keys.get("ID");
            if (idVal instanceof Number n) {
                return n.longValue();
            }
        }
        Number key = kh.getKey();
        return key == null ? -1L : key.longValue();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> runWorkflowInstance(long instanceId,
                                                    String workflowCode,
                                                    String triggerType,
                                                    int depth,
                                                    String bizDate) {
        if (depth > 3) {
            throw new IllegalStateException("子工作流嵌套深度超过限制 (max=3)");
        }
        long startAll = System.currentTimeMillis();
        Map<String, Object> wf = metaJdbc.queryForMap("SELECT * FROM dmp_workflow WHERE workflow_code = ?", workflowCode);
        int wfMaxRetries = wf.get("max_retries") instanceof Number n ? Math.max(0, n.intValue()) : 1;
        int wfRetrySec = wf.get("retry_interval_sec") instanceof Number n ? Math.max(0, n.intValue()) : 2;
        int wfTimeoutSec = wf.get("timeout_sec") instanceof Number n ? Math.max(0, n.intValue()) : 0;
        int wfNodeTimeoutSec = wf.get("node_timeout_sec") instanceof Number n ? Math.max(0, n.intValue()) : 0;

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

        List<String> logs = Collections.synchronizedList(new ArrayList<>());
        Map<String, Map<String, Object>> nodeStates = new ConcurrentHashMap<>();
        Set<String> failedOrBlocked = ConcurrentHashMap.newKeySet();
        Set<String> remaining = new HashSet<>(nodeMap.keySet());

        boolean localDuckDbAffinity = duckDbPath != null && !":memory:".equalsIgnoreCase(duckDbPath.trim());
        AtomicReference<String> workflowAffinityNodeId = new AtomicReference<>(null);

        WorkflowExecutionRegistry.ExecutionHandle handle = executionRegistry.register(instanceId);
        if (wfTimeoutSec > 0) {
            handle.wfTimeoutTask = DmpExecutorPools.workflowTimeoutScheduler().schedule(
                    () -> executionRegistry.broadcastStop(instanceId, true),
                    wfTimeoutSec, TimeUnit.SECONDS);
        }

        try {
            appendLog(logs, "启动流水线 [" + workflowCode + "]（实例#" + instanceId + "，触发=" + triggerType + "，业务日=" + bizDate +
                    "，共 " + nodes.size() + " 节点，默认重试=" + wfMaxRetries + "次" +
                    (wfTimeoutSec > 0 ? "，总超时=" + wfTimeoutSec + "s" : "") + "）");
            flushInstanceProgress(instanceId, nodeStates, logs);

            java.util.concurrent.Semaphore dagGate = new java.util.concurrent.Semaphore(Math.max(1, Math.min(nodes.size(), 6)));
            ExecutorService pool = DmpExecutorPools.workflowDagPool();
            int layer = 1;

            while (!remaining.isEmpty()) {
                if (handle.isStopped()) {
                    String stopState = handle.timedOut.get() ? "TIMEOUT" : "INTERRUPTED";
                    String stopMsg = handle.timedOut.get() ? "工作流总执行超时，未执行节点已中止" : "工作流已主动停止，未执行节点已中止";
                    for (String remId : remaining) {
                        nodeStates.put(remId, Map.of("status", stopState, "durationMs", 0, "attempts", 0, "message", stopMsg));
                    }
                    appendLog(logs, "[" + stopState + "] " + stopMsg + "，跳过剩余节点: " + remaining);
                    flushInstanceProgress(instanceId, nodeStates, logs);
                    break;
                }

                List<String> ready = remaining.stream().filter(id -> indegree.get(id) == 0).toList();
                if (ready.isEmpty()) {
                    appendLog(logs, "[ERROR] 检测到 DAG 环路，终止执行！");
                    failedOrBlocked.addAll(remaining);
                    break;
                }
                appendLog(logs, "--- 拓扑第 " + (layer++) + " 层并行调度: " + ready + " ---");
                flushInstanceProgress(instanceId, nodeStates, logs);

                List<CompletableFuture<Void>> futures = new ArrayList<>();
                for (String nodeId : ready) {
                    Map<String, Object> node = nodeMap.get(nodeId);
                    boolean parentFailed = parentsMap.get(nodeId).stream().anyMatch(failedOrBlocked::contains);
                    if (parentFailed) {
                        failedOrBlocked.add(nodeId);
                        nodeStates.put(nodeId, Map.of("status", "BLOCKED", "durationMs", 0, "attempts", 0, "message", "上游节点失败已自动阻断"));
                        appendLog(logs, "[BLOCKED] " + str(node.get("title")) + " (" + nodeId + ") 因上游异常阻断");
                        flushInstanceProgress(instanceId, nodeStates, logs);
                        continue;
                    }

                    Map<String, Object> cfg = (Map<String, Object>) node.getOrDefault("cfg", Map.of());
                    int nodeMaxRetries = cfg.get("maxRetries") instanceof Number n ? Math.max(0, Math.min(n.intValue(), 5)) : wfMaxRetries;
                    int nodeRetrySec = cfg.get("retryIntervalSec") instanceof Number n ? Math.max(0, Math.min(n.intValue(), 60)) : wfRetrySec;
                    int nodeTimeoutSec = cfg.get("timeoutSec") instanceof Number n ? Math.max(0, n.intValue()) : wfNodeTimeoutSec;
                    String preferredNodeId = localDuckDbAffinity ? workflowAffinityNodeId.get() : null;

                    CompletableFuture<Void> cf = CompletableFuture.runAsync(() -> {
                        try {
                            dagGate.acquire();
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            failedOrBlocked.add(nodeId);
                            nodeStates.put(nodeId, Map.of("status", "INTERRUPTED", "durationMs", 0, "attempts", 0, "message", "等待调度槽位时被中断"));
                            return;
                        }
                        try {
                            long t0 = System.currentTimeMillis();
                            int attempts = 0;
                            Exception lastEx = null;
                            String terminalNodeStatus = "FAILED";

                            while (attempts <= nodeMaxRetries) {
                                if (handle.isStopped()) {
                                    terminalNodeStatus = handle.timedOut.get() ? "TIMEOUT" : "INTERRUPTED";
                                    lastEx = new WorkflowExecutionRegistry.WorkflowInterruptedException(
                                            handle.timedOut.get() ? "工作流总超时触发中断" : "工作流被主动停止");
                                    break;
                                }
                                attempts++;
                                nodeStates.put(nodeId, Map.of(
                                        "status", "RUNNING",
                                        "durationMs", System.currentTimeMillis() - t0,
                                        "attempts", attempts,
                                        "message", "正在执行 (第" + attempts + "次)"));
                                flushInstanceProgress(instanceId, nodeStates, logs);

                                try {
                                    DistributedTaskDispatcher.DispatchResult dr = distributedTaskDispatcher.dispatchDagNode(
                                            node, depth, preferredNodeId, nodeTimeoutSec,
                                            handle::trackFuture, handle::untrackFuture);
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
                                    appendLog(logs, "[SUCCESS] [" + dr.executedNode() + "] " + str(node.get("title")) +
                                            " (第" + attempts + "次, " + cost + "ms): " + dr.message());
                                    flushInstanceProgress(instanceId, nodeStates, logs);
                                    lastEx = null;
                                    break;
                                } catch (WorkflowExecutionRegistry.WorkflowInterruptedException wie) {
                                    lastEx = wie;
                                    terminalNodeStatus = handle.timedOut.get() ? "TIMEOUT" : "INTERRUPTED";
                                    break;
                                } catch (WorkflowExecutionRegistry.NodeTimeoutException nte) {
                                    lastEx = nte;
                                    terminalNodeStatus = "TIMEOUT";
                                    if (attempts <= nodeMaxRetries && !handle.isStopped()) {
                                        appendLog(logs, "[TIMEOUT RETRY " + attempts + "/" + nodeMaxRetries + "] " + str(node.get("title")) +
                                                " 超时（" + nte.getMessage() + "），" + nodeRetrySec + "s 后自动重试...");
                                        flushInstanceProgress(instanceId, nodeStates, logs);
                                        if (!sleepInterruptibly(nodeRetrySec, handle)) {
                                            terminalNodeStatus = handle.timedOut.get() ? "TIMEOUT" : "INTERRUPTED";
                                            break;
                                        }
                                    }
                                } catch (Exception ex) {
                                    lastEx = ex;
                                    terminalNodeStatus = "FAILED";
                                    if (attempts <= nodeMaxRetries && !handle.isStopped()) {
                                        appendLog(logs, "[RETRY " + attempts + "/" + nodeMaxRetries + "] " + str(node.get("title")) +
                                                " 失败（" + ex.getMessage() + "），" + nodeRetrySec + "s 后自动重试...");
                                        flushInstanceProgress(instanceId, nodeStates, logs);
                                        if (!sleepInterruptibly(nodeRetrySec, handle)) {
                                            terminalNodeStatus = handle.timedOut.get() ? "TIMEOUT" : "INTERRUPTED";
                                            break;
                                        }
                                    }
                                }
                            }

                            if (lastEx != null) {
                                long cost = System.currentTimeMillis() - t0;
                                failedOrBlocked.add(nodeId);
                                String errMsg = lastEx.getMessage() == null ? "执行失败" : lastEx.getMessage();
                                nodeStates.put(nodeId, Map.of(
                                        "status", terminalNodeStatus,
                                        "durationMs", cost,
                                        "attempts", attempts,
                                        "message", errMsg));
                                appendLog(logs, "[" + terminalNodeStatus + "] " + str(node.get("title")) +
                                        " (共" + attempts + "次, " + cost + "ms): " + errMsg);
                                flushInstanceProgress(instanceId, nodeStates, logs);
                            }
                        } finally {
                            dagGate.release();
                        }
                    }, pool);
                    handle.trackFuture(cf);
                    futures.add(cf);
                }

                try {
                    CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
                } catch (Exception ignored) {
                    // 单节点被 cancel(true) 时 allOf 可能抛 CompletionException，由状态集合统一收口
                }

                for (String nodeId : ready) {
                    remaining.remove(nodeId);
                    for (String child : childrenMap.get(nodeId)) {
                        indegree.put(child, indegree.get(child) - 1);
                    }
                }
            }

            long totalMs = System.currentTimeMillis() - startAll;
            String finalStatus = determineFinalStatus(handle, nodeStates, failedOrBlocked);
            appendLog(logs, "流水线结束 [" + finalStatus + "]，总耗时 " + totalMs + "ms");

            if ("FAILED".equals(finalStatus) || "TIMEOUT".equals(finalStatus)) {
                List<String> failedSummary = new ArrayList<>();
                for (var e : nodeStates.entrySet()) {
                    String st = str(e.getValue().get("status"));
                    if ("FAILED".equals(st) || "TIMEOUT".equals(st)) {
                        failedSummary.add(e.getKey() + "(" + st + "): " + e.getValue().get("message"));
                    }
                }
                alertNotificationService.notifyFailure(
                        "WORKFLOW",
                        workflowCode,
                        "[mini-dmp 告警] 流水线执行" + ("TIMEOUT".equals(finalStatus) ? "超时" : "失败") + "：" + workflowCode,
                        "实例 ID：" + instanceId + "\n触发方式：" + triggerType + "\n业务日期：" + bizDate +
                                "\n耗时：" + totalMs + "ms\n异常节点：" + String.join("; ", failedSummary));
            }

            String statesJson = toJson(nodeStates);
            String logsText = String.join("\n", logs);

            metaJdbc.update(
                    "UPDATE dmp_workflow_instance SET status = ?, node_states_json = ?, logs_text = ?, " +
                    "duration_ms = ?, updated_at = CURRENT_TIMESTAMP, finished_at = CURRENT_TIMESTAMP WHERE id = ?",
                    finalStatus, statesJson, logsText, (int) Math.min(Integer.MAX_VALUE, totalMs), instanceId);

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("instanceId", instanceId);
            res.put("workflowCode", workflowCode);
            res.put("bizDate", bizDate);
            res.put("status", finalStatus);
            res.put("durationMs", totalMs);
            res.put("nodeStates", nodeStates);
            res.put("logs", new ArrayList<>(logs));
            return res;
        } finally {
            executionRegistry.unregister(instanceId);
        }
    }

    private String determineFinalStatus(WorkflowExecutionRegistry.ExecutionHandle handle,
                                        Map<String, Map<String, Object>> nodeStates,
                                        Set<String> failedOrBlocked) {
        if (handle.timedOut.get()) {
            return "TIMEOUT";
        }
        if (handle.cancelled.get()) {
            return "INTERRUPTED";
        }
        boolean anyTimeout = nodeStates.values().stream().anyMatch(v -> "TIMEOUT".equals(v.get("status")));
        if (anyTimeout) {
            return "TIMEOUT";
        }
        return failedOrBlocked.isEmpty() ? "SUCCESS" : "FAILED";
    }

    private boolean sleepInterruptibly(int sec, WorkflowExecutionRegistry.ExecutionHandle handle) {
        if (sec <= 0) return !handle.isStopped();
        long end = System.currentTimeMillis() + sec * 1000L;
        while (System.currentTimeMillis() < end) {
            if (handle.isStopped()) return false;
            try {
                Thread.sleep(Math.min(200L, Math.max(1L, end - System.currentTimeMillis())));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return !handle.isStopped();
    }

    private void flushInstanceProgress(long instanceId, Map<String, Map<String, Object>> nodeStates, List<String> logs) {
        if (instanceId <= 0) return;
        try {
            String statesJson = toJson(nodeStates);
            String logsText;
            synchronized (logs) {
                logsText = String.join("\n", logs);
            }
            metaJdbc.update(
                    "UPDATE dmp_workflow_instance SET node_states_json = ?, logs_text = ?, updated_at = CURRENT_TIMESTAMP " +
                    "WHERE id = ? AND status = 'RUNNING'",
                    statesJson, logsText, instanceId);
        } catch (Exception ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    public String executeSingleNodeLocally(Map<String, Object> node, int depth) throws Exception {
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
                Map<String, Object> subWf = metaJdbc.queryForMap("SELECT * FROM dmp_workflow WHERE workflow_code = ?", subCode);
                int subTimeoutSec = subWf.get("timeout_sec") instanceof Number n ? Math.max(0, n.intValue()) : 0;
                String today = LocalDate.now().toString();
                long subInstId = insertInitialInstance(subCode, "SUB_FLOW", today, "RUNNING", null, subTimeoutSec);
                Map<String, Object> subRes = runWorkflowInstance(subInstId, subCode, "SUB_FLOW", depth + 1, today);
                if (!"SUCCESS".equals(subRes.get("status"))) {
                    throw new IllegalStateException("子工作流 " + subCode + " 执行失败: " + subRes.get("status"));
                }
                yield "子工作流 [" + subCode + "] 执行成功";
            }
            case "DELAY" -> {
                long delayMs = cfg.get("delayMs") instanceof Number n ? Math.max(0L, n.longValue()) : 1000L;
                Thread.sleep(delayMs);
                yield "延时等待 " + delayMs + "ms 完成";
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

    private String safeLocalNodeLabel() {
        try {
            return clusterMonitorService.localNodeLabel();
        } catch (Exception e) {
            return "local";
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
