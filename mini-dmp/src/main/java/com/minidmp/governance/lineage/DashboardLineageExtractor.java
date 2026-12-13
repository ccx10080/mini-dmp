package com.minidmp.governance.lineage;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 业务看板血缘采集器 SPI（MODEL / METRIC / REPORT -> DASHBOARD）：
 * 解析 dmp_dashboard.schema_json 中的组件数据源（SAVED_APP / REPORT_DEF / KPI metricField）。
 */
@Component
public class DashboardLineageExtractor implements LineageExtractor {

    private final JdbcTemplate metaJdbc;
    private final ObjectMapper objectMapper;

    public DashboardLineageExtractor(JdbcTemplate metaJdbc, ObjectMapper objectMapper) {
        this.metaJdbc = metaJdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public String extractorCode() {
        return "dashboard";
    }

    @Override
    public String displayName() {
        return "业务看板血缘采集器";
    }

    @Override
    public String description() {
        return "自动解析看板组件配置（KPI 卡片、即席嵌入、中国式报表嵌入），提取到看板的消费血缘（MODEL/METRIC/REPORT -> DASHBOARD）";
    }

    @Override
    public int order() {
        return 50;
    }

    @Override
    public List<LineageEdgeRecord> extract() {
        List<LineageEdgeRecord> edges = new ArrayList<>();
        try {
            Map<String, Map<String, Object>> dataAppIndex = loadDataAppIndex();
            List<Map<String, Object>> rows = metaJdbc.queryForList(
                    "SELECT dashboard_id, name, schema_json FROM dmp_dashboard");
            for (Map<String, Object> r : rows) {
                String dashId = str(r.get("dashboard_id"));
                if (dashId.isBlank()) continue;
                String dashNode = "dashboard:" + dashId;
                Map<String, Object> schema = parseMap(str(r.get("schema_json")));
                Object widgetsObj = schema.get("widgets");
                if (!(widgetsObj instanceof List<?> widgets)) continue;

                for (Object wObj : widgets) {
                    if (!(wObj instanceof Map<?, ?> w)) continue;
                    String wTitle = str(w.get("title"));
                    Map<String, Object> ds = asMap(w.get("dataSource"));
                    Map<String, Object> props = asMap(w.get("props"));
                    String kind = str(ds.get("kind")).toUpperCase();
                    String refId = str(ds.get("refId"));

                    if ("REPORT_DEF".equals(kind) && !refId.isBlank()) {
                        edges.add(new LineageEdgeRecord(
                                "ASSET", "REPORT", "report:" + refId,
                                "DASHBOARD", dashNode,
                                "看板嵌入报表组件: " + wTitle,
                                "DASHBOARD_WIDGET",
                                "extractor:dashboard"
                        ));
                    } else if ("SAVED_APP".equals(kind) && !refId.isBlank()) {
                        Map<String, Object> app = dataAppIndex.get(refId);
                        if (app != null) {
                            String modelCode = str(app.get("model_code"));
                            if (!modelCode.isBlank()) {
                                edges.add(new LineageEdgeRecord(
                                        "ASSET", "MODEL", "model:" + modelCode,
                                        "DASHBOARD", dashNode,
                                        "看板组件[" + wTitle + "] -> " + refId,
                                        "DASHBOARD_WIDGET",
                                        "extractor:dashboard"
                                ));
                            }
                            Map<String, Object> cfg = parseMap(str(app.get("config_json")));
                            Object metricsObj = cfg.get("metrics");
                            if (metricsObj instanceof List<?> metrics) {
                                for (Object m : metrics) {
                                    String mCode = str(m);
                                    if (!mCode.isBlank()) {
                                        edges.add(new LineageEdgeRecord(
                                                "ASSET", "METRIC", "metric:" + mCode,
                                                "DASHBOARD", dashNode,
                                                "看板组件消费指标: " + wTitle,
                                                "DASHBOARD_WIDGET",
                                                "extractor:dashboard"
                                        ));
                                    }
                                }
                            }
                        }
                    }

                    String directModel = str(ds.get("modelCode"));
                    if (!directModel.isBlank()) {
                        edges.add(new LineageEdgeRecord(
                                "ASSET", "MODEL", "model:" + directModel,
                                "DASHBOARD", dashNode,
                                "看板直连语义模型: " + wTitle,
                                "DASHBOARD_WIDGET",
                                "extractor:dashboard"
                        ));
                    }

                    String metricField = str(props.get("metricField"));
                    if (!metricField.isBlank()) {
                        edges.add(new LineageEdgeRecord(
                                "ASSET", "METRIC", "metric:" + metricField,
                                "DASHBOARD", dashNode,
                                "看板 KPI 指标卡: " + wTitle,
                                "DASHBOARD_WIDGET",
                                "extractor:dashboard"
                        ));
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return edges;
    }

    private Map<String, Map<String, Object>> loadDataAppIndex() {
        Map<String, Map<String, Object>> idx = new HashMap<>();
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList(
                    "SELECT app_id, model_code, config_json FROM dmp_data_app");
            for (Map<String, Object> r : rows) {
                String id = str(r.get("app_id"));
                if (!id.isBlank()) idx.put(id, r);
            }
        } catch (Exception ignored) {
        }
        return idx;
    }

    private Map<String, Object> parseMap(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
