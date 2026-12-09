package com.minidmp.cdc;

import com.minidmp.cdc.CdcEngineService.CdcEvent;
import com.minidmp.datasource.model.DatasourceConfig;
import org.postgresql.PGConnection;
import org.postgresql.PGProperty;
import org.postgresql.replication.LogSequenceNumber;
import org.postgresql.replication.PGReplicationStream;
import org.postgresql.replication.fluent.logical.ChainedLogicalStreamBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PostgreSQL 原生逻辑复制（Logical Replication）客户端与协议解码器：
 * - 基于 postgresql-jdbc 内置 PGConnection.getReplicationAPI() 实现真 WAL 日志流式读取
 * - 自动校验/创建逻辑复制槽（pg_create_logical_replication_slot）与 Publication（CREATE PUBLICATION）
 * - 原生支持 pgoutput（PostgreSQL 10+ 内置二进制逻辑复制协议：B / R / I / U / D / C）
 * - 兼支持 test_decoding 文本插件解码
 * - 支持 LSN 位点追踪与 Standby Status Update（setAppliedLSN / setFlushedLSN / forceUpdateStatus）
 */
public class PgLogicalReplicationClient {

    private static final Logger log = LoggerFactory.getLogger(PgLogicalReplicationClient.class);

    private static final Pattern SAFE_IDENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");

    public record PgPollResult(List<CdcEvent> events, String nextLsn) {}

    @FunctionalInterface
    public interface PgBatchCommitter {
        void commit(List<CdcEvent> events, String nextLsn) throws Exception;
    }

    public record PgRelationColumn(String name, int typeOid, boolean isKey) {}

    public record PgRelationMeta(int relationId, String namespace, String name, List<PgRelationColumn> columns) {}

    /**
     * 确保逻辑复制槽与 Publication 已就绪，并返回当前一致的 WAL LSN 锚点（用于首次全量快照衔接）。
     */
    public String ensureSlotAndAnchorLsn(Connection jdbcConn,
                                         String schema,
                                         String table,
                                         String slotName,
                                         String publicationName,
                                         String pluginName) throws SQLException {
        String safeSlot = sanitizeIdentifier(slotName, "dmp_cdc_slot");
        String safePub = sanitizeIdentifier(publicationName, "dmp_cdc_pub");
        String safePlugin = (pluginName == null || pluginName.isBlank()) ? "pgoutput" : pluginName.trim().toLowerCase();
        if (table == null || !SAFE_IDENT.matcher(table.trim()).matches()) {
            throw new IllegalArgumentException("非法的 PostgreSQL 表名: " + table);
        }
        if (schema != null && !schema.isBlank() && !SAFE_IDENT.matcher(schema.trim()).matches()) {
            throw new IllegalArgumentException("非法的 PostgreSQL Schema 名称: " + schema);
        }

        if ("pgoutput".equals(safePlugin)) {
            boolean pubExists = false;
            try (PreparedStatement ps = jdbcConn.prepareStatement(
                    "SELECT 1 FROM pg_publication WHERE pubname = ?")) {
                ps.setString(1, safePub);
                try (ResultSet rs = ps.executeQuery()) {
                    pubExists = rs.next();
                }
            }
            if (!pubExists) {
                String fullTable = (schema == null || schema.isBlank()) ? table.trim() : schema.trim() + "." + table.trim();
                try (Statement st = jdbcConn.createStatement()) {
                    st.execute("CREATE PUBLICATION " + safePub + " FOR TABLE " + fullTable);
                    log.info("Created PostgreSQL publication {} for {}", safePub, fullTable);
                }
            }
        }

        String confirmedLsn = null;
        try (PreparedStatement ps = jdbcConn.prepareStatement(
                "SELECT confirmed_flush_lsn::text FROM pg_replication_slots WHERE slot_name = ?")) {
            ps.setString(1, safeSlot);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    confirmedLsn = rs.getString(1);
                }
            }
        }

        if (confirmedLsn == null) {
            try (PreparedStatement ps = jdbcConn.prepareStatement(
                    "SELECT lsn::text FROM pg_create_logical_replication_slot(?, ?)")) {
                ps.setString(1, safeSlot);
                ps.setString(2, safePlugin);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        confirmedLsn = rs.getString(1);
                        log.info("Created PostgreSQL logical replication slot {} ({}) at LSN {}", safeSlot, safePlugin, confirmedLsn);
                    }
                }
            }
        }

        if (confirmedLsn == null || confirmedLsn.isBlank()) {
            try (Statement st = jdbcConn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT pg_current_wal_lsn()::text")) {
                if (rs.next()) {
                    confirmedLsn = rs.getString(1);
                }
            }
        }
        return confirmedLsn == null ? "0/0" : confirmedLsn;
    }

    /**
     * 通过 PostgreSQL 原生 Replication 协议拉取一批 WAL 逻辑复制变更事件。
     * 若提供 committer，则先回调落盘（写入 DuckDB + 持久化位点），确认落盘成功后再向 PG 发送 Standby Status Update 推进 LSN，保证至少一次投递不丢数。
     */
    public PgPollResult pollLogicalWal(DatasourceConfig cfg,
                                       String targetSchema,
                                       String targetTable,
                                       String pkCol,
                                       String slotName,
                                       String publicationName,
                                       String pluginName,
                                       String startLsnStr,
                                       int maxEvents,
                                       int maxWaitMs,
                                       PgBatchCommitter committer) throws Exception {
        String safeSlot = sanitizeIdentifier(slotName, "dmp_cdc_slot");
        String safePub = sanitizeIdentifier(publicationName, "dmp_cdc_pub");
        String safePlugin = (pluginName == null || pluginName.isBlank()) ? "pgoutput" : pluginName.trim().toLowerCase();

        Properties props = new Properties();
        PGProperty.USER.set(props, cfg.getUsername() == null ? "" : cfg.getUsername());
        PGProperty.PASSWORD.set(props, cfg.getPassword() == null ? "" : cfg.getPassword());
        PGProperty.ASSUME_MIN_SERVER_VERSION.set(props, "9.4");
        PGProperty.REPLICATION.set(props, "database");
        PGProperty.PREFER_QUERY_MODE.set(props, "simple");

        LogSequenceNumber startLsn = parseLsn(startLsnStr);
        PgOutputDecoder pgOutputDecoder = new PgOutputDecoder(targetSchema, targetTable, pkCol);
        TestDecodingParser testDecodingParser = new TestDecodingParser(targetSchema, targetTable, pkCol);

        List<CdcEvent> captured = new ArrayList<>();
        LogSequenceNumber lastProcessedLsn = startLsn;

        try (Connection replConn = DriverManager.getConnection(cfg.getJdbcUrl(), props)) {
            PGConnection pgConn = replConn.unwrap(PGConnection.class);
            ChainedLogicalStreamBuilder builder = pgConn.getReplicationAPI()
                    .replicationStream()
                    .logical()
                    .withSlotName(safeSlot)
                    .withStatusInterval(5, TimeUnit.SECONDS);

            if (startLsn != null && startLsn.asLong() > 0) {
                builder.withStartPosition(startLsn);
            }
            if ("pgoutput".equals(safePlugin)) {
                builder.withSlotOption("proto_version", "1")
                        .withSlotOption("publication_names", safePub);
            } else {
                builder.withSlotOption("include-xids", "1")
                        .withSlotOption("skip-empty-xacts", "1");
            }

            try (PGReplicationStream stream = builder.start()) {
                long deadline = System.currentTimeMillis() + Math.max(300, maxWaitMs);
                int emptyPolls = 0;
                while ((captured.size() < maxEvents || pgOutputDecoder.isInTransaction()) && System.currentTimeMillis() < deadline) {
                    ByteBuffer msg = stream.readPending();
                    if (msg == null) {
                        emptyPolls++;
                        if (emptyPolls >= 3) {
                            break;
                        }
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                        continue;
                    }
                    emptyPolls = 0;
                    LogSequenceNumber msgLsn = stream.getLastReceiveLSN();
                    String lsnText = msgLsn != null ? msgLsn.asString() : (lastProcessedLsn != null ? lastProcessedLsn.asString() : "0/0");

                    CdcEvent ev = "pgoutput".equals(safePlugin)
                            ? pgOutputDecoder.decode(msg, lsnText)
                            : testDecodingParser.parse(StandardCharsets.UTF_8.decode(msg.slice()).toString(), lsnText);
                    if (ev != null) {
                        captured.add(ev);
                    }
                    if (msgLsn != null && msgLsn.asLong() > 0) {
                        lastProcessedLsn = msgLsn;
                    }
                }

                String nextLsn = lastProcessedLsn != null && lastProcessedLsn.asLong() > 0
                        ? lastProcessedLsn.asString()
                        : (startLsnStr == null || startLsnStr.isBlank() ? "0/0" : startLsnStr);

                // 先执行下游落盘回调，确认落盘成功后再向 PG 反馈 confirmed_flush_lsn，确保至少一次投递
                if (committer != null) {
                    committer.commit(captured, nextLsn);
                }

                if (lastProcessedLsn != null && lastProcessedLsn.asLong() > 0) {
                    stream.setAppliedLSN(lastProcessedLsn);
                    stream.setFlushedLSN(lastProcessedLsn);
                    stream.forceUpdateStatus();
                }
                return new PgPollResult(captured, nextLsn);
            }
        }
    }

    public static LogSequenceNumber parseLsn(String lsnStr) {
        if (lsnStr == null || lsnStr.isBlank() || "0".equals(lsnStr.trim())) {
            return LogSequenceNumber.INVALID_LSN;
        }
        try {
            return LogSequenceNumber.valueOf(lsnStr.trim());
        } catch (Exception e) {
            return LogSequenceNumber.INVALID_LSN;
        }
    }

    private static String sanitizeIdentifier(String raw, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        String clean = raw.trim().toLowerCase().replaceAll("[^a-z0-9_]", "_");
        return clean.isBlank() ? fallback : clean;
    }

    // ==================== PostgreSQL pgoutput Binary Protocol Decoder ====================

    /**
     * PostgreSQL 10+ 内置 pgoutput 二进制协议解码器（纯内存实现，支持离线单元测试）。
     * 消息类型：'B' Begin / 'R' Relation / 'I' Insert / 'U' Update / 'D' Delete / 'C' Commit。
     */
    public static class PgOutputDecoder {
        private final String targetSchema;
        private final String targetTable;
        private final String pkCol;
        private final Map<Integer, PgRelationMeta> relations = new HashMap<>();
        private boolean inTransaction = false;

        public PgOutputDecoder(String targetSchema, String targetTable, String pkCol) {
            this.targetSchema = targetSchema == null ? "" : targetSchema;
            this.targetTable = targetTable == null ? "" : targetTable;
            this.pkCol = pkCol == null ? "id" : pkCol.toLowerCase();
        }

        public boolean isInTransaction() {
            return inTransaction;
        }

        public CdcEvent decode(ByteBuffer buf, String lsnText) {
            if (buf == null || !buf.hasRemaining()) {
                return null;
            }
            ByteBuffer bb = buf.slice();
            char msgType = (char) bb.get();
            return switch (msgType) {
                case 'B' -> {
                    inTransaction = true;
                    yield null;
                }
                case 'C' -> {
                    inTransaction = false;
                    yield null;
                }
                case 'R' -> {
                    decodeRelation(bb);
                    yield null;
                }
                case 'I' -> decodeInsert(bb, lsnText);
                case 'U' -> decodeUpdate(bb, lsnText);
                case 'D' -> decodeDelete(bb, lsnText);
                case 'T', 'O', 'Y' -> null;
                default -> null;
            };
        }

        private void decodeRelation(ByteBuffer bb) {
            int relId = bb.getInt();
            String ns = readCString(bb);
            String name = readCString(bb);
            bb.get(); // replica identity
            int numCols = Short.toUnsignedInt(bb.getShort());
            List<PgRelationColumn> cols = new ArrayList<>(numCols);
            for (int i = 0; i < numCols; i++) {
                byte flags = bb.get();
                String colName = readCString(bb).toLowerCase();
                int typeOid = bb.getInt();
                bb.getInt(); // type modifier
                cols.add(new PgRelationColumn(colName, typeOid, (flags & 0x01) != 0));
            }
            relations.put(relId, new PgRelationMeta(relId, ns, name, cols));
        }

        private CdcEvent decodeInsert(ByteBuffer bb, String lsnText) {
            int relId = bb.getInt();
            PgRelationMeta meta = relations.get(relId);
            if (meta == null || !matchesTarget(meta)) return null;
            char tupleTag = (char) bb.get(); // 'N'
            if (tupleTag != 'N') return null;
            Map<String, Object> row = readTupleData(bb, meta);
            return buildEvent("INSERT", lsnText, row);
        }

        private CdcEvent decodeUpdate(ByteBuffer bb, String lsnText) {
            int relId = bb.getInt();
            PgRelationMeta meta = relations.get(relId);
            if (meta == null || !matchesTarget(meta)) return null;
            char tag = (char) bb.get();
            if (tag == 'K' || tag == 'O') {
                readTupleData(bb, meta); // skip old tuple
                tag = (char) bb.get();
            }
            if (tag != 'N') return null;
            Map<String, Object> newRow = readTupleData(bb, meta);
            return buildEvent("UPDATE", lsnText, newRow);
        }

        private CdcEvent decodeDelete(ByteBuffer bb, String lsnText) {
            int relId = bb.getInt();
            PgRelationMeta meta = relations.get(relId);
            if (meta == null || !matchesTarget(meta)) return null;
            char tag = (char) bb.get(); // 'K' or 'O'
            if (tag != 'K' && tag != 'O') return null;
            Map<String, Object> oldRow = readTupleData(bb, meta);
            return buildEvent("DELETE", lsnText, oldRow);
        }

        private Map<String, Object> readTupleData(ByteBuffer bb, PgRelationMeta meta) {
            int numCols = Short.toUnsignedInt(bb.getShort());
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 0; i < numCols; i++) {
                PgRelationColumn col = i < meta.columns().size()
                        ? meta.columns().get(i)
                        : new PgRelationColumn("col_" + (i + 1), 25, false);
                char kind = (char) bb.get();
                if (kind == 'n') {
                    row.put(col.name(), null);
                } else if (kind == 'u') {
                    // unchanged TOAST value: omit so upsert won't overwrite
                } else if (kind == 't') {
                    int len = bb.getInt();
                    byte[] bytes = new byte[Math.max(0, len)];
                    bb.get(bytes);
                    String textVal = new String(bytes, StandardCharsets.UTF_8);
                    row.put(col.name(), convertPgType(textVal, col.typeOid()));
                }
            }
            return row;
        }

        private CdcEvent buildEvent(String opType, String lsnText, Map<String, Object> row) {
            row.put("_cdc_scn", lsnText);
            row.put("_cdc_op", opType);
            row.put("_cdc_ts", LocalDateTime.now().toString());
            String pkVal = String.valueOf(row.getOrDefault(pkCol, ""));
            return new CdcEvent(opType, lsnText, pkVal, row);
        }

        private boolean matchesTarget(PgRelationMeta meta) {
            boolean tableOk = targetTable.isBlank() || targetTable.equalsIgnoreCase(meta.name());
            boolean schemaOk = targetSchema.isBlank() || targetSchema.equalsIgnoreCase(meta.namespace());
            return tableOk && schemaOk;
        }

        private static String readCString(ByteBuffer bb) {
            int start = bb.position();
            while (bb.hasRemaining() && bb.get() != 0) {
                // advance
            }
            int end = bb.position() - 1;
            byte[] bytes = new byte[Math.max(0, end - start)];
            int saved = bb.position();
            bb.position(start);
            bb.get(bytes);
            bb.position(saved);
            return new String(bytes, StandardCharsets.UTF_8);
        }

        private static Object convertPgType(String val, int typeOid) {
            try {
                return switch (typeOid) {
                    case 16 -> "t".equalsIgnoreCase(val) || "true".equalsIgnoreCase(val); // bool
                    case 20, 21, 23 -> Long.parseLong(val); // int8, int2, int4
                    case 700, 701, 1700 -> Double.parseDouble(val); // float4, float8, numeric
                    default -> val;
                };
            } catch (Exception e) {
                return val;
            }
        }
    }

    // ==================== PostgreSQL test_decoding Text Parser ====================

    /**
     * PostgreSQL test_decoding 文本插件解析器：
     * 示例: table public.orders: INSERT: id[integer]:101 amount[numeric]:99.5 status[character varying]:'PAID'
     */
    public static class TestDecodingParser {
        private static final Pattern LINE_PATTERN = Pattern.compile(
                "^table\\s+([^.]+)\\.([^:]+):\\s+(INSERT|UPDATE|DELETE):\\s*(.+)$");
        private static final Pattern COL_PATTERN = Pattern.compile(
                "([A-Za-z0-9_]+)\\[([^\\]]+)\\]:('(?:''|[^'])*'|null|\\S+)");

        private final String targetSchema;
        private final String targetTable;
        private final String pkCol;

        public TestDecodingParser(String targetSchema, String targetTable, String pkCol) {
            this.targetSchema = targetSchema == null ? "" : targetSchema;
            this.targetTable = targetTable == null ? "" : targetTable;
            this.pkCol = pkCol == null ? "id" : pkCol.toLowerCase();
        }

        public CdcEvent parse(String line, String lsnText) {
            if (line == null || line.isBlank()) return null;
            Matcher m = LINE_PATTERN.matcher(line.trim());
            if (!m.matches()) return null;
            String schema = m.group(1).replace("\"", "");
            String table = m.group(2).replace("\"", "");
            if (!targetSchema.isBlank() && !targetSchema.equalsIgnoreCase(schema)) return null;
            if (!targetTable.isBlank() && !targetTable.equalsIgnoreCase(table)) return null;

            String opType = m.group(3).toUpperCase();
            String body = m.group(4);
            // UPDATE 可能包含 "old-key: ... new-tuple: ..."，优先取 new-tuple
            int newTupleIdx = body.indexOf("new-tuple:");
            if (newTupleIdx >= 0) {
                body = body.substring(newTupleIdx + "new-tuple:".length()).trim();
            }

            Map<String, Object> row = new LinkedHashMap<>();
            Matcher cm = COL_PATTERN.matcher(body);
            while (cm.find()) {
                String col = cm.group(1).toLowerCase();
                String type = cm.group(2).toLowerCase();
                String rawVal = cm.group(3);
                if ("null".equalsIgnoreCase(rawVal)) {
                    row.put(col, null);
                } else if (rawVal.startsWith("'") && rawVal.endsWith("'")) {
                    row.put(col, rawVal.substring(1, rawVal.length() - 1).replace("''", "'"));
                } else if (type.contains("int")) {
                    row.put(col, Long.parseLong(rawVal));
                } else if (type.contains("numeric") || type.contains("double") || type.contains("real") || type.contains("float")) {
                    row.put(col, Double.parseDouble(rawVal));
                } else if (type.contains("bool")) {
                    row.put(col, "true".equalsIgnoreCase(rawVal) || "t".equalsIgnoreCase(rawVal));
                } else {
                    row.put(col, rawVal);
                }
            }
            row.put("_cdc_scn", lsnText);
            row.put("_cdc_op", opType);
            row.put("_cdc_ts", LocalDateTime.now().toString());
            String pkVal = String.valueOf(row.getOrDefault(pkCol, ""));
            return new CdcEvent(opType, lsnText, pkVal, row);
        }
    }
}
