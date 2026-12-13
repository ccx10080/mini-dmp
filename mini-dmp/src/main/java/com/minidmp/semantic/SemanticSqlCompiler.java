package com.minidmp.semantic;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.governance.SecurityPolicyService;
import com.minidmp.semantic.model.CompiledQuery;
import com.minidmp.semantic.model.MetricQueryRequest;
import com.minidmp.semantic.model.MetricQueryRequest.AdHocMetricSpec;
import com.minidmp.semantic.model.MetricQueryRequest.FilterNode;
import com.minidmp.semantic.model.MetricQueryRequest.SortSpec;
import com.minidmp.semantic.model.MetricQueryRequest.TableCalcSpec;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 指标语义层 SQL 编译器（M6.1 增强版）：
 * 支持动态 Join 解析、DWS 物化预聚合自动路由（Query Rewrite）、时间粒度聚合、
 * 动态相对时间预设、同比/环比/周环比/日环比（YoY/MoM/WoW/DoD 含时间维度精准对齐）、
 * 复合筛选条件树（AND/OR + 多操作符）、DuckDB GROUPING SETS 真汇总、
 * SQL 窗口函数表计算下推、多列复合排序、HAVING 过滤以及 CLS/RLS 权限改写。
 */
@Service
public class SemanticSqlCompiler {

    private static final Set<String> ALLOWED_GRANULARITIES = Set.of("day", "week", "month", "quarter", "year");
    private static final Set<String> ALLOWED_HAVING_OPS = Set.of(">", ">=", "<", "<=", "=", "!=");
    private static final Set<String> ALLOWED_COMPARE_TYPES = Set.of("YOY", "MOM", "WOW", "DOD");
    private static final Set<String> ALLOWED_PIVOT_TOTAL_MODES = Set.of("ROW", "COL", "BOTH");
    private static final Set<String> ALLOWED_ADHOC_AGGS = Set.of("SUM", "AVG", "COUNT", "COUNT_DISTINCT", "MAX", "MIN");
    private static final Set<String> ALLOWED_EXPR_FUNCS = Set.of("NULLIF", "COALESCE", "ABS", "ROUND", "CAST", "DOUBLE", "AS");
    private static final Pattern EXPR_TOKEN_PATTERN = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]*|\\d+(?:\\.\\d+)?|[+\\-*/(),\\s]");
    public static final Pattern METRIC_REF_PATTERN = Pattern.compile("\\{\\{\\s*([a-zA-Z_][a-zA-Z0-9_]*)\\s*\\}\\}");
    private static final String SAFE_IDENT_REGEX = "^[a-zA-Z_][a-zA-Z0-9_]*$";
    private static final String ISO_DATE_REGEX = "^\\d{4}-\\d{2}-\\d{2}$";
    private static final String NUMERIC_REGEX = "^-?\\d+(\\.\\d+)?$";
    private static final int MAX_FILTER_DEPTH = 10;
    private static final int MAX_METRIC_REF_DEPTH = 10;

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
        return compileQuery(req, userRole, Map.of(), LocalDate.now()).sql();
    }

    public String compile(MetricQueryRequest req, String userRole, Map<String, String> userAttrs) {
        return compileQuery(req, userRole, userAttrs, LocalDate.now()).sql();
    }

    public CompiledQuery compileQuery(MetricQueryRequest req, String userRole, Map<String, String> userAttrs) {
        return compileQuery(req, userRole, userAttrs, LocalDate.now());
    }

    public CompiledQuery compileQuery(MetricQueryRequest req,
                                      String userRole,
                                      Map<String, String> userAttrs,
                                      LocalDate referenceDate) {
        Map<String, Object> model = loadPublishedModel(req.getModelCode());
        String baseTable = model.get("schema_name") + "." + model.get("table_name");
        String timeColumn = String.valueOf(model.get("time_column"));
        List<Map<String, Object>> joinsCfg = parseJsonList(String.valueOf(model.get("joins_cfg")));
        List<Map<String, Object>> preAggsCfg = parseJsonList(String.valueOf(model.get("pre_aggs_cfg")));
        String defaultFilter = extractDefaultFilter(model);

        DateWindow resolvedWindow = resolveDateWindow(req.getStartDate(), req.getEndDate(), req.getDateRangePreset(), referenceDate);
        String effStart = resolvedWindow.startDate();
        String effEnd = resolvedWindow.endDate();

        String compareType = req.getCompareType() == null ? "" : req.getCompareType().trim().toUpperCase();
        boolean hasCompare = !compareType.isBlank()
                && ALLOWED_COMPARE_TYPES.contains(compareType)
                && effStart != null && !effStart.isBlank()
                && effEnd != null && !effEnd.isBlank();

        boolean hasPivotTotals = isPivotTotalEnabled(req);
        boolean hasTableCalcs = req.getTableCalcs() != null && !req.getTableCalcs().isEmpty();
        boolean hasAdHocMetrics = req.getAdHocMetrics() != null && !req.getAdHocMetrics().isEmpty();
        if ((req.getMetrics() == null || req.getMetrics().isEmpty()) && !hasAdHocMetrics) {
            throw new IllegalArgumentException("metrics 与 adHocMetrics 不能同时为空");
        }

        LocalDate effRefDate = referenceDate == null ? LocalDate.now() : referenceDate;

        // 1. 尝试命中 DWS 物化预聚合宽表（仅在无同比环比、无角色权限改写、无真汇总、无临时计算字段、无窗口表计算、无模型默认过滤且全为严格可加指标时安全路由）
        if (!hasCompare && !hasPivotTotals && !hasTableCalcs && !hasAdHocMetrics
                && defaultFilter.isBlank() && (userRole == null || userRole.isBlank())) {
            String matchedPreAgg = matchPreAggregation(req, preAggsCfg, timeColumn, effRefDate);
            if (matchedPreAgg != null) {
                String fastSql = compilePreAggSql(req, matchedPreAgg, timeColumn, effStart, effEnd);
                return new CompiledQuery(fastSql, matchedPreAgg);
            }
        }

        // 2. 若开启同比/环比/周环比/日环比，编译为双周期 CTE 对比 SQL（支持时间维度精准偏移对齐）
        if (hasCompare) {
            BaseSqlResult compareRes = compileCompareSql(
                    req, baseTable, timeColumn, joinsCfg, defaultFilter, userRole, userAttrs, effStart, effEnd, compareType, !hasTableCalcs, effRefDate);
            String compareSql = hasTableCalcs ? wrapWithTableCalcs(compareRes.sql(), req) : compareRes.sql();
            return new CompiledQuery(compareSql, null, compareRes.prunedJoins(), compareRes.warnings());
        }

        // 3. 标准明细/动态 Join 语义 SQL 编译（支持 GROUPING SETS 真汇总、按需 Join 裁剪与窗口函数表计算）
        BaseSqlResult baseRes = compileBaseSql(
                req, baseTable, timeColumn, joinsCfg, defaultFilter, userRole, userAttrs, effStart, effEnd, !hasTableCalcs, hasPivotTotals, effRefDate);
        String sql = hasTableCalcs ? wrapWithTableCalcs(baseRes.sql(), req) : baseRes.sql();
        return new CompiledQuery(sql, null, baseRes.prunedJoins(), baseRes.warnings());
    }

    /**
     * 编译维度候选值级联查询 SQL（用于多维筛选器联动与高基数维度远程模糊搜索）。
     */
    public String compileDimensionValuesSql(String modelCode,
                                            String targetDim,
                                            MetricQueryRequest contextReq,
                                            String keyword,
                                            int limit,
                                            String userRole,
                                            Map<String, String> userAttrs,
                                            LocalDate referenceDate) {
        Map<String, Object> model = loadPublishedModel(modelCode);
        String baseTable = model.get("schema_name") + "." + model.get("table_name");
        String timeColumn = String.valueOf(model.get("time_column"));
        List<Map<String, Object>> joinsCfg = parseJsonList(String.valueOf(model.get("joins_cfg")));
        String defaultFilter = extractDefaultFilter(model);

        String rawExpr = queryDimSqlExpr(modelCode, targetDim);
        String maskedExpr = securityPolicyService.applyColumnMasking(modelCode, targetDim, rawExpr, userRole);

        List<String> whereClauses = new ArrayList<>();
        whereClauses.add(maskedExpr + " IS NOT NULL");
        if (!defaultFilter.isBlank()) {
            whereClauses.add("(" + defaultFilter + ")");
        }

        if (contextReq != null) {
            DateWindow window = resolveDateWindow(
                    contextReq.getStartDate(), contextReq.getEndDate(), contextReq.getDateRangePreset(), referenceDate);
            if (window.startDate() != null && !window.startDate().isBlank()) {
                whereClauses.add("t." + timeColumn + " >= DATE '" + sanitizeLiteral(window.startDate()) + "'");
            }
            if (window.endDate() != null && !window.endDate().isBlank()) {
                whereClauses.add("t." + timeColumn + " <= DATE '" + sanitizeLiteral(window.endDate()) + "'");
            }
            if (contextReq.getFilters() != null) {
                for (Map.Entry<String, String> entry : contextReq.getFilters().entrySet()) {
                    if (entry.getKey().equals(targetDim)) continue;
                    String expr = queryDimSqlExpr(modelCode, entry.getKey());
                    whereClauses.add(buildLegacyFilterPredicate(expr, entry.getValue()));
                }
            }
            if (contextReq.getFilterTree() != null) {
                String treePred = compileFilterNode(contextReq.getFilterTree(), modelCode, false, targetDim, 0);
                if (treePred != null && !treePred.isBlank()) {
                    whereClauses.add(treePred);
                }
            }
        }

        if (keyword != null && !keyword.isBlank()) {
            whereClauses.add("LOWER(CAST(" + maskedExpr + " AS VARCHAR)) LIKE '%" + sanitizeLiteral(keyword.trim().toLowerCase()) + "%'");
        }
        whereClauses.addAll(securityPolicyService.resolveRlsPredicates(modelCode, userRole, userAttrs));

        List<String> refFragments = new ArrayList<>();
        refFragments.add(maskedExpr);
        refFragments.addAll(whereClauses);
        JoinResolution joinRes = resolveActiveJoins(joinsCfg, refFragments);

        int safeLimit = Math.min(Math.max(limit, 1), 500);
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT DISTINCT ").append(maskedExpr).append(" AS val FROM ").append(baseTable).append(" t ");
        appendJoins(sql, joinRes.activeJoins());
        if (!whereClauses.isEmpty()) {
            sql.append("WHERE ").append(String.join(" AND ", whereClauses)).append(" ");
        }
        sql.append("ORDER BY val ASC LIMIT ").append(safeLimit);
        return sql.toString().trim();
    }

    /**
     * 编译单元格明细穿透 SQL（M6.2）：
     * 根据当前分析的筛选条件与点击单元格的行列维度坐标，穿透查询底层宽表/主表原始明细记录，
     * 并强制套用模型关联 Join、CLS 字段脱敏与 RLS 行级权限隔离。
     */
    public String compileDrillthroughSql(MetricQueryRequest req,
                                         String userRole,
                                         Map<String, String> userAttrs,
                                         LocalDate referenceDate) {
        if (req == null || req.getModelCode() == null || req.getModelCode().isBlank()) {
            throw new IllegalArgumentException("modelCode 不能为空");
        }
        Map<String, Object> model = loadPublishedModel(req.getModelCode());
        String baseTable = model.get("schema_name") + "." + model.get("table_name");
        String timeColumn = String.valueOf(model.get("time_column"));
        List<Map<String, Object>> joinsCfg = parseJsonList(String.valueOf(model.get("joins_cfg")));

        List<String> selectClauses = new ArrayList<>();
        Set<String> selectedAliases = new HashSet<>();
        Set<String> selectedBaseCols = new HashSet<>();

        // 1. 优先选出模型已定义的全部维度（逐列应用 CLS 脱敏）
        List<Map<String, Object>> dims = metaJdbc.queryForList(
                "SELECT dim_code, sql_expr FROM dmp_dimension WHERE model_code = ? ORDER BY id ASC",
                req.getModelCode());
        for (Map<String, Object> d : dims) {
            String dimCode = String.valueOf(d.get("dim_code")).trim();
            String rawExpr = String.valueOf(d.get("sql_expr")).trim();
            if (dimCode.isBlank() || rawExpr.isBlank()) continue;
            String maskedExpr = securityPolicyService.applyColumnMasking(req.getModelCode(), dimCode, rawExpr, userRole);
            selectClauses.add(maskedExpr + " AS " + dimCode);
            selectedAliases.add(dimCode.toLowerCase());
            if (rawExpr.toLowerCase().startsWith("t.") && rawExpr.length() > 2) {
                selectedBaseCols.add(rawExpr.substring(2).trim().toLowerCase());
            }
        }

        // 2. 补充主表其余业务明细列（如订单号、用户ID、金额等），同样套用 CLS 脱敏
        Object primaryTableId = model.get("primary_table_id");
        if (primaryTableId != null) {
            try {
                List<Map<String, Object>> cols = metaJdbc.queryForList(
                        "SELECT column_name FROM dmp_column_asset WHERE table_id = ? ORDER BY id ASC",
                        primaryTableId);
                for (Map<String, Object> c : cols) {
                    String colName = String.valueOf(c.get("column_name")).trim();
                    if (!colName.matches(SAFE_IDENT_REGEX)) continue;
                    String lower = colName.toLowerCase();
                    if (selectedAliases.contains(lower) || selectedBaseCols.contains(lower)) continue;
                    String maskedExpr = securityPolicyService.applyColumnMasking(
                            req.getModelCode(), colName, "t." + colName, userRole);
                    selectClauses.add(maskedExpr + " AS " + colName);
                    selectedAliases.add(lower);
                    selectedBaseCols.add(lower);
                }
            } catch (Exception ignored) {
                // 元数据列资产为空或未注册时跳过补充
            }
        }

        if (selectClauses.isEmpty()) {
            selectClauses.add("t.*");
        }

        // 3. 拼装模型默认过滤 + 时间窗口 + 复合筛选条件 + RLS 行级权限谓词
        String defaultFilter = extractDefaultFilter(model);
        DateWindow resolvedWindow = resolveDateWindow(
                req.getStartDate(), req.getEndDate(), req.getDateRangePreset(), referenceDate);
        List<String> whereClauses = new ArrayList<>();
        if (!defaultFilter.isBlank()) {
            whereClauses.add("(" + defaultFilter + ")");
        }
        if (resolvedWindow.startDate() != null && !resolvedWindow.startDate().isBlank()) {
            whereClauses.add("t." + timeColumn + " >= DATE '" + sanitizeLiteral(resolvedWindow.startDate()) + "'");
        }
        if (resolvedWindow.endDate() != null && !resolvedWindow.endDate().isBlank()) {
            whereClauses.add("t." + timeColumn + " <= DATE '" + sanitizeLiteral(resolvedWindow.endDate()) + "'");
        }
        appendFilterPredicates(whereClauses, req, false);
        whereClauses.addAll(securityPolicyService.resolveRlsPredicates(req.getModelCode(), userRole, userAttrs));

        List<String> refFragments = new ArrayList<>(selectClauses);
        refFragments.addAll(whereClauses);
        JoinResolution joinRes = resolveActiveJoins(joinsCfg, refFragments);

        int safeLimit = req.getLimit() == null ? 200 : Math.min(Math.max(req.getLimit(), 1), 1000);
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT ").append(String.join(", ", selectClauses))
           .append(" FROM ").append(baseTable).append(" t ");
        appendJoins(sql, joinRes.activeJoins());
        if (!whereClauses.isEmpty()) {
            sql.append("WHERE ").append(String.join(" AND ", whereClauses)).append(" ");
        }
        if (timeColumn != null && timeColumn.matches(SAFE_IDENT_REGEX)) {
            sql.append("ORDER BY t.").append(timeColumn).append(" DESC ");
        }
        sql.append("LIMIT ").append(safeLimit);
        return sql.toString().trim();
    }

    private Map<String, Object> loadPublishedModel(String modelCode) {
        try {
            return metaJdbc.queryForMap(
                    "SELECT m.model_code, m.primary_table_id, m.time_column, m.joins_cfg, m.pre_aggs_cfg, m.default_filter, t.schema_name, t.table_name " +
                    "FROM dmp_semantic_model m JOIN dmp_table_asset t ON m.primary_table_id = t.id " +
                    "WHERE m.model_code = ? AND m.status = 'published'",
                    modelCode);
        } catch (Exception fallbackEx) {
            return metaJdbc.queryForMap(
                    "SELECT m.model_code, m.primary_table_id, m.time_column, m.joins_cfg, m.pre_aggs_cfg, t.schema_name, t.table_name " +
                    "FROM dmp_semantic_model m JOIN dmp_table_asset t ON m.primary_table_id = t.id " +
                    "WHERE m.model_code = ? AND m.status = 'published'",
                    modelCode);
        }
    }

    private String extractDefaultFilter(Map<String, Object> model) {
        Object val = model.get("default_filter");
        return val == null ? "" : String.valueOf(val).trim();
    }

    private String queryDimSqlExpr(String modelCode, String dimCode) {
        return metaJdbc.queryForObject(
                "SELECT sql_expr FROM dmp_dimension WHERE model_code = ? AND dim_code = ?",
                String.class, modelCode, dimCode);
    }

    private void appendJoins(StringBuilder sql, List<Map<String, Object>> joinsCfg) {
        for (Map<String, Object> join : joinsCfg) {
            String joinType = String.valueOf(join.getOrDefault("type", "LEFT")).toUpperCase();
            String joinTable = String.valueOf(join.get("table"));
            String alias = String.valueOf(join.get("name"));
            String onClause = String.valueOf(join.get("on"));
            sql.append(joinType).append(" JOIN ").append(joinTable).append(" ").append(alias)
               .append(" ON ").append(onClause).append(" ");
        }
    }

    /**
     * 按需 Join 裁剪 + 雪花模型多跳传递依赖解析（P2）：
     * 1) 非 LEFT JOIN（如 INNER/RIGHT/FULL）可能影响行数，始终保留；
     * 2) LEFT JOIN 仅在被 SELECT/WHERE/指标公式直接引用，或被其他已保留维表的 ON 条件传递引用（雪花链）时保留；
     * 3) 未被引用的 LEFT JOIN 自动裁剪以减少扫描与不必要的扇出风险。
     */
    private JoinResolution resolveActiveJoins(List<Map<String, Object>> joinsCfg, List<String> sqlFragments) {
        if (joinsCfg == null || joinsCfg.isEmpty()) {
            return new JoinResolution(List.of(), List.of());
        }
        String combinedSql = String.join(" ", sqlFragments);
        Map<String, Map<String, Object>> byAlias = new LinkedHashMap<>();
        Set<String> requiredAliases = new LinkedHashSet<>();

        for (Map<String, Object> j : joinsCfg) {
            String alias = j.get("name") == null ? "" : String.valueOf(j.get("name")).trim();
            String joinType = String.valueOf(j.getOrDefault("type", "LEFT")).trim().toUpperCase();
            if (!alias.isBlank()) {
                byAlias.put(alias, j);
            }
            if (!"LEFT".equals(joinType)) {
                if (!alias.isBlank()) requiredAliases.add(alias);
            } else if (!alias.isBlank() && isAliasReferenced(combinedSql, alias)) {
                requiredAliases.add(alias);
            }
        }

        // 雪花模型多跳传递闭包：若已保留维表的 ON 条件引用了上游维表别名，则一并保留上游维表
        boolean changed = true;
        int guard = 0;
        while (changed && guard++ <= joinsCfg.size()) {
            changed = false;
            List<String> snapshot = new ArrayList<>(requiredAliases);
            for (String activeAlias : snapshot) {
                Map<String, Object> activeJoin = byAlias.get(activeAlias);
                if (activeJoin == null) continue;
                String onClause = activeJoin.get("on") == null ? "" : String.valueOf(activeJoin.get("on"));
                for (String candidateAlias : byAlias.keySet()) {
                    if (candidateAlias.equals(activeAlias) || requiredAliases.contains(candidateAlias)) continue;
                    if (isAliasReferenced(onClause, candidateAlias)) {
                        requiredAliases.add(candidateAlias);
                        changed = true;
                    }
                }
            }
        }

        List<Map<String, Object>> activeJoins = new ArrayList<>();
        List<String> prunedJoins = new ArrayList<>();
        for (Map<String, Object> j : joinsCfg) {
            String alias = j.get("name") == null ? "" : String.valueOf(j.get("name")).trim();
            String joinType = String.valueOf(j.getOrDefault("type", "LEFT")).trim().toUpperCase();
            if (alias.isBlank() || !"LEFT".equals(joinType) || requiredAliases.contains(alias)) {
                activeJoins.add(j);
            } else {
                prunedJoins.add(alias);
            }
        }
        return new JoinResolution(activeJoins, prunedJoins);
    }

    private boolean isAliasReferenced(String sqlText, String alias) {
        if (sqlText == null || sqlText.isBlank() || alias == null || alias.isBlank()) return false;
        Pattern p = Pattern.compile("\\b" + Pattern.quote(alias) + "\\.");
        return p.matcher(sqlText).find();
    }

    /**
     * 运行态扇出告警（P2）：当实际参与查询的维表存在 1:N / M:N 基数，且查询包含严格可加指标时，输出扇出膨胀提醒。
     */
    private List<String> detectFanoutWarnings(List<Map<String, Object>> activeJoins, Map<String, String> metricFormulas) {
        if (activeJoins == null || activeJoins.isEmpty() || metricFormulas == null || metricFormulas.isEmpty()) {
            return List.of();
        }
        boolean hasAdditiveMetric = metricFormulas.values().stream().anyMatch(SemanticSqlCompiler::isStrictlyAdditiveFormula);
        if (!hasAdditiveMetric) {
            return List.of();
        }
        List<String> warnings = new ArrayList<>();
        for (Map<String, Object> j : activeJoins) {
            String card = j.get("cardinality") == null ? "N:1" : String.valueOf(j.get("cardinality")).trim().toUpperCase();
            if ("1:N".equals(card) || "M:N".equals(card)) {
                String alias = j.get("name") == null ? String.valueOf(j.get("table")) : String.valueOf(j.get("name"));
                warnings.add("关联维表 [" + alias + "] 基数为 " + card + "，与可加指标同时查询可能触发扇出膨胀（Fan-out），请核对聚合口径");
            }
        }
        return warnings;
    }

    private record JoinResolution(List<Map<String, Object>> activeJoins, List<String> prunedJoins) {}
    private record BaseSqlResult(String sql, List<String> prunedJoins, List<String> warnings) {}

    private BaseSqlResult compileBaseSql(MetricQueryRequest req,
                                         String baseTable,
                                         String timeColumn,
                                         List<Map<String, Object>> joinsCfg,
                                         String defaultFilter,
                                         String userRole,
                                         Map<String, String> userAttrs,
                                         String startDate,
                                         String endDate,
                                         boolean applyLimit,
                                         boolean useGroupingSets,
                                         LocalDate referenceDate) {

        List<String> selectClauses = new ArrayList<>();
        List<String> groupByClauses = new ArrayList<>();
        Map<String, String> dimExprMap = new LinkedHashMap<>();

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
                dimExprMap.put(dimCode, maskedExpr);
            }
        }

        boolean emitGroupingSets = useGroupingSets && !groupByClauses.isEmpty();
        if (emitGroupingSets) {
            selectClauses.add("GROUPING(" + String.join(", ", groupByClauses) + ") AS _grouping_id");
        }

        Map<String, MetricFormulaSpec> allPublishedSpecs = loadAllPublishedMetricSpecs(req.getModelCode());
        Map<String, String> modifierExprMap = loadModelModifierExprMap(req.getModelCode());
        Map<String, String> allResolvedPublished = new LinkedHashMap<>();
        Map<String, String> metricFormulas = new LinkedHashMap<>();
        if (req.getMetrics() != null) {
            for (String metricCode : req.getMetrics()) {
                if (!allPublishedSpecs.containsKey(metricCode)) {
                    throw new IllegalArgumentException("未找到已发布的指标定义: " + metricCode);
                }
                String resolvedFormula = resolveMetricFormulaWithSpec(
                        metricCode, allPublishedSpecs, modifierExprMap, timeColumn, referenceDate);
                allResolvedPublished.put(metricCode, resolvedFormula);
                metricFormulas.put(metricCode, resolvedFormula);
                selectClauses.add(resolvedFormula + " AS " + metricCode);
            }
        }
        if (req.getAdHocMetrics() != null && !req.getAdHocMetrics().isEmpty()) {
            for (String mc : allPublishedSpecs.keySet()) {
                allResolvedPublished.computeIfAbsent(mc, k -> resolveMetricFormulaWithSpec(
                        k, allPublishedSpecs, modifierExprMap, timeColumn, referenceDate));
            }
            for (AdHocMetricSpec spec : req.getAdHocMetrics()) {
                if (spec == null) continue;
                String code = validateIdent(spec.getCode(), "临时计算字段编码");
                String compiledExpr = compileAdHocMetricExpr(spec, req.getModelCode(), allResolvedPublished);
                metricFormulas.put(code, compiledExpr);
                selectClauses.add(compiledExpr + " AS " + code);
            }
        }

        List<String> whereClauses = new ArrayList<>();
        if (defaultFilter != null && !defaultFilter.isBlank()) {
            whereClauses.add("(" + defaultFilter + ")");
        }
        if (startDate != null && !startDate.isBlank()) {
            whereClauses.add("t." + timeColumn + " >= DATE '" + sanitizeLiteral(startDate) + "'");
        }
        if (endDate != null && !endDate.isBlank()) {
            whereClauses.add("t." + timeColumn + " <= DATE '" + sanitizeLiteral(endDate) + "'");
        }
        appendFilterPredicates(whereClauses, req, false);
        whereClauses.addAll(securityPolicyService.resolveRlsPredicates(req.getModelCode(), userRole, userAttrs));

        List<String> refFragments = new ArrayList<>(selectClauses);
        refFragments.addAll(whereClauses);
        JoinResolution joinRes = resolveActiveJoins(joinsCfg, refFragments);
        List<String> warnings = detectFanoutWarnings(joinRes.activeJoins(), metricFormulas);

        StringBuilder sql = new StringBuilder();
        sql.append("SELECT ").append(String.join(", ", selectClauses))
           .append(" FROM ").append(baseTable).append(" t ");

        appendJoins(sql, joinRes.activeJoins());

        if (!whereClauses.isEmpty()) {
            sql.append("WHERE ").append(String.join(" AND ", whereClauses)).append(" ");
        }
        if (!groupByClauses.isEmpty()) {
            if (emitGroupingSets) {
                sql.append(buildGroupingSetsClause(req, dimExprMap, groupByClauses)).append(" ");
            } else {
                sql.append("GROUP BY ").append(String.join(", ", groupByClauses)).append(" ");
            }
        }
        appendHavingClause(sql, req, metricFormulas, false);
        if (applyLimit) {
            appendOrderByAndLimit(sql, req, null);
        }
        return new BaseSqlResult(sql.toString().trim(), joinRes.prunedJoins(), warnings);
    }

    private String buildGroupingSetsClause(MetricQueryRequest req,
                                           Map<String, String> dimExprMap,
                                           List<String> allDimExprs) {
        String mode = req.getPivotTotalMode().trim().toUpperCase();
        List<String> rowExprs = resolveDimExprSubset(req.getRowDims(), dimExprMap);
        List<String> colExprs = resolveDimExprSubset(req.getColDims(), dimExprMap);

        // 若未显式传 rowDims/colDims，则默认全部维度作为行维度
        if (rowExprs.isEmpty() && colExprs.isEmpty()) {
            rowExprs = new ArrayList<>(allDimExprs);
        }

        Set<List<String>> sets = new LinkedHashSet<>();
        // 1. 明细粒度组合
        sets.add(new ArrayList<>(allDimExprs));
        // 2. 行汇总（仅按行维聚合）
        if (("ROW".equals(mode) || "BOTH".equals(mode)) && !rowExprs.isEmpty()) {
            sets.add(rowExprs);
        }
        // 3. 列汇总（仅按列维聚合）
        if (("COL".equals(mode) || "BOTH".equals(mode)) && !colExprs.isEmpty()) {
            sets.add(colExprs);
        }
        // 4. 全局总计
        sets.add(List.of());

        String rendered = sets.stream()
                .map(list -> "(" + String.join(", ", list) + ")")
                .collect(Collectors.joining(", "));
        return "GROUP BY GROUPING SETS (" + rendered + ")";
    }

    private List<String> resolveDimExprSubset(List<String> dimCodes, Map<String, String> dimExprMap) {
        if (dimCodes == null || dimCodes.isEmpty()) return List.of();
        List<String> exprs = new ArrayList<>();
        for (String code : dimCodes) {
            String expr = dimExprMap.get(code);
            if (expr != null) {
                exprs.add(expr);
            }
        }
        return exprs;
    }

    private BaseSqlResult compileCompareSql(MetricQueryRequest req,
                                            String baseTable,
                                            String timeColumn,
                                            List<Map<String, Object>> joinsCfg,
                                            String defaultFilter,
                                            String userRole,
                                            Map<String, String> userAttrs,
                                            String startDate,
                                            String endDate,
                                            String compareType,
                                            boolean applyLimit,
                                            LocalDate referenceDate) {

        LocalDate currStart = LocalDate.parse(startDate);
        LocalDate currEnd = LocalDate.parse(endDate);
        LocalDate prevStart;
        LocalDate prevEnd;
        String intervalExpr;

        switch (compareType) {
            case "YOY" -> {
                prevStart = currStart.minusYears(1);
                prevEnd = currEnd.minusYears(1);
                intervalExpr = "INTERVAL 1 YEAR";
            }
            case "MOM" -> {
                prevStart = currStart.minusMonths(1);
                prevEnd = currEnd.minusMonths(1);
                intervalExpr = "INTERVAL 1 MONTH";
            }
            case "WOW" -> {
                prevStart = currStart.minusWeeks(1);
                prevEnd = currEnd.minusWeeks(1);
                intervalExpr = "INTERVAL 7 DAY";
            }
            case "DOD" -> {
                prevStart = currStart.minusDays(1);
                prevEnd = currEnd.minusDays(1);
                intervalExpr = "INTERVAL 1 DAY";
            }
            default -> throw new IllegalArgumentException("不支持的对比类型: " + compareType);
        }

        BaseSqlResult currRes = compileBaseSql(req, baseTable, timeColumn, joinsCfg, defaultFilter, userRole, userAttrs,
                currStart.toString(), currEnd.toString(), false, false, currEnd);
        BaseSqlResult prevRes = compileBaseSql(req, baseTable, timeColumn, joinsCfg, defaultFilter, userRole, userAttrs,
                prevStart.toString(), prevEnd.toString(), false, false, prevEnd);

        List<String> dims = req.getDimensions() == null ? List.of() : req.getDimensions();
        Set<String> timeDimSet = resolveTimeDims(req.getModelCode(), dims, timeColumn);

        List<String> outerSelect = new ArrayList<>();
        for (String d : dims) {
            outerSelect.add("c." + d);
        }
        List<String> allMetricCodes = new ArrayList<>();
        if (req.getMetrics() != null) allMetricCodes.addAll(req.getMetrics());
        if (req.getAdHocMetrics() != null) {
            for (AdHocMetricSpec spec : req.getAdHocMetrics()) {
                if (spec != null && spec.getCode() != null && !spec.getCode().isBlank()) {
                    allMetricCodes.add(validateIdent(spec.getCode(), "临时计算字段编码"));
                }
            }
        }
        for (String m : allMetricCodes) {
            outerSelect.add("c." + m);
            outerSelect.add("COALESCE(p." + m + ", 0) AS " + m + "_prev");
            outerSelect.add("CASE WHEN COALESCE(p." + m + ", 0) = 0 THEN NULL ELSE (c." + m + " - p." + m + ") / p." + m + " END AS " + m + "_growth_rate");
        }

        List<String> joinConds = new ArrayList<>();
        for (String d : dims) {
            if (timeDimSet.contains(d)) {
                joinConds.add("CAST(c." + d + " AS DATE) = CAST(p." + d + " + " + intervalExpr + " AS DATE)");
            } else {
                joinConds.add("c." + d + " IS NOT DISTINCT FROM p." + d);
            }
        }
        String joinCond = joinConds.isEmpty() ? "1 = 1" : String.join(" AND ", joinConds);

        StringBuilder sb = new StringBuilder();
        sb.append("WITH curr_period AS (").append(currRes.sql()).append("), prev_period AS (").append(prevRes.sql()).append(") ")
          .append("SELECT ").append(String.join(", ", outerSelect))
          .append(" FROM curr_period c LEFT JOIN prev_period p ON ").append(joinCond).append(" ");
        if (applyLimit) {
            appendOrderByAndLimit(sb, req, "c.");
        }
        return new BaseSqlResult(sb.toString().trim(), currRes.prunedJoins(), currRes.warnings());
    }

    private Set<String> resolveTimeDims(String modelCode, List<String> dims, String timeColumn) {
        Set<String> result = new HashSet<>();
        if (dims == null || dims.isEmpty()) return result;
        for (String d : dims) {
            if (d.equalsIgnoreCase(timeColumn)) {
                result.add(d);
                continue;
            }
            List<Map<String, Object>> rows = metaJdbc.queryForList(
                    "SELECT is_time_dim FROM dmp_dimension WHERE model_code = ? AND dim_code = ?",
                    modelCode, d);
            if (!rows.isEmpty() && Boolean.TRUE.equals(rows.get(0).get("is_time_dim"))) {
                result.add(d);
            }
        }
        return result;
    }

    private String wrapWithTableCalcs(String innerSql, MetricQueryRequest req) {
        List<String> calcSelects = new ArrayList<>();
        for (TableCalcSpec calc : req.getTableCalcs()) {
            if (calc == null || calc.getType() == null || calc.getMetric() == null) continue;
            String type = calc.getType().trim().toUpperCase();
            String metric = validateIdent(calc.getMetric(), "表计算指标");
            String alias = (calc.getAlias() != null && !calc.getAlias().isBlank())
                    ? validateIdent(calc.getAlias(), "表计算别名")
                    : "_calc_" + type.toLowerCase() + "_" + metric;

            String partitionClause = "";
            if (calc.getPartitionBy() != null && !calc.getPartitionBy().isEmpty()) {
                List<String> pCols = calc.getPartitionBy().stream()
                        .map(c -> validateIdent(c, "分区字段"))
                        .toList();
                partitionClause = "PARTITION BY " + String.join(", ", pCols);
            }

            String orderCol = (calc.getOrderBy() != null && !calc.getOrderBy().isBlank())
                    ? validateIdent(calc.getOrderBy(), "窗口排序字段")
                    : metric;
            String orderDir = "ASC".equalsIgnoreCase(calc.getOrderDir()) ? "ASC" : "DESC";

            String expr;
            switch (type) {
                case "RANK" -> expr = "RANK() OVER (" + joinWindowClauses(partitionClause, "ORDER BY " + orderCol + " " + orderDir) + ")";
                case "DENSE_RANK" -> expr = "DENSE_RANK() OVER (" + joinWindowClauses(partitionClause, "ORDER BY " + orderCol + " " + orderDir) + ")";
                case "RUNNING_SUM" -> expr = "SUM(" + metric + ") OVER (" + joinWindowClauses(partitionClause, "ORDER BY " + orderCol + " " + orderDir + " ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW") + ")";
                case "PCT_OF_TOTAL" -> {
                    String overSpec = partitionClause.isEmpty() ? "()" : "(" + partitionClause + ")";
                    expr = "CASE WHEN SUM(" + metric + ") OVER " + overSpec + " = 0 THEN 0.0 ELSE CAST(" + metric + " AS DOUBLE) / SUM(" + metric + ") OVER " + overSpec + " END";
                }
                default -> throw new IllegalArgumentException("不支持的表计算类型: " + calc.getType());
            }
            calcSelects.add(expr + " AS " + alias);
        }

        if (calcSelects.isEmpty()) {
            StringBuilder fallback = new StringBuilder(innerSql).append(" ");
            appendOrderByAndLimit(fallback, req, null);
            return fallback.toString().trim();
        }

        StringBuilder sb = new StringBuilder();
        sb.append("WITH base_agg AS (").append(innerSql).append(") ")
          .append("SELECT base_agg.*, ").append(String.join(", ", calcSelects))
          .append(" FROM base_agg ");
        appendOrderByAndLimit(sb, req, null);
        return sb.toString().trim();
    }

    private String joinWindowClauses(String part, String order) {
        if (part == null || part.isBlank()) return order;
        if (order == null || order.isBlank()) return part;
        return part + " " + order;
    }

    /**
     * 判断指标公式是否为严格可加口径（仅允许纯 SUM/COUNT 且不含 DISTINCT、除法/比率、AVG/MIN/MAX/分位数等非可加函数），
     * 防止在 DWS 预聚合宽表上执行 SUM(metric) 二次汇总导致口径失真。
     */
    public static boolean isStrictlyAdditiveFormula(String formula) {
        if (formula == null || formula.isBlank()) return false;
        String upper = formula.trim().toUpperCase().replaceAll("\\s+", " ");
        if (upper.contains("DISTINCT") || upper.contains("/")
                || upper.contains("AVG(") || upper.contains("MIN(") || upper.contains("MAX(")
                || upper.contains("STDDEV") || upper.contains("VARIANCE")
                || upper.contains("PERCENTILE") || upper.contains("MEDIAN")
                || upper.contains("QUANTILE") || upper.contains("APPROX_")) {
            return false;
        }
        return upper.matches("^(COALESCE\\s*\\(\\s*)?(SUM|COUNT)\\s*\\(.*");
    }

    @SuppressWarnings("unchecked")
    private String matchPreAggregation(MetricQueryRequest req,
                                       List<Map<String, Object>> preAggsCfg,
                                       String timeColumn,
                                       LocalDate referenceDate) {
        if (preAggsCfg == null || preAggsCfg.isEmpty() || req.getMetrics() == null || req.getMetrics().isEmpty()) {
            return null;
        }
        // 预聚合口径安全校验：任一请求指标（展开 {{metric}} 符号引用及限定词/时间窗后）非严格可加或含动态时间窗，强制回退明细事实表
        Map<String, MetricFormulaSpec> publishedSpecs = loadAllPublishedMetricSpecs(req.getModelCode());
        Map<String, String> modifierExprMap = loadModelModifierExprMap(req.getModelCode());
        for (String metricCode : req.getMetrics()) {
            MetricFormulaSpec spec = publishedSpecs.get(metricCode);
            if (spec == null || spec.hasDynamicTimeWindow()) {
                return null;
            }
            String resolved = resolveMetricFormulaWithSpec(metricCode, publishedSpecs, modifierExprMap, timeColumn, referenceDate);
            if (!isStrictlyAdditiveFormula(resolved)) {
                return null;
            }
        }

        List<String> reqDims = req.getDimensions() == null ? List.of() : req.getDimensions();
        Set<String> filterDims = new HashSet<>();
        if (req.getFilters() != null) {
            filterDims.addAll(req.getFilters().keySet());
        }
        collectFilterTreeDims(req.getFilterTree(), filterDims, 0);

        for (Map<String, Object> pa : preAggsCfg) {
            List<String> paDims = (List<String>) pa.getOrDefault("dimensions", List.of());
            List<String> paMetrics = (List<String>) pa.getOrDefault("metrics", List.of());
            if (paDims.containsAll(reqDims) && paDims.containsAll(filterDims) && paMetrics.containsAll(req.getMetrics())) {
                return String.valueOf(pa.get("targetTable"));
            }
        }
        return null;
    }

    private void collectFilterTreeDims(FilterNode node, Set<String> dims, int depth) {
        if (node == null || depth > MAX_FILTER_DEPTH) return;
        if (node.getChildren() != null && !node.getChildren().isEmpty()) {
            for (FilterNode child : node.getChildren()) {
                collectFilterTreeDims(child, dims, depth + 1);
            }
        } else if (node.getDim() != null && !node.getDim().isBlank()) {
            dims.add(node.getDim().trim());
        }
    }

    private String compilePreAggSql(MetricQueryRequest req,
                                    String targetTable,
                                    String timeColumn,
                                    String startDate,
                                    String endDate) {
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
        if (startDate != null && !startDate.isBlank()) {
            whereClauses.add(timeColumn + " >= DATE '" + sanitizeLiteral(startDate) + "'");
        }
        if (endDate != null && !endDate.isBlank()) {
            whereClauses.add(timeColumn + " <= DATE '" + sanitizeLiteral(endDate) + "'");
        }
        appendFilterPredicates(whereClauses, req, true);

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

    private void appendFilterPredicates(List<String> whereClauses, MetricQueryRequest req, boolean isPreAgg) {
        if (req.getFilters() != null) {
            for (Map.Entry<String, String> entry : req.getFilters().entrySet()) {
                String expr = isPreAgg
                        ? validateIdent(entry.getKey(), "筛选维度")
                        : queryDimSqlExpr(req.getModelCode(), entry.getKey());
                whereClauses.add(buildLegacyFilterPredicate(expr, entry.getValue()));
            }
        }
        if (req.getFilterTree() != null) {
            String treePred = compileFilterNode(req.getFilterTree(), req.getModelCode(), isPreAgg, null, 0);
            if (treePred != null && !treePred.isBlank()) {
                whereClauses.add(treePred);
            }
        }
    }

    private String compileFilterNode(FilterNode node,
                                     String modelCode,
                                     boolean isPreAgg,
                                     String excludeDim,
                                     int depth) {
        if (node == null) return null;
        if (depth > MAX_FILTER_DEPTH) {
            throw new IllegalArgumentException("筛选条件树嵌套层数超过最大限制: " + MAX_FILTER_DEPTH);
        }

        if (node.getChildren() != null && !node.getChildren().isEmpty()) {
            String logic = "OR".equalsIgnoreCase(node.getLogic()) ? " OR " : " AND ";
            List<String> parts = new ArrayList<>();
            for (FilterNode child : node.getChildren()) {
                String compiled = compileFilterNode(child, modelCode, isPreAgg, excludeDim, depth + 1);
                if (compiled != null && !compiled.isBlank()) {
                    parts.add(compiled);
                }
            }
            if (parts.isEmpty()) return null;
            if (parts.size() == 1) return parts.get(0);
            return "(" + String.join(logic, parts) + ")";
        }

        if (node.getDim() == null || node.getDim().isBlank()) return null;
        String dimCode = node.getDim().trim();
        if (excludeDim != null && excludeDim.equals(dimCode)) return null;

        String expr = isPreAgg ? validateIdent(dimCode, "筛选维度") : queryDimSqlExpr(modelCode, dimCode);
        String op = node.getOp() == null ? "EQ" : node.getOp().trim().toUpperCase();
        List<String> vals = node.getValues() == null ? List.of() : node.getValues().stream()
                .filter(v -> v != null && !v.isBlank())
                .map(String::trim)
                .toList();

        return switch (op) {
            case "IS_NULL" -> expr + " IS NULL";
            case "IS_NOT_NULL" -> expr + " IS NOT NULL";
            case "EQ" -> vals.isEmpty() ? null : expr + " = " + formatTypedLiteral(vals.get(0));
            case "NE" -> vals.isEmpty() ? null : expr + " <> " + formatTypedLiteral(vals.get(0));
            case "GT" -> vals.isEmpty() ? null : expr + " > " + formatTypedLiteral(vals.get(0));
            case "GTE" -> vals.isEmpty() ? null : expr + " >= " + formatTypedLiteral(vals.get(0));
            case "LT" -> vals.isEmpty() ? null : expr + " < " + formatTypedLiteral(vals.get(0));
            case "LTE" -> vals.isEmpty() ? null : expr + " <= " + formatTypedLiteral(vals.get(0));
            case "IN" -> vals.isEmpty() ? null : expr + " IN (" + vals.stream().map(this::formatTypedLiteral).collect(Collectors.joining(", ")) + ")";
            case "NOT_IN" -> vals.isEmpty() ? null : expr + " NOT IN (" + vals.stream().map(this::formatTypedLiteral).collect(Collectors.joining(", ")) + ")";
            case "LIKE" -> vals.isEmpty() ? null : "CAST(" + expr + " AS VARCHAR) LIKE '%" + sanitizeLiteral(vals.get(0)) + "%'";
            case "NOT_LIKE" -> vals.isEmpty() ? null : "CAST(" + expr + " AS VARCHAR) NOT LIKE '%" + sanitizeLiteral(vals.get(0)) + "%'";
            case "BETWEEN" -> vals.size() < 2 ? null
                    : expr + " BETWEEN " + formatTypedLiteral(vals.get(0)) + " AND " + formatTypedLiteral(vals.get(1));
            default -> throw new IllegalArgumentException("不支持的筛选操作符: " + node.getOp());
        };
    }

    private String formatTypedLiteral(String raw) {
        if (raw.matches(ISO_DATE_REGEX)) {
            return "DATE '" + raw + "'";
        }
        if (raw.matches(NUMERIC_REGEX)) {
            return raw;
        }
        return "'" + sanitizeLiteral(raw) + "'";
    }

    public DateWindow resolveDateWindow(String startDate, String endDate, String preset, LocalDate today) {
        if ((startDate != null && !startDate.isBlank()) || (endDate != null && !endDate.isBlank())) {
            return new DateWindow(startDate, endDate);
        }
        if (preset == null || preset.isBlank()) {
            return new DateWindow(null, null);
        }
        LocalDate base = today == null ? LocalDate.now() : today;
        return switch (preset.trim().toUpperCase()) {
            case "LAST_7D" -> new DateWindow(base.minusDays(6).toString(), base.toString());
            case "LAST_30D" -> new DateWindow(base.minusDays(29).toString(), base.toString());
            case "WTD" -> new DateWindow(base.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString(), base.toString());
            case "MTD" -> new DateWindow(base.withDayOfMonth(1).toString(), base.toString());
            case "QTD" -> {
                int qStartMonth = ((base.getMonthValue() - 1) / 3) * 3 + 1;
                yield new DateWindow(LocalDate.of(base.getYear(), qStartMonth, 1).toString(), base.toString());
            }
            case "YTD" -> new DateWindow(LocalDate.of(base.getYear(), 1, 1).toString(), base.toString());
            case "LAST_MONTH" -> {
                LocalDate prev = base.minusMonths(1);
                yield new DateWindow(prev.withDayOfMonth(1).toString(), prev.withDayOfMonth(prev.lengthOfMonth()).toString());
            }
            default -> throw new IllegalArgumentException("不支持的相对时间预设: " + preset);
        };
    }

    private boolean isPivotTotalEnabled(MetricQueryRequest req) {
        return req.getPivotTotalMode() != null
                && ALLOWED_PIVOT_TOTAL_MODES.contains(req.getPivotTotalMode().trim().toUpperCase());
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
            if (!metric.matches(SAFE_IDENT_REGEX)) continue;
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
        String p = prefix == null ? "" : prefix;
        if (req.getSorts() != null && !req.getSorts().isEmpty()) {
            List<String> orderParts = new ArrayList<>();
            for (SortSpec s : req.getSorts()) {
                if (s == null || s.getField() == null || s.getField().isBlank()) continue;
                String safeCol = validateIdent(s.getField(), "排序字段");
                String dir = "ASC".equalsIgnoreCase(s.getDir()) ? "ASC" : "DESC";
                orderParts.add(p + safeCol + " " + dir);
            }
            if (!orderParts.isEmpty()) {
                sql.append("ORDER BY ").append(String.join(", ", orderParts)).append(" ");
            }
        } else if (req.getOrderBy() != null && !req.getOrderBy().isBlank()) {
            String safeCol = validateIdent(req.getOrderBy(), "排序字段");
            String dir = "ASC".equalsIgnoreCase(req.getOrderDir()) ? "ASC" : "DESC";
            sql.append("ORDER BY ").append(p).append(safeCol).append(" ").append(dir).append(" ");
        }
        int limit = req.getLimit() == null ? 500 : Math.min(Math.max(req.getLimit(), 1), 10000);
        sql.append("LIMIT ").append(limit);
    }

    private String validateIdent(String raw, String label) {
        String trimmed = raw == null ? "" : raw.trim();
        if (!trimmed.matches(SAFE_IDENT_REGEX)) {
            throw new IllegalArgumentException("不合法的" + label + ": " + trimmed);
        }
        return trimmed;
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

    private String buildLegacyFilterPredicate(String expr, String rawVal) {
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

    /**
     * 提取公式中的 {{metric_code}} 符号引用列表（保序去重）。
     */
    public static List<String> extractMetricReferences(String formula) {
        if (formula == null || formula.isBlank()) return List.of();
        Set<String> refs = new LinkedHashSet<>();
        Matcher m = METRIC_REF_PATTERN.matcher(formula);
        while (m.find()) {
            refs.add(m.group(1));
        }
        return new ArrayList<>(refs);
    }

    /**
     * 递归展开指标公式中的 {{metric_code}} 符号引用，内置 DFS 循环依赖检测与最大嵌套深度保护。
     */
    public static String resolveMetricFormula(String metricCode, Map<String, String> rawFormulas) {
        return resolveMetricFormulaInternal(metricCode, rawFormulas, new LinkedHashSet<>(), new HashMap<>(), 0);
    }

    private static String resolveMetricFormulaInternal(String metricCode,
                                                       Map<String, String> rawFormulas,
                                                       Set<String> visiting,
                                                       Map<String, String> cache,
                                                       int depth) {
        if (cache.containsKey(metricCode)) {
            return cache.get(metricCode);
        }
        if (depth > MAX_METRIC_REF_DEPTH) {
            throw new IllegalArgumentException("指标依赖嵌套层级超过最大限制(" + MAX_METRIC_REF_DEPTH + "): " + metricCode);
        }
        String raw = rawFormulas.get(metricCode);
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("指标不存在或未发布: " + metricCode);
        }
        if (!visiting.add(metricCode)) {
            List<String> cycle = new ArrayList<>(visiting);
            cycle.add(metricCode);
            throw new IllegalArgumentException("检测到循环指标依赖: " + String.join(" -> ", cycle));
        }
        try {
            Matcher m = METRIC_REF_PATTERN.matcher(raw);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                String refCode = m.group(1);
                if (visiting.contains(refCode)) {
                    List<String> cycle = new ArrayList<>(visiting);
                    cycle.add(refCode);
                    throw new IllegalArgumentException("检测到循环指标依赖: " + String.join(" -> ", cycle));
                }
                if (!rawFormulas.containsKey(refCode)) {
                    throw new IllegalArgumentException("指标 [" + metricCode + "] 引用的上游指标不存在或未发布: " + refCode);
                }
                String resolvedRef = resolveMetricFormulaInternal(refCode, rawFormulas, visiting, cache, depth + 1);
                m.appendReplacement(sb, Matcher.quoteReplacement("(" + resolvedRef + ")"));
            }
            m.appendTail(sb);
            String resolved = sb.toString();
            cache.put(metricCode, resolved);
            return resolved;
        } finally {
            visiting.remove(metricCode);
        }
    }

    /**
     * 结构化指标公式规格（支持 {{metric_code}} 符号依赖 + 可复用业务限定词 + 标准统计时间窗）。
     */
    public record MetricFormulaSpec(String rawFormula, List<String> modifierCodes, Map<String, Object> timeWindowCfg) {
        public boolean hasDynamicTimeWindow() {
            if (timeWindowCfg == null || timeWindowCfg.isEmpty()) return false;
            Object type = timeWindowCfg.get("type");
            if (type == null) return false;
            String t = String.valueOf(type).trim().toUpperCase();
            return !t.isBlank() && !"NONE".equals(t);
        }
    }

    /**
     * 递归展开指标公式（含 {{metric_code}}、可复用业务限定词 modifiers_cfg、以及统计周期 time_window_cfg）。
     */
    public static String resolveMetricFormulaWithSpec(String metricCode,
                                                      Map<String, MetricFormulaSpec> specs,
                                                      Map<String, String> modifierExprMap,
                                                      String timeColumn,
                                                      LocalDate referenceDate) {
        return resolveMetricFormulaWithSpecInternal(
                metricCode, specs, modifierExprMap == null ? Map.of() : modifierExprMap,
                timeColumn, referenceDate == null ? LocalDate.now() : referenceDate,
                new LinkedHashSet<>(), new HashMap<>(), 0);
    }

    private static String resolveMetricFormulaWithSpecInternal(String metricCode,
                                                               Map<String, MetricFormulaSpec> specs,
                                                               Map<String, String> modifierExprMap,
                                                               String timeColumn,
                                                               LocalDate referenceDate,
                                                               Set<String> visiting,
                                                               Map<String, String> cache,
                                                               int depth) {
        if (cache.containsKey(metricCode)) {
            return cache.get(metricCode);
        }
        if (depth > MAX_METRIC_REF_DEPTH) {
            throw new IllegalArgumentException("指标依赖嵌套层级超过最大限制(" + MAX_METRIC_REF_DEPTH + "): " + metricCode);
        }
        MetricFormulaSpec spec = specs.get(metricCode);
        if (spec == null || spec.rawFormula() == null || spec.rawFormula().isBlank()) {
            throw new IllegalArgumentException("指标不存在或未发布: " + metricCode);
        }
        if (!visiting.add(metricCode)) {
            List<String> cycle = new ArrayList<>(visiting);
            cycle.add(metricCode);
            throw new IllegalArgumentException("检测到循环指标依赖: " + String.join(" -> ", cycle));
        }
        try {
            Matcher m = METRIC_REF_PATTERN.matcher(spec.rawFormula());
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                String refCode = m.group(1);
                if (visiting.contains(refCode)) {
                    List<String> cycle = new ArrayList<>(visiting);
                    cycle.add(refCode);
                    throw new IllegalArgumentException("检测到循环指标依赖: " + String.join(" -> ", cycle));
                }
                if (!specs.containsKey(refCode)) {
                    throw new IllegalArgumentException("指标 [" + metricCode + "] 引用的上游指标不存在或未发布: " + refCode);
                }
                String resolvedRef = resolveMetricFormulaWithSpecInternal(
                        refCode, specs, modifierExprMap, timeColumn, referenceDate, visiting, cache, depth + 1);
                m.appendReplacement(sb, Matcher.quoteReplacement("(" + resolvedRef + ")"));
            }
            m.appendTail(sb);
            String expanded = sb.toString().trim();

            List<String> modExprs = new ArrayList<>();
            if (spec.modifierCodes() != null) {
                for (String modCode : spec.modifierCodes()) {
                    if (modCode == null || modCode.isBlank()) continue;
                    String trimmed = modCode.trim();
                    String expr = modifierExprMap.get(trimmed);
                    if (expr != null && !expr.isBlank()) {
                        modExprs.add(expr.trim());
                    } else if (!trimmed.matches(SAFE_IDENT_REGEX)) {
                        // 兼容 YAML 遗留的内联 SQL 限定条件（如 t.order_status IN ('PAID', 'COMPLETED')）
                        modExprs.add(trimmed);
                    } else {
                        throw new IllegalArgumentException("指标 [" + metricCode + "] 引用的业务限定词不存在: " + modCode);
                    }
                }
            }

            String finalSql = applyStructuredModifiersAndWindow(expanded, modExprs, spec.timeWindowCfg(), timeColumn, referenceDate);
            cache.put(metricCode, finalSql);
            return finalSql;
        } finally {
            visiting.remove(metricCode);
        }
    }

    /**
     * 将业务限定词表达式列表与标准时间窗（ROLLING_7D / ROLLING_30D / MTD / QTD / YTD / CUMULATIVE）结构化编织进聚合公式。
     */
    public static String applyStructuredModifiersAndWindow(String formula,
                                                           List<String> modifierExprs,
                                                           Map<String, Object> timeWindowCfg,
                                                           String timeColumn,
                                                           LocalDate referenceDate) {
        if (formula == null || formula.isBlank()) return "";
        List<String> predicates = new ArrayList<>();
        if (modifierExprs != null) {
            for (String expr : modifierExprs) {
                if (expr != null && !expr.isBlank()) {
                    predicates.add("(" + expr.trim() + ")");
                }
            }
        }
        String winPred = buildTimeWindowPredicate(timeWindowCfg, timeColumn, referenceDate);
        if (winPred != null && !winPred.isBlank()) {
            predicates.add("(" + winPred + ")");
        }
        if (predicates.isEmpty()) {
            return formula.trim();
        }
        String combinedCond = String.join(" AND ", predicates);
        String inner = stripOuterBalancedParens(formula.trim());

        Matcher cntDistinct = Pattern.compile("^COUNT\\s*\\(\\s*DISTINCT\\s+(.+)\\)$", Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(inner);
        if (cntDistinct.matches()) {
            return "COUNT(DISTINCT CASE WHEN " + combinedCond + " THEN " + cntDistinct.group(1).trim() + " ELSE NULL END)";
        }
        Matcher cntStar = Pattern.compile("^COUNT\\s*\\(\\s*\\*\\s*\\)$", Pattern.CASE_INSENSITIVE).matcher(inner);
        if (cntStar.matches()) {
            return "COUNT(CASE WHEN " + combinedCond + " THEN 1 ELSE NULL END)";
        }
        Matcher aggMatch = Pattern.compile("^(SUM|AVG|MAX|MIN|COUNT)\\s*\\((.+)\\)$", Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(inner);
        if (aggMatch.matches()) {
            String fn = aggMatch.group(1).toUpperCase();
            String arg = aggMatch.group(2).trim();
            String elseVal = "SUM".equals(fn) ? "0" : "NULL";
            return fn + "(CASE WHEN " + combinedCond + " THEN " + arg + " ELSE " + elseVal + " END)";
        }
        return formula.trim();
    }

    public static String buildTimeWindowPredicate(Map<String, Object> timeWindowCfg,
                                                  String timeColumn,
                                                  LocalDate referenceDate) {
        if (timeWindowCfg == null || timeWindowCfg.isEmpty()) return null;
        Object rawType = timeWindowCfg.get("type");
        if (rawType == null) return null;
        String type = String.valueOf(rawType).trim().toUpperCase();
        if (type.isBlank() || "NONE".equals(type)) return null;
        String col = (timeColumn == null || !timeColumn.matches(SAFE_IDENT_REGEX)) ? "pay_date" : timeColumn;
        LocalDate base = referenceDate == null ? LocalDate.now() : referenceDate;
        return switch (type) {
            case "ROLLING_7D" -> "t." + col + " >= DATE '" + base.minusDays(6) + "' AND t." + col + " <= DATE '" + base + "'";
            case "ROLLING_30D" -> "t." + col + " >= DATE '" + base.minusDays(29) + "' AND t." + col + " <= DATE '" + base + "'";
            case "MTD" -> "t." + col + " >= DATE '" + base.withDayOfMonth(1) + "' AND t." + col + " <= DATE '" + base + "'";
            case "QTD" -> {
                int qStartMonth = ((base.getMonthValue() - 1) / 3) * 3 + 1;
                yield "t." + col + " >= DATE '" + LocalDate.of(base.getYear(), qStartMonth, 1) + "' AND t." + col + " <= DATE '" + base + "'";
            }
            case "YTD" -> "t." + col + " >= DATE '" + LocalDate.of(base.getYear(), 1, 1) + "' AND t." + col + " <= DATE '" + base + "'";
            case "CUMULATIVE" -> "t." + col + " <= DATE '" + base + "'";
            default -> throw new IllegalArgumentException("不支持的统计时间窗类型: " + type);
        };
    }

    private static String stripOuterBalancedParens(String expr) {
        String s = expr;
        while (s.length() >= 2 && s.startsWith("(") && s.endsWith(")")) {
            int depth = 0;
            boolean balanced = true;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '(') depth++;
                else if (c == ')') {
                    depth--;
                    if (depth == 0 && i < s.length() - 1) {
                        balanced = false;
                        break;
                    }
                }
            }
            if (!balanced || depth != 0) break;
            s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private Map<String, MetricFormulaSpec> loadAllPublishedMetricSpecs(String modelCode) {
        List<Map<String, Object>> rows;
        try {
            rows = metaJdbc.queryForList(
                    "SELECT metric_code, formula_expr, modifiers_cfg, time_window_cfg FROM dmp_metric_definition WHERE model_code = ? AND status = 'published'",
                    modelCode);
        } catch (Exception fallback) {
            rows = metaJdbc.queryForList(
                    "SELECT metric_code, formula_expr FROM dmp_metric_definition WHERE model_code = ? AND status = 'published'",
                    modelCode);
        }
        Map<String, MetricFormulaSpec> map = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String mc = String.valueOf(r.get("metric_code"));
            String fm = r.get("formula_expr") == null ? "" : String.valueOf(r.get("formula_expr"));
            List<String> mods = parseStringList(r.get("modifiers_cfg"));
            Map<String, Object> win = parseJsonMap(r.get("time_window_cfg"));
            map.put(mc, new MetricFormulaSpec(fm, mods, win));
        }
        return map;
    }

    private Map<String, String> loadModelModifierExprMap(String modelCode) {
        Map<String, String> map = new LinkedHashMap<>();
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList(
                    "SELECT modifier_code, filter_expr FROM dmp_metric_modifier WHERE model_code = ?",
                    modelCode);
            for (Map<String, Object> r : rows) {
                String code = r.get("modifier_code") == null ? "" : String.valueOf(r.get("modifier_code")).trim();
                String expr = r.get("filter_expr") == null ? "" : String.valueOf(r.get("filter_expr")).trim();
                if (!code.isBlank() && !expr.isBlank()) {
                    map.put(code, expr);
                }
            }
        } catch (Exception ignored) {
            // 兼容旧测试库未初始化 dmp_metric_modifier 表
        }
        return map;
    }

    private List<String> parseStringList(Object raw) {
        if (raw == null) return List.of();
        String json = String.valueOf(raw).trim();
        if (json.isBlank() || "[]".equals(json)) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private Map<String, Object> parseJsonMap(Object raw) {
        if (raw == null) return Map.of();
        String json = String.valueOf(raw).trim();
        if (json.isBlank() || "{}".equals(json)) return Map.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    /**
     * M6.3 临时计算字段与动态聚合切换白名单编译器（P1 统一支持 {{metric_code}} 与裸指标编码）：
     * 1) 动态聚合模式（aggType + field）：仅允许白名单聚合函数（SUM/AVG/COUNT/COUNT_DISTINCT/MAX/MIN）与合法字段名；
     * 2) 派生表达式模式（expr）：支持 {{metric_code}} 或裸 metric_code 引用已发布指标（自动展开多跳符号依赖），
     *    逐 Token 严格校验，仅允许已发布指标、数字常量、四则运算符与安全函数，彻底杜绝任意 SQL 注入。
     */
    private String compileAdHocMetricExpr(AdHocMetricSpec spec,
                                          String modelCode,
                                          Map<String, String> publishedMetrics) {
        if (spec.getAggType() != null && !spec.getAggType().isBlank()
                && spec.getField() != null && !spec.getField().isBlank()) {
            String agg = spec.getAggType().trim().toUpperCase();
            if (!ALLOWED_ADHOC_AGGS.contains(agg)) {
                throw new IllegalArgumentException("不支持的动态聚合方式: " + spec.getAggType());
            }
            String field = validateIdent(spec.getField(), "聚合目标字段");
            // 优先匹配模型维度 SQL 表达式，否则作为主表列 t.<field>
            List<Map<String, Object>> dimRows = metaJdbc.queryForList(
                    "SELECT sql_expr FROM dmp_dimension WHERE model_code = ? AND dim_code = ?",
                    modelCode, field);
            String targetExpr = dimRows.isEmpty() ? ("t." + field) : String.valueOf(dimRows.get(0).get("sql_expr"));
            if ("COUNT_DISTINCT".equals(agg)) {
                return "COUNT(DISTINCT " + targetExpr + ")";
            }
            return agg + "(" + targetExpr + ")";
        }

        String rawExpr = spec.getExpr() == null ? "" : spec.getExpr().trim();
        if (rawExpr.isBlank()) {
            throw new IllegalArgumentException("临时计算字段缺少 expr 或 aggType+field 配置");
        }
        if (rawExpr.length() > 256) {
            throw new IllegalArgumentException("临时计算表达式长度超过 256 字符限制");
        }

        // 兼容统一的 {{metric_code}} 符号引用语法，先规整为标识符再逐 Token 白名单编译
        String normalizedExpr = METRIC_REF_PATTERN.matcher(rawExpr).replaceAll("$1");

        StringBuilder compiled = new StringBuilder();
        Matcher matcher = EXPR_TOKEN_PATTERN.matcher(normalizedExpr);
        int cursor = 0;
        int parenDepth = 0;
        while (matcher.find()) {
            if (matcher.start() != cursor) {
                throw new IllegalArgumentException("临时计算表达式包含非法字符: " + normalizedExpr.substring(cursor, matcher.start()));
            }
            String token = matcher.group();
            cursor = matcher.end();

            if (token.isBlank()) {
                compiled.append(' ');
            } else if ("(".equals(token)) {
                parenDepth++;
                compiled.append(token);
            } else if (")".equals(token)) {
                parenDepth--;
                if (parenDepth < 0) {
                    throw new IllegalArgumentException("临时计算表达式括号不匹配");
                }
                compiled.append(token);
            } else if (token.matches("^[+\\-*/,]") || token.matches(NUMERIC_REGEX)) {
                compiled.append(token);
            } else {
                String upper = token.toUpperCase();
                if (ALLOWED_EXPR_FUNCS.contains(upper)) {
                    compiled.append(upper);
                } else if (publishedMetrics.containsKey(token)) {
                    String resolvedUpstream = resolveMetricFormula(token, publishedMetrics);
                    compiled.append("(").append(resolvedUpstream).append(")");
                } else {
                    throw new IllegalArgumentException("临时计算表达式引用了未发布或不允许的标识符: " + token);
                }
            }
        }
        if (cursor != normalizedExpr.length()) {
            throw new IllegalArgumentException("临时计算表达式包含非法字符: " + normalizedExpr.substring(cursor));
        }
        if (parenDepth != 0) {
            throw new IllegalArgumentException("临时计算表达式括号未闭合");
        }
        return compiled.toString().trim();
    }

    public record DateWindow(String startDate, String endDate) {}
}
