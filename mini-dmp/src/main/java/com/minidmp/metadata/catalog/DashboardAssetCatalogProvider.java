package com.minidmp.metadata.catalog;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 业务看板资产采集器（DASHBOARD）。
 */
@Component
public class DashboardAssetCatalogProvider implements AssetCatalogProvider {

    private final JdbcTemplate metaJdbc;

    public DashboardAssetCatalogProvider(JdbcTemplate metaJdbc) {
        this.metaJdbc = metaJdbc;
    }

    @Override
    public String assetType() {
        return "DASHBOARD";
    }

    @Override
    public int order() {
        return 50;
    }

    @Override
    public List<Map<String, Object>> collectAssets() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList("""
                    SELECT dashboard_id, short_code, name, description, folder, status,
                           version_no, owner, updated_at
                    FROM dmp_dashboard
                    ORDER BY updated_at DESC
                    """);
            for (Map<String, Object> r : rows) {
                String id = str(r.get("dashboard_id"));
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("shortCode", str(r.get("short_code")));
                meta.put("versionNo", r.get("version_no"));
                meta.put("folder", str(r.get("folder")));

                Map<String, Object> item = new LinkedHashMap<>();
                item.put("urn", "urn:dmp:dashboard:" + id);
                item.put("assetType", "DASHBOARD");
                item.put("assetTypeLabel", "业务看板");
                item.put("refId", id);
                item.put("code", str(r.get("short_code")).isBlank() ? id : str(r.get("short_code")));
                item.put("name", str(r.get("name")));
                item.put("subTitle", "目录 " + str(r.get("folder")) + " · v" + str(r.get("version_no")));
                item.put("domain", str(r.get("folder")).isBlank() ? "经营分析" : str(r.get("folder")));
                item.put("layer", "");
                item.put("status", normalizeStatus(str(r.get("status"))));
                item.put("owner", str(r.get("owner")).isBlank() ? "analyst" : str(r.get("owner")));
                item.put("bizOwner", "");
                item.put("description", str(r.get("description")));
                item.put("targetMenu", "dashboards");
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
