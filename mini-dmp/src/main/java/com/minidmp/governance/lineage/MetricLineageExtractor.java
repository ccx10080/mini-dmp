package com.minidmp.governance.lineage;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.semantic.SemanticSqlCompiler;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 指标血缘采集器 SPI（MODEL -> METRIC & 衍生/复合 METRIC -> METRIC）。
 * 同时支持 P1 显式 {{metric_code}} / depends_on 依赖编排与旧版裸编码公式引用提取。
 */
@Component
public class MetricLineageExtractor implements LineageExtractor {

    private final JdbcTemplate metaJdbc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public MetricLineageExtractor(JdbcTemplate metaJdbc) {
        this.metaJdbc = metaJdbc;
    }

    @Override
    public String extractorCode() {
        return "metric";
    }

    @Override
    public String displayName() {
        return "指标体系血缘采集器";
    }

    @Override
    public String description() {
        return "自动提取语义模型到指标、以及复合/衍生指标之间的公式引用血缘（MODEL -> METRIC -> METRIC）";
    }

    @Override
    public int order() {
        return 20;
    }

    @Override
    public List<LineageEdgeRecord> extract() {
        List<LineageEdgeRecord> edges = new ArrayList<>();
        try {
            List<Map<String, Object>> rows;
            try {
                rows = metaJdbc.queryForList("""
                        SELECT metric_code, metric_name, metric_type, model_code, formula_expr, depends_on
                        FROM dmp_metric_definition
                        """);
            } catch (Exception fallback) {
                rows = metaJdbc.queryForList("""
                        SELECT metric_code, metric_name, metric_type, model_code, formula_expr
                        FROM dmp_metric_definition
                        """);
            }

            Set<String> allMetricCodes = new LinkedHashSet<>();
            for (Map<String, Object> r : rows) {
                String code = str(r.get("metric_code"));
                if (!code.isBlank()) allMetricCodes.add(code);
            }

            for (Map<String, Object> r : rows) {
                String metricCode = str(r.get("metric_code"));
                if (metricCode.isBlank()) continue;
                String metricNode = "metric:" + metricCode;
                String modelCode = str(r.get("model_code"));
                String formula = str(r.get("formula_expr"));
                String metricType = str(r.get("metric_type"));

                if (!modelCode.isBlank()) {
                    edges.add(new LineageEdgeRecord(
                            "ASSET", "MODEL", "model:" + modelCode,
                            "METRIC", metricNode,
                            formula.isBlank() ? metricType : formula,
                            "METRIC_DEFINE",
                            "extractor:metric"
                    ));
                }

                // 1. 优先提取显式 depends_on 与 {{metric_code}} 符号依赖
                Set<String> upstreamRefs = new LinkedHashSet<>();
                String dependsOnJson = str(r.get("depends_on"));
                if (!dependsOnJson.isBlank() && dependsOnJson.startsWith("[")) {
                    try {
                        List<String> parsed = objectMapper.readValue(dependsOnJson, new TypeReference<>() {});
                        for (String dep : parsed) {
                            if (dep != null && !dep.isBlank() && !dep.equalsIgnoreCase(metricCode)) {
                                upstreamRefs.add(dep.trim());
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
                for (String symRef : SemanticSqlCompiler.extractMetricReferences(formula)) {
                    if (!symRef.equalsIgnoreCase(metricCode)) {
                        upstreamRefs.add(symRef);
                    }
                }

                // 2. 兼容旧版裸编码引用扫描
                if (!formula.isBlank()) {
                    for (String refCode : allMetricCodes) {
                        if (refCode.equalsIgnoreCase(metricCode)) continue;
                        if (Pattern.compile("\\b" + Pattern.quote(refCode) + "\\b").matcher(formula).find()) {
                            upstreamRefs.add(refCode);
                        }
                    }
                }

                for (String refCode : upstreamRefs) {
                    edges.add(new LineageEdgeRecord(
                            "ASSET", "METRIC", "metric:" + refCode,
                            "METRIC", metricNode,
                            formula,
                            "METRIC_DERIVE",
                            "extractor:metric"
                    ));
                }
            }
        } catch (Exception ignored) {
        }
        return edges;
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
