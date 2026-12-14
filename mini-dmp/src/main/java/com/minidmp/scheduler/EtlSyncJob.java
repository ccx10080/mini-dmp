package com.minidmp.scheduler;

import com.hazelcast.core.HazelcastInstance;
import com.minidmp.config.HazelcastConfig;
import com.minidmp.engine.DuckDbQueryEngine;
import com.minidmp.governance.DqcRuleEngine;
import com.minidmp.metadata.MetadataCollectorService;
import com.minidmp.sync.DataIntegrationService;
import com.minidmp.workflow.WorkflowDagEngine;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobDataMap;
import org.quartz.JobExecutionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 通用 Quartz 调度执行器：支持 SQL_ETL、METADATA_SCAN、DQC_CHECK、SYNC_TASK 及 WORKFLOW（DAG 总调度）。
 */
@Component
@DisallowConcurrentExecution
public class EtlSyncJob implements Job {

    private static final Logger log = LoggerFactory.getLogger(EtlSyncJob.class);

    private static final String DEFAULT_DWS_SQL =
            "CREATE OR REPLACE TABLE dws.dws_trade_order_1d AS " +
            "SELECT t.pay_date, s.region_name, t.channel_code AS channel, " +
            "SUM(t.pay_amt) AS pay_amount, COUNT(DISTINCT t.order_id) AS paid_order_cnt " +
            "FROM dwd.dwd_trade_order_detail t " +
            "LEFT JOIN dim.dim_store s ON t.store_id = s.store_id " +
            "WHERE t.order_status IN ('PAID', 'COMPLETED') " +
            "GROUP BY t.pay_date, s.region_name, t.channel_code";

    private final DuckDbQueryEngine duckDbQueryEngine;
    private final DqcRuleEngine dqcRuleEngine;
    private final MetadataCollectorService metadataCollectorService;
    private final DataIntegrationService dataIntegrationService;
    private final WorkflowDagEngine workflowDagEngine;
    private final HazelcastInstance hazelcastInstance;
    private final JdbcTemplate metaJdbc;

    public EtlSyncJob(DuckDbQueryEngine duckDbQueryEngine,
                      DqcRuleEngine dqcRuleEngine,
                      MetadataCollectorService metadataCollectorService,
                      @Lazy DataIntegrationService dataIntegrationService,
                      @Lazy WorkflowDagEngine workflowDagEngine,
                      HazelcastInstance hazelcastInstance,
                      JdbcTemplate metaJdbc) {
        this.duckDbQueryEngine = duckDbQueryEngine;
        this.dqcRuleEngine = dqcRuleEngine;
        this.metadataCollectorService = metadataCollectorService;
        this.dataIntegrationService = dataIntegrationService;
        this.workflowDagEngine = workflowDagEngine;
        this.hazelcastInstance = hazelcastInstance;
        this.metaJdbc = metaJdbc;
    }

    @Override
    public void execute(JobExecutionContext context) {
        long start = System.currentTimeMillis();
        String jobName = context.getJobDetail().getKey().getName();
        String jobGroup = context.getJobDetail().getKey().getGroup();
        JobDataMap data = context.getMergedJobDataMap();
        String jobType = data.getString("jobType") == null ? "SQL_ETL" : data.getString("jobType");
        String targetRef = data.getString("targetRef") == null ? "ds_local_duckdb" : data.getString("targetRef");
        String customSql = data.getString("customSql");
        String triggerType = context.getTrigger().getKey().getName().startsWith("MT_") ? "MANUAL" : "CRON";

        String status = "SUCCESS";
        String message;
        try {
            switch (jobType.toUpperCase()) {
                case "METADATA_SCAN" -> {
                    Map<String, Object> res = metadataCollectorService.scanDatasource(targetRef);
                    message = "扫描完成: 表=" + res.get("syncedTables") + ", 字段=" + res.get("syncedColumns");
                }
                case "DQC_CHECK" -> {
                    long tableId = Long.parseLong(targetRef.trim());
                    List<Map<String, Object>> res = dqcRuleEngine.runRulesForTable(tableId);
                    message = "DQC 校验通过: 共执行 " + res.size() + " 条规则";
                }
                case "SYNC_TASK" -> {
                    Map<String, Object> res = dataIntegrationService.executeTask(targetRef, triggerType);
                    message = "数据集成完成: 读取=" + res.get("readRows") + ", 写入=" + res.get("writtenRows");
                }
                case "WORKFLOW" -> {
                    Map<String, Object> res = workflowDagEngine.executeWorkflow(targetRef, triggerType);
                    String wfStatus = String.valueOf(res.get("status"));
                    if ("WAITING".equals(wfStatus)) {
                        status = "WAITING";
                        message = "DAG 流水线进入 WAITING 等待上游: " + res.get("waitingReason");
                    } else {
                        message = "DAG 流水线执行结束 [" + wfStatus + "]，耗时 " + res.get("durationMs") + "ms";
                        if (!"SUCCESS".equals(wfStatus)) {
                            throw new IllegalStateException(message);
                        }
                    }
                }
                default -> {
                    dqcRuleEngine.runRulesForTable(1L);
                    String sqlToRun = (customSql != null && !customSql.isBlank()) ? customSql : DEFAULT_DWS_SQL;
                    duckDbQueryEngine.executeUpdate(sqlToRun);
                    hazelcastInstance.getMap(HazelcastConfig.METRIC_QUERY_CACHE).clear();
                    message = "分层 SQL 加工完成并已刷新 Hazelcast 查询缓存";
                }
            }
            log.info("Job [{}] ({}) succeeded: {}", jobName, jobType, message);
        } catch (Exception e) {
            status = "FAILED";
            message = e.getMessage();
            log.error("Job [{}] ({}) failed: {}", jobName, jobType, message);
        }

        long costMs = System.currentTimeMillis() - start;
        metaJdbc.update(
                "INSERT INTO dmp_job_execution_log (job_name, job_group, job_type, trigger_type, status, message, duration_ms, finished_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)",
                jobName, jobGroup, jobType, triggerType, status, message, costMs);
    }
}
