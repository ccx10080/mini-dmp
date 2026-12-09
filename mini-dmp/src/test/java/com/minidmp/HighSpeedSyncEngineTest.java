package com.minidmp;

import com.minidmp.datasource.model.DatasourceConfig;
import com.minidmp.sync.HighSpeedSyncEngine;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HighSpeedSyncEngine 专项单元测试：
 * 1. 全量同步影子表原子切换（成功替换 + 失败保底不污染线上表）
 * 2. 原生 UPSERT 方言 SQL 生成与 H2/DuckDB 真库执行验证
 * 3. 脏数据容错通道（逐行隔离落样本 + 超出阈值熔断）
 */
class HighSpeedSyncEngineTest {

    private DatasourceConfig h2Cfg(String url) {
        DatasourceConfig cfg = new DatasourceConfig();
        cfg.setJdbcUrl(url);
        cfg.setUsername("sa");
        cfg.setPassword("");
        return cfg;
    }

    @Test
    void testNativeUpsertSqlDialects() {
        HighSpeedSyncEngine engine = new HighSpeedSyncEngine(null, null);
        List<String> cols = List.of("order_id", "store_id", "pay_amt");

        String mysql = engine.buildNativeUpsertSql("mysql", "ods_orders", cols, "order_id");
        assertNotNull(mysql);
        assertTrue(mysql.contains("ON DUPLICATE KEY UPDATE store_id = VALUES(store_id), pay_amt = VALUES(pay_amt)"));

        String pg = engine.buildNativeUpsertSql("postgresql", "ods.ods_orders", cols, "order_id");
        assertNotNull(pg);
        assertTrue(pg.contains("ON CONFLICT (order_id) DO UPDATE SET store_id = EXCLUDED.store_id, pay_amt = EXCLUDED.pay_amt"));

        String duck = engine.buildNativeUpsertSql("duckdb", "ods.ods_orders", cols, "order_id");
        assertNotNull(duck);
        assertTrue(duck.contains("ON CONFLICT (order_id) DO UPDATE SET"));

        String h2 = engine.buildNativeUpsertSql("h2", "ods.ods_orders", cols, "order_id");
        assertNotNull(h2);
        assertEquals("MERGE INTO ods.ods_orders (order_id, store_id, pay_amt) KEY(order_id) VALUES (?, ?, ?)", h2);

        String oracle = engine.buildNativeUpsertSql("oracle", "ods_orders", cols, "order_id");
        assertNotNull(oracle);
        assertTrue(oracle.contains("MERGE INTO ods_orders t USING"));
        assertTrue(oracle.contains("WHEN MATCHED THEN UPDATE SET t.store_id = s.store_id, t.pay_amt = s.pay_amt"));
    }

    @Test
    void testAtomicShadowSwapSuccessAndRollbackOnFailure() throws Exception {
        String id = UUID.randomUUID().toString().replace("-", "");
        String srcUrl = "jdbc:h2:mem:sync_src_" + id + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        String tgtUrl = "jdbc:h2:mem:sync_tgt_" + id + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

        JdbcTemplate srcJdbc = new JdbcTemplate(new DriverManagerDataSource(srcUrl, "sa", ""));
        JdbcTemplate tgtJdbc = new JdbcTemplate(new DriverManagerDataSource(tgtUrl, "sa", ""));

        srcJdbc.execute("CREATE SCHEMA IF NOT EXISTS ods");
        srcJdbc.execute("CREATE TABLE ods.src_orders (id BIGINT, city VARCHAR(32), amt DOUBLE)");
        srcJdbc.update("INSERT INTO ods.src_orders VALUES (1, 'Shanghai', 100.0), (2, 'Beijing', 200.0)");

        // 预先在目标表写入老版本线上数据
        tgtJdbc.execute("CREATE SCHEMA IF NOT EXISTS ods");
        tgtJdbc.execute("CREATE TABLE ods.tgt_orders (id BIGINT, city VARCHAR(32), amt DOUBLE)");
        tgtJdbc.update("INSERT INTO ods.tgt_orders VALUES (99, 'OLD_PROD', 999.0)");

        HighSpeedSyncEngine engine = new HighSpeedSyncEngine(null, null);
        HighSpeedSyncEngine.SyncOptions swapOpts = new HighSpeedSyncEngine.SyncOptions(
                "src_h2", 0, 0, 0, 0, 0.0, true, "AUTO");

        // 1. 正常全量同步：影子表原子切换后目标表为最新 2 行
        HighSpeedSyncEngine.SyncExecutionResult res = engine.execute(
                "h2", h2Cfg(srcUrl), "SELECT id, city, amt FROM ods.src_orders",
                "h2", h2Cfg(tgtUrl), "ods.tgt_orders",
                "FULL", "", "", "", 100, 1, swapOpts);

        assertTrue(res.atomicSwapped());
        assertEquals(2L, res.writtenRows());
        assertEquals("JDBC_BATCH+ATOMIC_SWAP", res.writeStrategy());
        assertEquals(2, tgtJdbc.queryForObject("SELECT COUNT(*) FROM ods.tgt_orders", Integer.class));
        assertEquals(0, tgtJdbc.queryForObject("SELECT COUNT(*) FROM ods.tgt_orders WHERE city = 'OLD_PROD'", Integer.class));

        // 2. 模拟同步中途报错（脏数据比例熔断）：原目标表 2 行必须完好无损，且无残留影子表
        //    制造一条 NULL 主键走 UPSERT 不走 FULL；对于 FULL，我们让源查询带脏数据比例 0.01 并通过超限熔断验证影子表清理
        //    先通过构造目标表已存在、本次 FULL 写完后触发异常（源端 1/0 除零错误在读取阶段触发）
        srcJdbc.update("INSERT INTO ods.src_orders VALUES (3, 'ErrorRow', 0.0)");
        assertThrows(Exception.class, () -> engine.execute(
                "h2", h2Cfg(srcUrl), "SELECT id, city, 100 / amt AS amt FROM ods.src_orders",
                "h2", h2Cfg(tgtUrl), "ods.tgt_orders",
                "FULL", "", "", "", 100, 1, swapOpts));

        // 线上目标表仍保持上一次成功的 2 行数据
        assertEquals(2, tgtJdbc.queryForObject("SELECT COUNT(*) FROM ods.tgt_orders", Integer.class));
        Integer shadowLeftovers = tgtJdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables WHERE LOWER(table_name) LIKE 'tgt_orders__dmp_tmp_%'",
                Integer.class);
        assertEquals(0, shadowLeftovers);
    }

    @Test
    void testNativeUpsertExecutionOnH2AndDuckDb() throws Exception {
        String id = UUID.randomUUID().toString().replace("-", "");
        String srcUrl = "jdbc:h2:mem:ups_src_" + id + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        String tgtH2Url = "jdbc:h2:mem:ups_tgt_" + id + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

        JdbcTemplate srcJdbc = new JdbcTemplate(new DriverManagerDataSource(srcUrl, "sa", ""));
        JdbcTemplate tgtJdbc = new JdbcTemplate(new DriverManagerDataSource(tgtH2Url, "sa", ""));

        srcJdbc.execute("CREATE TABLE orders_delta (order_id BIGINT, status VARCHAR(32), pay_amt DOUBLE)");
        srcJdbc.update("INSERT INTO orders_delta VALUES (1, 'PAID', 100.0), (2, 'PAID', 200.0)");

        HighSpeedSyncEngine engine = new HighSpeedSyncEngine(null, null);
        HighSpeedSyncEngine.SyncOptions opts = new HighSpeedSyncEngine.SyncOptions(
                "src_h2", 0, 0, 0, 0, 0.0, true, "AUTO");

        // 首次 UPSERT 至 H2（自动建表带 PRIMARY KEY + MERGE INTO KEY）
        HighSpeedSyncEngine.SyncExecutionResult r1 = engine.execute(
                "h2", h2Cfg(srcUrl), "SELECT order_id, status, pay_amt FROM orders_delta",
                "h2", h2Cfg(tgtH2Url), "ods.orders_mirror",
                "UPSERT", "order_id", "", "", 100, 1, opts);
        assertEquals("NATIVE_UPSERT_H2", r1.writeStrategy());
        assertEquals(2L, r1.writtenRows());

        // 更新源表 id=2 并新增 id=3，再次 UPSERT
        srcJdbc.update("UPDATE orders_delta SET status = 'REFUNDED', pay_amt = 0.0 WHERE order_id = 2");
        srcJdbc.update("INSERT INTO orders_delta VALUES (3, 'PAID', 350.0)");

        HighSpeedSyncEngine.SyncExecutionResult r2 = engine.execute(
                "h2", h2Cfg(srcUrl), "SELECT order_id, status, pay_amt FROM orders_delta",
                "h2", h2Cfg(tgtH2Url), "ods.orders_mirror",
                "UPSERT", "order_id", "", "", 100, 1, opts);
        assertEquals("NATIVE_UPSERT_H2", r2.writeStrategy());
        assertEquals(3, tgtJdbc.queryForObject("SELECT COUNT(*) FROM ods.orders_mirror", Integer.class));
        assertEquals("REFUNDED", tgtJdbc.queryForObject("SELECT status FROM ods.orders_mirror WHERE order_id = 2", String.class));

        // 同时验证 DuckDB 原生 ON CONFLICT DO UPDATE
        Path tmpDuck = Files.createTempFile("dmp-upsert-", ".duckdb");
        Files.deleteIfExists(tmpDuck);
        try {
            DatasourceConfig duckCfg = new DatasourceConfig();
            duckCfg.setJdbcUrl("jdbc:duckdb:" + tmpDuck.toAbsolutePath());

            HighSpeedSyncEngine.SyncExecutionResult d1 = engine.execute(
                    "h2", h2Cfg(srcUrl), "SELECT order_id, status, pay_amt FROM orders_delta",
                    "duckdb", duckCfg, "ods.duck_orders",
                    "UPSERT", "order_id", "", "", 100, 1, opts);
            assertEquals("NATIVE_UPSERT_DUCKDB", d1.writeStrategy());

            srcJdbc.update("UPDATE orders_delta SET status = 'COMPLETED', pay_amt = 999.0 WHERE order_id = 1");
            HighSpeedSyncEngine.SyncExecutionResult d2 = engine.execute(
                    "h2", h2Cfg(srcUrl), "SELECT order_id, status, pay_amt FROM orders_delta",
                    "duckdb", duckCfg, "ods.duck_orders",
                    "UPSERT", "order_id", "", "", 100, 1, opts);
            assertEquals("NATIVE_UPSERT_DUCKDB", d2.writeStrategy());

            try (Connection c = DriverManager.getConnection(duckCfg.getJdbcUrl());
                 Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*), MAX(CASE WHEN order_id = 1 THEN status END) FROM ods.duck_orders")) {
                assertTrue(rs.next());
                assertEquals(3, rs.getInt(1));
                assertEquals("COMPLETED", rs.getString(2));
            }
        } finally {
            Files.deleteIfExists(tmpDuck);
            Files.deleteIfExists(Path.of(tmpDuck + ".wal"));
        }
    }

    @Test
    void testDirtyRecordToleranceAndThresholdAbort() throws Exception {
        String id = UUID.randomUUID().toString().replace("-", "");
        String srcUrl = "jdbc:h2:mem:dirty_src_" + id + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        String tgtUrl = "jdbc:h2:mem:dirty_tgt_" + id + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

        JdbcTemplate srcJdbc = new JdbcTemplate(new DriverManagerDataSource(srcUrl, "sa", ""));
        JdbcTemplate tgtJdbc = new JdbcTemplate(new DriverManagerDataSource(tgtUrl, "sa", ""));

        srcJdbc.execute("CREATE TABLE raw_users (user_id BIGINT, phone VARCHAR(64))");
        srcJdbc.update("INSERT INTO raw_users VALUES (1, '13800001111'), (NULL, '13800002222'), (3, '13800003333'), (4, 'TOO_LONG_VALUE_EXCEEDING_10_CHARS')");

        // 目标表严格限制 phone 长度为 12，使第 4 行触发 SQL 写入异常，第 2 行触发 UPSERT 主键为空
        tgtJdbc.execute("CREATE SCHEMA IF NOT EXISTS ods");
        tgtJdbc.execute("CREATE TABLE ods.clean_users (user_id BIGINT PRIMARY KEY, phone VARCHAR(12))");

        HighSpeedSyncEngine engine = new HighSpeedSyncEngine(null, null);

        // 1. 允许最多 5 条脏数据：正常隔离 2 条脏数据，成功提交 2 条正常数据
        HighSpeedSyncEngine.SyncOptions tolerantOpts = new HighSpeedSyncEngine.SyncOptions(
                "src_h2", 0, 0, 0, 5, 0.0, false, "AUTO");
        HighSpeedSyncEngine.SyncExecutionResult res = engine.execute(
                "h2", h2Cfg(srcUrl), "SELECT user_id, phone FROM raw_users",
                "h2", h2Cfg(tgtUrl), "ods.clean_users",
                "UPSERT", "user_id", "", "", 10, 1, tolerantOpts);

        assertEquals(4L, res.readRows());
        assertEquals(2L, res.writtenRows());
        assertEquals(2L, res.dirtyRows());
        assertEquals(2, res.dirtyRecords().size());
        assertEquals(2, tgtJdbc.queryForObject("SELECT COUNT(*) FROM ods.clean_users", Integer.class));

        // 2. 阈值收紧为最多 1 条脏数据：第 2 条脏数据触发熔断异常
        HighSpeedSyncEngine.SyncOptions strictOpts = new HighSpeedSyncEngine.SyncOptions(
                "src_h2", 0, 0, 0, 1, 0.0, false, "AUTO");
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> engine.execute(
                "h2", h2Cfg(srcUrl), "SELECT user_id, phone FROM raw_users",
                "h2", h2Cfg(tgtUrl), "ods.clean_users",
                "UPSERT", "user_id", "", "", 10, 1, strictOpts));
        assertTrue(ex.getMessage().contains("脏数据条数"));
    }
}
