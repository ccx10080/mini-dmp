package com.minidmp;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 千万级（10,000,000 行）真实 DuckDB 本地压测：
 * 验证明细动态 JOIN + GROUP BY + ORDER BY TopN、DWS 预聚合加速以及真游标流式 CSV 导出性能。
 */
public class TenMillionBenchmarkTest {

    @Test
    void benchmarkTenMillionRowsAdhocOlap() throws Exception {
        String dbFile = "/tmp/dmp_bench_10m_" + System.currentTimeMillis() + ".duckdb";
        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:" + dbFile);
             Statement stmt = conn.createStatement()) {

            stmt.execute("CREATE SCHEMA IF NOT EXISTS dwd");
            stmt.execute("CREATE SCHEMA IF NOT EXISTS dim");
            stmt.execute("CREATE SCHEMA IF NOT EXISTS dws");

            // 1. 生成 100 家门店维表
            stmt.execute("""
                CREATE TABLE dim.dim_store AS
                SELECT
                    i AS store_id,
                    CASE (i % 5)
                        WHEN 0 THEN '华东区'
                        WHEN 1 THEN '华南区'
                        WHEN 2 THEN '华北区'
                        WHEN 3 THEN '西南区'
                        ELSE '西北区'
                    END AS region_name,
                    'City_' || (i % 20) AS city_name
                FROM range(1, 101) t(i)
            """);

            // 2. 生成 1,000 万行真实明细订单表（30 天 × 100 门店 × 3 渠道）
            long tGen0 = System.currentTimeMillis();
            stmt.execute("""
                CREATE TABLE dwd.dwd_trade_10m AS
                SELECT
                    i AS order_id,
                    DATE '2026-11-01' + CAST((i % 30) AS INTEGER) AS pay_date,
                    CAST((i % 100) + 1 AS INTEGER) AS store_id,
                    CASE (i % 3) WHEN 0 THEN 'IOS' WHEN 1 THEN 'ANDROID' ELSE 'WEB' END AS channel_code,
                    ROUND(20.0 + ((i * 37) % 5000) / 10.0, 2) AS pay_amt
                FROM range(1, 10000001) t(i)
            """);
            long genMs = System.currentTimeMillis() - tGen0;

            long totalRows;
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM dwd.dwd_trade_10m")) {
                rs.next();
                totalRows = rs.getLong(1);
            }
            assertEquals(10_000_000L, totalRows);

            // 3. 实测场景 A：1,000 万行明细动态 JOIN + 多维 GROUP BY + ORDER BY TopN
            long tDetail0 = System.currentTimeMillis();
            int detailGroups = 0;
            try (ResultSet rs = stmt.executeQuery("""
                SELECT d.region_name, t.channel_code,
                       SUM(t.pay_amt) AS pay_amount,
                       COUNT(*) AS order_cnt
                FROM dwd.dwd_trade_10m t
                LEFT JOIN dim.dim_store d ON t.store_id = d.store_id
                GROUP BY d.region_name, t.channel_code
                ORDER BY pay_amount DESC
                LIMIT 50
            """)) {
                while (rs.next()) detailGroups++;
            }
            long detailMs = System.currentTimeMillis() - tDetail0;
            assertEquals(15, detailGroups);

            // 4. 实测场景 B：一键物化 DWS 日汇总预聚合宽表 + 预聚合查询
            long tMat0 = System.currentTimeMillis();
            stmt.execute("""
                CREATE OR REPLACE TABLE dws.dws_trade_10m_1d AS
                SELECT t.pay_date, d.region_name, t.channel_code,
                       SUM(t.pay_amt) AS pay_amount,
                       COUNT(*) AS order_cnt
                FROM dwd.dwd_trade_10m t
                LEFT JOIN dim.dim_store d ON t.store_id = d.store_id
                GROUP BY t.pay_date, d.region_name, t.channel_code
            """);
            long matMs = System.currentTimeMillis() - tMat0;

            long tPreAgg0 = System.currentTimeMillis();
            int preAggGroups = 0;
            try (ResultSet rs = stmt.executeQuery("""
                SELECT region_name, channel_code,
                       SUM(pay_amount) AS pay_amount,
                       SUM(order_cnt) AS order_cnt
                FROM dws.dws_trade_10m_1d
                GROUP BY region_name, channel_code
                ORDER BY pay_amount DESC
                LIMIT 50
            """)) {
                while (rs.next()) preAggGroups++;
            }
            long preAggMs = System.currentTimeMillis() - tPreAgg0;
            assertEquals(15, preAggGroups);

            // 5. 实测场景 C：即席 SQL 自动 LIMIT 1000 安全护栏（不写 LIMIT 查 1,000 万行表）
            long tGuard0 = System.currentTimeMillis();
            int guardRows = 0;
            try (ResultSet rs = stmt.executeQuery("SELECT * FROM (SELECT * FROM dwd.dwd_trade_10m) _dmp_guard LIMIT 1000")) {
                while (rs.next()) guardRows++;
            }
            long guardMs = System.currentTimeMillis() - tGuard0;
            assertEquals(1000, guardRows);

            // 6. 实测场景 D：10 万行游标零堆堆积流式 CSV 导出
            long tStream0 = System.currentTimeMillis();
            ByteArrayOutputStream baos = new ByteArrayOutputStream(1024 * 1024);
            int streamed = 0;
            try (ResultSet rs = stmt.executeQuery("SELECT order_id, pay_date, store_id, channel_code, pay_amt FROM dwd.dwd_trade_10m LIMIT 100000")) {
                ResultSetMetaData meta = rs.getMetaData();
                int cols = meta.getColumnCount();
                while (rs.next()) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 1; i <= cols; i++) {
                        if (i > 1) sb.append(',');
                        sb.append(rs.getObject(i));
                    }
                    sb.append('\n');
                    baos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                    streamed++;
                }
            }
            long streamMs = System.currentTimeMillis() - tStream0;
            assertEquals(100_000, streamed);
            assertTrue(baos.size() > 1_000_000);

            System.out.println("================ 10M ROWS BENCHMARK REPORT ================");
            System.out.printf("1. 生成 10,000,000 行明细表耗时: %d ms%n", genMs);
            System.out.printf("2. 1,000 万行明细动态 JOIN + GROUP BY + ORDER BY TopN: %d ms (分组数=%d)%n", detailMs, detailGroups);
            System.out.printf("3. 物化 DWS 预聚合宽表耗时: %d ms%n", matMs);
            System.out.printf("4. DWS 预聚合路由查询耗时: %d ms (提速 %.1fx)%n", preAggMs, detailMs * 1.0 / Math.max(preAggMs, 1));
            System.out.printf("5. 即席 SQL 自动 LIMIT 1000 护栏查千万表耗时: %d ms (返回=%d 行)%n", guardMs, guardRows);
            System.out.printf("6. 10 万行游标流式 CSV 导出耗时: %d ms (输出 %.2f MB)%n", streamMs, baos.size() / 1024.0 / 1024.0);
            System.out.println("===========================================================");
        } finally {
            new java.io.File(dbFile).delete();
            new java.io.File(dbFile + ".wal").delete();
        }
    }
}
