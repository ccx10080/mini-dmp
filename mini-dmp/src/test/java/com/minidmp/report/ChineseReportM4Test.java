package com.minidmp.report;

import com.minidmp.report.core.FormulaEngine;
import com.minidmp.report.core.ParamResolver;
import com.minidmp.report.core.ReportGridEvaluator;
import com.minidmp.report.core.model.ReportCoreModels.EvaluatedGrid;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.CellSpec;
import com.minidmp.report.dsl.ReportModels.ReportSpec;
import com.minidmp.report.dsl.ReportModels.SheetSpec;
import com.minidmp.report.dsl.ReportModels.StyleDef;
import com.minidmp.report.plugin.export.XlsxPoiRenderer;
import com.minidmp.report.plugin.function.FunctionRegistry;
import com.minidmp.report.spi.DatasetProvider.DatasetResult;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * M4 多 Sheet 引擎 + 跨 Sheet 公式 + 多 Sheet 原生 .xlsx 导出验证测试。
 */
class ChineseReportM4Test {

    private ReportGridEvaluator createEvaluator() {
        FunctionRegistry fnReg = new FunctionRegistry(List.of());
        FormulaEngine formulaEngine = new FormulaEngine(fnReg);
        return new ReportGridEvaluator(new ParamResolver(), formulaEngine, List.of());
    }

    private ReportSpec buildTwoSheetSpec() {
        ReportSpec spec = new ReportSpec();

        // Sheet 1: 汇总总览（前序 Sheet 引用后序 Sheet 的明细单元格）
        SheetSpec s1 = new SheetSpec();
        s1.setSheetId("sheet_summary");
        s1.setName("汇总总览");
        s1.setRows(3);
        s1.setCols(3);

        CellSpec h1 = new CellSpec();
        h1.setValue("指标项");
        s1.getCells().put("0,0", h1);

        CellSpec h2 = new CellSpec();
        h2.setValue("跨表汇总金额");
        s1.getCells().put("0,1", h2);

        CellSpec h3 = new CellSpec();
        h3.setValue("跨表合计引用");
        s1.getCells().put("0,2", h3);

        CellSpec l1 = new CellSpec();
        l1.setValue("全国总营收");
        s1.getCells().put("1,0", l1);

        // 引用中文名 Sheet2 的明细展开单元格 B2（=SUM('区域明细'!B2)）
        CellSpec crossSum = new CellSpec();
        crossSum.setValue("=SUM('区域明细'!B2)");
        StyleDef curStyle = new StyleDef();
        curStyle.setFormat("currency");
        crossSum.setStyle(curStyle);
        s1.getCells().put("1,1", crossSum);

        // 引用 Sheet2 的总计公式单元格 B3（=Sheet2!B3）
        CellSpec crossTotal = new CellSpec();
        crossTotal.setValue("=Sheet2!B3");
        s1.getCells().put("1,2", crossTotal);

        // Sheet 2: 区域明细（向下展开 + 合计）
        SheetSpec s2 = new SheetSpec();
        s2.setSheetId("sheet_detail");
        s2.setName("区域明细");
        s2.setRows(3);
        s2.setCols(2);

        CellSpec d00 = new CellSpec();
        d00.setValue("大区");
        s2.getCells().put("0,0", d00);

        CellSpec d01 = new CellSpec();
        d01.setValue("营收");
        s2.getCells().put("0,1", d01);

        CellSpec d10 = new CellSpec();
        d10.setValue("${ds1.region}");
        d10.setExpand("DOWN");
        s2.getCells().put("1,0", d10);

        CellSpec d11 = new CellSpec();
        d11.setValue("${ds1.revenue}");
        d11.setAgg("SUM");
        s2.getCells().put("1,1", d11);

        CellSpec d20 = new CellSpec();
        d20.setValue("合计");
        s2.getCells().put("2,0", d20);

        CellSpec d21 = new CellSpec();
        d21.setValue("=SUM(B2)");
        s2.getCells().put("2,1", d21);

        spec.setSheets(List.of(s1, s2));
        return spec;
    }

    @Test
    void testMultiSheetTwoPassCrossSheetFormulas() {
        ReportGridEvaluator evaluator = createEvaluator();
        ReportSpec spec = buildTwoSheetSpec();

        List<Map<String, Object>> rows = List.of(
                Map.of("region", "华东", "revenue", 1200.0),
                Map.of("region", "华南", "revenue", 800.0),
                Map.of("region", "华北", "revenue", 500.0)
        );
        Map<String, DatasetResult> dsMap = Map.of("ds1", new DatasetResult(List.of("region", "revenue"), rows, false, 3L, "mock"));
        ReportExecContext ctx = new ReportExecContext();

        // 模拟 ReportEngineService 两轮求值
        Map<String, EvaluatedGrid> byKey = new LinkedHashMap<>();
        for (int i = 0; i < 2; i++) {
            EvaluatedGrid g = evaluator.evaluate(spec, i, dsMap, ctx, byKey);
            byKey.put("idx_" + i, g);
        }
        // 第二轮：汇总表 Sheet1 现在能准确读取明细表 Sheet2 的展开数据与公式结果
        EvaluatedGrid sheet1 = evaluator.evaluate(spec, 0, dsMap, ctx, byKey);
        EvaluatedGrid sheet2 = evaluator.evaluate(spec, 1, dsMap, ctx, byKey);

        assertEquals("汇总总览", sheet1.getSheetName());
        assertEquals("区域明细", sheet2.getSheetName());
        assertEquals(5, sheet2.getTotalRows()); // 表头1 + 3大区 + 合计1

        // 校验 Sheet2 合计行 B3 = 2500
        assertEquals(2500.0, sheet2.getRows().get(4).get(1).getRawNum(), 0.001);

        // 校验 Sheet1 跨表公式 =SUM('区域明细'!B2) = 2500
        assertEquals(2500.0, sheet1.getRows().get(1).get(1).getRawNum(), 0.001);
        assertEquals("¥2,500.00", sheet1.getRows().get(1).get(1).getText());

        // 校验 Sheet1 跨表公式 =Sheet2!B3 = 2500
        assertEquals(2500.0, sheet1.getRows().get(1).get(2).getRawNum(), 0.001);
    }

    @Test
    void testMultiSheetXlsxWorkbookExport() throws Exception {
        ReportGridEvaluator evaluator = createEvaluator();
        ReportSpec spec = buildTwoSheetSpec();
        List<Map<String, Object>> rows = List.of(
                Map.of("region", "华东", "revenue", 1000.0),
                Map.of("region", "华西", "revenue", 600.0)
        );
        Map<String, DatasetResult> dsMap = Map.of("ds1", new DatasetResult(List.of("region", "revenue"), rows, false, 2L, "mock"));
        ReportExecContext ctx = new ReportExecContext();

        Map<String, EvaluatedGrid> byKey = new LinkedHashMap<>();
        EvaluatedGrid g1 = evaluator.evaluate(spec, 0, dsMap, ctx, byKey);
        byKey.put("idx_0", g1);
        EvaluatedGrid g2 = evaluator.evaluate(spec, 1, dsMap, ctx, byKey);
        byKey.put("idx_1", g2);
        g1 = evaluator.evaluate(spec, 0, dsMap, ctx, byKey);

        XlsxPoiRenderer renderer = new XlsxPoiRenderer();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        renderer.renderWorkbook(spec, List.of(g1, g2), ctx, baos);

        Map<String, String> entries = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.put(entry.getName(), new String(zis.readAllBytes(), StandardCharsets.UTF_8));
            }
        }

        assertTrue(entries.containsKey("xl/workbook.xml"));
        assertTrue(entries.containsKey("xl/styles.xml"));
        assertTrue(entries.containsKey("xl/worksheets/sheet1.xml"));
        assertTrue(entries.containsKey("xl/worksheets/sheet2.xml"));

        String wbXml = entries.get("xl/workbook.xml");
        assertTrue(wbXml.contains("name=\"汇总总览\""));
        assertTrue(wbXml.contains("name=\"区域明细\""));
        assertTrue(entries.get("xl/worksheets/sheet1.xml").contains("1600.0"));
        assertTrue(entries.get("xl/worksheets/sheet2.xml").contains("华东"));
    }
}
