package com.minidmp.semantic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.governance.SecurityPolicyService;
import com.minidmp.semantic.model.CompiledQuery;
import com.minidmp.semantic.model.MetricQueryRequest;
import com.minidmp.semantic.model.MetricQueryRequest.FilterNode;
import com.minidmp.semantic.model.MetricQueryRequest.SortSpec;
import com.minidmp.semantic.model.MetricQueryRequest.TableCalcSpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M6.1（P0）多维分析后端升级单元测试：
 * 使用内存 H2 元数据库 + 内存 DuckDB 真实执行，端到端验证复合筛选树、动态相对时间、
 * 带时间维度的同比/环比/周环比/日环比对齐、GROUPING SETS 非可加指标真汇总、
 * 窗口函数表计算下推、多列排序与维度候选值级联查询。
 */
class SemanticOlapM61Test {

    private static SingleConnectionDataSource h2Ds;
    private static JdbcTemplate metaJdbc;
    private static SemanticSqlCompiler compiler;
    private static Connection duckConn;

    @BeforeAll
    static void setup() throws Exception {
        // 1. 初始化轻量内存 H2 元数据库
        h2Ds = new SingleConnectionDataSource("jdbc:h2:mem:m61_olap_test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "", true);
        metaJdbc = new JdbcTemplate(h2Ds);

        metaJdbc.execute("""
                CREATE TABLE dmp_table_asset (
                    id BIGINT PRIMARY KEY,
                    schema_name VARCHAR(64),
                    table_name VARCHAR(128)
                )""");
        metaJdbc.execute("""
                CREATE TABLE dmp_semantic_model (
                    id BIGINT PRIMARY KEY,
                    model_code VARCHAR(64),
                    primary_table_id BIGINT,
                    time_column VARCHAR(64),
                    joins_cfg TEXT,
                    pre_aggs_cfg TEXT,
                    default_filter TEXT,
                    status VARCHAR(32)
                )""");
        metaJdbc.execute("""
                CREATE TABLE dmp_dimension (
                    id BIGINT PRIMARY KEY,
                    model_code VARCHAR(64),
                    dim_code VARCHAR(64),
                    sql_expr VARCHAR(256),
                    is_time_dim BOOLEAN
                )""");
        metaJdbc.execute("""
                CREATE TABLE dmp_metric_definition (
                    id BIGINT PRIMARY KEY,
                    model_code VARCHAR(64),
                    metric_code VARCHAR(64),
                    formula_expr VARCHAR(512),
                    status VARCHAR(32)
                )""");
        metaJdbc.execute("""
                CREATE TABLE dmp_security_policy (
                    id BIGINT PRIMARY KEY,
                    model_code VARCHAR(64),
                    policy_type VARCHAR(32),
                    target_role VARCHAR(64),
                    target_column VARCHAR(64),
                    mask_strategy VARCHAR(64),
                    rls_expr VARCHAR(512),
                    enabled BOOLEAN
                )""");

        metaJdbc.update("INSERT INTO dmp_table_asset VALUES (1, 'dwd', 'fact_orders')");
        metaJdbc.update("""
                INSERT INTO dmp_semantic_model VALUES (
                    1, 'sm_orders', 1, 'pay_date', '[]',
                    '[{"targetTable":"dws.dws_orders_1d","dimensions":["pay_date","region_name","channel"],"metrics":["gmv","uv","aov"]}]',
                    '',
                    'published'
                )""");
        metaJdbc.update("INSERT INTO dmp_dimension VALUES (1, 'sm_orders', 'pay_date', 't.pay_date', true)");
        metaJdbc.update("INSERT INTO dmp_dimension VALUES (2, 'sm_orders', 'region_name', 't.region_name', false)");
        metaJdbc.update("INSERT INTO dmp_dimension VALUES (3, 'sm_orders', 'channel', 't.channel', false)");
        metaJdbc.update("INSERT INTO dmp_dimension VALUES (4, 'sm_orders', 'city', 't.city', false)");

        metaJdbc.update("INSERT INTO dmp_metric_definition VALUES (1, 'sm_orders', 'gmv', 'SUM(t.amount)', 'published')");
        metaJdbc.update("INSERT INTO dmp_metric_definition VALUES (2, 'sm_orders', 'uv', 'COUNT(DISTINCT t.user_id)', 'published')");
        metaJdbc.update("INSERT INTO dmp_metric_definition VALUES (3, 'sm_orders', 'aov', 'SUM(t.amount) / NULLIF(COUNT(DISTINCT t.user_id), 0)', 'published')");

        SecurityPolicyService securityService = new SecurityPolicyService(metaJdbc);
        compiler = new SemanticSqlCompiler(metaJdbc, securityService, new ObjectMapper());

        // 2. 初始化内存 DuckDB 并写入多周期测试数据（含跨渠道复购用户以验证非可加 UV 真汇总）
        duckConn = DriverManager.getConnection("jdbc:duckdb:");
        try (Statement st = duckConn.createStatement()) {
            st.execute("CREATE SCHEMA dwd");
            st.execute("CREATE SCHEMA dws");
            st.execute("""
                    CREATE TABLE dwd.fact_orders (
                        order_id INT,
                        user_id VARCHAR,
                        pay_date DATE,
                        region_name VARCHAR,
                        city VARCHAR,
                        channel VARCHAR,
                        amount DOUBLE
                    )""");
            // 2026-11-01 ~ 2026-11-02 当期数据：u1 在华东区同时通过 App 和 Web 下单（测试 UV 去重真汇总）
            st.execute("""
                    INSERT INTO dwd.fact_orders VALUES
                    (1, 'u1', DATE '2026-11-01', '华东区', '上海', 'App', 100.0),
                    (2, 'u1', DATE '2026-11-01', '华东区', '上海', 'Web', 200.0),
                    (3, 'u2', DATE '2026-11-01', '华东区', '杭州', 'App', 150.0),
                    (4, 'u3', DATE '2026-11-02', '华北区', '北京', 'App', 300.0),
                    (5, 'u4', DATE '2026-11-02', '华南区', '深圳', 'Mini', 50.0),
                    -- 2025-11-01 ~ 2025-11-02 去年同期（YOY）
                    (11, 'u1', DATE '2025-11-01', '华东区', '上海', 'App', 80.0),
                    (12, 'u1', DATE '2025-11-01', '华东区', '上海', 'Web', 120.0),
                    (13, 'u2', DATE '2025-11-01', '华东区', '杭州', 'App', 100.0),
                    (14, 'u3', DATE '2025-11-02', '华北区', '北京', 'App', 200.0),
                    -- 2026-10-25 ~ 2026-10-26 上周同期（WOW）
                    (21, 'u1', DATE '2026-10-25', '华东区', '上海', 'App', 50.0),
                    (22, 'u3', DATE '2026-10-26', '华北区', '北京', 'App', 150.0)
                    """);
            st.execute("""
                    CREATE TABLE dws.dws_orders_1d AS
                    SELECT pay_date, region_name, channel, SUM(amount) AS gmv
                    FROM dwd.fact_orders GROUP BY 1, 2, 3
                    """);
        }
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (duckConn != null) duckConn.close();
        if (h2Ds != null) h2Ds.destroy();
    }

    private List<Map<String, Object>> execDuck(String sql) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Statement st = duckConn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            ResultSetMetaData md = rs.getMetaData();
            int cols = md.getColumnCount();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= cols; i++) {
                    row.put(md.getColumnLabel(i), rs.getObject(i));
                }
                rows.add(row);
            }
        }
        return rows;
    }

    @Test
    void testCompositeFilterTreeWithAndOrOperators() throws Exception {
        // 条件：(region_name LIKE '华东' AND channel <> 'Mini') OR (region_name = '华北区')
        FilterNode f1 = leaf("region_name", "LIKE", List.of("华东"));
        FilterNode f2 = leaf("channel", "NE", List.of("Mini"));
        FilterNode leftAnd = group("AND", List.of(f1, f2));
        FilterNode f3 = leaf("region_name", "EQ", List.of("华北区"));
        FilterNode rootOr = group("OR", List.of(leftAnd, f3));

        MetricQueryRequest req = new MetricQueryRequest();
        req.setModelCode("sm_orders");
        req.setDimensions(List.of("region_name"));
        req.setMetrics(List.of("gmv"));
        req.setStartDate("2026-11-01");
        req.setEndDate("2026-11-02");
        req.setFilterTree(rootOr);
        req.setSorts(List.of(new SortSpec("gmv", "DESC")));

        CompiledQuery cq = compiler.compileQuery(req, null, Map.of(), LocalDate.of(2026, 11, 2));
        assertTrue(cq.sql().contains("LIKE '%华东%'"));
        assertTrue(cq.sql().contains("<> 'Mini'"));
        assertTrue(cq.sql().contains(" OR "));

        List<Map<String, Object>> rows = execDuck(cq.sql());
        assertEquals(2, rows.size());
        assertEquals("华东区", rows.get(0).get("region_name"));
        assertEquals(450.0, ((Number) rows.get(0).get("gmv")).doubleValue(), 0.01);
        assertEquals("华北区", rows.get(1).get("region_name"));
        assertEquals(300.0, ((Number) rows.get(1).get("gmv")).doubleValue(), 0.01);
    }

    @Test
    void testDynamicRelativeDatePresets() {
        LocalDate ref = LocalDate.of(2026, 11, 18); // 周三
        assertEquals(new SemanticSqlCompiler.DateWindow("2026-11-12", "2026-11-18"),
                compiler.resolveDateWindow(null, null, "LAST_7D", ref));
        assertEquals(new SemanticSqlCompiler.DateWindow("2026-10-20", "2026-11-18"),
                compiler.resolveDateWindow(null, null, "LAST_30D", ref));
        assertEquals(new SemanticSqlCompiler.DateWindow("2026-11-16", "2026-11-18"),
                compiler.resolveDateWindow(null, null, "WTD", ref));
        assertEquals(new SemanticSqlCompiler.DateWindow("2026-11-01", "2026-11-18"),
                compiler.resolveDateWindow(null, null, "MTD", ref));
        assertEquals(new SemanticSqlCompiler.DateWindow("2026-10-01", "2026-11-18"),
                compiler.resolveDateWindow(null, null, "QTD", ref));
        assertEquals(new SemanticSqlCompiler.DateWindow("2026-01-01", "2026-11-18"),
                compiler.resolveDateWindow(null, null, "YTD", ref));
        assertEquals(new SemanticSqlCompiler.DateWindow("2026-10-01", "2026-10-31"),
                compiler.resolveDateWindow(null, null, "LAST_MONTH", ref));
    }

    @Test
    void testYoyAndWowCompareAlignedWithTimeDimension() throws Exception {
        // 按 pay_date + region_name 看 YOY，验证时间列 1-to-1 精准对齐（不产生笛卡尔膨胀）
        MetricQueryRequest req = new MetricQueryRequest();
        req.setModelCode("sm_orders");
        req.setDimensions(List.of("pay_date", "region_name"));
        req.setMetrics(List.of("gmv"));
        req.setStartDate("2026-11-01");
        req.setEndDate("2026-11-02");
        req.setCompareType("YOY");
        req.setSorts(List.of(new SortSpec("pay_date", "ASC"), new SortSpec("region_name", "ASC")));

        CompiledQuery cq = compiler.compileQuery(req, null, Map.of(), LocalDate.of(2026, 11, 2));
        assertNull(cq.hitPreAgg());
        assertTrue(cq.sql().contains("INTERVAL 1 YEAR"));

        List<Map<String, Object>> rows = execDuck(cq.sql());
        // 当期共有 3 条 (pay_date, region_name) 组合，必须严格保持 3 行不膨胀
        assertEquals(3, rows.size());

        // 2026-11-01 华东区：当期 450，去年同期 300，增长率 +50%
        Map<String, Object> eastRow = rows.stream()
                .filter(r -> "华东区".equals(r.get("region_name")))
                .findFirst().orElseThrow();
        assertEquals(450.0, ((Number) eastRow.get("gmv")).doubleValue(), 0.01);
        assertEquals(300.0, ((Number) eastRow.get("gmv_prev")).doubleValue(), 0.01);
        assertEquals(0.5, ((Number) eastRow.get("gmv_growth_rate")).doubleValue(), 0.001);

        // 2026-11-02 华北区：当期 300，去年同期 200，增长率 +50%
        Map<String, Object> northRow = rows.stream()
                .filter(r -> "华北区".equals(r.get("region_name")))
                .findFirst().orElseThrow();
        assertEquals(300.0, ((Number) northRow.get("gmv")).doubleValue(), 0.01);
        assertEquals(200.0, ((Number) northRow.get("gmv_prev")).doubleValue(), 0.01);
        assertEquals(0.5, ((Number) northRow.get("gmv_growth_rate")).doubleValue(), 0.001);

        // WOW（周环比）验证
        req.setCompareType("WOW");
        CompiledQuery wowCq = compiler.compileQuery(req, null, Map.of(), LocalDate.of(2026, 11, 2));
        assertTrue(wowCq.sql().contains("INTERVAL 7 DAY"));
        List<Map<String, Object>> wowRows = execDuck(wowCq.sql());
        assertEquals(3, wowRows.size());
        Map<String, Object> wowNorth = wowRows.stream()
                .filter(r -> "华北区".equals(r.get("region_name")))
                .findFirst().orElseThrow();
        assertEquals(150.0, ((Number) wowNorth.get("gmv_prev")).doubleValue(), 0.01);
        assertEquals(1.0, ((Number) wowNorth.get("gmv_growth_rate")).doubleValue(), 0.001);
    }

    @Test
    void testGroupingSetsTrueSubtotalsForNonAdditiveUvMetric() throws Exception {
        // 华东区 App 有 u1,u2 (UV=2)，华东区 Web 有 u1 (UV=1)；
        // 若前端直接 SUM(2+1)=3 会算错，GROUPING SETS 真实行汇总必须为 UV=2，全局总计为 UV=4！
        MetricQueryRequest req = new MetricQueryRequest();
        req.setModelCode("sm_orders");
        req.setDimensions(List.of("region_name", "channel"));
        req.setRowDims(List.of("region_name"));
        req.setColDims(List.of("channel"));
        req.setPivotTotalMode("BOTH");
        req.setMetrics(List.of("gmv", "uv"));
        req.setStartDate("2026-11-01");
        req.setEndDate("2026-11-02");

        CompiledQuery cq = compiler.compileQuery(req, null, Map.of(), LocalDate.of(2026, 11, 2));
        assertNull(cq.hitPreAgg());
        assertTrue(cq.sql().contains("GROUP BY GROUPING SETS"));
        assertTrue(cq.sql().contains("AS _grouping_id"));

        List<Map<String, Object>> rows = execDuck(cq.sql());
        // 验证华东区行汇总（region_name='华东区', channel=null）
        Map<String, Object> eastSubtotal = rows.stream()
                .filter(r -> "华东区".equals(r.get("region_name")) && r.get("channel") == null)
                .findFirst().orElseThrow();
        assertEquals(450.0, ((Number) eastSubtotal.get("gmv")).doubleValue(), 0.01);
        assertEquals(2L, ((Number) eastSubtotal.get("uv")).longValue(), "华东区跨 App/Web 去重 UV 必须为 2 而非 3");

        // 验证全局总计（region_name=null, channel=null）
        Map<String, Object> grandTotal = rows.stream()
                .filter(r -> r.get("region_name") == null && r.get("channel") == null)
                .findFirst().orElseThrow();
        assertEquals(800.0, ((Number) grandTotal.get("gmv")).doubleValue(), 0.01);
        assertEquals(4L, ((Number) grandTotal.get("uv")).longValue(), "全局去重 UV 必须为 4");
    }

    @Test
    void testWindowTableCalcsPushdownAndMultiSort() throws Exception {
        MetricQueryRequest req = new MetricQueryRequest();
        req.setModelCode("sm_orders");
        req.setDimensions(List.of("region_name"));
        req.setMetrics(List.of("gmv"));
        req.setStartDate("2026-11-01");
        req.setEndDate("2026-11-02");
        req.setSorts(List.of(new SortSpec("gmv", "DESC"), new SortSpec("region_name", "ASC")));

        TableCalcSpec rankSpec = new TableCalcSpec();
        rankSpec.setType("RANK");
        rankSpec.setMetric("gmv");
        rankSpec.setAlias("gmv_rank");

        TableCalcSpec pctSpec = new TableCalcSpec();
        pctSpec.setType("PCT_OF_TOTAL");
        pctSpec.setMetric("gmv");
        pctSpec.setAlias("gmv_share");

        TableCalcSpec runSpec = new TableCalcSpec();
        runSpec.setType("RUNNING_SUM");
        runSpec.setMetric("gmv");
        runSpec.setOrderBy("gmv");
        runSpec.setOrderDir("DESC");
        runSpec.setAlias("gmv_running");

        req.setTableCalcs(List.of(rankSpec, pctSpec, runSpec));

        CompiledQuery cq = compiler.compileQuery(req, null, Map.of(), LocalDate.of(2026, 11, 2));
        assertTrue(cq.sql().contains("RANK() OVER"));
        assertTrue(cq.sql().contains("ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW"));

        List<Map<String, Object>> rows = execDuck(cq.sql());
        assertEquals(3, rows.size());
        // 华东区 450 / 800 = 0.5625，排名 #1，累计 450
        assertEquals(1L, ((Number) rows.get(0).get("gmv_rank")).longValue());
        assertEquals(0.5625, ((Number) rows.get(0).get("gmv_share")).doubleValue(), 0.0001);
        assertEquals(450.0, ((Number) rows.get(0).get("gmv_running")).doubleValue(), 0.01);
        // 华北区 300，累计 750
        assertEquals(2L, ((Number) rows.get(1).get("gmv_rank")).longValue());
        assertEquals(750.0, ((Number) rows.get(1).get("gmv_running")).doubleValue(), 0.01);
        // 华南区 50，累计 800
        assertEquals(800.0, ((Number) rows.get(2).get("gmv_running")).doubleValue(), 0.01);
    }

    @Test
    void testCascadingDimensionValuesLookup() throws Exception {
        MetricQueryRequest ctx = new MetricQueryRequest();
        ctx.setModelCode("sm_orders");
        ctx.setStartDate("2026-11-01");
        ctx.setEndDate("2026-11-02");
        ctx.setFilterTree(leaf("region_name", "EQ", List.of("华东区")));

        // 级联查询华东区下的城市候选值
        String sql = compiler.compileDimensionValuesSql(
                "sm_orders", "city", ctx, null, 50, null, Map.of(), LocalDate.of(2026, 11, 2));
        List<Map<String, Object>> rows = execDuck(sql);
        List<Object> cities = rows.stream().map(r -> r.get("val")).toList();
        assertEquals(List.of("上海", "杭州"), cities);

        // 带关键词模糊搜索
        String kwSql = compiler.compileDimensionValuesSql(
                "sm_orders", "city", ctx, "杭", 50, null, Map.of(), LocalDate.of(2026, 11, 2));
        List<Map<String, Object>> kwRows = execDuck(kwSql);
        assertEquals(1, kwRows.size());
        assertEquals("杭州", kwRows.get(0).get("val"));
        assertNotNull(kwSql);
    }

    @Test
    void testCellDrillthroughWithFiltersAndRlsCls() throws Exception {
        // 注册主表明细列资产与真实 RLS/CLS 安全策略表，验证穿透查询同时遵循筛选、行级隔离与列级脱敏
        metaJdbc.execute("""
                CREATE TABLE IF NOT EXISTS dmp_column_asset (
                    id BIGINT PRIMARY KEY,
                    table_id BIGINT,
                    column_name VARCHAR(64),
                    security_level VARCHAR(16)
                )""");
        metaJdbc.execute("""
                CREATE TABLE IF NOT EXISTS dmp_row_level_policy (
                    id BIGINT PRIMARY KEY,
                    policy_name VARCHAR(128),
                    model_code VARCHAR(64),
                    role_code VARCHAR(64),
                    filter_expr VARCHAR(512),
                    priority INT,
                    enabled BOOLEAN
                )""");
        metaJdbc.execute("DROP TABLE IF EXISTS dmp_security_policy");
        metaJdbc.execute("""
                CREATE TABLE dmp_security_policy (
                    id BIGINT PRIMARY KEY,
                    policy_name VARCHAR(128),
                    target_level VARCHAR(16),
                    column_id BIGINT,
                    role_code VARCHAR(64),
                    mask_strategy VARCHAR(64),
                    mask_expr VARCHAR(256),
                    priority INT,
                    enabled BOOLEAN
                )""");

        metaJdbc.update("DELETE FROM dmp_column_asset");
        metaJdbc.update("INSERT INTO dmp_column_asset VALUES (1, 1, 'order_id', 'L1')");
        metaJdbc.update("INSERT INTO dmp_column_asset VALUES (2, 1, 'user_id', 'L3')");
        metaJdbc.update("INSERT INTO dmp_column_asset VALUES (3, 1, 'amount', 'L2')");

        metaJdbc.update("DELETE FROM dmp_row_level_policy");
        metaJdbc.update("""
                INSERT INTO dmp_row_level_policy VALUES
                (1, 'rls_region', 'sm_orders', 'regional_manager', 't.region_name = ''{{user.region}}''', 10, true)
                """);
        metaJdbc.update("DELETE FROM dmp_security_policy");
        metaJdbc.update("""
                INSERT INTO dmp_security_policy VALUES
                (1, 'cls_user_mask', 'L3', 2, 'regional_manager', 'MASK_ALL', NULL, 10, true)
                """);

        // 模拟点击透视表单元格（华东区 × App）
        MetricQueryRequest req = new MetricQueryRequest();
        req.setModelCode("sm_orders");
        req.setStartDate("2026-11-01");
        req.setEndDate("2026-11-02");
        req.setFilterTree(group("AND", List.of(
                leaf("region_name", "EQ", List.of("华东区")),
                leaf("channel", "EQ", List.of("App"))
        )));
        req.setLimit(50);

        String sql = compiler.compileDrillthroughSql(
                req, "regional_manager", Map.of("region", "华东区"), LocalDate.of(2026, 11, 2));
        assertTrue(sql.contains("t.region_name = '华东区'"));
        assertTrue(sql.contains("AS order_id"));
        assertTrue(sql.contains("AS amount"));

        List<Map<String, Object>> rows = execDuck(sql);
        assertEquals(2, rows.size(), "华东区 App 当期应穿透返回 2 条底层订单明细");
        assertTrue(rows.stream().allMatch(r -> "华东区".equals(r.get("region_name")) && "App".equals(r.get("channel"))));
        // 验证 CLS 脱敏生效：user_id 已被 MASK_ALL 脱敏为 u***
        assertTrue(rows.stream().allMatch(r -> "u***".equals(r.get("user_id"))), "CLS 应将 user_id 脱敏为 u***");

        // 验证 RLS 生效：当大区经理属性为华北区时，点击华东区单元格无法越权查到数据
        String blockedSql = compiler.compileDrillthroughSql(
                req, "regional_manager", Map.of("region", "华北区"), LocalDate.of(2026, 11, 2));
        List<Map<String, Object>> blockedRows = execDuck(blockedSql);
        assertEquals(0, blockedRows.size(), "RLS 应阻止华北区经理穿透查看华东区底层明细");

        metaJdbc.update("DELETE FROM dmp_row_level_policy");
        metaJdbc.update("DELETE FROM dmp_security_policy");
    }

    @Test
    void testAdHocCalculatedMetricsAndDynamicAggregationAndWhitelist() throws Exception {
        // 1. 测试派生表达式（人均消费 gmv / NULLIF(uv, 0)）与动态聚合切换（MAX(amount)）
        MetricQueryRequest.AdHocMetricSpec arpu = new MetricQueryRequest.AdHocMetricSpec();
        arpu.setCode("arpu");
        arpu.setLabel("人均消费");
        arpu.setExpr("gmv / NULLIF(uv, 0)");

        MetricQueryRequest.AdHocMetricSpec maxOrder = new MetricQueryRequest.AdHocMetricSpec();
        maxOrder.setCode("max_amount");
        maxOrder.setLabel("最大单笔金额");
        maxOrder.setAggType("MAX");
        maxOrder.setField("amount");

        MetricQueryRequest req = new MetricQueryRequest();
        req.setModelCode("sm_orders");
        req.setDimensions(List.of("region_name"));
        req.setMetrics(List.of("gmv", "uv"));
        req.setAdHocMetrics(List.of(arpu, maxOrder));
        req.setStartDate("2026-11-01");
        req.setEndDate("2026-11-02");
        req.setSorts(List.of(new SortSpec("gmv", "DESC")));

        CompiledQuery cq = compiler.compileQuery(req, null, Map.of(), LocalDate.of(2026, 11, 2));
        assertNull(cq.hitPreAgg(), "含临时计算字段时应跳过预聚合路由");
        assertTrue(cq.sql().contains("AS arpu"));
        assertTrue(cq.sql().contains("MAX(t.amount) AS max_amount"));

        List<Map<String, Object>> rows = execDuck(cq.sql());
        assertEquals(3, rows.size());
        // 华东区 gmv=450, uv=2 => arpu=225.0, max_amount=200.0
        assertEquals("华东区", rows.get(0).get("region_name"));
        assertEquals(225.0, ((Number) rows.get(0).get("arpu")).doubleValue(), 0.01);
        assertEquals(200.0, ((Number) rows.get(0).get("max_amount")).doubleValue(), 0.01);

        // 2. 验证表达式白名单拒绝非法 SQL 注入
        MetricQueryRequest.AdHocMetricSpec evil = new MetricQueryRequest.AdHocMetricSpec();
        evil.setCode("evil_metric");
        evil.setExpr("gmv; DROP TABLE dwd.fact_orders");
        req.setAdHocMetrics(List.of(evil));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> compiler.compileQuery(req, null, Map.of(), LocalDate.of(2026, 11, 2)));
    }

    @Test
    void testDataAppPersistenceShortLinkAndSqlHistory() throws Exception {
        com.minidmp.api.DataAppController appCtrl = new com.minidmp.api.DataAppController(metaJdbc, new ObjectMapper());
        appCtrl.ensureTables();

        Map<String, Object> saved = appCtrl.saveApp(Map.of(
                "id", "app_test_m63",
                "name", "华东渠道分析",
                "modelCode", "sm_orders",
                "chartType", "pivot",
                "rowDims", List.of("region_name"),
                "metrics", List.of("gmv")
        ));
        assertEquals("OK", saved.get("code"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> apps = (List<Map<String, Object>>) ((Map<String, Object>) appCtrl.listApps().get("data")).get("items");
        assertTrue(apps.stream().anyMatch(a -> "app_test_m63".equals(a.get("id"))));

        // 短链创建与还原
        @SuppressWarnings("unchecked")
        Map<String, Object> shareData = (Map<String, Object>) appCtrl.createShortLink(Map.of(
                "modelCode", "sm_orders",
                "rowDims", List.of("region_name"),
                "metrics", List.of("gmv")
        )).get("data");
        String shortCode = String.valueOf(shareData.get("shortCode"));
        assertEquals(8, shortCode.length());
        @SuppressWarnings("unchecked")
        Map<String, Object> resolved = (Map<String, Object>) appCtrl.resolveShortLink(shortCode).get("data");
        assertEquals("sm_orders", resolved.get("modelCode"));

        // SQL 历史记录持久化
        appCtrl.recordSqlHistory(Map.of("dsCode", "ds_local_duckdb", "sql", "SELECT 1", "rowCount", 1, "durationMs", 5));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> hist = (List<Map<String, Object>>) ((Map<String, Object>) appCtrl.listSqlHistory(10).get("data")).get("items");
        assertEquals(1, hist.size());
        assertEquals("SELECT 1", hist.get(0).get("sql"));

        appCtrl.deleteApp("app_test_m63");
        appCtrl.clearSqlHistory();
    }

    @Test
    void testPreAggAdditivitySafetyCheck() throws Exception {
        // 1. 验证可加性公式识别：仅严格 SUM/COUNT 允许走预聚合二次求和
        assertTrue(SemanticSqlCompiler.isStrictlyAdditiveFormula("SUM(t.amount)"));
        assertTrue(SemanticSqlCompiler.isStrictlyAdditiveFormula("COUNT(t.order_id)"));
        assertTrue(!SemanticSqlCompiler.isStrictlyAdditiveFormula("COUNT(DISTINCT t.user_id)"));
        assertTrue(!SemanticSqlCompiler.isStrictlyAdditiveFormula("SUM(t.amount) / NULLIF(COUNT(DISTINCT t.user_id), 0)"));
        assertTrue(!SemanticSqlCompiler.isStrictlyAdditiveFormula("AVG(t.amount)"));

        // 2. 纯可加指标 gmv 命中 DWS 预聚合表
        MetricQueryRequest gmvReq = new MetricQueryRequest();
        gmvReq.setModelCode("sm_orders");
        gmvReq.setDimensions(List.of("region_name"));
        gmvReq.setMetrics(List.of("gmv"));
        gmvReq.setStartDate("2026-11-01");
        gmvReq.setEndDate("2026-11-02");
        CompiledQuery gmvCq = compiler.compileQuery(gmvReq, null, Map.of(), LocalDate.of(2026, 11, 2));
        assertEquals("dws.dws_orders_1d", gmvCq.hitPreAgg(), "纯可加指标 gmv 应命中预聚合表");

        // 3. 含非可加去重指标 uv 时必须跳过预聚合，直接回源事实表计算精确去重值
        MetricQueryRequest uvReq = new MetricQueryRequest();
        uvReq.setModelCode("sm_orders");
        uvReq.setDimensions(List.of("region_name"));
        uvReq.setMetrics(List.of("gmv", "uv"));
        uvReq.setStartDate("2026-11-01");
        uvReq.setEndDate("2026-11-02");
        uvReq.setSorts(List.of(new SortSpec("gmv", "DESC")));
        CompiledQuery uvCq = compiler.compileQuery(uvReq, null, Map.of(), LocalDate.of(2026, 11, 2));
        assertNull(uvCq.hitPreAgg(), "含 COUNT(DISTINCT) 指标必须跳过预聚合避免二次求和失真");
        List<Map<String, Object>> uvRows = execDuck(uvCq.sql());
        assertEquals("华东区", uvRows.get(0).get("region_name"));
        assertEquals(2L, ((Number) uvRows.get(0).get("uv")).longValue());

        // 4. 含比率指标 aov 时同样跳过预聚合并返回精确客单价
        MetricQueryRequest aovReq = new MetricQueryRequest();
        aovReq.setModelCode("sm_orders");
        aovReq.setDimensions(List.of("region_name"));
        aovReq.setMetrics(List.of("aov"));
        aovReq.setStartDate("2026-11-01");
        aovReq.setEndDate("2026-11-02");
        aovReq.setSorts(List.of(new SortSpec("aov", "DESC")));
        CompiledQuery aovCq = compiler.compileQuery(aovReq, null, Map.of(), LocalDate.of(2026, 11, 2));
        assertNull(aovCq.hitPreAgg(), "含除法比率指标必须跳过预聚合");
        List<Map<String, Object>> aovRows = execDuck(aovCq.sql());
        Map<String, Object> eastAov = aovRows.stream()
                .filter(r -> "华东区".equals(r.get("region_name"))).findFirst().orElseThrow();
        assertEquals(225.0, ((Number) eastAov.get("aov")).doubleValue(), 0.01);
    }

    @Test
    void testModelDefaultFilterAcrossQueryDrillthroughAndDimValues() throws Exception {
        // 1. 校验 default_filter 防注入白名单
        assertEquals("t.channel <> 'Mini'", DataModelService.validateDefaultFilter("  t.channel <> 'Mini'  "));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> DataModelService.validateDefaultFilter("1=1; DROP TABLE dwd.fact_orders"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> DataModelService.validateDefaultFilter("t.channel = 'App' -- comment"));

        // 2. 为 sm_orders 配置模型默认过滤条件，验证基础查询、维度候选值、明细穿透均自动生效
        metaJdbc.update("UPDATE dmp_semantic_model SET default_filter = 't.channel <> ''Mini''' WHERE model_code = 'sm_orders'");
        try {
            MetricQueryRequest req = new MetricQueryRequest();
            req.setModelCode("sm_orders");
            req.setDimensions(List.of("region_name"));
            req.setMetrics(List.of("gmv"));
            req.setStartDate("2026-11-01");
            req.setEndDate("2026-11-02");
            req.setSorts(List.of(new SortSpec("gmv", "DESC")));

            CompiledQuery cq = compiler.compileQuery(req, null, Map.of(), LocalDate.of(2026, 11, 2));
            assertNull(cq.hitPreAgg(), "配置模型默认过滤后应跳过未校验过滤口径的预聚合表");
            assertTrue(cq.sql().contains("(t.channel <> 'Mini')"));

            List<Map<String, Object>> rows = execDuck(cq.sql());
            assertEquals(2, rows.size(), "默认过滤应自动剔除 Mini 渠道所属的华南区");
            assertTrue(rows.stream().noneMatch(r -> "华南区".equals(r.get("region_name"))));

            // 维度候选值查询同样自动带入默认过滤
            String dimSql = compiler.compileDimensionValuesSql(
                    "sm_orders", "channel", req, null, 50, null, Map.of(), LocalDate.of(2026, 11, 2));
            List<Object> channels = execDuck(dimSql).stream().map(r -> r.get("val")).toList();
            assertEquals(List.of("App", "Web"), channels);

            // 明细穿透查询同样自动带入默认过滤
            String drillSql = compiler.compileDrillthroughSql(req, null, Map.of(), LocalDate.of(2026, 11, 2));
            List<Map<String, Object>> drillRows = execDuck(drillSql);
            assertEquals(4, drillRows.size(), "穿透明细应剔除 Mini 渠道的 1 条记录，剩余 4 条");
            assertTrue(drillRows.stream().noneMatch(r -> "Mini".equals(r.get("channel"))));
        } finally {
            metaJdbc.update("UPDATE dmp_semantic_model SET default_filter = '' WHERE model_code = 'sm_orders'");
        }
    }

    @Test
    void testSymbolicMetricReferencesMultiHopCycleDetectionAndAdHocUnifiedSyntax() throws Exception {
        // 1. 静态单测：提取 {{metric}} 符号引用 + 多跳展开 + 自引用/循环依赖拦截
        assertEquals(List.of("gmv", "uv"),
                SemanticSqlCompiler.extractMetricReferences("{{gmv}} / NULLIF({{uv}}, 0)"));

        Map<String, String> cyclic = Map.of(
                "m_a", "{{m_b}} + 1",
                "m_b", "{{m_a}} * 2"
        );
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> SemanticSqlCompiler.resolveMetricFormula("m_a", cyclic),
                "循环依赖 m_a -> m_b -> m_a 必须抛出异常");

        Map<String, String> selfCyclic = Map.of("m_self", "{{m_self}} + 1");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> SemanticSqlCompiler.resolveMetricFormula("m_self", selfCyclic),
                "自引用指标必须抛出异常");

        // 2. 端到端多跳符号指标编译与 DuckDB 执行：sym_arpu -> (gmv, uv)，sym_arpu_tax -> sym_arpu
        metaJdbc.update("INSERT INTO dmp_metric_definition VALUES (101, 'sm_orders', 'sym_arpu', '{{gmv}} / NULLIF({{uv}}, 0)', 'published')");
        metaJdbc.update("INSERT INTO dmp_metric_definition VALUES (102, 'sm_orders', 'sym_arpu_tax', '{{sym_arpu}} * 1.1', 'published')");
        try {
            MetricQueryRequest req = new MetricQueryRequest();
            req.setModelCode("sm_orders");
            req.setDimensions(List.of("region_name"));
            req.setMetrics(List.of("sym_arpu", "sym_arpu_tax"));
            req.setStartDate("2026-11-01");
            req.setEndDate("2026-11-02");
            req.setSorts(List.of(new SortSpec("sym_arpu", "DESC")));

            // 临时计算字段也使用统一的 {{sym_arpu}} 语法，验证多跳展开
            MetricQueryRequest.AdHocMetricSpec doubleArpu = new MetricQueryRequest.AdHocMetricSpec();
            doubleArpu.setCode("double_arpu");
            doubleArpu.setLabel("双倍人均消费");
            doubleArpu.setExpr("{{sym_arpu}} * 2");
            req.setAdHocMetrics(List.of(doubleArpu));

            CompiledQuery cq = compiler.compileQuery(req, null, Map.of(), LocalDate.of(2026, 11, 2));
            assertNull(cq.hitPreAgg(), "符号展开后的非可加指标必须跳过预聚合");
            assertTrue(!cq.sql().contains("{{"), "编译后的 SQL 中不应残留 {{}} 占位符");

            List<Map<String, Object>> rows = execDuck(cq.sql());
            Map<String, Object> east = rows.stream()
                    .filter(r -> "华东区".equals(r.get("region_name"))).findFirst().orElseThrow();
            assertEquals(225.0, ((Number) east.get("sym_arpu")).doubleValue(), 0.01);
            assertEquals(247.5, ((Number) east.get("sym_arpu_tax")).doubleValue(), 0.01);
            assertEquals(450.0, ((Number) east.get("double_arpu")).doubleValue(), 0.01);
        } finally {
            metaJdbc.update("DELETE FROM dmp_metric_definition WHERE id IN (101, 102)");
        }
    }

    @Test
    void testMetricToMetricLineageExtractionFromSymbolicRefs() {
        // 验证 MetricLineageExtractor 能从 {{metric_code}} 符号引用提取完整的 metric -> metric 血缘边
        metaJdbc.execute("ALTER TABLE dmp_metric_definition ADD COLUMN IF NOT EXISTS metric_name VARCHAR(128)");
        metaJdbc.execute("ALTER TABLE dmp_metric_definition ADD COLUMN IF NOT EXISTS metric_type VARCHAR(32)");
        metaJdbc.execute("ALTER TABLE dmp_metric_definition ADD COLUMN IF NOT EXISTS depends_on TEXT");

        metaJdbc.update("INSERT INTO dmp_metric_definition (id, model_code, metric_code, metric_name, metric_type, formula_expr, depends_on, status) " +
                "VALUES (201, 'sm_orders', 'sym_arpu', '符号人均消费', 'COMPOSITE', '{{gmv}} / NULLIF({{uv}}, 0)', '[\"gmv\",\"uv\"]', 'published')");
        metaJdbc.update("INSERT INTO dmp_metric_definition (id, model_code, metric_code, metric_name, metric_type, formula_expr, depends_on, status) " +
                "VALUES (202, 'sm_orders', 'sym_arpu_plus', '含税人均消费', 'COMPOSITE', '{{sym_arpu}} * 1.1', '[\"sym_arpu\"]', 'published')");
        try {
            com.minidmp.governance.lineage.MetricLineageExtractor extractor =
                    new com.minidmp.governance.lineage.MetricLineageExtractor(metaJdbc);
            List<com.minidmp.governance.lineage.LineageEdgeRecord> edges = extractor.extract();

            assertTrue(edges.stream().anyMatch(e ->
                    "metric:gmv".equals(e.upstreamId()) && "metric:sym_arpu".equals(e.downstreamId())
                            && "METRIC_DERIVE".equals(e.transformType())));
            assertTrue(edges.stream().anyMatch(e ->
                    "metric:uv".equals(e.upstreamId()) && "metric:sym_arpu".equals(e.downstreamId())
                            && "METRIC_DERIVE".equals(e.transformType())));
            assertTrue(edges.stream().anyMatch(e ->
                    "metric:sym_arpu".equals(e.upstreamId()) && "metric:sym_arpu_plus".equals(e.downstreamId())
                            && "METRIC_DERIVE".equals(e.transformType())));
        } finally {
            metaJdbc.update("DELETE FROM dmp_metric_definition WHERE id IN (201, 202)");
        }
    }

    @Test
    void testJoinPruningSnowflakeTransitiveAndRuntimeFanoutWarning() throws Exception {
        // 创建雪花两级维表（dim_city -> dim_province）与 1:N 订单标签维表（dim_order_tags）
        try (Statement st = duckConn.createStatement()) {
            st.execute("CREATE OR REPLACE TABLE dwd.dim_city (city VARCHAR, province_code VARCHAR)");
            st.execute("INSERT INTO dwd.dim_city VALUES ('上海','SH'), ('杭州','ZJ'), ('北京','BJ'), ('深圳','GD')");
            st.execute("CREATE OR REPLACE TABLE dwd.dim_province (province_code VARCHAR, province_name VARCHAR)");
            st.execute("INSERT INTO dwd.dim_province VALUES ('SH','上海市'), ('ZJ','浙江省'), ('BJ','北京市'), ('GD','广东省')");
            st.execute("CREATE OR REPLACE TABLE dwd.dim_order_tags (order_id INT, tag_name VARCHAR)");
            st.execute("INSERT INTO dwd.dim_order_tags VALUES (1,'大促'), (1,'VIP'), (2,'复购'), (4,'大促')");
        }

        String origPreAggs = metaJdbc.queryForObject("SELECT pre_aggs_cfg FROM dmp_semantic_model WHERE model_code = 'sm_orders'", String.class);
        String snowflakeJoins = """
                [
                  {"name":"d_city","type":"LEFT","cardinality":"N:1","leftAlias":"t","table":"dwd.dim_city","on":"t.city = d_city.city"},
                  {"name":"d_province","type":"LEFT","cardinality":"N:1","leftAlias":"d_city","table":"dwd.dim_province","on":"d_city.province_code = d_province.province_code"},
                  {"name":"d_tags","type":"LEFT","cardinality":"1:N","leftAlias":"t","table":"dwd.dim_order_tags","on":"t.order_id = d_tags.order_id"}
                ]""";
        metaJdbc.update("UPDATE dmp_semantic_model SET joins_cfg = ?, pre_aggs_cfg = '[]' WHERE model_code = 'sm_orders'", snowflakeJoins);
        metaJdbc.update("INSERT INTO dmp_dimension VALUES (301, 'sm_orders', 'province_name', 'd_province.province_name', false)");
        metaJdbc.update("INSERT INTO dmp_dimension VALUES (302, 'sm_orders', 'order_tag', 'd_tags.tag_name', false)");
        try {
            // Case A: 仅查询事实表字段 region_name + gmv -> 3 张未使用的 LEFT JOIN 全部裁剪，且无扇出告警
            MetricQueryRequest reqA = new MetricQueryRequest();
            reqA.setModelCode("sm_orders");
            reqA.setDimensions(List.of("region_name"));
            reqA.setMetrics(List.of("gmv"));
            reqA.setStartDate("2026-11-01");
            reqA.setEndDate("2026-11-02");
            CompiledQuery cqA = compiler.compileQuery(reqA, null, Map.of(), LocalDate.of(2026, 11, 2));
            assertEquals(List.of("d_city", "d_province", "d_tags"), cqA.prunedJoins());
            assertTrue(!cqA.sql().contains("LEFT JOIN"), "未引用的 LEFT JOIN 应被全部裁剪");
            assertTrue(cqA.warnings().isEmpty(), "1:N 维表已裁剪时不应触发扇出告警");

            // Case B: 查询雪花第二跳维度 province_name -> 自动保留 d_city 与 d_province，裁剪 d_tags，并可在 DuckDB 精确执行
            MetricQueryRequest reqB = new MetricQueryRequest();
            reqB.setModelCode("sm_orders");
            reqB.setDimensions(List.of("province_name"));
            reqB.setMetrics(List.of("gmv"));
            reqB.setStartDate("2026-11-01");
            reqB.setEndDate("2026-11-02");
            reqB.setSorts(List.of(new SortSpec("gmv", "DESC")));
            CompiledQuery cqB = compiler.compileQuery(reqB, null, Map.of(), LocalDate.of(2026, 11, 2));
            assertEquals(List.of("d_tags"), cqB.prunedJoins());
            assertTrue(cqB.sql().contains("LEFT JOIN dwd.dim_city d_city"));
            assertTrue(cqB.sql().contains("LEFT JOIN dwd.dim_province d_province"));
            assertTrue(!cqB.sql().contains("dim_order_tags"));
            assertTrue(cqB.warnings().isEmpty());
            List<Map<String, Object>> provRows = execDuck(cqB.sql());
            Map<Object, Double> provGmv = new LinkedHashMap<>();
            for (Map<String, Object> r : provRows) {
                provGmv.put(r.get("province_name"), ((Number) r.get("gmv")).doubleValue());
            }
            assertEquals(300.0, provGmv.get("上海市"), 0.01);
            assertEquals(300.0, provGmv.get("北京市"), 0.01);
            assertEquals(150.0, provGmv.get("浙江省"), 0.01);

            // Case C: 查询 1:N 维表字段 order_tag + 可加指标 gmv -> 保留 d_tags，裁剪 d_city/d_province，并触发运行态扇出告警
            MetricQueryRequest reqC = new MetricQueryRequest();
            reqC.setModelCode("sm_orders");
            reqC.setDimensions(List.of("order_tag"));
            reqC.setMetrics(List.of("gmv"));
            reqC.setStartDate("2026-11-01");
            reqC.setEndDate("2026-11-02");
            CompiledQuery cqC = compiler.compileQuery(reqC, null, Map.of(), LocalDate.of(2026, 11, 2));
            assertEquals(List.of("d_city", "d_province"), cqC.prunedJoins());
            assertEquals(1, cqC.warnings().size());
            assertTrue(cqC.warnings().get(0).contains("d_tags") && cqC.warnings().get(0).contains("1:N"));

            // Case D: 查询 1:N 维表字段 order_tag + 非可加去重指标 uv -> 不触发可加指标扇出告警
            MetricQueryRequest reqD = new MetricQueryRequest();
            reqD.setModelCode("sm_orders");
            reqD.setDimensions(List.of("order_tag"));
            reqD.setMetrics(List.of("uv"));
            reqD.setStartDate("2026-11-01");
            reqD.setEndDate("2026-11-02");
            CompiledQuery cqD = compiler.compileQuery(reqD, null, Map.of(), LocalDate.of(2026, 11, 2));
            assertTrue(cqD.warnings().isEmpty(), "非可加去重指标 uv 不应触发可加扇出告警");
        } finally {
            metaJdbc.update("DELETE FROM dmp_dimension WHERE id IN (301, 302)");
            metaJdbc.update("UPDATE dmp_semantic_model SET joins_cfg = '[]', pre_aggs_cfg = ? WHERE model_code = 'sm_orders'", origPreAggs);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testModelHealthDiagnostics() {
        DataModelService svc = new DataModelService(metaJdbc, new ObjectMapper(), null, null);

        // 1. 健康模型：score = 100, status = HEALTHY
        Map<String, Object> healthy = svc.computeModelHealth(
                Map.of("model_code", "sm_orders", "time_column", "pay_date"),
                List.of(Map.of("name", "d_city", "cardinality", "N:1", "leftAlias", "t", "table", "dwd.dim_city")),
                List.of(Map.of("dim_code", "region_name"), Map.of("dim_code", "city")),
                List.of(Map.of("targetTable", "dws.dws_orders_1d", "metrics", List.of("gmv")))
        );
        assertEquals(100, healthy.get("score"));
        assertEquals("HEALTHY", healthy.get("status"));
        assertTrue(((List<?>) healthy.get("issues")).isEmpty());

        // 2. 异常模型：含 1:N 扇出风险 + 雪花引用顺序错误 + 预聚合包含非可加指标 uv
        Map<String, Object> risky = svc.computeModelHealth(
                Map.of("model_code", "sm_orders", "time_column", "pay_date"),
                List.of(
                        Map.of("name", "d_tags", "cardinality", "1:N", "leftAlias", "t", "table", "dwd.dim_tags"),
                        Map.of("name", "d_leaf", "cardinality", "N:1", "leftAlias", "d_missing", "table", "dwd.dim_leaf")
                ),
                List.of(Map.of("dim_code", "region_name")),
                List.of(Map.of("targetTable", "dws.dws_bad", "metrics", List.of("gmv", "uv")))
        );
        assertEquals("ERROR", risky.get("status"));
        List<Map<String, Object>> issues = (List<Map<String, Object>>) risky.get("issues");
        assertTrue(issues.stream().anyMatch(i -> "FANOUT_JOIN".equals(i.get("code"))));
        assertTrue(issues.stream().anyMatch(i -> "BROKEN_SNOWFLAKE_REF".equals(i.get("code"))));
        assertTrue(issues.stream().anyMatch(i -> "PREAGG_NON_ADDITIVE".equals(i.get("code"))));
    }

    private static FilterNode leaf(String dim, String op, List<String> values) {
        FilterNode n = new FilterNode();
        n.setDim(dim);
        n.setOp(op);
        n.setValues(values);
        return n;
    }

    private static FilterNode group(String logic, List<FilterNode> children) {
        FilterNode n = new FilterNode();
        n.setLogic(logic);
        n.setChildren(children);
        return n;
    }
}
