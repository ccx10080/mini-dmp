package com.minidmp.common;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 全局共享有界命名线程池注册中心：
 * 替代各引擎按请求临时创建 Executors.newFixedThreadPool / newScheduledThreadPool，
 * 避免高并发请求下线程无限膨胀，并按业务隔离批量调度池、分片执行池与 CDC 定时轮询池防止嵌套死锁。
 */
@Component
public class DmpExecutorPools {

    private static final ThreadPoolExecutor SYNC_BATCH_POOL = buildPool("dmp-sync-batch", 4, 12, 128);
    private static final ThreadPoolExecutor SYNC_SHARD_POOL = buildPool("dmp-sync-shard", 4, 16, 256);
    private static final ThreadPoolExecutor WORKFLOW_ORCHESTRATOR_POOL = buildPool("dmp-wf-orch", 2, 8, 64);
    private static final ThreadPoolExecutor WORKFLOW_DAG_POOL = buildPool("dmp-wf-dag", 4, 12, 128);
    private static final ThreadPoolExecutor WORKFLOW_NODE_POOL = buildPool("dmp-wf-node", 4, 16, 128);
    private static final ThreadPoolExecutor ETL_MDI_POOL = buildPool("dmp-etl-mdi", 4, 12, 128);
    private static final ThreadPoolExecutor REPORT_ASYNC_POOL = buildPool("dmp-report-async", 2, 6, 64);
    private static final ScheduledThreadPoolExecutor CDC_SCHEDULER_POOL = buildScheduledPool("dmp-cdc-sched", 4);
    private static final ScheduledThreadPoolExecutor WORKFLOW_TIMEOUT_POOL = buildScheduledPool("dmp-wf-timeout", 2);

    public static ExecutorService syncBatchPool() {
        return SYNC_BATCH_POOL;
    }

    public static ExecutorService syncShardPool() {
        return SYNC_SHARD_POOL;
    }

    public static ExecutorService workflowOrchestratorPool() {
        return WORKFLOW_ORCHESTRATOR_POOL;
    }

    public static ExecutorService workflowDagPool() {
        return WORKFLOW_DAG_POOL;
    }

    public static ExecutorService workflowNodePool() {
        return WORKFLOW_NODE_POOL;
    }

    public static ExecutorService etlMdiPool() {
        return ETL_MDI_POOL;
    }

    public static ExecutorService reportAsyncPool() {
        return REPORT_ASYNC_POOL;
    }

    public static ScheduledExecutorService cdcScheduler() {
        return CDC_SCHEDULER_POOL;
    }

    public static ScheduledExecutorService workflowTimeoutScheduler() {
        return WORKFLOW_TIMEOUT_POOL;
    }

    public static Map<String, Object> getPoolStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("syncBatch", describe(SYNC_BATCH_POOL));
        stats.put("syncShard", describe(SYNC_SHARD_POOL));
        stats.put("workflowOrchestrator", describe(WORKFLOW_ORCHESTRATOR_POOL));
        stats.put("workflowDag", describe(WORKFLOW_DAG_POOL));
        stats.put("workflowNode", describe(WORKFLOW_NODE_POOL));
        stats.put("etlMdi", describe(ETL_MDI_POOL));
        stats.put("reportAsync", describe(REPORT_ASYNC_POOL));
        stats.put("cdcScheduler", describe(CDC_SCHEDULER_POOL));
        stats.put("workflowTimeout", describe(WORKFLOW_TIMEOUT_POOL));
        return stats;
    }

    private static Map<String, Object> describe(ThreadPoolExecutor p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("corePoolSize", p.getCorePoolSize());
        m.put("maxPoolSize", p.getMaximumPoolSize());
        m.put("activeCount", p.getActiveCount());
        m.put("poolSize", p.getPoolSize());
        m.put("queueSize", p.getQueue().size());
        m.put("completedTaskCount", p.getCompletedTaskCount());
        return m;
    }

    private static ThreadFactory namedDaemonFactory(String prefix) {
        AtomicInteger seq = new AtomicInteger(1);
        return r -> {
            Thread t = new Thread(r, prefix + "-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
    }

    private static ThreadPoolExecutor buildPool(String prefix, int core, int max, int queueCapacity) {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                core,
                max,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                namedDaemonFactory(prefix),
                new ThreadPoolExecutor.CallerRunsPolicy()
        );
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private static ScheduledThreadPoolExecutor buildScheduledPool(String prefix, int core) {
        ScheduledThreadPoolExecutor exec = new ScheduledThreadPoolExecutor(core, namedDaemonFactory(prefix));
        exec.setRemoveOnCancelPolicy(true);
        exec.setKeepAliveTime(60L, TimeUnit.SECONDS);
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    @PreDestroy
    public void shutdownAll() {
        SYNC_BATCH_POOL.shutdown();
        SYNC_SHARD_POOL.shutdown();
        WORKFLOW_ORCHESTRATOR_POOL.shutdown();
        WORKFLOW_DAG_POOL.shutdown();
        WORKFLOW_NODE_POOL.shutdown();
        ETL_MDI_POOL.shutdown();
        REPORT_ASYNC_POOL.shutdown();
        CDC_SCHEDULER_POOL.shutdownNow();
        WORKFLOW_TIMEOUT_POOL.shutdownNow();
    }
}
