package com.minidmp.sync;

import com.minidmp.common.SqlIdentifierValidator;
import com.minidmp.config.DuckDbConfig;
import com.minidmp.datasource.DatasourceService;
import com.minidmp.datasource.model.DatasourceConfig;
import com.minidmp.engine.DuckDbQueryEngine;
import com.minidmp.metadata.MetadataCollectorService;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 离线数据采集同步服务：支持通用 JDBC 全量/增量同步与 DuckDB 原生 ATTACH 直拉。
 */
@Service
public class OfflineSyncService {

    private final DatasourceService datasourceService;
    private final DuckDbConfig duckDbConfig;
    private final DuckDbQueryEngine duckDbQueryEngine;
    private final MetadataCollectorService metadataCollectorService;

    public OfflineSyncService(DatasourceService datasourceService,
                              DuckDbConfig duckDbConfig,
                              DuckDbQueryEngine duckDbQueryEngine,
                              MetadataCollectorService metadataCollectorService) {
        this.datasourceService = datasourceService;
        this.duckDbConfig = duckDbConfig;
        this.duckDbQueryEngine = duckDbQueryEngine;
        this.metadataCollectorService = metadataCollectorService;
    }

    public Map<String, Object> executeSync(SyncRequest req) {
        long start = System.currentTimeMillis();
        ensureTargetSchema(req.getTargetTable());

        long syncedRows;
        if ("ATTACH".equalsIgnoreCase(req.getEngineMode())) {
            syncedRows = syncViaDuckDbAttach(req);
        } else {
            syncedRows = syncViaJdbcBatch(req);
        }

        if (Boolean.TRUE.equals(req.getRefreshMetadata())) {
            metadataCollectorService.scanDatasource("ds_local_duckdb");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sourceDatasource", req.getSourceDatasourceCode());
        result.put("sourceTable", req.getSourceTable());
        result.put("targetTable", req.getTargetTable());
        result.put("syncMode", req.getSyncMode());
        result.put("engineMode", req.getEngineMode());
        result.put("syncedRows", syncedRows);
        result.put("durationMs", System.currentTimeMillis() - start);
        return result;
    }

    private long syncViaJdbcBatch(SyncRequest req) {
        String safeSource = SqlIdentifierValidator.requireSafeTableName(req.getSourceTable(), "sourceTable");
        String safeTarget = SqlIdentifierValidator.requireSafeTableName(req.getTargetTable(), "targetTable");
        StringBuilder selectSql = new StringBuilder("SELECT * FROM ").append(safeSource);
        boolean isIncremental = "INCREMENTAL".equalsIgnoreCase(req.getSyncMode())
                && req.getIncrementalColumn() != null && !req.getIncrementalColumn().isBlank()
                && req.getLastWatermark() != null && !req.getLastWatermark().isBlank();

        if (isIncremental) {
            String safeWatermark = req.getLastWatermark().replace("'", "''");
            selectSql.append(" WHERE ").append(req.getIncrementalColumn())
                     .append(" > '").append(safeWatermark).append("'");
        }

        List<Map<String, Object>> rows = datasourceService.queryByCode(req.getSourceDatasourceCode(), selectSql.toString());
        if (rows.isEmpty()) {
            return 0L;
        }

        List<String> columns = new ArrayList<>(rows.get(0).keySet());
        try (Connection conn = duckDbConfig.openConnection()) {
            if (!isIncremental) {
                try (Statement stmt = conn.createStatement()) {
                    stmt.execute("DROP TABLE IF EXISTS " + req.getTargetTable());
                }
            }
            createTableIfAbsent(conn, req.getTargetTable(), rows.get(0));

            String placeholders = String.join(", ", columns.stream().map(c -> "?").toList());
            String insertSql = "INSERT INTO " + req.getTargetTable() + " (" + String.join(", ", columns) + ") VALUES (" + placeholders + ")";

            try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                for (Map<String, Object> row : rows) {
                    for (int i = 0; i < columns.size(); i++) {
                        ps.setObject(i + 1, row.get(columns.get(i)));
                    }
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return rows.size();
        } catch (Exception e) {
            throw new IllegalStateException("JDBC 批量同步写入 DuckDB 失败: " + e.getMessage(), e);
        }
    }

    private long syncViaDuckDbAttach(SyncRequest req) {
        String safeSource = SqlIdentifierValidator.requireSafeTableName(req.getSourceTable(), "sourceTable");
        String safeTarget = SqlIdentifierValidator.requireSafeTableName(req.getTargetTable(), "targetTable");
        String engine = datasourceService.loadEngineType(req.getSourceDatasourceCode());
        DatasourceConfig cfg = datasourceService.loadDecryptedConfig(req.getSourceDatasourceCode());
        if (!"postgres".equalsIgnoreCase(engine) && !"postgresql".equalsIgnoreCase(engine)) {
            throw new IllegalArgumentException("ATTACH 模式当前示例支持 PostgreSQL，其余引擎请使用默认 JDBC 模式");
        }
        String pgUri = buildPostgresAttachUri(cfg);
        try {
            duckDbQueryEngine.syncFromPostgresViaAttach(pgUri, safeSource, safeTarget);
        } catch (Exception e) {
            throw new IllegalStateException("DuckDB ATTACH 同步失败: " + SqlIdentifierValidator.redactCredentials(e.getMessage()));
        }
        List<Map<String, Object>> cntRows = duckDbQueryEngine.executeQuery("SELECT COUNT(*) AS cnt FROM " + safeTarget);
        Object val = cntRows.isEmpty() ? 0 : cntRows.get(0).get("cnt");
        return val instanceof Number n ? n.longValue() : 0L;
    }

    private void ensureTargetSchema(String targetTable) {
        if (targetTable.contains(".")) {
            String schema = targetTable.substring(0, targetTable.indexOf('.'));
            duckDbQueryEngine.executeUpdate("CREATE SCHEMA IF NOT EXISTS " + schema);
        }
    }

    private void createTableIfAbsent(Connection conn, String targetTable, Map<String, Object> sampleRow) throws Exception {
        List<String> colDefs = new ArrayList<>();
        for (Map.Entry<String, Object> entry : sampleRow.entrySet()) {
            colDefs.add(entry.getKey() + " " + inferDuckDbType(entry.getValue()));
        }
        String ddl = "CREATE TABLE IF NOT EXISTS " + targetTable + " (" + String.join(", ", colDefs) + ")";
        try (Statement stmt = conn.createStatement()) {
            stmt.execute(ddl);
        }
    }

    private String inferDuckDbType(Object val) {
        if (val instanceof Integer || val instanceof Long) return "BIGINT";
        if (val instanceof Float || val instanceof Double || val instanceof java.math.BigDecimal) return "DOUBLE";
        if (val instanceof Boolean) return "BOOLEAN";
        if (val instanceof java.sql.Date || val instanceof java.time.LocalDate) return "DATE";
        if (val instanceof java.sql.Timestamp || val instanceof java.time.LocalDateTime) return "TIMESTAMP";
        return "VARCHAR";
    }

    private String buildPostgresAttachUri(DatasourceConfig cfg) {
        String url = cfg.getJdbcUrl().replaceFirst("^jdbc:", "");
        if (cfg.getUsername() == null || cfg.getUsername().isBlank()) {
            return url;
        }
        String sep = url.contains("?") ? "&" : "?";
        return url + sep + "user=" + cfg.getUsername() + "&password=" + (cfg.getPassword() == null ? "" : cfg.getPassword());
    }
}
