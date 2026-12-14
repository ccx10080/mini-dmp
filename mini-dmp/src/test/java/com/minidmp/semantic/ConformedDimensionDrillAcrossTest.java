package com.minidmp.semantic;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.minidmp.engine.DuckDbQueryEngine;
import com.minidmp.semantic.model.DrillAcrossQueryRequest;
import com.minidmp.semantic.model.MetricDefinitionRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 全局一致性维度注册 + 跨模型指标 Drill-Across（钻透）联合查询端到端测试。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:dmp_conformed_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "mini-dmp.duckdb.db-path=/tmp/dmp_conformed_dw.duckdb",
        "mini-dmp.hazelcast.cluster-name=mini-dmp-conformed",
        "spring.main.allow-bean-definition-overriding=true"
})
@Import(ConformedDimensionDrillAcrossTest.NoSocketHazelcastConfig.class)
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class})
class ConformedDimensionDrillAcrossTest {

    @TestConfiguration
    static class NoSocketHazelcastConfig {
        @Bean(name = "hazelcastInstance")
        HazelcastInstance hazelcastInstance() {
            Map<String, IMap<?, ?>> maps = new ConcurrentHashMap<>();
            return (HazelcastInstance) Proxy.newProxyInstance(
                    HazelcastInstance.class.getClassLoader(),
                    new Class<?>[]{HazelcastInstance.class},
                    (proxy, method, args) -> {
                        if ("getName".equals(method.getName())) return "test-no-socket";
                        if ("toString".equals(method.getName())) return "StubHazelcastInstance";
                        if ("getMap".equals(method.getName()) && args != null && args.length == 1) {
                            return maps.computeIfAbsent(String.valueOf(args[0]), k -> createStubIMap());
                        }
                        if (method.getReturnType() == boolean.class) return false;
                        if (method.getReturnType() == int.class) return 0;
                        if (method.getReturnType() == long.class) return 0L;
                        return null;
                    }
            );
        }

        private static IMap<?, ?> createStubIMap() {
            Map<Object, Object> backing = new ConcurrentHashMap<>();
            return (IMap<?, ?>) Proxy.newProxyInstance(
                    IMap.class.getClassLoader(),
                    new Class<?>[]{IMap.class},
                    (proxy, method, args) -> {
                        String name = method.getName();
                        if ("clear".equals(name)) { backing.clear(); return null; }
                        if ("get".equals(name) && args != null && args.length == 1) return backing.get(args[0]);
                        if ("put".equals(name) && args != null && args.length >= 2) return backing.put(args[0], args[1]);
                        if ("remove".equals(name) && args != null && args.length == 1) return backing.remove(args[0]);
                        if ("size".equals(name)) return backing.size();
                        if ("isEmpty".equals(name)) return backing.isEmpty();
                        if ("containsKey".equals(name) && args != null && args.length == 1) return backing.containsKey(args[0]);
                        if (method.getReturnType() == boolean.class) return false;
                        if (method.getReturnType() == int.class) return 0;
                        if (method.getReturnType() == long.class) return 0L;
                        return null;
                    }
            );
        }
    }

    @Autowired
    private ConformedDimensionService conformedDimensionService;

    @Autowired
    private DataModelService dataModelService;

    @Autowired
    private MetricLifecycleService metricLifecycleService;

    @Autowired
    private DuckDbQueryEngine duckDbQueryEngine;

    @Autowired
    private JdbcTemplate metaJdbc;

    @Test
    @SuppressWarnings("unchecked")
    void endToEndConformedDimensionsAndCrossModelDrillAcross() {
        // 1. 验证内置全局一致性维度种子数据与 CRUD + 引用删除保护
        List<Map<String, Object>> initialList = conformedDimensionService.listConformedDimensions();
        assertTrue(initialList.stream().anyMatch(d -> "cd_biz_date".equals(d.get("conformed_code"))));
        assertTrue(initialList.stream().anyMatch(d -> "cd_region".equals(d.get("conformed_code"))));
        assertTrue(initialList.stream().anyMatch(d -> "cd_channel".equals(d.get("conformed_code"))));

        Map<String, Object> customDim = conformedDimensionService.saveConformedDimension(Map.of(
                "conformedCode", "cd_campaign_test",
                "conformedName", "营销活动测试维度",
                "dataType", "STRING",
                "description", "用于端到端测试的自定义一致性维度"
        ), "tester");
        assertEquals("cd_campaign_test", customDim.get("conformed_code"));

        // 已被 sm_trade_order 绑定的 cd_channel 不允许直接删除
        assertThrows(IllegalStateException.class, () -> conformedDimensionService.deleteConformedDimension("cd_channel"));
        // 未绑定的自定义维度可正常删除
        conformedDimensionService.deleteConformedDimension("cd_campaign_test");

        // 2. 在 DuckDB 中构建第二张独立事实表（流量主题表），覆盖不同日期与渠道（包含仅流量表有的渠道 WECHAT）
        duckDbQueryEngine.executeUpdate("CREATE SCHEMA IF NOT EXISTS dwd");
        duckDbQueryEngine.executeUpdate(
                "CREATE OR REPLACE TABLE dwd.dwd_traffic_drill_test (" +
                "visit_date DATE, region_name VARCHAR, traffic_channel VARCHAR, pv BIGINT, uv BIGINT)");
        duckDbQueryEngine.executeUpdate(
                "INSERT INTO dwd.dwd_traffic_drill_test VALUES " +
                "(DATE '2025-05-01', '华东', 'IOS', 1200, 300), " +
                "(DATE '2025-05-01', '华东', 'ANDROID', 800, 220), " +
                "(DATE '2025-05-01', '华北', 'WECHAT', 500, 150)");

        // 注册对应物理表资产到元数据
        metaJdbc.update(
                "MERGE INTO dmp_table_asset (datasource_id, db_name, schema_name, table_name, layer, domain_code, cn_name, tech_owner) " +
                "KEY (datasource_id, db_name, schema_name, table_name) " +
                "VALUES (1, 'dmp_dw', 'dwd', 'dwd_traffic_drill_test', 'DWD', 'traffic', '流量日明细测试表', 'data_team')");
        Long trafficTableId = metaJdbc.queryForObject(
                "SELECT id FROM dmp_table_asset WHERE schema_name = 'dwd' AND table_name = 'dwd_traffic_drill_test'",
                Long.class);

        try {
            // 3. 创建第二个语义模型 sm_traffic_drill_test，并将其本地维度绑定到相同的全局一致性维度
            dataModelService.saveModel(Map.of(
                    "modelCode", "sm_traffic_drill_test",
                    "modelName", "流量日明细模型(测试)",
                    "domainCode", "traffic",
                    "primaryTableId", trafficTableId,
                    "timeColumn", "visit_date",
                    "joins", List.of(),
                    "preAggs", List.of(),
                    "dimensions", List.of(
                            Map.of("dimCode", "visit_date_t", "dimName", "访问日期", "conformedCode", "cd_biz_date",
                                    "sqlExpr", "t.visit_date", "dataType", "DATE", "isTimeDim", true),
                            Map.of("dimCode", "traffic_region_t", "dimName", "访问大区", "conformedCode", "cd_region",
                                    "sqlExpr", "t.region_name", "dataType", "STRING", "isTimeDim", false),
                            Map.of("dimCode", "traffic_channel_t", "dimName", "流量渠道", "conformedCode", "cd_channel",
                                    "sqlExpr", "t.traffic_channel", "dataType", "STRING", "isTimeDim", false)
                    )
            ));

            // 注册该模型下的已发布指标 total_pv_t
            MetricDefinitionRequest pvReq = new MetricDefinitionRequest();
            pvReq.setMetricCode("total_pv_t");
            pvReq.setMetricName("测试总PV");
            pvReq.setMetricType("ATOMIC");
            pvReq.setDomainCode("traffic");
            pvReq.setModelCode("sm_traffic_drill_test");
            pvReq.setAggType("SUM");
            pvReq.setFormulaExpr("SUM(t.pv)");
            pvReq.setUnit("次");
            pvReq.setBizCaliber("测试流量表的页面浏览总次数");
            pvReq.setTechOwner("data_team");
            pvReq.setBizOwner("biz_ops");
            pvReq.setStatus("published");
            metricLifecycleService.saveMetric(pvReq, "tester");

            // 4. 验证跨模型公共一致性维度交集发现
            Map<String, Object> commonRes = conformedDimensionService.getCommonDimensionsForMetrics(
                    List.of("pay_amount", "total_pv_t"));
            assertEquals(true, commonRes.get("crossModel"));
            List<Map<String, Object>> commonDims = (List<Map<String, Object>>) commonRes.get("commonDimensions");
            List<String> commonCodes = commonDims.stream().map(d -> String.valueOf(d.get("conformedCode"))).toList();
            assertTrue(commonCodes.containsAll(List.of("cd_biz_date", "cd_region", "cd_channel")));

            // 5. 执行跨模型 Drill-Across 联合查询（按 cd_channel 聚合对比 pay_amount 与 total_pv_t）
            DrillAcrossQueryRequest daReq = new DrillAcrossQueryRequest();
            daReq.setMetricCodes(List.of("pay_amount", "total_pv_t"));
            daReq.setConformedDims(List.of("cd_channel"));
            daReq.setOrderBy("cd_channel");
            daReq.setOrderDir("ASC");

            Map<String, Object> daRes = conformedDimensionService.executeDrillAcross(daReq, null, Map.of());
            Map<String, Object> meta = (Map<String, Object>) daRes.get("meta");
            String compiledSql = String.valueOf(meta.get("compiledSql"));
            assertTrue(compiledSql.contains("FULL OUTER JOIN"), "跨模型查询必须使用 FULL OUTER JOIN 拼出逻辑宽表");
            assertTrue(compiledSql.contains("COALESCE("), "跨模型维度列必须使用 COALESCE 对齐");
            assertEquals(true, meta.get("crossModel"));

            List<Map<String, Object>> rows = (List<Map<String, Object>>) daRes.get("rows");
            assertFalse(rows.isEmpty(), "跨模型 Drill-Across 查询应返回数据行");
            // 仅存在于流量表的 WECHAT 渠道也应通过 FULL OUTER JOIN 保留，且 total_pv_t = 500
            Map<String, Object> wechatRow = rows.stream()
                    .filter(r -> "WECHAT".equals(String.valueOf(r.get("cd_channel"))))
                    .findFirst()
                    .orElse(null);
            assertNotNull(wechatRow, "FULL OUTER JOIN 应保留仅在流量模型中存在的 WECHAT 渠道");
            assertEquals(500L, ((Number) wechatRow.get("total_pv_t")).longValue());

            // 6. 验证按一致性维度过滤下推到各模型子查询
            DrillAcrossQueryRequest filteredReq = new DrillAcrossQueryRequest();
            filteredReq.setMetricCodes(List.of("pay_amount", "total_pv_t"));
            filteredReq.setConformedDims(List.of("cd_region", "cd_channel"));
            filteredReq.setFilters(Map.of("cd_region", "华东"));
            Map<String, Object> filteredRes = conformedDimensionService.executeDrillAcross(filteredReq, null, Map.of());
            List<Map<String, Object>> filteredRows = (List<Map<String, Object>>) filteredRes.get("rows");
            assertFalse(filteredRows.isEmpty());
            assertTrue(filteredRows.stream().allMatch(r -> "华东".equals(String.valueOf(r.get("cd_region")))));
        } finally {
            // 清理测试数据
            metaJdbc.update("DELETE FROM dmp_metric_version WHERE metric_id IN (SELECT id FROM dmp_metric_definition WHERE metric_code = 'total_pv_t')");
            metaJdbc.update("DELETE FROM dmp_metric_definition WHERE metric_code = 'total_pv_t'");
            dataModelService.deleteModel("sm_traffic_drill_test");
            duckDbQueryEngine.executeUpdate("DROP TABLE IF EXISTS dwd.dwd_traffic_drill_test");
        }
    }
}
