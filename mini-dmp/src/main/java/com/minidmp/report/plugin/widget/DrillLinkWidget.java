package com.minidmp.report.plugin.widget;

import com.minidmp.report.core.model.ReportCoreModels.EvaluatedCell;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.CellSpec;
import com.minidmp.report.spi.CellWidgetPlugin;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * M3 SPI 插件：超链下钻控件 (DRILL_LINK)。
 * 支持穿透至：
 * - REPORT：另一张已发布报表 (#/reports?r=<targetCode>&<param>=<val>)
 * - ADHOC：即席分析明细视图 (#/adhoc?model=<targetCode>&<param>=<val>)
 * - URL：外部自定义链接（支持 ${value} 及行/列维度占位符插值）
 */
@Component
public class DrillLinkWidget implements CellWidgetPlugin {

    @Override
    public String widgetType() {
        return "DRILL_LINK";
    }

    @Override
    public void enrich(CellSpec spec, EvaluatedCell cell, ReportExecContext ctx) {
        Map<String, Object> cfg = spec.getDrill() != null ? spec.getDrill() : spec.getWidget();
        if (cfg == null) return;

        String targetType = cfg.get("targetType") != null
                ? String.valueOf(cfg.get("targetType")).trim().toUpperCase() : "REPORT";
        String targetCode = cfg.get("targetCode") != null
                ? String.valueOf(cfg.get("targetCode")).trim() : "";
        String paramName = cfg.get("paramName") != null
                ? String.valueOf(cfg.get("paramName")).trim() : "";
        String label = cfg.get("label") != null
                ? String.valueOf(cfg.get("label")).trim() : "点击下钻明细";

        String cellVal = cell.getText() == null ? "" : cell.getText().trim();
        if (cellVal.isEmpty() || "(无数据)".equals(cellVal)) return;

        String encodedVal = URLEncoder.encode(cellVal, StandardCharsets.UTF_8);
        String url;
        if ("ADHOC".equals(targetType)) {
            url = "#/adhoc?model=" + URLEncoder.encode(targetCode, StandardCharsets.UTF_8)
                    + (paramName.isEmpty() ? "" : ("&" + paramName + "=" + encodedVal));
        } else if ("URL".equals(targetType)) {
            url = targetCode.replace("${value}", encodedVal);
        } else {
            url = "#/reports?r=" + URLEncoder.encode(targetCode, StandardCharsets.UTF_8)
                    + (paramName.isEmpty() ? "" : ("&p_" + paramName + "=" + encodedVal));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", "DRILL_LINK");
        data.put("targetType", targetType);
        data.put("targetCode", targetCode);
        data.put("paramName", paramName);
        data.put("paramValue", cellVal);
        data.put("url", url);
        data.put("tooltip", label + " (" + cellVal + ")");
        cell.setWidgetData(data);
    }
}
