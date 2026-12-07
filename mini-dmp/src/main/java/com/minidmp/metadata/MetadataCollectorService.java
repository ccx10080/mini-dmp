package com.minidmp.metadata;

import com.minidmp.datasource.DatasourceService;
import com.minidmp.engine.DuckDbQueryEngine;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 元数据自动采集与资产目录管理服务：支持自动扫描、手动登记物理表资产、在线编辑表元数据与字段 L1-L4 敏感分级。
 */
@Service
public class MetadataCollectorService {

    private static final Set<String> IGNORED_SCHEMAS = Set.of(
            "information_schema", "pg_catalog", "mysql", "performance_schema", "sys", "system"
    );

    private final JdbcTemplate metaJdbc;
    private final DatasourceService datasourceService;
    private final DuckDbQueryEngine duckDbQueryEngine;

    public MetadataCollectorService(JdbcTemplate metaJdbc,
                                    DatasourceService datasourceService,
                                    DuckDbQueryEngine duckDbQueryEngine) {
        this.metaJdbc = metaJdbc;
        this.datasourceService = datasourceService;
        this.duckDbQueryEngine = duckDbQueryEngine;
    }

    public Map<String, Object> scanDatasource(String datasourceCode) {
        Long dsId = metaJdbc.queryForObject(
                "SELECT id FROM dmp_datasource WHERE code = ?", Long.class, datasourceCode);

        String tableSql = "SELECT table_catalog, table_schema, table_name " +
                "FROM information_schema.tables " +
                "WHERE table_type IN ('BASE TABLE', 'VIEW') " +
                "ORDER BY table_schema, table_name";

        List<Map<String, Object>> tables = datasourceService.queryByCode(datasourceCode, tableSql);
        int syncedTables = 0;
        int syncedColumns = 0;

        for (Map<String, Object> tbl : tables) {
            String schema = str(tbl, "table_schema");
            String tableName = str(tbl, "table_name");
            String dbName = str(tbl, "table_catalog");
            if (dbName.isBlank()) dbName = datasourceCode;
            if (IGNORED_SCHEMAS.contains(schema.toLowerCase())) {
                continue;
            }

            String layer = inferLayer(schema, tableName);
            Long tableId = upsertTableAsset(dsId, dbName, schema, tableName, layer);

            String safeSchema = schema.replace("'", "''");
            String safeTable = tableName.replace("'", "''");
            String colSql = "SELECT column_name, data_type, is_nullable, ordinal_position " +
                    "FROM information_schema.columns " +
                    "WHERE table_schema = '" + safeSchema + "' AND table_name = '" + safeTable + "' " +
                    "ORDER BY ordinal_position";

            List<Map<String, Object>> cols = datasourceService.queryByCode(datasourceCode, colSql);
            for (Map<String, Object> col : cols) {
                String colName = str(col, "column_name");
                String dataType = str(col, "data_type");
                boolean nullable = !"NO".equalsIgnoreCase(str(col, "is_nullable"));
                int pos = col.get("ordinal_position") instanceof Number n ? n.intValue() : 0;
                upsertColumnAsset(tableId, colName, dataType, nullable, pos);
                syncedColumns++;
            }
            syncedTables++;
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("datasourceCode", datasourceCode);
        summary.put("syncedTables", syncedTables);
        summary.put("syncedColumns", syncedColumns);
        return summary;
    }

    /**
     * 手动登记数据表资产（可选在本地 DuckDB 同步执行建表 DDL）。
     */
    public Map<String, Object> createTableAsset(Map<String, Object> body) {
        String dsCode = String.valueOf(body.getOrDefault("datasourceCode", "ds_local_duckdb"));
        String schema = String.valueOf(body.getOrDefault("schemaName", "ods")).trim();
        String tableName = String.valueOf(body.getOrDefault("tableName", "")).trim();
        if (tableName.isBlank()) {
            throw new IllegalArgumentException("tableName 不能为空");
        }
        String layer = String.valueOf(body.getOrDefault("layer", inferLayer(schema, tableName))).toUpperCase();
        String domainCode = body.get("domainCode") == null ? null : String.valueOf(body.get("domainCode"));
        String cnName = body.get("cnName") == null ? null : String.valueOf(body.get("cnName"));
        String description = body.get("description") == null ? null : String.valueOf(body.get("description"));
        String ddl = body.get("createDdl") == null ? null : String.valueOf(body.get("createDdl")).trim();

        Long dsId = metaJdbc.queryForObject("SELECT id FROM dmp_datasource WHERE code = ?", Long.class, dsCode);

        if ("ds_local_duckdb".equals(dsCode) && ddl != null && !ddl.isBlank()) {
            duckDbQueryEngine.executeUpdate("CREATE SCHEMA IF NOT EXISTS " + schema);
            duckDbQueryEngine.executeUpdate(ddl);
        }

        String dbName = "ds_local_duckdb".equals(dsCode) ? "dmp_dw" : dsCode;
        Long tableId = upsertTableAsset(dsId, dbName, schema, tableName, layer);
        metaJdbc.update(
                "UPDATE dmp_table_asset SET cn_name = ?, domain_code = ?, description = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                cnName, domainCode, description, tableId);

        if ("ds_local_duckdb".equals(dsCode) && ddl != null && !ddl.isBlank()) {
            scanDatasource(dsCode);
        }
        return metaJdbc.queryForMap("SELECT * FROM dmp_table_asset WHERE id = ?", tableId);
    }

    public Map<String, Object> updateTableAsset(Long tableId, Map<String, Object> body) {
        String cnName = body.get("cnName") == null ? null : String.valueOf(body.get("cnName"));
        String layer = body.get("layer") == null ? null : String.valueOf(body.get("layer")).toUpperCase();
        String domainCode = body.get("domainCode") == null ? null : String.valueOf(body.get("domainCode"));
        String description = body.get("description") == null ? null : String.valueOf(body.get("description"));

        metaJdbc.update(
                "UPDATE dmp_table_asset SET cn_name = COALESCE(?, cn_name), layer = COALESCE(?, layer), " +
                "domain_code = COALESCE(?, domain_code), description = COALESCE(?, description), updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                cnName, layer, domainCode, description, tableId);
        return metaJdbc.queryForMap("SELECT * FROM dmp_table_asset WHERE id = ?", tableId);
    }

    public Map<String, Object> updateColumnMeta(Long columnId, Map<String, Object> body) {
        String securityLevel = body.get("securityLevel") == null ? null : String.valueOf(body.get("securityLevel")).toUpperCase();
        String cnName = body.get("cnName") == null ? null : String.valueOf(body.get("cnName"));

        metaJdbc.update(
                "UPDATE dmp_column_asset SET security_level = COALESCE(?, security_level), " +
                "cn_name = COALESCE(?, cn_name), updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                securityLevel, cnName, columnId);
        return metaJdbc.queryForMap("SELECT * FROM dmp_column_asset WHERE id = ?", columnId);
    }

    private Long upsertTableAsset(Long dsId, String dbName, String schema, String tableName, String layer) {
        List<Long> existing = metaJdbc.queryForList(
                "SELECT id FROM dmp_table_asset WHERE datasource_id = ? AND db_name = ? AND schema_name = ? AND table_name = ?",
                Long.class, dsId, dbName, schema, tableName);
        if (!existing.isEmpty()) {
            Long id = existing.get(0);
            metaJdbc.update(
                    "UPDATE dmp_table_asset SET layer = ?, last_sync_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                    layer, id);
            return id;
        }
        metaJdbc.update(
                "INSERT INTO dmp_table_asset (datasource_id, db_name, schema_name, table_name, layer, tech_owner, last_sync_at) " +
                "VALUES (?, ?, ?, ?, ?, 'auto_scanner', CURRENT_TIMESTAMP)",
                dsId, dbName, schema, tableName, layer);
        return metaJdbc.queryForObject(
                "SELECT id FROM dmp_table_asset WHERE datasource_id = ? AND db_name = ? AND schema_name = ? AND table_name = ?",
                Long.class, dsId, dbName, schema, tableName);
    }

    private void upsertColumnAsset(Long tableId, String colName, String dataType, boolean nullable, int pos) {
        List<Long> existing = metaJdbc.queryForList(
                "SELECT id FROM dmp_column_asset WHERE table_id = ? AND column_name = ?",
                Long.class, tableId, colName);
        if (!existing.isEmpty()) {
            metaJdbc.update(
                    "UPDATE dmp_column_asset SET data_type = ?, is_nullable = ?, ordinal_pos = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                    dataType, nullable, pos, existing.get(0));
        } else {
            metaJdbc.update(
                    "INSERT INTO dmp_column_asset (table_id, column_name, data_type, is_nullable, ordinal_pos) VALUES (?, ?, ?, ?, ?)",
                    tableId, colName, dataType, nullable, pos);
        }
    }

    public List<Map<String, Object>> listTables(String datasourceCode, String layer) {
        StringBuilder sql = new StringBuilder(
                "SELECT t.id, d.code AS datasource_code, t.db_name, t.schema_name, t.table_name, " +
                "t.layer, t.domain_code, t.cn_name, t.description, t.last_sync_at " +
                "FROM dmp_table_asset t JOIN dmp_datasource d ON t.datasource_id = d.id WHERE 1=1 ");
        if (datasourceCode != null && !datasourceCode.isBlank()) {
            sql.append("AND d.code = '").append(datasourceCode.replace("'", "''")).append("' ");
        }
        if (layer != null && !layer.isBlank()) {
            sql.append("AND t.layer = '").append(layer.replace("'", "''")).append("' ");
        }
        sql.append("ORDER BY t.id ASC");
        return metaJdbc.queryForList(sql.toString());
    }

    public List<Map<String, Object>> listColumns(Long tableId) {
        return metaJdbc.queryForList(
                "SELECT id, column_name, data_type, is_primary_key, is_nullable, security_level, cn_name, ordinal_pos " +
                "FROM dmp_column_asset WHERE table_id = ? ORDER BY ordinal_pos ASC", tableId);
    }

    public List<Map<String, Object>> searchColumns(String keyword) {
        String kw = keyword == null ? "" : keyword.trim().toLowerCase();
        String pattern = "%" + kw + "%";
        return metaJdbc.queryForList(
                "SELECT c.id AS column_id, c.column_name, c.data_type, c.security_level, c.cn_name, " +
                "t.id AS table_id, t.schema_name, t.table_name, t.cn_name AS table_cn_name, t.layer, d.code AS datasource_code " +
                "FROM dmp_column_asset c " +
                "JOIN dmp_table_asset t ON c.table_id = t.id " +
                "JOIN dmp_datasource d ON t.datasource_id = d.id " +
                "WHERE LOWER(c.column_name) LIKE ? OR LOWER(COALESCE(c.cn_name, '')) LIKE ? " +
                "ORDER BY t.id ASC, c.ordinal_pos ASC LIMIT 100",
                pattern, pattern);
    }

    private String inferLayer(String schema, String tableName) {
        String combined = (schema + "_" + tableName).toLowerCase();
        if (combined.startsWith("ods")) return "ODS";
        if (combined.startsWith("dwd")) return "DWD";
        if (combined.startsWith("dim")) return "DIM";
        if (combined.startsWith("dws")) return "DWS";
        if (combined.startsWith("ads")) return "ADS";
        return "ODS";
    }

    private String str(Map<String, Object> row, String key) {
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key) && e.getValue() != null) {
                return String.valueOf(e.getValue());
            }
        }
        return "";
    }
}
