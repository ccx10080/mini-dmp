package com.minidmp.report.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.report.core.model.ReportCoreModels.EvaluatedGrid;
import com.minidmp.report.core.model.ReportCoreModels.EvaluatedGridPage;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.ReportSpec;
import com.minidmp.report.spi.DatasetProvider.DatasetResult;
import com.minidmp.report.spi.ExportRenderer;
import com.minidmp.report.spi.ReportRepository;
import org.springframework.stereotype.Service;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 中国式报表计算微内核主服务：编排多 Sheet 5 阶段流水线、跨 Sheet 关联求值、路由导出 SPI 并落库执行审计。
 */
@Service
public class ReportEngineService {

    private final ParamResolver paramResolver;
    private final DatasetExecutor datasetExecutor;
    private final ReportGridEvaluator gridEvaluator;
    private final ReportRepository repository;
    private final ObjectMapper objectMapper;
    private final Map<String, ExportRenderer> renderers = new LinkedHashMap<>();

    public ReportEngineService(ParamResolver paramResolver,
                               DatasetExecutor datasetExecutor,
                               ReportGridEvaluator gridEvaluator,
                               ReportRepository repository,
                               ObjectMapper objectMapper,
                               List<ExportRenderer> rendererBeans) {
        this.paramResolver = paramResolver;
        this.datasetExecutor = datasetExecutor;
        this.gridEvaluator = gridEvaluator;
        this.repository = repository;
        this.objectMapper = objectMapper;
        if (rendererBeans != null) {
            for (ExportRenderer r : rendererBeans) {
                if (r != null && r.format() != null) {
                    renderers.put(r.format().trim().toUpperCase(), r);
                }
            }
        }
    }

    public EvaluatedGridPage renderPage(ReportSpec spec, Map<String, Object> rawParams,
                                        int pageNo, int pageSize, ReportExecContext ctx) {
        return renderPage(spec, rawParams, 0, pageNo, pageSize, ctx);
    }

    public EvaluatedGridPage renderPage(ReportSpec spec, Map<String, Object> rawParams,
                                        int sheetIndex, int pageNo, int pageSize, ReportExecContext ctx) {
        ensureTraceId(ctx);
        long start = System.currentTimeMillis();
        try {
            List<EvaluatedGrid> grids = executeAllSheets(spec, rawParams, ctx);
            int safeIdx = Math.max(0, Math.min(sheetIndex, grids.size() - 1));
            EvaluatedGrid grid = grids.get(safeIdx);
            long elapsed = System.currentTimeMillis() - start;
            EvaluatedGridPage page = gridEvaluator.paginate(grid, pageNo, pageSize, elapsed, ctx);
            page.setSheetIndex(safeIdx);
            List<Map<String, Object>> sheetMeta = new ArrayList<>();
            for (int i = 0; i < grids.size(); i++) {
                EvaluatedGrid g = grids.get(i);
                sheetMeta.add(Map.of(
                        "index", i,
                        "sheetId", g.getSheetId() == null ? ("sheet_" + (i + 1)) : g.getSheetId(),
                        "name", g.getSheetName() == null ? ("Sheet" + (i + 1)) : g.getSheetName()
                ));
            }
            page.setSheets(sheetMeta);
            recordAudit(ctx, grid.getTotalRows(), grid.getTotalCols(), elapsed,
                    grid.isTruncated() ? "TRUNCATED" : "SUCCESS", null);
            return page;
        } catch (Exception e) {
            long elapsed = System.currentTimeMillis() - start;
            recordAudit(ctx, 0, 0, elapsed, "FAILED", e.getMessage());
            throw e;
        }
    }

    public ExportRenderer getRenderer(String format) {
        String key = (format == null || format.isBlank()) ? "XLSX" : format.trim().toUpperCase();
        ExportRenderer renderer = renderers.get(key);
        if (renderer == null) {
            throw new IllegalArgumentException("不支持的导出格式: " + key);
        }
        return renderer;
    }

    public void export(ReportSpec spec, Map<String, Object> rawParams, String format,
                       ReportExecContext ctx, OutputStream out) throws Exception {
        ensureTraceId(ctx);
        ExportRenderer renderer = getRenderer(format);
        long start = System.currentTimeMillis();
        try {
            List<EvaluatedGrid> grids = executeAllSheets(spec, rawParams, ctx);
            renderer.renderWorkbook(spec, grids, ctx, out);
            int totalRows = grids.stream().mapToInt(EvaluatedGrid::getTotalRows).sum();
            int maxCols = grids.stream().mapToInt(EvaluatedGrid::getTotalCols).max().orElse(0);
            boolean anyTruncated = grids.stream().anyMatch(EvaluatedGrid::isTruncated);
            long elapsed = System.currentTimeMillis() - start;
            recordAudit(ctx, totalRows, maxCols, elapsed,
                    anyTruncated ? "TRUNCATED" : "SUCCESS", null);
        } catch (Exception e) {
            long elapsed = System.currentTimeMillis() - start;
            recordAudit(ctx, 0, 0, elapsed, "FAILED", e.getMessage());
            throw e;
        }
    }

    public EvaluatedGrid executeGrid(ReportSpec spec, Map<String, Object> rawParams, ReportExecContext ctx) {
        return executeAllSheets(spec, rawParams, ctx).get(0);
    }

    public List<EvaluatedGrid> executeAllSheets(ReportSpec spec, Map<String, Object> rawParams, ReportExecContext ctx) {
        paramResolver.resolve(spec, rawParams, ctx);
        Map<String, DatasetResult> datasetResults = datasetExecutor.executeAll(spec, ctx);
        int sheetCount = (spec.getSheets() != null && !spec.getSheets().isEmpty()) ? spec.getSheets().size() : 1;
        Map<String, EvaluatedGrid> byKey = new LinkedHashMap<>();
        List<EvaluatedGrid> grids = new ArrayList<>(sheetCount);
        for (int i = 0; i < sheetCount; i++) {
            EvaluatedGrid g = gridEvaluator.evaluate(spec, i, datasetResults, ctx, byKey);
            grids.add(g);
            byKey.put("idx_" + i, g);
        }
        // 多 Sheet 时执行第二轮求值，确保前序 Sheet（如汇总表 Sheet1）可引用后续 Sheet（如 Sheet2!C3）
        if (sheetCount > 1) {
            List<EvaluatedGrid> secondPass = new ArrayList<>(sheetCount);
            for (int i = 0; i < sheetCount; i++) {
                EvaluatedGrid g = gridEvaluator.evaluate(spec, i, datasetResults, ctx, byKey);
                secondPass.add(g);
                byKey.put("idx_" + i, g);
            }
            return secondPass;
        }
        return grids;
    }

    public Map<String, Object> listPluginSummary() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("datasets", datasetExecutor.listProviderTypes());
        summary.put("widgets", gridEvaluator.listWidgetTypes());
        summary.put("exporters", List.copyOf(renderers.keySet()));
        return summary;
    }

    private void ensureTraceId(ReportExecContext ctx) {
        if (ctx.getTraceId() == null || ctx.getTraceId().isBlank()) {
            ctx.setTraceId("rpt_" + UUID.randomUUID().toString().substring(0, 8));
        }
    }

    private void recordAudit(ReportExecContext ctx, int totalRows, int totalCols,
                             long durationMs, String status, String errMsg) {
        try {
            String paramsJson = objectMapper.writeValueAsString(ctx.getResolvedParams());
            repository.recordExecLog(
                    ctx.getTraceId(),
                    ctx.getReportId() == null ? "adhoc_preview" : ctx.getReportId(),
                    ctx.getVersionNo(),
                    ctx.getAccessMode(),
                    ctx.getViewerUserId(),
                    ctx.getViewerRole(),
                    paramsJson,
                    totalRows,
                    totalCols,
                    durationMs,
                    status,
                    errMsg
            );
        } catch (Exception ignored) {
        }
    }
}
