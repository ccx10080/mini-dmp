package com.minidmp.semantic;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hazelcast.core.HazelcastInstance;
import com.minidmp.config.HazelcastConfig;
import com.minidmp.engine.DuckDbQueryEngine;
import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 星型数据模型可视化管理服务：管理中心事实表、维表 Join 关系（含基数声明）、维度定义（含下钻层级、时间粒度与分组文件夹）、
 * 模型级默认过滤、DWS 物化预聚合路由、一键 DuckDB 物化构建以及标准 YAML 导出。
 */
@Service
public class DataModelService {

    private static final Set<String> ALLOWED_CARDINALITIES = Set.of("N:1", "1:1", "1:N", "M:N");
    private static final Pattern UNSAFE_FILTER_PATTERN = Pattern.compile(
            "(?i)(;|--|\\/\\*|\\*\\/|\\b(DROP|DELETE|UPDATE|INSERT|ALTER|CREATE|TRUNCATE|EXEC|EXECUTE|ATTACH|COPY|PRAGMA)\\b)");

    private final JdbcTemplate metaJdbc;
    private final ObjectMapper objectMapper;
    private final HazelcastInstance hazelcastInstance;
    private final DuckDbQueryEngine duckDbQueryEngine;

    public DataModelService(JdbcTemplate metaJdbc,
                            ObjectMapper objectMapper,
                            HazelcastInstance hazelcastInstance,
                            DuckDbQueryEngine duckDbQueryEngine) {
        this.metaJdbc = metaJdbc;
        this.objectMapper = objectMapper;
        this.hazelcastInstance = hazelcastInstance;
        this.duckDbQueryEngine = duckDbQueryEngine;
    }

    @PostConstruct
    public void ensureSchemaColumns() {
        try {
            metaJdbc.execute("ALTER TABLE dmp_semantic_model ADD COLUMN IF NOT EXISTS default_filter TEXT");
            metaJdbc.execute("ALTER TABLE dmp_dimension ADD COLUMN IF NOT EXISTS folder VARCHAR(64)");
            metaJdbc.execute("ALTER TABLE dmp_dimension ADD COLUMN IF NOT EXISTS conformed_code VARCHAR(64)");
        } catch (Exception ignored) {
            // 兼容独立测试或首次建表前阶段
        }
    }

    public List<Map<String, Object>> listModels() {
        List<Map<String, Object>> rows = metaJdbc.queryForList(
                "SELECT m.id, m.model_code, m.model_name, m.domain_code, m.primary_table_id, m.time_column, " +
                "m.joins_cfg, m.pre_aggs_cfg, m.default_filter, m.status, m.owner, m.updated_at, " +
                "t.schema_name AS fact_schema, t.table_name AS fact_table " +
                "FROM dmp_semantic_model m LEFT JOIN dmp_table_asset t ON m.primary_table_id = t.id " +
                "ORDER BY m.id ASC");

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> item = new LinkedHashMap<>(r);
            String modelCode = String.valueOf(r.get("model_code"));
            List<Map<String, Object>> joins = normalizeJoins(parseList(String.valueOf(r.get("joins_cfg"))));
            boolean hasFanoutRisk = joins.stream().anyMatch(j -> {
                String card = String.valueOf(j.getOrDefault("cardinality", "N:1"));
                return "1:N".equals(card) || "M:N".equals(card);
            });
            List<Map<String, Object>> preAggs = parseList(String.valueOf(r.get("pre_aggs_cfg")));
            item.put("joins", joins);
            item.put("hasFanoutRisk", hasFanoutRisk);
            item.put("preAggs", preAggs);
            item.put("defaultFilter", r.get("default_filter") == null ? "" : String.valueOf(r.get("default_filter")));

            List<Map<String, Object>> rawDims = metaJdbc.queryForList(
                    "SELECT id, dim_code, dim_name, conformed_code, sql_expr, data_type, is_time_dim, hierarchy_cfg, granularities, folder, description " +
                    "FROM dmp_dimension WHERE model_code = ? ORDER BY id ASC",
                    modelCode);
            List<Map<String, Object>> enrichedDims = new ArrayList<>();
            for (Map<String, Object> d : rawDims) {
                Map<String, Object> dim = new LinkedHashMap<>(d);
                dim.put("hierarchy", parseStringList(d.get("hierarchy_cfg")));
                dim.put("granularitiesList", parseStringList(d.get("granularities")));
                enrichedDims.add(dim);
            }
            item.put("dimensions", enrichedDims);
            item.put("health", computeModelHealth(r, joins, enrichedDims, preAggs));
            out.add(item);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> saveModel(Map<String, Object> body) {
        String modelCode = String.valueOf(body.getOrDefault("modelCode", "")).trim();
        String modelName = String.valueOf(body.getOrDefault("modelName", "")).trim();
        if (modelCode.isBlank() || modelName.isBlank()) {
            throw new IllegalArgumentException("modelCode 与 modelName 不能为空");
        }
        String domainCode = String.valueOf(body.getOrDefault("domainCode", "trade"));
        Long primaryTableId = body.get("primaryTableId") instanceof Number n ? n.longValue() : 1L;
        String timeColumn = String.valueOf(body.getOrDefault("timeColumn", "pay_date"));
        String owner = String.valueOf(body.getOrDefault("owner", "data_team"));
        Object rawFilter = body.containsKey("defaultFilter") ? body.get("defaultFilter") : body.get("default_filter");
        String defaultFilter = validateDefaultFilter(rawFilter == null ? "" : String.valueOf(rawFilter));

        List<Map<String, Object>> joins = normalizeJoins((List<Map<String, Object>>) body.getOrDefault("joins", List.of()));
        List<Map<String, Object>> preAggs = (List<Map<String, Object>>) body.getOrDefault("preAggs", List.of());
        List<Map<String, Object>> dimensions = (List<Map<String, Object>>) body.getOrDefault("dimensions", List.of());

        String joinsJson = toJson(joins);
        String preAggsJson = toJson(preAggs);

        List<Long> existing = metaJdbc.queryForList(
                "SELECT id FROM dmp_semantic_model WHERE model_code = ?", Long.class, modelCode);
        if (!existing.isEmpty()) {
            metaJdbc.update(
                    "UPDATE dmp_semantic_model SET model_name = ?, domain_code = ?, primary_table_id = ?, " +
                    "time_column = ?, joins_cfg = ?, pre_aggs_cfg = ?, default_filter = ?, owner = ?, updated_at = CURRENT_TIMESTAMP " +
                    "WHERE model_code = ?",
                    modelName, domainCode, primaryTableId, timeColumn, joinsJson, preAggsJson, defaultFilter, owner, modelCode);
        } else {
            metaJdbc.update(
                    "INSERT INTO dmp_semantic_model (model_code, model_name, domain_code, primary_table_id, time_column, joins_cfg, pre_aggs_cfg, default_filter, yaml_content, status, owner) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'visual-ui', 'published', ?)",
                    modelCode, modelName, domainCode, primaryTableId, timeColumn, joinsJson, preAggsJson, defaultFilter, owner);
        }

        // 同步该模型的维度列表（含下钻层级、时间粒度、分组文件夹与说明）
        if (dimensions != null) {
            metaJdbc.update("DELETE FROM dmp_dimension WHERE model_code = ?", modelCode);
            for (Map<String, Object> d : dimensions) {
                String dimCode = String.valueOf(d.getOrDefault("dimCode", "")).trim();
                String sqlExpr = String.valueOf(d.getOrDefault("sqlExpr", "")).trim();
                if (dimCode.isBlank() || sqlExpr.isBlank()) continue;
                String dimName = String.valueOf(d.getOrDefault("dimName", dimCode));
                String dataType = String.valueOf(d.getOrDefault("dataType", "STRING")).toUpperCase();
                boolean isTime = Boolean.TRUE.equals(d.get("isTimeDim")) || "DATE".equals(dataType);
                String hierarchyJson = toJson(d.get("hierarchy") instanceof List<?> l ? l : List.of());
                String granularitiesJson = toJson(d.get("granularities") instanceof List<?> l ? l : (isTime ? List.of("day", "week", "month") : List.of()));
                String folder = d.get("folder") == null ? "" : String.valueOf(d.get("folder")).trim();
                if (folder.length() > 64) folder = folder.substring(0, 64);
                Object rawConformed = d.containsKey("conformedCode") ? d.get("conformedCode") : d.get("conformed_code");
                String conformedCode = rawConformed == null ? null : String.valueOf(rawConformed).trim();
                if (conformedCode != null && conformedCode.isBlank()) conformedCode = null;
                String desc = d.get("description") == null ? "" : String.valueOf(d.get("description"));
                metaJdbc.update(
                        "INSERT INTO dmp_dimension (dim_code, dim_name, model_code, conformed_code, sql_expr, data_type, is_time_dim, hierarchy_cfg, granularities, folder, description) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        dimCode, dimName, modelCode, conformedCode, sqlExpr, dataType, isTime, hierarchyJson, granularitiesJson, folder, desc);
            }
        }

        hazelcastInstance.getMap(HazelcastConfig.METRIC_QUERY_CACHE).clear();
        return listModels().stream()
                .filter(m -> modelCode.equals(m.get("model_code")))
                .findFirst()
                .orElse(Map.of("model_code", modelCode));
    }

    /**
     * DWS 预聚合宽表一键生成 DDL 与 DuckDB 实时物化构建（dryRun=true 仅返回 DDL 预览）。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> materializePreAgg(String modelCode, Map<String, Object> body) {
        String targetTable = String.valueOf(body.getOrDefault("targetTable", "")).trim();
        if (targetTable.isBlank() || !targetTable.matches("^[a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+)?$")) {
            throw new IllegalArgumentException("目标预聚合表名不合法（示例：dws.dws_trade_order_1d）");
        }
        List<String> reqDims = body.get("dimensions") instanceof List<?> l
                ? l.stream().map(String::valueOf).map(String::trim).filter(s -> !s.isBlank()).toList()
                : List.of();
        List<String> reqMetrics = body.get("metrics") instanceof List<?> l
                ? l.stream().map(String::valueOf).map(String::trim).filter(s -> !s.isBlank()).toList()
                : List.of();
        boolean dryRun = Boolean.TRUE.equals(body.get("dryRun"));

        if (reqDims.isEmpty() && reqMetrics.isEmpty()) {
            throw new IllegalArgumentException("请至少选择一个覆盖维度或指标");
        }

        Map<String, Object> model = metaJdbc.queryForMap(
                "SELECT m.model_code, m.joins_cfg, m.default_filter, t.schema_name, t.table_name " +
                "FROM dmp_semantic_model m JOIN dmp_table_asset t ON m.primary_table_id = t.id " +
                "WHERE m.model_code = ?",
                modelCode);
        String baseTable = model.get("schema_name") + "." + model.get("table_name");
        List<Map<String, Object>> joins = parseList(String.valueOf(model.get("joins_cfg")));
        String defaultFilter = model.get("default_filter") == null ? "" : String.valueOf(model.get("default_filter")).trim();

        List<String> selectClauses = new ArrayList<>();
        List<String> groupByClauses = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        for (String dimCode : reqDims) {
            List<String> exprs = metaJdbc.queryForList(
                    "SELECT sql_expr FROM dmp_dimension WHERE model_code = ? AND dim_code = ?",
                    String.class, modelCode, dimCode);
            String expr = exprs.isEmpty() ? "t." + dimCode : exprs.get(0);
            selectClauses.add("  " + expr + " AS " + dimCode);
            groupByClauses.add(expr);
        }

        List<Map<String, Object>> modelMetricRows = metaJdbc.queryForList(
                "SELECT metric_code, formula_expr FROM dmp_metric_definition WHERE model_code = ?",
                modelCode);
        Map<String, String> modelFormulas = new LinkedHashMap<>();
        for (Map<String, Object> mr : modelMetricRows) {
            modelFormulas.put(String.valueOf(mr.get("metric_code")), String.valueOf(mr.get("formula_expr")));
        }
        for (String metricCode : reqMetrics) {
            if (!modelFormulas.containsKey(metricCode)) {
                throw new IllegalArgumentException("未找到指标定义: " + metricCode + "（请先在指标体系发布）");
            }
            String formula = SemanticSqlCompiler.resolveMetricFormula(metricCode, modelFormulas);
            if (!SemanticSqlCompiler.isStrictlyAdditiveFormula(formula)) {
                warnings.add("指标 [" + metricCode + "] 为非可加口径（" + formula + "），查询路由时将自动跳过该预聚合表以防二次聚合失真");
            }
            selectClauses.add("  " + formula + " AS " + metricCode);
        }

        StringBuilder ddl = new StringBuilder();
        String schema = targetTable.contains(".") ? targetTable.substring(0, targetTable.indexOf('.')) : null;
        if (schema != null) {
            ddl.append("CREATE SCHEMA IF NOT EXISTS ").append(schema).append(";\n");
        }
        ddl.append("CREATE OR REPLACE TABLE ").append(targetTable).append(" AS\n");
        ddl.append("SELECT\n").append(String.join(",\n", selectClauses)).append("\n");
        ddl.append("FROM ").append(baseTable).append(" t\n");
        for (Map<String, Object> j : joins) {
            String joinType = String.valueOf(j.getOrDefault("type", "LEFT")).toUpperCase();
            ddl.append(joinType).append(" JOIN ").append(j.get("table")).append(" ").append(j.get("name"))
               .append(" ON ").append(j.get("on")).append("\n");
        }
        if (!defaultFilter.isBlank()) {
            ddl.append("WHERE (").append(defaultFilter).append(")\n");
        }
        if (!groupByClauses.isEmpty()) {
            ddl.append("GROUP BY ").append(String.join(", ", groupByClauses));
        }
        String finalSql = ddl.toString().trim();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("modelCode", modelCode);
        result.put("targetTable", targetTable);
        result.put("sql", finalSql);
        result.put("warnings", warnings);
        result.put("executed", !dryRun);

        if (!dryRun) {
            long t0 = System.currentTimeMillis();
            if (schema != null) {
                duckDbQueryEngine.executeUpdate("CREATE SCHEMA IF NOT EXISTS " + schema);
            }
            String createSql = finalSql.contains(";\n")
                    ? finalSql.substring(finalSql.indexOf(";\n") + 2)
                    : finalSql;
            duckDbQueryEngine.executeUpdate(createSql);
            List<Map<String, Object>> cntRows = duckDbQueryEngine.executeQuery("SELECT COUNT(*) AS cnt FROM " + targetTable);
            long rowCount = !cntRows.isEmpty() && cntRows.get(0).get("cnt") instanceof Number n ? n.longValue() : 0L;
            hazelcastInstance.getMap(HazelcastConfig.METRIC_QUERY_CACHE).clear();

            result.put("rowCount", rowCount);
            result.put("durationMs", System.currentTimeMillis() - t0);
        }
        return result;
    }

    /**
     * 导出标准语义模型 YAML 定义，便于团队评审与 Git 版本管控。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> exportModelYaml(String modelCode) {
        Map<String, Object> model = listModels().stream()
                .filter(m -> modelCode.equals(m.get("model_code")))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("未找到数据模型: " + modelCode));

        List<Map<String, Object>> metrics = metaJdbc.queryForList(
                "SELECT metric_code, metric_name, metric_type, formula_expr, unit, biz_caliber, status " +
                "FROM dmp_metric_definition WHERE model_code = ? ORDER BY id ASC",
                modelCode);

        StringBuilder y = new StringBuilder();
        y.append("version: \"1.0\"\n");
        y.append("model:\n");
        y.append("  code: ").append(model.get("model_code")).append("\n");
        y.append("  name: ").append(model.get("model_name")).append("\n");
        y.append("  domain: ").append(model.get("domain_code")).append("\n");
        y.append("  fact_table: ").append(model.get("fact_schema")).append(".").append(model.get("fact_table")).append("\n");
        y.append("  time_column: ").append(model.get("time_column")).append("\n");
        String df = model.get("defaultFilter") == null ? "" : String.valueOf(model.get("defaultFilter")).trim();
        if (!df.isBlank()) {
            y.append("  default_filter: \"").append(df.replace("\"", "\\\"")).append("\"\n");
        }
        y.append("  owner: ").append(model.get("owner")).append("\n\n");

        List<Map<String, Object>> joins = (List<Map<String, Object>>) model.getOrDefault("joins", List.of());
        y.append("joins:\n");
        if (joins.isEmpty()) {
            y.append("  []\n");
        } else {
            for (Map<String, Object> j : joins) {
                y.append("  - name: ").append(j.get("name")).append("\n");
                y.append("    type: ").append(j.getOrDefault("type", "LEFT")).append("\n");
                y.append("    cardinality: ").append(j.getOrDefault("cardinality", "N:1")).append("\n");
                y.append("    table: ").append(j.get("table")).append("\n");
                y.append("    on: \"").append(j.get("on")).append("\"\n");
            }
        }

        List<Map<String, Object>> dims = (List<Map<String, Object>>) model.getOrDefault("dimensions", List.of());
        y.append("\ndimensions:\n");
        for (Map<String, Object> d : dims) {
            y.append("  - code: ").append(d.get("dim_code")).append("\n");
            y.append("    name: ").append(d.get("dim_name")).append("\n");
            y.append("    expr: \"").append(d.get("sql_expr")).append("\"\n");
            y.append("    type: ").append(d.get("data_type")).append("\n");
            String conformed = d.get("conformed_code") == null ? "" : String.valueOf(d.get("conformed_code")).trim();
            if (!conformed.isBlank()) {
                y.append("    conformed_dim: ").append(conformed).append("\n");
            }
            String folder = d.get("folder") == null ? "" : String.valueOf(d.get("folder")).trim();
            if (!folder.isBlank()) {
                y.append("    folder: \"").append(folder.replace("\"", "\\\"")).append("\"\n");
            }
            List<String> hier = (List<String>) d.getOrDefault("hierarchy", List.of());
            if (!hier.isEmpty()) {
                y.append("    hierarchy: [").append(String.join(", ", hier)).append("]\n");
            }
            List<String> grans = (List<String>) d.getOrDefault("granularitiesList", List.of());
            if (!grans.isEmpty()) {
                y.append("    granularities: [").append(String.join(", ", grans)).append("]\n");
            }
        }

        List<Map<String, Object>> preAggs = (List<Map<String, Object>>) model.getOrDefault("preAggs", List.of());
        y.append("\npre_aggregations:\n");
        if (preAggs.isEmpty()) {
            y.append("  []\n");
        } else {
            for (Map<String, Object> p : preAggs) {
                y.append("  - name: ").append(p.getOrDefault("name", p.get("targetTable"))).append("\n");
                y.append("    target_table: ").append(p.get("targetTable")).append("\n");
                List<Object> pd = p.get("dimensions") instanceof List<?> l ? (List<Object>) l : List.of();
                List<Object> pm = p.get("metrics") instanceof List<?> l ? (List<Object>) l : List.of();
                y.append("    dimensions: [").append(String.join(", ", pd.stream().map(String::valueOf).toList())).append("]\n");
                y.append("    metrics: [").append(String.join(", ", pm.stream().map(String::valueOf).toList())).append("]\n");
            }
        }

        y.append("\nmetrics:\n");
        if (metrics.isEmpty()) {
            y.append("  []\n");
        } else {
            for (Map<String, Object> m : metrics) {
                String formulaStr = m.get("formula_expr") == null ? "" : String.valueOf(m.get("formula_expr"));
                y.append("  - code: ").append(m.get("metric_code")).append("\n");
                y.append("    name: ").append(m.get("metric_name")).append("\n");
                y.append("    type: ").append(m.get("metric_type")).append("\n");
                y.append("    formula: \"").append(formulaStr).append("\"\n");
                List<String> deps = SemanticSqlCompiler.extractMetricReferences(formulaStr);
                if (!deps.isEmpty()) {
                    y.append("    depends_on: [").append(String.join(", ", deps)).append("]\n");
                }
                if (m.get("unit") != null) y.append("    unit: \"").append(m.get("unit")).append("\"\n");
            }
        }

        return Map.of("modelCode", modelCode, "yaml", y.toString());
    }

    public void deleteModel(String modelCode) {
        if ("sm_trade_order".equals(modelCode)) {
            throw new IllegalArgumentException("内置示例数据模型不允许删除");
        }
        metaJdbc.update("DELETE FROM dmp_dimension WHERE model_code = ?", modelCode);
        metaJdbc.update("DELETE FROM dmp_semantic_model WHERE model_code = ?", modelCode);
        hazelcastInstance.getMap(HazelcastConfig.METRIC_QUERY_CACHE).clear();
    }

    public static String validateDefaultFilter(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String trimmed = raw.trim();
        if (trimmed.length() > 500) {
            throw new IllegalArgumentException("模型默认过滤条件长度不能超过 500 字符");
        }
        if (UNSAFE_FILTER_PATTERN.matcher(trimmed).find()) {
            throw new IllegalArgumentException("模型默认过滤条件包含非法字符或危险 SQL 关键字（禁止分号、注释与 DDL/DML）");
        }
        return trimmed;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> computeModelHealth(Map<String, Object> modelRow,
                                                  List<Map<String, Object>> joins,
                                                  List<Map<String, Object>> dims,
                                                  List<Map<String, Object>> preAggs) {
        String modelCode = String.valueOf(modelRow.get("model_code"));
        List<Map<String, Object>> issues = new ArrayList<>();

        // 1. 时间主键检查
        String timeCol = modelRow.get("time_column") == null ? "" : String.valueOf(modelRow.get("time_column")).trim();
        if (timeCol.isBlank()) {
            issues.add(healthIssue("ERROR", "MISSING_TIME_COLUMN", "未配置时间主键列（time_column），将影响时间窗口过滤与同比/环比计算"));
        }

        // 2. Join 别名冲突、雪花前置引用与扇出风险检查
        Set<String> seenAliases = new HashSet<>();
        seenAliases.add("t");
        for (Map<String, Object> j : joins) {
            String alias = j.get("name") == null ? "" : String.valueOf(j.get("name")).trim();
            String leftAlias = j.get("leftAlias") == null ? "t" : String.valueOf(j.get("leftAlias")).trim();
            if (leftAlias.isBlank()) leftAlias = "t";
            String card = j.get("cardinality") == null ? "N:1" : String.valueOf(j.get("cardinality")).trim().toUpperCase();
            if (alias.isBlank()) {
                issues.add(healthIssue("ERROR", "EMPTY_JOIN_ALIAS", "存在未命名别名的维表关联（" + j.get("table") + "）"));
            } else if (!seenAliases.add(alias)) {
                issues.add(healthIssue("ERROR", "DUPLICATE_JOIN_ALIAS", "维表别名重复或与事实表别名 t 冲突: " + alias));
            }
            if (!"t".equals(leftAlias) && !seenAliases.contains(leftAlias)) {
                issues.add(healthIssue("ERROR", "BROKEN_SNOWFLAKE_REF", "雪花关联 [" + alias + "] 引用了未在前方定义的上游别名: " + leftAlias));
            }
            if ("1:N".equals(card) || "M:N".equals(card)) {
                issues.add(healthIssue("WARN", "FANOUT_JOIN", "维表 [" + alias + "] 关联基数为 " + card + "，与可加指标联查可能触发扇出膨胀（Fan-out）"));
            }
        }

        // 3. 维度检查（空维度或编码重复）
        if (dims == null || dims.isEmpty()) {
            issues.add(healthIssue("WARN", "NO_DIMENSIONS", "尚未定义任何业务维度，自助分析将无法按维分组"));
        } else {
            Set<String> seenDims = new HashSet<>();
            for (Map<String, Object> d : dims) {
                String code = d.get("dim_code") == null ? "" : String.valueOf(d.get("dim_code")).trim();
                if (!code.isBlank() && !seenDims.add(code)) {
                    issues.add(healthIssue("ERROR", "DUPLICATE_DIM_CODE", "存在重复的维度编码: " + code));
                }
            }
        }

        // 4. 指标符号依赖完整性与预聚合可加性检查
        List<Map<String, Object>> metricRows;
        try {
            metricRows = metaJdbc.queryForList(
                    "SELECT metric_code, formula_expr FROM dmp_metric_definition WHERE model_code = ?", modelCode);
        } catch (Exception ignored) {
            metricRows = List.of();
        }
        Map<String, String> rawFormulas = new LinkedHashMap<>();
        for (Map<String, Object> mr : metricRows) {
            rawFormulas.put(String.valueOf(mr.get("metric_code")), String.valueOf(mr.get("formula_expr")));
        }
        Map<String, String> resolvedFormulas = new LinkedHashMap<>();
        for (String mCode : rawFormulas.keySet()) {
            try {
                resolvedFormulas.put(mCode, SemanticSqlCompiler.resolveMetricFormula(mCode, rawFormulas));
            } catch (Exception ex) {
                issues.add(healthIssue("ERROR", "METRIC_REF_ERROR", "指标 [" + mCode + "] 依赖异常: " + ex.getMessage()));
            }
        }
        if (preAggs != null) {
            for (Map<String, Object> pa : preAggs) {
                String targetTable = String.valueOf(pa.getOrDefault("targetTable", "未命名预聚合"));
                List<Object> paMetrics = pa.get("metrics") instanceof List<?> l ? (List<Object>) l : List.of();
                for (Object mo : paMetrics) {
                    String mc = String.valueOf(mo);
                    String rf = resolvedFormulas.getOrDefault(mc, rawFormulas.get(mc));
                    if (rf != null && !SemanticSqlCompiler.isStrictlyAdditiveFormula(rf)) {
                        issues.add(healthIssue("WARN", "PREAGG_NON_ADDITIVE",
                                "预聚合 [" + targetTable + "] 包含非可加指标 [" + mc + "]，查询时将自动回退明细表"));
                    }
                }
            }
        }

        long errorCount = issues.stream().filter(i -> "ERROR".equals(i.get("level"))).count();
        long warnCount = issues.stream().filter(i -> "WARN".equals(i.get("level"))).count();
        int score = (int) Math.max(0, Math.min(100, 100 - errorCount * 20 - warnCount * 8));
        String status = errorCount > 0 ? "ERROR" : (warnCount > 0 ? "WARN" : "HEALTHY");

        Map<String, Object> health = new LinkedHashMap<>();
        health.put("score", score);
        health.put("status", status);
        health.put("errorCount", errorCount);
        health.put("warnCount", warnCount);
        health.put("issues", issues);
        return health;
    }

    private Map<String, Object> healthIssue(String level, String code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("level", level);
        m.put("code", code);
        m.put("message", message);
        return m;
    }

    private List<Map<String, Object>> normalizeJoins(List<Map<String, Object>> rawJoins) {
        if (rawJoins == null || rawJoins.isEmpty()) return List.of();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> j : rawJoins) {
            Map<String, Object> item = new LinkedHashMap<>(j);
            String card = item.get("cardinality") == null ? "N:1" : String.valueOf(item.get("cardinality")).trim().toUpperCase();
            if (!ALLOWED_CARDINALITIES.contains(card)) {
                card = "N:1";
            }
            item.put("cardinality", card);
            String leftAlias = item.get("leftAlias") == null ? "" : String.valueOf(item.get("leftAlias")).trim();
            if (leftAlias.isBlank()) {
                // 从既有 on 表达式推断左表别名（兼容旧数据，默认 t）
                String onStr = item.get("on") == null ? "" : String.valueOf(item.get("on")).trim();
                java.util.regex.Matcher m = Pattern.compile("^([a-zA-Z_][a-zA-Z0-9_]*)\\.").matcher(onStr);
                leftAlias = m.find() ? m.group(1) : "t";
            }
            item.put("leftAlias", leftAlias);
            out.add(item);
        }
        return out;
    }

    private List<Map<String, Object>> parseList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private List<String> parseStringList(Object raw) {
        if (raw == null) return List.of();
        String json = String.valueOf(raw);
        if (json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return "[]";
        }
    }
}
