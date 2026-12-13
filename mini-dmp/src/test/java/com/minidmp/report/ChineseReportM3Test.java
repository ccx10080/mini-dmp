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
import com.minidmp.report.dsl.ReportModels.ReportSpec;
import com.minidmp.report.plugin.export.PdfRenderer;
import com.minidmp.report.plugin.export.XlsxPoiRenderer;
import com.minidmp.report.plugin.function.FunctionRegistry;
import com.minidmp.report.plugin.widget.DiagonalHeaderWidget;
import com.minidmp.report.plugin.widget.DrillLinkWidget;
import com.minidmp.report.plugin.widget.SparklineWidget;
import com.minidmp.report.repo.JdbcReportRepository;
import com.minidmp.report.spi.DatasetProvider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 中国式报表引擎 M3（插件生态与企业级交付扩展）单元测试：
 * 1) 零依赖纯 JDK 矢量 PDF 1.4 导出（CJK Type0 STSong-Light、重复打印表头、动态防泄密水印）
 * 2) 超链钻取插件 (DRILL_LINK) 与迷你数据条插件 (SPARKLINE)
 * 3) 执行审计日志查询 API (/audit-logs) 与 SPI 插件生态总览 API (/meta/plugins)
 */
class ChineseReportM3Test {

    private static SingleConnectionDataSource h2Ds;
    private static ReportEngineService engineService;
    private static ReportController reportController;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @BeforeAll
    static void setup() {
        h2Ds = new SingleConnectionDataSource(
                "jdbc:h2:mem:report_m3_test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "", true);
        JdbcTemplate metaJdbc = new JdbcTemplate(h2Ds);
        JdbcReportRepository repository = new JdbcReportRepository(metaJdbc, MAPPER);
        repository.initTablesAndBuiltins();

        ParamResolver paramResolver = new ParamResolver();
        FunctionRegistry fnRegistry = new FunctionRegistry(List.of());
        FormulaEngine formulaEngine = new FormulaEngine(fnRegistry);
        ReportGridEvaluator evaluator = new ReportGridEvaluator(
                paramResolver, formulaEngine,
                List.of(new DiagonalHeaderWidget(), new DrillLinkWidget(), new SparklineWidget())
        );

        DatasetProvider mockSemantic = new DatasetProvider() {
            @Override public String type() { return "SEMANTIC"; }
            @Override public DatasetResult fetch(DatasetDef def, ReportExecContext ctx) {
                List<Map<String, Object>> rows = List.of(
                        Map.of("region_name", "华东", "channel", "APP", "gmv", 3200.0, "order_cnt", 32),
                        Map.of("region_name", "华东", "channel", "WEB", "gmv", 2400.0, "order_cnt", 20),
                        Map.of("region_name", "华北", "channel", "APP", "gmv", 3500.0, "order_cnt", 30)
                );
                return new DatasetResult(List.of("region_name", "channel", "gmv", "order_cnt"), rows, false, 2L, "MOCK");
            }
        };

        DatasetExecutor datasetExecutor = new DatasetExecutor(List.of(mockSemantic));
        engineService = new ReportEngineService(
                paramResolver, datasetExecutor, evaluator, repository, MAPPER,
                List.of(new XlsxPoiRenderer(), new PdfRenderer(paramResolver))
        );
        reportController = new ReportController(repository, engineService, fnRegistry, MAPPER);
    }

    @AfterAll
    static void tearDown() {
        if (h2Ds != null) h2Ds.destroy();
    }

    @Test
    @SuppressWarnings("unchecked")
    void testDrillLinkAndSparklineWidgetsAndAuditLogs() {
        EvaluatedGridPage page = (EvaluatedGridPage) reportController.renderPublished(
                "rptm0001", Map.of("params", Map.of(), "pageNo", 1, "pageSize", 50),
                "alice", "admin", null).get("data");

        // Row 3 Col 0 = 华东 -> 应附带 DRILL_LINK 下钻元数据
        Map<String, Object> drillData = page.getRows().get(3).get(0).getWidgetData();
        assertNotNull(drillData, "大区列应由 DrillLinkWidget 注入下钻元数据");
        assertEquals("DRILL_LINK", drillData.get("type"));
        assertTrue(String.valueOf(drillData.get("url")).startsWith("#/adhoc?model=sm_trade_order&region_name="));

        // Row 3 Col 6 = 达成率 (5600/5000=1.12) -> 应附带 SPARKLINE 数据条元数据
        Map<String, Object> sparkData = page.getRows().get(3).get(6).getWidgetData();
        assertNotNull(sparkData, "达成率列应由 SparklineWidget 注入数据条元数据");
        assertEquals("SPARKLINE", sparkData.get("type"));
        assertEquals("BAR", sparkData.get("chartType"));
        assertTrue(((Number) sparkData.get("ratio")).doubleValue() > 90.0);
        assertEquals("#00b42a", sparkData.get("barColor"), "超额达成应使用绿色进度条");

        // 校验审计日志已落库并可查询
        Map<String, Object> logsRes = reportController.listAuditLogs("rpt_region_channel_monthly", 10);
        List<Map<String, Object>> logs = (List<Map<String, Object>>) ((Map<String, Object>) logsRes.get("data")).get("items");
        assertFalse(logs.isEmpty(), "渲染后应记录审计日志");
        assertEquals("alice", logs.get(0).get("viewerUserId"));
        assertEquals("PUBLISHED_VIEW", logs.get(0).get("accessMode"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void testPureJdkPdfExportWithWatermarkAndCjkFont() throws Exception {
        Map<String, Object> detail = (Map<String, Object>) reportController.getReport("rpt_region_channel_monthly").get("data");
        ReportSpec spec = MAPPER.convertValue(detail.get("spec"), ReportSpec.class);

        ReportExecContext ctx = new ReportExecContext();
        ctx.setReportId("rpt_region_channel_monthly");
        ctx.setAccessMode("EXPORT_PDF");
        ctx.setViewerUserId("bob_cfo");
        ctx.setViewerRole("admin");

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        engineService.export(spec, Map.of(), "PDF", ctx, baos);
        byte[] pdfBytes = baos.toByteArray();
        assertTrue(pdfBytes.length > 2000, "导出的 PDF 字节流应完整非空");

        String pdfAscii = new String(pdfBytes, StandardCharsets.ISO_8859_1);
        assertTrue(pdfAscii.startsWith("%PDF-"), "应符合 PDF 文件头规范");
        assertTrue(pdfAscii.contains("%%EOF"), "应包含完整 PDF 交叉引用表与 EOF 标记");

        try (org.apache.pdfbox.pdmodel.PDDocument doc = org.apache.pdfbox.pdmodel.PDDocument.load(pdfBytes)) {
            assertTrue(doc.getNumberOfPages() >= 1, "应至少生成 1 页 PDF");
            String text = new org.apache.pdfbox.text.PDFTextStripper().getText(doc);
            assertTrue(text.contains("华东"), "PDF 应正确嵌入中文字体并包含业务数据");
            assertTrue(text.contains("mini-dmp"), "PDF 应包含页脚与水印文本");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testPluginDiscoveryEndpoint() {
        Map<String, Object> res = (Map<String, Object>) reportController.listPlugins().get("data");
        List<String> exporters = (List<String>) res.get("exporters");
        List<String> widgets = (List<String>) res.get("widgets");
        assertTrue(exporters.containsAll(List.of("XLSX", "PDF")));
        assertTrue(widgets.containsAll(List.of("DIAGONAL_HEADER", "DRILL_LINK", "SPARKLINE")));
    }
}
