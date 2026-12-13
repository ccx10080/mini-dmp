package com.minidmp.report;

import com.minidmp.report.core.FormulaEngine;
import com.minidmp.report.core.ParamResolver;
import com.minidmp.report.core.ReportGridEvaluator;
import com.minidmp.report.core.model.ReportCoreModels.EvaluatedGrid;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.CellSpec;
import com.minidmp.report.dsl.ReportModels.DatasetJoin;
import com.minidmp.report.dsl.ReportModels.ParentRef;
import com.minidmp.report.dsl.ReportModels.ReportSpec;
import com.minidmp.report.dsl.ReportModels.SheetSpec;
import com.minidmp.report.dsl.ReportModels.StyleDef;
import com.minidmp.report.plugin.function.FunctionRegistry;
import com.minidmp.report.plugin.widget.DiagonalHeaderWidget;
import com.minidmp.report.spi.DatasetProvider.DatasetResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 中国式报表引擎 M2 核心能力单元测试：
 * 1) 显式父格分组小计 (leftParent = COORD) 与作用域聚合 SUM
 * 2) 上下独立分片多源报表 (leftParent = NONE) 互不串扰
 * 3) 多数据集关联 (datasetJoin) 跨源匹配目标额
 * 4) AST 公式引擎：区间引用 SUM(B2:D2)、层次坐标相对偏移 C3[A3:-1]、深层依赖链 Kahn 拓扑求值
 * 5) 循环依赖检测 (#CYCLE!)
 */
class ChineseReportM2Test {

    private static ReportGridEvaluator evaluator;

    @BeforeAll
    static void setup() {
        ParamResolver paramResolver = new ParamResolver();
        FunctionRegistry fnRegistry = new FunctionRegistry(List.of());
        FormulaEngine formulaEngine = new FormulaEngine(fnRegistry);
        evaluator = new ReportGridEvaluator(paramResolver, formulaEngine, List.of(new DiagonalHeaderWidget()));
    }

    @Test
    void testExplicitParentGroupSubtotalAndSplitRegion() {
        ReportSpec spec = new ReportSpec();
        SheetSpec sheet = new SheetSpec();
        sheet.setRows(6);
        sheet.setCols(4);

        Map<String, CellSpec> cells = sheet.getCells();
        // Row 0: 表头
        cells.put("0,0", cell("大区", "NONE"));
        cells.put("0,1", cell("渠道", "NONE"));
        cells.put("0,2", cell("金额", "NONE"));
        cells.put("0,3", cell("较上行变动", "NONE"));

        // Row 1: 明细行 (A2=region DOWN, B2=channel DOWN)
        CellSpec reg = cell("${ds1.region}", "DOWN");
        reg.setMergeSame(true);
        cells.put("1,0", reg);
        cells.put("1,1", cell("${ds1.channel}", "DOWN"));
        cells.put("1,2", cell("${ds1.amount}", "NONE"));
        // 层次坐标偏移：当前行金额 - 上一行金额
        cells.put("1,3", cell("=C2 - C2[A2:-1]", "NONE"));

        // Row 2: 显式父格分组小计行 (leftParent = COORD("A2"))
        CellSpec subLbl = cell("${parent} 小计", "NONE");
        subLbl.setLeftParent(new ParentRef("COORD", "A2"));
        cells.put("2,0", subLbl);
        cells.put("2,1", cell("-", "NONE"));
        cells.put("2,2", cell("=SUM(C2)", "NONE")); // 仅汇总当前大区！
        cells.put("2,3", cell("-", "NONE"));

        // Row 3: 全表总计行
        cells.put("3,0", cell("总计", "NONE"));
        cells.put("3,1", cell("-", "NONE"));
        cells.put("3,2", cell("=SUM(C2)", "NONE")); // 汇总全部明细行！
        cells.put("3,3", cell("-", "NONE"));

        // Row 4: 分片二表头
        cells.put("4,0", cell("独立分片-月份", "NONE"));
        cells.put("4,1", cell("总单量", "NONE"));
        cells.put("4,2", cell("占总金额比", "NONE"));
        cells.put("4,3", cell("", "NONE"));

        // Row 5: 分片二独立数据 (ds2, leftParent = NONE)
        CellSpec mCell = cell("${ds2.month}", "DOWN");
        mCell.setLeftParent(new ParentRef("NONE", null));
        cells.put("5,0", mCell);
        cells.put("5,1", cell("${ds2.orders}", "NONE"));
        cells.put("5,2", cell("=SAFE_DIV(B6, C4)", "NONE"));
        cells.put("5,3", cell("", "NONE"));

        spec.setSheets(List.of(sheet));

        DatasetResult ds1 = new DatasetResult(List.of("region", "channel", "amount"), List.of(
                Map.of("region", "华东", "channel", "APP", "amount", 100.0),
                Map.of("region", "华东", "channel", "WEB", "amount", 250.0),
                Map.of("region", "华北", "channel", "APP", "amount", 400.0)
        ), false, 1L, "MOCK");

        DatasetResult ds2 = new DatasetResult(List.of("month", "orders"), List.of(
                Map.of("month", "2026-10", "orders", 150.0),
                Map.of("month", "2026-11", "orders", 300.0)
        ), false, 1L, "MOCK");

        EvaluatedGrid grid = evaluator.evaluate(spec, Map.of("ds1", ds1, "ds2", ds2), new ReportExecContext());

        // 预期行序：
        // 0: 表头
        // 1: 华东 APP 100 (变动=100-0=100)
        // 2: 华东 WEB 250 (变动=250-100=150)
        // 3: 华东 小计 350
        // 4: 华北 APP 400 (变动=400-250=150)
        // 5: 华北 小计 400
        // 6: 总计 750
        // 7: 独立分片-月份
        // 8: 2026-10 150
        // 9: 2026-11 300
        assertEquals(10, grid.getTotalRows());
        assertEquals("华东 小计", grid.getRows().get(3).get(0).getText());
        assertEquals(350.0, grid.getRows().get(3).get(2).getRawNum(), 0.01, "华东小计应仅汇总华东两行 (100+250)");
        assertEquals("华北 小计", grid.getRows().get(5).get(0).getText());
        assertEquals(400.0, grid.getRows().get(5).get(2).getRawNum(), 0.01, "华北小计应仅汇总华北一行 (400)");
        assertEquals(750.0, grid.getRows().get(6).get(2).getRawNum(), 0.01, "总计应汇总全部明细 (350+400)");

        // 验证层次坐标相对偏移 C2 - C2[A2:-1]
        assertEquals(150.0, grid.getRows().get(2).get(3).getRawNum(), 0.01, "第2行变动应为 250 - 100 = 150");
        assertEquals(150.0, grid.getRows().get(4).get(3).getRawNum(), 0.01, "第3条明细变动应为 400 - 250 = 150");

        // 验证分片二独立展开
        assertEquals("2026-10", grid.getRows().get(8).get(0).getText());
        assertEquals("2026-11", grid.getRows().get(9).get(0).getText());
        assertEquals(0.4, grid.getRows().get(9).get(2).getRawNum(), 0.001, "300 / 750 = 0.4");
    }

    @Test
    void testRangeFormulaMultiDatasetJoinAndCycleDetection() {
        ReportSpec spec = new ReportSpec();
        SheetSpec sheet = new SheetSpec();
        sheet.setRows(3);
        sheet.setCols(6);
        Map<String, CellSpec> cells = sheet.getCells();

        // Row 0: 多数据集关联 (ds1 主维度 + ds2 目标额按 region_name 关联) + 区间求和 B1:D1
        cells.put("0,0", cell("${ds1.region}", "DOWN"));
        cells.put("0,1", cell("${ds1.q1}", "NONE"));
        cells.put("0,2", cell("${ds1.q2}", "NONE"));
        CellSpec targetCell = cell("${ds2.target}", "NONE");
        DatasetJoin dj = new DatasetJoin();
        dj.setParentField("region");
        dj.setTargetField("area");
        targetCell.setDatasetJoin(List.of(dj));
        cells.put("0,3", targetCell);
        // 区间求和 B1:C1 (q1 + q2)
        cells.put("0,4", cell("=SUM(B1:C1)", "NONE"));
        // 依赖 E1 与 D1 的二次计算（验证 Kahn 拓扑序）
        cells.put("0,5", cell("=IF(E1 >= D1, 1, 0)", "NONE"));

        // Row 1: 循环依赖测试 A2 -> B2 -> A2
        cells.put("1,0", cell("=B2 + 1", "NONE"));
        cells.put("1,1", cell("=A2 + 1", "NONE"));
        // 5 层深依赖链测试（超过旧版 3 轮迭代上限）
        cells.put("1,2", cell("=10", "NONE"));
        cells.put("1,3", cell("=C2 * 2", "NONE"));
        cells.put("1,4", cell("=D2 + 5", "NONE"));
        cells.put("1,5", cell("=E2 * 2", "NONE"));

        // Row 2: 第 5 层依赖 F2 + 10 = (10*2+5)*2 + 10 = 60
        cells.put("2,0", cell("=F2 + 10", "NONE"));

        spec.setSheets(List.of(sheet));

        DatasetResult ds1 = new DatasetResult(List.of("region", "q1", "q2"), List.of(
                Map.of("region", "华东", "q1", 300.0, "q2", 400.0),
                Map.of("region", "华南", "q1", 100.0, "q2", 150.0)
        ), false, 1L, "MOCK");
        DatasetResult ds2 = new DatasetResult(List.of("area", "target"), List.of(
                Map.of("area", "华东", "target", 600.0),
                Map.of("area", "华南", "target", 500.0)
        ), false, 1L, "MOCK");

        EvaluatedGrid grid = evaluator.evaluate(spec, Map.of("ds1", ds1, "ds2", ds2), new ReportExecContext());

        // 华东: q1=300, q2=400, target=600 (datasetJoin), SUM(B1:C1)=700, IF(700>=600, 1, 0)=1
        assertEquals(600.0, grid.getRows().get(0).get(3).getRawNum(), 0.01);
        assertEquals(700.0, grid.getRows().get(0).get(4).getRawNum(), 0.01);
        assertEquals(1.0, grid.getRows().get(0).get(5).getRawNum(), 0.01);

        // 华南: q1=100, q2=150, target=500, SUM(B1:C1)=250, IF(250>=500, 1, 0)=0
        assertEquals(500.0, grid.getRows().get(1).get(3).getRawNum(), 0.01);
        assertEquals(250.0, grid.getRows().get(1).get(4).getRawNum(), 0.01);
        assertEquals(0.0, grid.getRows().get(1).get(5).getRawNum(), 0.01);

        // 循环依赖必须被 Kahn 拓扑排序精准捕获为 #CYCLE!
        assertEquals("#CYCLE!", grid.getRows().get(2).get(0).getText());
        assertEquals("#CYCLE!", grid.getRows().get(2).get(1).getText());

        // 5 层深依赖链一次算准
        assertEquals(60.0, grid.getRows().get(3).get(0).getRawNum(), 0.01);
    }

    private CellSpec cell(String val, String expand) {
        CellSpec c = new CellSpec();
        c.setValue(val);
        c.setExpand(expand);
        c.setStyle(new StyleDef());
        return c;
    }
}
