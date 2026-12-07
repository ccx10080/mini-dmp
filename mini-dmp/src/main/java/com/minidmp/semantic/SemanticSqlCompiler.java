package com.minidmp.semantic;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.governance.SecurityPolicyService;
import com.minidmp.semantic.model.CompiledQuery;
import com.minidmp.semantic.model.MetricQueryRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 指标语义层 SQL 编译器（千万级增强版）：
 * 支持动态 Join 解析、DWS 物化预聚合自动路由（Query Rewrite）、时间粒度聚合、同比/环比（YoY/MoM）、
 * 多值 IN 筛选、HAVING 度量值阈值过滤、ORDER BY TopN 下推以及 CLS/RLS 权限改写。
 */
@Service
public class SemanticSqlCompiler {

    private static final Set<String> ALLOWED_GRANULARITIES = Set.of("day", "week", "month", "quarter", "year");
    private static final Set<String> ALLOWED_HAVING_OPS = Set.of(">", ">=", "<", "<=", "=", "!=");

    private final JdbcTemplate metaJdbc;
    private final SecurityPolicyService securityPolicyService;
    private final ObjectMapper objectMapper;

    public SemanticSqlCompiler(JdbcTemplate metaJdbc,
                               SecurityPolicyService securityPolicyService,
                               ObjectMapper objectMapper) {
        this.metaJdbc = metaJdbc;
        this.securityPolicyService = securityPolicyService;
        this.objectMapper = objectMapper;
    }

    public String compile(MetricQueryRequest req, String userRole) {
        return compileQuery(req, userRole, Map.of()).sql();
    }

    public String compile(MetricQueryRequest req, String userRole, Map<String, String> userAttrs) {
        return compileQuery(req, userRole, userAttrs).sql();
    }

    public CompiledQuery compileQuery(MetricQueryRequest req, String userRole, Map<String, String> userAttrs) {
        Map<String, Object> model = metaJdbc.queryForMap(
                "SELECT m.model_code, m.time_column, m.joins_cfg, m.pre_aggs_cfg, t.schema_name, t.table_name " +
                "FROM dmp_semantic_model m JOIN dmp_table_asset t ON m.primary_table_id = t.id " +
                "WHERE m.model_code = ? AND m.status = 'published'",
                req.getModelCode());

        String baseTable = model.get("schema_name") + "." + model.get("table_name");
        String timeColumn = String.valueOf(model.get("time_column"));
        List<Map<String, Object>> joinsCfg = parseJsonList(String.valueOf(model.get("joins_cfg")));
        List<Map<String, Object>> preAggsCfg = parseJsonList(String.valueOf(model.get("pre_aggs_cfg")));

        boolean hasCompare = req.getCompareType() != null && !req.getCompareType().isBlank()
                && req.getStartDate() != null && !req.getStartDate().isBlank()
                && req.getEndDate() != null && !req.getEndDate().isBlank();

        // 1. 尝试命中 DWS 物化预聚合宽表（无同比环比且无角色权限改写冲突时直接路由加速）
        if (!hasCompare && (userRole == null || userRole.isBlank())) {
            String matchedPreAgg = matchPreAggregation(req, preAggsCfg);
            if (matchedPreAgg != null) {
                String fastSql = compilePreAggSql(req, matchedPreAgg, timeColumn);
                return new CompiledQuery(fastSql, matchedPreAgg);
            }
        }

        // 2. 若开启同比（YOY）或环比（MOM），编译为双周期 CTE 对比 SQL
        if (hasCompare) {
            String compareSql = compileCompareSql(req, baseTable, timeColumn, joinsCfg, userRole, userAttrs);
            return new CompiledQuery(compareSql, null);
        }

        // 3. 标准明细/动态 Join 语义 SQL 编译
        String sql = compileBaseSql(req, baseTable, timeColumn, joinsCfg, userRole, userAttrs,
                req.getStartDate(), req.getEndDate(), true);
        return new CompiledQuery(sql, null);
    }

    private String compileBaseSql(MetricQueryRequest req,
                                  String baseTable,
                                  String timeColumn,
                                  List<Map<String, Object>> joinsCfg,
                                  String userRole,
                                  Map<String, String> userAttrs,
                                  String startDate,
                                  String endDate,
                                  boolean applyLimit) {

        List<String> selectClauses = new ArrayList<>();
        List<String> groupByClauses = new ArrayList<>();

        if (req.getDimensions() != null) {
            for (String dimCode : req.getDimensions()) {
                Map<String, Object> dim = metaJdbc.queryForMap(
                        "SELECT sql_expr, is_time_dim FROM dmp_dimension WHERE model_code = ? AND dim_code = ?",
                        req.getModelCode(), dimCode);
                String rawExpr = String.valueOf(dim.get("sql_expr"));
                boolean isTimeDim = Boolean.TRUE.equals(dim.get("is_time_dim"));
                String expr = applyTimeGranularity(rawExpr, isTimeDim, req.getTimeGranularity());
                String maskedExpr = securityPolicyService.applyColumnMasking(req.getModelCode(), dimCode, expr, userRole);
                selectClauses.add(maskedExpr + " AS " + dimCode);
                groupByClauses.add(maskedExpr);
            }
        }

        Map<String, String> metricFormulas = new LinkedHashMap<>();
        for (String metricCode : req.getMetrics()) {
            String formula = metaJdbc.queryForObject(
                    "SELECT formula_expr FROM dmp_metric_definition " +
                    "WHERE model_code = ? AND metric_code = ? AND status = 'published'",
                    String.class, req.getModelCode(), metricCode);
            metricFormulas.put(metricCode, formula);
            selectClauses.add(formula + " AS " + metricCode);
        }

        List<String> whereClauses = new ArrayList<>();
        if (startDate != null && !startDate.isBlank()) {
            whereClauses.add("t." + timeColumn + " >= DATE '" + sanitizeLiteral(startDate) + "'");
        }
        if (endDate != null && !endDate.isBlank()) {
            whereClauses.add("t." + timeColumn + " <= DATE '" + sanitizeLiteral(endDate) + "'");
        }
        if (req.getFilters() != null) {
            for (Map.Entry<String, String> entry : req.getFilters().entrySet()) {
                String expr = metaJdbc.queryForObject(
                        "SELECT sql_expr FROM dmp_dimension WHERE model_code = ? AND dim_code = ?",
                        String.class, req.getModelCode(), entry.getKey());
                whereClauses.add(buildFilterPredicate(expr, entry.getValue()));
            }
        }
        whereClauses.addAll(securityPolicyService.resolveRlsPredicates(req.getModelCode(), userRole, userAttrs));

        StringBuilder sql = new StringBuilder();
        sql.append("SELECT ").append(String.join(", ", selectClauses))
           .append(" FROM ").append(baseTable).append(" t ");

        for (Map<String, Object> join : joinsCfg) {
            String joinType = String.valueOf(join.getOrDefault("type", "LEFT")).toUpperCase();
            String joinTable = String.valueOf(join.get("table"));
            String alias = String.valueOf(join.get("name"));
            String onClause = String.valueOf(join.get("on"));
            sql.append(joinType).append(" JOIN ").append(joinTable).append(" ").append(alias)
               .append(" ON ").append(onClause).append(" ");
        }

        if (!whereClauses.isEmpty()) {
            sql.append("WHERE ").append(whereClauses.stream().collect(Collectors.joining(" AND "))).append(" ");
        }
        if (!groupByClauses.isEmpty()) {
            sql.append("GROUP BY ").append(String.join(", ", groupByClauses)).append(" ");
        }
        appendHavingClause(sql, req, metricFormulas, false);
        if (applyLimit) {
            appendOrderByAndLimit(sql, req, null);
        }
        return sql.toString().trim();
    }

    private String compileCompareSql(MetricQueryRequest req,
                                     String baseTable,
                                     String timeColumn,
                                     List<Map<String, Object>> joinsCfg,
                                     String userRole,
                                     Map<String, String> userAttrs) {

        LocalDate currStart = LocalDate.parse(req.getStartDate());
        LocalDate currEnd = LocalDate.parse(req.getEndDate());
        boolean isYoy = "YOY".equalsIgnoreCase(req.getCompareType());
        LocalDate prevStart = isYoy ? currStart.minusYears(1) : currStart.minusMonths(1);
        LocalDate prevEnd = isYoy ? currEnd.minusYears(1) : currEnd.minusMonths(1);

        String currSql = compileBaseSql(req, baseTable, timeColumn, joinsCfg, userRole, userAttrs,
                currStart.toString(), currEnd.toString(), false);
        String prevSql = compileBaseSql(req, baseTable, timeColumn, joinsCfg, userRole, userAttrs,
                prevStart.toString(), prevEnd.toString(), false);

        List<String> dims = req.getDimensions() == null ? List.of() : req.getDimensions();
        List<String> nonTimeDims = dims.stream()
                .filter(d -> !d.equalsIgnoreCase(timeColumn))
                .toList();

        List<String> outerSelect = new ArrayList<>();
        for (String d : dims) {
            outerSelect.add("c." + d);
        }
        for (String m : req.getMetrics()) {
            outerSelect.add("c." + m);
            outerSelect.add("COALESCE(p." + m + ", 0) AS " + m + "_prev");
            outerSelect.add("CASE WHEN COALESCE(p." + m + ", 0) = 0 THEN NULL ELSE (c." + m + " - p." + m + ") / p." + m + " END AS " + m + "_growth_rate");
        }

        String joinCond = nonTimeDims.isEmpty()
                ? "1 = 1"
                : nonTimeDims.stream().map(d -> "c." + d + " = p." + d).collect(Collectors.joining(" AND "));

        StringBuilder sb = new StringBuilder();
        sb.append("WITH curr_period AS (").append(currSql).append("), prev_period AS (").append(prevSql).append(") ")
          .append("SELECT ").append(String.join(", ", outerSelect))
          .append(" FROM curr_period c LEFT JOIN prev_period p ON ").append(joinCond).append(" ");
        appendOrderByAndLimit(sb, req, "c.");
        return sb.toString().trim();
    }

    @SuppressWarnings("unchecked")
    private String matchPreAggregation(MetricQueryRequest req, List<Map<String, Object>> preAggsCfg) {
        List<String> reqDims = req.getDimensions() == null ? List.of() : req.getDimensions();
        Set<String> filterDims = req.getFilters() == null ? Set.of() : req.getFilters().keySet();

        for (Map<String, Object> pa : preAggsCfg) {
            List<String> paDims = (List<String>) pa.getOrDefault("dimensions", List.of());
            List<String> paMetrics = (List<String>) pa.getOrDefault("metrics", List.of());
            if (paDims.containsAll(reqDims) && paDims.containsAll(filterDims) && paMetrics.containsAll(req.getMetrics())) {
                return String.valueOf(pa.get("targetTable"));
            }
        }
        return null;
    }

    private String compilePreAggSql(MetricQueryRequest req, String targetTable, String timeColumn) {
        List<String> selectClauses = new ArrayList<>();
        List<String> groupByClauses = new ArrayList<>();

        if (req.getDimensions() != null) {
            for (String dim : req.getDimensions()) {
                boolean isTime = dim.equalsIgnoreCase(timeColumn);
                String expr = applyTimeGranularity(dim, isTime, req.getTimeGranularity());
                selectClauses.add(expr + " AS " + dim);
                groupByClauses.add(expr);
            }
        }
        for (String metric : req.getMetrics()) {
            selectClauses.add("SUM(" + metric + ") AS " + metric);
        }

        List<String> whereClauses = new ArrayList<>();
        if (req.getStartDate() != null && !req.getStartDate().isBlank()) {
            whereClauses.add(timeColumn + " >= DATE '" + sanitizeLiteral(req.getStartDate()) + "'");
        }
        if (req.getEndDate() != null && !req.getEndDate().isBlank()) {
            whereClauses.add(timeColumn + " <= DATE '" + sanitizeLiteral(req.getEndDate()) + "'");
        }
        if (req.getFilters() != null) {
            for (Map.Entry<String, String> entry : req.getFilters().entrySet()) {
                whereClauses.add(buildFilterPredicate(entry.getKey(), entry.getValue()));
            }
        }

        StringBuilder sql = new StringBuilder();
        sql.append("SELECT ").append(String.join(", ", selectClauses))
           .append(" FROM ").append(targetTable).append(" ");
        if (!whereClauses.isEmpty()) {
            sql.append("WHERE ").append(String.join(" AND ", whereClauses)).append(" ");
        }
        if (!groupByClauses.isEmpty()) {
            sql.append("GROUP BY ").append(String.join(", ", groupByClauses)).append(" ");
        }
        appendHavingClause(sql, req, Map.of(), true);
        appendOrderByAndLimit(sql, req, null);
        return sql.toString().trim();
    }

    private void appendHavingClause(StringBuilder sql,
                                    MetricQueryRequest req,
                                    Map<String, String> metricFormulas,
                                    boolean isPreAgg) {
        if (req.getHaving() == null || req.getHaving().isEmpty()) return;
        List<String> preds = new ArrayList<>();
        for (Map<String, Object> h : req.getHaving()) {
            String metric = h.get("metric") == null ? "" : String.valueOf(h.get("metric")).trim();
            String op = h.get("op") == null ? "" : String.valueOf(h.get("op")).trim();
            Object rawVal = h.get("value");
            if (metric.isBlank() || !ALLOWED_HAVING_OPS.contains(op) || rawVal == null) continue;
            if (!metric.matches("^[a-zA-Z_][a-zA-Z0-9_]*$")) continue;
            double num;
            try {
                num = Double.parseDouble(String.valueOf(rawVal));
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (!Double.isFinite(num)) continue;
            String expr = isPreAgg
                    ? "SUM(" + metric + ")"
                    : metricFormulas.getOrDefault(metric, metric);
            preds.add(expr + " " + op + " " + num);
        }
        if (!preds.isEmpty()) {
            sql.append("HAVING ").append(String.join(" AND ", preds)).append(" ");
        }
    }

    private void appendOrderByAndLimit(StringBuilder sql, MetricQueryRequest req, String prefix) {
        if (req.getOrderBy() != null && !req.getOrderBy().isBlank()) {
            String safeCol = req.getOrderBy().trim();
            if (!safeCol.matches("^[a-zA-Z_][a-zA-Z0-9_]*$")) {
                throw new IllegalArgumentException("不合法的排序字段: " + safeCol);
            }
            String dir = "ASC".equalsIgnoreCase(req.getOrderDir()) ? "ASC" : "DESC";
            sql.append("ORDER BY ").append(prefix == null ? "" : prefix).append(safeCol).append(" ").append(dir).append(" ");
        }
        int limit = req.getLimit() == null ? 500 : Math.min(Math.max(req.getLimit(), 1), 10000);
        sql.append("LIMIT ").append(limit);
    }

    private String applyTimeGranularity(String rawExpr, boolean isTimeDim, String granularity) {
        if (!isTimeDim || granularity == null || granularity.isBlank()) {
            return rawExpr;
        }
        String g = granularity.toLowerCase();
        if (!ALLOWED_GRANULARITIES.contains(g)) {
            throw new IllegalArgumentException("不支持的时间粒度: " + granularity);
        }
        return "day".equals(g) ? rawExpr : "CAST(DATE_TRUNC('" + g + "', " + rawExpr + ") AS DATE)";
    }

    private List<Map<String, Object>> parseJsonList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private String buildFilterPredicate(String expr, String rawVal) {
        if (rawVal != null && rawVal.contains(",")) {
            List<String> parts = Arrays.stream(rawVal.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .map(s -> "'" + sanitizeLiteral(s) + "'")
                    .toList();
            if (parts.size() > 1) {
                return expr + " IN (" + String.join(", ", parts) + ")";
            }
        }
        return expr + " = '" + sanitizeLiteral(rawVal == null ? "" : rawVal.trim()) + "'";
    }

    private String sanitizeLiteral(String raw) {
        return raw.replace("'", "''");
    }
}
