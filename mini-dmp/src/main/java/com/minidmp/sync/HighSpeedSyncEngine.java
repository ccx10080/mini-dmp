package com.minidmp.sync;

import com.minidmp.cluster.ClusterMonitorService;
import com.minidmp.cluster.TokenBucketRateLimiter;
import com.minidmp.common.DmpExecutorPools;
import com.minidmp.config.DuckDbConfig;
import com.minidmp.datasource.model.DatasourceConfig;
import org.duckdb.DuckDBAppender;
import org.duckdb.DuckDBConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * DataX 级双向高速同步引擎：
 * 1. 源端支持 splitPk 多线程区间分片 + 流式游标读取（防 OOM）
 * 2. 全量同步支持影子表原子切换（Atomic Shadow Swap）：失败自动清理影子表、零空表窗口
 * 3. UPSERT 支持按目标库方言下推原生 Upsert SQL（MySQL / PostgreSQL / DuckDB / H2 / Oracle），失败平滑降级
 * 4. 内置脏数据容错通道：批次异常自动降级逐行隔离并落审计样本，超出条数/比例阈值立即熔断
 * 5. 支持源表加列自动 Schema 演进（ADD_COLUMN / IGNORE / STRICT）
 * 6. 支持分片级断点续传（Shard Checkpoint & Resume）与单分片指数退避重试（Exponential Backoff Retry）
 */
@Component
public class HighSpeedSyncEngine {

    private static final Logger log = LoggerFactory.getLogger(HighSpeedSyncEngine.class);
    private static final int MAX_STORED_DIRTY_SAMPLES = 500;
    private static final long MAX_BACKOFF_MS = 30_000L;

    private final DuckDbConfig duckDbConfig;
    private final ClusterMonitorService clusterMonitorService;

    public HighSpeedSyncEngine(DuckDbConfig duckDbConfig, ClusterMonitorService clusterMonitorService) {
        this.duckDbConfig = duckDbConfig;
        this.clusterMonitorService = clusterMonitorService;
    }

    public record DirtyRecord(long rowIndex, String errorReason, Map<String, Object> rowData) {}

    public record ShardSpec(int shardIndex, int shardTotal, Long rangeLow, Long rangeHigh, String sql) {}

    public record ShardProgress(
            int shardIndex,
            int shardTotal,
            Long rangeLow,
            Long rangeHigh,
            String shardSql,
            String status,
            long readRows,
            long writtenRows,
            long dirtyRows,
            int retryCount,
            String errorMessage
    ) {}

    @FunctionalInterface
    public interface ShardCheckpointListener {
        void onShardEvent(ShardProgress progress);
    }

    /**
     * 不可重试的确定性同步异常（如 STRICT 模式结构漂移、脏数据超阈值熔断、主键缺失等）。
     */
    public static class NonRetryableSyncException extends IllegalStateException {
        public NonRetryableSyncException(String message) {
            super(message);
        }

        public NonRetryableSyncException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public record SyncOptions(
            String sourceDsCode,
            long maxRowsPerSec,
            long maxBytesPerSec,
            int maxSourceConcurrency,
            int maxDirtyRecords,
            double maxDirtyRatio,
            boolean atomicSwap,
            String upsertStrategy,
            String schemaEvolution,
            int maxRetries,
            long retryBackoffMs,
            boolean resumeMode,
            List<ShardSpec> presetShards,
            Set<Integer> completedShardIndexes,
            ShardCheckpointListener checkpointListener
    ) {
        public SyncOptions(String sourceDsCode,
                           long maxRowsPerSec,
                           long maxBytesPerSec,
                           int maxSourceConcurrency,
                           int maxDirtyRecords,
                           double maxDirtyRatio,
                           boolean atomicSwap,
                           String upsertStrategy) {
            this(sourceDsCode, maxRowsPerSec, maxBytesPerSec, maxSourceConcurrency,
                    maxDirtyRecords, maxDirtyRatio, atomicSwap, upsertStrategy,
                    "ADD_COLUMN", 2, 500L, false, List.of(), Set.of(), null);
        }

        public SyncOptions(String sourceDsCode,
                           long maxRowsPerSec,
                           long maxBytesPerSec,
                           int maxSourceConcurrency,
                           int maxDirtyRecords,
                           double maxDirtyRatio,
                           boolean atomicSwap,
                           String upsertStrategy,
                           String schemaEvolution,
                           int maxRetries,
                           long retryBackoffMs) {
            this(sourceDsCode, maxRowsPerSec, maxBytesPerSec, maxSourceConcurrency,
                    maxDirtyRecords, maxDirtyRatio, atomicSwap, upsertStrategy,
                    schemaEvolution, maxRetries, retryBackoffMs, false, List.of(), Set.of(), null);
        }

        public static SyncOptions defaults() {
            return new SyncOptions("", 0L, 0L, 0, 0, 0.0, true, "AUTO");
        }
    }

    public record SyncExecutionResult(
            long readRows,
            long writtenRows,
            long dirtyRows,
            String newWatermark,
            boolean usedDuckDbAppender,
            boolean atomicSwapped,
            String writeStrategy,
            int effectiveParallelism,
            long durationMs,
            long rowsPerSec,
            List<DirtyRecord> dirtyRecords,
            List<String> evolvedColumns,
            int retryCount,
            int totalShards,
            int completedShards,
            int skippedShards
    ) {}

    private record IndexedRow(long rowIndex, Object[] values) {}

    private record PreparedSchema(
            List<String> writeColumns,
            int[] sourceColIndexes,
            List<String> evolvedColumns,
            boolean projectionFiltered
    ) {}

    private record ShardRunOutcome(long readRows, long writtenRows, long dirtyRows, String maxWatermark) {}

    public SyncExecutionResult execute(
            String srcEngine, DatasourceConfig srcCfg, String baseSelectSql,
            String tgtEngine, DatasourceConfig tgtCfg, String targetTable,
            String syncMode, String pkCol, String incCol, String splitPk,
            int batchSize, int requestedParallelism) throws Exception {
        return execute(srcEngine, srcCfg, baseSelectSql, tgtEngine, tgtCfg, targetTable,
                syncMode, pkCol, incCol, splitPk, batchSize, requestedParallelism, SyncOptions.defaults());
    }

    public SyncExecutionResult execute(
            String srcEngine, DatasourceConfig srcCfg, String baseSelectSql,
            String tgtEngine, DatasourceConfig tgtCfg, String targetTable,
            String syncMode, String pkCol, String incCol, String splitPk,
            int batchSize, int requestedParallelism,
            String sourceDsCode, long maxRowsPerSec, long maxBytesPerSec, int maxSourceConcurrency) throws Exception {
        SyncOptions opts = new SyncOptions(
                sourceDsCode, maxRowsPerSec, maxBytesPerSec, maxSourceConcurrency,
                0, 0.0, true, "AUTO");
        return execute(srcEngine, srcCfg, baseSelectSql, tgtEngine, tgtCfg, targetTable,
                syncMode, pkCol, incCol, splitPk, batchSize, requestedParallelism, opts);
    }

    public SyncExecutionResult execute(
            String srcEngine, DatasourceConfig srcCfg, String baseSelectSql,
            String tgtEngine, DatasourceConfig tgtCfg, String targetTable,
            String syncMode, String pkCol, String incCol, String splitPk,
            int batchSize, int requestedParallelism, SyncOptions options) throws Exception {

        SyncOptions opts = options == null ? SyncOptions.defaults() : options;
        long startMs = System.currentTimeMillis();
        int parallelism = Math.max(1, Math.min(requestedParallelism, 16));
        int maxRetries = Math.max(0, Math.min(opts.maxRetries(), 5));
        long baseBackoffMs = Math.max(0L, opts.retryBackoffMs());
        String evolutionPolicy = normalizeEvolutionPolicy(opts.schemaEvolution());
        boolean dirtyToleranceEnabled = opts.maxDirtyRecords() > 0 || opts.maxDirtyRatio() > 0.0;
        boolean isFullMode = "FULL".equalsIgnoreCase(syncMode);
        boolean isUpsertMode = "UPSERT".equalsIgnoreCase(syncMode);
        boolean resumeMode = opts.resumeMode();

        // 1. 探测源端列元信息（0~1 行轻量探测）
        List<String> sourceColumns = new ArrayList<>();
        List<String> sourceSqlTypes = new ArrayList<>();
        try (Connection probeConn = openSourceConnection(srcEngine, srcCfg);
             Statement probeStmt = probeConn.createStatement();
             ResultSet probeRs = probeStmt.executeQuery("SELECT * FROM (" + baseSelectSql + ") _probe LIMIT 1")) {
            ResultSetMetaData meta = probeRs.getMetaData();
            int colCount = meta.getColumnCount();
            Object[] sampleRow = probeRs.next() ? readRowArray(probeRs, colCount) : null;
            for (int i = 1; i <= colCount; i++) {
                sourceColumns.add(meta.getColumnLabel(i));
                sourceSqlTypes.add(inferSqlType(sampleRow == null ? null : sampleRow[i - 1], meta.getColumnTypeName(i)));
            }
        }
        if (sourceColumns.isEmpty()) {
            return new SyncExecutionResult(0, 0, 0, null, false, false, "NOOP", 1,
                    System.currentTimeMillis() - startMs, 0, List.of(), List.of(), 0, 0, 0, 0);
        }

        // 2. 全量同步影子表原子切换准备 + 自动 Schema 演进（ADD_COLUMN / IGNORE / STRICT）
        boolean useShadowSwap = isFullMode && opts.atomicSwap() && !resumeMode;
        String writeTarget = useShadowSwap ? buildShadowTableName(targetTable) : targetTable;

        int srcPkIdx = findColumnIndex(sourceColumns, pkCol);
        PreparedSchema prepared = prepareAndEvolveTargetTable(
                tgtEngine, tgtCfg, writeTarget, sourceColumns, sourceSqlTypes,
                syncMode, pkCol, srcPkIdx, useShadowSwap, resumeMode, evolutionPolicy);

        List<String> writeColumns = prepared.writeColumns();
        int[] sourceColIndexes = prepared.sourceColIndexes();
        List<String> evolvedColumns = prepared.evolvedColumns();
        int incColIdx = findColumnIndex(writeColumns, incCol);
        int pkColIdx = findColumnIndex(writeColumns, pkCol);
        int splitPkWriteIdx = findColumnIndex(writeColumns, splitPk);

        // 3. 计算写入策略（DuckDBAppender / 原生 Upsert 下推 / JDBC 批量重写）
        boolean targetIsDuckDb = "duckdb".equalsIgnoreCase(tgtEngine);
        boolean useAppender = targetIsDuckDb && !isUpsertMode && !dirtyToleranceEnabled && !prepared.projectionFiltered();
        String nativeUpsertSql = null;
        if (isUpsertMode && pkColIdx >= 0 && !"DELETE_INSERT".equalsIgnoreCase(opts.upsertStrategy())) {
            nativeUpsertSql = buildNativeUpsertSql(tgtEngine, writeTarget, writeColumns, writeColumns.get(pkColIdx));
        }

        String initialStrategy;
        if (useAppender) {
            initialStrategy = useShadowSwap ? "DUCKDB_APPENDER+ATOMIC_SWAP" : "DUCKDB_APPENDER";
        } else if (nativeUpsertSql != null) {
            initialStrategy = "NATIVE_UPSERT_" + normalizeEngineTag(tgtEngine);
        } else if (isUpsertMode) {
            initialStrategy = "DELETE_INSERT";
        } else {
            initialStrategy = useShadowSwap ? "JDBC_BATCH+ATOMIC_SWAP" : "JDBC_BATCH";
        }
        AtomicReference<String> effectiveStrategy = new AtomicReference<>(initialStrategy);

        // 4. 构建或复用分片列表（支持断点续传跳过已完成分片）
        List<ShardSpec> allShards = (resumeMode && opts.presetShards() != null && !opts.presetShards().isEmpty())
                ? opts.presetShards()
                : buildShardSpecs(srcEngine, srcCfg, baseSelectSql, splitPk, parallelism);
        Set<Integer> completedSet = opts.completedShardIndexes() == null ? Set.of() : opts.completedShardIndexes();
        List<ShardSpec> pendingShards = new ArrayList<>();
        int skippedCount = 0;

        for (ShardSpec shard : allShards) {
            if (completedSet.contains(shard.shardIndex())) {
                skippedCount++;
            } else {
                pendingShards.add(shard);
                notifyCheckpoint(opts.checkpointListener(), new ShardProgress(
                        shard.shardIndex(), shard.shardTotal(), shard.rangeLow(), shard.rangeHigh(),
                        shard.sql(), "PENDING", 0L, 0L, 0L, 0, null));
            }
        }

        if (pendingShards.isEmpty()) {
            return new SyncExecutionResult(0, 0, 0, null, useAppender, false,
                    effectiveStrategy.get(), 1, Math.max(1L, System.currentTimeMillis() - startMs), 0,
                    List.of(), evolvedColumns, 0, allShards.size(), allShards.size(), skippedCount);
        }

        int workerThreads = Math.min(pendingShards.size(), parallelism);
        AtomicLong globalRowSeq = new AtomicLong(0);
        AtomicLong readCounter = new AtomicLong(0);
        AtomicLong writeCounter = new AtomicLong(0);
        AtomicLong dirtyCounter = new AtomicLong(0);
        AtomicInteger totalRetryCounter = new AtomicInteger(0);
        AtomicInteger completedShardCounter = new AtomicInteger(skippedCount);
        List<DirtyRecord> dirtySamples = Collections.synchronizedList(new ArrayList<>());
        AtomicReference<String> maxWatermark = new AtomicReference<>(null);
        AtomicReference<Throwable> firstError = new AtomicReference<>(null);
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(opts.maxRowsPerSec(), opts.maxBytesPerSec());
        Object duckWriteLock = new Object();

        java.util.concurrent.Semaphore shardGate = new java.util.concurrent.Semaphore(workerThreads);
        ExecutorService shardPool = DmpExecutorPools.syncShardPool();
        boolean swapped = false;
        try {
            final String resolvedUpsertSql = nativeUpsertSql;
            final boolean allowRangeCleanupOnRetry = !isUpsertMode && !useShadowSwap
                    && splitPk != null && !splitPk.isBlank() && splitPkWriteIdx >= 0;

            List<Future<?>> futures = new ArrayList<>();
            for (ShardSpec shard : pendingShards) {
                futures.add(shardPool.submit(() -> {
                    shardGate.acquireUninterruptibly();
                    try {
                        executeShardWithRetry(
                                shard, srcEngine, srcCfg, tgtEngine, tgtCfg, writeTarget,
                                sourceColumns.size(), writeColumns, sourceColIndexes,
                                syncMode, pkCol, pkColIdx, incColIdx, splitPk,
                                allowRangeCleanupOnRetry, useAppender, resolvedUpsertSql,
                                batchSize, maxRetries, baseBackoffMs, opts,
                                effectiveStrategy, limiter, duckWriteLock,
                                globalRowSeq, readCounter, writeCounter, dirtyCounter,
                                totalRetryCounter, completedShardCounter, dirtySamples, maxWatermark);
                    } catch (Throwable t) {
                        firstError.compareAndSet(null, t);
                    } finally {
                        shardGate.release();
                    }
                }));
            }

            for (Future<?> f : futures) {
                f.get();
            }

            if (firstError.get() != null) {
                Throwable err = firstError.get();
                if (err instanceof NonRetryableSyncException nre) throw nre;
                throw new IllegalStateException(err.getMessage(), err);
            }

            // 校验全局脏数据比例阈值
            long totalRead = readCounter.get();
            long totalDirty = dirtyCounter.get();
            if (opts.maxDirtyRatio() > 0.0 && totalRead > 0) {
                double actualRatio = (double) totalDirty / totalRead;
                if (actualRatio > opts.maxDirtyRatio()) {
                    throw new NonRetryableSyncException(String.format(
                            "脏数据比例 %.2f%% (%d/%d) 超出阈值 %.2f%%，同步已中止",
                            actualRatio * 100.0, totalDirty, totalRead, opts.maxDirtyRatio() * 100.0));
                }
            }

            // 5. 全量同步成功：执行影子表原子切换
            if (useShadowSwap) {
                atomicSwapTables(tgtEngine, tgtCfg, writeTarget, targetTable);
                swapped = true;
            }
        } catch (Throwable t) {
            if (useShadowSwap && !swapped) {
                dropTableQuietly(tgtEngine, tgtCfg, writeTarget);
            }
            if (t instanceof Exception ex) throw ex;
            throw new IllegalStateException(t.getMessage(), t);
        }

        long costMs = Math.max(1L, System.currentTimeMillis() - startMs);
        long written = writeCounter.get();
        long dirty = dirtyCounter.get();
        long rps = (written * 1000L) / costMs;
        int totalRetries = totalRetryCounter.get();
        log.info("HighSpeedSync completed: read={}, written={}, dirty={}, strategy={}, swap={}, evolved={}, retries={}, shards={}/{} (skipped={}), {}ms ({} rows/s)",
                readCounter.get(), written, dirty, effectiveStrategy.get(), swapped,
                evolvedColumns, totalRetries, completedShardCounter.get(), allShards.size(), skippedCount, costMs, rps);

        return new SyncExecutionResult(
                readCounter.get(), written, dirty, maxWatermark.get(),
                useAppender, swapped, effectiveStrategy.get(), workerThreads, costMs, rps,
                new ArrayList<>(dirtySamples), evolvedColumns, totalRetries,
                allShards.size(), completedShardCounter.get(), skippedCount);
    }

    /**
     * 单分片执行 + 指数退避重试 + 分片级 Checkpoint 状态回调。
     */
    private void executeShardWithRetry(
            ShardSpec shard,
            String srcEngine, DatasourceConfig srcCfg,
            String tgtEngine, DatasourceConfig tgtCfg, String writeTarget,
            int sourceColCount, List<String> writeColumns, int[] sourceColIndexes,
            String syncMode, String pkCol, int pkColIdx, int incColIdx, String splitPk,
            boolean allowRangeCleanupOnRetry, boolean useAppender, String nativeUpsertSql,
            int batchSize, int maxRetries, long baseBackoffMs, SyncOptions opts,
            AtomicReference<String> effectiveStrategy, TokenBucketRateLimiter limiter, Object duckWriteLock,
            AtomicLong globalRowSeq, AtomicLong readCounter, AtomicLong writeCounter, AtomicLong dirtyCounter,
            AtomicInteger totalRetryCounter, AtomicInteger completedShardCounter,
            List<DirtyRecord> dirtySamples, AtomicReference<String> maxWatermark) throws Exception {

        int shardRetryCount = 0;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            if (attempt > 0) {
                long sleepMs = Math.min(MAX_BACKOFF_MS, baseBackoffMs * (1L << (attempt - 1)));
                log.warn("Shard {}/{} retrying (attempt {}/{}) after {}ms backoff",
                        shard.shardIndex(), shard.shardTotal(), attempt, maxRetries, sleepMs);
                sleepBackoff(sleepMs);
                if (allowRangeCleanupOnRetry && shard.rangeLow() != null && shard.rangeHigh() != null) {
                    cleanupShardRange(tgtEngine, tgtCfg, writeTarget, splitPk, shard.rangeLow(), shard.rangeHigh());
                }
            }

            notifyCheckpoint(opts.checkpointListener(), new ShardProgress(
                    shard.shardIndex(), shard.shardTotal(), shard.rangeLow(), shard.rangeHigh(),
                    shard.sql(), "RUNNING", 0L, 0L, 0L, shardRetryCount, null));

            boolean acquiredSource = false;
            try {
                while (opts.maxSourceConcurrency() > 0
                        && clusterMonitorService != null
                        && !clusterMonitorService.tryAcquireSourceSlot(opts.sourceDsCode(), opts.maxSourceConcurrency())) {
                    Thread.sleep(100);
                }
                acquiredSource = opts.maxSourceConcurrency() > 0 && clusterMonitorService != null;

                ShardRunOutcome outcome = executeSingleShardOnce(
                        shard, srcEngine, srcCfg, tgtEngine, tgtCfg, writeTarget,
                        sourceColCount, writeColumns, sourceColIndexes,
                        syncMode, pkCol, pkColIdx, incColIdx,
                        useAppender, nativeUpsertSql, batchSize, opts,
                        effectiveStrategy, limiter, duckWriteLock,
                        globalRowSeq, dirtyCounter, dirtySamples);

                readCounter.addAndGet(outcome.readRows());
                writeCounter.addAndGet(outcome.writtenRows());
                if (outcome.maxWatermark() != null) {
                    updateMaxWatermark(maxWatermark, outcome.maxWatermark());
                }
                completedShardCounter.incrementAndGet();
                notifyCheckpoint(opts.checkpointListener(), new ShardProgress(
                        shard.shardIndex(), shard.shardTotal(), shard.rangeLow(), shard.rangeHigh(),
                        shard.sql(), "COMPLETED", outcome.readRows(), outcome.writtenRows(), outcome.dirtyRows(),
                        shardRetryCount, null));
                return;
            } catch (Throwable ex) {
                boolean nonRetryable = (ex instanceof NonRetryableSyncException) || isNonRetryableError(ex);
                if (nonRetryable || attempt >= maxRetries) {
                    notifyCheckpoint(opts.checkpointListener(), new ShardProgress(
                            shard.shardIndex(), shard.shardTotal(), shard.rangeLow(), shard.rangeHigh(),
                            shard.sql(), "FAILED", 0L, 0L, 0L, shardRetryCount, compactError(ex)));
                    if (ex instanceof Exception e) throw e;
                    throw new IllegalStateException(ex.getMessage(), ex);
                }
                shardRetryCount++;
                totalRetryCounter.incrementAndGet();
            } finally {
                if (acquiredSource && clusterMonitorService != null) {
                    clusterMonitorService.releaseSourceSlot(opts.sourceDsCode());
                }
            }
        }
    }

    /**
     * 单分片流式读取并分批写入目标表。
     */
    private ShardRunOutcome executeSingleShardOnce(
            ShardSpec shard,
            String srcEngine, DatasourceConfig srcCfg,
            String tgtEngine, DatasourceConfig tgtCfg, String writeTarget,
            int sourceColCount, List<String> writeColumns, int[] sourceColIndexes,
            String syncMode, String pkCol, int pkColIdx, int incColIdx,
            boolean useAppender, String nativeUpsertSql, int batchSize, SyncOptions opts,
            AtomicReference<String> effectiveStrategy, TokenBucketRateLimiter limiter, Object duckWriteLock,
            AtomicLong globalRowSeq, AtomicLong globalDirtyCounter, List<DirtyRecord> dirtySamples) throws Exception {

        long shardRead = 0L;
        long shardWritten = 0L;
        long shardDirty = 0L;
        AtomicReference<String> shardMaxWatermark = new AtomicReference<>(null);

        try (Connection srcConn = openSourceConnection(srcEngine, srcCfg)) {
            if ("postgres".equalsIgnoreCase(srcEngine) || "postgresql".equalsIgnoreCase(srcEngine)) {
                srcConn.setAutoCommit(false);
            }
            try (Statement stmt = srcConn.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
                if ("mysql".equalsIgnoreCase(srcEngine) || "mariadb".equalsIgnoreCase(srcEngine)) {
                    stmt.setFetchSize(Integer.MIN_VALUE);
                } else {
                    stmt.setFetchSize(batchSize);
                }
                try (ResultSet rs = stmt.executeQuery(shard.sql())) {
                    if (useAppender) {
                        List<IndexedRow> batch = new ArrayList<>(batchSize);
                        long batchBytes = 0L;
                        while (rs.next()) {
                            Object[] row = readProjectedRow(rs, sourceColCount, sourceColIndexes);
                            long rowIdx = globalRowSeq.incrementAndGet();
                            shardRead++;
                            batch.add(new IndexedRow(rowIdx, row));
                            batchBytes += estimateRowBytes(row);
                            if (incColIdx >= 0 && row[incColIdx] != null) {
                                updateMaxWatermark(shardMaxWatermark, String.valueOf(row[incColIdx]));
                            }
                            if (batch.size() >= batchSize) {
                                limiter.acquire(batch.size(), batchBytes);
                                if (clusterMonitorService != null) {
                                    clusterMonitorService.recordThroughput(batch.size(), batchBytes);
                                }
                                shardWritten += flushBatchWithDuckDbAppender(tgtCfg, writeTarget, batch, duckWriteLock);
                                batch = new ArrayList<>(batchSize);
                                batchBytes = 0L;
                            }
                        }
                        if (!batch.isEmpty()) {
                            limiter.acquire(batch.size(), batchBytes);
                            if (clusterMonitorService != null) {
                                clusterMonitorService.recordThroughput(batch.size(), batchBytes);
                            }
                            shardWritten += flushBatchWithDuckDbAppender(tgtCfg, writeTarget, batch, duckWriteLock);
                        }
                    } else {
                        boolean dirtyTolerance = opts.maxDirtyRecords() > 0 || opts.maxDirtyRatio() > 0.0;
                        boolean isUpsert = "UPSERT".equalsIgnoreCase(syncMode) && pkColIdx >= 0;
                        String placeholders = String.join(", ", writeColumns.stream().map(c -> "?").toList());
                        String plainInsertSql = "INSERT INTO " + writeTarget + " (" + String.join(", ", writeColumns) + ") VALUES (" + placeholders + ")";
                        String deleteSql = isUpsert ? "DELETE FROM " + writeTarget + " WHERE " + pkCol + " = ?" : null;
                        boolean useNativeUpsert = isUpsert && nativeUpsertSql != null;

                        try (Connection tgtConn = openTargetConnection(tgtEngine, tgtCfg)) {
                            tgtConn.setAutoCommit(false);
                            PreparedStatement nativePs = useNativeUpsert ? tgtConn.prepareStatement(nativeUpsertSql) : null;
                            PreparedStatement insPs = tgtConn.prepareStatement(plainInsertSql);
                            PreparedStatement delPs = deleteSql == null ? null : tgtConn.prepareStatement(deleteSql);

                            try {
                                List<IndexedRow> batch = new ArrayList<>(batchSize);
                                long batchBytes = 0L;
                                while (rs.next()) {
                                    Object[] row = readProjectedRow(rs, sourceColCount, sourceColIndexes);
                                    long rowIdx = globalRowSeq.incrementAndGet();
                                    shardRead++;
                                    batch.add(new IndexedRow(rowIdx, row));
                                    batchBytes += estimateRowBytes(row);
                                    if (incColIdx >= 0 && row[incColIdx] != null) {
                                        updateMaxWatermark(shardMaxWatermark, String.valueOf(row[incColIdx]));
                                    }
                                    if (batch.size() >= batchSize) {
                                        limiter.acquire(batch.size(), batchBytes);
                                        if (clusterMonitorService != null) {
                                            clusterMonitorService.recordThroughput(batch.size(), batchBytes);
                                        }
                                        BatchWriteStats st = flushJdbcBatch(
                                                tgtConn, writeTarget, writeColumns, isUpsert, pkCol, pkColIdx,
                                                dirtyTolerance, useNativeUpsert, nativePs, insPs, delPs,
                                                batch, opts, effectiveStrategy, globalDirtyCounter, dirtySamples);
                                        useNativeUpsert = st.stillUseNativeUpsert();
                                        shardWritten += st.written();
                                        shardDirty += st.dirty();
                                        batch = new ArrayList<>(batchSize);
                                        batchBytes = 0L;
                                    }
                                }
                                if (!batch.isEmpty()) {
                                    limiter.acquire(batch.size(), batchBytes);
                                    if (clusterMonitorService != null) {
                                        clusterMonitorService.recordThroughput(batch.size(), batchBytes);
                                    }
                                    BatchWriteStats st = flushJdbcBatch(
                                            tgtConn, writeTarget, writeColumns, isUpsert, pkCol, pkColIdx,
                                            dirtyTolerance, useNativeUpsert, nativePs, insPs, delPs,
                                            batch, opts, effectiveStrategy, globalDirtyCounter, dirtySamples);
                                    shardWritten += st.written();
                                    shardDirty += st.dirty();
                                }
                            } finally {
                                closeQuietly(nativePs);
                                closeQuietly(insPs);
                                closeQuietly(delPs);
                            }
                        }
                    }
                }
            }
        }
        return new ShardRunOutcome(shardRead, shardWritten, shardDirty, shardMaxWatermark.get());
    }

    private record BatchWriteStats(long written, long dirty, boolean stillUseNativeUpsert) {}

    private BatchWriteStats flushJdbcBatch(
            Connection conn, String targetTable, List<String> columns,
            boolean isUpsert, String pkCol, int pkColIdx, boolean dirtyTolerance,
            boolean useNativeUpsert, PreparedStatement nativePs, PreparedStatement insPs, PreparedStatement delPs,
            List<IndexedRow> rawBatch, SyncOptions opts, AtomicReference<String> effectiveStrategy,
            AtomicLong globalDirtyCounter, List<DirtyRecord> dirtySamples) throws SQLException {

        long written = 0L;
        long dirty = 0L;

        List<IndexedRow> validBatch = new ArrayList<>(rawBatch.size());
        for (IndexedRow ir : rawBatch) {
            if (isUpsert && ir.values()[pkColIdx] == null) {
                if (dirtyTolerance) {
                    recordDirty(ir, columns, "UPSERT 主键列 [" + pkCol + "] 值为空",
                            opts, globalDirtyCounter, dirtySamples);
                    dirty++;
                    continue;
                } else {
                    throw new NonRetryableSyncException("UPSERT 主键列 [" + pkCol + "] 存在 NULL 值（第 " + ir.rowIndex() + " 行）");
                }
            }
            validBatch.add(ir);
        }
        if (validBatch.isEmpty()) {
            return new BatchWriteStats(0L, dirty, useNativeUpsert);
        }

        if (useNativeUpsert && nativePs != null) {
            try {
                executeSingleStatementBatch(nativePs, validBatch, columns.size());
                conn.commit();
                written += validBatch.size();
                return new BatchWriteStats(written, dirty, true);
            } catch (SQLException ex) {
                safeRollback(conn);
                if (isMissingConstraintForUpsert(ex)) {
                    log.warn("Native UPSERT on {} fell back to DELETE+INSERT: {}", targetTable, ex.getMessage());
                    useNativeUpsert = false;
                    effectiveStrategy.set("DELETE_INSERT_FALLBACK");
                } else if (dirtyTolerance) {
                    long[] counts = isolateBatchRowByRow(conn, nativePs, null, validBatch, columns, pkColIdx,
                            opts, globalDirtyCounter, dirtySamples);
                    return new BatchWriteStats(written + counts[0], dirty + counts[1], true);
                } else {
                    throw ex;
                }
            }
        }

        try {
            if (isUpsert && delPs != null) {
                for (IndexedRow ir : validBatch) {
                    delPs.setObject(1, ir.values()[pkColIdx]);
                    delPs.addBatch();
                }
                delPs.executeBatch();
            }
            executeSingleStatementBatch(insPs, validBatch, columns.size());
            conn.commit();
            written += validBatch.size();
        } catch (SQLException ex) {
            safeRollback(conn);
            if (!dirtyTolerance) {
                throw ex;
            }
            long[] counts = isolateBatchRowByRow(conn, insPs, isUpsert ? delPs : null, validBatch, columns, pkColIdx,
                    opts, globalDirtyCounter, dirtySamples);
            written += counts[0];
            dirty += counts[1];
        }
        return new BatchWriteStats(written, dirty, useNativeUpsert);
    }

    private long flushBatchWithDuckDbAppender(DatasourceConfig tgtCfg, String targetTable,
                                              List<IndexedRow> batch, Object duckWriteLock) throws SQLException {
        String schema = targetTable.contains(".") ? targetTable.substring(0, targetTable.indexOf('.')) : "main";
        String table = targetTable.contains(".") ? targetTable.substring(targetTable.indexOf('.') + 1) : targetTable;
        synchronized (duckWriteLock) {
            try (Connection rawConn = openTargetConnection("duckdb", tgtCfg)) {
                DuckDBConnection duckConn = rawConn.unwrap(DuckDBConnection.class);
                try (DuckDBAppender appender = duckConn.createAppender(schema, table)) {
                    for (IndexedRow ir : batch) {
                        appender.beginRow();
                        for (Object val : ir.values()) {
                            appendValue(appender, val);
                        }
                        appender.endRow();
                    }
                    appender.flush();
                }
            }
        }
        return batch.size();
    }

    /**
     * 按目标库方言生成自动加列 DDL（供 Schema Evolution 执行及单元测试验证）。
     */
    public String buildAddColumnSql(String tgtEngine, String targetTable, String columnName, String sqlType) {
        String eng = tgtEngine == null ? "" : tgtEngine.toLowerCase(Locale.ROOT);
        if (eng.contains("oracle")) {
            return "ALTER TABLE " + targetTable + " ADD (" + columnName + " " + sqlType + ")";
        }
        if (eng.contains("duckdb") || eng.contains("postgres") || eng.contains("h2")) {
            return "ALTER TABLE " + targetTable + " ADD COLUMN IF NOT EXISTS " + columnName + " " + sqlType;
        }
        return "ALTER TABLE " + targetTable + " ADD COLUMN " + columnName + " " + sqlType;
    }

    /**
     * 按目标库方言生成原生 UPSERT SQL（供执行引擎下推及单元测试验证）。
     */
    public String buildNativeUpsertSql(String tgtEngine, String targetTable, List<String> columns, String pkCol) {
        if (columns == null || columns.isEmpty() || pkCol == null || pkCol.isBlank()) {
            return null;
        }
        String eng = tgtEngine == null ? "" : tgtEngine.toLowerCase(Locale.ROOT);
        String colList = String.join(", ", columns);
        String placeholders = String.join(", ", columns.stream().map(c -> "?").toList());
        List<String> nonPkCols = columns.stream().filter(c -> !c.equalsIgnoreCase(pkCol)).toList();

        if (eng.contains("mysql") || eng.contains("mariadb")) {
            String updateClause = nonPkCols.isEmpty()
                    ? pkCol + " = VALUES(" + pkCol + ")"
                    : String.join(", ", nonPkCols.stream().map(c -> c + " = VALUES(" + c + ")").toList());
            return "INSERT INTO " + targetTable + " (" + colList + ") VALUES (" + placeholders + ") " +
                    "ON DUPLICATE KEY UPDATE " + updateClause;
        }
        if (eng.contains("postgres") || eng.contains("duckdb")) {
            if (nonPkCols.isEmpty()) {
                return "INSERT INTO " + targetTable + " (" + colList + ") VALUES (" + placeholders + ") " +
                        "ON CONFLICT (" + pkCol + ") DO NOTHING";
            }
            String updateClause = String.join(", ", nonPkCols.stream().map(c -> c + " = EXCLUDED." + c).toList());
            return "INSERT INTO " + targetTable + " (" + colList + ") VALUES (" + placeholders + ") " +
                    "ON CONFLICT (" + pkCol + ") DO UPDATE SET " + updateClause;
        }
        if (eng.contains("h2")) {
            return "MERGE INTO " + targetTable + " (" + colList + ") KEY(" + pkCol + ") VALUES (" + placeholders + ")";
        }
        if (eng.contains("oracle")) {
            String selectDual = String.join(", ", columns.stream().map(c -> "? AS " + c).toList());
            StringBuilder sb = new StringBuilder();
            sb.append("MERGE INTO ").append(targetTable).append(" t USING (SELECT ").append(selectDual)
              .append(" FROM DUAL) s ON (t.").append(pkCol).append(" = s.").append(pkCol).append(") ");
            if (!nonPkCols.isEmpty()) {
                String upd = String.join(", ", nonPkCols.stream().map(c -> "t." + c + " = s." + c).toList());
                sb.append("WHEN MATCHED THEN UPDATE SET ").append(upd).append(" ");
            }
            String srcCols = String.join(", ", columns.stream().map(c -> "s." + c).toList());
            sb.append("WHEN NOT MATCHED THEN INSERT (").append(colList).append(") VALUES (").append(srcCols).append(")");
            return sb.toString();
        }
        return null;
    }

    /**
     * 准备目标表并按策略执行 Schema 演进（ADD_COLUMN / IGNORE / STRICT）。
     */
    private PreparedSchema prepareAndEvolveTargetTable(
            String tgtEngine, DatasourceConfig tgtCfg, String targetTable,
            List<String> sourceColumns, List<String> sourceSqlTypes,
            String syncMode, String pkCol, int pkColIdx,
            boolean isShadowTable, boolean resumeMode, String evolutionPolicy) throws Exception {

        List<String> evolvedCols = new ArrayList<>();
        try (Connection conn = openTargetConnection(tgtEngine, tgtCfg); Statement stmt = conn.createStatement()) {
            if (("duckdb".equalsIgnoreCase(tgtEngine) || "h2".equalsIgnoreCase(tgtEngine)
                    || "postgres".equalsIgnoreCase(tgtEngine) || "postgresql".equalsIgnoreCase(tgtEngine))
                    && targetTable.contains(".")) {
                String schema = targetTable.substring(0, targetTable.indexOf('.'));
                stmt.execute("CREATE SCHEMA IF NOT EXISTS " + schema);
            }

            boolean dropAndRecreate = isShadowTable || ("FULL".equalsIgnoreCase(syncMode) && !resumeMode);
            if (dropAndRecreate) {
                stmt.execute("DROP TABLE IF EXISTS " + targetTable);
            }

            boolean existed = !dropAndRecreate && tableExists(conn, targetTable);
            if (!existed) {
                boolean attachPk = "UPSERT".equalsIgnoreCase(syncMode) && pkColIdx >= 0 && pkCol != null && !pkCol.isBlank();
                List<String> defs = new ArrayList<>();
                for (int i = 0; i < sourceColumns.size(); i++) {
                    String def = sourceColumns.get(i) + " " + sourceSqlTypes.get(i);
                    if (attachPk && i == pkColIdx) {
                        def += " PRIMARY KEY";
                    }
                    defs.add(def);
                }
                stmt.execute("CREATE TABLE IF NOT EXISTS " + targetTable + " (" + String.join(", ", defs) + ")");
                return new PreparedSchema(sourceColumns, identityIndexes(sourceColumns.size()), evolvedCols, false);
            }

            // 目标表已存在：探测现有列并执行 Schema Evolution
            Set<String> existingLower = new HashSet<>();
            try (ResultSet rs = stmt.executeQuery("SELECT * FROM " + targetTable + " WHERE 1 = 0")) {
                ResultSetMetaData meta = rs.getMetaData();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    existingLower.add(meta.getColumnLabel(i).toLowerCase(Locale.ROOT));
                }
            }

            List<Integer> extraIndexes = new ArrayList<>();
            List<String> extraNames = new ArrayList<>();
            for (int i = 0; i < sourceColumns.size(); i++) {
                String col = sourceColumns.get(i);
                if (!existingLower.contains(col.toLowerCase(Locale.ROOT))) {
                    extraIndexes.add(i);
                    extraNames.add(col);
                }
            }

            if (extraIndexes.isEmpty()) {
                return new PreparedSchema(sourceColumns, identityIndexes(sourceColumns.size()), evolvedCols, false);
            }

            if ("STRICT".equals(evolutionPolicy)) {
                throw new NonRetryableSyncException(
                        "目标表 [" + targetTable + "] 存在结构漂移（STRICT 模式阻断），源表新增列：" + String.join(", ", extraNames));
            }

            if ("IGNORE".equals(evolutionPolicy)) {
                List<String> keptCols = new ArrayList<>();
                List<Integer> keptIdx = new ArrayList<>();
                for (int i = 0; i < sourceColumns.size(); i++) {
                    if (existingLower.contains(sourceColumns.get(i).toLowerCase(Locale.ROOT))) {
                        keptCols.add(sourceColumns.get(i));
                        keptIdx.add(i);
                    }
                }
                if (keptCols.isEmpty()) {
                    throw new NonRetryableSyncException("目标表 [" + targetTable + "] 与源表无任何匹配列（IGNORE 模式）");
                }
                int[] idxArr = keptIdx.stream().mapToInt(Integer::intValue).toArray();
                log.info("Schema evolution IGNORE on {}: skipped extra source columns {}", targetTable, extraNames);
                return new PreparedSchema(keptCols, idxArr, evolvedCols, true);
            }

            // 默认 ADD_COLUMN：自动对目标表执行 ALTER TABLE ADD COLUMN
            for (int idx : extraIndexes) {
                String colName = sourceColumns.get(idx);
                String sqlType = sourceSqlTypes.get(idx);
                String ddl = buildAddColumnSql(tgtEngine, targetTable, colName, sqlType);
                stmt.execute(ddl);
                evolvedCols.add(colName);
                log.info("Schema evolution ADD_COLUMN applied on {}: {}", targetTable, ddl);
            }
            return new PreparedSchema(sourceColumns, identityIndexes(sourceColumns.size()), evolvedCols, false);
        }
    }

    private List<ShardSpec> buildShardSpecs(String srcEngine, DatasourceConfig srcCfg, String baseSelectSql,
                                            String splitPk, int parallelism) {
        if (parallelism <= 1 || splitPk == null || splitPk.isBlank()) {
            return List.of(new ShardSpec(0, 1, null, null, baseSelectSql));
        }
        try (Connection conn = openSourceConnection(srcEngine, srcCfg);
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT MIN(" + splitPk + "), MAX(" + splitPk + ") FROM (" + baseSelectSql + ") _rng")) {
            if (!rs.next() || rs.getObject(1) == null || rs.getObject(2) == null) {
                return List.of(new ShardSpec(0, 1, null, null, baseSelectSql));
            }
            Object minObj = rs.getObject(1);
            Object maxObj = rs.getObject(2);
            if (!(minObj instanceof Number minNum) || !(maxObj instanceof Number maxNum)) {
                return List.of(new ShardSpec(0, 1, null, null, baseSelectSql));
            }
            long min = minNum.longValue();
            long max = maxNum.longValue();
            long span = max - min + 1;
            if (span <= parallelism) {
                return List.of(new ShardSpec(0, 1, min, max, baseSelectSql));
            }
            long step = (long) Math.ceil((double) span / parallelism);
            List<long[]> ranges = new ArrayList<>();
            for (int i = 0; i < parallelism; i++) {
                long low = min + i * step;
                if (low > max) break;
                long high = (i == parallelism - 1) ? max : Math.min(max, low + step - 1);
                ranges.add(new long[]{low, high});
            }
            if (ranges.isEmpty()) {
                return List.of(new ShardSpec(0, 1, null, null, baseSelectSql));
            }
            int total = ranges.size();
            List<ShardSpec> shards = new ArrayList<>(total);
            for (int i = 0; i < total; i++) {
                long low = ranges.get(i)[0];
                long high = ranges.get(i)[1];
                String sql = "SELECT * FROM (" + baseSelectSql + ") _shd WHERE " + splitPk + " >= " + low + " AND " + splitPk + " <= " + high;
                shards.add(new ShardSpec(i, total, low, high, sql));
            }
            return shards;
        } catch (Exception e) {
            log.warn("Fallback to single-shard read (splitPk={}): {}", splitPk, e.getMessage());
            return List.of(new ShardSpec(0, 1, null, null, baseSelectSql));
        }
    }

    private void cleanupShardRange(String tgtEngine, DatasourceConfig tgtCfg, String targetTable,
                                   String splitPk, long low, long high) {
        String sql = "DELETE FROM " + targetTable + " WHERE " + splitPk + " >= ? AND " + splitPk + " <= ?";
        try (Connection conn = openTargetConnection(tgtEngine, tgtCfg);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, low);
            ps.setLong(2, high);
            int deleted = ps.executeUpdate();
            if (deleted > 0) {
                log.info("Cleaned {} partial rows in shard range [{}, {}] on {} before retry",
                        deleted, low, high, targetTable);
            }
        } catch (Exception e) {
            log.debug("Shard range cleanup skipped on {}: {}", targetTable, e.getMessage());
        }
    }

    private void executeSingleStatementBatch(PreparedStatement ps, List<IndexedRow> batch, int colCount) throws SQLException {
        for (IndexedRow ir : batch) {
            Object[] row = ir.values();
            for (int i = 0; i < colCount; i++) {
                ps.setObject(i + 1, row[i]);
            }
            ps.addBatch();
        }
        ps.executeBatch();
    }

    /**
     * 批次写入失败后自动降级为逐行隔离提交，精准捕获每一条脏数据并校验阈值。
     */
    private long[] isolateBatchRowByRow(
            Connection conn, PreparedStatement writePs, PreparedStatement delPs,
            List<IndexedRow> batch, List<String> columns, int pkColIdx, SyncOptions opts,
            AtomicLong dirtyCounter, List<DirtyRecord> dirtySamples) {

        long written = 0L;
        long dirty = 0L;
        for (IndexedRow ir : batch) {
            try {
                if (delPs != null && pkColIdx >= 0) {
                    delPs.setObject(1, ir.values()[pkColIdx]);
                    delPs.executeUpdate();
                }
                for (int i = 0; i < columns.size(); i++) {
                    writePs.setObject(i + 1, ir.values()[i]);
                }
                writePs.executeUpdate();
                conn.commit();
                written++;
            } catch (SQLException rowEx) {
                safeRollback(conn);
                recordDirty(ir, columns, compactError(rowEx), opts, dirtyCounter, dirtySamples);
                dirty++;
            }
        }
        return new long[]{written, dirty};
    }

    private void recordDirty(IndexedRow ir, List<String> columns, String reason, SyncOptions opts,
                             AtomicLong dirtyCounter, List<DirtyRecord> dirtySamples) {
        long count = dirtyCounter.incrementAndGet();
        if (dirtySamples.size() < MAX_STORED_DIRTY_SAMPLES) {
            Map<String, Object> rowMap = new LinkedHashMap<>();
            Object[] vals = ir.values();
            for (int i = 0; i < columns.size(); i++) {
                rowMap.put(columns.get(i), vals[i]);
            }
            dirtySamples.add(new DirtyRecord(ir.rowIndex(), reason, rowMap));
        }
        if (opts.maxDirtyRecords() > 0 && count > opts.maxDirtyRecords()) {
            throw new NonRetryableSyncException(String.format(
                    "脏数据条数 (%d) 超出容忍阈值 (%d)，最新错误：%s",
                    count, opts.maxDirtyRecords(), reason));
        }
    }

    private boolean isNonRetryableError(Throwable ex) {
        if (ex == null) return false;
        String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase(Locale.ROOT);
        return msg.contains("syntax error")
                || msg.contains("column ") && msg.contains(" not found")
                || msg.contains("table ") && msg.contains(" not found")
                || msg.contains("脏数据条数")
                || msg.contains("脏数据比例")
                || msg.contains("结构漂移");
    }

    private boolean isMissingConstraintForUpsert(SQLException ex) {
        String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase(Locale.ROOT);
        return msg.contains("no unique") || msg.contains("on conflict")
                || msg.contains("matching the on conflict")
                || msg.contains("no matching unique or primary key");
    }

    private void notifyCheckpoint(ShardCheckpointListener listener, ShardProgress progress) {
        if (listener == null) return;
        try {
            listener.onShardEvent(progress);
        } catch (Exception e) {
            log.warn("Shard checkpoint listener error (shard={}): {}", progress.shardIndex(), e.getMessage());
        }
    }

    protected void sleepBackoff(long millis) throws InterruptedException {
        if (millis > 0) {
            Thread.sleep(millis);
        }
    }

    /**
     * 影子表原子切换：仅在全量数据写入并校验通过后替换正式表，失败自动回滚保护线上数据。
     */
    private void atomicSwapTables(String tgtEngine, DatasourceConfig tgtCfg, String shadowTable, String targetTable) throws Exception {
        String eng = tgtEngine == null ? "" : tgtEngine.toLowerCase(Locale.ROOT);
        String bakTable = targetTable + "__dmp_bak_" + (System.currentTimeMillis() % 100000);
        String bakShort = stripSchema(bakTable);
        String targetShort = stripSchema(targetTable);

        try (Connection conn = openTargetConnection(tgtEngine, tgtCfg);
             Statement stmt = conn.createStatement()) {
            boolean existed = tableExists(conn, targetTable);

            if (eng.contains("mysql") || eng.contains("mariadb") || eng.contains("doris") || eng.contains("starrocks")) {
                if (existed) {
                    stmt.execute("RENAME TABLE " + targetTable + " TO " + bakTable + ", " + shadowTable + " TO " + targetTable);
                    stmt.execute("DROP TABLE IF EXISTS " + bakTable);
                } else {
                    stmt.execute("RENAME TABLE " + shadowTable + " TO " + targetTable);
                }
            } else {
                if (existed) {
                    stmt.execute("DROP TABLE IF EXISTS " + bakTable);
                    stmt.execute("ALTER TABLE " + targetTable + " RENAME TO " + bakShort);
                    try {
                        stmt.execute("ALTER TABLE " + shadowTable + " RENAME TO " + targetShort);
                    } catch (SQLException swapErr) {
                        try {
                            stmt.execute("ALTER TABLE " + bakTable + " RENAME TO " + targetShort);
                        } catch (SQLException ignored) {
                        }
                        throw swapErr;
                    }
                    stmt.execute("DROP TABLE IF EXISTS " + bakTable);
                } else {
                    stmt.execute("ALTER TABLE " + shadowTable + " RENAME TO " + targetShort);
                }
            }
        }
    }

    private boolean tableExists(Connection conn, String fullTable) {
        try (Statement st = conn.createStatement();
             ResultSet ignored = st.executeQuery("SELECT 1 FROM " + fullTable + " WHERE 1 = 0")) {
            return true;
        } catch (SQLException e) {
            return false;
        }
    }

    private String buildShadowTableName(String targetTable) {
        return targetTable + "__dmp_tmp_" + (System.currentTimeMillis() % 1000000);
    }

    private String stripSchema(String fullTable) {
        int idx = fullTable.lastIndexOf('.');
        return idx >= 0 ? fullTable.substring(idx + 1) : fullTable;
    }

    private void dropTableQuietly(String tgtEngine, DatasourceConfig tgtCfg, String tableName) {
        try (Connection conn = openTargetConnection(tgtEngine, tgtCfg);
             Statement stmt = conn.createStatement()) {
            stmt.execute("DROP TABLE IF EXISTS " + tableName);
        } catch (Exception e) {
            log.debug("Cleanup shadow table {} skipped: {}", tableName, e.getMessage());
        }
    }

    protected Connection openSourceConnection(String engine, DatasourceConfig cfg) throws SQLException {
        if ("duckdb".equalsIgnoreCase(engine)) {
            return openDuckDbConnection(cfg);
        }
        return connectJdbc(cfg.getJdbcUrl(), cfg.getUsername(), cfg.getPassword());
    }

    protected Connection openTargetConnection(String engine, DatasourceConfig cfg) throws SQLException {
        if ("duckdb".equalsIgnoreCase(engine)) {
            return openDuckDbConnection(cfg);
        }
        String tunedUrl = appendBatchWriteParams(engine, cfg.getJdbcUrl());
        return connectJdbc(tunedUrl, cfg.getUsername(), cfg.getPassword());
    }

    private Connection openDuckDbConnection(DatasourceConfig cfg) throws SQLException {
        String url = cfg == null ? null : cfg.getJdbcUrl();
        if (url == null || url.isBlank() || url.endsWith("dmp_dw.duckdb")) {
            return duckDbConfig.openConnection();
        }
        return DriverManager.getConnection(url);
    }

    private String appendBatchWriteParams(String engine, String jdbcUrl) {
        if (jdbcUrl == null) return "";
        String lower = engine == null ? "" : engine.toLowerCase(Locale.ROOT);
        String sep = jdbcUrl.contains("?") ? "&" : "?";
        if (lower.contains("mysql") || lower.contains("doris") || lower.contains("starrocks")) {
            if (!jdbcUrl.contains("rewriteBatchedStatements")) {
                return jdbcUrl + sep + "rewriteBatchedStatements=true&useServerPrepStmts=false";
            }
        } else if (lower.contains("postgres")) {
            if (!jdbcUrl.contains("reWriteBatchedInserts")) {
                return jdbcUrl + sep + "reWriteBatchedInserts=true";
            }
        }
        return jdbcUrl;
    }

    private String normalizeEngineTag(String engine) {
        if (engine == null || engine.isBlank()) return "JDBC";
        String lower = engine.toLowerCase(Locale.ROOT);
        if (lower.contains("mysql") || lower.contains("mariadb")) return "MYSQL";
        if (lower.contains("postgres")) return "PG";
        if (lower.contains("duckdb")) return "DUCKDB";
        if (lower.contains("h2")) return "H2";
        if (lower.contains("oracle")) return "ORACLE";
        return lower.toUpperCase(Locale.ROOT);
    }

    private String normalizeEvolutionPolicy(String raw) {
        if (raw == null || raw.isBlank()) return "ADD_COLUMN";
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return ("IGNORE".equals(upper) || "STRICT".equals(upper)) ? upper : "ADD_COLUMN";
    }

    private int[] identityIndexes(int size) {
        int[] idx = new int[size];
        for (int i = 0; i < size; i++) idx[i] = i;
        return idx;
    }

    private Connection connectJdbc(String url, String user, String pass) throws SQLException {
        if (user == null || user.isBlank()) {
            return DriverManager.getConnection(url);
        }
        return DriverManager.getConnection(url, user, pass == null ? "" : pass);
    }

    private void appendValue(DuckDBAppender appender, Object val) throws SQLException {
        if (val == null) {
            appender.append((String) null);
        } else if (val instanceof Integer v) {
            appender.append(v);
        } else if (val instanceof Long v) {
            appender.append(v);
        } else if (val instanceof Double v) {
            appender.append(v);
        } else if (val instanceof Float v) {
            appender.append(v);
        } else if (val instanceof Boolean v) {
            appender.append(v);
        } else if (val instanceof java.math.BigDecimal v) {
            appender.append(v.doubleValue());
        } else {
            appender.append(String.valueOf(val));
        }
    }

    private Object[] readRowArray(ResultSet rs, int colCount) throws SQLException {
        Object[] row = new Object[colCount];
        for (int i = 1; i <= colCount; i++) {
            row[i - 1] = rs.getObject(i);
        }
        return row;
    }

    private Object[] readProjectedRow(ResultSet rs, int sourceColCount, int[] sourceColIndexes) throws SQLException {
        if (sourceColIndexes.length == sourceColCount) {
            return readRowArray(rs, sourceColCount);
        }
        Object[] out = new Object[sourceColIndexes.length];
        for (int i = 0; i < sourceColIndexes.length; i++) {
            out[i] = rs.getObject(sourceColIndexes[i] + 1);
        }
        return out;
    }

    private long estimateRowBytes(Object[] row) {
        long bytes = 16L;
        for (Object v : row) {
            if (v == null) continue;
            if (v instanceof String s) bytes += s.length() * 2L;
            else bytes += 8L;
        }
        return bytes;
    }

    private int findColumnIndex(List<String> cols, String target) {
        if (target == null || target.isBlank()) return -1;
        for (int i = 0; i < cols.size(); i++) {
            if (cols.get(i).equalsIgnoreCase(target)) return i;
        }
        return -1;
    }

    private void updateMaxWatermark(AtomicReference<String> ref, String candidate) {
        ref.accumulateAndGet(candidate, (curr, next) -> (curr == null || next.compareTo(curr) > 0) ? next : curr);
    }

    private String compactError(Throwable ex) {
        String msg = ex.getMessage();
        if (msg == null || msg.isBlank()) return ex.getClass().getSimpleName();
        String oneLine = msg.replace('\n', ' ').replace('\r', ' ').trim();
        return oneLine.length() > 380 ? oneLine.substring(0, 380) + "..." : oneLine;
    }

    private void safeRollback(Connection conn) {
        try {
            if (conn != null && !conn.getAutoCommit()) {
                conn.rollback();
            }
        } catch (SQLException ignored) {
        }
    }

    private void closeQuietly(AutoCloseable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }

    private String inferSqlType(Object sample, String metaType) {
        if (sample instanceof Integer || sample instanceof Long) return "BIGINT";
        if (sample instanceof Float || sample instanceof Double || sample instanceof java.math.BigDecimal) return "DOUBLE";
        if (sample instanceof Boolean) return "BOOLEAN";
        if (sample instanceof java.sql.Date || sample instanceof java.time.LocalDate) return "DATE";
        if (sample instanceof java.sql.Timestamp || sample instanceof java.time.LocalDateTime) return "TIMESTAMP";
        if (metaType != null && metaType.toUpperCase(Locale.ROOT).contains("INT")) return "BIGINT";
        if (metaType != null && (metaType.toUpperCase(Locale.ROOT).contains("DOUBLE") || metaType.toUpperCase(Locale.ROOT).contains("DEC"))) return "DOUBLE";
        if (metaType != null && metaType.toUpperCase(Locale.ROOT).contains("DATE")) return "DATE";
        return "VARCHAR(512)";
    }
}
