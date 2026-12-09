package com.minidmp.cdc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.cdc.CdcEngineService.CdcEvent;
import com.minidmp.cdc.CdcEngineService.LogCaptureAdapter;
import com.minidmp.cdc.CdcEngineService.LogPollBatch;
import com.minidmp.cdc.MySqlBinlogProtocolClient.BinlogEventDecoder;
import com.minidmp.cdc.MySqlBinlogProtocolClient.BinlogPosition;
import com.minidmp.cdc.PgLogicalReplicationClient.PgOutputDecoder;
import com.minidmp.cdc.PgLogicalReplicationClient.TestDecodingParser;
import com.minidmp.config.DuckDbConfig;
import com.minidmp.datasource.DatasourceService;
import com.minidmp.datasource.model.DatasourceConfig;
import com.minidmp.env.EnvironmentContext;
import com.minidmp.env.EnvironmentService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 真日志 CDC（MySQL Binlog v4 / PostgreSQL Logical Replication）与首次全量快照+增量衔接离线单测：
 * 1. MySQL Binlog v4 二进制事件帧解码（ROTATE / TABLE_MAP / WRITE_ROWS_V2 / UPDATE_ROWS_V2 / DELETE_ROWS_V2）
 * 2. PostgreSQL pgoutput 二进制协议与 test_decoding 文本协议解码
 * 3. MySQL 首次全量快照（REPEATABLE READ + 锚定 file:pos）→ 重叠窗口增量 Binlog 幂等衔接 → DuckDB 镜像一致性校验
 * 4. PostgreSQL 首次全量快照（LSN 锚定）→ pgoutput 二进制增量衔接 + 复制槽/Publication 自动生成校验
 */
class CdcLogEngineTest {

    @Test
    void testMySqlBinlogV4BinaryEventDecoder() {
        List<String> cols = List.of("id", "status", "amount");
        BinlogEventDecoder decoder = new BinlogEventDecoder("trade_db", "orders", "id", cols, "mysql-bin.000001", 4L);

        // 1. ROTATE_EVENT -> mysql-bin.000002:120
        assertTrue(decoder.decodeEventFrame(buildRotateFrame("mysql-bin.000002", 120L, 120L)).isEmpty());
        assertEquals(new BinlogPosition("mysql-bin.000002", 120L), decoder.getCurrentPosition());

        // 2. TABLE_MAP_EVENT (tableId=42, trade_db.orders, cols=[LONGLONG, VARCHAR(64), DOUBLE])
        assertTrue(decoder.decodeEventFrame(buildTableMapFrame(42L, "trade_db", "orders", 200L)).isEmpty());

        // 3. WRITE_ROWS_EVENT_V2: INSERT (101, 'PAID', 88.5)
        List<CdcEvent> inserts = decoder.decodeEventFrame(buildWriteRowsV2Frame(42L, 101L, "PAID", 88.5, 280L));
        assertEquals(1, inserts.size());
        assertEquals("INSERT", inserts.get(0).opType());
        assertEquals("101", inserts.get(0).pkValue());
        assertEquals("mysql-bin.000002:280", inserts.get(0).offsetPos());
        assertEquals(101L, inserts.get(0).row().get("id"));
        assertEquals("PAID", inserts.get(0).row().get("status"));
        assertEquals(88.5, (Double) inserts.get(0).row().get("amount"), 1e-6);

        // 4. UPDATE_ROWS_EVENT_V2: (101, 'PAID', 88.5) -> (101, 'SHIPPED', 99.0)
        List<CdcEvent> updates = decoder.decodeEventFrame(
                buildUpdateRowsV2Frame(42L, 101L, "PAID", 88.5, 101L, "SHIPPED", 99.0, 360L));
        assertEquals(1, updates.size());
        assertEquals("UPDATE", updates.get(0).opType());
        assertEquals("SHIPPED", updates.get(0).row().get("status"));
        assertEquals(99.0, (Double) updates.get(0).row().get("amount"), 1e-6);
        assertEquals("mysql-bin.000002:360", decoder.getCurrentPosition().format());

        // 5. DELETE_ROWS_EVENT_V2: DELETE (101, 'SHIPPED', 99.0)
        List<CdcEvent> deletes = decoder.decodeEventFrame(buildDeleteRowsV2Frame(42L, 101L, "SHIPPED", 99.0, 420L));
        assertEquals(1, deletes.size());
        assertEquals("DELETE", deletes.get(0).opType());
        assertEquals("101", deletes.get(0).pkValue());
        assertEquals("mysql-bin.000002:420", decoder.getCurrentPosition().format());
    }

    @Test
    void testPgOutputBinaryAndTestDecodingParsers() {
        PgOutputDecoder decoder = new PgOutputDecoder("public", "orders", "id");

        // Relation 'R'
        assertNull(decoder.decode(buildPgRelationFrame(16384, "public", "orders"), "0/16B3748"));

        // Insert 'I'
        CdcEvent ins = decoder.decode(buildPgInsertFrame(16384, "201", "PAID", "125.5", "t"), "0/16B3800");
        assertNotNull(ins);
        assertEquals("INSERT", ins.opType());
        assertEquals("201", ins.pkValue());
        assertEquals(201L, ins.row().get("id"));
        assertEquals("PAID", ins.row().get("status"));
        assertEquals(125.5, (Double) ins.row().get("amount"), 1e-6);
        assertEquals(Boolean.TRUE, ins.row().get("vip"));

        // Update 'U'
        CdcEvent upd = decoder.decode(buildPgUpdateFrame(16384, "201", "COMPLETED", "150.0", "t"), "0/16B3880");
        assertNotNull(upd);
        assertEquals("UPDATE", upd.opType());
        assertEquals("COMPLETED", upd.row().get("status"));
        assertEquals(150.0, (Double) upd.row().get("amount"), 1e-6);

        // Delete 'D'
        CdcEvent del = decoder.decode(buildPgDeleteFrame(16384, "201"), "0/16B3900");
        assertNotNull(del);
        assertEquals("DELETE", del.opType());
        assertEquals("201", del.pkValue());

        // test_decoding text parser
        TestDecodingParser textParser = new TestDecodingParser("public", "orders", "id");
        CdcEvent tIns = textParser.parse(
                "table public.orders: INSERT: id[integer]:301 status[character varying]:'PAID' amount[numeric]:66.8",
                "0/16B3950");
        assertNotNull(tIns);
        assertEquals("INSERT", tIns.opType());
        assertEquals(301L, tIns.row().get("id"));
        assertEquals("PAID", tIns.row().get("status"));
        assertEquals(66.8, (Double) tIns.row().get("amount"), 1e-6);

        CdcEvent tUpd = textParser.parse(
                "table public.orders: UPDATE: old-key: id[integer]:301 new-tuple: id[integer]:301 status[character varying]:'REFUNDED' amount[numeric]:0",
                "0/16B3980");
        assertNotNull(tUpd);
        assertEquals("UPDATE", tUpd.opType());
        assertEquals("REFUNDED", tUpd.row().get("status"));
    }

    @Test
    void testMySqlInitialSnapshotAndIncrementalLogHandoff() throws Exception {
        String uid = UUID.randomUUID().toString().replace("-", "");
        String metaUrl = "jdbc:h2:mem:cdc_meta_" + uid + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        String srcUrl = "jdbc:h2:mem:cdc_src_" + uid + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

        JdbcTemplate metaJdbc = new JdbcTemplate(new DriverManagerDataSource(metaUrl, "sa", ""));
        JdbcTemplate srcJdbc = new JdbcTemplate(new DriverManagerDataSource(srcUrl, "sa", ""));

        // 准备源库初始存量数据（3 行）
        srcJdbc.execute("CREATE SCHEMA IF NOT EXISTS trade_db");
        srcJdbc.execute("CREATE TABLE trade_db.orders (id BIGINT PRIMARY KEY, status VARCHAR(32), amount DOUBLE)");
        srcJdbc.update("INSERT INTO trade_db.orders VALUES (1, 'PAID', 100.0), (2, 'PAID', 200.0), (3, 'PENDING', 50.0)");

        Path tmpDuck = Files.createTempFile("dmp-cdc-mysql-", ".duckdb");
        Files.deleteIfExists(tmpDuck);
        try {
            DuckDbConfig duckConfig = new TestDuckDbConfig(tmpDuck.toAbsolutePath().toString());
            ObjectMapper mapper = new ObjectMapper();
            EnvironmentService envService = new EnvironmentService(metaJdbc, mapper);
            envService.initTablesAndSeed();

            DatasourceConfig srcCfg = new DatasourceConfig();
            srcCfg.setJdbcUrl(srcUrl);
            srcCfg.setUsername("sa");
            srcCfg.setPassword("");
            DatasourceService dsService = new StubDatasourceService(Map.of("ds_mysql_src", srcCfg));

            CdcEngineService cdc = new CdcEngineService(metaJdbc, dsService, duckConfig, envService, mapper);
            cdc.initTablesAndSeed();

            // 注入真实二进制 MySQL Binlog v4 解码流：锚定在 mysql-bin.000001:120，随后重放重叠窗口增量事件
            BinlogEventDecoder binlogDecoder = new BinlogEventDecoder(
                    "trade_db", "orders", "id", List.of("id", "status", "amount"), "mysql-bin.000001", 120L);
            binlogDecoder.decodeEventFrame(buildTableMapFrame(7L, "trade_db", "orders", 140L));

            cdc.setCustomLogAdapter(new LogCaptureAdapter() {
                private boolean delivered = false;

                @Override
                public String anchorPosition(Map<String, Object> stream, Connection snapshotConn) {
                    return "mysql-bin.000001:120";
                }

                @Override
                public LogPollBatch pollIncremental(Map<String, Object> stream, String lastOffset) {
                    assertEquals("mysql-bin.000001:120", lastOffset, "增量拉取必须从快照锚定位点衔接");
                    if (delivered) {
                        return new LogPollBatch(List.of(), lastOffset);
                    }
                    delivered = true;
                    List<CdcEvent> batch = new java.util.ArrayList<>();
                    // 1) 重叠窗口重复 INSERT id=2（验证幂等去重）
                    batch.addAll(binlogDecoder.decodeEventFrame(buildWriteRowsV2Frame(7L, 2L, "PAID", 200.0, 220L)));
                    // 2) UPDATE id=1 -> SHIPPED / 188.5
                    batch.addAll(binlogDecoder.decodeEventFrame(buildUpdateRowsV2Frame(7L, 1L, "PAID", 100.0, 1L, "SHIPPED", 188.5, 310L)));
                    // 3) DELETE id=3
                    batch.addAll(binlogDecoder.decodeEventFrame(buildDeleteRowsV2Frame(7L, 3L, "PENDING", 50.0, 390L)));
                    // 4) 新增 INSERT id=4 -> PAID / 299.0
                    batch.addAll(binlogDecoder.decodeEventFrame(buildWriteRowsV2Frame(7L, 4L, "PAID", 299.0, 480L)));
                    return new LogPollBatch(batch, binlogDecoder.getCurrentPosition().format());
                }
            });

            EnvironmentContext.setEnv("PROD");
            try {
                cdc.saveStream(Map.ofEntries(
                        Map.entry("streamCode", "cdc_mysql_orders"),
                        Map.entry("streamName", "MySQL 订单真 Binlog"),
                        Map.entry("sourceType", "MYSQL_BINLOG"),
                        Map.entry("sourceDsCode", "ds_mysql_src"),
                        Map.entry("sourceSchema", "trade_db"),
                        Map.entry("sourceTable", "orders"),
                        Map.entry("primaryKeyCol", "id"),
                        Map.entry("targetTable", "ods.ods_cdc_mysql_orders"),
                        Map.entry("snapshotMode", "INITIAL")
                ));

                Map<String, Object> res = cdc.pollOnce("cdc_mysql_orders");
                assertEquals(Boolean.TRUE, res.get("snapshotExecuted"));
                assertEquals(3L, res.get("snapshotRows"));
                assertEquals("mysql-bin.000001:120", res.get("snapshotAnchorOffset"));
                assertEquals(4, res.get("capturedCount"));
                assertEquals("mysql-bin.000001:480", res.get("newOffset"));

                // 校验元数据库状态与位点
                Map<String, Object> metaRow = metaJdbc.queryForMap("SELECT * FROM dmp_cdc_stream WHERE stream_code = 'cdc_mysql_orders'");
                assertEquals("COMPLETED", metaRow.get("snapshot_status"));
                assertEquals(3L, ((Number) metaRow.get("snapshot_rows")).longValue());
                assertEquals("mysql-bin.000001:120", metaRow.get("snapshot_anchor_offset"));
                assertEquals("mysql-bin.000001:480", metaRow.get("last_offset"));

                // 校验目标 DuckDB 镜像表最终数据完全一致（零重复、零丢数：1 更新、2 去重保留、3 删除、4 新增 -> 共 3 行）
                try (Connection c = duckConfig.openConnection();
                     Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT id, status, amount FROM ods.ods_cdc_mysql_orders ORDER BY id")) {
                    Map<Long, String> statusMap = new LinkedHashMap<>();
                    Map<Long, Double> amtMap = new LinkedHashMap<>();
                    while (rs.next()) {
                        statusMap.put(rs.getLong(1), rs.getString(2));
                        amtMap.put(rs.getLong(1), rs.getDouble(3));
                    }
                    assertEquals(3, statusMap.size());
                    assertEquals("SHIPPED", statusMap.get(1L));
                    assertEquals(188.5, amtMap.get(1L), 1e-6);
                    assertEquals("PAID", statusMap.get(2L));
                    assertFalse(statusMap.containsKey(3L), "id=3 应已被 DELETE 事件删除");
                    assertEquals("PAID", statusMap.get(4L));
                    assertEquals(299.0, amtMap.get(4L), 1e-6);
                }

                // 验证重置快照接口
                Map<String, Object> reset = cdc.resetSnapshot("cdc_mysql_orders");
                assertEquals("PENDING", reset.get("snapshot_status"));
                assertEquals(0L, ((Number) reset.get("snapshot_rows")).longValue());
            } finally {
                EnvironmentContext.clear();
            }
        } finally {
            Files.deleteIfExists(tmpDuck);
            Files.deleteIfExists(Path.of(tmpDuck + ".wal"));
        }
    }

    @Test
    void testPgLogicalSnapshotAndPgOutputHandoff() throws Exception {
        String uid = UUID.randomUUID().toString().replace("-", "");
        String metaUrl = "jdbc:h2:mem:cdc_pg_meta_" + uid + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        String srcUrl = "jdbc:h2:mem:cdc_pg_src_" + uid + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

        JdbcTemplate metaJdbc = new JdbcTemplate(new DriverManagerDataSource(metaUrl, "sa", ""));
        JdbcTemplate srcJdbc = new JdbcTemplate(new DriverManagerDataSource(srcUrl, "sa", ""));

        srcJdbc.execute("CREATE TABLE orders (id BIGINT PRIMARY KEY, status VARCHAR(32), amount DOUBLE, vip BOOLEAN)");
        srcJdbc.update("INSERT INTO orders VALUES (10, 'PAID', 500.0, TRUE), (20, 'NEW', 80.0, FALSE)");

        Path tmpDuck = Files.createTempFile("dmp-cdc-pg-", ".duckdb");
        Files.deleteIfExists(tmpDuck);
        try {
            DuckDbConfig duckConfig = new TestDuckDbConfig(tmpDuck.toAbsolutePath().toString());
            ObjectMapper mapper = new ObjectMapper();
            EnvironmentService envService = new EnvironmentService(metaJdbc, mapper);
            envService.initTablesAndSeed();

            DatasourceConfig srcCfg = new DatasourceConfig();
            srcCfg.setJdbcUrl(srcUrl);
            srcCfg.setUsername("sa");
            srcCfg.setPassword("");
            DatasourceService dsService = new StubDatasourceService(Map.of("ds_pg_src", srcCfg));

            CdcEngineService cdc = new CdcEngineService(metaJdbc, dsService, duckConfig, envService, mapper);
            cdc.initTablesAndSeed();

            PgOutputDecoder pgDecoder = new PgOutputDecoder("public", "orders", "id");
            pgDecoder.decode(buildPgRelationFrame(9001, "public", "orders"), "0/16B3748");

            cdc.setCustomLogAdapter(new LogCaptureAdapter() {
                @Override
                public String anchorPosition(Map<String, Object> stream, Connection snapshotConn) {
                    return "0/16B3748";
                }

                @Override
                public LogPollBatch pollIncremental(Map<String, Object> stream, String lastOffset) {
                    assertEquals("0/16B3748", lastOffset);
                    List<CdcEvent> evs = List.of(
                            pgDecoder.decode(buildPgUpdateFrame(9001, "20", "PAID", "120.0", "t"), "0/16B3890"),
                            pgDecoder.decode(buildPgInsertFrame(9001, "30", "NEW", "45.0", "f"), "0/16B39A0")
                    );
                    return new LogPollBatch(evs, "0/16B39A0");
                }
            });

            EnvironmentContext.setEnv("PROD");
            try {
                Map<String, Object> saved = cdc.saveStream(Map.ofEntries(
                        Map.entry("streamCode", "cdc_pg_orders"),
                        Map.entry("streamName", "PG 订单逻辑复制"),
                        Map.entry("sourceType", "PG_LOGICAL"),
                        Map.entry("sourceDsCode", "ds_pg_src"),
                        Map.entry("sourceSchema", "public"),
                        Map.entry("sourceTable", "orders"),
                        Map.entry("primaryKeyCol", "id"),
                        Map.entry("targetTable", "ods.ods_cdc_pg_orders"),
                        Map.entry("snapshotMode", "INITIAL"),
                        Map.entry("pluginName", "pgoutput")
                ));
                assertEquals("dmp_cdc_cdc_pg_orders", saved.get("slot_name"));
                assertEquals("dmp_pub_cdc_pg_orders", saved.get("publication_name"));

                Map<String, Object> res = cdc.pollOnce("cdc_pg_orders");
                assertEquals(Boolean.TRUE, res.get("snapshotExecuted"));
                assertEquals(2L, res.get("snapshotRows"));
                assertEquals("0/16B3748", res.get("snapshotAnchorOffset"));
                assertEquals("0/16B39A0", res.get("newOffset"));

                try (Connection c = duckConfig.openConnection();
                     Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*), MAX(CASE WHEN id=20 THEN status END), MAX(CASE WHEN id=30 THEN amount END) FROM ods.ods_cdc_pg_orders")) {
                    assertTrue(rs.next());
                    assertEquals(3, rs.getInt(1));
                    assertEquals("PAID", rs.getString(2));
                    assertEquals(45.0, rs.getDouble(3), 1e-6);
                }
            } finally {
                EnvironmentContext.clear();
            }
        } finally {
            Files.deleteIfExists(tmpDuck);
            Files.deleteIfExists(Path.of(tmpDuck + ".wal"));
        }
    }

    @Test
    void testReadFullyCleanEofVsTruncatedPacket() throws Exception {
        assertFalse(MySqlBinlogProtocolClient.readFully(new ByteArrayInputStream(new byte[0]), new byte[4], 0, 4),
                "干净 0 字节 EOF 应返回 false");
        assertThrows(EOFException.class,
                () -> MySqlBinlogProtocolClient.readFully(new ByteArrayInputStream(new byte[]{1, 2}), new byte[4], 0, 4),
                "半包截断必须抛出 EOFException 防止静默丢包");
    }

    @Test
    void testBinlogSafePositionDoesNotAdvancePastTableMap() {
        BinlogEventDecoder decoder = new BinlogEventDecoder("trade_db", "orders", "id", List.of("id", "status", "amount"), "mysql-bin.000001", 4L);
        decoder.decodeEventFrame(buildRotateFrame("mysql-bin.000002", 120L, 120L));
        assertEquals(new BinlogPosition("mysql-bin.000002", 120L), decoder.getSafePosition());

        // TABLE_MAP_EVENT 之后未收到 ROWS_EVENT，safePosition 必须停留在 TABLE_MAP 之前，避免跨轮丢失元数据
        decoder.decodeEventFrame(buildTableMapFrame(42L, "trade_db", "orders", 200L));
        assertEquals(new BinlogPosition("mysql-bin.000002", 200L), decoder.getCurrentPosition());
        assertEquals(new BinlogPosition("mysql-bin.000002", 120L), decoder.getSafePosition());

        // 收到配套 WRITE_ROWS_EVENT_V2 后 safePosition 推进至 280
        decoder.decodeEventFrame(buildWriteRowsV2Frame(42L, 101L, "PAID", 88.5, 280L));
        assertEquals(new BinlogPosition("mysql-bin.000002", 280L), decoder.getSafePosition());
    }

    @Test
    void testPgOutputTransactionBoundaryTracking() {
        PgOutputDecoder decoder = new PgOutputDecoder("public", "orders", "id");
        assertFalse(decoder.isInTransaction());
        decoder.decode(ByteBuffer.wrap(new byte[]{'B'}), "0/100");
        assertTrue(decoder.isInTransaction());
        decoder.decode(ByteBuffer.wrap(new byte[]{'C'}), "0/200");
        assertFalse(decoder.isInTransaction());
    }

    @Test
    void testSaveStreamRejectsSqlInjectionAndPollOnceGuardsConcurrency() throws Exception {
        String uid = UUID.randomUUID().toString().replace("-", "");
        String metaUrl = "jdbc:h2:mem:cdc_guard_" + uid + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        JdbcTemplate metaJdbc = new JdbcTemplate(new DriverManagerDataSource(metaUrl, "sa", ""));
        Path tmpDuck = Files.createTempFile("dmp-cdc-guard-", ".duckdb");
        Files.deleteIfExists(tmpDuck);
        try {
            DuckDbConfig duckConfig = new TestDuckDbConfig(tmpDuck.toAbsolutePath().toString());
            ObjectMapper mapper = new ObjectMapper();
            EnvironmentService envService = new EnvironmentService(metaJdbc, mapper);
            envService.initTablesAndSeed();
            CdcEngineService cdc = new CdcEngineService(metaJdbc, new StubDatasourceService(Map.of()), duckConfig, envService, mapper);
            cdc.initTablesAndSeed();

            // 1. SQL 注入标识符拦截
            assertThrows(IllegalArgumentException.class, () -> cdc.saveStream(Map.of(
                    "streamCode", "bad_tbl",
                    "streamName", "Bad Table",
                    "sourceTable", "orders; DROP TABLE users",
                    "targetTable", "ods.ok_tbl"
            )));
            assertThrows(IllegalArgumentException.class, () -> cdc.saveStream(Map.of(
                    "streamCode", "bad_pk",
                    "streamName", "Bad PK",
                    "sourceTable", "orders",
                    "primaryKeyCol", "id OR 1=1",
                    "targetTable", "ods.ok_tbl"
            )));
            assertThrows(IllegalArgumentException.class, () -> cdc.saveStream(Map.of(
                    "streamCode", "bad_target",
                    "streamName", "Bad Target",
                    "sourceTable", "orders",
                    "targetTable", "ods.orders; DELETE FROM x"
            )));

            // 2. 并发 pollOnce 防重入锁测试
            cdc.saveStream(Map.ofEntries(
                    Map.entry("streamCode", "cdc_lock_test"),
                    Map.entry("streamName", "并发锁测试"),
                    Map.entry("sourceType", "MYSQL_BINLOG"),
                    Map.entry("sourceTable", "orders"),
                    Map.entry("primaryKeyCol", "id"),
                    Map.entry("targetTable", "ods.ods_lock_test"),
                    Map.entry("snapshotMode", "INCREMENTAL_ONLY")
            ));
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            cdc.setCustomLogAdapter(new LogCaptureAdapter() {
                @Override
                public String anchorPosition(Map<String, Object> stream, Connection snapshotConn) {
                    return "mysql-bin.000001:4";
                }

                @Override
                public LogPollBatch pollIncremental(Map<String, Object> stream, String lastOffset) throws Exception {
                    entered.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    return new LogPollBatch(List.of(), lastOffset);
                }
            });

            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                Future<Map<String, Object>> f1 = pool.submit(() -> {
                    EnvironmentContext.setEnv("PROD");
                    try {
                        return cdc.pollOnce("cdc_lock_test");
                    } finally {
                        EnvironmentContext.clear();
                    }
                });
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                EnvironmentContext.setEnv("PROD");
                try {
                    Map<String, Object> concurrentRes = cdc.pollOnce("cdc_lock_test");
                    assertEquals(Boolean.TRUE, concurrentRes.get("skipped"));
                } finally {
                    EnvironmentContext.clear();
                    release.countDown();
                }
                Map<String, Object> firstRes = f1.get(5, TimeUnit.SECONDS);
                assertNotEquals(Boolean.TRUE, firstRes.get("skipped"));
            } finally {
                pool.shutdownNow();
            }
        } finally {
            Files.deleteIfExists(tmpDuck);
            Files.deleteIfExists(Path.of(tmpDuck + ".wal"));
        }
    }

    // ==================== Test Helpers: Stubs & Binary Frame Builders ====================

    private static class StubDatasourceService extends DatasourceService {
        private final Map<String, DatasourceConfig> configs;

        StubDatasourceService(Map<String, DatasourceConfig> configs) {
            super(null, null, null, null);
            this.configs = configs;
        }

        @Override
        public DatasourceConfig loadDecryptedConfig(String code) {
            return configs.get(code);
        }
    }

    private static class TestDuckDbConfig extends DuckDbConfig {
        private final String url;

        TestDuckDbConfig(String path) {
            this.url = "jdbc:duckdb:" + path;
        }

        @Override
        public String getDefaultJdbcUrl() {
            return url;
        }

        @Override
        public Connection openConnection() throws java.sql.SQLException {
            return DriverManager.getConnection(url);
        }
    }

    private static byte[] wrapBinlogHeader(int eventType, long nextPos, byte[] body) {
        int totalSize = 19 + body.length;
        ByteBuffer bb = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(1700000000); // timestamp
        bb.put((byte) eventType);
        bb.putInt(1); // serverId
        bb.putInt(totalSize);
        bb.putInt((int) nextPos);
        bb.putShort((short) 0); // flags
        bb.put(body);
        return bb.array();
    }

    private static byte[] buildRotateFrame(String nextFile, long pos, long nextPos) {
        byte[] name = nextFile.getBytes(StandardCharsets.UTF_8);
        ByteBuffer body = ByteBuffer.allocate(8 + name.length).order(ByteOrder.LITTLE_ENDIAN);
        body.putLong(pos);
        body.put(name);
        return wrapBinlogHeader(MySqlBinlogProtocolClient.ROTATE_EVENT, nextPos, body.array());
    }

    private static byte[] buildTableMapFrame(long tableId, String schema, String table, long nextPos) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeUInt48LE(out, tableId);
        out.write(0); out.write(0); // flags
        byte[] sBytes = schema.getBytes(StandardCharsets.UTF_8);
        out.write(sBytes.length);
        out.writeBytes(sBytes);
        out.write(0);
        byte[] tBytes = table.getBytes(StandardCharsets.UTF_8);
        out.write(tBytes.length);
        out.writeBytes(tBytes);
        out.write(0);
        out.write(3); // 3 columns: LONGLONG, VARCHAR(64), DOUBLE
        out.write(MySqlBinlogProtocolClient.MYSQL_TYPE_LONGLONG);
        out.write(MySqlBinlogProtocolClient.MYSQL_TYPE_VARCHAR);
        out.write(MySqlBinlogProtocolClient.MYSQL_TYPE_DOUBLE);
        // metadata: VARCHAR -> 2 bytes (64), DOUBLE -> 1 byte (8) => total 3 bytes
        out.write(3);
        out.write(64); out.write(0);
        out.write(8);
        return wrapBinlogHeader(MySqlBinlogProtocolClient.TABLE_MAP_EVENT, nextPos, out.toByteArray());
    }

    private static byte[] buildWriteRowsV2Frame(long tableId, long id, String status, double amount, long nextPos) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeUInt48LE(out, tableId);
        out.write(0); out.write(0); // flags
        out.write(2); out.write(0); // extra_data_length = 2 (empty)
        out.write(3); // col count
        out.write(0x07); // present bitmap (3 cols)
        writeOrderRow(out, id, status, amount);
        return wrapBinlogHeader(MySqlBinlogProtocolClient.WRITE_ROWS_EVENT_V2, nextPos, out.toByteArray());
    }

    private static byte[] buildUpdateRowsV2Frame(long tableId,
                                                 long oldId, String oldStatus, double oldAmt,
                                                 long newId, String newStatus, double newAmt,
                                                 long nextPos) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeUInt48LE(out, tableId);
        out.write(0); out.write(0);
        out.write(2); out.write(0);
        out.write(3);
        out.write(0x07); // before present bitmap
        out.write(0x07); // after present bitmap
        writeOrderRow(out, oldId, oldStatus, oldAmt);
        writeOrderRow(out, newId, newStatus, newAmt);
        return wrapBinlogHeader(MySqlBinlogProtocolClient.UPDATE_ROWS_EVENT_V2, nextPos, out.toByteArray());
    }

    private static byte[] buildDeleteRowsV2Frame(long tableId, long id, String status, double amount, long nextPos) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeUInt48LE(out, tableId);
        out.write(0); out.write(0);
        out.write(2); out.write(0);
        out.write(3);
        out.write(0x07);
        writeOrderRow(out, id, status, amount);
        return wrapBinlogHeader(MySqlBinlogProtocolClient.DELETE_ROWS_EVENT_V2, nextPos, out.toByteArray());
    }

    private static void writeOrderRow(ByteArrayOutputStream out, long id, String status, double amount) {
        out.write(0x00); // null bitmap: none null
        ByteBuffer num = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        num.putLong(id);
        out.writeBytes(num.array());
        byte[] sBytes = status.getBytes(StandardCharsets.UTF_8);
        out.write(sBytes.length); // VARCHAR(64) -> 1-byte length prefix
        out.writeBytes(sBytes);
        ByteBuffer dbl = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        dbl.putDouble(amount);
        out.writeBytes(dbl.array());
    }

    private static void writeUInt48LE(ByteArrayOutputStream out, long v) {
        for (int i = 0; i < 6; i++) {
            out.write((int) ((v >> (8 * i)) & 0xFF));
        }
    }

    private static ByteBuffer buildPgRelationFrame(int relId, String ns, String table) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('R');
        writeInt32BE(out, relId);
        writeCString(out, ns);
        writeCString(out, table);
        out.write('d'); // replica identity default
        writeInt16BE(out, 4); // 4 cols: id(20), status(1043), amount(701), vip(16)
        writePgCol(out, 1, "id", 20);
        writePgCol(out, 0, "status", 1043);
        writePgCol(out, 0, "amount", 701);
        writePgCol(out, 0, "vip", 16);
        return ByteBuffer.wrap(out.toByteArray());
    }

    private static ByteBuffer buildPgInsertFrame(int relId, String id, String status, String amount, String vip) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('I');
        writeInt32BE(out, relId);
        out.write('N');
        writePgTuple(out, id, status, amount, vip);
        return ByteBuffer.wrap(out.toByteArray());
    }

    private static ByteBuffer buildPgUpdateFrame(int relId, String id, String status, String amount, String vip) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('U');
        writeInt32BE(out, relId);
        out.write('N');
        writePgTuple(out, id, status, amount, vip);
        return ByteBuffer.wrap(out.toByteArray());
    }

    private static ByteBuffer buildPgDeleteFrame(int relId, String id) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('D');
        writeInt32BE(out, relId);
        out.write('K');
        writePgTuple(out, id, null, null, null);
        return ByteBuffer.wrap(out.toByteArray());
    }

    private static void writePgCol(ByteArrayOutputStream out, int flags, String name, int oid) {
        out.write(flags);
        writeCString(out, name);
        writeInt32BE(out, oid);
        writeInt32BE(out, -1);
    }

    private static void writePgTuple(ByteArrayOutputStream out, String... vals) {
        writeInt16BE(out, vals.length);
        for (String v : vals) {
            if (v == null) {
                out.write('n');
            } else {
                out.write('t');
                byte[] b = v.getBytes(StandardCharsets.UTF_8);
                writeInt32BE(out, b.length);
                out.writeBytes(b);
            }
        }
    }

    private static void writeCString(ByteArrayOutputStream out, String s) {
        out.writeBytes(s.getBytes(StandardCharsets.UTF_8));
        out.write(0);
    }

    private static void writeInt16BE(ByteArrayOutputStream out, int v) {
        out.write((v >> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeInt32BE(ByteArrayOutputStream out, int v) {
        out.write((v >> 24) & 0xFF);
        out.write((v >> 16) & 0xFF);
        out.write((v >> 8) & 0xFF);
        out.write(v & 0xFF);
    }
}
