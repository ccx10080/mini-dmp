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

    @Test
    void testSchemaEvolutionDialectsAndAddIgnoreStrict() throws Exception {
        HighSpeedSyncEngine engine = new HighSpeedSyncEngine(null, null);

        // 1. 方言 DDL 校验
        assertEquals("ALTER TABLE ods.t ADD COLUMN IF NOT EXISTS tag VARCHAR(512)",
                engine.buildAddColumnSql("duckdb", "ods.t", "tag", "VARCHAR(512)"));
        assertEquals("ALTER TABLE ods.t ADD COLUMN IF NOT EXISTS tag VARCHAR(512)",
                engine.buildAddColumnSql("postgresql", "ods.t", "tag", "VARCHAR(512)"));
        assertEquals("ALTER TABLE ods_t ADD COLUMN tag VARCHAR(512)",
                engine.buildAddColumnSql("mysql", "ods_t", "tag", "VARCHAR(512)"));
        assertEquals("ALTER TABLE ods_t ADD (tag VARCHAR(512))",
                engine.buildAddColumnSql("oracle", "ods_t", "tag", "VARCHAR(512)"));

        // 2. H2 真库：目标表只有 (id, name)，源表新增 (score, remark) 两列
        String id = UUID.randomUUID().toString().replace("-", "");
        String srcUrl = "jdbc:h2:mem:evo_src_" + id + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        String tgtUrl = "jdbc:h2:mem:evo_tgt_" + id + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

        JdbcTemplate srcJdbc = new JdbcTemplate(new DriverManagerDataSource(srcUrl, "sa", ""));
        JdbcTemplate tgtJdbc = new JdbcTemplate(new DriverManagerDataSource(tgtUrl, "sa", ""));

        srcJdbc.execute("CREATE TABLE src_users (id BIGINT, name VARCHAR(64), score DOUBLE, remark VARCHAR(128))");
        srcJdbc.update("INSERT INTO src_users VALUES (1, 'Alice', 95.5, 'VIP'), (2, 'Bob', 88.0, 'NEW')");

        tgtJdbc.execute("CREATE SCHEMA IF NOT EXISTS ods");
        tgtJdbc.execute("CREATE TABLE ods.tgt_users (id BIGINT PRIMARY KEY, name VARCHAR(64))");
        tgtJdbc.update("INSERT INTO ods.tgt_users VALUES (1, 'OldAlice')");

        // 2a. STRICT 模式：检测到新列立即抛 NonRetryableSyncException
        HighSpeedSyncEngine.SyncOptions strictOpts = new HighSpeedSyncEngine.SyncOptions(
                "src_h2", 0, 0, 0, 0, 0.0, false, "AUTO", "STRICT", 2, 10L);
        HighSpeedSyncEngine.NonRetryableSyncException strictEx = assertThrows(
                HighSpeedSyncEngine.NonRetryableSyncException.class,
                () -> engine.execute("h2", h2Cfg(srcUrl), "SELECT id, name, score, remark FROM src_users",
                        "h2", h2Cfg(tgtUrl), "ods.tgt_users",
                        "UPSERT", "id", "", "", 100, 1, strictOpts));
        assertTrue(strictEx.getMessage().contains("score"));
        assertTrue(strictEx.getMessage().contains("remark"));

        // 2b. IGNORE 模式：忽略新列，仅同步已有列 (id, name)
        HighSpeedSyncEngine.SyncOptions ignoreOpts = new HighSpeedSyncEngine.SyncOptions(
                "src_h2", 0, 0, 0, 0, 0.0, false, "AUTO", "IGNORE", 0, 10L);
        HighSpeedSyncEngine.SyncExecutionResult ignoreRes = engine.execute(
                "h2", h2Cfg(srcUrl), "SELECT id, name, score, remark FROM src_users",
                "h2", h2Cfg(tgtUrl), "ods.tgt_users",
                "UPSERT", "id", "", "", 100, 1, ignoreOpts);
        assertEquals(2L, ignoreRes.writtenRows());
        assertTrue(ignoreRes.evolvedColumns().isEmpty());
        assertEquals("Alice", tgtJdbc.queryForObject("SELECT name FROM ods.tgt_users WHERE id = 1", String.class));
        assertEquals(2, tgtJdbc.queryForObject("SELECT COUNT(*) FROM ods.tgt_users", Integer.class));

        // 2c. ADD_COLUMN 模式：自动对目标表执行 ALTER TABLE 加列并写入全部 4 列
        HighSpeedSyncEngine.SyncOptions addOpts = new HighSpeedSyncEngine.SyncOptions(
                "src_h2", 0, 0, 0, 0, 0.0, false, "AUTO", "ADD_COLUMN", 0, 10L);
        HighSpeedSyncEngine.SyncExecutionResult addRes = engine.execute(
                "h2", h2Cfg(srcUrl), "SELECT id, name, score, remark FROM src_users",
                "h2", h2Cfg(tgtUrl), "ods.tgt_users",
                "UPSERT", "id", "", "", 100, 1, addOpts);
        assertEquals(2L, addRes.writtenRows());
        assertEquals(List.of("score", "remark"), addRes.evolvedColumns());
        assertEquals("VIP", tgtJdbc.queryForObject("SELECT remark FROM ods.tgt_users WHERE id = 1", String.class));
        assertEquals(88.0, tgtJdbc.queryForObject("SELECT score FROM ods.tgt_users WHERE id = 2", Double.class));
    }

    @Test
    void testExponentialBackoffRetrySucceedsAfterTransientFailures() throws Exception {
        String id = UUID.randomUUID().toString().replace("-", "");
        String srcUrl = "jdbc:h2:mem:retry_src_" + id + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        String tgtUrl = "jdbc:h2:mem:retry_tgt_" + id + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

        JdbcTemplate srcJdbc = new JdbcTemplate(new DriverManagerDataSource(srcUrl, "sa", ""));
        JdbcTemplate tgtJdbc = new JdbcTemplate(new DriverManagerDataSource(tgtUrl, "sa", ""));
        srcJdbc.execute("CREATE TABLE events (id BIGINT, payload VARCHAR(64))");
        srcJdbc.update("INSERT INTO events VALUES (1, 'A'), (2, 'B'), (3, 'C')");

        java.util.concurrent.atomic.AtomicInteger targetConnCalls = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.List<Long> recordedSleeps = new java.util.concurrent.CopyOnWriteArrayList<>();

        HighSpeedSyncEngine flakyEngine = new HighSpeedSyncEngine(null, null) {
            @Override
            protected Connection openTargetConnection(String engine, DatasourceConfig cfg) throws java.sql.SQLException {
                int call = targetConnCalls.incrementAndGet();
                // 第 1 次是 prepareAndEvolveTargetTable；第 2、3 次模拟写入阶段瞬态网络超时，第 4 次恢复正常
                if (call == 2 || call == 3) {
                    throw new java.sql.SQLException("Transient connection reset by peer");
                }
                return super.openTargetConnection(engine, cfg);
            }

            @Override
            protected void sleepBackoff(long millis) {
                recordedSleeps.add(millis);
            }
        };

        HighSpeedSyncEngine.SyncOptions opts = new HighSpeedSyncEngine.SyncOptions(
                "src_h2", 0, 0, 0, 0, 0.0, false, "AUTO", "ADD_COLUMN", 3, 100L);
        HighSpeedSyncEngine.SyncExecutionResult res = flakyEngine.execute(
                "h2", h2Cfg(srcUrl), "SELECT id, payload FROM events",
                "h2", h2Cfg(tgtUrl), "ods.events_copy",
                "UPSERT", "id", "", "", 100, 1, opts);

        assertEquals(3L, res.writtenRows());
        assertEquals(2, res.retryCount());
        assertEquals(List.of(100L, 200L), recordedSleeps);
        assertEquals(3, tgtJdbc.queryForObject("SELECT COUNT(*) FROM ods.events_copy", Integer.class));
    }

    @Test
    void testShardLevelCheckpointAndResumeSkipsCompletedShards() throws Exception {
        String id = UUID.randomUUID().toString().replace("-", "");
        String srcUrl = "jdbc:h2:mem:ckpt_src_" + id + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        String tgtUrl = "jdbc:h2:mem:ckpt_tgt_" + id + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

        JdbcTemplate srcJdbc = new JdbcTemplate(new DriverManagerDataSource(srcUrl, "sa", ""));
        JdbcTemplate tgtJdbc = new JdbcTemplate(new DriverManagerDataSource(tgtUrl, "sa", ""));
        srcJdbc.execute("CREATE TABLE big_orders (id BIGINT, city VARCHAR(32))");
        for (int i = 1; i <= 12; i++) {
            srcJdbc.update("INSERT INTO big_orders VALUES (?, ?)", i, "City_" + i);
        }

        Map<Integer, HighSpeedSyncEngine.ShardProgress> checkpoints = new java.util.concurrent.ConcurrentHashMap<>();
        java.util.concurrent.atomic.AtomicBoolean failMiddleShard = new java.util.concurrent.atomic.AtomicBoolean(true);

        HighSpeedSyncEngine partialFailEngine = new HighSpeedSyncEngine(null, null) {
            @Override
            protected Connection openSourceConnection(String engine, DatasourceConfig cfg) throws java.sql.SQLException {
                Connection raw = super.openSourceConnection(engine, cfg);
                if (!failMiddleShard.get()) return raw;
                return (Connection) java.lang.reflect.Proxy.newProxyInstance(
                        Connection.class.getClassLoader(),
                        new Class[]{Connection.class},
                        (proxy, method, args) -> {
                            if ("createStatement".equals(method.getName())) {
                                Statement realStmt = (Statement) method.invoke(raw, args);
                                return java.lang.reflect.Proxy.newProxyInstance(
                                        Statement.class.getClassLoader(),
                                        new Class[]{Statement.class},
                                        (sp, sm, sa) -> {
                                            if ("executeQuery".equals(sm.getName()) && sa != null && sa.length == 1) {
                                                String sql = String.valueOf(sa[0]);
                                                if (sql.contains("id >= 5 AND id <= 8")) {
                                                    throw new java.sql.SQLException("Simulated shard-1 outage");
                                                }
                                            }
                                            return sm.invoke(realStmt, sa);
                                        });
                            }
                            return method.invoke(raw, args);
                        });
            }
        };

        HighSpeedSyncEngine.SyncOptions firstRunOpts = new HighSpeedSyncEngine.SyncOptions(
                "src_h2", 0, 0, 0, 0, 0.0, false, "AUTO",
                "ADD_COLUMN", 0, 10L, false, List.of(), java.util.Set.of(),
                p -> checkpoints.put(p.shardIndex(), p));

        assertThrows(Exception.class, () -> partialFailEngine.execute(
                "h2", h2Cfg(srcUrl), "SELECT id, city FROM big_orders",
                "h2", h2Cfg(tgtUrl), "ods.big_orders_copy",
                "UPSERT", "id", "", "id", 100, 3, firstRunOpts));

        assertEquals(3, checkpoints.size());
        assertEquals("COMPLETED", checkpoints.get(0).status());
        assertEquals("FAILED", checkpoints.get(1).status());
        assertEquals("COMPLETED", checkpoints.get(2).status());
        assertEquals(8, tgtJdbc.queryForObject("SELECT COUNT(*) FROM ods.big_orders_copy", Integer.class));

        failMiddleShard.set(false);
        List<HighSpeedSyncEngine.ShardSpec> presetShards = checkpoints.values().stream()
                .sorted(java.util.Comparator.comparingInt(HighSpeedSyncEngine.ShardProgress::shardIndex))
                .map(p -> new HighSpeedSyncEngine.ShardSpec(p.shardIndex(), p.shardTotal(), p.rangeLow(), p.rangeHigh(), p.shardSql()))
                .toList();
        java.util.Set<Integer> completedIdx = checkpoints.values().stream()
                .filter(p -> "COMPLETED".equals(p.status()))
                .map(HighSpeedSyncEngine.ShardProgress::shardIndex)
                .collect(java.util.stream.Collectors.toSet());

        HighSpeedSyncEngine.SyncOptions resumeOpts = new HighSpeedSyncEngine.SyncOptions(
                "src_h2", 0, 0, 0, 0, 0.0, false, "AUTO",
                "ADD_COLUMN", 1, 10L, true, presetShards, completedIdx,
                p -> checkpoints.put(p.shardIndex(), p));

        HighSpeedSyncEngine.SyncExecutionResult resumeRes = partialFailEngine.execute(
                "h2", h2Cfg(srcUrl), "SELECT id, city FROM big_orders",
                "h2", h2Cfg(tgtUrl), "ods.big_orders_copy",
                "UPSERT", "id", "", "id", 100, 3, resumeOpts);

        assertEquals(2, resumeRes.skippedShards());
        assertEquals(3, resumeRes.totalShards());
        assertEquals(3, resumeRes.completedShards());
        assertEquals(4L, resumeRes.writtenRows());
        assertEquals("COMPLETED", checkpoints.get(1).status());
        assertEquals(12, tgtJdbc.queryForObject("SELECT COUNT(*) FROM ods.big_orders_copy", Integer.class));
    }
}
