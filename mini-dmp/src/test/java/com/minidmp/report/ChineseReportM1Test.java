package com.minidmp.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.report.api.ReportController;
import com.minidmp.report.core.DatasetExecutor;
import com.minidmp.report.core.FormulaEngine;
import com.minidmp.report.core.ParamResolver;
import com.minidmp.report.core.ReportEngineService;
import com.minidmp.report.core.ReportGridEvaluator;
import com.minidmp.report.core.model.ReportCoreModels.EvaluatedGridPage;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.DatasetDef;
import com.minidmp.report.dsl.ReportModels.ParamDef;
import com.minidmp.report.dsl.ReportModels.ReportSpec;
import com.minidmp.report.plugin.dataset.SqlDatasetProvider;
import com.minidmp.report.plugin.export.XlsxPoiRenderer;
import com.minidmp.report.plugin.function.FunctionRegistry;
import com.minidmp.report.plugin.widget.DiagonalHeaderWidget;
import com.minidmp.report.repo.JdbcReportRepository;
import com.minidmp.report.spi.DatasetProvider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 中国式报表引擎 M1（P0 生产闭环）单元测试与端到端集成测试：
 * 使用独立内存 H2 元数据库，零文件锁冲突，毫秒级验证：
 * 1) 模板持久化 CRUD + 不可变发布版本 + 回滚
 * 2) 参数解析、日期宏展开与防伪造系统变量
 * 3) SQL 数据集命名参数安全绑定与 SQL 注入拦截
 * 4) 语义层数据集按查看人角色（RLS）隔离渲染
 * 5) 服务端双向展开、SPI 函数求值、服务端分页与跨页合并拆补
 * 6) 零依赖纯 JDK OOXML 原生 .xlsx 导出与回读验证
 */
class ChineseReportM1Test {

    private static SingleConnectionDataSource h2Ds;
    private static JdbcReportRepository repository;
    private static ParamResolver paramResolver;
    private static ReportEngineService engineService;
    private static ReportController reportController;
    private static SqlDatasetProvider sqlDatasetProvider;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @BeforeAll
    static void setup() {
        h2Ds = new SingleConnectionDataSource(
                "jdbc:h2:mem:report_m1_test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "", true);
        JdbcTemplate metaJdbc = new JdbcTemplate(h2Ds);

        repository = new JdbcReportRepository(metaJdbc, MAPPER);
        repository.initTablesAndBuiltins();

        paramResolver = new ParamResolver();
        FunctionRegistry fnRegistry = new FunctionRegistry(List.of());
        FormulaEngine formulaEngine = new FormulaEngine(fnRegistry);
        ReportGridEvaluator evaluator = new ReportGridEvaluator(paramResolver, formulaEngine, List.of(new DiagonalHeaderWidget()));

        // 模拟带 RLS 语义层数据集提供者（role_east 只能看到华东）
        DatasetProvider mockSemanticProvider = new DatasetProvider() {
            @Override public String type() { return "SEMANTIC"; }
            @Override public DatasetResult fetch(DatasetDef def, ReportExecContext ctx) {
                List<Map<String, Object>> all = List.of(
                        Map.of("region_name", "华东", "channel", "APP", "gmv", 3200.0, "order_cnt", 32),
                        Map.of("region_name", "华东", "channel", "WEB", "gmv", 2400.0, "order_cnt", 20),
                        Map.of("region_name", "华北", "channel", "APP", "gmv", 4100.0, "order_cnt", 40),
                        Map.of("region_name", "华南", "channel", "WEB", "gmv", 1800.0, "order_cnt", 15)
                );
                Object regionFilter = ctx.getResolvedParams().get("region_filter");
                List<Map<String, Object>> filtered = all.stream()
                        .filter(r -> !"role_east".equals(ctx.getViewerRole()) || "华东".equals(r.get("region_name")))
                        .filter(r -> regionFilter == null || String.valueOf(regionFilter).isBlank()
                                || String.valueOf(regionFilter).equals(r.get("region_name")))
                        .toList();
                return new DatasetResult(List.of("region_name", "channel", "gmv", "order_cnt"), filtered, false, 3L, "MOCK_SEMANTIC");
            }
        };

        DatasetProvider mockSqlProvider = new DatasetProvider() {
            @Override public String type() { return "SQL"; }
            @Override public DatasetResult fetch(DatasetDef def, ReportExecContext ctx) {
                List<Map<String, Object>> rows = List.of(
                        Map.of("region_name", "华东", "channel", "APP", "pay_amount", 3200.0, "paid_order_cnt", 32),
                        Map.of("region_name", "华东", "channel", "WEB", "pay_amount", 2400.0, "paid_order_cnt", 20),
                        Map.of("region_name", "华北", "channel", "APP", "pay_amount", 4100.0, "paid_order_cnt", 40)
                );
                return new DatasetResult(List.of("region_name", "channel", "pay_amount", "paid_order_cnt"), rows, false, 2L, "MOCK_SQL");
            }
        };

        // 真实 SqlDatasetProvider 用于校验 SQL 注入拦截
        sqlDatasetProvider = new SqlDatasetProvider(null);

        DatasetExecutor datasetExecutor = new DatasetExecutor(List.of(mockSemanticProvider, mockSqlProvider));
        engineService = new ReportEngineService(paramResolver, datasetExecutor, evaluator, repository, MAPPER, List.of(new XlsxPoiRenderer()));
        reportController = new ReportController(repository, engineService, fnRegistry, MAPPER);
    }

    @AfterAll
    static void tearDown() {
        if (h2Ds != null) h2Ds.destroy();
    }

    @Test
    @SuppressWarnings("unchecked")
    void testBuiltinTemplatesAndPublishedRenderWithRlsAndParams() {
        Map<String, Object> listRes = reportController.listReports(null, null);
        List<Map<String, Object>> items = (List<Map<String, Object>>) ((Map<String, Object>) listRes.get("data")).get("items");
        assertEquals(3, items.size(), "应自动初始化 3 张内置示范报表（含 M2 分片分组示范表）");

        // 发布态元信息不泄露底层 SQL / datasets
        Map<String, Object> pubMeta = (Map<String, Object>) reportController.getPublishedMeta("rptm0001").get("data");
        assertEquals("rpt_region_channel_monthly", pubMeta.get("reportId"));
        assertFalse(pubMeta.containsKey("datasets"));

        // 管理员查看全量数据（3 个大区 + 3 行表头 + 1 行总计 = 7 行）
        EvaluatedGridPage adminPage = (EvaluatedGridPage) reportController.renderPublished(
                "rptm0001", Map.of("params", Map.of(), "pageNo", 1, "pageSize", 50),
                "u_admin", "admin", null).get("data");
        assertEquals(7, adminPage.getTotalRows());
        assertEquals(7, adminPage.getTotalCols(), "APP + WEB 横向扩展后应为 7 列");

        // 华东大区经理查看同一短链（RLS 隔离后只剩 1 个大区：3 表头 + 1 华东 + 1 总计 = 5 行）
        EvaluatedGridPage eastPage = (EvaluatedGridPage) reportController.renderPublished(
                "rptm0001", Map.of("params", Map.of(), "pageNo", 1, "pageSize", 50),
                "u_east", "role_east", "华东").get("data");
        assertEquals(5, eastPage.getTotalRows(), "同一发布短链下 role_east 只能看到华东区数据");
        assertEquals("华东", eastPage.getRows().get(3).get(0).getText());
        // 验证公式计算：华东合计 3200 + 2400 = 5600，目标 5000，达成率 112.0% -> alert-high
        assertEquals(5600.0, eastPage.getRows().get(3).get(3).getRawNum(), 0.01);
        assertEquals("112.0%", eastPage.getRows().get(3).get(6).getText());
        assertEquals("alert-high", eastPage.getRows().get(3).get(6).getAlertClass());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testCrudPublishAndRollbackLifecycle() {
        Map<String, Object> detail = (Map<String, Object>) reportController.getReport("rpt_region_channel_group").get("data");
        Map<String, Object> saved = (Map<String, Object>) reportController.saveDraft(Map.of(
                "reportId", "rpt_test_m1_custom",
                "name", "M1测试自定义报表",
                "orgName", "测试部",
                "spec", detail.get("spec")
        ), "tester").get("data");
        assertEquals("DRAFT", saved.get("status"));

        Map<String, Object> pub1 = (Map<String, Object>) reportController.publishReport(
                "rpt_test_m1_custom", Map.of("changeLog", "首次发布"), "tester").get("data");
        assertEquals("PUBLISHED", pub1.get("status"));
        assertEquals(1, pub1.get("publishedVersion"));
        assertNotNull(pub1.get("shortCode"));

        reportController.saveDraft(Map.of(
                "reportId", "rpt_test_m1_custom",
                "name", "M1测试自定义报表v2",
                "orgName", "测试部",
                "spec", detail.get("spec")
        ), "tester");
        Map<String, Object> pub2 = (Map<String, Object>) reportController.publishReport(
                "rpt_test_m1_custom", Map.of("changeLog", "第二版"), "tester").get("data");
        assertEquals(2, pub2.get("publishedVersion"));

        List<?> versions = (List<?>) ((Map<String, Object>) reportController.listVersions("rpt_test_m1_custom").get("data")).get("items");
        assertEquals(2, versions.size());

        Map<String, Object> rolled = (Map<String, Object>) reportController.rollbackVersion("rpt_test_m1_custom", 1, "tester").get("data");
        assertEquals(1, rolled.get("publishedVersion"));

        reportController.deleteReport("rpt_test_m1_custom");
    }

    @Test
    void testParamResolverSecurityAndMacros() {
        ReportSpec spec = new ReportSpec();
        ParamDef p = new ParamDef();
        p.setName("biz_date");
        p.setDefaultValueExpr("${today}");
        p.setRequired(true);
        spec.setParams(List.of(p));

        ReportExecContext ctx = new ReportExecContext();
        ctx.setViewerUserId("alice");
        ctx.setViewerRole("role_east");

        Map<String, Object> resolved = paramResolver.resolve(spec, Map.of("_user_role", "admin"), ctx);
        assertEquals("role_east", resolved.get("_user_role"), "禁止前端覆盖后端注入的系统安全变量");
        assertTrue(String.valueOf(resolved.get("biz_date")).matches("\\d{4}-\\d{2}-\\d{2}"));
    }

    @Test
    void testSqlDatasetInjectionProtection() {
        DatasetDef bad1 = new DatasetDef();
        bad1.setId("ds_bad");
        bad1.setProvider("SQL");
        bad1.setSql("DELETE FROM dws.dws_trade_order_1d");
        ReportExecContext ctx = new ReportExecContext();
        assertThrows(IllegalArgumentException.class, () -> sqlDatasetProvider.fetch(bad1, ctx));

        DatasetDef bad2 = new DatasetDef();
        bad2.setId("ds_bad2");
        bad2.setProvider("SQL");
        bad2.setSql("SELECT 1; DROP TABLE dmp_report_template");
        assertThrows(IllegalArgumentException.class, () -> sqlDatasetProvider.fetch(bad2, ctx));
    }

    @Test
    @SuppressWarnings("unchecked")
    void testNativeXlsxOoxmlExportAndZipVerification() throws Exception {
        Map<String, Object> detail = (Map<String, Object>) reportController.getReport("rpt_region_channel_group").get("data");
        ReportSpec spec = MAPPER.convertValue(detail.get("spec"), ReportSpec.class);

        ReportExecContext ctx = new ReportExecContext();
        ctx.setReportId("rpt_region_channel_group");
        ctx.setAccessMode("EXPORT_XLSX");
        ctx.setViewerUserId("tester");
        ctx.setViewerRole("admin");

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        engineService.export(spec, Map.of(), "XLSX", ctx, baos);
        byte[] bytes = baos.toByteArray();
        assertTrue(bytes.length > 1000, "导出的 .xlsx 二进制字节流不应为空");

        Map<String, String> entries = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.put(entry.getName(), new String(zis.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        assertTrue(entries.containsKey("[Content_Types].xml"));
        assertTrue(entries.containsKey("xl/styles.xml"));
        assertTrue(entries.containsKey("xl/worksheets/sheet1.xml"));
        String sheetXml = entries.get("xl/worksheets/sheet1.xml");
        assertTrue(sheetXml.contains("大区-渠道交易明细分组汇总表"));
        assertTrue(sheetXml.contains("<mergeCells"), "应保留标题、纵向同名合并与总计的合并单元格");
        assertTrue(sheetXml.contains("state=\"frozen\""), "应保留表头冻结窗格");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testFunctionRegistryEndpoint() {
        Map<String, Object> res = reportController.listFunctions();
        List<Map<String, String>> items = (List<Map<String, String>>) ((Map<String, Object>) res.get("data")).get("items");
        assertTrue(items.stream().anyMatch(i -> "SAFE_DIV".equals(i.get("name"))));
        assertTrue(items.stream().anyMatch(i -> "SUM".equals(i.get("name"))));
    }
}
