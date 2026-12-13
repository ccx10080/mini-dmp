package com.minidmp.report.spi;

import com.minidmp.report.core.model.ReportCoreModels.EvaluatedGrid;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.ReportSpec;

import java.io.OutputStream;
import java.util.List;

/**
 * SPI 4：多格式导出渲染器扩展点（原生 XLSX / PDF / CSV），支持单 Sheet 与多 Sheet 工作簿导出。
 */
public interface ExportRenderer {

    String format();

    String contentType();

    String fileExtension();

    void render(ReportSpec spec, EvaluatedGrid grid, ReportExecContext ctx, OutputStream out) throws Exception;

    default void renderWorkbook(ReportSpec spec, List<EvaluatedGrid> grids, ReportExecContext ctx, OutputStream out) throws Exception {
        if (grids == null || grids.isEmpty()) {
            throw new IllegalArgumentException("导出工作簿为空");
        }
        render(spec, grids.get(0), ctx, out);
    }
}
