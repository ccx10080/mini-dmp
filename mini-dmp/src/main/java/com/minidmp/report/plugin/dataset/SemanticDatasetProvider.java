package com.minidmp.report.plugin.dataset;

import com.minidmp.engine.DuckDbQueryEngine;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.DatasetDef;
import com.minidmp.report.dsl.ReportModels.FilterBinding;
import com.minidmp.report.spi.DatasetProvider;
import com.minidmp.semantic.SemanticSqlCompiler;
import com.minidmp.semantic.model.CompiledQuery;
import com.minidmp.semantic.model.MetricQueryRequest;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 语义层数据集插件（默认推荐）：
 * 将报表数据集定义编译为 MetricQueryRequest，交由 SemanticSqlCompiler + DuckDbQueryEngine 执行，
 * 天然继承 mini-dmp 的 RLS 行级权限隔离、CLS 列级脱敏与 DWS 预聚合加速。
 */
@Component
public class SemanticDatasetProvider implements DatasetProvider {

    private final SemanticSqlCompiler sqlCompiler;
    private final DuckDbQueryEngine duckDbQueryEngine;

    public SemanticDatasetProvider(SemanticSqlCompiler sqlCompiler,
                                   DuckDbQueryEngine duckDbQueryEngine) {
        this.sqlCompiler = sqlCompiler;
        this.duckDbQueryEngine = duckDbQueryEngine;
    }

    @Override
    public String type() {
        return "SEMANTIC";
    }

    @Override
    public DatasetResult fetch(DatasetDef def, ReportExecContext ctx) {
        if (def.getModelCode() == null || def.getModelCode().isBlank()) {
            throw new IllegalArgumentException("语义数据集 [" + def.getId() + "] 缺少 modelCode");
        }
        long start = System.currentTimeMillis();

        MetricQueryRequest req = new MetricQueryRequest();
        req.setModelCode(def.getModelCode().trim());
        req.setDimensions(def.getDimensions() != null ? new ArrayList<>(def.getDimensions()) : new ArrayList<>());
        req.setMetrics(def.getMetrics() != null ? new ArrayList<>(def.getMetrics()) : new ArrayList<>());
        int limit = def.getMaxRows() > 0 ? Math.min(def.getMaxRows(), ctx.getDefaultMaxRows()) : ctx.getDefaultMaxRows();
        req.setLimit(limit + 1); // 多取 1 行用于判断是否触发截断

        Map<String, Object> resolvedParams = ctx.getResolvedParams();
        if (def.getStartDateParam() != null && !def.getStartDateParam().isBlank()) {
            Object v = resolvedParams.get(def.getStartDateParam());
            if (v != null && !String.valueOf(v).isBlank()) {
                req.setStartDate(String.valueOf(v).trim());
            }
        }
        if (def.getEndDateParam() != null && !def.getEndDateParam().isBlank()) {
            Object v = resolvedParams.get(def.getEndDateParam());
            if (v != null && !String.valueOf(v).isBlank()) {
                req.setEndDate(String.valueOf(v).trim());
            }
        }

        Map<String, String> filters = new LinkedHashMap<>();
        if (def.getFilters() != null) {
            for (FilterBinding fb : def.getFilters()) {
                if (fb == null || fb.getField() == null || fb.getField().isBlank()) continue;
                Object rawVal = (fb.getParamRef() != null && !fb.getParamRef().isBlank())
                        ? resolvedParams.get(fb.getParamRef())
                        : fb.getStaticValue();
                String normalized = stringifyFilterValue(rawVal);
                if ((normalized == null || normalized.isBlank())) {
                    if (fb.isIgnoreIfEmpty()) continue;
                    throw new IllegalArgumentException("过滤参数 [" + fb.getParamRef() + "] 不能为空");
                }
                filters.put(fb.getField().trim(), normalized);
            }
        }
        if (!filters.isEmpty()) {
            req.setFilters(filters);
        }

        Map<String, String> userAttrs = new HashMap<>();
        if (ctx.getViewerUserId() != null) userAttrs.put("userId", ctx.getViewerUserId());
        if (ctx.getViewerRegion() != null && !ctx.getViewerRegion().isBlank()) {
            userAttrs.put("region", ctx.getViewerRegion());
        }

        CompiledQuery compiled = sqlCompiler.compileQuery(req, ctx.getViewerRole(), userAttrs);
        List<Map<String, Object>> rawRows = duckDbQueryEngine.executeQuery(ctx.getTraceId(), compiled.sql());

        boolean truncated = rawRows.size() > limit;
        List<Map<String, Object>> finalRows = truncated ? new ArrayList<>(rawRows.subList(0, limit)) : rawRows;
        List<String> columns = finalRows.isEmpty() ? List.of() : new ArrayList<>(finalRows.get(0).keySet());

        return new DatasetResult(columns, finalRows, truncated, System.currentTimeMillis() - start, compiled.sql());
    }

    private String stringifyFilterValue(Object rawVal) {
        if (rawVal == null) return null;
        if (rawVal instanceof Collection<?> col) {
            return col.stream()
                    .filter(item -> item != null && !String.valueOf(item).isBlank())
                    .map(item -> String.valueOf(item).trim())
                    .collect(Collectors.joining(","));
        }
        return String.valueOf(rawVal).trim();
    }
}
