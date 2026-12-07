package com.minidmp.engine;

import com.minidmp.datasource.model.DatasourceConfig;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 外部 JDBC 数据源轻量级 HikariCP 连接池缓存管理器：
 * 避免高频调试与同步时反复 DriverManager.getConnection() 建连，支持按 URL 失效回收与停机优雅关闭。
 */
@Component
public class JdbcConnectionPoolManager {

    private static final Logger log = LoggerFactory.getLogger(JdbcConnectionPoolManager.class);
    private static final int MAX_POOLS = 64;

    private final Map<String, HikariDataSource> pools = new ConcurrentHashMap<>();
    private final Map<String, String> keyToUrl = new ConcurrentHashMap<>();

    public Connection getConnection(DatasourceConfig config, String normalizedUrl) throws SQLException {
        String key = buildPoolKey(normalizedUrl, config.getUsername(), config.getPassword(), config.getDriverClassName());
        HikariDataSource ds = pools.computeIfAbsent(key, k -> createPool(k, normalizedUrl, config));
        if (ds.isClosed()) {
            pools.remove(key, ds);
            ds = pools.computeIfAbsent(key, k -> createPool(k, normalizedUrl, config));
        }
        return ds.getConnection();
    }

    public int activePoolCount() {
        return pools.size();
    }

    public void evictByUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) return;
        String target = rawUrl.trim();
        for (Map.Entry<String, String> e : keyToUrl.entrySet()) {
            if (target.equals(e.getValue())) {
                HikariDataSource ds = pools.remove(e.getKey());
                keyToUrl.remove(e.getKey());
                closeQuietly(ds);
            }
        }
    }

    @PreDestroy
    public void closeAll() {
        for (HikariDataSource ds : pools.values()) {
            closeQuietly(ds);
        }
        pools.clear();
        keyToUrl.clear();
    }

    private HikariDataSource createPool(String key, String url, DatasourceConfig config) {
        if (pools.size() >= MAX_POOLS) {
            String firstKey = pools.keySet().iterator().next();
            closeQuietly(pools.remove(firstKey));
            keyToUrl.remove(firstKey);
        }
        HikariConfig hc = new HikariConfig();
        hc.setJdbcUrl(url);
        if (config.getUsername() != null && !config.getUsername().isBlank()) {
            hc.setUsername(config.getUsername());
            hc.setPassword(config.getPassword() == null ? "" : config.getPassword());
        }
        if (config.getDriverClassName() != null && !config.getDriverClassName().isBlank()) {
            hc.setDriverClassName(config.getDriverClassName());
        }
        hc.setMaximumPoolSize(5);
        hc.setMinimumIdle(1);
        hc.setIdleTimeout(120_000L);
        hc.setConnectionTimeout(5_000L);
        hc.setMaxLifetime(600_000L);
        hc.setPoolName("dmp-ext-" + key.substring(0, 8));
        keyToUrl.put(key, url);
        return new HikariDataSource(hc);
    }

    private String buildPoolKey(String url, String user, String pwd, String driver) {
        String raw = url + "|" + (user == null ? "" : user) + "|" + (pwd == null ? "" : pwd) + "|" + (driver == null ? "" : driver);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            return String.valueOf(raw.hashCode());
        }
    }

    private void closeQuietly(HikariDataSource ds) {
        if (ds != null && !ds.isClosed()) {
            try {
                ds.close();
            } catch (Exception e) {
                log.debug("Close HikariDataSource error: {}", e.getMessage());
            }
        }
    }
}
