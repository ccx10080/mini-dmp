package com.minidmp.engine;

import com.minidmp.datasource.model.DatasourceConfig;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 外部 JDBC 数据源轻量级 HikariCP 连接池缓存管理器：
 * 避免高频调试与同步时反复 DriverManager.getConnection() 建连，支持按 URL/池名失效回收、运行时指标观测与停机优雅关闭。
 */
@Component
public class JdbcConnectionPoolManager {

    private static final Logger log = LoggerFactory.getLogger(JdbcConnectionPoolManager.class);
    private static final int MAX_POOLS = 64;
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private final Map<String, HikariDataSource> pools = new ConcurrentHashMap<>();
    private final Map<String, String> keyToUrl = new ConcurrentHashMap<>();
    private final Map<String, String> keyToUser = new ConcurrentHashMap<>();
    private final Map<String, Instant> keyToCreatedAt = new ConcurrentHashMap<>();

    public Connection getConnection(DatasourceConfig config, String normalizedUrl) throws SQLException {
        String key = buildPoolKey(normalizedUrl, config.getUsername(), config.getPassword(), config.getDriverClassName());
        HikariDataSource ds = pools.computeIfAbsent(key, k -> createPool(k, normalizedUrl, config));
        if (ds.isClosed()) {
            removeEntry(key, ds);
            ds = pools.computeIfAbsent(key, k -> createPool(k, normalizedUrl, config));
        }
        return ds.getConnection();
    }

    public int activePoolCount() {
        return pools.size();
    }

    public Map<String, Object> getPoolStats() {
        List<Map<String, Object>> items = new ArrayList<>();
        int totalActive = 0;
        int totalIdle = 0;
        int totalConnections = 0;
        int totalAwaiting = 0;

        for (Map.Entry<String, HikariDataSource> entry : pools.entrySet()) {
            String key = entry.getKey();
            HikariDataSource ds = entry.getValue();
            if (ds == null) continue;
            HikariPoolMXBean mx = ds.getHikariPoolMXBean();
            int active = mx != null ? mx.getActiveConnections() : 0;
            int idle = mx != null ? mx.getIdleConnections() : 0;
            int total = mx != null ? mx.getTotalConnections() : 0;
            int awaiting = mx != null ? mx.getThreadsAwaitingConnection() : 0;

            totalActive += active;
            totalIdle += idle;
            totalConnections += total;
            totalAwaiting += awaiting;

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("poolName", ds.getPoolName());
            row.put("jdbcUrl", keyToUrl.getOrDefault(key, ds.getJdbcUrl()));
            row.put("username", keyToUser.getOrDefault(key, ""));
            row.put("activeConnections", active);
            row.put("idleConnections", idle);
            row.put("totalConnections", total);
            row.put("threadsAwaiting", awaiting);
            row.put("maxPoolSize", ds.getMaximumPoolSize());
            Instant created = keyToCreatedAt.get(key);
            row.put("createdAt", created != null ? TS_FMT.format(created) : "-");
            row.put("closed", ds.isClosed());
            items.add(row);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("maxPools", MAX_POOLS);
        out.put("poolCount", items.size());
        out.put("totalActive", totalActive);
        out.put("totalIdle", totalIdle);
        out.put("totalConnections", totalConnections);
        out.put("totalAwaiting", totalAwaiting);
        out.put("items", items);
        return out;
    }

    public int evictByUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) return 0;
        String normalized = normalizePrefix(rawUrl.trim());
        String baseTarget = stripQuery(normalized);
        int evicted = 0;
        for (Map.Entry<String, String> e : new ArrayList<>(keyToUrl.entrySet())) {
            String cached = e.getValue();
            if (cached == null) continue;
            if (normalized.equals(cached) || baseTarget.equals(stripQuery(cached))) {
                HikariDataSource ds = pools.remove(e.getKey());
                keyToUrl.remove(e.getKey());
                keyToUser.remove(e.getKey());
                keyToCreatedAt.remove(e.getKey());
                if (ds != null) {
                    closeQuietly(ds);
                    evicted++;
                }
            }
        }
        return evicted;
    }

    public int evictByPoolName(String poolName) {
        if (poolName == null || poolName.isBlank()) return 0;
        int evicted = 0;
        for (Map.Entry<String, HikariDataSource> e : new ArrayList<>(pools.entrySet())) {
            HikariDataSource ds = e.getValue();
            if (ds != null && poolName.equals(ds.getPoolName())) {
                if (removeEntry(e.getKey(), ds)) {
                    evicted++;
                }
            }
        }
        return evicted;
    }

    public int evictAll() {
        int count = pools.size();
        closeAll();
        return count;
    }

    @PreDestroy
    public void closeAll() {
        for (HikariDataSource ds : pools.values()) {
            closeQuietly(ds);
        }
        pools.clear();
        keyToUrl.clear();
        keyToUser.clear();
        keyToCreatedAt.clear();
    }

    private boolean removeEntry(String key, HikariDataSource ds) {
        boolean removed = pools.remove(key, ds);
        keyToUrl.remove(key);
        keyToUser.remove(key);
        keyToCreatedAt.remove(key);
        closeQuietly(ds);
        return removed;
    }

    private HikariDataSource createPool(String key, String url, DatasourceConfig config) {
        if (pools.size() >= MAX_POOLS) {
            String firstKey = pools.keySet().iterator().next();
            HikariDataSource old = pools.remove(firstKey);
            keyToUrl.remove(firstKey);
            keyToUser.remove(firstKey);
            keyToCreatedAt.remove(firstKey);
            closeQuietly(old);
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
        keyToUser.put(key, config.getUsername() == null ? "" : config.getUsername());
        keyToCreatedAt.put(key, Instant.now());
        return new HikariDataSource(hc);
    }

    private String normalizePrefix(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("doris://")) return "jdbc:mysql://" + url.substring("doris://".length());
        if (lower.startsWith("starrocks://")) return "jdbc:mysql://" + url.substring("starrocks://".length());
        if (lower.startsWith("tidb://")) return "jdbc:mysql://" + url.substring("tidb://".length());
        return url;
    }

    private String stripQuery(String url) {
        int q = url.indexOf('?');
        return q >= 0 ? url.substring(0, q) : url;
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
