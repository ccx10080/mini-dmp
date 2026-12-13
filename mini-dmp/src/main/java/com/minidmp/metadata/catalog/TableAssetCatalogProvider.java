package com.minidmp.metadata.catalog;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 物理表资产采集器（TABLE）。
 */
@Component
public class TableAssetCatalogProvider implements AssetCatalogProvider {

    private final JdbcTemplate metaJdbc;

    public TableAssetCatalogProvider(JdbcTemplate metaJdbc) {
        this.metaJdbc = metaJdbc;
    }

    @Override
    public String assetType() {
        return "TABLE";
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public List<Map<String, Object>> collectAssets() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList("""
                    SELECT t.id, t.schema_name, t.table_name, t.layer, t.domain_code, t.cn_name,
                           t.description, t.row_count, t.storage_bytes, t.tech_owner, t.biz_owner,
                           t.updated_at, ds.code AS datasource_code, ds.name AS datasource_name
                    FROM dmp_table_asset t
                    LEFT JOIN dmp_datasource ds ON t.datasource_id = ds.id
                    ORDER BY t.id DESC
                    """);
            Map<Long, Integer> colCounts = queryCountMap("SELECT table_id, COUNT(*) AS cnt FROM dmp_column_asset GROUP BY table_id");
            Map<Long, Integer> dqcCounts = queryCountMap("SELECT table_id, COUNT(*) AS cnt FROM dmp_dqc_rule GROUP BY table_id");

            for (Map<String, Object> r : rows) {
                Long id = r.get("id") instanceof Number n ? n.longValue() : 0L;
                String fullName = str(r.get("schema_name")) + "." + str(r.get("table_name"));
                String cnName = str(r.get("cn_name"));
                int colCnt = colCounts.getOrDefault(id, 0);
                int dqcCnt = dqcCounts.getOrDefault(id, 0);

                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("tableId", id);
                meta.put("schemaName", str(r.get("schema_name")));
                meta.put("tableName", str(r.get("table_name")));
                meta.put("datasourceCode", str(r.get("datasource_code")));
                meta.put("datasourceName", str(r.get("datasource_name")));
                meta.put("columnCount", colCnt);
                meta.put("dqcRuleCount", dqcCnt);
                meta.put("rowCount", r.get("row_count") == null ? 0 : r.get("row_count"));
                meta.put("storageBytes", r.get("storage_bytes") == null ? 0L : r.get("storage_bytes"));

                Map<String, Object> item = new LinkedHashMap<>();
                item.put("urn", "urn:dmp:table:" + fullName);
                item.put("assetType", "TABLE");
                item.put("assetTypeLabel", "物理表");
                item.put("refId", String.valueOf(id));
                item.put("code", fullName);
                item.put("name", cnName.isBlank() ? fullName : cnName);
                item.put("subTitle", fullName + " · " + colCnt + " 字段 · " + dqcCnt + " 条 DQC");
                item.put("domain", str(r.get("domain_code")).isBlank() ? "未分类" : str(r.get("domain_code")));
                item.put("layer", str(r.get("layer")).toUpperCase(Locale.ROOT));
                item.put("status", "PUBLISHED");
                item.put("owner", str(r.get("tech_owner")).isBlank() ? "data_team" : str(r.get("tech_owner")));
                item.put("bizOwner", str(r.get("biz_owner")));
                item.put("description", str(r.get("description")));
                item.put("targetMenu", "assets");
                item.put("updatedAt", formatTs(r.get("updated_at")));
                item.put("meta", meta);
                out.add(item);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private Map<Long, Integer> queryCountMap(String sql) {
        Map<Long, Integer> map = new LinkedHashMap<>();
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList(sql);
            for (Map<String, Object> r : rows) {
                Object idObj = r.get("table_id");
                Object cntObj = r.get("cnt");
                if (idObj instanceof Number idNum && cntObj instanceof Number cntNum) {
                    map.put(idNum.longValue(), cntNum.intValue());
                }
            }
        } catch (Exception ignored) {
        }
        return map;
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
