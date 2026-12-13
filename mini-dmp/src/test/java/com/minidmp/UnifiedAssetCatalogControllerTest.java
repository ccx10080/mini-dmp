package com.minidmp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.api.UnifiedAssetCatalogController;
import com.minidmp.metadata.AssetGovernanceEnrichmentService;
import com.minidmp.metadata.AssetMarketplaceService;
import com.minidmp.metadata.catalog.AssetCatalogProvider;
import com.minidmp.metadata.catalog.AssetRelationResolver;
import com.minidmp.metadata.catalog.UnifiedAssetCatalogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class UnifiedAssetCatalogControllerTest {

    private JdbcTemplate jdbc;
    private UnifiedAssetCatalogController controller;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:unified_catalog_test_" + System.nanoTime() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
                "sa",
                ""
        );
        this.jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE dmp_datasource (id BIGINT PRIMARY KEY, code VARCHAR(64), name VARCHAR(128))");
        jdbc.execute("""
                CREATE TABLE dmp_table_asset (
                    id BIGINT PRIMARY KEY, datasource_id BIGINT, db_name VARCHAR(64),
                    schema_name VARCHAR(64), table_name VARCHAR(128), layer VARCHAR(16),
                    domain_code VARCHAR(64), cn_name VARCHAR(128), description TEXT,
                    row_count BIGINT, storage_bytes BIGINT, tech_owner VARCHAR(64),
                    biz_owner VARCHAR(64), updated_at VARCHAR(32)
                )""");
        jdbc.execute("CREATE TABLE dmp_column_asset (id BIGINT PRIMARY KEY, table_id BIGINT, column_name VARCHAR(64))");
        jdbc.execute("CREATE TABLE dmp_dqc_rule (id BIGINT PRIMARY KEY, table_id BIGINT, rule_name VARCHAR(64))");
        jdbc.execute("""
                CREATE TABLE dmp_semantic_model (
                    id BIGINT PRIMARY KEY, model_code VARCHAR(64), model_name VARCHAR(128),
                    domain_code VARCHAR(64), primary_table_id BIGINT, time_column VARCHAR(64),
                    status VARCHAR(16), owner VARCHAR(64), updated_at VARCHAR(32)
                )""");
        jdbc.execute("""
                CREATE TABLE dmp_metric_definition (
                    id BIGINT PRIMARY KEY, metric_code VARCHAR(64), metric_name VARCHAR(128),
                    metric_type VARCHAR(16), domain_code VARCHAR(64), model_code VARCHAR(64),
                    agg_type VARCHAR(32), formula_expr TEXT, unit VARCHAR(32), biz_caliber TEXT,
                    tech_owner VARCHAR(64), biz_owner VARCHAR(64), current_version INT,
                    status VARCHAR(16), updated_at VARCHAR(32)
                )""");
        jdbc.execute("""
                CREATE TABLE dmp_data_api (
                    api_id VARCHAR(64) PRIMARY KEY, api_code VARCHAR(64), api_name VARCHAR(128),
                    group_name VARCHAR(64), api_path VARCHAR(128), http_method VARCHAR(16),
                    source_mode VARCHAR(24), model_code VARCHAR(64), sql_template TEXT,
                    status VARCHAR(16), version_no INT, description TEXT, owner VARCHAR(64),
                    updated_at VARCHAR(32)
                )""");
        jdbc.execute("""
                CREATE TABLE dmp_dashboard (
                    dashboard_id VARCHAR(64) PRIMARY KEY, short_code VARCHAR(16), name VARCHAR(128),
                    description TEXT, folder VARCHAR(64), status VARCHAR(16), version_no INT,
                    owner VARCHAR(64), updated_at VARCHAR(32)
                )""");
        jdbc.execute("""
                CREATE TABLE dmp_report_template (
                    report_id VARCHAR(64) PRIMARY KEY, short_code VARCHAR(16), name VARCHAR(128),
                    org_name VARCHAR(128), description TEXT, category VARCHAR(64), status VARCHAR(16),
                    draft_version INT, published_version INT, owner VARCHAR(64), updated_at VARCHAR(32)
                )""");

        jdbc.update("INSERT INTO dmp_datasource VALUES (1, 'ds_local_duckdb', '本地 DuckDB')");
        jdbc.update("INSERT INTO dmp_table_asset VALUES (10, 1, 'dw', 'dws', 'dws_trade_order_1d', 'DWS', 'trade', '交易日汇总宽表', '按日汇总 GMV 与订单量', 12000, 102400, 'alice', 'bob', '2026-12-12 10:00:00')");
        jdbc.update("INSERT INTO dmp_column_asset VALUES (1, 10, 'pay_amount'), (2, 10, 'region_name')");
        jdbc.update("INSERT INTO dmp_dqc_rule VALUES (1, 10, '非空校验')");
        jdbc.update("INSERT INTO dmp_semantic_model VALUES (20, 'sm_trade_order', '交易订单模型', 'trade', 10, 'pay_date', 'published', 'alice', '2026-12-12 10:00:00')");
        jdbc.update("INSERT INTO dmp_metric_definition VALUES (30, 'pay_amount', '成交额 GMV', 'atomic', 'trade', 'sm_trade_order', 'SUM', 'SUM(pay_amount)', '元', '已支付订单总成交额', 'alice', 'bob', 2, 'published', '2026-12-12 10:00:00')");
        jdbc.update("INSERT INTO dmp_data_api VALUES ('api_1', 'trade_gmv', '大区 GMV 开放 API', 'trade', '/trade/region-gmv', 'BOTH', 'SEMANTIC', 'sm_trade_order', '', 'PUBLISHED', 1, '查询各大区 GMV', 'data_team', '2026-12-12 10:00:00')");
        jdbc.update("INSERT INTO dmp_dashboard VALUES ('dash_1', 'd001', '核心交易 GMV 经营看板', '每日经营分析', 'trade', 'PUBLISHED', 3, 'analyst', '2026-12-12 10:00:00')");
        jdbc.update("INSERT INTO dmp_report_template VALUES ('rpt_1', 'r001', '财务月度对账报表', '华东分公司', '月结财务对账', 'finance', 'DRAFT', 1, NULL, 'finance_ops', '2026-12-12 10:00:00')");

        controller = new UnifiedAssetCatalogController(jdbc);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldAggregateAllSixAssetTypesWithFacetsAndRelations() {
        // 1. 全量聚合 6 类资产
        Map<String, Object> all = (Map<String, Object>) controller.searchCatalog(null, "ALL", null, null, null, null, null, null, "admin", false, "DEFAULT").get("data");
        assertEquals(6, ((Number) all.get("total")).intValue());
        Map<String, Integer> typeCounts = (Map<String, Integer>) all.get("typeCounts");
        assertEquals(1, typeCounts.get("TABLE"));
        assertEquals(1, typeCounts.get("METRIC"));
        assertEquals(1, typeCounts.get("MODEL"));
        assertEquals(1, typeCounts.get("API"));
        assertEquals(1, typeCounts.get("DASHBOARD"));
        assertEquals(1, typeCounts.get("REPORT"));

        // 2. 跨类型关键词检索 "GMV" -> 命中表、指标、API、看板
        Map<String, Object> gmvRes = (Map<String, Object>) controller.searchCatalog("GMV", "ALL", null, null, null, null, null, null, "admin", false, "DEFAULT").get("data");
        assertEquals(4, ((Number) gmvRes.get("total")).intValue());

        // 3. 分面过滤：domain=trade + owner=alice -> 命中表、模型、指标
        Map<String, Object> facetRes = (Map<String, Object>) controller.searchCatalog(null, "ALL", "trade", null, null, "alice", null, null, "admin", false, "DEFAULT").get("data");
        assertEquals(3, ((Number) facetRes.get("total")).intValue());

        // 4. 分面过滤：status=DRAFT -> 命中中国式报表
        Map<String, Object> draftRes = (Map<String, Object>) controller.searchCatalog(null, "ALL", null, null, "DRAFT", null, null, null, "admin", false, "DEFAULT").get("data");
        assertEquals(1, ((Number) draftRes.get("total")).intValue());
        List<Map<String, Object>> draftItems = (List<Map<String, Object>>) draftRes.get("items");
        assertEquals("REPORT", draftItems.get(0).get("assetType"));

        // 5. 跨资产关联发现：从物理表出发发现关联模型、指标与开放 API
        Map<String, Object> relRes = (Map<String, Object>) controller.getAssetRelations("urn:dmp:table:dws.dws_trade_order_1d").get("data");
        List<Map<String, Object>> related = (List<Map<String, Object>>) relRes.get("related");
        assertEquals(3, related.size());
        assertTrue(related.stream().anyMatch(r -> "MODEL".equals(r.get("assetType"))));
        assertTrue(related.stream().anyMatch(r -> "METRIC".equals(r.get("assetType"))));
        assertTrue(related.stream().anyMatch(r -> "API".equals(r.get("assetType"))));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldSupportGlossaryBindingsTagsAndAssetCertificationFacets() {
        // 1. 验证预置业务术语表与初始化绑定
        List<Map<String, Object>> terms = (List<Map<String, Object>>)
                ((Map<String, Object>) controller.listGlossary(null, null).get("data")).get("items");
        assertTrue(terms.size() >= 4);

        // 2. 新建业务术语并绑定至财务报表资产
        Map<String, Object> savedTerm = (Map<String, Object>) controller.saveGlossary(Map.of(
                "termName", "月结对账口径",
                "enName", "Monthly Reconciliation",
                "category", "财务合规",
                "definition", "财务每月 T+3 完成应收与实收对账的标准口径",
                "synonyms", "月结,对账",
                "owner", "finance_ops"
        )).get("data");
        String termId = String.valueOf(savedTerm.get("termId"));
        controller.saveGlossaryBinding(termId, Map.of(
                "assetUrn", "urn:dmp:report:rpt_1",
                "columnName", "",
                "bound", true
        ));

        // 3. 为财务报表打标并授予 OFFICIAL 官方认证
        controller.saveAssetGovernance(Map.of(
                "assetUrn", "urn:dmp:report:rpt_1",
                "certification", "OFFICIAL",
                "certificationNote", "CFO 办公室审定标准月报",
                "tags", List.of("核心财务", "月结"),
                "steward", "finance_lead"
        ));

        // 4. 验证按认证状态与标签分面过滤 + 术语绑定回显
        Map<String, Object> certRes = (Map<String, Object>) controller.searchCatalog(null, "ALL", null, null, null, null, "OFFICIAL", null, "admin", false, "DEFAULT").get("data");
        List<Map<String, Object>> certItems = (List<Map<String, Object>>) certRes.get("items");
        assertTrue(certItems.stream().anyMatch(i -> "urn:dmp:report:rpt_1".equals(i.get("urn"))));

        Map<String, Object> tagRes = (Map<String, Object>) controller.searchCatalog(null, "ALL", null, null, null, null, null, "核心财务", "admin", false, "DEFAULT").get("data");
        assertEquals(1, ((Number) tagRes.get("total")).intValue());
        List<Map<String, Object>> tagItems = (List<Map<String, Object>>) tagRes.get("items");
        assertEquals("OFFICIAL", tagItems.get(0).get("certification"));
        List<Map<String, Object>> boundTerms = (List<Map<String, Object>>) tagItems.get(0).get("glossaryTerms");
        assertTrue(boundTerms.stream().anyMatch(t -> termId.equals(t.get("termId"))));

        // 5. 验证删除术语同步清理绑定
        Map<String, Object> delRes = (Map<String, Object>) controller.deleteGlossary(termId).get("data");
        assertEquals(true, delRes.get("deleted"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldSupportMarketplaceFavoritesHeatRankAccessRequestsAndComments() {
        // 1. 服务端收藏切换与仅看收藏过滤
        Map<String, Object> favRes = (Map<String, Object>) controller.toggleFavorite(Map.of(
                "assetUrn", "urn:dmp:dashboard:dash_1",
                "userId", "admin"
        )).get("data");
        assertEquals(true, favRes.get("favorited"));

        Map<String, Object> favCatalog = (Map<String, Object>) controller.searchCatalog(
                null, "ALL", null, null, null, null, null, null, "admin", true, "HOT").get("data");
        List<Map<String, Object>> favItems = (List<Map<String, Object>>) favCatalog.get("items");
        assertTrue(favItems.stream().anyMatch(i -> "urn:dmp:dashboard:dash_1".equals(i.get("urn"))));
        List<Map<String, Object>> hotAssets = (List<Map<String, Object>>) favCatalog.get("hotAssets");
        assertFalse(hotAssets.isEmpty());

        // 2. 浏览计数递增与热度增长
        Map<String, Object> view1 = (Map<String, Object>) controller.recordAssetView(Map.of("assetUrn", "urn:dmp:dashboard:dash_1")).get("data");
        Map<String, Object> view2 = (Map<String, Object>) controller.recordAssetView(Map.of("assetUrn", "urn:dmp:dashboard:dash_1")).get("data");
        assertEquals(((Number) view1.get("viewCount")).intValue() + 1, ((Number) view2.get("viewCount")).intValue());

        // 3. 权限申请单创建与审批通过闭环
        Map<String, Object> req = (Map<String, Object>) controller.createAccessRequest(Map.of(
                "assetUrn", "urn:dmp:report:rpt_1",
                "assetName", "财务月度对账报表",
                "assetType", "REPORT",
                "applicant", "zhangsan",
                "accessLevel", "EXPORT",
                "expireDays", 60,
                "reason", "季度审计需要导出财务月报"
        )).get("data");
        String reqId = String.valueOf(req.get("requestId"));
        assertEquals("PENDING", req.get("status"));

        Map<String, Object> approved = (Map<String, Object>) controller.reviewAccessRequest(reqId, Map.of(
                "action", "APPROVE",
                "reviewer", "finance_lead",
                "reviewComment", "审计用途合规，批准 60 天导出权限"
        )).get("data");
        assertEquals("APPROVED", approved.get("status"));

        // 4. 资产评论发布、查询与删除
        Map<String, Object> cmt = (Map<String, Object>) controller.addAssetComment(Map.of(
                "assetUrn", "urn:dmp:dashboard:dash_1",
                "author", "analyst",
                "commentType", "DATA_ISSUE",
                "content", "昨日华北区 GMV 数据延迟 15 分钟已恢复"
        )).get("data");
        String cmtId = String.valueOf(cmt.get("commentId"));
        List<Map<String, Object>> cmtList = (List<Map<String, Object>>)
                ((Map<String, Object>) controller.listAssetComments("urn:dmp:dashboard:dash_1").get("data")).get("items");
        assertTrue(cmtList.stream().anyMatch(c -> cmtId.equals(c.get("commentId"))));

        Map<String, Object> delCmt = (Map<String, Object>) controller.deleteAssetComment(cmtId).get("data");
        assertEquals(true, delCmt.get("deleted"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldProvideGovernanceCockpitOverviewAndLifecycleActions() {
        // 1. 获取治理驾驶舱总览 KPI 与冷热分层统计
        Map<String, Object> overview = (Map<String, Object>) controller.getGovernanceCockpitOverview().get("data");
        Map<String, Object> kpis = (Map<String, Object>) overview.get("kpis");
        assertEquals(6, ((Number) kpis.get("totalAssets")).intValue());
        assertTrue(((Number) kpis.get("healthScore")).intValue() > 0);
        assertEquals(100, ((Number) kpis.get("dqcCoverageRate")).intValue());
        assertEquals(102400L, ((Number) kpis.get("totalStorageBytes")).longValue());

        List<Map<String, Object>> byType = (List<Map<String, Object>>) overview.get("byAssetType");
        assertEquals(6, byType.size());

        // 2. 按僵尸资产条件执行巡检：rpt_1 为 DRAFT 且零访问应命中 ZOMBIE
        Map<String, Object> zombieInsp = (Map<String, Object>) controller.runLifecycleInspection(
                Map.of("tier", "ZOMBIE")).get("data");
        List<Map<String, Object>> zombieItems = (List<Map<String, Object>>) zombieInsp.get("items");
        assertTrue(zombieItems.stream().anyMatch(i -> "urn:dmp:report:rpt_1".equals(i.get("urn"))));

        // 3. 对僵尸资产执行 ARCHIVE 归档处置 -> 状态切为 ARCHIVED 且同步标记 DEPRECATED
        Map<String, Object> arcAction = (Map<String, Object>) controller.applyLifecycleAction(Map.of(
                "assetUrn", "urn:dmp:report:rpt_1",
                "assetName", "财务月度对账报表",
                "assetType", "REPORT",
                "actionType", "ARCHIVE",
                "operator", "data_admin",
                "reason", "长期草稿未发布，执行归档清理"
        )).get("data");
        assertEquals("ARCHIVE", arcAction.get("actionType"));

        Map<String, Object> archivedInsp = (Map<String, Object>) controller.runLifecycleInspection(
                Map.of("tier", "ARCHIVED")).get("data");
        List<Map<String, Object>> archivedItems = (List<Map<String, Object>>) archivedInsp.get("items");
        assertTrue(archivedItems.stream().anyMatch(i -> "urn:dmp:report:rpt_1".equals(i.get("urn"))));

        // 4. 审计日志可回溯
        List<Map<String, Object>> actions = (List<Map<String, Object>>)
                ((Map<String, Object>) controller.listLifecycleActions("urn:dmp:report:rpt_1", 10).get("data")).get("items");
        assertEquals(1, actions.size());
        assertEquals("ARCHIVE", actions.get(0).get("actionType"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldSupportCustomAssetCatalogProviderSpiExtension() {
        AssetGovernanceEnrichmentService enrichment = new AssetGovernanceEnrichmentService(jdbc, new ObjectMapper());
        enrichment.ensureTablesAndSeed();
        AssetMarketplaceService marketplace = new AssetMarketplaceService(jdbc);
        marketplace.ensureTablesAndSeed();
        AssetRelationResolver resolver = new AssetRelationResolver();

        AssetCatalogProvider customNotebookProvider = new AssetCatalogProvider() {
            @Override
            public String assetType() {
                return "NOTEBOOK";
            }

            @Override
            public int order() {
                return 70;
            }

            @Override
            public List<Map<String, Object>> collectAssets() {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("urn", "urn:dmp:notebook:nb_churn");
                item.put("assetType", "NOTEBOOK");
                item.put("assetTypeLabel", "分析 Notebook");
                item.put("name", "客户流失预测 Notebook");
                item.put("code", "nb_churn");
                item.put("subTitle", "Python · 流失预测模型实验");
                item.put("domain", "crm");
                item.put("status", "PUBLISHED");
                item.put("owner", "ds_wang");
                item.put("description", "基于历史交易行为预测高流失风险客户");
                return List.of(item);
            }
        };

        UnifiedAssetCatalogService spiCatalog = new UnifiedAssetCatalogService(
                List.of(customNotebookProvider), enrichment, marketplace, resolver);

        Map<String, Object> searchRes = spiCatalog.searchCatalog(
                "流失", "ALL", null, null, null, null, null, null, "admin", false, "DEFAULT");
        assertEquals(1, ((Number) searchRes.get("total")).intValue());
        Map<String, Integer> typeCounts = (Map<String, Integer>) searchRes.get("typeCounts");
        assertEquals(1, typeCounts.get("NOTEBOOK"));

        enrichment.saveGovernanceMeta(Map.of(
                "assetUrn", "urn:dmp:notebook:nb_churn",
                "certification", "VERIFIED",
                "tags", List.of("机器学习", "流失预测")
        ));
        Map<String, Object> certRes = spiCatalog.searchCatalog(
                null, "NOTEBOOK", null, null, null, null, "VERIFIED", "机器学习", "admin", false, "DEFAULT");
        assertEquals(1, ((Number) certRes.get("total")).intValue());
        List<Map<String, Object>> items = (List<Map<String, Object>>) certRes.get("items");
        assertEquals("urn:dmp:notebook:nb_churn", items.get(0).get("urn"));
    }
}
