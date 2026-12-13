package com.minidmp.common;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ExecutorAndGovernancePhase3Test {

    @Test
    void testAllFiveSharedPoolsNamedDaemonAndStatsExposed() throws Exception {
        Future<String> batchThread = DmpExecutorPools.syncBatchPool()
                .submit(() -> Thread.currentThread().getName() + ":" + Thread.currentThread().isDaemon());
        Future<String> shardThread = DmpExecutorPools.syncShardPool()
                .submit(() -> Thread.currentThread().getName() + ":" + Thread.currentThread().isDaemon());
        Future<String> wfThread = DmpExecutorPools.workflowDagPool()
                .submit(() -> Thread.currentThread().getName() + ":" + Thread.currentThread().isDaemon());
        Future<String> mdiThread = DmpExecutorPools.etlMdiPool()
                .submit(() -> Thread.currentThread().getName() + ":" + Thread.currentThread().isDaemon());
        Future<String> cdcThread = DmpExecutorPools.cdcScheduler()
                .schedule(() -> Thread.currentThread().getName() + ":" + Thread.currentThread().isDaemon(), 1, TimeUnit.MILLISECONDS);

        assertTrue(batchThread.get(5, TimeUnit.SECONDS).startsWith("dmp-sync-batch-"));
        assertTrue(batchThread.get().endsWith(":true"));
        assertTrue(shardThread.get(5, TimeUnit.SECONDS).startsWith("dmp-sync-shard-"));
        assertTrue(shardThread.get().endsWith(":true"));
        assertTrue(wfThread.get(5, TimeUnit.SECONDS).startsWith("dmp-wf-dag-"));
        assertTrue(wfThread.get().endsWith(":true"));
        assertTrue(mdiThread.get(5, TimeUnit.SECONDS).startsWith("dmp-etl-mdi-"));
        assertTrue(mdiThread.get().endsWith(":true"));
        assertTrue(cdcThread.get(5, TimeUnit.SECONDS).startsWith("dmp-cdc-sched-"));
        assertTrue(cdcThread.get().endsWith(":true"));

        Map<String, Object> stats = DmpExecutorPools.getPoolStats();
        assertEquals(6, stats.size());
        assertTrue(stats.containsKey("syncBatch"));
        assertTrue(stats.containsKey("syncShard"));
        assertTrue(stats.containsKey("workflowDag"));
        assertTrue(stats.containsKey("etlMdi"));
        assertTrue(stats.containsKey("reportAsync"));
        assertTrue(stats.containsKey("cdcScheduler"));
    }

    @Test
    void testCredentialRedactionAndIdentifierGuards() {
        String redacted = SqlIdentifierValidator.redactCredentials(
                "jdbc:mysql://host/db?user=root&password=TopSecret123&token=abc_999");
        assertFalse(redacted.contains("TopSecret123"));
        assertFalse(redacted.contains("abc_999"));
        assertTrue(redacted.contains("password=******"));
        assertTrue(redacted.contains("token=******"));

        assertEquals("ods.t_orders", SqlIdentifierValidator.requireSafeTableName("ods.t_orders", "targetTable"));
        assertThrows(IllegalArgumentException.class,
                () -> SqlIdentifierValidator.requireSafeTableName("ods.t_orders; DROP TABLE x", "targetTable"));
        assertThrows(IllegalArgumentException.class,
                () -> SqlIdentifierValidator.requireSafeIdentifier("id OR 1=1", "primaryKeyCol"));
    }
}
