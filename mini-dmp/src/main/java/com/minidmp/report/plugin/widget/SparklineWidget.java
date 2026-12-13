package com.minidmp.report.plugin.widget;

import com.minidmp.report.core.model.ReportCoreModels.EvaluatedCell;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.CellSpec;
import com.minidmp.report.spi.CellWidgetPlugin;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * M3 SPI 插件：单元格迷你数据条 / 趋势控件 (SPARKLINE)。
 * 自动将单元格数值归一化为 0~100% 的数据条比例与状态色，供前端零依赖内联 SVG 渲染。
 */
@Component
public class SparklineWidget implements CellWidgetPlugin {

    @Override
    public String widgetType() {
        return "SPARKLINE";
    }

    @Override
    public void enrich(CellSpec spec, EvaluatedCell cell, ReportExecContext ctx) {
        if (cell.getRawNum() == null || !Double.isFinite(cell.getRawNum())) return;
        Map<String, Object> cfg = spec.getWidget() != null ? spec.getWidget() : Map.of();

        String chartType = cfg.get("chartType") != null
                ? String.valueOf(cfg.get("chartType")).trim().toUpperCase() : "BAR";
        double maxVal = 1.0;
        if (cfg.get("maxValue") instanceof Number n && n.doubleValue() > 0) {
            maxVal = n.doubleValue();
        }
        double val = cell.getRawNum();
        double ratio = Math.max(0.0, Math.min(1.0, val / maxVal));

        String barColor = "#165dff";
        if ("alert-low".equals(cell.getAlertClass())) {
            barColor = "#f53f3f";
        } else if ("alert-high".equals(cell.getAlertClass())) {
            barColor = "#00b42a";
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", "SPARKLINE");
        data.put("chartType", chartType);
        data.put("ratio", Math.round(ratio * 1000.0) / 10.0); // 0.0 ~ 100.0 (%)
        data.put("barColor", barColor);
        cell.setWidgetData(data);
    }
}
