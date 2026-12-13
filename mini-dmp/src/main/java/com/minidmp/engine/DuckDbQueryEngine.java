package com.minidmp.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.config.DuckDbConfig;
import com.minidmp.datasource.model.DatasourceConfig;
import org.springframework.stereotype.Component;

import java.io.BufferedOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class DuckDbQueryEngine implements QueryEngineAdapter {

    private static final int DEFAULT_QUERY_TIMEOUT_SEC = 30;

    private final DuckDbConfig duckDbConfig;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ConcurrentHashMap<String, Statement> runningStatements = new ConcurrentHashMap<>();

    public DuckDbQueryEngine(DuckDbConfig duckDbConfig) {
        this.duckDbConfig = duckDbConfig;
    }

    @Override
    public boolean supports(String engineType) {
        return "duckdb".equalsIgnoreCase(engineType);
    }

    @Override
    public List<Map<String, Object>> executeQuery(DatasourceConfig config, String sql) {
        return executeQuery(config, null, sql);
    }

    public List<Map<String, Object>> executeQuery(String traceId, String sql) {
        return executeQuery(null, traceId, sql);
    }

    public List<Map<String, Object>> executeQuery(DatasourceConfig config, String traceId, String sql) {
        String jdbcUrl = (config == null || config.getJdbcUrl() == null || config.getJdbcUrl().isBlank())
                ? null : config.getJdbcUrl();
        try (Connection conn = openConnection(jdbcUrl);
             Statement stmt = conn.createStatement()) {
            if (traceId != null && !traceId.isBlank()) {
                runningStatements.put(traceId, stmt);
            }
            try {
                stmt.setQueryTimeout(DEFAULT_QUERY_TIMEOUT_SEC);
            } catch (Exception ignored) {
                // DuckDB JDBC driver may ignore or throw SQLFeatureNotSupportedException
            }
            try (ResultSet rs = stmt.executeQuery(sql)) {
                return extractRows(rs);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("DuckDB query failed: " + e.getMessage(), e);
        } finally {
            if (traceId != null && !traceId.isBlank()) {
                runningStatements.remove(traceId);
            }
        }
    }

    /**
     * M6.3 慢查询中止：根据 traceId 查找运行中的 DuckDB Statement 并调用 stmt.cancel() 释放执行资源。
     */
    public boolean cancelQuery(String traceId) {
        if (traceId == null || traceId.isBlank()) return false;
        Statement stmt = runningStatements.remove(traceId);
        if (stmt == null) return false;
        try {
            stmt.cancel();
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public int activeQueryCount() {
        return runningStatements.size();
    }

    @Override
    public int executeUpdate(DatasourceConfig config, String sql) {
        String jdbcUrl = (config == null || config.getJdbcUrl() == null || config.getJdbcUrl().isBlank())
                ? null : config.getJdbcUrl();
        try (Connection conn = openConnection(jdbcUrl);
             Statement stmt = conn.createStatement()) {
            return stmt.executeUpdate(sql);
        } catch (SQLException e) {
            throw new IllegalStateException("DuckDB update failed: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean testConnection(DatasourceConfig config) {
        List<Map<String, Object>> res = executeQuery(config, "SELECT 1 AS ok");
        return !res.isEmpty();
    }

    /** 快捷方法：查询默认内置 DuckDB 数仓 */
    public List<Map<String, Object>> executeQuery(String sql) {
        return executeQuery((DatasourceConfig) null, null, sql);
    }

    /** 快捷方法：更新默认内置 DuckDB 数仓 */
    public int executeUpdate(String sql) {
        return executeUpdate(null, sql);
    }

    /**
     * 真·零堆内存堆积流式导出：直接通过 JDBC ResultSet 游标逐行写入 OutputStream（支持百万/千万级安全导出）。
     */
    public long streamQueryToOutput(String sql, boolean isCsv, OutputStream rawOut) {
        long rowCount = 0;
        try (Connection conn = openConnection(null);
             Statement stmt = conn.createStatement()) {
            try {
                stmt.setFetchSize(2000);
            } catch (Exception ignored) {
            }
            try (ResultSet rs = stmt.executeQuery(sql)) {
                ResultSetMetaData meta = rs.getMetaData();
                int colCount = meta.getColumnCount();
                List<String> headers = new ArrayList<>(colCount);
                for (int i = 1; i <= colCount; i++) {
                    headers.add(meta.getColumnLabel(i));
                }

                BufferedOutputStream out = new BufferedOutputStream(rawOut, 65536);
                if (isCsv) {
                    // UTF-8 BOM for Excel compatibility
                    out.write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
                    out.write((String.join(",", headers) + "\n").getBytes(StandardCharsets.UTF_8));
                }

                while (rs.next()) {
                    if (isCsv) {
                        StringBuilder line = new StringBuilder();
                        for (int i = 1; i <= colCount; i++) {
                            if (i > 1) line.append(',');
                            Object val = rs.getObject(i);
                            if (val != null) {
                                String s = String.valueOf(val);
                                if (s.contains(",") || s.contains("\"") || s.contains("\n")) {
                                    line.append('"').append(s.replace("\"", "\"\"")).append('"');
                                } else {
                                    line.append(s);
                                }
                            }
                        }
                        line.append('\n');
                        out.write(line.toString().getBytes(StandardCharsets.UTF_8));
                    } else {
                        Map<String, Object> row = new LinkedHashMap<>(colCount);
                        for (int i = 1; i <= colCount; i++) {
                            row.put(headers.get(i - 1), rs.getObject(i));
                        }
                        out.write((objectMapper.writeValueAsString(row) + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                    rowCount++;
                    if (rowCount % 5000 == 0) {
                        out.flush();
                    }
                }
                out.flush();
                return rowCount;
            }
        } catch (Exception e) {
            throw new IllegalStateException("DuckDB streaming export failed: " + e.getMessage(), e);
        }
    }

    /** 示例：通过 DuckDB ATTACH 扩展从外部 PostgreSQL 直接拉取全量/增量数据写入本地 ODS 层 */
    public void syncFromPostgresViaAttach(String pgConnString, String sourceTable, String targetOdsTable) {
        String attachSql = String.format(
                "ATTACH '%s' AS ext_pg (TYPE postgres, READ_ONLY); " +
                "CREATE OR REPLACE TABLE %s AS SELECT * FROM ext_pg.%s; " +
                "DETACH ext_pg;",
                pgConnString, targetOdsTable, sourceTable);
        executeUpdate(attachSql);
    }

    private Connection openConnection(String jdbcUrl) throws SQLException {
        return duckDbConfig.isDefaultJdbcUrl(jdbcUrl) ? duckDbConfig.openConnection() : DriverManager.getConnection(jdbcUrl);
    }

    private List<Map<String, Object>> extractRows(ResultSet rs) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        ResultSetMetaData meta = rs.getMetaData();
        int colCount = meta.getColumnCount();
        while (rs.next()) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= colCount; i++) {
                row.put(meta.getColumnLabel(i), rs.getObject(i));
            }
            rows.add(row);
        }
        return rows;
    }
}
