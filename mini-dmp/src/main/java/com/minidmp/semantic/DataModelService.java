package com.minidmp.semantic;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hazelcast.core.HazelcastInstance;
import com.minidmp.config.HazelcastConfig;
import com.minidmp.engine.DuckDbQueryEngine;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 星型数据模型可视化管理服务：管理中心事实表、维表 Join 关系、维度定义（含下钻层级与时间粒度）、
 * DWS 物化预聚合路由、一键 DuckDB 物化构建以及标准 YAML 导出。
 */
@Service
public class DataModelService {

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

    public List<Map<String, Object>> listModels() {
        List<Map<String, Object>> rows = metaJdbc.queryForList(
                "SELECT m.id, m.model_code, m.model_name, m.domain_code, m.primary_table_id, m.time_column, " +
                "m.joins_cfg, m.pre_aggs_cfg, m.status, m.owner, m.updated_at, " +
                "t.schema_name AS fact_schema, t.table_name AS fact_table " +
                "FROM dmp_semantic_model m LEFT JOIN dmp_table_asset t ON m.primary_table_id = t.id " +
                "ORDER BY m.id ASC");

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> item = new LinkedHashMap<>(r);
            String modelCode = String.valueOf(r.get("model_code"));
            item.put("joins", parseList(String.valueOf(r.get("joins_cfg"))));
            item.put("preAggs", parseList(String.valueOf(r.get("pre_aggs_cfg"))));

            List<Map<String, Object>> rawDims = metaJdbc.queryForList(
                    "SELECT id, dim_code, dim_name, sql_expr, data_type, is_time_dim, hierarchy_cfg, granularities, description " +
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

        List<Map<String, Object>> joins = (List<Map<String, Object>>) body.getOrDefault("joins", List.of());
        List<Map<String, Object>> preAggs = (List<Map<String, Object>>) body.getOrDefault("preAggs", List.of());
        List<Map<String, Object>> dimensions = (List<Map<String, Object>>) body.getOrDefault("dimensions", List.of());

        String joinsJson = toJson(joins);
        String preAggsJson = toJson(preAggs);

        List<Long> existing = metaJdbc.queryForList(
                "SELECT id FROM dmp_semantic_model WHERE model_code = ?", Long.class, modelCode);
        if (!existing.isEmpty()) {
            metaJdbc.update(
                    "UPDATE dmp_semantic_model SET model_name = ?, domain_code = ?, primary_table_id = ?, " +
                    "time_column = ?, joins_cfg = ?, pre_aggs_cfg = ?, owner = ?, updated_at = CURRENT_TIMESTAMP " +
                    "WHERE model_code = ?",
                    modelName, domainCode, primaryTableId, timeColumn, joinsJson, preAggsJson, owner, modelCode);
        } else {
            metaJdbc.update(
                    "INSERT INTO dmp_semantic_model (model_code, model_name, domain_code, primary_table_id, time_column, joins_cfg, pre_aggs_cfg, yaml_content, status, owner) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, 'visual-ui', 'published', ?)",
                    modelCode, modelName, domainCode, primaryTableId, timeColumn, joinsJson, preAggsJson, owner);
        }

        // 同步该模型的维度列表（含下钻层级、时间粒度与说明）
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
                String desc = d.get("description") == null ? "" : String.valueOf(d.get("description"));
                metaJdbc.update(
                        "INSERT INTO dmp_dimension (dim_code, dim_name, model_code, sql_expr, data_type, is_time_dim, hierarchy_cfg, granularities, description) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        dimCode, dimName, modelCode, sqlExpr, dataType, isTime, hierarchyJson, granularitiesJson, desc);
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
                "SELECT m.model_code, m.joins_cfg, t.schema_name, t.table_name " +
                "FROM dmp_semantic_model m JOIN dmp_table_asset t ON m.primary_table_id = t.id " +
                "WHERE m.model_code = ?",
                modelCode);
        String baseTable = model.get("schema_name") + "." + model.get("table_name");
        List<Map<String, Object>> joins = parseList(String.valueOf(model.get("joins_cfg")));

        List<String> selectClauses = new ArrayList<>();
        List<String> groupByClauses = new ArrayList<>();

        for (String dimCode : reqDims) {
            List<String> exprs = metaJdbc.queryForList(
                    "SELECT sql_expr FROM dmp_dimension WHERE model_code = ? AND dim_code = ?",
                    String.class, modelCode, dimCode);
            String expr = exprs.isEmpty() ? "t." + dimCode : exprs.get(0);
            selectClauses.add("  " + expr + " AS " + dimCode);
            groupByClauses.add(expr);
        }

        for (String metricCode : reqMetrics) {
            List<String> formulas = metaJdbc.queryForList(
                    "SELECT formula_expr FROM dmp_metric_definition WHERE model_code = ? AND metric_code = ?",
                    String.class, modelCode, metricCode);
            if (formulas.isEmpty()) {
                throw new IllegalArgumentException("未找到指标定义: " + metricCode + "（请先在指标体系发布）");
            }
            selectClauses.add("  " + formulas.get(0) + " AS " + metricCode);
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
        if (!groupByClauses.isEmpty()) {
            ddl.append("GROUP BY ").append(String.join(", ", groupByClauses));
        }
        String finalSql = ddl.toString().trim();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("modelCode", modelCode);
        result.put("targetTable", targetTable);
        result.put("sql", finalSql);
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
        y.append("  owner: ").append(model.get("owner")).append("\n\n");

        List<Map<String, Object>> joins = (List<Map<String, Object>>) model.getOrDefault("joins", List.of());
        y.append("joins:\n");
        if (joins.isEmpty()) {
            y.append("  []\n");
        } else {
            for (Map<String, Object> j : joins) {
                y.append("  - name: ").append(j.get("name")).append("\n");
                y.append("    type: ").append(j.getOrDefault("type", "LEFT")).append("\n");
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
                y.append("  - code: ").append(m.get("metric_code")).append("\n");
                y.append("    name: ").append(m.get("metric_name")).append("\n");
                y.append("    type: ").append(m.get("metric_type")).append("\n");
                y.append("    formula: \"").append(m.get("formula_expr")).append("\"\n");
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
