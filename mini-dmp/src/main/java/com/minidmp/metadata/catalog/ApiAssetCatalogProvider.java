package com.minidmp.metadata.catalog;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 开放数据 API 资产采集器（API）。
 */
@Component
public class ApiAssetCatalogProvider implements AssetCatalogProvider {

    private final JdbcTemplate metaJdbc;

    public ApiAssetCatalogProvider(JdbcTemplate metaJdbc) {
        this.metaJdbc = metaJdbc;
    }

    @Override
    public String assetType() {
        return "API";
    }

    @Override
    public int order() {
        return 40;
    }

    @Override
    public List<Map<String, Object>> collectAssets() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList("""
                    SELECT api_id, api_code, api_name, group_name, api_path, http_method,
                           source_mode, model_code, sql_template, status, version_no,
                           description, owner, updated_at
                    FROM dmp_data_api
                    ORDER BY updated_at DESC
                    """);
            for (Map<String, Object> r : rows) {
                String apiId = str(r.get("api_id"));
                String path = str(r.get("api_path"));
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("apiPath", path);
                meta.put("openUrl", "/api/open" + path);
                meta.put("httpMethod", str(r.get("http_method")));
                meta.put("sourceMode", str(r.get("source_mode")));
                meta.put("modelCode", str(r.get("model_code")));
                meta.put("sqlTemplate", str(r.get("sql_template")));
                meta.put("versionNo", r.get("version_no"));

                Map<String, Object> item = new LinkedHashMap<>();
                item.put("urn", "urn:dmp:api:" + apiId);
                item.put("assetType", "API");
                item.put("assetTypeLabel", "开放 API");
                item.put("refId", apiId);
                item.put("code", "/api/open" + path);
                item.put("name", str(r.get("api_name")));
                item.put("subTitle", str(r.get("http_method")) + " /api/open" + path + " · v" + str(r.get("version_no")));
                item.put("domain", str(r.get("group_name")).isBlank() ? "默认分组" : str(r.get("group_name")));
                item.put("layer", "");
                item.put("status", normalizeStatus(str(r.get("status"))));
                item.put("owner", str(r.get("owner")).isBlank() ? "data_team" : str(r.get("owner")));
                item.put("bizOwner", "");
                item.put("description", str(r.get("description")));
                item.put("targetMenu", "data-service");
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
