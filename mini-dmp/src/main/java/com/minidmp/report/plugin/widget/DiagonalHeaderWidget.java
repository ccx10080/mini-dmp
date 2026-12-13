package com.minidmp.report.plugin.widget;

import com.minidmp.report.core.model.ReportCoreModels.EvaluatedCell;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.CellSpec;
import com.minidmp.report.spi.CellWidgetPlugin;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 内置斜线表头插件：解析 "行维度 \ 列维度" 文本，为前端提供标准化斜线渲染元数据。
 */
@Component
public class DiagonalHeaderWidget implements CellWidgetPlugin {

    @Override
    public String widgetType() {
        return "DIAGONAL_HEADER";
    }

    @Override
    public void enrich(CellSpec spec, EvaluatedCell cell, ReportExecContext ctx) {
        String text = cell.getText() == null ? "" : cell.getText();
        String[] parts = text.split("\\\\");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", widgetType());
        data.put("bottomLeft", parts.length > 0 ? parts[0].trim() : "");
        data.put("topRight", parts.length > 1 ? parts[1].trim() : "");
        cell.setWidgetData(data);
    }
}
