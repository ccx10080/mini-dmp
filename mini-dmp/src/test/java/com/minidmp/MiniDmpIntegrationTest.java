package com.minidmp;

import com.minidmp.cluster.ClusterMonitorService;
import com.minidmp.cluster.TokenBucketRateLimiter;
import com.minidmp.datasource.DatasourceService;
import com.minidmp.cdc.CdcEngineService;
import com.minidmp.env.EnvironmentContext;
import com.minidmp.env.EnvironmentService;
import com.minidmp.etl.EtlMdiService;
import com.minidmp.etl.EtlModels;
import com.minidmp.etl.EtlTransformService;
import com.minidmp.etl.EtlUnitTestService;
import com.minidmp.engine.DuckDbQueryEngine;
import com.minidmp.governance.DqcRuleEngine;
import com.minidmp.governance.LineageParserService;
import com.minidmp.semantic.MetricLifecycleService;
import com.minidmp.semantic.SemanticSqlCompiler;
import com.minidmp.semantic.SemanticYamlLoaderService;
import com.minidmp.semantic.model.CompiledQuery;
import com.minidmp.semantic.model.MetricDefinitionRequest;
import com.minidmp.semantic.model.MetricQueryRequest;
import com.minidmp.scheduler.AlertNotificationService;
import com.minidmp.sync.DataIntegrationService;
import com.minidmp.workflow.DataCleanExecutor;
import com.minidmp.workflow.WorkflowDagEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:dmp_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "mini-dmp.duckdb.db-path=/tmp/dmp_ut_dw.duckdb",
        "mini-dmp.hazelcast.cluster-name=mini-dmp-it-cluster"
})
class MiniDmpIntegrationTest {

    @Autowired
    private DatasourceService datasourceService;

    @Autowired
    private LineageParserService lineageParserService;

    @Autowired
    private DqcRuleEngine dqcRuleEngine;

    @Autowired
    private SemanticSqlCompiler sqlCompiler;

    @Autowired
    private SemanticYamlLoaderService yamlLoaderService;

    @Autowired
    private MetricLifecycleService metricLifecycleService;

    @Autowired
    private DuckDbQueryEngine duckDbQueryEngine;

    @Autowired
    private DataIntegrationService dataIntegrationService;

    @Autowired
    private DataCleanExecutor dataCleanExecutor;

    @Autowired
    private WorkflowDagEngine workflowDagEngine;

    @Autowired
    private JdbcTemplate metaJdbc;

    @Autowired
    private ClusterMonitorService clusterMonitorService;

    @Autowired
    private EtlTransformService etlTransformService;

    @Autowired
    private EtlUnitTestService etlUnitTestService;

    @Autowired
    private AlertNotificationService alertNotificationService;

    @Autowired
    private EtlMdiService etlMdiService;

    @Autowired
    private EnvironmentService environmentService;

    @Autowired
    private CdcEngineService cdcEngineService;

    @BeforeEach
    void isolateLocalDuckDbDatasource() {
        metaJdbc.update(
                "UPDATE dmp_datasource SET connection_cfg = ? WHERE code = 'ds_local_duckdb'",
                "{\"jdbcUrl\":\"jdbc:duckdb:/tmp/dmp_ut_dw.duckdb\"}");
    }

    @Test
    void testDatasourceProbe() {
        Map<String, Object> probe = datasourceService.probeByCode("ds_local_duckdb");
        assertEquals(true, probe.get("success"));
    }

    @Test
    void testColumnLineageAndImpact() {
        String sql = "SELECT t.pay_date, s.region_name, SUM(t.pay_amt) AS pay_amount " +
                "FROM dwd.dwd_trade_order_detail t LEFT JOIN dim.dim_store s ON t.store_id = s.store_id GROUP BY 1, 2";
        Map<String, Object> reg = lineageParserService.parseAndPersist(sql, "dws.dws_trade_order_1d", "ut_job");
        assertNotNull(reg.get("columnEdges"));
        Map<String, Object> impact = lineageParserService.traceImpact("dwd.dwd_trade_order_detail.pay_amt", "DOWNSTREAM", 2);
        assertTrue(impact.get("nodes").toString().contains("dws.dws_trade_order_1d.pay_amount"));
    }

    @Test
    void testDqcRulesPassOnSampleWarehouse() {
        List<Map<String, Object>> results = dqcRuleEngine.runRulesForTable(1L);
        assertFalse(results.isEmpty());
        assertTrue(results.stream().allMatch(r -> "PASSED".equals(r.get("status"))));
    }

    @Test
    void testRlsAndClsSqlCompilation() {
        MetricQueryRequest req = new MetricQueryRequest();
        req.setModelCode("sm_trade_order");
        req.setDimensions(List.of("region_name"));
        req.setMetrics(List.of("pay_amount"));

        String rlsSql = sqlCompiler.compile(req, "regional_manager", Map.of("region", "华东区"));
        assertTrue(rlsSql.contains("d_store.region_name = '华东区'"), "RLS predicate should be injected: " + rlsSql);

        String clsSql = sqlCompiler.compile(req, "guest", Map.of());
        assertTrue(clsSql.contains("CONCAT(LEFT(CAST(d_store.region_name AS VARCHAR), 1), '***')"),
                "CLS mask expression should be applied: " + clsSql);
    }

    @Test
    void testYamlHotReloadAndMetricVersioning() {
        Map<String, Object> summary = yamlLoaderService.reloadAll();
        assertTrue(((Number) summary.get("modelsLoaded")).intValue() >= 1);
        assertTrue(((Number) summary.get("metricsLoaded")).intValue() >= 3);

        MetricDefinitionRequest req = new MetricDefinitionRequest();
        req.setMetricCode("ut_test_gmv");
        req.setMetricName("测试GMV");
        req.setMetricType("ATOMIC");
        req.setDomainCode("trade");
        req.setModelCode("sm_trade_order");
        req.setFormulaExpr("SUM(t.pay_amt)");
        req.setStatus("draft");
        req.setChangeLog("v1 init");

        Map<String, Object> v1 = metricLifecycleService.saveMetric(req, "ut");
        assertEquals(1, ((Number) v1.get("current_version")).intValue());

        req.setFormulaExpr("SUM(t.pay_amt) * 1.1");
        req.setChangeLog("v2 adjust");
        Map<String, Object> v2 = metricLifecycleService.saveMetric(req, "ut");
        assertEquals(2, ((Number) v2.get("current_version")).intValue());

        Map<String, Object> rolledBack = metricLifecycleService.rollback("ut_test_gmv", 1, "ut");
        assertEquals(3, ((Number) rolledBack.get("current_version")).intValue());
        assertEquals("SUM(t.pay_amt)", rolledBack.get("formula_expr"));
    }

    @Test
    void testPreAggQueryRewriteAndTimeGranularityAndYoY() {
        // 1. 严格可加指标（pay_amount）按月上卷应命中 DWS 预聚合表
        MetricQueryRequest preAggReq = new MetricQueryRequest();
        preAggReq.setModelCode("sm_trade_order");
        preAggReq.setDimensions(List.of("pay_date", "region_name"));
        preAggReq.setMetrics(List.of("pay_amount"));
        preAggReq.setTimeGranularity("month");

        CompiledQuery compiled = sqlCompiler.compileQuery(preAggReq, null, Map.of());
        assertEquals("dws.dws_trade_order_1d", compiled.hitPreAgg());
        assertTrue(compiled.sql().contains("DATE_TRUNC('month', pay_date)"));
        List<Map<String, Object>> preAggRows = duckDbQueryEngine.executeQuery(compiled.sql());
        assertFalse(preAggRows.isEmpty());

        // 2. 包含非可加指标（paid_order_cnt = COUNT(DISTINCT t.order_id)）时应自动回退明细表防止二次聚合失真
        MetricQueryRequest nonAddReq = new MetricQueryRequest();
        nonAddReq.setModelCode("sm_trade_order");
        nonAddReq.setDimensions(List.of("pay_date", "region_name"));
        nonAddReq.setMetrics(List.of("pay_amount", "paid_order_cnt"));
        nonAddReq.setTimeGranularity("month");

        CompiledQuery nonAddCompiled = sqlCompiler.compileQuery(nonAddReq, null, Map.of());
        assertNull(nonAddCompiled.hitPreAgg());
        List<Map<String, Object>> nonAddRows = duckDbQueryEngine.executeQuery(nonAddCompiled.sql());
        assertFalse(nonAddRows.isEmpty());

        MetricQueryRequest yoyReq = new MetricQueryRequest();
        yoyReq.setModelCode("sm_trade_order");
        yoyReq.setDimensions(List.of("region_name"));
        yoyReq.setMetrics(List.of("pay_amount"));
        yoyReq.setStartDate("2026-11-01");
        yoyReq.setEndDate("2026-11-30");
        yoyReq.setCompareType("YOY");

        CompiledQuery yoyCompiled = sqlCompiler.compileQuery(yoyReq, null, Map.of());
        assertTrue(yoyCompiled.sql().contains("WITH curr_period AS"));
        assertTrue(yoyCompiled.sql().contains("pay_amount_growth_rate"));
        List<Map<String, Object>> yoyRows = duckDbQueryEngine.executeQuery(yoyCompiled.sql());
        assertFalse(yoyRows.isEmpty());
    }

    @Test
    void testHighSpeedSyncEngineWithDuckDbAppender() {
        // FULL 模式写入本地 DuckDB 自动启用 DuckDBAppender
        Map<String, Object> shareRes = dataIntegrationService.executeTask("share_trade_summary", "UT");
        assertEquals("SUCCESS", shareRes.get("status"));
        assertEquals(true, shareRes.get("usedDuckDbAppender"));
        assertTrue(((Number) shareRes.get("writtenRows")).longValue() > 0);

        // UPSERT 模式支持主键去重与水位线推进
        Map<String, Object> ingestRes = dataIntegrationService.executeTask("ingest_order_ods", "UT");
        assertEquals("SUCCESS", ingestRes.get("status"));
        assertTrue(((Number) ingestRes.get("writtenRows")).longValue() >= 6);
        assertNotNull(ingestRes.get("newWatermark"));
    }

    @Test
    void testVisualDataCleanAndDirtyQuarantine() {
        duckDbQueryEngine.executeUpdate("CREATE SCHEMA IF NOT EXISTS ods");
        duckDbQueryEngine.executeUpdate(
                "CREATE OR REPLACE TABLE ods.ut_raw_orders (order_id VARCHAR, pay_amt DOUBLE); " +
                "INSERT INTO ods.ut_raw_orders VALUES " +
                "('O1', 100.0), ('O1', 100.0), ('O2', 250.0), ('O3', -50.0), (NULL, 80.0);");

        Map<String, Object> cfg = Map.of(
                "sourceTable", "ods.ut_raw_orders",
                "targetTable", "dwd.ut_clean_orders",
                "dirtyTable", "ods.ut_orders_dirty",
                "dedupKey", "order_id",
                "rules", List.of(
                        Map.of("type", "NOT_NULL", "column", "order_id", "value", ""),
                        Map.of("type", "NON_NEGATIVE", "column", "pay_amt", "value", "")
                )
        );
        Map<String, Object> res = dataCleanExecutor.execute(cfg);
        assertEquals(2L, ((Number) res.get("cleanRows")).longValue(), "O1(deduped) & O2 should pass");
        assertEquals(2L, ((Number) res.get("dirtyRows")).longValue(), "O3(-50) & NULL should be quarantined");

        List<Map<String, Object>> dirtyRows = duckDbQueryEngine.executeQuery("SELECT _dirty_reason FROM ods.ut_orders_dirty");
        assertEquals(2, dirtyRows.size());
        assertTrue(dirtyRows.stream().allMatch(r -> r.get("_dirty_reason") != null && !String.valueOf(r.get("_dirty_reason")).isBlank()));
    }

    @Test
    void testWorkflowDagFullExecution() {
        metaJdbc.update("UPDATE dmp_sync_task SET last_watermark = NULL WHERE task_code = 'ingest_order_ods'");
        Map<String, Object> res = workflowDagEngine.executeWorkflow("wf_trade_daily", "UT");
        assertEquals("SUCCESS", res.get("status"), "Default 5-node DAG workflow should succeed: " + res.get("logs"));
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> states = (Map<String, Map<String, Object>>) res.get("nodeStates");
        assertEquals(5, states.size());
        assertTrue(states.values().stream().allMatch(s -> "SUCCESS".equals(s.get("status")) && s.get("executedNode") != null));
    }

    @Test
    void testClusterMonitorAndRateLimitAndDrainProtection() throws Exception {
        Map<String, Object> overview = clusterMonitorService.getClusterOverview();
        assertTrue(((Number) overview.get("totalNodes")).intValue() >= 1);
        assertTrue(((Number) overview.get("healthyNodes")).intValue() >= 1);

        // 令牌桶限速验证
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(100, 0);
        long t0 = System.currentTimeMillis();
        limiter.acquire(100, 1024);
        limiter.acquire(25, 256);
        assertTrue(System.currentTimeMillis() - t0 >= 150, "Rate limiter should throttle burst beyond 100 rows/s");

        // 排空保护与恢复验证
        String nodeId = clusterMonitorService.localNodeId();
        try {
            clusterMonitorService.setNodeDraining(nodeId, true);
            assertThrows(IllegalStateException.class, () -> clusterMonitorService.selectBestMember());
        } finally {
            clusterMonitorService.setNodeDraining(nodeId, false);
        }
        assertNotNull(clusterMonitorService.selectBestMember());
    }

    @Test
    void testKettleEtlTransformPreviewAndExecution() {
        List<Map<String, Object>> list = etlTransformService.listTransforms();
        assertFalse(list.isEmpty());
        Map<String, Object> seeded = list.stream()
                .filter(t -> "etl_order_enriched".equals(t.get("transform_code")))
                .findFirst().orElseThrow();
        @SuppressWarnings("unchecked")
        Map<String, Object> graph = (Map<String, Object>) seeded.get("graph");

        // 1. 字段沿连线自动向下游传递推导
        Map<String, EtlModels.NodeSchema> schemas = etlTransformService.inferSchema(graph);
        assertFalse(schemas.get("s1").outputFields().isEmpty());
        assertTrue(schemas.get("s4").outputFields().stream().anyMatch(f -> "net_amt".equals(f.name())));

        // 2. 单步前 50 行实时预览（验证公式列 net_amt 与渠道值映射 channel_name）
        EtlModels.PreviewResult preview = etlTransformService.previewStep(graph, "s4", 50);
        assertFalse(preview.rows().isEmpty());
        assertTrue(preview.columns().contains("net_amt"));
        assertTrue(preview.columns().contains("channel_name"));

        // 3. 全量运行（验证写入目标表 + Step Metrics）
        Map<String, Object> runRes = etlTransformService.executeTransform("etl_order_enriched", "UT");
        assertEquals("SUCCESS", runRes.get("status"), "ETL transform should succeed: " + runRes.get("message"));
        assertTrue(((Number) runRes.get("totalWrittenRows")).longValue() > 0);
        List<Map<String, Object>> outRows = duckDbQueryEngine.executeQuery("SELECT net_amt, channel_name FROM dwd.dwd_etl_order_enriched");
        assertFalse(outRows.isEmpty());
    }

    @Test
    void testKettlePhase2EltPushdownLookupParquetAndReplay() {
        // 1. DuckDB ELT 下推（表输入 → 过滤 → 维表关联 dim_store → 公式 → 表输出）
        Map<String, Object> eltGraph = Map.of(
                "nodes", List.of(
                        Map.of("id", "n1", "type", "TABLE_INPUT", "title", "订单输入", "x", 40, "y", 80,
                                "cfg", Map.of("datasourceCode", "ds_local_duckdb", "tableName", "dwd.dwd_trade_order_detail")),
                        Map.of("id", "n2", "type", "FILTER_ROWS", "title", "过滤正金额", "x", 280, "y", 80,
                                "cfg", Map.of("logic", "AND", "conditions", List.of(
                                        Map.of("field", "pay_amt", "op", ">", "value", "0")
                                ))),
                        Map.of("id", "n3", "type", "STREAM_LOOKUP", "title", "门店维表关联", "x", 520, "y", 80,
                                "cfg", Map.of("datasourceCode", "ds_local_duckdb", "lookupTable", "dim.dim_store",
                                        "streamKey", "store_id", "lookupKey", "store_id",
                                        "returnFields", List.of(Map.of("sourceField", "region_name", "targetField", "store_region", "defaultValue", "未知区域")))),
                        Map.of("id", "n4", "type", "FORMULA", "title", "计算税后净额", "x", 760, "y", 80,
                                "cfg", Map.of("formulas", List.of(
                                        Map.of("targetField", "net_amt", "op", "MUL", "fieldA", "pay_amt", "param", "0.94")
                                ))),
                        Map.of("id", "n5", "type", "TABLE_OUTPUT", "title", "下推落表", "x", 1000, "y", 80,
                                "cfg", Map.of("datasourceCode", "ds_local_duckdb", "targetTable", "dwd.dwd_etl_p2_elt", "writeMode", "FULL"))
                ),
                "edges", List.of(
                        Map.of("from", "n1", "to", "n2", "hopType", "MAIN"),
                        Map.of("from", "n2", "to", "n3", "hopType", "MAIN"),
                        Map.of("from", "n3", "to", "n4", "hopType", "MAIN"),
                        Map.of("from", "n4", "to", "n5", "hopType", "MAIN")
                )
        );

        Map<String, Object> compiled = etlTransformService.compilePushdownSql(eltGraph);
        assertEquals(true, compiled.get("eligible"), "ELT graph should be eligible: " + compiled.get("reason"));
        assertTrue(String.valueOf(compiled.get("executeSql")).contains("LEFT JOIN dim.dim_store"));

        etlTransformService.saveTransform(Map.of(
                "transformCode", "etl_p2_elt_test",
                "transformName", "二期ELT下推测试",
                "runConfig", "DUCKDB_ELT",
                "graph", eltGraph
        ));
        Map<String, Object> eltRun = etlTransformService.executeTransform("etl_p2_elt_test", "UT");
        assertEquals("SUCCESS", eltRun.get("status"), "ELT run failed: " + eltRun.get("message"));
        assertEquals("DUCKDB_ELT", eltRun.get("engineUsed"));
        assertFalse(String.valueOf(eltRun.get("compiledSql")).isBlank());
        List<Map<String, Object>> eltRows = duckDbQueryEngine.executeQuery("SELECT store_region, net_amt FROM dwd.dwd_etl_p2_elt");
        assertFalse(eltRows.isEmpty());
        assertNotNull(eltRows.get(0).get("store_region"));

        // 2. Parquet 文件输出 + 文件输入单步预览
        String parquetPath = "/tmp/mini-dmp-etl-p2-test.parquet";
        Map<String, Object> fileOutGraph = Map.of(
                "nodes", List.of(
                        Map.of("id", "f1", "type", "TABLE_INPUT", "title", "读ELT结果", "x", 40, "y", 80,
                                "cfg", Map.of("datasourceCode", "ds_local_duckdb", "tableName", "dwd.dwd_etl_p2_elt")),
                        Map.of("id", "f2", "type", "FILE_OUTPUT", "title", "导出Parquet", "x", 300, "y", 80,
                                "cfg", Map.of("filePath", parquetPath, "format", "PARQUET"))
                ),
                "edges", List.of(Map.of("from", "f1", "to", "f2", "hopType", "MAIN"))
        );
        etlTransformService.saveTransform(Map.of(
                "transformCode", "etl_p2_parquet_test",
                "transformName", "二期Parquet测试",
                "runConfig", "LOCAL_STREAM",
                "graph", fileOutGraph
        ));
        Map<String, Object> pqRun = etlTransformService.executeTransform("etl_p2_parquet_test", "UT");
        assertEquals("SUCCESS", pqRun.get("status"), "Parquet export failed: " + pqRun.get("message"));

        Map<String, Object> fileInGraph = Map.of(
                "nodes", List.of(
                        Map.of("id", "r1", "type", "FILE_INPUT", "title", "读Parquet", "x", 40, "y", 80,
                                "cfg", Map.of("filePath", parquetPath, "format", "PARQUET"))
                ),
                "edges", List.of()
        );
        EtlModels.PreviewResult pqPreview = etlTransformService.previewStep(fileInGraph, "r1", 10);
        assertFalse(pqPreview.rows().isEmpty());
        assertTrue(pqPreview.columns().contains("store_region"));

        // 3. 历史回放日志持久化校验
        List<Map<String, Object>> logs = etlTransformService.listLogs("etl_p2_elt_test", 5);
        assertFalse(logs.isEmpty());
        assertEquals("DUCKDB_ELT", logs.get(0).get("engine_used"));
        assertNotNull(logs.get(0).get("stepMetrics"));
    }

    @Test
    void testKettleCanvasUnitTestAndGoldenDiff() {
        // 1. 运行预置黄金数据集用例（不连库纯内存执行，4 行输入 -> 过滤掉负金额和已取消 -> 2 行精确匹配）
        List<Map<String, Object>> tests = etlUnitTestService.listUnitTests("etl_order_enriched");
        assertFalse(tests.isEmpty());
        Map<String, Object> passRes = etlUnitTestService.runUnitTest("ut_order_enriched_golden", null);
        assertEquals(true, passRes.get("passed"), "Seeded golden test should pass: " + passRes.get("diffs"));
        assertEquals(2, ((Number) passRes.get("actualCount")).intValue());

        // 2. 构造一个期望值不匹配的用例，验证精确捕获字段级 VALUE_MISMATCH Diff
        etlUnitTestService.saveUnitTest(Map.of(
                "testCode", "ut_order_mismatch_check",
                "testName", "故意偏差测试Diff捕获",
                "transformCode", "etl_order_enriched",
                "inputStepId", "s1",
                "mockInput", List.of(Map.of("order_id", "M1", "pay_amt", 100.0, "order_status", "PAID", "channel_code", "APP")),
                "assertStepId", "s5",
                "goldenOutput", List.of(Map.of("order_id", "M1", "channel_name", "移动App", "net_amt", 99.99)),
                "compareColumns", "order_id,channel_name,net_amt"
        ));
        Map<String, Object> failRes = etlUnitTestService.runUnitTest("ut_order_mismatch_check", null);
        assertEquals(false, failRes.get("passed"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diffs = (List<Map<String, Object>>) failRes.get("diffs");
        assertEquals(1, diffs.size());
        assertEquals("net_amt", diffs.get(0).get("column"));
        assertEquals("VALUE_MISMATCH", diffs.get(0).get("diffType"));
        etlUnitTestService.deleteUnitTest("ut_order_mismatch_check");
    }

    @Test
    void testWorkflowRetryBackfillAndAlertWebhook() {
        metaJdbc.update("UPDATE dmp_sync_task SET last_watermark = NULL WHERE task_code = 'ingest_order_ods'");
        Map<String, Object> bf = workflowDagEngine.backfillWorkflow("wf_trade_daily", "2026-12-01", "2026-12-02", true);
        assertEquals(2L, ((Number) bf.get("totalDays")).longValue());
        assertEquals(2, ((Number) bf.get("successDays")).intValue());

        workflowDagEngine.saveWorkflow(Map.of(
                "workflowCode", "wf_ut_retry_alert",
                "workflowName", "重试与告警测试流",
                "maxRetries", 1,
                "retryIntervalSec", 0,
                "dag", Map.of(
                        "nodes", List.of(Map.of("id", "bad1", "type", "SQL_ETL", "title", "故意失败SQL", "x", 40, "y", 60,
                                "cfg", Map.of("sql", "SELECT * FROM non_existent_table_xyz_999", "targetTable", ""))),
                        "edges", List.of()
                )
        ));
        Map<String, Object> failRun = workflowDagEngine.executeWorkflow("wf_ut_retry_alert", "UT");
        assertEquals("FAILED", failRun.get("status"));
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> states = (Map<String, Map<String, Object>>) failRun.get("nodeStates");
        assertEquals(2, ((Number) states.get("bad1").get("attempts")).intValue(), "Should attempt initial + 1 retry = 2 times");

        List<Map<String, Object>> alertLogs = alertNotificationService.listAlertLogs(10);
        assertTrue(alertLogs.stream().anyMatch(a -> "wf_ut_retry_alert".equals(a.get("source_code"))), "Failure alert should be logged");
        workflowDagEngine.deleteWorkflow("wf_ut_retry_alert");
    }

    @Test
    void testEtlMetadataInjectionBatchExecution() {
        List<Map<String, Object>> jobs = etlMdiService.listMdiJobs();
        assertFalse(jobs.isEmpty());
        Map<String, Object> res = etlMdiService.executeMdiJob("mdi_channel_split_batch");
        assertEquals("SUCCESS", res.get("status"), "MDI batch job should succeed: " + res.get("results"));
        assertEquals(2, ((Number) res.get("successTables")).intValue());
        List<Map<String, Object>> highRows = duckDbQueryEngine.executeQuery("SELECT * FROM dwd.dwd_mdi_orders_high");
        assertFalse(highRows.isEmpty());
    }

    @Test
    void testEtlSupplementaryOperatorsHttpJsonUnion() {
        // 1. HTTP_INPUT (mock://orders_dirty) -> JSON_EXTRACT (含嵌套路径+数组下标+脏JSON路由) -> TABLE_OUTPUT
        Map<String, Object> httpJsonGraph = Map.of(
                "nodes", List.of(
                        Map.of("id", "h1", "type", "HTTP_INPUT", "title", "API订单输入", "x", 40, "y", 80,
                                "cfg", Map.of("url", "mock://orders_dirty", "method", "GET")),
                        Map.of("id", "j1", "type", "JSON_EXTRACT", "title", "展开订单JSON", "x", 320, "y", 80,
                                "cfg", Map.of("sourceField", "payload_json", "extractions", List.of(
                                        Map.of("path", "customer.city", "targetField", "city", "defaultValue", "UNKNOWN"),
                                        Map.of("path", "items.0.sku", "targetField", "first_sku", "defaultValue", "")
                                ))),
                        Map.of("id", "o1", "type", "TABLE_OUTPUT", "title", "正常落表", "x", 600, "y", 60,
                                "cfg", Map.of("datasourceCode", "ds_local_duckdb", "targetTable", "dwd.dwd_etl_http_json", "writeMode", "FULL")),
                        Map.of("id", "e1", "type", "ERROR_OUTPUT", "title", "脏JSON隔离", "x", 600, "y", 200,
                                "cfg", Map.of("datasourceCode", "ds_local_duckdb", "targetTable", "ods.ods_etl_json_err", "writeMode", "FULL"))
                ),
                "edges", List.of(
                        Map.of("from", "h1", "to", "j1", "hopType", "MAIN"),
                        Map.of("from", "j1", "to", "o1", "hopType", "MAIN"),
                        Map.of("from", "j1", "to", "e1", "hopType", "ERROR")
                )
        );
        // 验证字段传播
        Map<String, EtlModels.NodeSchema> schemas = etlTransformService.inferSchema(httpJsonGraph);
        assertTrue(schemas.get("h1").outputFields().stream().anyMatch(f -> "payload_json".equals(f.name())));
        assertTrue(schemas.get("j1").outputFields().stream().anyMatch(f -> "city".equals(f.name())));
        assertTrue(schemas.get("j1").outputFields().stream().anyMatch(f -> "first_sku".equals(f.name())));

        // 验证执行与脏 JSON 隔离
        Map<String, Object> run1 = etlTransformService.executeAdHocGraph("etl_order_enriched", "UT", httpJsonGraph);
        assertEquals("SUCCESS", run1.get("status"), "HTTP+JSON run failed: " + run1.get("message"));
        assertEquals(2L, ((Number) run1.get("totalWrittenRows")).longValue());
        assertEquals(1L, ((Number) run1.get("totalErrorRows")).longValue());
        List<Map<String, Object>> parsedRows = duckDbQueryEngine.executeQuery("SELECT order_id, city, first_sku FROM dwd.dwd_etl_http_json ORDER BY order_id");
        assertEquals(2, parsedRows.size());
        assertEquals("Shanghai", parsedRows.get(0).get("city"));
        assertEquals("SKU-101", parsedRows.get(0).get("first_sku"));

        // 2. UNION_STREAMS：合并两个 HTTP_INPUT 分支写入同一张 DuckDB 表
        Map<String, Object> unionGraph = Map.of(
                "nodes", List.of(
                        Map.of("id", "in_a", "type", "HTTP_INPUT", "title", "渠道A流", "x", 40, "y", 40,
                                "cfg", Map.of("url", "mock://orders", "method", "GET")),
                        Map.of("id", "in_b", "type", "HTTP_INPUT", "title", "渠道B流", "x", 40, "y", 200,
                                "cfg", Map.of("url", "mock://orders_dirty", "method", "GET")),
                        Map.of("id", "u1", "type", "UNION_STREAMS", "title", "多流合并", "x", 340, "y", 120,
                                "cfg", Map.of("mode", "UNION_ALL")),
                        Map.of("id", "out_u", "type", "TABLE_OUTPUT", "title", "合并落表", "x", 620, "y", 120,
                                "cfg", Map.of("datasourceCode", "ds_local_duckdb", "targetTable", "dwd.dwd_etl_union_test", "writeMode", "FULL"))
                ),
                "edges", List.of(
                        Map.of("from", "in_a", "to", "u1", "hopType", "MAIN"),
                        Map.of("from", "in_b", "to", "u1", "hopType", "MAIN"),
                        Map.of("from", "u1", "to", "out_u", "hopType", "MAIN")
                )
        );
        Map<String, Object> run2 = etlTransformService.executeAdHocGraph("etl_order_enriched", "UT", unionGraph);
        assertEquals("SUCCESS", run2.get("status"), "UNION_STREAMS run failed: " + run2.get("message"));
        assertEquals(6L, ((Number) run2.get("totalWrittenRows")).longValue());
        List<Map<String, Object>> unionRows = duckDbQueryEngine.executeQuery("SELECT COUNT(*) AS cnt FROM dwd.dwd_etl_union_test");
        assertEquals(6L, ((Number) unionRows.get(0).get("cnt")).longValue());
    }

    @Test
    void testMultiEnvironmentIsolationAndPromotion() {
        // 1. 预置 DEV / TEST / PROD 环境校验
        List<Map<String, Object>> envs = environmentService.listEnvironments();
        assertEquals(3, envs.size());
        assertEquals("dev_", environmentService.getEnvironment("DEV").get("schema_prefix"));
        assertEquals("test_", environmentService.getEnvironment("TEST").get("schema_prefix"));
        assertEquals("", environmentService.getEnvironment("PROD").get("schema_prefix"));

        // 2. 在 DEV 环境下执行 etl_order_enriched，验证输出自动隔离至 dev_dwd.dwd_etl_order_enriched
        try {
            EnvironmentContext.setEnv("DEV");
            Map<String, Object> devRun = etlTransformService.executeTransform("etl_order_enriched", "UT_DEV");
            assertEquals("SUCCESS", devRun.get("status"));
            assertEquals("DEV", devRun.get("envCode"));
        } finally {
            EnvironmentContext.clear();
        }
        List<Map<String, Object>> devRows = duckDbQueryEngine.executeQuery("SELECT COUNT(*) AS cnt FROM dev_dwd.dwd_etl_order_enriched");
        assertTrue(((Number) devRows.get(0).get("cnt")).longValue() > 0);

        // 3. 跨环境发布 DEV -> TEST 生成快照 v1，修改描述后一键回滚验证恢复
        Map<String, Object> promoted = environmentService.promoteAsset(Map.of(
                "assetType", "ETL_TRANSFORM",
                "assetCode", "etl_order_enriched",
                "fromEnv", "DEV",
                "toEnv", "TEST",
                "changeNote", "首次发布到测试环境"
        ));
        Long releaseId = ((Number) promoted.get("id")).longValue();
        assertEquals("TEST", promoted.get("to_env"));

        String origDesc = String.valueOf(metaJdbc.queryForObject(
                "SELECT description FROM dmp_etl_transform WHERE transform_code = 'etl_order_enriched'", String.class));
        metaJdbc.update("UPDATE dmp_etl_transform SET description = 'TEMP_MODIFIED_DESC' WHERE transform_code = 'etl_order_enriched'");
        environmentService.rollbackRelease(releaseId);
        String restoredDesc = String.valueOf(metaJdbc.queryForObject(
                "SELECT description FROM dmp_etl_transform WHERE transform_code = 'etl_order_enriched'", String.class));
        assertEquals(origDesc, restoredDesc);
    }

    @Test
    void testOracleRealTimeCdcCaptureAndMirror() {
        // 1. 预置 Oracle LogMiner 演示通道校验
        List<Map<String, Object>> streams = cdcEngineService.listStreams();
        assertTrue(streams.stream().anyMatch(s -> "cdc_oracle_trade_orders".equals(s.get("stream_code"))));

        // 2. 连续执行 2 次拉取（第 1 轮 2 条 INSERT，第 2 轮 1 INSERT + 1 UPDATE + 1 DELETE），验证 SCN 推进与 DuckDB 实时镜像表
        Map<String, Object> p1 = cdcEngineService.pollOnce("cdc_oracle_trade_orders");
        assertEquals(2, ((Number) p1.get("capturedCount")).intValue());
        assertEquals(2L, ((Number) p1.get("inserts")).longValue());
        String scn1 = String.valueOf(p1.get("newOffset"));

        Map<String, Object> p2 = cdcEngineService.pollOnce("cdc_oracle_trade_orders");
        assertEquals(3, ((Number) p2.get("capturedCount")).intValue());
        assertEquals(1L, ((Number) p2.get("inserts")).longValue());
        assertEquals(1L, ((Number) p2.get("updates")).longValue());
        assertEquals(1L, ((Number) p2.get("deletes")).longValue());
        assertTrue(Long.parseLong(String.valueOf(p2.get("newOffset"))) > Long.parseLong(scn1));

        // 3. 验证 DuckDB 镜像表：ORA-1001 已被 UPDATE 为 COMPLETED，ORA-1002 已被 DELETE，ORA-1003 为新 INSERT
        List<Map<String, Object>> mirror = duckDbQueryEngine.executeQuery(
                "SELECT order_id, order_status, pay_amt FROM ods.ods_cdc_oracle_orders ORDER BY order_id");
        assertEquals(2, mirror.size());
        assertEquals("ORA-1001", mirror.get(0).get("order_id"));
        assertEquals("COMPLETED", mirror.get(0).get("order_status"));
        assertEquals("ORA-1003", mirror.get(1).get("order_id"));

        // 4. 验证实时变更事件日志与 Oracle LogMiner 指引
        List<Map<String, Object>> events = cdcEngineService.listEvents("cdc_oracle_trade_orders", 10);
        assertTrue(events.size() >= 5);
        assertTrue(String.valueOf(cdcEngineService.getOracleGuide().get("setupSql")).contains("SUPPLEMENTAL LOG DATA"));
    }
}
