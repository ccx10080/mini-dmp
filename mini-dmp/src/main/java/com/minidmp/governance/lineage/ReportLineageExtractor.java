package com.minidmp.governance.lineage;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 中国式报表血缘采集器 SPI（MODEL / METRIC / TABLE -> REPORT）：
 * 解析 dmp_report_template.spec_json 中的语义数据集与参数化 SQL 数据集。
 */
@Component
public class ReportLineageExtractor implements LineageExtractor {

    private final JdbcTemplate metaJdbc;
    private final ObjectMapper objectMapper;
    private final ComplexSqlLineageParser sqlParser;

    public ReportLineageExtractor(JdbcTemplate metaJdbc,
                                  ObjectMapper objectMapper,
                                  ComplexSqlLineageParser sqlParser) {
        this.metaJdbc = metaJdbc;
        this.objectMapper = objectMapper;
        this.sqlParser = sqlParser;
    }

    @Override
    public String extractorCode() {
        return "report";
    }

    @Override
    public String displayName() {
        return "中国式报表血缘采集器";
    }

    @Override
    public String description() {
        return "自动解析报表模板 spec_json 数据集，提取模型/指标/物理表到报表的消费血缘（MODEL/METRIC/TABLE -> REPORT）";
    }

    @Override
    public int order() {
        return 40;
    }

    @Override
    public List<LineageEdgeRecord> extract() {
        List<LineageEdgeRecord> edges = new ArrayList<>();
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList(
                    "SELECT report_id, name, spec_json FROM dmp_report_template");
            for (Map<String, Object> r : rows) {
                String reportId = str(r.get("report_id"));
                if (reportId.isBlank()) continue;
                String reportNode = "report:" + reportId;
                String specJson = str(r.get("spec_json"));
                if (specJson.isBlank()) continue;

                Map<String, Object> spec = parseMap(specJson);
                Object dsObj = spec.get("datasets");
                if (!(dsObj instanceof List<?> datasets)) continue;

                for (Object item : datasets) {
                    if (!(item instanceof Map<?, ?> ds)) continue;
                    String provider = str(ds.get("provider")).toUpperCase();
                    String dsName = str(ds.get("name"));
                    String modelCode = str(ds.get("modelCode"));

                    if ("SEMANTIC".equals(provider) || !modelCode.isBlank()) {
                        if (!modelCode.isBlank()) {
                            edges.add(new LineageEdgeRecord(
                                    "ASSET", "MODEL", "model:" + modelCode,
                                    "REPORT", reportNode,
                                    "报表语义数据集: " + dsName,
                                    "REPORT_DATASET",
                                    "extractor:report"
                            ));
                        }
                        Object metricsObj = ds.get("metrics");
                        if (metricsObj instanceof List<?> metrics) {
                            for (Object m : metrics) {
                                String mCode = str(m);
                                if (!mCode.isBlank()) {
                                    edges.add(new LineageEdgeRecord(
                                            "ASSET", "METRIC", "metric:" + mCode,
                                            "REPORT", reportNode,
                                            "报表消费指标: " + dsName,
                                            "REPORT_DATASET",
                                            "extractor:report"
                                    ));
                                }
                            }
                        }
                    }

                    String sql = str(ds.get("sql"));
                    if (!sql.isBlank()) {
                        try {
                            String sanitized = sqlParser.sanitizeParamSql(sql);
                            Set<String> tables = sqlParser.extractUpstreamTables(sanitized);
                            for (String tbl : tables) {
                                edges.add(new LineageEdgeRecord(
                                        "ASSET", "TABLE", tbl,
                                        "REPORT", reportNode,
                                        "报表 SQL 数据集: " + dsName,
                                        "REPORT_DATASET",
                                        "extractor:report"
                                ));
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return edges;
    }

    private Map<String, Object> parseMap(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
