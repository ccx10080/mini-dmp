package com.minidmp.semantic;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * YAML 语义模型与指标热加载服务：扫描 semantic/models 与 semantic/metrics 并幂等同步至元数据库。
 */
@Service
public class SemanticYamlLoaderService {

    private static final Logger log = LoggerFactory.getLogger(SemanticYamlLoaderService.class);

    private final JdbcTemplate metaJdbc;
    private final ObjectMapper jsonMapper;
    private final ObjectMapper yamlMapper = new ObjectMapper(new YAMLFactory());
    private final PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();

    @Value("${mini-dmp.semantic.model-location:classpath:semantic/models/*.yaml}")
    private String modelLocation;

    @Value("${mini-dmp.semantic.metric-location:classpath:semantic/metrics/*.yaml}")
    private String metricLocation;

    public SemanticYamlLoaderService(JdbcTemplate metaJdbc, ObjectMapper jsonMapper) {
        this.metaJdbc = metaJdbc;
        this.jsonMapper = jsonMapper;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        try {
            Map<String, Object> summary = reloadAll();
            log.info("Loaded semantic YAML definitions on startup: {}", summary);
        } catch (Exception e) {
            log.warn("Skipped startup YAML semantic load: {}", e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> reloadAll() {
        int modelsLoaded = 0;
        int dimsLoaded = 0;
        int metricsLoaded = 0;

        try {
            Resource[] modelResources = resolver.getResources(modelLocation);
            for (Resource res : modelResources) {
                if (!res.exists()) continue;
                String rawYaml = res.getContentAsString(StandardCharsets.UTF_8);
                Map<String, Object> doc = yamlMapper.readValue(rawYaml, new TypeReference<>() {});
                Map<String, Object> meta = (Map<String, Object>) doc.getOrDefault("metadata", Map.of());
                Map<String, Object> source = (Map<String, Object>) doc.getOrDefault("source", Map.of());

                String modelCode = String.valueOf(meta.get("code"));
                String modelName = String.valueOf(meta.getOrDefault("name", modelCode));
                String domain = String.valueOf(meta.getOrDefault("domain", "trade"));
                String owner = String.valueOf(meta.getOrDefault("owner", "data_team"));
                String timeDim = String.valueOf(source.getOrDefault("default_time_dimension", "pay_date"));
                Object rawFilter = source.containsKey("default_filter") ? source.get("default_filter") : meta.get("default_filter");
                String defaultFilter = rawFilter == null ? "" : DataModelService.validateDefaultFilter(String.valueOf(rawFilter));

                List<Map<String, Object>> joins = (List<Map<String, Object>>) doc.getOrDefault("joins", List.of());
                List<Map<String, Object>> preAggs = (List<Map<String, Object>>) doc.getOrDefault("pre_aggregations", List.of());

                String joinsJson = jsonMapper.writeValueAsString(normalizeJoins(joins));
                String preAggsJson = jsonMapper.writeValueAsString(normalizePreAggs(preAggs));

                List<Long> existingModels = metaJdbc.queryForList(
                        "SELECT id FROM dmp_semantic_model WHERE model_code = ?", Long.class, modelCode);
                if (!existingModels.isEmpty()) {
                    metaJdbc.update(
                            "UPDATE dmp_semantic_model SET model_name = ?, domain_code = ?, time_column = ?, joins_cfg = ?, pre_aggs_cfg = ?, default_filter = ?, yaml_content = ?, owner = ?, updated_at = CURRENT_TIMESTAMP WHERE model_code = ?",
                            modelName, domain, timeDim, joinsJson, preAggsJson, defaultFilter, rawYaml, owner, modelCode);
                } else {
                    Long primaryTableId = resolvePrimaryTableId(String.valueOf(source.getOrDefault("table", "")));
                    metaJdbc.update(
                            "INSERT INTO dmp_semantic_model (model_code, model_name, domain_code, primary_table_id, time_column, joins_cfg, pre_aggs_cfg, default_filter, yaml_content, status, owner) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'published', ?)",
                            modelCode, modelName, domain, primaryTableId, timeDim, joinsJson, preAggsJson, defaultFilter, rawYaml, owner);
                }
                modelsLoaded++;

                List<Map<String, Object>> dimensions = (List<Map<String, Object>>) doc.getOrDefault("dimensions", List.of());
                for (Map<String, Object> d : dimensions) {
                    String dimCode = String.valueOf(d.get("code"));
                    String dimName = String.valueOf(d.getOrDefault("name", dimCode));
                    String type = String.valueOf(d.getOrDefault("type", "STRING")).toUpperCase();
                    String expr = String.valueOf(d.get("expr"));
                    String folder = d.get("folder") == null ? "" : String.valueOf(d.get("folder")).trim();
                    boolean isTime = "DATE".equals(type) || "TIME".equals(type) || "TIMESTAMP".equals(type);

                    List<Long> existingDims = metaJdbc.queryForList(
                            "SELECT id FROM dmp_dimension WHERE dim_code = ?", Long.class, dimCode);
                    if (!existingDims.isEmpty()) {
                        metaJdbc.update(
                                "UPDATE dmp_dimension SET dim_name = ?, model_code = ?, sql_expr = ?, data_type = ?, is_time_dim = ?, folder = ? WHERE dim_code = ?",
                                dimName, modelCode, expr, type, isTime, folder, dimCode);
                    } else {
                        metaJdbc.update(
                                "INSERT INTO dmp_dimension (dim_code, dim_name, model_code, sql_expr, data_type, is_time_dim, folder) VALUES (?, ?, ?, ?, ?, ?, ?)",
                                dimCode, dimName, modelCode, expr, type, isTime, folder);
                    }
                    dimsLoaded++;
                }
            }

            Resource[] metricResources = resolver.getResources(metricLocation);
            for (Resource res : metricResources) {
                if (!res.exists()) continue;
                String rawYaml = res.getContentAsString(StandardCharsets.UTF_8);
                Map<String, Object> doc = yamlMapper.readValue(rawYaml, new TypeReference<>() {});
                Map<String, Object> meta = (Map<String, Object>) doc.getOrDefault("metadata", Map.of());
                String domain = String.valueOf(meta.getOrDefault("domain", "trade"));
                String modelCode = String.valueOf(meta.get("model"));

                Map<String, String> modifierSqlMap = new LinkedHashMap<>();
                for (Map<String, Object> mod : (List<Map<String, Object>>) doc.getOrDefault("modifiers", List.of())) {
                    modifierSqlMap.put(String.valueOf(mod.get("code")), String.valueOf(mod.get("sql")));
                }

                for (Map<String, Object> m : (List<Map<String, Object>>) doc.getOrDefault("metrics", List.of())) {
                    String metricCode = String.valueOf(m.get("code"));
                    String metricName = String.valueOf(m.getOrDefault("name", metricCode));
                    String type = String.valueOf(m.getOrDefault("type", "ATOMIC")).toUpperCase();
                    String agg = String.valueOf(m.getOrDefault("agg", "EXPR")).toUpperCase();
                    String formula = resolveFormula(m, type, agg);
                    String unit = String.valueOf(m.getOrDefault("unit", ""));
                    String format = String.valueOf(m.getOrDefault("format", "#,##0.00"));
                    String caliber = String.valueOf(m.getOrDefault("biz_caliber", ""));

                    List<String> modSqls = new ArrayList<>();
                    for (Object f : (List<Object>) m.getOrDefault("filters", List.of())) {
                        String sqlCond = modifierSqlMap.get(String.valueOf(f));
                        if (sqlCond != null) modSqls.add(sqlCond);
                    }
                    String modifiersJson = jsonMapper.writeValueAsString(modSqls);
                    String dependsOnJson = jsonMapper.writeValueAsString(SemanticSqlCompiler.extractMetricReferences(formula));

                    List<Long> existingMetrics = metaJdbc.queryForList(
                            "SELECT id FROM dmp_metric_definition WHERE metric_code = ?", Long.class, metricCode);
                    if (!existingMetrics.isEmpty()) {
                        metaJdbc.update(
                                "UPDATE dmp_metric_definition SET metric_name = ?, metric_type = ?, domain_code = ?, model_code = ?, agg_type = ?, formula_expr = ?, depends_on = ?, modifiers_cfg = ?, unit = ?, format_pattern = ?, biz_caliber = ?, updated_at = CURRENT_TIMESTAMP WHERE metric_code = ?",
                                metricName, type, domain, modelCode, agg, formula, dependsOnJson, modifiersJson, unit, format, caliber, metricCode);
                    } else {
                        metaJdbc.update(
                                "INSERT INTO dmp_metric_definition (metric_code, metric_name, metric_type, domain_code, model_code, agg_type, formula_expr, depends_on, modifiers_cfg, unit, format_pattern, biz_caliber, tech_owner, biz_owner, status) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'data_team', 'biz_ops', 'published')",
                                metricCode, metricName, type, domain, modelCode, agg, formula, dependsOnJson, modifiersJson, unit, format, caliber);
                    }
                    metricsLoaded++;
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("加载语义 YAML 配置失败: " + e.getMessage(), e);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("modelsLoaded", modelsLoaded);
        summary.put("dimensionsLoaded", dimsLoaded);
        summary.put("metricsLoaded", metricsLoaded);
        return summary;
    }

    private String resolveFormula(Map<String, Object> m, String type, String agg) {
        if ("COMPOSITE".equals(type) || m.containsKey("formula")) {
            return String.valueOf(m.get("formula"));
        }
        String expr = String.valueOf(m.get("expr"));
        return switch (agg) {
            case "COUNT_DISTINCT" -> "COUNT(DISTINCT " + expr + ")";
            case "SUM", "AVG", "MIN", "MAX", "COUNT" -> agg + "(" + expr + ")";
            default -> expr;
        };
    }

    private List<Map<String, Object>> normalizeJoins(List<Map<String, Object>> joins) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> j : joins) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", j.get("name"));
            item.put("table", j.get("table"));
            item.put("type", j.getOrDefault("type", "LEFT"));
            item.put("cardinality", j.getOrDefault("cardinality", "N:1"));
            item.put("on", j.getOrDefault("sql_on", j.get("on")));
            out.add(item);
        }
        return out;
    }

    private List<Map<String, Object>> normalizePreAggs(List<Map<String, Object>> preAggs) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> p : preAggs) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", p.get("name"));
            item.put("targetTable", p.getOrDefault("target_table", p.get("targetTable")));
            item.put("dimensions", p.getOrDefault("dimensions", List.of()));
            item.put("metrics", p.getOrDefault("metrics", List.of()));
            out.add(item);
        }
        return out;
    }

    private Long resolvePrimaryTableId(String fullTable) {
        String[] parts = fullTable.split("\\.");
        String tableName = parts.length == 2 ? parts[1] : fullTable;
        List<Long> ids = metaJdbc.queryForList(
                "SELECT id FROM dmp_table_asset WHERE table_name = ? LIMIT 1", Long.class, tableName);
        return ids.isEmpty() ? 1L : ids.get(0);
    }
}
