package com.minidmp.report.spi;

import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.DatasetDef;

import java.util.List;
import java.util.Map;

/**
 * SPI 1：数据集提供者扩展点（内置 SEMANTIC 与 SQL，可扩展 API / BEAN 等）。
 */
public interface DatasetProvider {

    String type();

    DatasetResult fetch(DatasetDef def, ReportExecContext ctx);

    record DatasetResult(
            List<String> columns,
            List<Map<String, Object>> rows,
            boolean truncated,
            long elapsedMs,
            String executedSql
    ) {}
}
