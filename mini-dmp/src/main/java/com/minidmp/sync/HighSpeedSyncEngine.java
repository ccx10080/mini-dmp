package com.minidmp.sync;

import com.minidmp.cluster.ClusterMonitorService;
import com.minidmp.cluster.TokenBucketRateLimiter;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * DataX 级双向高速同步引擎：
 * 1. 源端支持 splitPk 多线程区间分片 + 流式游标读取（防 OOM）
 * 2. 内存有界 BlockingQueue 实现 Reader/Writer 异步流水线解耦（自带背压）
 * 3. 全量同步支持影子表原子切换（Atomic Shadow Swap）：失败自动清理影子表、零空表窗口
 * 4. UPSERT 支持按目标库方言下推原生 Upsert SQL（MySQL / PostgreSQL / DuckDB / H2 / Oracle），失败平滑降级
 * 5. 内置脏数据容错通道：批次异常自动降级逐行隔离并落审计样本，超出条数/比例阈值立即熔断
 */
@Component
public class HighSpeedSyncEngine {

    private static final Logger log = LoggerFactory.getLogger(HighSpeedSyncEngine.class);
    private static final List<IndexedRow> POISON_PILL = List.of();
    private static final int MAX_STORED_DIRTY_SAMPLES = 500;

    private final DuckDbConfig duckDbConfig;
    private final ClusterMonitorService clusterMonitorService;

    public HighSpeedSyncEngine(DuckDbConfig duckDbConfig, ClusterMonitorService clusterMonitorService) {
        this.duckDbConfig = duckDbConfig;
        this.clusterMonitorService = clusterMonitorService;
    }

    public record DirtyRecord(long rowIndex, String errorReason, Map<String, Object> rowData) {}

    public record SyncOptions(
            String sourceDsCode,
            long maxRowsPerSec,
            long maxBytesPerSec,
            int maxSourceConcurrency,
            int maxDirtyRecords,
            double maxDirtyRatio,
            boolean atomicSwap,
            String upsertStrategy
    ) {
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
            List<DirtyRecord> dirtyRecords
    ) {}

    private record IndexedRow(long rowIndex, Object[] values) {}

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
        boolean dirtyToleranceEnabled = opts.maxDirtyRecords() > 0 || opts.maxDirtyRatio() > 0.0;
        boolean isFullMode = "FULL".equalsIgnoreCase(syncMode);
        boolean isUpsertMode = "UPSERT".equalsIgnoreCase(syncMode);

        // 1. 探测源端列元信息（0~1 行轻量探测）
        List<String> columns = new ArrayList<>();
        List<String> sqlTypes = new ArrayList<>();
        try (Connection probeConn = openSourceConnection(srcEngine, srcCfg);
             Statement probeStmt = probeConn.createStatement();
             ResultSet probeRs = probeStmt.executeQuery("SELECT * FROM (" + baseSelectSql + ") _probe LIMIT 1")) {
            ResultSetMetaData meta = probeRs.getMetaData();
            int colCount = meta.getColumnCount();
            Object[] sampleRow = probeRs.next() ? readRowArray(probeRs, colCount) : null;
            for (int i = 1; i <= colCount; i++) {
                columns.add(meta.getColumnLabel(i));
                sqlTypes.add(inferSqlType(sampleRow == null ? null : sampleRow[i - 1], meta.getColumnTypeName(i)));
            }
        }
        if (columns.isEmpty()) {
            return new SyncExecutionResult(0, 0, 0, null, false, false, "NOOP", 1,
                    System.currentTimeMillis() - startMs, 0, List.of());
        }

        int incColIdx = findColumnIndex(columns, incCol);
        int pkColIdx = findColumnIndex(columns, pkCol);

        // 2. 全量同步影子表原子切换准备
        boolean useShadowSwap = isFullMode && opts.atomicSwap();
        String writeTarget = useShadowSwap ? buildShadowTableName(targetTable) : targetTable;

        prepareTargetTable(tgtEngine, tgtCfg, writeTarget, columns, sqlTypes, syncMode, pkCol, pkColIdx, useShadowSwap);

        // 3. 计算写入策略（DuckDBAppender / 原生 Upsert 下推 / JDBC 批量重写）
        boolean targetIsDuckDb = "duckdb".equalsIgnoreCase(tgtEngine);
        boolean useAppender = targetIsDuckDb && !isUpsertMode && !dirtyToleranceEnabled;
        String nativeUpsertSql = null;
        if (isUpsertMode && pkColIdx >= 0 && !"DELETE_INSERT".equalsIgnoreCase(opts.upsertStrategy())) {
            nativeUpsertSql = buildNativeUpsertSql(tgtEngine, writeTarget, columns, columns.get(pkColIdx));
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

        List<String> shardQueries = buildShardQueries(srcEngine, srcCfg, baseSelectSql, splitPk, parallelism);
        int readerThreads = shardQueries.size();
        int writerThreads = targetIsDuckDb ? 1 : Math.min(parallelism, 8);

        BlockingQueue<List<IndexedRow>> channel = new ArrayBlockingQueue<>(Math.max(8, parallelism * 4));
        AtomicLong readCounter = new AtomicLong(0);
        AtomicLong writeCounter = new AtomicLong(0);
        AtomicLong dirtyCounter = new AtomicLong(0);
        List<DirtyRecord> dirtySamples = Collections.synchronizedList(new ArrayList<>());
        AtomicReference<String> maxWatermark = new AtomicReference<>(null);
        AtomicReference<Throwable> firstError = new AtomicReference<>(null);

        ExecutorService readerPool = Executors.newFixedThreadPool(readerThreads);
        ExecutorService writerPool = Executors.newFixedThreadPool(writerThreads);

        boolean swapped = false;
        try {
            final String resolvedUpsertSql = nativeUpsertSql;
            List<Future<?>> writerFutures = new ArrayList<>();
            for (int w = 0; w < writerThreads; w++) {
                writerFutures.add(writerPool.submit(() -> {
                    try {
                        if (useAppender) {
                            runDuckDbAppenderWriter(tgtCfg, writeTarget, channel, writeCounter, firstError);
                        } else {
                            runJdbcBatchWriter(tgtEngine, tgtCfg, writeTarget, columns, syncMode, pkCol, pkColIdx,
                                    resolvedUpsertSql, opts, effectiveStrategy, channel,
                                    writeCounter, dirtyCounter, dirtySamples, firstError);
                        }
                    } catch (Throwable t) {
                        firstError.compareAndSet(null, t);
                    }
                }));
            }

            TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(opts.maxRowsPerSec(), opts.maxBytesPerSec());
            List<Future<?>> readerFutures = new ArrayList<>();
            for (String shardSql : shardQueries) {
                readerFutures.add(readerPool.submit(() -> {
                    boolean acquiredSource = false;
                    try {
                        while (opts.maxSourceConcurrency() > 0
                                && clusterMonitorService != null
                                && !clusterMonitorService.tryAcquireSourceSlot(opts.sourceDsCode(), opts.maxSourceConcurrency())) {
                            if (firstError.get() != null) return;
                            Thread.sleep(100);
                        }
                        acquiredSource = opts.maxSourceConcurrency() > 0 && clusterMonitorService != null;
                        runStreamingReader(srcEngine, srcCfg, shardSql, columns.size(), batchSize, incColIdx,
                                limiter, channel, readCounter, maxWatermark, firstError);
                    } catch (Throwable t) {
                        firstError.compareAndSet(null, t);
                    } finally {
                        if (acquiredSource && clusterMonitorService != null) {
                            clusterMonitorService.releaseSourceSlot(opts.sourceDsCode());
                        }
                    }
                }));
            }

            for (Future<?> rf : readerFutures) {
                rf.get();
            }
            for (int w = 0; w < writerThreads; w++) {
                channel.put(POISON_PILL);
            }
            for (Future<?> wf : writerFutures) {
                wf.get();
            }

            if (firstError.get() != null) {
                Throwable err = firstError.get();
                throw new IllegalStateException(err.getMessage(), err);
            }

            // 校验脏数据比例阈值
            long totalRead = readCounter.get();
            long totalDirty = dirtyCounter.get();
            if (opts.maxDirtyRatio() > 0.0 && totalRead > 0) {
                double actualRatio = (double) totalDirty / totalRead;
                if (actualRatio > opts.maxDirtyRatio()) {
                    throw new IllegalStateException(String.format(
                            "脏数据比例 %.2f%% (%d/%d) 超出阈值 %.2f%%，同步已中止",
                            actualRatio * 100.0, totalDirty, totalRead, opts.maxDirtyRatio() * 100.0));
                }
            }

            // 4. 全量同步成功：执行影子表原子切换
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
        } finally {
            readerPool.shutdownNow();
            writerPool.shutdownNow();
            readerPool.awaitTermination(5, TimeUnit.SECONDS);
            writerPool.awaitTermination(5, TimeUnit.SECONDS);
        }

        long costMs = Math.max(1L, System.currentTimeMillis() - startMs);
        long written = writeCounter.get();
        long dirty = dirtyCounter.get();
        long rps = (written * 1000L) / costMs;
        log.info("HighSpeedSync completed: read={}, written={}, dirty={}, strategy={}, swap={}, parallelism={}, {}ms ({} rows/s)",
                readCounter.get(), written, dirty, effectiveStrategy.get(), swapped, readerThreads, costMs, rps);

        return new SyncExecutionResult(
                readCounter.get(), written, dirty, maxWatermark.get(),
                useAppender, swapped, effectiveStrategy.get(), readerThreads, costMs, rps,
                new ArrayList<>(dirtySamples));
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

    private void runStreamingReader(
            String srcEngine, DatasourceConfig srcCfg, String sql, int colCount, int batchSize, int incColIdx,
            TokenBucketRateLimiter limiter, BlockingQueue<List<IndexedRow>> channel, AtomicLong readCounter,
            AtomicReference<String> maxWatermark, AtomicReference<Throwable> firstError) throws Exception {

        try (Connection conn = openSourceConnection(srcEngine, srcCfg)) {
            if ("postgres".equalsIgnoreCase(srcEngine) || "postgresql".equalsIgnoreCase(srcEngine)) {
                conn.setAutoCommit(false);
            }
            try (Statement stmt = conn.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
                if ("mysql".equalsIgnoreCase(srcEngine) || "mariadb".equalsIgnoreCase(srcEngine)) {
                    stmt.setFetchSize(Integer.MIN_VALUE);
                } else {
                    stmt.setFetchSize(batchSize);
                }
                try (ResultSet rs = stmt.executeQuery(sql)) {
                    List<IndexedRow> batch = new ArrayList<>(batchSize);
                    long batchBytes = 0L;
                    while (rs.next()) {
                        if (firstError.get() != null) return;
                        Object[] row = readRowArray(rs, colCount);
                        long rowIdx = readCounter.incrementAndGet();
                        batch.add(new IndexedRow(rowIdx, row));
                        batchBytes += estimateRowBytes(row);
                        if (incColIdx >= 0 && row[incColIdx] != null) {
                            updateMaxWatermark(maxWatermark, String.valueOf(row[incColIdx]));
                        }
                        if (batch.size() >= batchSize) {
                            limiter.acquire(batch.size(), batchBytes);
                            if (clusterMonitorService != null) {
                                clusterMonitorService.recordThroughput(batch.size(), batchBytes);
                            }
                            channel.put(batch);
                            batch = new ArrayList<>(batchSize);
                            batchBytes = 0L;
                        }
                    }
                    if (!batch.isEmpty()) {
                        limiter.acquire(batch.size(), batchBytes);
                        if (clusterMonitorService != null) {
                            clusterMonitorService.recordThroughput(batch.size(), batchBytes);
                        }
                        channel.put(batch);
                    }
                }
            }
        }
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

    /**
     * DuckDB 原生 Appender 高速列式写入通道（跳过 SQL 编译，零脏数据容错时走极速路径）。
     */
    private void runDuckDbAppenderWriter(
            DatasourceConfig tgtCfg, String targetTable,
            BlockingQueue<List<IndexedRow>> channel, AtomicLong writeCounter,
            AtomicReference<Throwable> firstError) throws Exception {

        String schema = targetTable.contains(".") ? targetTable.substring(0, targetTable.indexOf('.')) : "main";
        String table = targetTable.contains(".") ? targetTable.substring(targetTable.indexOf('.') + 1) : targetTable;

        try (Connection rawConn = openTargetConnection("duckdb", tgtCfg)) {
            DuckDBConnection duckConn = rawConn.unwrap(DuckDBConnection.class);
            try (DuckDBAppender appender = duckConn.createAppender(schema, table)) {
                while (true) {
                    List<IndexedRow> batch = channel.take();
                    if (batch == POISON_PILL || firstError.get() != null) break;
                    for (IndexedRow ir : batch) {
                        appender.beginRow();
                        for (Object val : ir.values()) {
                            appendValue(appender, val);
                        }
                        appender.endRow();
                        writeCounter.incrementAndGet();
                    }
                }
                appender.flush();
            }
        }
    }

    /**
     * 外部库与容错/UPSERT 并发批量写入通道：
     * - 优先执行原生 UPSERT 下推，若目标旧表缺主键约束则平滑降级为 DELETE+INSERT
     * - 批次失败且启用脏数据容错时，自动回滚并降级为逐行隔离提交，将脏数据写入审计样本列表
     */
    private void runJdbcBatchWriter(
            String tgtEngine, DatasourceConfig tgtCfg, String targetTable, List<String> columns,
            String syncMode, String pkCol, int pkColIdx, String nativeUpsertSql, SyncOptions opts,
            AtomicReference<String> effectiveStrategy, BlockingQueue<List<IndexedRow>> channel,
            AtomicLong writeCounter, AtomicLong dirtyCounter, List<DirtyRecord> dirtySamples,
            AtomicReference<Throwable> firstError) throws Exception {

        boolean dirtyTolerance = opts.maxDirtyRecords() > 0 || opts.maxDirtyRatio() > 0.0;
        boolean isUpsert = "UPSERT".equalsIgnoreCase(syncMode) && pkColIdx >= 0;
        String placeholders = String.join(", ", columns.stream().map(c -> "?").toList());
        String plainInsertSql = "INSERT INTO " + targetTable + " (" + String.join(", ", columns) + ") VALUES (" + placeholders + ")";
        String deleteSql = isUpsert ? "DELETE FROM " + targetTable + " WHERE " + pkCol + " = ?" : null;

        boolean useNativeUpsert = isUpsert && nativeUpsertSql != null;

        try (Connection conn = openTargetConnection(tgtEngine, tgtCfg)) {
            conn.setAutoCommit(false);
            PreparedStatement nativePs = useNativeUpsert ? conn.prepareStatement(nativeUpsertSql) : null;
            PreparedStatement insPs = conn.prepareStatement(plainInsertSql);
            PreparedStatement delPs = deleteSql == null ? null : conn.prepareStatement(deleteSql);

            try {
                while (true) {
                    List<IndexedRow> rawBatch = channel.take();
                    if (rawBatch == POISON_PILL || firstError.get() != null) break;

                    // 前置校验：UPSERT 主键为空行直接隔离进脏数据通道
                    List<IndexedRow> validBatch = new ArrayList<>(rawBatch.size());
                    for (IndexedRow ir : rawBatch) {
                        if (isUpsert && ir.values()[pkColIdx] == null) {
                            if (dirtyTolerance) {
                                recordDirty(ir, columns, "UPSERT 主键列 [" + pkCol + "] 值为空",
                                        opts, dirtyCounter, dirtySamples);
                                continue;
                            } else {
                                throw new IllegalStateException("UPSERT 主键列 [" + pkCol + "] 存在 NULL 值（第 " + ir.rowIndex() + " 行）");
                            }
                        }
                        validBatch.add(ir);
                    }
                    if (validBatch.isEmpty()) continue;

                    // 尝试原生 UPSERT 批量提交（若因旧表无唯一索引报错，平滑降级为 DELETE+INSERT）
                    if (useNativeUpsert && nativePs != null) {
                        try {
                            executeSingleStatementBatch(nativePs, validBatch, columns.size());
                            conn.commit();
                            writeCounter.addAndGet(validBatch.size());
                            continue;
                        } catch (SQLException ex) {
                            safeRollback(conn);
                            if (isMissingConstraintForUpsert(ex)) {
                                log.warn("Native UPSERT on {} fell back to DELETE+INSERT: {}", targetTable, ex.getMessage());
                                useNativeUpsert = false;
                                effectiveStrategy.set("DELETE_INSERT_FALLBACK");
                            } else if (dirtyTolerance) {
                                isolateBatchRowByRow(conn, nativePs, null, validBatch, columns, pkColIdx,
                                        opts, writeCounter, dirtyCounter, dirtySamples);
                                continue;
                            } else {
                                throw ex;
                            }
                        }
                    }

                    // 标准 INSERT 或 DELETE+INSERT 批量提交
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
                        writeCounter.addAndGet(validBatch.size());
                    } catch (SQLException ex) {
                        safeRollback(conn);
                        if (!dirtyTolerance) {
                            throw ex;
                        }
                        isolateBatchRowByRow(conn, insPs, isUpsert ? delPs : null, validBatch, columns, pkColIdx,
                                opts, writeCounter, dirtyCounter, dirtySamples);
                    }
                }
            } finally {
                closeQuietly(nativePs);
                closeQuietly(insPs);
                closeQuietly(delPs);
            }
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
    private void isolateBatchRowByRow(
            Connection conn, PreparedStatement writePs, PreparedStatement delPs,
            List<IndexedRow> batch, List<String> columns, int pkColIdx, SyncOptions opts,
            AtomicLong writeCounter, AtomicLong dirtyCounter, List<DirtyRecord> dirtySamples) {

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
                writeCounter.incrementAndGet();
            } catch (SQLException rowEx) {
                safeRollback(conn);
                recordDirty(ir, columns, compactError(rowEx), opts, dirtyCounter, dirtySamples);
            }
        }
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
            throw new IllegalStateException(String.format(
                    "脏数据条数 (%d) 超出容忍阈值 (%d)，最新错误：%s",
                    count, opts.maxDirtyRecords(), reason));
        }
    }

    private boolean isMissingConstraintForUpsert(SQLException ex) {
        String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase(Locale.ROOT);
        return msg.contains("no unique") || msg.contains("on conflict")
                || msg.contains("matching the on conflict")
                || msg.contains("no matching unique or primary key");
    }

    private String compactError(Throwable ex) {
        String msg = ex.getMessage();
        if (msg == null || msg.isBlank()) return ex.getClass().getSimpleName();
        String oneLine = msg.replace('\n', ' ').replace('\r', ' ').trim();
        return oneLine.length() > 380 ? oneLine.substring(0, 380) + "..." : oneLine;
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
                // DuckDB / PostgreSQL / H2：同 Schema 下 RENAME TO 使用无前缀表名，失败时恢复 bak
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

    private List<String> buildShardQueries(String srcEngine, DatasourceConfig srcCfg, String baseSelectSql,
                                           String splitPk, int parallelism) {
        if (parallelism <= 1 || splitPk == null || splitPk.isBlank()) {
            return List.of(baseSelectSql);
        }
        try (Connection conn = openSourceConnection(srcEngine, srcCfg);
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT MIN(" + splitPk + "), MAX(" + splitPk + ") FROM (" + baseSelectSql + ") _rng")) {
            if (!rs.next() || rs.getObject(1) == null || rs.getObject(2) == null) {
                return List.of(baseSelectSql);
            }
            Object minObj = rs.getObject(1);
            Object maxObj = rs.getObject(2);
            if (!(minObj instanceof Number minNum) || !(maxObj instanceof Number maxNum)) {
                return List.of(baseSelectSql);
            }
            long min = minNum.longValue();
            long max = maxNum.longValue();
            long span = max - min + 1;
            if (span <= parallelism) {
                return List.of(baseSelectSql);
            }
            long step = (long) Math.ceil((double) span / parallelism);
            List<String> shards = new ArrayList<>();
            for (int i = 0; i < parallelism; i++) {
                long low = min + i * step;
                if (low > max) break;
                long high = (i == parallelism - 1) ? max : Math.min(max, low + step - 1);
                shards.add("SELECT * FROM (" + baseSelectSql + ") _shd WHERE " + splitPk + " >= " + low + " AND " + splitPk + " <= " + high);
            }
            return shards.isEmpty() ? List.of(baseSelectSql) : shards;
        } catch (Exception e) {
            log.warn("Fallback to single-shard read (splitPk={}): {}", splitPk, e.getMessage());
            return List.of(baseSelectSql);
        }
    }

    private void prepareTargetTable(String tgtEngine, DatasourceConfig tgtCfg, String targetTable,
                                    List<String> columns, List<String> sqlTypes, String syncMode,
                                    String pkCol, int pkColIdx, boolean isShadowTable) throws Exception {
        try (Connection conn = openTargetConnection(tgtEngine, tgtCfg); Statement stmt = conn.createStatement()) {
            if (("duckdb".equalsIgnoreCase(tgtEngine) || "h2".equalsIgnoreCase(tgtEngine) || "postgres".equalsIgnoreCase(tgtEngine) || "postgresql".equalsIgnoreCase(tgtEngine))
                    && targetTable.contains(".")) {
                String schema = targetTable.substring(0, targetTable.indexOf('.'));
                stmt.execute("CREATE SCHEMA IF NOT EXISTS " + schema);
            }
            if (isShadowTable || "FULL".equalsIgnoreCase(syncMode)) {
                stmt.execute("DROP TABLE IF EXISTS " + targetTable);
            }
            boolean attachPk = "UPSERT".equalsIgnoreCase(syncMode) && pkColIdx >= 0 && pkCol != null && !pkCol.isBlank();
            List<String> defs = new ArrayList<>();
            for (int i = 0; i < columns.size(); i++) {
                String def = columns.get(i) + " " + sqlTypes.get(i);
                if (attachPk && i == pkColIdx) {
                    def += " PRIMARY KEY";
                }
                defs.add(def);
            }
            stmt.execute("CREATE TABLE IF NOT EXISTS " + targetTable + " (" + String.join(", ", defs) + ")");
        }
    }

    private Connection openSourceConnection(String engine, DatasourceConfig cfg) throws SQLException {
        if ("duckdb".equalsIgnoreCase(engine)) {
            return openDuckDbConnection(cfg);
        }
        return connectJdbc(cfg.getJdbcUrl(), cfg.getUsername(), cfg.getPassword());
    }

    private Connection openTargetConnection(String engine, DatasourceConfig cfg) throws SQLException {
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
