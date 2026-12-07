package com.minidmp.config;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.duckdb.DuckDBConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

@Configuration
public class DuckDbConfig {

    private static final Logger log = LoggerFactory.getLogger(DuckDbConfig.class);

    @Value("${mini-dmp.duckdb.db-path:./data/dmp_dw.duckdb}")
    private String dbPath;

    @Value("${mini-dmp.duckdb.init-sample-sql:./scripts/init-sample-dw.sql}")
    private String initSampleSql;

    @Value("${mini-dmp.duckdb.auto-init-sample:true}")
    private boolean autoInitSample;

    private volatile DuckDBConnection rootConnection;

    public String getDefaultJdbcUrl() {
        return "jdbc:duckdb:" + dbPath;
    }

    public boolean isDefaultJdbcUrl(String jdbcUrl) {
        return jdbcUrl == null || jdbcUrl.isBlank() || getDefaultJdbcUrl().equals(jdbcUrl.trim());
    }

    /**
     * 复用底层 DuckDB 数据库实例，通过 duplicate() 轻量派生线程安全连接句柄，
     * 避免每次查询重复 DriverManager.getConnection() 带来的文件初始化与建连抖动。
     */
    public Connection openConnection() throws SQLException {
        DuckDBConnection root = ensureRootConnection();
        return root.duplicate();
    }

    private synchronized DuckDBConnection ensureRootConnection() throws SQLException {
        if (rootConnection == null || rootConnection.isClosed()) {
            Connection conn = DriverManager.getConnection(getDefaultJdbcUrl());
            if (conn instanceof DuckDBConnection duckConn) {
                rootConnection = duckConn;
            } else {
                throw new SQLException("Expected DuckDBConnection for " + getDefaultJdbcUrl());
            }
        }
        return rootConnection;
    }

    @PostConstruct
    public void initLocalWarehouse() {
        try {
            if (!":memory:".equals(dbPath)) {
                Path parent = Path.of(dbPath).toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
            }
            ensureRootConnection();
            if (autoInitSample && Files.exists(Path.of(initSampleSql))) {
                String sql = Files.readString(Path.of(initSampleSql));
                try (Connection conn = openConnection(); Statement stmt = conn.createStatement()) {
                    stmt.execute(sql);
                    log.info("Initialized local DuckDB sample warehouse at {}", dbPath);
                }
            }
        } catch (IOException | SQLException e) {
            log.warn("Skipped DuckDB sample initialization: {}", e.getMessage());
        }
    }

    @PreDestroy
    public synchronized void closeRootConnection() {
        if (rootConnection != null) {
            try {
                if (!rootConnection.isClosed()) {
                    rootConnection.close();
                }
            } catch (SQLException e) {
                log.warn("Failed to close DuckDB root connection cleanly: {}", e.getMessage());
            } finally {
                rootConnection = null;
            }
        }
    }
}
