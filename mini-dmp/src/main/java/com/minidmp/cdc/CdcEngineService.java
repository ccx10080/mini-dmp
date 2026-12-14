package com.minidmp.cdc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.cdc.MySqlBinlogProtocolClient.BinlogPollResult;
import com.minidmp.cdc.MySqlBinlogProtocolClient.BinlogPosition;
import com.minidmp.cdc.PgLogicalReplicationClient.PgPollResult;
import com.minidmp.common.DmpExecutorPools;
import com.minidmp.common.SqlIdentifierValidator;
import com.minidmp.config.DuckDbConfig;
import com.minidmp.datasource.DatasourceService;
import com.minidmp.datasource.model.DatasourceConfig;
import com.minidmp.env.EnvironmentContext;
import com.minidmp.env.EnvironmentService;
import com.minidmp.scheduler.AlertNotificationService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 实时 CDC（Change Data Capture）引擎：
 * - 真日志级捕获：
 *   1. MySQL Binlog v4 协议直连（COM_REGISTER_SLAVE + COM_BINLOG_DUMP，原生解码 ROW 事件与 file:pos 位点）
 *   2. PostgreSQL 原生逻辑复制（PGConnection.getReplicationAPI + pgoutput / test_decoding + LSN 位点反馈）
 *   3. Oracle LogMiner（V$LOGMNR_CONTENTS + SCN 断点续传）与 Oracle ORA_ROWSCN 零特权捕获
 * - 首次全量快照 + 增量无缝衔接（Initial Snapshot + Log Handoff）：
 *   1. 在 REPEATABLE READ 一致性事务开始前/内锚定精确日志位点（Binlog file:pos / PG WAL LSN / Oracle SCN）
 *   2. 分批读取存量全表数据并幂等写入目标 DuckDB ODS 镜像表
 *   3. 快照完成后自动从锚定位点无缝切入真日志增量流，快照窗口内并发变更通过主键 UPSERT / DELETE 幂等合并（零丢数、零重复）
 */
@Service
public class CdcEngineService {

    private static final Logger log = LoggerFactory.getLogger(CdcEngineService.class);
    private static final Pattern INSERT_PATTERN = Pattern.compile("(?i)insert\\s+into\\s+[^\\(]+\\(([^)]+)\\)\\s*values\\s*\\((.+)\\)");
    private static final Pattern UPDATE_SET_PATTERN = Pattern.compile("(?i)set\\s+(.+?)\\s+where\\s+(.+)");
    private static final Pattern WHERE_KV_PATTERN = Pattern.compile("(?i)\"?([A-Za-z0-9_]+)\"?\\s*=\\s*('([^']*)'|([0-9.\\-]+))");
    private static final long ALERT_COOLDOWN_MS = 5 * 60 * 1000L;

    private final JdbcTemplate metaJdbc;
    private final DatasourceService datasourceService;
    private final DuckDbConfig duckDbConfig;
    private final EnvironmentService environmentService;
    private final ObjectMapper objectMapper;
    private AlertNotificationService alertNotificationService;

    private final MySqlBinlogProtocolClient mysqlBinlogClient = new MySqlBinlogProtocolClient();
    private final PgLogicalReplicationClient pgLogicalClient = new PgLogicalReplicationClient();
    private final Map<String, ScheduledFuture<?>> activeJobs = new ConcurrentHashMap<>();
    private final Map<String, ReentrantLock> streamLocks = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> simSeq = new ConcurrentHashMap<>();
    private final Map<String, List<String>> mysqlColumnCache = new ConcurrentHashMap<>();
    private final Map<String, Long> lastAlertSentAt = new ConcurrentHashMap<>();

    // 可插拔的日志拉取/锚点钩子（默认走真实协议客户端，离线单元测试可注入合成二进制日志帧验证全量+增量闭环）
    private volatile LogCaptureAdapter customLogAdapter;

    public record CdcEvent(String opType, String offsetPos, String pkValue, Map<String, Object> row) {}

    public record LogPollBatch(List<CdcEvent> events, String nextOffset, boolean alreadyPersisted) {
        public LogPollBatch(List<CdcEvent> events, String nextOffset) {
            this(events, nextOffset, false);
        }
    }

    public interface LogCaptureAdapter {
        String anchorPosition(Map<String, Object> stream, Connection snapshotConn) throws Exception;
        LogPollBatch pollIncremental(Map<String, Object> stream, String lastOffset) throws Exception;
    }

    public CdcEngineService(JdbcTemplate metaJdbc,
                            DatasourceService datasourceService,
                            DuckDbConfig duckDbConfig,
                            EnvironmentService environmentService,
                            ObjectMapper objectMapper) {
        this.metaJdbc = metaJdbc;
        this.datasourceService = datasourceService;
        this.duckDbConfig = duckDbConfig;
        this.environmentService = environmentService;
        this.objectMapper = objectMapper;
    }

    @Autowired(required = false)
    public void setAlertNotificationService(AlertNotificationService alertNotificationService) {
        this.alertNotificationService = alertNotificationService;
    }

    /**
     * 供测试注入自定义日志捕获适配器（例如离线注入真实 MySQL Binlog / PG pgoutput 二进制帧）。
     */
    void setCustomLogAdapter(LogCaptureAdapter adapter) {
        this.customLogAdapter = adapter;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void initTablesAndSeed() {
        try {
            metaJdbc.execute(
                    "CREATE TABLE IF NOT EXISTS dmp_cdc_stream (" +
                    "id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, " +
                    "stream_code VARCHAR(64) NOT NULL UNIQUE, " +
                    "stream_name VARCHAR(128) NOT NULL, " +
                    "source_type VARCHAR(32) NOT NULL DEFAULT 'MYSQL_BINLOG', " +
                    "source_ds_code VARCHAR(64) NOT NULL DEFAULT 'ds_local_duckdb', " +
                    "source_schema VARCHAR(64) NOT NULL DEFAULT 'TRADE_CORE', " +
                    "source_table VARCHAR(128) NOT NULL, " +
                    "primary_key_col VARCHAR(64) NOT NULL DEFAULT 'order_id', " +
                    "target_table VARCHAR(128) NOT NULL, " +
                    "poll_interval_ms INT NOT NULL DEFAULT 2000, " +
                    "last_offset VARCHAR(128) NOT NULL DEFAULT '0', " +
                    "snapshot_mode VARCHAR(32) NOT NULL DEFAULT 'INITIAL', " +
                    "snapshot_status VARCHAR(32) NOT NULL DEFAULT 'PENDING', " +
                    "snapshot_rows BIGINT NOT NULL DEFAULT 0, " +
                    "snapshot_anchor_offset VARCHAR(128) DEFAULT '', " +
                    "slot_name VARCHAR(128) DEFAULT '', " +
                    "publication_name VARCHAR(128) DEFAULT '', " +
                    "plugin_name VARCHAR(64) DEFAULT 'pgoutput', " +
                    "server_id BIGINT DEFAULT 100861, " +
                    "snapshot_batch_size INT DEFAULT 2000, " +
                    "status VARCHAR(32) NOT NULL DEFAULT 'STOPPED', " +
                    "total_inserts BIGINT NOT NULL DEFAULT 0, " +
                    "total_updates BIGINT NOT NULL DEFAULT 0, " +
                    "total_deletes BIGINT NOT NULL DEFAULT 0, " +
                    "last_lag_ms BIGINT NOT NULL DEFAULT 0, " +
                    "last_message VARCHAR(512), " +
                    "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");

            // 兼容存量 H2 元数据库平滑升级
            String[] migrations = {
                    "ALTER TABLE dmp_cdc_stream ADD COLUMN IF NOT EXISTS snapshot_mode VARCHAR(32) NOT NULL DEFAULT 'INITIAL'",
                    "ALTER TABLE dmp_cdc_stream ADD COLUMN IF NOT EXISTS snapshot_status VARCHAR(32) NOT NULL DEFAULT 'PENDING'",
                    "ALTER TABLE dmp_cdc_stream ADD COLUMN IF NOT EXISTS snapshot_rows BIGINT NOT NULL DEFAULT 0",
                    "ALTER TABLE dmp_cdc_stream ADD COLUMN IF NOT EXISTS snapshot_anchor_offset VARCHAR(128) DEFAULT ''",
                    "ALTER TABLE dmp_cdc_stream ADD COLUMN IF NOT EXISTS slot_name VARCHAR(128) DEFAULT ''",
                    "ALTER TABLE dmp_cdc_stream ADD COLUMN IF NOT EXISTS publication_name VARCHAR(128) DEFAULT ''",
                    "ALTER TABLE dmp_cdc_stream ADD COLUMN IF NOT EXISTS plugin_name VARCHAR(64) DEFAULT 'pgoutput'",
                    "ALTER TABLE dmp_cdc_stream ADD COLUMN IF NOT EXISTS server_id BIGINT DEFAULT 100861",
                    "ALTER TABLE dmp_cdc_stream ADD COLUMN IF NOT EXISTS snapshot_batch_size INT DEFAULT 2000"
            };
            for (String ddl : migrations) {
                try {
                    metaJdbc.execute(ddl);
                } catch (Exception ignored) {
                }
            }

            metaJdbc.execute(
                    "CREATE TABLE IF NOT EXISTS dmp_cdc_event_log (" +
                    "id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, " +
                    "stream_code VARCHAR(64) NOT NULL, " +
                    "op_type VARCHAR(16) NOT NULL, " +
                    "offset_pos VARCHAR(128), " +
                    "pk_value VARCHAR(128), " +
                    "payload_json CLOB, " +
                    "event_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");

            // 重启后重置残留 RUNNING 状态
            metaJdbc.update("UPDATE dmp_cdc_stream SET status = 'STOPPED' WHERE status = 'RUNNING'");

            Long cnt = metaJdbc.queryForObject("SELECT COUNT(*) FROM dmp_cdc_stream", Long.class);
            if (cnt != null && cnt == 0) {
                saveStream(Map.ofEntries(
                        Map.entry("streamCode", "cdc_oracle_trade_orders"),
                        Map.entry("streamName", "Oracle 交易订单实时 CDC（LogMiner 演示）"),
                        Map.entry("sourceType", "ORACLE_SIMULATOR"),
                        Map.entry("sourceDsCode", "ds_local_duckdb"),
                        Map.entry("sourceSchema", "TRADE_CORE"),
                        Map.entry("sourceTable", "T_ORDER_MAIN"),
                        Map.entry("primaryKeyCol", "order_id"),
                        Map.entry("targetTable", "ods.ods_cdc_oracle_orders"),
                        Map.entry("pollIntervalMs", 2000),
                        Map.entry("lastOffset", "100450000"),
                        Map.entry("snapshotMode", "INCREMENTAL_ONLY")
                ));
                log.info("Seeded default Oracle CDC stream cdc_oracle_trade_orders.");
            }
        } catch (Exception e) {
            log.warn("CDC table init skipped: {}", e.getMessage());
        }
    }

    @PreDestroy
    public void shutdown() {
        activeJobs.values().forEach(f -> f.cancel(true));
        activeJobs.clear();
    }

    public List<Map<String, Object>> listStreams() {
        List<Map<String, Object>> rows = metaJdbc.queryForList("SELECT * FROM dmp_cdc_stream ORDER BY id DESC");
        return rows.stream().map(r -> {
            Map<String, Object> out = new LinkedHashMap<>(r);
            String code = str(r.get("stream_code"));
            out.put("running", activeJobs.containsKey(code));
            return out;
        }).toList();
    }

    public Map<String, Object> saveStream(Map<String, Object> body) {
        String code = str(body.get("streamCode"));
        String name = str(body.get("streamName"));
        String srcType = str(body.getOrDefault("sourceType", "MYSQL_BINLOG")).toUpperCase();
        String dsCode = str(body.getOrDefault("sourceDsCode", "ds_local_duckdb"));
        String schema = str(body.getOrDefault("sourceSchema", "public"));
        String table = str(body.get("sourceTable"));
        String pkCol = str(body.getOrDefault("primaryKeyCol", "id"));
        String targetTable = str(body.get("targetTable"));
        int pollMs = body.get("pollIntervalMs") instanceof Number n ? Math.max(500, Math.min(60000, n.intValue())) : 2000;
        String lastOffset = str(body.getOrDefault("lastOffset", "0"));

        String snapshotMode = str(body.getOrDefault("snapshotMode", "INITIAL")).toUpperCase();
        if (!"INITIAL".equals(snapshotMode) && !"INCREMENTAL_ONLY".equals(snapshotMode)) {
            snapshotMode = "INITIAL";
        }
        String defaultSnapStatus = "INCREMENTAL_ONLY".equals(snapshotMode) || "ORACLE_SIMULATOR".equals(srcType)
                ? "SKIPPED" : "PENDING";
        String slotName = str(body.getOrDefault("slotName", ""));
        if (slotName.isBlank() && "PG_LOGICAL".equals(srcType)) {
            slotName = ("dmp_cdc_" + code).toLowerCase().replaceAll("[^a-z0-9_]", "_");
        }
        String pubName = str(body.getOrDefault("publicationName", ""));
        if (pubName.isBlank() && "PG_LOGICAL".equals(srcType)) {
            pubName = ("dmp_pub_" + code).toLowerCase().replaceAll("[^a-z0-9_]", "_");
        }
        String pluginName = str(body.getOrDefault("pluginName", "pgoutput")).toLowerCase();
        if (pluginName.isBlank()) pluginName = "pgoutput";
        long serverId = body.get("serverId") instanceof Number n && n.longValue() > 0
                ? n.longValue()
                : (100800L + Math.abs(code.hashCode() % 80000));
        int snapBatchSize = body.get("snapshotBatchSize") instanceof Number n
                ? Math.max(100, Math.min(20000, n.intValue())) : 2000;

        if (code.isBlank() || name.isBlank() || table.isBlank() || targetTable.isBlank()) {
            throw new IllegalArgumentException("streamCode、streamName、sourceTable 与 targetTable 不能为空");
        }
        if (!schema.isBlank()) {
            SqlIdentifierValidator.requireSafeIdentifier(schema, "sourceSchema");
        }
        SqlIdentifierValidator.requireSafeIdentifier(table, "sourceTable");
        SqlIdentifierValidator.requireSafeIdentifier(pkCol, "primaryKeyCol");
        SqlIdentifierValidator.requireSafeTableName(targetTable, "targetTable");
        if (!slotName.isBlank()) {
            SqlIdentifierValidator.requireSafeIdentifier(slotName, "slotName");
        }
        if (!pubName.isBlank()) {
            SqlIdentifierValidator.requireSafeIdentifier(pubName, "publicationName");
        }

        mysqlColumnCache.remove(code);
        List<Long> exists = metaJdbc.queryForList("SELECT id FROM dmp_cdc_stream WHERE stream_code = ?", Long.class, code);
        if (!exists.isEmpty()) {
            metaJdbc.update(
                    "UPDATE dmp_cdc_stream SET stream_name=?, source_type=?, source_ds_code=?, source_schema=?, source_table=?, " +
                    "primary_key_col=?, target_table=?, poll_interval_ms=?, last_offset=?, snapshot_mode=?, " +
                    "slot_name=?, publication_name=?, plugin_name=?, server_id=?, snapshot_batch_size=?, updated_at=CURRENT_TIMESTAMP " +
                    "WHERE stream_code=?",
                    name, srcType, dsCode, schema, table, pkCol, targetTable, pollMs, lastOffset, snapshotMode,
                    slotName, pubName, pluginName, serverId, snapBatchSize, code);
        } else {
            metaJdbc.update(
                    "INSERT INTO dmp_cdc_stream (stream_code, stream_name, source_type, source_ds_code, source_schema, source_table, " +
                    "primary_key_col, target_table, poll_interval_ms, last_offset, snapshot_mode, snapshot_status, " +
                    "slot_name, publication_name, plugin_name, server_id, snapshot_batch_size, status, last_message) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'STOPPED', '待启动')",
                    code, name, srcType, dsCode, schema, table, pkCol, targetTable, pollMs, lastOffset,
                    snapshotMode, defaultSnapStatus, slotName, pubName, pluginName, serverId, snapBatchSize);
        }
        return metaJdbc.queryForMap("SELECT * FROM dmp_cdc_stream WHERE stream_code = ?", code);
    }

    public Map<String, Object> resetSnapshot(String streamCode) {
        metaJdbc.update(
                "UPDATE dmp_cdc_stream SET snapshot_mode='INITIAL', snapshot_status='PENDING', snapshot_rows=0, " +
                "snapshot_anchor_offset='', last_message='已重置快照状态，下次拉取将执行首次全量快照并衔接增量日志', " +
                "updated_at=CURRENT_TIMESTAMP WHERE stream_code=?",
                streamCode);
        mysqlColumnCache.remove(streamCode);
        return metaJdbc.queryForMap("SELECT * FROM dmp_cdc_stream WHERE stream_code = ?", streamCode);
    }

    public void deleteStream(String streamCode) {
        stopStream(streamCode);
        mysqlColumnCache.remove(streamCode);
        streamLocks.remove(streamCode);
        metaJdbc.update("DELETE FROM dmp_cdc_event_log WHERE stream_code = ?", streamCode);
        metaJdbc.update("DELETE FROM dmp_cdc_stream WHERE stream_code = ?", streamCode);
    }

    public Map<String, Object> startStream(String streamCode) {
        Map<String, Object> stream = metaJdbc.queryForMap("SELECT * FROM dmp_cdc_stream WHERE stream_code = ?", streamCode);
        if (activeJobs.containsKey(streamCode)) {
            return Map.of("streamCode", streamCode, "status", "RUNNING", "message", "CDC 通道已在运行中");
        }
        int intervalMs = ((Number) stream.get("poll_interval_ms")).intValue();
        String envSnapshot = EnvironmentContext.currentEnv();
        metaJdbc.update("UPDATE dmp_cdc_stream SET status = 'RUNNING', last_message = ?, updated_at = CURRENT_TIMESTAMP WHERE stream_code = ?",
                "实时日志捕获运行中 (" + envSnapshot + ")", streamCode);

        ScheduledFuture<?> future = DmpExecutorPools.cdcScheduler().scheduleWithFixedDelay(() -> {
            try {
                EnvironmentContext.setEnv(envSnapshot);
                pollOnce(streamCode);
            } catch (Exception e) {
                String safeErr = SqlIdentifierValidator.redactCredentials(e.getMessage());
                log.warn("CDC stream {} poll error: {}", streamCode, safeErr);
                metaJdbc.update("UPDATE dmp_cdc_stream SET last_message = ?, updated_at = CURRENT_TIMESTAMP WHERE stream_code = ?",
                        "捕获异常: " + truncate(safeErr, 460), streamCode);
                notifyFailureThrottled(streamCode, safeErr);
            } finally {
                EnvironmentContext.clear();
            }
        }, 0, Math.max(500, intervalMs), TimeUnit.MILLISECONDS);
        activeJobs.put(streamCode, future);
        return Map.of("streamCode", streamCode, "status", "RUNNING", "pollIntervalMs", intervalMs, "envCode", envSnapshot);
    }

    public Map<String, Object> stopStream(String streamCode) {
        ScheduledFuture<?> f = activeJobs.remove(streamCode);
        if (f != null) f.cancel(false);
        metaJdbc.update("UPDATE dmp_cdc_stream SET status = 'STOPPED', last_message = '已手动停止（日志位点已持久化）', updated_at = CURRENT_TIMESTAMP WHERE stream_code = ?",
                streamCode);
        return Map.of("streamCode", streamCode, "status", "STOPPED");
    }

    /**
     * 执行单次 CDC 调度周期：
     * 1. 若配置了 snapshot_mode=INITIAL 且尚未完成快照，则先执行「锚定日志位点 → 一致性全量快照写入 → 推进位点至锚点」
     * 2. 随后从最新持久化位点（刚完成快照时即锚定位点）无缝拉取增量日志事件并幂等合并到目标 DuckDB ODS 表
     */
    public Map<String, Object> pollOnce(String streamCode) {
        ReentrantLock lock = streamLocks.computeIfAbsent(streamCode, k -> new ReentrantLock());
        if (!lock.tryLock()) {
            return Map.of(
                    "streamCode", streamCode,
                    "skipped", true,
                    "message", "CDC 通道正在执行上一轮拉取，已跳过并发重叠调度"
            );
        }
        try {
            long t0 = System.currentTimeMillis();
            Map<String, Object> s = metaJdbc.queryForMap("SELECT * FROM dmp_cdc_stream WHERE stream_code = ?", streamCode);
            String sourceType = str(s.get("source_type")).toUpperCase();
            String pkCol = str(s.get("primary_key_col"));
            String rawTarget = str(s.get("target_table"));
            String snapshotMode = str(s.getOrDefault("snapshot_mode", "INITIAL")).toUpperCase();
            String snapshotStatus = str(s.getOrDefault("snapshot_status", "PENDING")).toUpperCase();

            String activeEnv = EnvironmentContext.currentEnv();
            String prefix = str(environmentService.getEnvironment(activeEnv).get("schema_prefix"));
            String resolvedTarget = prefix.isBlank() ? rawTarget : EnvironmentService.applySchemaPrefix(rawTarget, prefix);

            // 阶段一 + 阶段二：首次全量快照（先锚定日志位点，再一致性全表扫描写入 DuckDB）
            long snapRows = 0;
            String anchorOffset = str(s.get("snapshot_anchor_offset"));
            boolean snapshotExecutedNow = false;
            if ("INITIAL".equals(snapshotMode)
                    && !"ORACLE_SIMULATOR".equals(sourceType)
                    && ("PENDING".equals(snapshotStatus) || "FAILED".equals(snapshotStatus))) {
                SnapshotResult snapRes = executeInitialSnapshot(s, resolvedTarget);
                snapRows = snapRes.rowCount();
                anchorOffset = snapRes.anchorOffset();
                snapshotExecutedNow = true;
                // 刷新元数据记录，此时 last_offset 已被更新为 anchorOffset
                s = metaJdbc.queryForMap("SELECT * FROM dmp_cdc_stream WHERE stream_code = ?", streamCode);
            }

            // 阶段三：从 last_offset（刚完成快照时即为 anchorOffset）无缝衔接真日志增量捕获
            String lastOffset = str(s.get("last_offset"));
            LogPollBatch batch = fetchIncrementalBatch(s, lastOffset, resolvedTarget);
            List<CdcEvent> events = batch.events();
            String newOffset = (batch.nextOffset() == null || batch.nextOffset().isBlank()) ? lastOffset : batch.nextOffset();

            long ins = 0, upd = 0, del = 0;
            if (!events.isEmpty()) {
                if (!batch.alreadyPersisted()) {
                    applyEventsToDuckDb(resolvedTarget, pkCol, events);
                }
                for (CdcEvent ev : events) {
                    switch (ev.opType()) {
                        case "INSERT" -> ins++;
                        case "UPDATE" -> upd++;
                        case "DELETE" -> del++;
                    }
                    if (ev.offsetPos() != null && !ev.offsetPos().isBlank()) {
                        newOffset = ev.offsetPos();
                    }
                    metaJdbc.update(
                            "INSERT INTO dmp_cdc_event_log (stream_code, op_type, offset_pos, pk_value, payload_json) VALUES (?, ?, ?, ?, ?)",
                            streamCode, ev.opType(), ev.offsetPos(), ev.pkValue(), toJson(ev.row()));
                }
                // 保留最近 200 条事件明细防止 H2 膨胀
                metaJdbc.update(
                        "DELETE FROM dmp_cdc_event_log WHERE stream_code = ? AND id NOT IN " +
                        "(SELECT id FROM (SELECT id FROM dmp_cdc_event_log WHERE stream_code = ? ORDER BY id DESC LIMIT 200) _t)",
                        streamCode, streamCode);
            }

            long lagMs = Math.max(1L, System.currentTimeMillis() - t0);
            String msg = snapshotExecutedNow
                    ? String.format("[%s] 首次快照 %d 行（锚点 %s）+ 增量衔接 %d 条 (I:%d U:%d D:%d) → %s",
                            activeEnv, snapRows, anchorOffset, events.size(), ins, upd, del, resolvedTarget)
                    : String.format("[%s] 捕获 %d 条变更 (I:%d U:%d D:%d) | 位点 %s → %s",
                            activeEnv, events.size(), ins, upd, del, newOffset, resolvedTarget);

            metaJdbc.update(
                    "UPDATE dmp_cdc_stream SET last_offset=?, total_inserts=total_inserts+?, total_updates=total_updates+?, " +
                    "total_deletes=total_deletes+?, last_lag_ms=?, last_message=?, updated_at=CURRENT_TIMESTAMP WHERE stream_code=?",
                    newOffset, ins, upd, del, lagMs, truncate(msg, 500), streamCode);

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("streamCode", streamCode);
            res.put("envCode", activeEnv);
            res.put("targetTable", resolvedTarget);
            res.put("snapshotExecuted", snapshotExecutedNow);
            res.put("snapshotRows", snapRows);
            res.put("snapshotAnchorOffset", anchorOffset);
            res.put("capturedCount", events.size());
            res.put("inserts", ins);
            res.put("updates", upd);
            res.put("deletes", del);
            res.put("newOffset", newOffset);
            res.put("lagMs", lagMs);
            res.put("message", msg);
            return res;
        } finally {
            lock.unlock();
        }
    }

    private record SnapshotResult(long rowCount, String anchorOffset) {}

    /**
     * 首次全量快照 + 日志位点锚定：
     * 在 REPEATABLE READ 一致性事务中先锚定精确日志坐标（MySQL Binlog file:pos / PG WAL LSN / Oracle SCN），
     * 再分批扫描存量全表幂等写入 DuckDB，确保快照与增量日志衔接零丢数、零重复。
     */
    private SnapshotResult executeInitialSnapshot(Map<String, Object> stream, String resolvedTarget) {
        String streamCode = str(stream.get("stream_code"));
        String sourceType = str(stream.get("source_type")).toUpperCase();
        String dsCode = str(stream.get("source_ds_code"));
        String schema = str(stream.get("source_schema"));
        String table = str(stream.get("source_table"));
        String pkCol = str(stream.get("primary_key_col"));
        int batchSize = stream.get("snapshot_batch_size") instanceof Number n ? Math.max(100, n.intValue()) : 2000;

        metaJdbc.update(
                "UPDATE dmp_cdc_stream SET snapshot_status='RUNNING', last_message='正在执行首次全量快照并锚定日志位点...', " +
                "updated_at=CURRENT_TIMESTAMP WHERE stream_code=?",
                streamCode);

        DatasourceConfig cfg = datasourceService.loadDecryptedConfig(dsCode);
        String fullTable = schema.isBlank() ? table : schema + "." + table;
        long totalRows = 0;
        String anchorOffset = str(stream.get("last_offset"));

        try (Connection conn = openJdbc(cfg)) {
            boolean origAutoCommit = conn.getAutoCommit();
            try {
                conn.setAutoCommit(false);
                try {
                    conn.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                } catch (Exception ignored) {
                }

                // 1. 开启一致性快照事务并锚定日志位点
                anchorOffset = anchorLogPositionBeforeSnapshot(stream, sourceType, conn);
                metaJdbc.update(
                        "UPDATE dmp_cdc_stream SET snapshot_anchor_offset=?, updated_at=CURRENT_TIMESTAMP WHERE stream_code=?",
                        anchorOffset, streamCode);

                // 2. 分批读取存量全表并幂等写入 DuckDB
                String sql = "SELECT * FROM " + fullTable;
                try (Statement st = conn.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
                    try {
                        st.setFetchSize(Math.min(batchSize, 5000));
                    } catch (Exception ignored) {
                    }
                    try (ResultSet rs = st.executeQuery(sql)) {
                        ResultSetMetaData meta = rs.getMetaData();
                        int colCount = meta.getColumnCount();
                        List<CdcEvent> batch = new ArrayList<>(Math.min(batchSize, 2000));
                        while (rs.next()) {
                            Map<String, Object> row = new LinkedHashMap<>();
                            for (int i = 1; i <= colCount; i++) {
                                String colName = meta.getColumnLabel(i).toLowerCase();
                                row.put(colName, rs.getObject(i));
                            }
                            row.put("_cdc_scn", anchorOffset);
                            row.put("_cdc_op", "SNAPSHOT");
                            row.put("_cdc_ts", LocalDateTime.now().toString());
                            String pkVal = String.valueOf(row.getOrDefault(pkCol.toLowerCase(), ""));
                            batch.add(new CdcEvent("INSERT", anchorOffset, pkVal, row));
                            totalRows++;
                            if (batch.size() >= batchSize) {
                                applyEventsToDuckDb(resolvedTarget, pkCol, batch);
                                batch.clear();
                                metaJdbc.update(
                                        "UPDATE dmp_cdc_stream SET snapshot_rows=?, updated_at=CURRENT_TIMESTAMP WHERE stream_code=?",
                                        totalRows, streamCode);
                            }
                        }
                        if (!batch.isEmpty()) {
                            applyEventsToDuckDb(resolvedTarget, pkCol, batch);
                            batch.clear();
                        }
                    }
                }
                conn.commit();
            } catch (Exception e) {
                try {
                    conn.rollback();
                } catch (Exception ignored) {
                }
                throw e;
            } finally {
                try {
                    conn.setAutoCommit(origAutoCommit);
                } catch (Exception ignored) {
                }
            }

            metaJdbc.update(
                    "UPDATE dmp_cdc_stream SET snapshot_status='COMPLETED', snapshot_rows=?, snapshot_anchor_offset=?, " +
                    "last_offset=?, total_inserts=total_inserts+?, updated_at=CURRENT_TIMESTAMP WHERE stream_code=?",
                    totalRows, anchorOffset, anchorOffset, totalRows, streamCode);

            metaJdbc.update(
                    "INSERT INTO dmp_cdc_event_log (stream_code, op_type, offset_pos, pk_value, payload_json) VALUES (?, 'SNAPSHOT', ?, ?, ?)",
                    streamCode, anchorOffset, "rows=" + totalRows,
                    toJson(Map.of("snapshotRows", totalRows, "anchorOffset", anchorOffset, "targetTable", resolvedTarget)));

            log.info("CDC initial snapshot completed for {}: {} rows, anchored at {}", streamCode, totalRows, anchorOffset);
            return new SnapshotResult(totalRows, anchorOffset);
        } catch (Exception e) {
            String safeErr = SqlIdentifierValidator.redactCredentials(e.getMessage());
            metaJdbc.update(
                    "UPDATE dmp_cdc_stream SET snapshot_status='FAILED', last_message=?, updated_at=CURRENT_TIMESTAMP WHERE stream_code=?",
                    truncate("首次全量快照失败: " + safeErr, 500), streamCode);
            throw new IllegalStateException("CDC 首次全量快照失败: " + safeErr, e);
        }
    }

    private String anchorLogPositionBeforeSnapshot(Map<String, Object> stream, String sourceType, Connection conn) throws Exception {
        if (customLogAdapter != null) {
            return customLogAdapter.anchorPosition(stream, conn);
        }
        return switch (sourceType) {
            case "MYSQL_BINLOG" -> {
                // 先记录当前 Binlog 位点，再开启一致性快照事务：保证锚定位点 <= 快照视图（无锁零漏数，极窄窗口重叠变更靠主键 UPSERT 幂等合并）
                BinlogPosition pos = mysqlBinlogClient.queryCurrentPosition(conn);
                try (Statement st = conn.createStatement()) {
                    st.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT");
                }
                yield pos.format();
            }
            case "PG_LOGICAL" -> {
                String schema = str(stream.get("source_schema"));
                String table = str(stream.get("source_table"));
                String slotName = str(stream.get("slot_name"));
                String pubName = str(stream.get("publication_name"));
                String plugin = str(stream.get("plugin_name"));
                yield pgLogicalClient.ensureSlotAndAnchorLsn(conn, schema, table, slotName, pubName, plugin);
            }
            case "ORACLE_LOGMINER", "ORACLE_SCN" -> {
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT CURRENT_SCN FROM V$DATABASE")) {
                    yield rs.next() ? String.valueOf(rs.getLong(1)) : "0";
                }
            }
            default -> str(stream.getOrDefault("last_offset", "0"));
        };
    }

    /**
     * 供流批一体引擎（EtlStreamEngine）的 CDC_INPUT 算子复用底层 CDC 协议栈拉取原始变更事件（不直接落盘目标表），
     * 以便变更事件进入统一 DAG 管道执行过滤、清洗、维表关联与 RowKind-aware 写入。
     */
    public LogPollBatch pollRawEventsForEtl(Map<String, Object> cdcCfg, String overrideOffset) {
        Map<String, Object> stream = new LinkedHashMap<>();
        String streamCode = str(cdcCfg.get("streamCode"));
        if (!streamCode.isBlank()) {
            List<Map<String, Object>> found = metaJdbc.queryForList(
                    "SELECT * FROM dmp_cdc_stream WHERE stream_code = ?", streamCode);
            if (!found.isEmpty()) {
                stream.putAll(found.get(0));
            }
        }
        stream.putIfAbsent("stream_code", streamCode.isBlank() ? "etl_cdc_inline" : streamCode);
        if (cdcCfg.containsKey("sourceType")) stream.put("source_type", str(cdcCfg.get("sourceType")).toUpperCase());
        else stream.putIfAbsent("source_type", "ORACLE_SIMULATOR");
        if (cdcCfg.containsKey("sourceDsCode")) stream.put("source_ds_code", str(cdcCfg.get("sourceDsCode")));
        else stream.putIfAbsent("source_ds_code", "ds_local_duckdb");
        if (cdcCfg.containsKey("sourceSchema")) stream.put("source_schema", str(cdcCfg.get("sourceSchema")));
        else stream.putIfAbsent("source_schema", "public");
        if (cdcCfg.containsKey("sourceTable")) stream.put("source_table", str(cdcCfg.get("sourceTable")));
        else stream.putIfAbsent("source_table", "t_order_main");
        if (cdcCfg.containsKey("primaryKeyCol")) stream.put("primary_key_col", str(cdcCfg.get("primaryKeyCol")));
        else stream.putIfAbsent("primary_key_col", "order_id");
        if (cdcCfg.containsKey("slotName")) stream.put("slot_name", str(cdcCfg.get("slotName")));
        if (cdcCfg.containsKey("publicationName")) stream.put("publication_name", str(cdcCfg.get("publicationName")));
        if (cdcCfg.containsKey("pluginName")) stream.put("plugin_name", str(cdcCfg.get("pluginName")));
        if (cdcCfg.containsKey("serverId")) stream.put("server_id", cdcCfg.get("serverId"));

        String effectiveOffset = (overrideOffset != null && !overrideOffset.isBlank())
                ? overrideOffset
                : (cdcCfg.get("lastOffset") != null && !str(cdcCfg.get("lastOffset")).isBlank()
                        ? str(cdcCfg.get("lastOffset"))
                        : str(stream.getOrDefault("last_offset", "0")));

        String sourceType = str(stream.get("source_type")).toUpperCase();
        if ("PG_LOGICAL".equals(sourceType) && customLogAdapter == null) {
            DatasourceConfig cfg = datasourceService.loadDecryptedConfig(str(stream.get("source_ds_code")));
            try {
                String startLsn = effectiveOffset;
                String schema = str(stream.get("source_schema"));
                String table = str(stream.get("source_table"));
                String pkCol = str(stream.get("primary_key_col"));
                String slotName = str(stream.get("slot_name"));
                String pubName = str(stream.get("publication_name"));
                String pluginName = str(stream.getOrDefault("plugin_name", "pgoutput"));
                if (startLsn == null || startLsn.isBlank() || "0".equals(startLsn)) {
                    try (Connection conn = openJdbc(cfg)) {
                        startLsn = pgLogicalClient.ensureSlotAndAnchorLsn(conn, schema, table, slotName, pubName, pluginName);
                    }
                }
                PgPollResult res = pgLogicalClient.pollLogicalWal(
                        cfg, schema, table, pkCol, slotName, pubName, pluginName, startLsn, 500, 1500, null);
                return new LogPollBatch(res.events(), res.nextLsn(), false);
            } catch (Exception e) {
                throw new IllegalStateException("PostgreSQL 逻辑复制(ETL 模式)捕获失败: " + e.getMessage(), e);
            }
        }
        return fetchIncrementalBatch(stream, effectiveOffset, "");
    }

    /**
     * 供流批一体引擎在下游 Sink 提交成功后回写已绑定的 CDC 通道位点与统计。
     */
    public void commitExternalOffset(String streamCode, String newOffset, long ins, long upd, long del) {
        if (streamCode == null || streamCode.isBlank() || newOffset == null || newOffset.isBlank()) return;
        try {
            metaJdbc.update(
                    "UPDATE dmp_cdc_stream SET last_offset=?, total_inserts=total_inserts+?, total_updates=total_updates+?, " +
                    "total_deletes=total_deletes+?, last_message=?, updated_at=CURRENT_TIMESTAMP WHERE stream_code=?",
                    newOffset, ins, upd, del,
                    truncate("流批一体 ETL 提交位点 " + newOffset + " (I:" + ins + " U:" + upd + " D:" + del + ")", 500),
                    streamCode);
        } catch (Exception e) {
            log.warn("Commit external CDC offset failed for {}: {}", streamCode, e.getMessage());
        }
    }

    private LogPollBatch fetchIncrementalBatch(Map<String, Object> stream, String lastOffset, String resolvedTarget) {
        if (customLogAdapter != null) {
            try {
                return customLogAdapter.pollIncremental(stream, lastOffset);
            } catch (Exception e) {
                throw new IllegalStateException("CDC 增量日志拉取失败: " + e.getMessage(), e);
            }
        }
        String streamCode = str(stream.get("stream_code"));
        String sourceType = str(stream.get("source_type")).toUpperCase();
        String dsCode = str(stream.get("source_ds_code"));
        String schema = str(stream.get("source_schema"));
        String table = str(stream.get("source_table"));
        String pkCol = str(stream.get("primary_key_col"));

        return switch (sourceType) {
            case "MYSQL_BINLOG" -> pollMySqlBinlog(streamCode, dsCode, schema, table, pkCol, lastOffset,
                    stream.get("server_id") instanceof Number n ? n.longValue() : 100861L);
            case "PG_LOGICAL" -> pollPgLogical(dsCode, schema, table, pkCol, resolvedTarget,
                    str(stream.get("slot_name")), str(stream.get("publication_name")), str(stream.get("plugin_name")), lastOffset);
            case "ORACLE_LOGMINER" -> {
                List<CdcEvent> evs = pollOracleLogMiner(dsCode, schema, table, pkCol, lastOffset);
                yield new LogPollBatch(evs, evs.isEmpty() ? lastOffset : evs.get(evs.size() - 1).offsetPos());
            }
            case "ORACLE_SCN" -> {
                List<CdcEvent> evs = pollOracleRowScn(dsCode, schema, table, pkCol, lastOffset);
                yield new LogPollBatch(evs, evs.isEmpty() ? lastOffset : evs.get(evs.size() - 1).offsetPos());
            }
            case "JDBC_POLLING" -> {
                List<CdcEvent> evs = pollJdbcIncremental(dsCode, schema, table, pkCol, lastOffset);
                yield new LogPollBatch(evs, evs.isEmpty() ? lastOffset : evs.get(evs.size() - 1).offsetPos());
            }
            default -> {
                List<CdcEvent> evs = pollOracleSimulator(streamCode, pkCol, lastOffset);
                yield new LogPollBatch(evs, evs.isEmpty() ? lastOffset : evs.get(evs.size() - 1).offsetPos());
            }
        };
    }

    /**
     * 真实 MySQL Binlog v4 日志捕获：
     * 1. 若尚未定位 Binlog 坐标，自动通过 SHOW BINARY LOG STATUS / SHOW MASTER STATUS 锚定起点
     * 2. 加载 information_schema.columns 列序映射
     * 3. 通过 MySqlBinlogProtocolClient 直连读取 ROW 事件并推进 (binlog_file:pos)
     */
    private LogPollBatch pollMySqlBinlog(String streamCode,
                                         String dsCode,
                                         String schema,
                                         String table,
                                         String pkCol,
                                         String lastOffset,
                                         long serverId) {
        DatasourceConfig cfg = datasourceService.loadDecryptedConfig(dsCode);
        try {
            BinlogPosition startPos = BinlogPosition.parse(lastOffset);
            List<String> cols = mysqlColumnCache.get(streamCode);
            if (startPos.file().isBlank() || cols == null || cols.isEmpty()) {
                try (Connection conn = openJdbc(cfg)) {
                    if (startPos.file().isBlank()) {
                        startPos = mysqlBinlogClient.queryCurrentPosition(conn);
                    }
                    if (cols == null || cols.isEmpty()) {
                        cols = mysqlBinlogClient.loadTableColumns(conn, schema, table);
                        mysqlColumnCache.put(streamCode, cols);
                    }
                }
            }
            BinlogPollResult res = mysqlBinlogClient.pollBinlogEvents(
                    cfg, schema, table, pkCol, cols, startPos, serverId, 500, 5000);
            return new LogPollBatch(res.events(), res.nextPosition().format());
        } catch (Exception e) {
            throw new IllegalStateException("MySQL Binlog 真日志捕获失败（请确认 binlog_format=ROW 且账号具有 REPLICATION SLAVE/CLIENT 权限）: " + e.getMessage(), e);
        }
    }

    /**
     * 真实 PostgreSQL 逻辑复制 WAL 日志捕获：
     * 1. 自动确保 Publication 与 Logical Replication Slot 就绪
     * 2. 通过 PGConnection.getReplicationAPI() 消费 pgoutput / test_decoding 流，
     *    先通过 committer 原子落盘 DuckDB，确认成功后再向 PG 反馈 LSN，保证至少一次投递
     */
    private LogPollBatch pollPgLogical(String dsCode,
                                       String schema,
                                       String table,
                                       String pkCol,
                                       String resolvedTarget,
                                       String slotName,
                                       String pubName,
                                       String pluginName,
                                       String lastOffset) {
        DatasourceConfig cfg = datasourceService.loadDecryptedConfig(dsCode);
        try {
            String startLsn = lastOffset;
            if (startLsn == null || startLsn.isBlank() || "0".equals(startLsn)) {
                try (Connection conn = openJdbc(cfg)) {
                    startLsn = pgLogicalClient.ensureSlotAndAnchorLsn(conn, schema, table, slotName, pubName, pluginName);
                }
            }
            PgPollResult res = pgLogicalClient.pollLogicalWal(
                    cfg, schema, table, pkCol, slotName, pubName, pluginName, startLsn, 500, 1500,
                    (evs, nextLsn) -> {
                        if (!evs.isEmpty()) {
                            applyEventsToDuckDb(resolvedTarget, pkCol, evs);
                        }
                    });
            return new LogPollBatch(res.events(), res.nextLsn(), true);
        } catch (Exception e) {
            throw new IllegalStateException("PostgreSQL 逻辑复制捕获失败（请确认 wal_level=logical 且账号具有 REPLICATION 权限）: " + e.getMessage(), e);
        }
    }

    public List<Map<String, Object>> listEvents(String streamCode, int limit) {
        int safe = Math.min(Math.max(limit, 1), 100);
        return metaJdbc.queryForList(
                "SELECT * FROM dmp_cdc_event_log WHERE stream_code = ? ORDER BY id DESC LIMIT ?",
                streamCode, safe);
    }

    public Map<String, Object> getOracleGuide() {
        String mysqlSql = """
                -- ========== 1. MySQL 5.7 / 8.0 / 8.4 真 Binlog CDC 开启指引 ==========
                -- my.cnf 配置（需重启 MySQL）:
                --   server-id = 1
                --   log_bin = mysql-bin
                --   binlog_format = ROW
                --   binlog_row_image = FULL

                -- 创建 CDC 专用账号并授予 Binlog 复制与一致性快照权限:
                CREATE USER 'cdc_user'@'%' IDENTIFIED WITH mysql_native_password BY 'StrongPass123';
                GRANT SELECT, RELOAD, SHOW DATABASES, REPLICATION SLAVE, REPLICATION CLIENT ON *.* TO 'cdc_user'@'%';
                FLUSH PRIVILEGES;
                """;
        String pgSql = """
                -- ========== 2. PostgreSQL 10+ 逻辑复制（pgoutput / test_decoding）开启指引 ==========
                -- postgresql.conf 配置（需重启 PostgreSQL）:
                --   wal_level = logical
                --   max_replication_slots = 10
                --   max_wal_senders = 10

                -- 创建 CDC 账号并开启表全列标识（支持 UPDATE/DELETE 获取完整旧值）:
                CREATE ROLE cdc_user WITH REPLICATION LOGIN PASSWORD 'StrongPass123';
                GRANT USAGE ON SCHEMA public TO cdc_user;
                GRANT SELECT ON ALL TABLES IN SCHEMA public TO cdc_user;
                ALTER TABLE public.your_table REPLICA IDENTITY FULL;
                -- Publication 与 Logical Replication Slot 将由 Mini-DMP 在首次快照时自动创建。
                """;
        String logMinerSql = """
                -- ========== 3. Oracle 11g / 12c / 19c / 21c LogMiner 开启指引 ==========
                ALTER DATABASE ARCHIVELOG;
                ALTER DATABASE ADD SUPPLEMENTAL LOG DATA (ALL) COLUMNS;

                CREATE USER c##cdc_user IDENTIFIED BY StrongPass123;
                GRANT CREATE SESSION, SET CONTAINER, LOGMINING TO c##cdc_user CONTAINER=ALL;
                GRANT SELECT ON V_$DATABASE TO c##cdc_user CONTAINER=ALL;
                GRANT SELECT ON V_$LOGMNR_CONTENTS TO c##cdc_user CONTAINER=ALL;
                GRANT EXECUTE_CATALOG_ROLE TO c##cdc_user CONTAINER=ALL;
                GRANT SELECT ANY TABLE TO c##cdc_user CONTAINER=ALL;
                -- 若无 DBA 权限，可改用「Oracle ORA_ROWSCN」模式，仅需目标表 SELECT 权限！
                """;
        Map<String, Object> guide = new LinkedHashMap<>();
        guide.put("supportedVersions", "MySQL 5.7/8.0/8.4 (Binlog v4 ROW) · PostgreSQL 10+ (pgoutput / test_decoding) · Oracle 11g-21c (LogMiner / ORA_ROWSCN)");
        guide.put("jdbcUrlExample", "jdbc:mysql://10.0.0.10:3306/trade_db | jdbc:postgresql://10.0.0.11:5432/trade_db | jdbc:oracle:thin:@//10.0.0.12:1521/ORCLPDB1");
        guide.put("driverClass", "com.mysql.cj.jdbc.Driver / org.postgresql.Driver / oracle.jdbc.OracleDriver");
        guide.put("mysqlSetupSql", mysqlSql);
        guide.put("pgSetupSql", pgSql);
        guide.put("oracleSetupSql", logMinerSql);
        guide.put("setupSql", mysqlSql + "\n" + pgSql + "\n" + logMinerSql);
        return guide;
    }

    /**
     * 真实 Oracle LogMiner 实时捕获：启动 DBMS_LOGMNR 并读取 V$LOGMNR_CONTENTS 解析 Redo SQL。
     */
    private List<CdcEvent> pollOracleLogMiner(String dsCode, String schema, String table, String pkCol, String lastScn) {
        long startScn = parseLong(lastScn, 0L);
        DatasourceConfig cfg = datasourceService.loadDecryptedConfig(dsCode);
        List<CdcEvent> out = new ArrayList<>();
        try (Connection conn = openJdbc(cfg)) {
            if (startScn <= 0) {
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT CURRENT_SCN FROM V$DATABASE")) {
                    if (rs.next()) startScn = rs.getLong(1) - 1;
                }
            }
            try (CallableStatement cs = conn.prepareCall(
                    "{call SYS.DBMS_LOGMNR.START_LOGMNR(STARTSCN => ?, OPTIONS => SYS.DBMS_LOGMNR.DICT_FROM_ONLINE_CATALOG + SYS.DBMS_LOGMNR.CONTINUOUS_MINE)}")) {
                cs.setLong(1, startScn + 1);
                cs.execute();
            }
            String q = "SELECT SCN, OPERATION_CODE, SQL_REDO FROM V$LOGMNR_CONTENTS " +
                    "WHERE SEG_OWNER = ? AND TABLE_NAME = ? AND OPERATION_CODE IN (1, 2, 3) AND SCN > ? " +
                    "ORDER BY SCN FETCH FIRST 200 ROWS ONLY";
            try (PreparedStatement ps = conn.prepareStatement(q)) {
                ps.setString(1, schema.toUpperCase());
                ps.setString(2, table.toUpperCase());
                ps.setLong(3, startScn);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String scn = String.valueOf(rs.getLong("SCN"));
                        int opCode = rs.getInt("OPERATION_CODE");
                        String redo = rs.getString("SQL_REDO");
                        CdcEvent ev = parseOracleRedoSql(opCode, scn, redo, pkCol);
                        if (ev != null) out.add(ev);
                    }
                }
            } finally {
                try (CallableStatement end = conn.prepareCall("{call SYS.DBMS_LOGMNR.END_LOGMNR}")) {
                    end.execute();
                } catch (Exception ignored) {
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("Oracle LogMiner 捕获失败（请确认已加载 ojdbc 驱动并授予 LOGMINING 权限）: " + e.getMessage(), e);
        }
        return out;
    }

    /**
     * 零 DBA 特权 Oracle 捕获模式：利用内置伪列 ORA_ROWSCN 增量拉取变更行。
     */
    private List<CdcEvent> pollOracleRowScn(String dsCode, String schema, String table, String pkCol, String lastScn) {
        long scn = parseLong(lastScn, 0L);
        DatasourceConfig cfg = datasourceService.loadDecryptedConfig(dsCode);
        String fullTbl = schema.isBlank() ? table : schema + "." + table;
        String sql = "SELECT ORA_ROWSCN AS _cdc_scn, t.* FROM " + fullTbl +
                " t WHERE ORA_ROWSCN > " + scn + " ORDER BY ORA_ROWSCN FETCH FIRST 300 ROWS ONLY";
        List<CdcEvent> out = new ArrayList<>();
        try (Connection conn = openJdbc(cfg);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            ResultSetMetaData meta = rs.getMetaData();
            int cols = meta.getColumnCount();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                String rowScn = lastScn;
                for (int i = 1; i <= cols; i++) {
                    String col = meta.getColumnLabel(i).toLowerCase();
                    Object val = rs.getObject(i);
                    if ("_cdc_scn".equals(col)) {
                        rowScn = String.valueOf(val);
                    } else {
                        row.put(col, val);
                    }
                }
                row.put("_cdc_scn", rowScn);
                row.put("_cdc_op", "UPSERT");
                String pkVal = String.valueOf(row.getOrDefault(pkCol.toLowerCase(), ""));
                out.add(new CdcEvent("UPDATE", rowScn, pkVal, row));
            }
        } catch (Exception e) {
            throw new IllegalStateException("Oracle ORA_ROWSCN 捕获失败: " + e.getMessage(), e);
        }
        return out;
    }

    /**
     * 通用 JDBC 增量位点轮询降级模式（无 Binlog / WAL 权限时按主键水位线拉取）。
     */
    private List<CdcEvent> pollJdbcIncremental(String dsCode, String schema, String table, String pkCol, String lastOffset) {
        String fullTbl = schema.isBlank() ? table : schema + "." + table;
        String sql = "SELECT * FROM " + fullTbl +
                (lastOffset != null && !lastOffset.isBlank() && !"0".equals(lastOffset)
                        ? " WHERE CAST(" + pkCol + " AS VARCHAR) > '" + lastOffset.replace("'", "''") + "'"
                        : "") +
                " ORDER BY " + pkCol + " LIMIT 200";
        List<Map<String, Object>> rows = datasourceService.queryByCode(dsCode, sql);
        List<CdcEvent> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> copy = new LinkedHashMap<>(r);
            String pkVal = String.valueOf(copy.getOrDefault(pkCol, ""));
            copy.put("_cdc_scn", pkVal);
            copy.put("_cdc_op", "INSERT");
            out.add(new CdcEvent("INSERT", pkVal, pkVal, copy));
        }
        return out;
    }

    /**
     * 内置零网络 Oracle LogMiner Redo 实时模拟器：
     * 每次轮询生成递增 SCN 的真实 INSERT / UPDATE / DELETE 事件，便于离线体验与自动化测试。
     */
    private List<CdcEvent> pollOracleSimulator(String streamCode, String pkCol, String lastOffset) {
        long baseScn = Math.max(100450000L, parseLong(lastOffset, 100450000L));
        long seq = simSeq.computeIfAbsent(streamCode, k -> new AtomicLong(0)).incrementAndGet();
        List<CdcEvent> out = new ArrayList<>();

        String pk1 = "ORA-" + (1000 + seq * 2 - 1);
        String pk2 = "ORA-" + (1000 + seq * 2);
        String[] channels = {"APP", "MINI", "WEB"};
        String[] cities = {"Shanghai", "Beijing", "Shenzhen", "Hangzhou"};

        Map<String, Object> r1 = new LinkedHashMap<>();
        r1.put(pkCol, pk1);
        r1.put("channel_code", channels[(int) (seq % channels.length)]);
        r1.put("city", cities[(int) (seq % cities.length)]);
        r1.put("pay_amt", Math.round((120.0 + (seq * 37 % 450)) * 100.0) / 100.0);
        r1.put("order_status", "PAID");
        r1.put("_cdc_scn", String.valueOf(baseScn + 1));
        r1.put("_cdc_op", "INSERT");
        r1.put("_cdc_ts", LocalDateTime.now().toString());
        out.add(new CdcEvent("INSERT", String.valueOf(baseScn + 1), pk1, r1));

        Map<String, Object> r2 = new LinkedHashMap<>();
        if (seq % 2 == 1) {
            r2.put(pkCol, pk2);
            r2.put("channel_code", "APP");
            r2.put("city", "Shanghai");
            r2.put("pay_amt", 399.0);
            r2.put("order_status", "PAID");
            r2.put("_cdc_scn", String.valueOf(baseScn + 2));
            r2.put("_cdc_op", "INSERT");
            r2.put("_cdc_ts", LocalDateTime.now().toString());
            out.add(new CdcEvent("INSERT", String.valueOf(baseScn + 2), pk2, r2));
        } else {
            String prevPk = "ORA-" + (1000 + (seq - 1) * 2 - 1);
            r2.put(pkCol, prevPk);
            r2.put("channel_code", "APP");
            r2.put("city", "Shanghai");
            r2.put("pay_amt", 520.0);
            r2.put("order_status", "COMPLETED");
            r2.put("_cdc_scn", String.valueOf(baseScn + 2));
            r2.put("_cdc_op", "UPDATE");
            r2.put("_cdc_ts", LocalDateTime.now().toString());
            out.add(new CdcEvent("UPDATE", String.valueOf(baseScn + 2), prevPk, r2));

            String delPk = "ORA-" + (1000 + (seq - 1) * 2);
            Map<String, Object> r3 = new LinkedHashMap<>();
            r3.put(pkCol, delPk);
            r3.put("_cdc_scn", String.valueOf(baseScn + 3));
            r3.put("_cdc_op", "DELETE");
            out.add(new CdcEvent("DELETE", String.valueOf(baseScn + 3), delPk, r3));
        }
        return out;
    }

    /**
     * 解析 Oracle LogMiner SQL_REDO 为结构化事件（支持 INSERT / UPDATE / DELETE）。
     */
    CdcEvent parseOracleRedoSql(int opCode, String scn, String redo, String pkCol) {
        if (redo == null || redo.isBlank()) return null;
        String clean = redo.replaceAll(";\\s*$", "").trim();
        Map<String, Object> row = new LinkedHashMap<>();
        String opType = opCode == 1 ? "INSERT" : (opCode == 2 ? "DELETE" : "UPDATE");

        if (opCode == 1) {
            Matcher m = INSERT_PATTERN.matcher(clean);
            if (m.find()) {
                String[] cols = m.group(1).split(",");
                String[] vals = m.group(2).split(",(?=(?:[^']*'[^']*')*[^']*$)");
                for (int i = 0; i < Math.min(cols.length, vals.length); i++) {
                    String c = cols[i].replace("\"", "").trim().toLowerCase();
                    String v = vals[i].trim();
                    if ("NULL".equalsIgnoreCase(v)) row.put(c, null);
                    else if (v.startsWith("'") && v.endsWith("'")) row.put(c, v.substring(1, v.length() - 1));
                    else row.put(c, v);
                }
            }
        } else if (opCode == 3) {
            Matcher m = UPDATE_SET_PATTERN.matcher(clean);
            if (m.find()) {
                extractKeyValues(m.group(2), row);
                extractKeyValues(m.group(1), row);
            }
        } else if (opCode == 2) {
            extractKeyValues(clean, row);
        }

        row.put("_cdc_scn", scn);
        row.put("_cdc_op", opType);
        String pkVal = String.valueOf(row.getOrDefault(pkCol.toLowerCase(), row.getOrDefault(pkCol, "")));
        return new CdcEvent(opType, scn, pkVal, row);
    }

    private void extractKeyValues(String segment, Map<String, Object> target) {
        Matcher kv = WHERE_KV_PATTERN.matcher(segment);
        while (kv.find()) {
            String key = kv.group(1).toLowerCase();
            String val = kv.group(3) != null ? kv.group(3) : kv.group(4);
            target.put(key, val);
        }
    }

    /**
     * 将 CDC 变更事件实时幂等写入本地 DuckDB ODS 镜像表（自动建表 + 增量加列演进 + ON CONFLICT DO UPDATE + DELETE）。
     */
    private void applyEventsToDuckDb(String targetTable, String pkCol, List<CdcEvent> events) {
        String pkLower = SqlIdentifierValidator.requireSafeIdentifier(pkCol.toLowerCase(), "primaryKeyCol");
        SqlIdentifierValidator.requireSafeTableName(targetTable, "targetTable");
        Map<String, Object> sampleRow = events.stream()
                .filter(e -> !"DELETE".equals(e.opType()) && !e.row().isEmpty())
                .map(CdcEvent::row)
                .findFirst()
                .orElse(null);

        try (Connection conn = duckDbConfig.openConnection()) {
            boolean origAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try (Statement stmt = conn.createStatement()) {
                if (targetTable.contains(".")) {
                    stmt.execute("CREATE SCHEMA IF NOT EXISTS " + targetTable.substring(0, targetTable.indexOf('.')));
                }
                if (sampleRow != null) {
                    List<String> cols = new ArrayList<>(sampleRow.keySet());
                    List<String> defs = new ArrayList<>();
                    for (String c : cols) {
                        SqlIdentifierValidator.requireSafeIdentifier(c, "column");
                        String def = c + " " + inferSqlType(sampleRow.get(c));
                        if (c.equalsIgnoreCase(pkLower)) def += " PRIMARY KEY";
                        defs.add(def);
                    }
                    stmt.execute("CREATE TABLE IF NOT EXISTS " + targetTable + " (" + String.join(", ", defs) + ")");

                    // 自动补齐增量事件中新增的列（Schema 演进兼容）
                    Set<String> existingCols = new LinkedHashSet<>();
                    try (ResultSet rs = stmt.executeQuery("DESCRIBE " + targetTable)) {
                        while (rs.next()) {
                            existingCols.add(rs.getString(1).toLowerCase());
                        }
                    } catch (SQLException ignored) {
                    }
                    if (!existingCols.isEmpty()) {
                        for (CdcEvent ev : events) {
                            if ("DELETE".equals(ev.opType())) continue;
                            for (Map.Entry<String, Object> entry : ev.row().entrySet()) {
                                String cLower = SqlIdentifierValidator.requireSafeIdentifier(entry.getKey().toLowerCase(), "column");
                                if (!existingCols.contains(cLower)) {
                                    stmt.execute("ALTER TABLE " + targetTable + " ADD COLUMN " + cLower + " " + inferSqlType(entry.getValue()));
                                    existingCols.add(cLower);
                                }
                            }
                        }
                    }
                }

                for (CdcEvent ev : events) {
                    if ("DELETE".equals(ev.opType())) {
                        Object deleteKey = ev.row().containsKey(pkLower) ? ev.row().get(pkLower) : ev.pkValue();
                        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM " + targetTable + " WHERE " + pkLower + " = ?")) {
                            ps.setObject(1, deleteKey);
                            ps.executeUpdate();
                        } catch (SQLException e) {
                            String err = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
                            if (!(err.contains("does not exist") || err.contains("catalog"))) {
                                throw e;
                            }
                        }
                    } else {
                        List<String> cols = new ArrayList<>(ev.row().keySet());
                        for (String c : cols) {
                            SqlIdentifierValidator.requireSafeIdentifier(c, "column");
                        }
                        String placeholders = String.join(", ", cols.stream().map(c -> "?").toList());
                        List<String> nonPk = cols.stream().filter(c -> !c.equalsIgnoreCase(pkLower)).toList();
                        String sql = "INSERT INTO " + targetTable + " (" + String.join(", ", cols) + ") VALUES (" + placeholders + ")";
                        if (!nonPk.isEmpty()) {
                            String updates = String.join(", ", nonPk.stream().map(c -> c + " = EXCLUDED." + c).toList());
                            sql += " ON CONFLICT (" + pkLower + ") DO UPDATE SET " + updates;
                        }
                        try (PreparedStatement ps = conn.prepareStatement(sql)) {
                            for (int i = 0; i < cols.size(); i++) {
                                ps.setObject(i + 1, ev.row().get(cols.get(i)));
                            }
                            ps.executeUpdate();
                        }
                    }
                }
                conn.commit();
            } catch (SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                throw e;
            } finally {
                try {
                    conn.setAutoCommit(origAutoCommit);
                } catch (SQLException ignored) {
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("DuckDB CDC 镜像写入失败: " + e.getMessage(), e);
        }
    }

    private void notifyFailureThrottled(String streamCode, String errMsg) {
        if (alertNotificationService == null) return;
        long now = System.currentTimeMillis();
        Long last = lastAlertSentAt.get(streamCode);
        if (last != null && now - last < ALERT_COOLDOWN_MS) {
            return;
        }
        lastAlertSentAt.put(streamCode, now);
        try {
            String safeErr = SqlIdentifierValidator.redactCredentials(errMsg);
            alertNotificationService.notifyFailure(
                    "CDC",
                    streamCode,
                    "实时 CDC 通道异常: " + streamCode,
                    "CDC 日志捕获发生异常，请检查源库日志位点或复制权限：\n" + truncate(safeErr, 400));
        } catch (Exception ignored) {
        }
    }

    private Connection openJdbc(DatasourceConfig cfg) throws SQLException {
        if (cfg.getDriverClassName() != null && !cfg.getDriverClassName().isBlank()) {
            try {
                Class.forName(cfg.getDriverClassName());
            } catch (ClassNotFoundException e) {
                throw new SQLException("JDBC 驱动未找到: " + cfg.getDriverClassName() + "（请将对应驱动 JAR 放入类路径）", e);
            }
        }
        return DriverManager.getConnection(
                cfg.getJdbcUrl(),
                cfg.getUsername() == null ? "" : cfg.getUsername(),
                cfg.getPassword() == null ? "" : cfg.getPassword());
    }

    private String inferSqlType(Object sample) {
        if (sample instanceof Integer || sample instanceof Long || sample instanceof Short || sample instanceof Byte) return "BIGINT";
        if (sample instanceof Float || sample instanceof Double || sample instanceof java.math.BigDecimal) return "DOUBLE";
        if (sample instanceof Boolean) return "BOOLEAN";
        return "VARCHAR(512)";
    }

    private long parseLong(String s, long def) {
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return def;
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

    private String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
