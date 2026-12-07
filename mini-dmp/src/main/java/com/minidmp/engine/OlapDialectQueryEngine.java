package com.minidmp.engine;

import com.minidmp.datasource.model.DatasourceConfig;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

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
import java.util.Set;

/**
 * 外部高性能 OLAP 专用适配器：支持 StarRocks、Apache Doris（MySQL 协议）及 ClickHouse JDBC。
 */
@Component
@Order(1)
public class OlapDialectQueryEngine implements QueryEngineAdapter {

    private static final Set<String> OLAP_ENGINES = Set.of("starrocks", "doris", "clickhouse");

    @Override
    public boolean supports(String engineType) {
        return engineType != null && OLAP_ENGINES.contains(engineType.toLowerCase());
    }

    @Override
    public List<Map<String, Object>> executeQuery(DatasourceConfig config, String sql) {
        try (Connection conn = openOlapConnection(config);
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(60);
            try (ResultSet rs = stmt.executeQuery(sql)) {
                List<Map<String, Object>> rows = new ArrayList<>();
                ResultSetMetaData meta = rs.getMetaData();
                int cols = meta.getColumnCount();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= cols; i++) {
                        row.put(meta.getColumnLabel(i), rs.getObject(i));
                    }
                    rows.add(row);
                }
                return rows;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("OLAP query failed: " + e.getMessage(), e);
        }
    }

    @Override
    public int executeUpdate(DatasourceConfig config, String sql) {
        try (Connection conn = openOlapConnection(config);
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(120);
            return stmt.executeUpdate(sql);
        } catch (SQLException e) {
            throw new IllegalStateException("OLAP update failed: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean testConnection(DatasourceConfig config) {
        return !executeQuery(config, "SELECT 1 AS olap_ok").isEmpty();
    }

    private Connection openOlapConnection(DatasourceConfig config) throws SQLException {
        if (config.getDriverClassName() != null && !config.getDriverClassName().isBlank()) {
            try {
                Class.forName(config.getDriverClassName());
            } catch (ClassNotFoundException e) {
                throw new SQLException("OLAP JDBC driver not found: " + config.getDriverClassName(), e);
            }
        }
        return DriverManager.getConnection(
                config.getJdbcUrl(),
                config.getUsername() == null ? "" : config.getUsername(),
                config.getPassword() == null ? "" : config.getPassword());
    }
}
