package com.minidmp.metadata.catalog;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 语义指标资产采集器（METRIC）。
 */
@Component
public class MetricAssetCatalogProvider implements AssetCatalogProvider {

    private final JdbcTemplate metaJdbc;

    public MetricAssetCatalogProvider(JdbcTemplate metaJdbc) {
        this.metaJdbc = metaJdbc;
    }

    @Override
    public String assetType() {
        return "METRIC";
    }

    @Override
    public int order() {
        return 20;
    }

    @Override
    public List<Map<String, Object>> collectAssets() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList("""
                    SELECT id, metric_code, metric_name, metric_type, domain_code, model_code,
                           agg_type, formula_expr, unit, biz_caliber, tech_owner, biz_owner,
                           current_version, status, updated_at
                    FROM dmp_metric_definition
                    ORDER BY id DESC
                    """);
            for (Map<String, Object> r : rows) {
                String code = str(r.get("metric_code"));
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("metricType", str(r.get("metric_type")));
                meta.put("modelCode", str(r.get("model_code")));
                meta.put("aggType", str(r.get("agg_type")));
                meta.put("formulaExpr", str(r.get("formula_expr")));
                meta.put("unit", str(r.get("unit")));
                meta.put("version", r.get("current_version"));

                Map<String, Object> item = new LinkedHashMap<>();
                item.put("urn", "urn:dmp:metric:" + code);
                item.put("assetType", "METRIC");
                item.put("assetTypeLabel", "语义指标");
                item.put("refId", str(r.get("id")));
                item.put("code", code);
                item.put("name", str(r.get("metric_name")));
                item.put("subTitle", "模型 " + str(r.get("model_code")) + " · " + str(r.get("metric_type")).toUpperCase(Locale.ROOT)
                        + (str(r.get("unit")).isBlank() ? "" : " (" + str(r.get("unit")) + ")"));
                item.put("domain", str(r.get("domain_code")).isBlank() ? "未分类" : str(r.get("domain_code")));
                item.put("layer", "");
                item.put("status", normalizeStatus(str(r.get("status"))));
                item.put("owner", str(r.get("tech_owner")).isBlank() ? "data_team" : str(r.get("tech_owner")));
                item.put("bizOwner", str(r.get("biz_owner")));
                item.put("description", str(r.get("biz_caliber")));
                item.put("targetMenu", "metrics");
                item.put("updatedAt", formatTs(r.get("updated_at")));
                item.put("meta", meta);
                out.add(item);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private String normalizeStatus(String s) {
        String u = s.toUpperCase(Locale.ROOT);
        return u.isBlank() ? "PUBLISHED" : u;
    }

    private String formatTs(Object o) {
        if (o == null) return "";
        String s = String.valueOf(o).trim();
        return s.length() > 19 ? s.substring(0, 19) : s;
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
