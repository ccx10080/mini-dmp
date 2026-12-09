package com.minidmp.cdc;

import com.minidmp.cdc.CdcEngineService.CdcEvent;
import com.minidmp.datasource.model.DatasourceConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯 Java 零外部依赖的 MySQL Binlog v4 协议客户端与二进制事件解码器：
 * - 支持 MySQL 5.7 / 8.0 / 8.4 协议握手（mysql_native_password / caching_sha2_password）
 * - 支持 COM_REGISTER_SLAVE + COM_BINLOG_DUMP（含 BINLOG_DUMP_NON_BLOCK 批量拉取模式）
 * - 原生解码 FORMAT_DESCRIPTION / ROTATE / TABLE_MAP / WRITE_ROWS_V1/V2 / UPDATE_ROWS_V1/V2 / DELETE_ROWS_V1/V2 / XID
 * - 支持 CRC32 4 字节校验和自动剥离与精确 (binlog_file:binlog_pos) 位点推进
 */
public class MySqlBinlogProtocolClient {

    private static final Logger log = LoggerFactory.getLogger(MySqlBinlogProtocolClient.class);

    // MySQL Command Codes
    private static final int COM_QUERY = 0x03;
    private static final int COM_BINLOG_DUMP = 0x12;
    private static final int COM_REGISTER_SLAVE = 0x15;
    private static final int BINLOG_DUMP_NON_BLOCK = 0x01;

    // MySQL Binlog Event Types
    public static final int ROTATE_EVENT = 0x04;
    public static final int FORMAT_DESCRIPTION_EVENT = 0x0F;
    public static final int XID_EVENT = 0x10;
    public static final int TABLE_MAP_EVENT = 0x13;
    public static final int WRITE_ROWS_EVENT_V1 = 0x17;
    public static final int UPDATE_ROWS_EVENT_V1 = 0x18;
    public static final int DELETE_ROWS_EVENT_V1 = 0x19;
    public static final int WRITE_ROWS_EVENT_V2 = 0x1E;
    public static final int UPDATE_ROWS_EVENT_V2 = 0x1F;
    public static final int DELETE_ROWS_EVENT_V2 = 0x20;

    // MySQL Column Types (field_type)
    public static final int MYSQL_TYPE_TINY = 1;
    public static final int MYSQL_TYPE_SHORT = 2;
    public static final int MYSQL_TYPE_LONG = 3;
    public static final int MYSQL_TYPE_FLOAT = 4;
    public static final int MYSQL_TYPE_DOUBLE = 5;
    public static final int MYSQL_TYPE_TIMESTAMP = 7;
    public static final int MYSQL_TYPE_LONGLONG = 8;
    public static final int MYSQL_TYPE_INT24 = 9;
    public static final int MYSQL_TYPE_DATE = 10;
    public static final int MYSQL_TYPE_DATETIME = 12;
    public static final int MYSQL_TYPE_YEAR = 13;
    public static final int MYSQL_TYPE_VARCHAR = 15;
    public static final int MYSQL_TYPE_TIMESTAMP2 = 17;
    public static final int MYSQL_TYPE_DATETIME2 = 18;
    public static final int MYSQL_TYPE_NEWDECIMAL = 246;
    public static final int MYSQL_TYPE_TINY_BLOB = 249;
    public static final int MYSQL_TYPE_MEDIUM_BLOB = 250;
    public static final int MYSQL_TYPE_LONG_BLOB = 251;
    public static final int MYSQL_TYPE_BLOB = 252;
    public static final int MYSQL_TYPE_VAR_STRING = 253;
    public static final int MYSQL_TYPE_STRING = 254;

    private static final Pattern JDBC_MYSQL_PATTERN = Pattern.compile(
            "jdbc:mysql://([^/:?]+)(?::(\\d+))?(?:/([^?]*))?.*", Pattern.CASE_INSENSITIVE);

    public record BinlogPosition(String file, long position) {
        public String format() {
            if (file == null || file.isBlank()) {
                return String.valueOf(position);
            }
            return file + ":" + position;
        }

        public static BinlogPosition parse(String raw) {
            if (raw == null || raw.isBlank() || "0".equals(raw.trim())) {
                return new BinlogPosition("", 4L);
            }
            int idx = raw.lastIndexOf(':');
            if (idx > 0) {
                String f = raw.substring(0, idx).trim();
                long pos = 4L;
                try {
                    pos = Math.max(4L, Long.parseLong(raw.substring(idx + 1).trim()));
                } catch (NumberFormatException ignored) {
                }
                return new BinlogPosition(f, pos);
            }
            return new BinlogPosition(raw.trim(), 4L);
        }
    }

    public record BinlogPollResult(List<CdcEvent> events, BinlogPosition nextPosition) {}

    public record TableMapMeta(long tableId, String schema, String table, int[] columnTypes, int[] columnMeta) {}

    /**
     * 通过 JDBC 查询 MySQL 当前主库 Binlog 坐标（兼容 MySQL 8.4 SHOW BINARY LOG STATUS 与 5.7/8.0 SHOW MASTER STATUS）。
     */
    public BinlogPosition queryCurrentPosition(Connection jdbcConn) throws SQLException {
        String[] probes = {"SHOW BINARY LOG STATUS", "SHOW MASTER STATUS"};
        SQLException lastErr = null;
        for (String sql : probes) {
            try (Statement st = jdbcConn.createStatement();
                 ResultSet rs = st.executeQuery(sql)) {
                if (rs.next()) {
                    String file = rs.getString("File");
                    long pos = rs.getLong("Position");
                    return new BinlogPosition(file, pos);
                }
            } catch (SQLException e) {
                lastErr = e;
            }
        }
        throw new SQLException("无法获取 MySQL Binlog 坐标（请确认已开启 log_bin=ON 且账号具有 REPLICATION CLIENT 权限）", lastErr);
    }

    /**
     * 通过 information_schema.columns 按 ORDINAL_POSITION 读取表列名列表，供 ROW 事件映射到业务列名。
     */
    public List<String> loadTableColumns(Connection jdbcConn, String schema, String table) throws SQLException {
        List<String> cols = new ArrayList<>();
        String sql = "SELECT COLUMN_NAME FROM information_schema.columns " +
                "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? ORDER BY ORDINAL_POSITION";
        try (PreparedStatement ps = jdbcConn.prepareStatement(sql)) {
            ps.setString(1, schema);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    cols.add(rs.getString(1).toLowerCase());
                }
            }
        }
        return cols;
    }

    /**
     * 通过原生 MySQL Binlog v4 协议拉取指定表的一批增量变更事件（非阻塞批量模式，读到当前日志末尾或达到 maxEvents 即返回）。
     */
    public BinlogPollResult pollBinlogEvents(DatasourceConfig cfg,
                                             String targetSchema,
                                             String targetTable,
                                             String pkCol,
                                             List<String> columnNames,
                                             BinlogPosition startPos,
                                             long serverId,
                                             int maxEvents,
                                             int socketTimeoutMs) throws IOException {
        Matcher m = JDBC_MYSQL_PATTERN.matcher(cfg.getJdbcUrl() == null ? "" : cfg.getJdbcUrl());
        if (!m.matches()) {
            throw new IllegalArgumentException("无法解析 MySQL JDBC URL: " + cfg.getJdbcUrl());
        }
        String host = m.group(1);
        int port = m.group(2) != null ? Integer.parseInt(m.group(2)) : 3306;
        String defaultDb = m.group(3) != null ? m.group(3) : targetSchema;
        String effectiveSchema = (targetSchema == null || targetSchema.isBlank()) ? defaultDb : targetSchema;

        BinlogEventDecoder decoder = new BinlogEventDecoder(
                effectiveSchema, targetTable, pkCol, columnNames, startPos.file(), startPos.position());

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), Math.min(socketTimeoutMs, 10_000));
            socket.setSoTimeout(socketTimeoutMs);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            authenticate(in, out, cfg.getUsername() == null ? "" : cfg.getUsername(),
                    cfg.getPassword() == null ? "" : cfg.getPassword(), effectiveSchema);

            // 尝试协商禁用校验和（若服务端不支持则解码器仍会根据 FORMAT_DESCRIPTION 自动剥离 CRC32）
            tryQueryIgnoreError(in, out, "SET @master_binlog_checksum = 'NONE'");
            tryQueryIgnoreError(in, out, "SET @source_binlog_checksum = 'NONE'");

            registerSlave(in, out, (int) serverId, host, port);
            sendBinlogDump(out, startPos.file(), startPos.position(), (int) serverId, BINLOG_DUMP_NON_BLOCK);

            List<CdcEvent> captured = new ArrayList<>();
            while (captured.size() < maxEvents || decoder.isAwaitingRowsForTableMap()) {
                byte[] packet = readPacket(in);
                if (packet == null || packet.length == 0) {
                    break;
                }
                int marker = packet[0] & 0xFF;
                if (marker == 0xFE && packet.length < 9) {
                    // EOF Packet: 已到达当前 Binlog 末尾
                    break;
                }
                if (marker == 0xFF) {
                    String errMsg = parseErrorPacket(packet);
                    throw new IOException("MySQL Binlog Dump 服务端返回错误: " + errMsg);
                }
                if (marker == 0x00 && packet.length > 1) {
                    byte[] eventBytes = Arrays.copyOfRange(packet, 1, packet.length);
                    List<CdcEvent> decoded = decoder.decodeEventFrame(eventBytes);
                    if (!decoded.isEmpty()) {
                        captured.addAll(decoded);
                    }
                }
            }
            return new BinlogPollResult(captured, decoder.getSafePosition());
        }
    }

    // ==================== MySQL Protocol v10 Handshake & Commands ====================

    private void authenticate(InputStream in, OutputStream out, String user, String password, String database) throws IOException {
        byte[] greeting = readPacket(in);
        if (greeting == null || greeting.length < 10) {
            throw new IOException("MySQL 握手包异常");
        }
        int protocolVersion = greeting[0] & 0xFF;
        if (protocolVersion == 0xFF) {
            throw new IOException("MySQL 拒绝连接: " + parseErrorPacket(greeting));
        }
        int idx = 1;
        while (idx < greeting.length && greeting[idx] != 0) idx++; // server version
        idx++; // null terminator
        idx += 4; // connection id

        byte[] authPart1 = Arrays.copyOfRange(greeting, idx, idx + 8);
        idx += 8;
        idx += 1; // filler
        int capLow = (greeting[idx] & 0xFF) | ((greeting[idx + 1] & 0xFF) << 8);
        idx += 2;
        idx += 1; // charset
        idx += 2; // status flags
        int capHigh = (greeting[idx] & 0xFF) | ((greeting[idx + 1] & 0xFF) << 8);
        int serverCaps = capLow | (capHigh << 16);
        idx += 2;
        int authPluginDataLen = greeting[idx] & 0xFF;
        idx += 1;
        idx += 10; // reserved

        byte[] scramble;
        if ((serverCaps & 0x00008000) != 0 && idx < greeting.length) { // CLIENT_SECURE_CONNECTION
            int part2Len = Math.max(13, authPluginDataLen - 8);
            int actualPart2 = Math.min(part2Len, greeting.length - idx);
            byte[] authPart2 = Arrays.copyOfRange(greeting, idx, idx + actualPart2);
            // trim trailing null if present
            int cleanLen = (actualPart2 > 0 && authPart2[actualPart2 - 1] == 0) ? actualPart2 - 1 : actualPart2;
            scramble = new byte[8 + cleanLen];
            System.arraycopy(authPart1, 0, scramble, 0, 8);
            System.arraycopy(authPart2, 0, scramble, 8, cleanLen);
            idx += actualPart2;
        } else {
            scramble = authPart1;
        }

        String authPlugin = "mysql_native_password";
        if ((serverCaps & 0x00080000) != 0 && idx < greeting.length) { // CLIENT_PLUGIN_AUTH
            int end = idx;
            while (end < greeting.length && greeting[end] != 0) end++;
            if (end > idx) {
                authPlugin = new String(greeting, idx, end - idx, StandardCharsets.UTF_8);
            }
        }

        boolean useSha2 = "caching_sha2_password".equalsIgnoreCase(authPlugin);
        byte[] authResponse = password.isEmpty()
                ? new byte[0]
                : (useSha2 ? scrambleSha256(password, scramble) : scrambleSha1(password, scramble));

        int clientFlags = 0x00000001 // CLIENT_LONG_PASSWORD
                | 0x00000200 // CLIENT_PROTOCOL_41
                | 0x00008000 // CLIENT_SECURE_CONNECTION
                | 0x00080000; // CLIENT_PLUGIN_AUTH
        if (database != null && !database.isBlank()) {
            clientFlags |= 0x00000008; // CLIENT_CONNECT_WITH_DB
        }

        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        writeInt32LE(buf, clientFlags);
        writeInt32LE(buf, 16 * 1024 * 1024); // max packet size
        buf.write(45); // utf8mb4_general_ci
        buf.write(new byte[23]); // filler
        buf.write(user.getBytes(StandardCharsets.UTF_8));
        buf.write(0);
        buf.write(authResponse.length);
        buf.write(authResponse);
        if (database != null && !database.isBlank()) {
            buf.write(database.getBytes(StandardCharsets.UTF_8));
            buf.write(0);
        }
        buf.write(authPlugin.getBytes(StandardCharsets.UTF_8));
        buf.write(0);

        writePacket(out, buf.toByteArray(), 1);
        byte[] resp = readPacket(in);
        if (resp == null || resp.length == 0) {
            throw new IOException("MySQL 认证无响应");
        }
        int marker = resp[0] & 0xFF;
        if (marker == 0xFF) {
            throw new IOException("MySQL 认证失败: " + parseErrorPacket(resp));
        }
        if (marker == 0x01 && resp.length >= 2) {
            // caching_sha2_password fast auth (0x03) -> next packet is OK
            if (resp[1] == 0x03) {
                byte[] ok = readPacket(in);
                if (ok == null || (ok[0] & 0xFF) == 0xFF) {
                    throw new IOException("MySQL caching_sha2_password 认证失败: " + (ok == null ? "EOF" : parseErrorPacket(ok)));
                }
            } else if (resp[1] == 0x04) {
                throw new IOException("MySQL caching_sha2_password 需要 TLS 或 RSA 公钥交换（建议为 CDC 账号使用 mysql_native_password 或已缓存认证）");
            }
        } else if (marker == 0xFE) {
            // AuthSwitchRequest
            int p = 1;
            while (p < resp.length && resp[p] != 0) p++;
            String switchPlugin = new String(resp, 1, p - 1, StandardCharsets.UTF_8);
            byte[] switchSeed = Arrays.copyOfRange(resp, p + 1, resp.length);
            if (switchSeed.length > 0 && switchSeed[switchSeed.length - 1] == 0) {
                switchSeed = Arrays.copyOf(switchSeed, switchSeed.length - 1);
            }
            byte[] switchResp = "caching_sha2_password".equalsIgnoreCase(switchPlugin)
                    ? scrambleSha256(password, switchSeed)
                    : scrambleSha1(password, switchSeed);
            writePacket(out, switchResp, 3);
            byte[] finalOk = readPacket(in);
            if (finalOk == null || (finalOk[0] & 0xFF) == 0xFF) {
                throw new IOException("MySQL AuthSwitch 认证失败: " + (finalOk == null ? "EOF" : parseErrorPacket(finalOk)));
            }
        }
    }

    private void tryQueryIgnoreError(InputStream in, OutputStream out, String sql) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        buf.write(COM_QUERY);
        buf.write(sql.getBytes(StandardCharsets.UTF_8));
        writePacket(out, buf.toByteArray(), 0);
        readPacket(in); // ignore OK or ERR
    }

    private void registerSlave(InputStream in, OutputStream out, int serverId, String host, int port) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        buf.write(COM_REGISTER_SLAVE);
        writeInt32LE(buf, serverId);
        byte[] hostBytes = host.getBytes(StandardCharsets.UTF_8);
        buf.write(hostBytes.length);
        buf.write(hostBytes);
        buf.write(0); // user len
        buf.write(0); // password len
        writeInt16LE(buf, port);
        writeInt32LE(buf, 0); // replication rank
        writeInt32LE(buf, 0); // master id
        writePacket(out, buf.toByteArray(), 0);
        byte[] resp = readPacket(in);
        if (resp != null && resp.length > 0 && (resp[0] & 0xFF) == 0xFF) {
            log.warn("COM_REGISTER_SLAVE warning: {}", parseErrorPacket(resp));
        }
    }

    private void sendBinlogDump(OutputStream out, String binlogFile, long position, int serverId, int flags) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        buf.write(COM_BINLOG_DUMP);
        writeInt32LE(buf, (int) position);
        writeInt16LE(buf, flags);
        writeInt32LE(buf, serverId);
        if (binlogFile != null && !binlogFile.isBlank()) {
            buf.write(binlogFile.getBytes(StandardCharsets.UTF_8));
        }
        writePacket(out, buf.toByteArray(), 0);
    }

    private static byte[] readPacket(InputStream in) throws IOException {
        byte[] header = new byte[4];
        if (!readFully(in, header, 0, 4)) {
            return null;
        }
        int len = (header[0] & 0xFF) | ((header[1] & 0xFF) << 8) | ((header[2] & 0xFF) << 16);
        byte[] payload = new byte[len];
        if (!readFully(in, payload, 0, len)) {
            throw new EOFException("MySQL 数据包读取提前结束");
        }
        return payload;
    }

    private static void writePacket(OutputStream out, byte[] payload, int seqId) throws IOException {
        int len = payload.length;
        byte[] header = new byte[]{
                (byte) (len & 0xFF),
                (byte) ((len >> 8) & 0xFF),
                (byte) ((len >> 16) & 0xFF),
                (byte) (seqId & 0xFF)
        };
        out.write(header);
        out.write(payload);
        out.flush();
    }

    static boolean readFully(InputStream in, byte[] dst, int off, int len) throws IOException {
        int read = 0;
        while (read < len) {
            int n = in.read(dst, off + read, len - read);
            if (n < 0) {
                if (read == 0) {
                    return false; // 包边界干净 EOF
                }
                throw new EOFException("MySQL 数据包读取中断（已读 " + read + "/" + len + " 字节）");
            }
            read += n;
        }
        return true;
    }

    private static String parseErrorPacket(byte[] packet) {
        if (packet.length < 3) return "Unknown MySQL error";
        int errCode = (packet[1] & 0xFF) | ((packet[2] & 0xFF) << 8);
        int msgStart = (packet.length > 9 && packet[3] == '#') ? 9 : 3;
        return "[" + errCode + "] " + new String(packet, msgStart, packet.length - msgStart, StandardCharsets.UTF_8);
    }

    private static byte[] scrambleSha1(String password, byte[] salt) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] stage1 = md.digest(password.getBytes(StandardCharsets.UTF_8));
            md.reset();
            byte[] stage2 = md.digest(stage1);
            md.reset();
            md.update(salt, 0, Math.min(20, salt.length));
            md.update(stage2);
            byte[] result = md.digest();
            for (int i = 0; i < result.length; i++) {
                result[i] ^= stage1[i];
            }
            return result;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] scrambleSha256(String password, byte[] salt) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] stage1 = md.digest(password.getBytes(StandardCharsets.UTF_8));
            md.reset();
            byte[] stage2 = md.digest(stage1);
            md.reset();
            md.update(stage2);
            md.update(salt, 0, Math.min(20, salt.length));
            byte[] result = md.digest();
            for (int i = 0; i < result.length; i++) {
                result[i] ^= stage1[i];
            }
            return result;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void writeInt16LE(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
    }

    private static void writeInt32LE(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
        out.write((v >> 16) & 0xFF);
        out.write((v >> 24) & 0xFF);
    }

    // ==================== Pure-Java Binlog v4 Binary Event Decoder ====================

    /**
     * 有状态 MySQL Binlog v4 二进制事件解码器（可直接用于离线单元测试，无需真实 MySQL 进程）。
     */
    public static class BinlogEventDecoder {
        private final String targetSchema;
        private final String targetTable;
        private final String pkCol;
        private final List<String> columnNames;
        private final Map<Long, TableMapMeta> tableMapCache = new HashMap<>();

        private String currentFile;
        private long currentPos;
        private String safeFile;
        private long safePos;
        private boolean awaitingRowsForTableMap = false;
        private int checksumLength = 0; // 0 = NONE, 4 = CRC32

        public BinlogEventDecoder(String targetSchema,
                                  String targetTable,
                                  String pkCol,
                                  List<String> columnNames,
                                  String initialFile,
                                  long initialPos) {
            this.targetSchema = targetSchema == null ? "" : targetSchema;
            this.targetTable = targetTable == null ? "" : targetTable;
            this.pkCol = pkCol == null ? "id" : pkCol.toLowerCase();
            this.columnNames = columnNames == null ? List.of() : columnNames;
            this.currentFile = initialFile == null ? "" : initialFile;
            this.currentPos = Math.max(4L, initialPos);
            this.safeFile = this.currentFile;
            this.safePos = this.currentPos;
        }

        public BinlogPosition getCurrentPosition() {
            return new BinlogPosition(currentFile, currentPos);
        }

        /**
         * 返回安全可持久化的位点：若刚解码 TABLE_MAP_EVENT 但尚未读到后续 ROWS_EVENT，不越过 TABLE_MAP 推进，防止下次重连丢失表映射。
         */
        public BinlogPosition getSafePosition() {
            return new BinlogPosition(safeFile, safePos);
        }

        public boolean isAwaitingRowsForTableMap() {
            return awaitingRowsForTableMap;
        }

        public void setChecksumLength(int checksumLength) {
            this.checksumLength = checksumLength;
        }

        /**
         * 解码单个 MySQL Binlog v4 事件帧（包含 19 字节 Event Header + Body + 可选 4 字节 CRC32）。
         */
        public List<CdcEvent> decodeEventFrame(byte[] frame) {
            if (frame == null || frame.length < 19) {
                return List.of();
            }
            ByteBuffer bb = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
            long timestamp = Integer.toUnsignedLong(bb.getInt());
            int eventType = bb.get() & 0xFF;
            bb.getInt(); // serverId
            int eventSize = bb.getInt();
            long nextPos = Integer.toUnsignedLong(bb.getInt());
            bb.getShort(); // flags

            if (nextPos > 0) {
                this.currentPos = nextPos;
            }

            int bodyLen = Math.min(frame.length, eventSize > 0 ? eventSize : frame.length) - 19;
            if (eventType == FORMAT_DESCRIPTION_EVENT) {
                // FORMAT_DESCRIPTION_EVENT 末尾 5 字节通常为 1B checksumAlg + 4B CRC32（当 alg == 1）
                if (frame.length >= 24) {
                    int algOffset = frame.length - 5;
                    int alg = frame[algOffset] & 0xFF;
                    if (alg == 1) {
                        this.checksumLength = 4;
                    } else if (alg == 0) {
                        this.checksumLength = 0;
                    }
                }
                return List.of();
            }

            int effectiveEnd = 19 + Math.max(0, bodyLen - checksumLength);
            ByteBuffer body = ByteBuffer.wrap(frame, 19, Math.max(0, effectiveEnd - 19)).order(ByteOrder.LITTLE_ENDIAN);

            return switch (eventType) {
                case ROTATE_EVENT -> {
                    decodeRotate(body);
                    this.awaitingRowsForTableMap = false;
                    this.safeFile = this.currentFile;
                    this.safePos = this.currentPos;
                    yield List.of();
                }
                case TABLE_MAP_EVENT -> {
                    decodeTableMap(body);
                    this.awaitingRowsForTableMap = true;
                    yield List.of();
                }
                case WRITE_ROWS_EVENT_V1, WRITE_ROWS_EVENT_V2 -> {
                    List<CdcEvent> evs = decodeRowsEvent(body, "INSERT", eventType == WRITE_ROWS_EVENT_V2, timestamp);
                    this.awaitingRowsForTableMap = false;
                    this.safeFile = this.currentFile;
                    this.safePos = this.currentPos;
                    yield evs;
                }
                case UPDATE_ROWS_EVENT_V1, UPDATE_ROWS_EVENT_V2 -> {
                    List<CdcEvent> evs = decodeRowsEvent(body, "UPDATE", eventType == UPDATE_ROWS_EVENT_V2, timestamp);
                    this.awaitingRowsForTableMap = false;
                    this.safeFile = this.currentFile;
                    this.safePos = this.currentPos;
                    yield evs;
                }
                case DELETE_ROWS_EVENT_V1, DELETE_ROWS_EVENT_V2 -> {
                    List<CdcEvent> evs = decodeRowsEvent(body, "DELETE", eventType == DELETE_ROWS_EVENT_V2, timestamp);
                    this.awaitingRowsForTableMap = false;
                    this.safeFile = this.currentFile;
                    this.safePos = this.currentPos;
                    yield evs;
                }
                case XID_EVENT -> {
                    this.awaitingRowsForTableMap = false;
                    this.safeFile = this.currentFile;
                    this.safePos = this.currentPos;
                    yield List.of();
                }
                default -> {
                    if (!this.awaitingRowsForTableMap) {
                        this.safeFile = this.currentFile;
                        this.safePos = this.currentPos;
                    }
                    yield List.of();
                }
            };
        }

        private void decodeRotate(ByteBuffer body) {
            if (body.remaining() < 8) return;
            long pos = body.getLong();
            byte[] nameBytes = new byte[body.remaining()];
            body.get(nameBytes);
            String nextFile = new String(nameBytes, StandardCharsets.UTF_8).trim();
            if (!nextFile.isBlank()) {
                this.currentFile = nextFile;
                this.currentPos = pos;
            }
        }

        private void decodeTableMap(ByteBuffer body) {
            if (body.remaining() < 8) return;
            long tableId = readUInt48LE(body);
            body.getShort(); // flags
            int schemaLen = body.get() & 0xFF;
            byte[] schemaBytes = new byte[schemaLen];
            body.get(schemaBytes);
            body.get(); // null terminator
            String schema = new String(schemaBytes, StandardCharsets.UTF_8);

            int tableLen = body.get() & 0xFF;
            byte[] tableBytes = new byte[tableLen];
            body.get(tableBytes);
            body.get(); // null terminator
            String table = new String(tableBytes, StandardCharsets.UTF_8);

            int colCount = (int) readLenEncInt(body);
            int[] colTypes = new int[colCount];
            for (int i = 0; i < colCount; i++) {
                colTypes[i] = body.get() & 0xFF;
            }
            int[] colMeta = new int[colCount];
            if (body.hasRemaining()) {
                int metaLen = (int) readLenEncInt(body);
                int metaEnd = Math.min(body.limit(), body.position() + metaLen);
                for (int i = 0; i < colCount && body.position() < metaEnd; i++) {
                    colMeta[i] = readColumnMeta(body, colTypes[i]);
                }
            }
            tableMapCache.put(tableId, new TableMapMeta(tableId, schema, table, colTypes, colMeta));
        }

        private List<CdcEvent> decodeRowsEvent(ByteBuffer body, String opType, boolean isV2, long tsSec) {
            if (body.remaining() < 8) return List.of();
            long tableId = readUInt48LE(body);
            body.getShort(); // flags
            if (isV2 && body.remaining() >= 2) {
                int extraLen = Short.toUnsignedInt(body.getShort());
                if (extraLen > 2 && body.remaining() >= extraLen - 2) {
                    body.position(body.position() + (extraLen - 2));
                }
            }

            TableMapMeta meta = tableMapCache.get(tableId);
            if (meta == null) {
                return List.of();
            }
            if (!matchesTarget(meta.schema(), meta.table())) {
                return List.of();
            }

            int colCount = (int) readLenEncInt(body);
            BitSet presentCols1 = readBitSet(body, colCount);
            BitSet presentCols2 = "UPDATE".equals(opType) ? readBitSet(body, colCount) : null;

            List<CdcEvent> out = new ArrayList<>();
            String offsetStr = getCurrentPosition().format();
            String tsIso = tsSec > 0 ? LocalDateTime.ofInstant(Instant.ofEpochSecond(tsSec), ZoneOffset.UTC).toString()
                    : LocalDateTime.now().toString();

            while (body.hasRemaining()) {
                Map<String, Object> beforeOrMain = readRow(body, meta, presentCols1);
                Map<String, Object> targetRow = beforeOrMain;
                if ("UPDATE".equals(opType) && presentCols2 != null && body.hasRemaining()) {
                    targetRow = readRow(body, meta, presentCols2);
                }
                targetRow.put("_cdc_scn", offsetStr);
                targetRow.put("_cdc_op", opType);
                targetRow.put("_cdc_ts", tsIso);
                String pkVal = String.valueOf(targetRow.getOrDefault(pkCol, ""));
                out.add(new CdcEvent(opType, offsetStr, pkVal, targetRow));
            }
            return out;
        }

        private Map<String, Object> readRow(ByteBuffer body, TableMapMeta meta, BitSet presentCols) {
            int presentCount = presentCols.cardinality();
            BitSet nullBitmap = readBitSet(body, presentCount);
            Map<String, Object> row = new LinkedHashMap<>();
            int nullIdx = 0;
            for (int i = 0; i < meta.columnTypes().length; i++) {
                if (!presentCols.get(i)) {
                    continue;
                }
                String colName = i < columnNames.size() ? columnNames.get(i) : ("col_" + (i + 1));
                boolean isNull = nullBitmap.get(nullIdx++);
                if (isNull) {
                    row.put(colName, null);
                } else {
                    row.put(colName, readCellValue(body, meta.columnTypes()[i], meta.columnMeta()[i]));
                }
            }
            return row;
        }

        private Object readCellValue(ByteBuffer body, int colType, int meta) {
            return switch (colType) {
                case MYSQL_TYPE_TINY -> (long) body.get();
                case MYSQL_TYPE_SHORT -> (long) body.getShort();
                case MYSQL_TYPE_INT24 -> {
                    int b0 = body.get() & 0xFF;
                    int b1 = body.get() & 0xFF;
                    int b2 = body.get();
                    yield (long) (b0 | (b1 << 8) | (b2 << 16));
                }
                case MYSQL_TYPE_LONG -> (long) body.getInt();
                case MYSQL_TYPE_LONGLONG -> body.getLong();
                case MYSQL_TYPE_FLOAT -> (double) body.getFloat();
                case MYSQL_TYPE_DOUBLE -> body.getDouble();
                case MYSQL_TYPE_YEAR -> (long) (1900 + (body.get() & 0xFF));
                case MYSQL_TYPE_DATE -> {
                    int v = (body.get() & 0xFF) | ((body.get() & 0xFF) << 8) | ((body.get() & 0xFF) << 16);
                    int day = v & 0x1F;
                    int month = (v >> 5) & 0x0F;
                    int year = v >> 9;
                    yield year > 0 && month > 0 && day > 0 ? LocalDate.of(year, month, day).toString() : "0000-00-00";
                }
                case MYSQL_TYPE_TIMESTAMP -> {
                    long sec = Integer.toUnsignedLong(body.getInt());
                    yield LocalDateTime.ofInstant(Instant.ofEpochSecond(sec), ZoneOffset.UTC).toString();
                }
                case MYSQL_TYPE_TIMESTAMP2 -> {
                    long sec = readUInt32BE(body);
                    int fspBytes = (meta + 1) / 2;
                    if (fspBytes > 0 && body.remaining() >= fspBytes) {
                        body.position(body.position() + fspBytes);
                    }
                    yield LocalDateTime.ofInstant(Instant.ofEpochSecond(sec), ZoneOffset.UTC).toString();
                }
                case MYSQL_TYPE_DATETIME -> {
                    long v = body.getLong();
                    long d = v / 1_000_000L;
                    long t = v % 1_000_000L;
                    yield String.format("%04d-%02d-%02dT%02d:%02d:%02d",
                            d / 10000, (d % 10000) / 100, d % 100, t / 10000, (t % 10000) / 100, t % 100);
                }
                case MYSQL_TYPE_DATETIME2 -> {
                    long raw = readUInt40BE(body) - 0x8000000000L;
                    int fspBytes = (meta + 1) / 2;
                    if (fspBytes > 0 && body.remaining() >= fspBytes) {
                        body.position(body.position() + fspBytes);
                    }
                    long ym = (raw >> 22) & 0x1FFFF;
                    int year = (int) (ym / 13);
                    int month = (int) (ym % 13);
                    int day = (int) ((raw >> 17) & 0x1F);
                    int hour = (int) ((raw >> 12) & 0x1F);
                    int min = (int) ((raw >> 6) & 0x3F);
                    int sec = (int) (raw & 0x3F);
                    yield String.format("%04d-%02d-%02dT%02d:%02d:%02d", year, month, day, hour, min, sec);
                }
                case MYSQL_TYPE_VARCHAR, MYSQL_TYPE_VAR_STRING -> {
                    int len = meta < 256 ? (body.get() & 0xFF) : Short.toUnsignedInt(body.getShort());
                    byte[] bytes = new byte[Math.min(len, body.remaining())];
                    body.get(bytes);
                    yield new String(bytes, StandardCharsets.UTF_8);
                }
                case MYSQL_TYPE_STRING -> {
                    int maxLen = meta & 0xFF;
                    int len = maxLen < 256 ? (body.get() & 0xFF) : Short.toUnsignedInt(body.getShort());
                    byte[] bytes = new byte[Math.min(len, body.remaining())];
                    body.get(bytes);
                    yield new String(bytes, StandardCharsets.UTF_8);
                }
                case MYSQL_TYPE_TINY_BLOB, MYSQL_TYPE_MEDIUM_BLOB, MYSQL_TYPE_LONG_BLOB, MYSQL_TYPE_BLOB -> {
                    int lenSize = Math.max(1, Math.min(4, meta));
                    int len = 0;
                    for (int b = 0; b < lenSize; b++) {
                        len |= (body.get() & 0xFF) << (8 * b);
                    }
                    byte[] bytes = new byte[Math.min(len, body.remaining())];
                    body.get(bytes);
                    yield new String(bytes, StandardCharsets.UTF_8);
                }
                case MYSQL_TYPE_NEWDECIMAL -> decodeNewDecimal(body, (meta >> 8) & 0xFF, meta & 0xFF);
                default -> {
                    int len = body.hasRemaining() ? (body.get() & 0xFF) : 0;
                    byte[] bytes = new byte[Math.min(len, body.remaining())];
                    body.get(bytes);
                    yield new String(bytes, StandardCharsets.UTF_8);
                }
            };
        }

        private static BigDecimal decodeNewDecimal(ByteBuffer body, int precision, int scale) {
            int intDigits = precision - scale;
            int intFullWords = intDigits / 9;
            int intLeftover = intDigits - intFullWords * 9;
            int fracFullWords = scale / 9;
            int fracLeftover = scale - fracFullWords * 9;
            int[] compressedBytes = {0, 1, 1, 2, 2, 3, 3, 4, 4, 4};
            int totalBytes = intFullWords * 4 + compressedBytes[intLeftover] + fracFullWords * 4 + compressedBytes[fracLeftover];
            if (totalBytes <= 0 || body.remaining() < totalBytes) {
                return BigDecimal.ZERO;
            }
            byte[] raw = new byte[totalBytes];
            body.get(raw);
            boolean positive = (raw[0] & 0x80) != 0;
            raw[0] ^= (byte) 0x80;
            if (!positive) {
                for (int i = 0; i < raw.length; i++) {
                    raw[i] = (byte) ~raw[i];
                }
            }
            StringBuilder sb = new StringBuilder();
            if (!positive) sb.append('-');
            int pos = 0;
            if (intLeftover > 0) {
                int len = compressedBytes[intLeftover];
                sb.append(readBigEndianInt(raw, pos, len));
                pos += len;
            }
            for (int i = 0; i < intFullWords; i++) {
                int v = readBigEndianInt(raw, pos, 4);
                sb.append(sb.length() == (positive ? 0 : 1) ? String.valueOf(v) : String.format("%09d", v));
                pos += 4;
            }
            if (sb.length() == 0 || (sb.length() == 1 && sb.charAt(0) == '-')) {
                sb.append('0');
            }
            if (scale > 0) {
                sb.append('.');
                for (int i = 0; i < fracFullWords; i++) {
                    sb.append(String.format("%09d", readBigEndianInt(raw, pos, 4)));
                    pos += 4;
                }
                if (fracLeftover > 0) {
                    int len = compressedBytes[fracLeftover];
                    sb.append(String.format("%0" + fracLeftover + "d", readBigEndianInt(raw, pos, len)));
                }
            }
            return new BigDecimal(sb.toString());
        }

        private static int readBigEndianInt(byte[] b, int off, int len) {
            int v = 0;
            for (int i = 0; i < len; i++) {
                v = (v << 8) | (b[off + i] & 0xFF);
            }
            return v;
        }

        private static int readColumnMeta(ByteBuffer body, int colType) {
            return switch (colType) {
                case MYSQL_TYPE_FLOAT, MYSQL_TYPE_DOUBLE,
                     MYSQL_TYPE_TINY_BLOB, MYSQL_TYPE_MEDIUM_BLOB, MYSQL_TYPE_LONG_BLOB, MYSQL_TYPE_BLOB,
                     MYSQL_TYPE_TIMESTAMP2, MYSQL_TYPE_DATETIME2 -> body.get() & 0xFF;
                case MYSQL_TYPE_VARCHAR, MYSQL_TYPE_VAR_STRING -> Short.toUnsignedInt(body.getShort());
                case MYSQL_TYPE_NEWDECIMAL, MYSQL_TYPE_STRING -> {
                    int b0 = body.get() & 0xFF;
                    int b1 = body.get() & 0xFF;
                    yield (b0 << 8) | b1;
                }
                default -> 0;
            };
        }

        private boolean matchesTarget(String schema, String table) {
            boolean tableOk = targetTable.isBlank() || targetTable.equalsIgnoreCase(table);
            boolean schemaOk = targetSchema.isBlank() || targetSchema.equalsIgnoreCase(schema);
            return tableOk && schemaOk;
        }

        private static long readUInt48LE(ByteBuffer b) {
            long v = 0;
            for (int i = 0; i < 6; i++) {
                v |= ((long) (b.get() & 0xFF)) << (8 * i);
            }
            return v;
        }

        private static long readUInt32BE(ByteBuffer b) {
            return ((long) (b.get() & 0xFF) << 24)
                    | ((long) (b.get() & 0xFF) << 16)
                    | ((long) (b.get() & 0xFF) << 8)
                    | (b.get() & 0xFF);
        }

        private static long readUInt40BE(ByteBuffer b) {
            return ((long) (b.get() & 0xFF) << 32)
                    | ((long) (b.get() & 0xFF) << 24)
                    | ((long) (b.get() & 0xFF) << 16)
                    | ((long) (b.get() & 0xFF) << 8)
                    | (b.get() & 0xFF);
        }

        private static long readLenEncInt(ByteBuffer b) {
            int first = b.get() & 0xFF;
            if (first < 0xFB) return first;
            if (first == 0xFC) return Short.toUnsignedInt(b.getShort());
            if (first == 0xFD) return (b.get() & 0xFF) | ((b.get() & 0xFF) << 8) | ((b.get() & 0xFF) << 16);
            if (first == 0xFE) return b.getLong();
            return 0;
        }

        private static BitSet readBitSet(ByteBuffer b, int bitCount) {
            int byteCount = (bitCount + 7) / 8;
            byte[] bytes = new byte[byteCount];
            b.get(bytes);
            return BitSet.valueOf(bytes);
        }
    }
}
