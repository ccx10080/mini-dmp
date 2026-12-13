package com.minidmp.metadata.catalog;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 语义模型资产采集器（MODEL）。
 */
@Component
public class ModelAssetCatalogProvider implements AssetCatalogProvider {

    private final JdbcTemplate metaJdbc;

    public ModelAssetCatalogProvider(JdbcTemplate metaJdbc) {
        this.metaJdbc = metaJdbc;
    }

    @Override
    public String assetType() {
        return "MODEL";
    }

    @Override
    public int order() {
        return 30;
    }

    @Override
    public List<Map<String, Object>> collectAssets() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList("""
                    SELECT id, model_code, model_name, domain_code, primary_table_id,
                           time_column, status, owner, updated_at
                    FROM dmp_semantic_model
                    ORDER BY id DESC
                    """);
            for (Map<String, Object> r : rows) {
                String code = str(r.get("model_code"));
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("primaryTableId", str(r.get("primary_table_id")));
                meta.put("timeColumn", str(r.get("time_column")));

                Map<String, Object> item = new LinkedHashMap<>();
                item.put("urn", "urn:dmp:model:" + code);
                item.put("assetType", "MODEL");
                item.put("assetTypeLabel", "语义模型");
                item.put("refId", str(r.get("id")));
                item.put("code", code);
                item.put("name", str(r.get("model_name")));
                item.put("subTitle", code + " · 时间字段 " + str(r.get("time_column")));
                item.put("domain", str(r.get("domain_code")).isBlank() ? "未分类" : str(r.get("domain_code")));
                item.put("layer", "");
                item.put("status", normalizeStatus(str(r.get("status"))));
                item.put("owner", str(r.get("owner")).isBlank() ? "data_team" : str(r.get("owner")));
                item.put("bizOwner", "");
                item.put("description", "语义层逻辑模型，统一封装表关联、预聚合与 RLS 权限");
                item.put("targetMenu", "models");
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
