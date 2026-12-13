package com.minidmp.report.spi;

import com.minidmp.report.core.model.ReportCoreModels.EvaluatedCell;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.CellSpec;

/**
 * SPI 3：单元格富元素渲染扩展点（斜线表头、迷你图、超链钻取、条码等）。
 */
public interface CellWidgetPlugin {

    String widgetType();

    void enrich(CellSpec spec, EvaluatedCell cell, ReportExecContext ctx);
}
