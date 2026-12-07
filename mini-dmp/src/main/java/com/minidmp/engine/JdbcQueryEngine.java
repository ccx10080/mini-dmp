package com.minidmp.engine;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.datasource.model.DatasourceConfig;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 通用外部 JDBC & OLAP 数仓适配器：
 * 支持 PostgreSQL / MySQL / Oracle / H2 / Apache Doris / StarRocks / ClickHouse / Hive / Trino / Greenplum / TiDB。
 * 其中 Doris/StarRocks 原生复用 MySQL 协议驱动；ClickHouse 无 JDBC 驱动时自动降级为原生 HTTP 接口查询与探活。
 */
@Component
public class JdbcQueryEngine implements QueryEngineAdapter {

    private static final Set<String> SUPPORTED = Set.of(
            "postgres", "postgresql", "mysql", "mariadb", "oracle", "h2",
            "doris", "starrocks", "clickhouse", "hive", "trino", "presto", "greenplum", "tidb"
    );

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final JdbcConnectionPoolManager poolManager;

    public JdbcQueryEngine(JdbcConnectionPoolManager poolManager) {
        this.poolManager = poolManager;
    }

    @Override
    public boolean supports(String engineType) {
        return engineType != null && SUPPORTED.contains(engineType.toLowerCase(Locale.ROOT));
    }

    @Override
    public List<Map<String, Object>> executeQuery(DatasourceConfig config, String sql) {
        String normalizedUrl = normalizeJdbcUrl(config.getJdbcUrl());
        if (isClickHouseHttpFallback(normalizedUrl)) {
            return executeClickHouseHttpQuery(normalizedUrl, config.getUsername(), config.getPassword(), sql);
        }
        try (Connection conn = openConnection(config, normalizedUrl);
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(30);
            try (ResultSet rs = stmt.executeQuery(sql)) {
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
        } catch (SQLException e) {
            throw new IllegalStateException("JDBC query failed: " + e.getMessage(), e);
        }
    }

    @Override
    public int executeUpdate(DatasourceConfig config, String sql) {
        String normalizedUrl = normalizeJdbcUrl(config.getJdbcUrl());
        try (Connection conn = openConnection(config, normalizedUrl);
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(30);
            return stmt.executeUpdate(sql);
        } catch (SQLException e) {
            throw new IllegalStateException("JDBC update failed: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean testConnection(DatasourceConfig config) {
        String normalizedUrl = normalizeJdbcUrl(config.getJdbcUrl());
        if (isClickHouseHttpFallback(normalizedUrl)) {
            return testClickHouseHttp(normalizedUrl, config.getUsername(), config.getPassword());
        }
        String lower = normalizedUrl.toLowerCase(Locale.ROOT);
        String probeSql = lower.contains(":oracle:") ? "SELECT 1 FROM DUAL" : "SELECT 1";
        List<Map<String, Object>> res = executeQuery(config, probeSql);
        return !res.isEmpty();
    }

    private String normalizeJdbcUrl(String rawUrl) {
        if (rawUrl == null) return "";
        String url = rawUrl.trim();
        // Doris / StarRocks / TiDB 均兼容 MySQL 协议，允许简化前缀自动映射为 jdbc:mysql://
        if (url.toLowerCase(Locale.ROOT).startsWith("doris://")) {
            return "jdbc:mysql://" + url.substring("doris://".length());
        }
        if (url.toLowerCase(Locale.ROOT).startsWith("starrocks://")) {
            return "jdbc:mysql://" + url.substring("starrocks://".length());
        }
        if (url.toLowerCase(Locale.ROOT).startsWith("tidb://")) {
            return "jdbc:mysql://" + url.substring("tidb://".length());
        }
        return url;
    }

    private boolean isClickHouseHttpFallback(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("jdbc:clickhouse:") && !lower.startsWith("clickhouse://")) {
            return false;
        }
        try {
            DriverManager.getDriver(url);
            return false; // JDBC driver is installed, use standard JDBC
        } catch (SQLException ignored) {
            return true; // No ClickHouse JDBC jar on classpath -> use native ClickHouse HTTP API
        }
    }

    private String toClickHouseHttpBase(String url) {
        String stripped = url
                .replaceFirst("(?i)^jdbc:clickhouse:https?://", "")
                .replaceFirst("(?i)^jdbc:clickhouse://", "")
                .replaceFirst("(?i)^clickhouse://", "");
        return "http://" + stripped;
    }

    private boolean testClickHouseHttp(String url, String username, String password) {
        try {
            URI base = URI.create(toClickHouseHttpBase(url));
            String pingUrl = "http://" + base.getHost() + ":" + (base.getPort() > 0 ? base.getPort() : 8123) + "/ping";
            HttpRequest.Builder b = HttpRequest.newBuilder().uri(URI.create(pingUrl)).timeout(Duration.ofSeconds(4)).GET();
            applyBasicAuth(b, username, password);
            HttpResponse<String> resp = httpClient.send(b.build(), HttpResponse.BodyHandlers.ofString());
            return resp.statusCode() == 200 && resp.body().toLowerCase(Locale.ROOT).contains("ok");
        } catch (Exception e) {
            throw new IllegalStateException("ClickHouse HTTP 探活失败: " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> executeClickHouseHttpQuery(String url, String username, String password, String sql) {
        try {
            URI base = URI.create(toClickHouseHttpBase(url));
            String db = (base.getPath() != null && base.getPath().length() > 1) ? base.getPath().substring(1) : "default";
            String cleanSql = sql.trim().replaceAll(";+$", "");
            String queryWithFmt = cleanSql + " FORMAT JSON";
            String endpoint = "http://" + base.getHost() + ":" + (base.getPort() > 0 ? base.getPort() : 8123)
                    + "/?database=" + URLEncoder.encode(db, StandardCharsets.UTF_8);

            HttpRequest.Builder b = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(15))
                    .POST(HttpRequest.BodyPublishers.ofString(queryWithFmt, StandardCharsets.UTF_8));
            applyBasicAuth(b, username, password);
            HttpResponse<String> resp = httpClient.send(b.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                throw new IllegalStateException("ClickHouse HTTP 错误 (" + resp.statusCode() + "): " + resp.body());
            }
            Map<String, Object> parsed = objectMapper.readValue(resp.body(), new TypeReference<>() {});
            Object data = parsed.get("data");
            return data instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
        } catch (Exception e) {
            throw new IllegalStateException("ClickHouse HTTP 查询失败: " + e.getMessage(), e);
        }
    }

    private void applyBasicAuth(HttpRequest.Builder builder, String username, String password) {
        if (username != null && !username.isBlank()) {
            String token = Base64.getEncoder().encodeToString(
                    (username + ":" + (password == null ? "" : password)).getBytes(StandardCharsets.UTF_8));
            builder.header("Authorization", "Basic " + token);
        }
    }

    private Connection openConnection(DatasourceConfig config, String url) throws SQLException {
        if (poolManager != null) {
            try {
                return poolManager.getConnection(config, url);
            } catch (Exception ignored) {
                // 回退至 DriverManager 直连（兼容动态 DriverShim 等特殊驱动）
            }
        }
        if (config.getDriverClassName() != null && !config.getDriverClassName().isBlank()) {
            try {
                Class.forName(config.getDriverClassName());
            } catch (ClassNotFoundException e) {
                throw new SQLException("JDBC driver not found: " + config.getDriverClassName(), e);
            }
        }
        if (config.getUsername() == null || config.getUsername().isBlank()) {
            return DriverManager.getConnection(url);
        }
        return DriverManager.getConnection(
                url,
                config.getUsername(),
                config.getPassword() == null ? "" : config.getPassword());
    }
}
