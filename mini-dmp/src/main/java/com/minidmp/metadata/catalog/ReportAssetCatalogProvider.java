package com.minidmp.metadata.catalog;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 中国式报表资产采集器（REPORT）。
 */
@Component
public class ReportAssetCatalogProvider implements AssetCatalogProvider {

    private final JdbcTemplate metaJdbc;

    public ReportAssetCatalogProvider(JdbcTemplate metaJdbc) {
        this.metaJdbc = metaJdbc;
    }

    @Override
    public String assetType() {
        return "REPORT";
    }

    @Override
    public int order() {
        return 60;
    }

    @Override
    public List<Map<String, Object>> collectAssets() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList("""
                    SELECT report_id, short_code, name, org_name, description, category,
                           status, draft_version, published_version, owner, updated_at
                    FROM dmp_report_template
                    ORDER BY updated_at DESC
                    """);
            for (Map<String, Object> r : rows) {
                String id = str(r.get("report_id"));
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("shortCode", str(r.get("short_code")));
                meta.put("orgName", str(r.get("org_name")));
                meta.put("draftVersion", r.get("draft_version"));
                meta.put("publishedVersion", r.get("published_version"));

                Map<String, Object> item = new LinkedHashMap<>();
                item.put("urn", "urn:dmp:report:" + id);
                item.put("assetType", "REPORT");
                item.put("assetTypeLabel", "中国式报表");
                item.put("refId", id);
                item.put("code", str(r.get("short_code")).isBlank() ? id : str(r.get("short_code")));
                item.put("name", str(r.get("name")));
                item.put("subTitle", "分类 " + str(r.get("category"))
                        + (str(r.get("org_name")).isBlank() ? "" : " · " + str(r.get("org_name"))));
                item.put("domain", str(r.get("category")).isBlank() ? "general" : str(r.get("category")));
                item.put("layer", "");
                item.put("status", normalizeStatus(str(r.get("status"))));
                item.put("owner", str(r.get("owner")).isBlank() ? "data_team" : str(r.get("owner")));
                item.put("bizOwner", "");
                item.put("description", str(r.get("description")));
                item.put("targetMenu", "reports");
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
