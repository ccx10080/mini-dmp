package com.minidmp.workflow;

import com.hazelcast.cluster.Member;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.minidmp.scheduler.AlertNotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * WAITING 依赖等待补偿扫描器 & 僵尸 RUNNING 实例自动回收器：
 * - 每 20 秒通过 Hazelcast 分布式锁单点扫描一次 WAITING 实例，上游全部就绪后 CAS 抢占并恢复执行
 * - 对等待超时的 WAITING 实例自动标为 TIMEOUT 并发送告警
 * - 对所在节点已失联的孤儿 RUNNING 实例自动标为 FAILED，防止控制台永久卡死在运行中
 */
@Component
public class WaitingWorkflowRecoveryScheduler {

    private static final Logger log = LoggerFactory.getLogger(WaitingWorkflowRecoveryScheduler.class);
    private static final String LOCK_MAP = "dmp-scheduler-locks";
    private static final String LOCK_KEY = "waiting-wf-scan";

    private final JdbcTemplate metaJdbc;
    private final HazelcastInstance hazelcastInstance;
    private final WorkflowDependencyService dependencyService;
    private final WorkflowDagEngine workflowDagEngine;
    private final WorkflowExecutionRegistry executionRegistry;
    private final AlertNotificationService alertNotificationService;

    public WaitingWorkflowRecoveryScheduler(JdbcTemplate metaJdbc,
                                            HazelcastInstance hazelcastInstance,
                                            WorkflowDependencyService dependencyService,
                                            @Lazy WorkflowDagEngine workflowDagEngine,
                                            WorkflowExecutionRegistry executionRegistry,
                                            AlertNotificationService alertNotificationService) {
        this.metaJdbc = metaJdbc;
        this.hazelcastInstance = hazelcastInstance;
        this.dependencyService = dependencyService;
        this.workflowDagEngine = workflowDagEngine;
        this.executionRegistry = executionRegistry;
        this.alertNotificationService = alertNotificationService;
    }

    @Scheduled(fixedDelay = 20_000, initialDelay = 15_000)
    public void scheduledScan() {
        scanOnce();
    }

    /**
     * 执行一轮 WAITING 补偿与孤儿 RUNNING 回收（可供定时任务或测试直接调用）。
     */
    public int scanOnce() {
        if (!hazelcastInstance.getLifecycleService().isRunning()) {
            return 0;
        }
        IMap<String, String> locks = hazelcastInstance.getMap(LOCK_MAP);
        boolean locked = false;
        try {
            locked = locks.tryLock(LOCK_KEY, 0, TimeUnit.SECONDS, 15, TimeUnit.SECONDS);
            if (!locked) {
                return 0;
            }
            int resumed = processWaitingInstances();
            recoverOrphanRunningInstances();
            return resumed;
        } catch (Exception e) {
            log.warn("Waiting workflow scan encountered error: {}", e.getMessage());
            return 0;
        } finally {
            if (locked) {
                try {
                    locks.unlock(LOCK_KEY);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private int processWaitingInstances() {
        List<Map<String, Object>> waiting = metaJdbc.queryForList(
                "SELECT id, workflow_code, trigger_type, biz_date, timeout_at " +
                "FROM dmp_workflow_instance WHERE status = 'WAITING' ORDER BY started_at ASC LIMIT 50");
        int resumed = 0;
        Instant now = Instant.now();

        for (Map<String, Object> row : waiting) {
            long id = ((Number) row.get("id")).longValue();
            String wfCode = String.valueOf(row.get("workflow_code"));
            String triggerType = row.get("trigger_type") == null ? "CRON" : String.valueOf(row.get("trigger_type"));
            String bizDate = row.get("biz_date") == null ? "" : String.valueOf(row.get("biz_date"));
            Timestamp timeoutAt = (Timestamp) row.get("timeout_at");

            if (timeoutAt != null && timeoutAt.toInstant().isBefore(now)) {
                int timedOut = metaJdbc.update(
                        "UPDATE dmp_workflow_instance SET status = 'TIMEOUT', finished_at = CURRENT_TIMESTAMP, " +
                        "updated_at = CURRENT_TIMESTAMP, waiting_reason = COALESCE(waiting_reason, '') || ' [等待上游超时]' " +
                        "WHERE id = ? AND status = 'WAITING'", id);
                if (timedOut == 1) {
                    log.warn("Waiting workflow instance {} [{}] timed out.", id, wfCode);
                    alertNotificationService.notifyFailure(
                            "WORKFLOW", wfCode,
                            "[mini-dmp 告警] 流水线等待上游超时：" + wfCode,
                            "实例 ID：" + id + "\n触发方式：" + triggerType + "\n状态：WAITING -> TIMEOUT");
                }
                continue;
            }

            List<String> unmet = dependencyService.checkUnmetDependencies(wfCode);
            if (unmet.isEmpty()) {
                int claimed = metaJdbc.update(
                        "UPDATE dmp_workflow_instance SET status = 'RUNNING', waiting_reason = NULL, updated_at = CURRENT_TIMESTAMP " +
                        "WHERE id = ? AND status = 'WAITING'", id);
                if (claimed == 1) {
                    log.info("Dependencies met for waiting instance {} [{}], resuming execution.", id, wfCode);
                    workflowDagEngine.resumeWaitingInstanceAsync(id, wfCode, triggerType, bizDate);
                    resumed++;
                }
            } else {
                metaJdbc.update(
                        "UPDATE dmp_workflow_instance SET waiting_reason = ?, updated_at = CURRENT_TIMESTAMP " +
                        "WHERE id = ? AND status = 'WAITING'",
                        "等待上游完成: " + String.join("; ", unmet), id);
            }
        }
        return resumed;
    }

    private void recoverOrphanRunningInstances() {
        Set<String> liveNodes = new HashSet<>();
        for (Member m : hazelcastInstance.getCluster().getMembers()) {
            liveNodes.add(m.getAddress().getHost() + ":" + m.getAddress().getPort());
        }
        Timestamp staleBefore = Timestamp.from(Instant.now().minus(60, ChronoUnit.SECONDS));
        List<Map<String, Object>> running = metaJdbc.queryForList(
                "SELECT id, workflow_code, executed_node FROM dmp_workflow_instance " +
                "WHERE status = 'RUNNING' AND updated_at < ? LIMIT 50", staleBefore);

        for (Map<String, Object> row : running) {
            long id = ((Number) row.get("id")).longValue();
            if (executionRegistry.isRunningLocally(id)) {
                continue;
            }
            String executedNode = row.get("executed_node") == null ? "" : String.valueOf(row.get("executed_node"));
            if (!executedNode.isBlank() && !liveNodes.contains(executedNode)) {
                metaJdbc.update(
                        "UPDATE dmp_workflow_instance SET status = 'FAILED', finished_at = CURRENT_TIMESTAMP, " +
                        "updated_at = CURRENT_TIMESTAMP, logs_text = COALESCE(logs_text, '') || '\n[ERROR] 执行节点 ' || ? || ' 已失联，实例自动回收为 FAILED' " +
                        "WHERE id = ? AND status = 'RUNNING'", executedNode, id);
                log.warn("Recovered orphan RUNNING workflow instance {} from dead node {}", id, executedNode);
            }
        }
    }
}
