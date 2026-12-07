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
import java.util.LinkedHashMap;
import java.util.List;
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
 * 3. 入仓写 DuckDB 自动使用原生 DuckDBAppender（跳过 SQL 解析，列式二进制高速灌入）
 * 4. 对外共享写 MySQL / PostgreSQL / StarRocks / Doris 自动开启批量重写 + 多线程并发 Writer + 事务批量提交
 */
@Component
public class HighSpeedSyncEngine {

    private static final Logger log = LoggerFactory.getLogger(HighSpeedSyncEngine.class);
    private static final List<Object[]> POISON_PILL = List.of();

    private final DuckDbConfig duckDbConfig;
    private final ClusterMonitorService clusterMonitorService;

    public HighSpeedSyncEngine(DuckDbConfig duckDbConfig, ClusterMonitorService clusterMonitorService) {
        this.duckDbConfig = duckDbConfig;
        this.clusterMonitorService = clusterMonitorService;
    }

    public record SyncExecutionResult(
            long readRows,
            long writtenRows,
            String newWatermark,
            boolean usedDuckDbAppender,
            int effectiveParallelism,
            long durationMs,
            long rowsPerSec
    ) {}

    public SyncExecutionResult execute(
            String srcEngine, DatasourceConfig srcCfg, String baseSelectSql,
            String tgtEngine, DatasourceConfig tgtCfg, String targetTable,
            String syncMode, String pkCol, String incCol, String splitPk,
            int batchSize, int requestedParallelism) throws Exception {
        return execute(srcEngine, srcCfg, baseSelectSql, tgtEngine, tgtCfg, targetTable,
                syncMode, pkCol, incCol, splitPk, batchSize, requestedParallelism, "", 0L, 0L, 0);
    }

    public SyncExecutionResult execute(
            String srcEngine, DatasourceConfig srcCfg, String baseSelectSql,
            String tgtEngine, DatasourceConfig tgtCfg, String targetTable,
            String syncMode, String pkCol, String incCol, String splitPk,
            int batchSize, int requestedParallelism,
            String sourceDsCode, long maxRowsPerSec, long maxBytesPerSec, int maxSourceConcurrency) throws Exception {

        long startMs = System.currentTimeMillis();
        int parallelism = Math.max(1, Math.min(requestedParallelism, 16));

        // 1. 探测目标列元信息（0~1 行轻量探测）并初始化目标表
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
            return new SyncExecutionResult(0, 0, null, false, 1, System.currentTimeMillis() - startMs, 0);
        }

        prepareTargetTable(tgtEngine, tgtCfg, targetTable, columns, sqlTypes, syncMode);

        // 2. 计算 splitPk 分片区间（若配置了数值型分片键且 parallelism > 1）
        List<String> shardQueries = buildShardQueries(srcEngine, srcCfg, baseSelectSql, splitPk, parallelism);
        int readerThreads = shardQueries.size();

        boolean targetIsDuckDb = "duckdb".equalsIgnoreCase(tgtEngine);
        boolean useAppender = targetIsDuckDb && !"UPSERT".equalsIgnoreCase(syncMode);
        // DuckDB 单写锁采用单 Writer + Appender；对外数据库（MySQL/PG/StarRocks/Doris）开启多 Writer 并发写入
        int writerThreads = targetIsDuckDb ? 1 : Math.min(parallelism, 8);

        int incColIdx = findColumnIndex(columns, incCol);
        int pkColIdx = findColumnIndex(columns, pkCol);

        BlockingQueue<List<Object[]>> channel = new ArrayBlockingQueue<>(Math.max(8, parallelism * 4));
        AtomicLong readCounter = new AtomicLong(0);
        AtomicLong writeCounter = new AtomicLong(0);
        AtomicReference<String> maxWatermark = new AtomicReference<>(null);
        AtomicReference<Throwable> firstError = new AtomicReference<>(null);

        ExecutorService readerPool = Executors.newFixedThreadPool(readerThreads);
        ExecutorService writerPool = Executors.newFixedThreadPool(writerThreads);

        try {
            // 3. 启动并发 Writer 线程（从内存 Channel 消费批次并写入目标库）
            List<Future<?>> writerFutures = new ArrayList<>();
            for (int w = 0; w < writerThreads; w++) {
                writerFutures.add(writerPool.submit(() -> {
                    try {
                        if (useAppender) {
                            runDuckDbAppenderWriter(tgtCfg, targetTable, channel, writeCounter, firstError);
                        } else {
                            runJdbcBatchWriter(tgtEngine, tgtCfg, targetTable, columns, syncMode, pkCol, pkColIdx,
                                    channel, writeCounter, firstError);
                        }
                    } catch (Throwable t) {
                        firstError.compareAndSet(null, t);
                    }
                }));
            }

            TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(maxRowsPerSec, maxBytesPerSec);

            // 4. 启动并发 Reader 线程（流式游标读取 + 源库全局并发控制 + 令牌桶限速）
            List<Future<?>> readerFutures = new ArrayList<>();
            for (String shardSql : shardQueries) {
                readerFutures.add(readerPool.submit(() -> {
                    boolean acquiredSource = false;
                    try {
                        while (maxSourceConcurrency > 0 && !clusterMonitorService.tryAcquireSourceSlot(sourceDsCode, maxSourceConcurrency)) {
                            if (firstError.get() != null) return;
                            Thread.sleep(100);
                        }
                        acquiredSource = maxSourceConcurrency > 0;
                        runStreamingReader(srcEngine, srcCfg, shardSql, columns.size(), batchSize, incColIdx,
                                limiter, channel, readCounter, maxWatermark, firstError);
                    } catch (Throwable t) {
                        firstError.compareAndSet(null, t);
                    } finally {
                        if (acquiredSource) {
                            clusterMonitorService.releaseSourceSlot(sourceDsCode);
                        }
                    }
                }));
            }

            // 等待全部 Reader 完成并投放结束毒丸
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
        } finally {
            readerPool.shutdownNow();
            writerPool.shutdownNow();
            readerPool.awaitTermination(5, TimeUnit.SECONDS);
            writerPool.awaitTermination(5, TimeUnit.SECONDS);
        }

        long costMs = Math.max(1L, System.currentTimeMillis() - startMs);
        long written = writeCounter.get();
        long rps = (written * 1000L) / costMs;
        log.info("HighSpeedSync completed: read={}, written={}, mode={}/{}, appender={}, parallelism={}, {}ms ({} rows/s)",
                readCounter.get(), written, syncMode, tgtEngine, useAppender, readerThreads, costMs, rps);

        return new SyncExecutionResult(readCounter.get(), written, maxWatermark.get(), useAppender, readerThreads, costMs, rps);
    }

    private void runStreamingReader(
            String srcEngine, DatasourceConfig srcCfg, String sql, int colCount, int batchSize, int incColIdx,
            TokenBucketRateLimiter limiter, BlockingQueue<List<Object[]>> channel, AtomicLong readCounter,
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
                    List<Object[]> batch = new ArrayList<>(batchSize);
                    long batchBytes = 0L;
                    while (rs.next()) {
                        if (firstError.get() != null) return;
                        Object[] row = readRowArray(rs, colCount);
                        batch.add(row);
                        batchBytes += estimateRowBytes(row);
                        readCounter.incrementAndGet();
                        if (incColIdx >= 0 && row[incColIdx] != null) {
                            updateMaxWatermark(maxWatermark, String.valueOf(row[incColIdx]));
                        }
                        if (batch.size() >= batchSize) {
                            limiter.acquire(batch.size(), batchBytes);
                            clusterMonitorService.recordThroughput(batch.size(), batchBytes);
                            channel.put(batch);
                            batch = new ArrayList<>(batchSize);
                            batchBytes = 0L;
                        }
                    }
                    if (!batch.isEmpty()) {
                        limiter.acquire(batch.size(), batchBytes);
                        clusterMonitorService.recordThroughput(batch.size(), batchBytes);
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
     * DuckDB 原生 Appender 高速列式写入通道（跳过 SQL 编译，吞吐极高）。
     */
    private void runDuckDbAppenderWriter(
            DatasourceConfig tgtCfg, String targetTable,
            BlockingQueue<List<Object[]>> channel, AtomicLong writeCounter,
            AtomicReference<Throwable> firstError) throws Exception {

        String schema = targetTable.contains(".") ? targetTable.substring(0, targetTable.indexOf('.')) : "main";
        String table = targetTable.contains(".") ? targetTable.substring(targetTable.indexOf('.') + 1) : targetTable;

        try (Connection rawConn = openTargetConnection("duckdb", tgtCfg)) {
            DuckDBConnection duckConn = rawConn.unwrap(DuckDBConnection.class);
            try (DuckDBAppender appender = duckConn.createAppender(schema, table)) {
                while (true) {
                    List<Object[]> batch = channel.take();
                    if (batch == POISON_PILL || firstError.get() != null) break;
                    for (Object[] row : batch) {
                        appender.beginRow();
                        for (Object val : row) {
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
     * 外部数据库（MySQL / PostgreSQL / StarRocks / Doris / H2）及 UPSERT 高速并发批量写入通道。
     */
    private void runJdbcBatchWriter(
            String tgtEngine, DatasourceConfig tgtCfg, String targetTable, List<String> columns,
            String syncMode, String pkCol, int pkColIdx,
            BlockingQueue<List<Object[]>> channel, AtomicLong writeCounter,
            AtomicReference<Throwable> firstError) throws Exception {

        String placeholders = String.join(", ", columns.stream().map(c -> "?").toList());
        String insertSql = "INSERT INTO " + targetTable + " (" + String.join(", ", columns) + ") VALUES (" + placeholders + ")";
        String deleteSql = ("UPSERT".equalsIgnoreCase(syncMode) && pkColIdx >= 0)
                ? "DELETE FROM " + targetTable + " WHERE " + pkCol + " = ?"
                : null;

        try (Connection conn = openTargetConnection(tgtEngine, tgtCfg)) {
            conn.setAutoCommit(false);
            try (PreparedStatement insPs = conn.prepareStatement(insertSql);
                 PreparedStatement delPs = deleteSql == null ? null : conn.prepareStatement(deleteSql)) {

                while (true) {
                    List<Object[]> batch = channel.take();
                    if (batch == POISON_PILL || firstError.get() != null) break;

                    if (delPs != null) {
                        for (Object[] row : batch) {
                            delPs.setObject(1, row[pkColIdx]);
                            delPs.addBatch();
                        }
                        delPs.executeBatch();
                    }
                    for (Object[] row : batch) {
                        for (int i = 0; i < columns.size(); i++) {
                            insPs.setObject(i + 1, row[i]);
                        }
                        insPs.addBatch();
                    }
                    insPs.executeBatch();
                    conn.commit();
                    writeCounter.addAndGet(batch.size());
                }
            }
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
                                    List<String> columns, List<String> sqlTypes, String syncMode) throws Exception {
        try (Connection conn = openTargetConnection(tgtEngine, tgtCfg); Statement stmt = conn.createStatement()) {
            if ("duckdb".equalsIgnoreCase(tgtEngine) && targetTable.contains(".")) {
                String schema = targetTable.substring(0, targetTable.indexOf('.'));
                stmt.execute("CREATE SCHEMA IF NOT EXISTS " + schema);
            }
            if ("FULL".equalsIgnoreCase(syncMode)) {
                stmt.execute("DROP TABLE IF EXISTS " + targetTable);
            }
            List<String> defs = new ArrayList<>();
            for (int i = 0; i < columns.size(); i++) {
                defs.add(columns.get(i) + " " + sqlTypes.get(i));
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

    /**
     * 对外共享写入提速：自动为 MySQL / Doris / StarRocks / PostgreSQL 注入 JDBC 批量重写参数。
     */
    private String appendBatchWriteParams(String engine, String jdbcUrl) {
        if (jdbcUrl == null) return "";
        String lower = engine == null ? "" : engine.toLowerCase();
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

    private String inferSqlType(Object sample, String metaType) {
        if (sample instanceof Integer || sample instanceof Long) return "BIGINT";
        if (sample instanceof Float || sample instanceof Double || sample instanceof java.math.BigDecimal) return "DOUBLE";
        if (sample instanceof Boolean) return "BOOLEAN";
        if (sample instanceof java.sql.Date || sample instanceof java.time.LocalDate) return "DATE";
        if (sample instanceof java.sql.Timestamp || sample instanceof java.time.LocalDateTime) return "TIMESTAMP";
        if (metaType != null && metaType.toUpperCase().contains("INT")) return "BIGINT";
        if (metaType != null && (metaType.toUpperCase().contains("DOUBLE") || metaType.toUpperCase().contains("DEC"))) return "DOUBLE";
        if (metaType != null && metaType.toUpperCase().contains("DATE")) return "DATE";
        return "VARCHAR(512)";
    }
}
