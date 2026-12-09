package com.minidmp.datasource;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.datasource.model.DatasourceConfig;
import com.minidmp.datasource.model.DatasourceRequest;
import com.minidmp.engine.JdbcConnectionPoolManager;
import com.minidmp.engine.QueryEngineRouter;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class DatasourceService {

    private static final String DEFAULT_DUCKDB_CODE = "ds_local_duckdb";
    private static final String PASSWORD_MASK = "******";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper jsonMapper;
    private final CryptoService crypto;
    private final QueryEngineRouter router;
    private final JdbcConnectionPoolManager poolManager;

    public DatasourceService(JdbcTemplate jdbcTemplate,
                             ObjectMapper jsonMapper,
                             CryptoService crypto,
                             QueryEngineRouter router) {
        this(jdbcTemplate, jsonMapper, crypto, router, null);
    }

    @Autowired
    public DatasourceService(JdbcTemplate jdbcTemplate,
                             ObjectMapper jsonMapper,
                             CryptoService crypto,
                             QueryEngineRouter router,
                             JdbcConnectionPoolManager poolManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.jsonMapper = jsonMapper;
        this.crypto = crypto;
        this.router = router;
        this.poolManager = poolManager;
    }

    @PostConstruct
    public void initSchemaExtensions() {
        try {
            jdbcTemplate.execute("ALTER TABLE dmp_datasource ADD COLUMN IF NOT EXISTS access_mode VARCHAR(16) NOT NULL DEFAULT 'READ_WRITE'");
            jdbcTemplate.execute("ALTER TABLE dmp_datasource ADD COLUMN IF NOT EXISTS last_health_status VARCHAR(16)");
            jdbcTemplate.execute("ALTER TABLE dmp_datasource ADD COLUMN IF NOT EXISTS last_latency_ms BIGINT");
            jdbcTemplate.execute("ALTER TABLE dmp_datasource ADD COLUMN IF NOT EXISTS last_checked_at TIMESTAMP");
            jdbcTemplate.execute("ALTER TABLE dmp_datasource ADD COLUMN IF NOT EXISTS consecutive_failures INT NOT NULL DEFAULT 0");
        } catch (Exception ignored) {
        }
    }

    public List<Map<String, Object>> findAll() {
        String sql = "SELECT id, code, name, engine_type, connection_cfg, env, status, owner, access_mode, " +
                "last_health_status, last_latency_ms, last_checked_at, consecutive_failures, created_at, updated_at " +
                "FROM dmp_datasource ORDER BY id ASC";
        return jdbcTemplate.queryForList(sql).stream().map(this::maskRow).toList();
    }

    public Map<String, Object> findByCode(String code) {
        String sql = "SELECT id, code, name, engine_type, connection_cfg, env, status, owner, access_mode, " +
                "last_health_status, last_latency_ms, last_checked_at, consecutive_failures, created_at, updated_at " +
                "FROM dmp_datasource WHERE code = ?";
        return maskRow(jdbcTemplate.queryForMap(sql, code));
    }

    public Map<String, Object> register(DatasourceRequest req) {
        DatasourceConfig cfg = extractConfig(req);
        String storedJson = encodeEncrypted(cfg);
        String accessMode = normalizeAccessMode(req.getAccessMode());
        jdbcTemplate.update(
                "INSERT INTO dmp_datasource (code, name, engine_type, connection_cfg, env, status, owner, access_mode) VALUES (?, ?, ?, ?, ?, 'active', ?, ?)",
                req.getCode(), req.getName(), req.getEngineType().toLowerCase(), storedJson, req.getEnv(), req.getOwner(), accessMode);
        return findByCode(req.getCode());
    }

    public Map<String, Object> modify(String code, DatasourceRequest req) {
        DatasourceConfig prevCfg = loadDecryptedConfig(code);
        DatasourceConfig updatedCfg = extractConfig(req);
        if (updatedCfg.getPassword() == null || updatedCfg.getPassword().isBlank() || PASSWORD_MASK.equals(updatedCfg.getPassword())) {
            updatedCfg.setPassword(prevCfg.getPassword());
        }
        String storedJson = encodeEncrypted(updatedCfg);
        String accessMode = normalizeAccessMode(req.getAccessMode());
        int count = jdbcTemplate.update(
                "UPDATE dmp_datasource SET name = ?, engine_type = ?, connection_cfg = ?, env = ?, owner = ?, access_mode = ?, updated_at = CURRENT_TIMESTAMP WHERE code = ?",
                req.getName(), req.getEngineType().toLowerCase(), storedJson, req.getEnv(), req.getOwner(), accessMode, code);
        if (count == 0) {
            throw new IllegalArgumentException("Datasource not found: " + code);
        }
        // 配置/凭证变更后立即驱逐旧连接池缓存，防止继续复用旧密码或旧参数连接
        if (poolManager != null) {
            poolManager.evictByUrl(prevCfg.getJdbcUrl());
            poolManager.evictByUrl(updatedCfg.getJdbcUrl());
        }
        return findByCode(code);
    }

    public Map<String, Object> updateStatus(String code, String status) {
        if (DEFAULT_DUCKDB_CODE.equals(code) && "disabled".equalsIgnoreCase(status)) {
            throw new IllegalArgumentException("内置本地 DuckDB 数仓不可停用");
        }
        String normalized = "disabled".equalsIgnoreCase(status) ? "disabled" : "active";
        int count = jdbcTemplate.update(
                "UPDATE dmp_datasource SET status = ?, updated_at = CURRENT_TIMESTAMP WHERE code = ?",
                normalized, code);
        if (count == 0) {
            throw new IllegalArgumentException("Datasource not found: " + code);
        }
        if ("disabled".equals(normalized)) {
            evictPoolByCode(code);
        }
        return findByCode(code);
    }

    public int evictPoolByCode(String code) {
        if (poolManager == null) return 0;
        try {
            DatasourceConfig cfg = loadDecryptedConfig(code);
            return poolManager.evictByUrl(cfg.getJdbcUrl());
        } catch (Exception e) {
            return 0;
        }
    }

    public void remove(String code) {
        if (DEFAULT_DUCKDB_CODE.equals(code)) {
            throw new IllegalArgumentException("Built-in local DuckDB datasource cannot be deleted");
        }
        List<Map<String, Object>> refs = findReferences(code);
        if (!refs.isEmpty()) {
            String summary = refs.stream()
                    .limit(5)
                    .map(r -> r.get("module") + ":" + r.get("refCode"))
                    .collect(Collectors.joining(", "));
            throw new IllegalStateException("数据源 [" + code + "] 仍被 " + refs.size() + " 个任务引用（" + summary + "），请先解绑后再删除");
        }
        evictPoolByCode(code);
        int count = jdbcTemplate.update("DELETE FROM dmp_datasource WHERE code = ?", code);
        if (count == 0) {
            throw new IllegalArgumentException("Datasource not found: " + code);
        }
    }

    public String loadAccessMode(String code) {
        try {
            String mode = jdbcTemplate.queryForObject("SELECT access_mode FROM dmp_datasource WHERE code = ?", String.class, code);
            return normalizeAccessMode(mode);
        } catch (Exception e) {
            return "READ_WRITE";
        }
    }

    public void assertWritable(String code) {
        if ("READ_ONLY".equalsIgnoreCase(loadAccessMode(code))) {
            throw new IllegalStateException("数据源 [" + code + "] 已标记为只读源库（READ_ONLY），禁止执行写入操作");
        }
    }

    public List<Map<String, Object>> findReferences(String code) {
        List<Map<String, Object>> refs = new ArrayList<>();
        collectRefs(refs, "数据同步",
                "SELECT task_code AS ref_code, task_name AS ref_name, CASE WHEN source_ds_code = ? THEN '源库' ELSE '目标库' END AS role_desc " +
                "FROM dmp_sync_task WHERE source_ds_code = ? OR target_ds_code = ?",
                code, code, code);
        collectRefs(refs, "实时CDC",
                "SELECT stream_code AS ref_code, stream_name AS ref_name, '源库' AS role_desc FROM dmp_cdc_stream WHERE source_ds_code = ?",
                code);
        collectRefs(refs, "Kafka实时流",
                "SELECT job_code AS ref_code, job_name AS ref_name, 'Kafka源' AS role_desc FROM dmp_kafka_stream_job WHERE kafka_ds_code = ?",
                code);
        collectRefs(refs, "ODS对账",
                "SELECT rule_code AS ref_code, rule_name AS ref_name, CASE WHEN source_ds_code = ? THEN '生产源库' ELSE '目标库' END AS role_desc " +
                "FROM dmp_reconcile_rule WHERE source_ds_code = ? OR target_ds_code = ?",
                code, code, code);
        return refs;
    }

    private void collectRefs(List<Map<String, Object>> sink, String module, String sql, Object... args) {
        try {
            for (Map<String, Object> row : jdbcTemplate.queryForList(sql, args)) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("module", module);
                item.put("refCode", row.get("ref_code"));
                item.put("refName", row.get("ref_name"));
                item.put("role", row.get("role_desc"));
                sink.add(item);
            }
        } catch (Exception ignored) {
            // 对应子模块表尚未初始化时安全忽略
        }
    }

    private String normalizeAccessMode(String mode) {
        return "READ_ONLY".equalsIgnoreCase(mode) ? "READ_ONLY" : "READ_WRITE";
    }

    public Map<String, Object> probe(DatasourceRequest req) {
        return probeInternal(req.getEngineType(), extractConfig(req));
    }

    public Map<String, Object> probeByCode(String code) {
        String engine = loadEngineType(code);
        return probeInternal(engine, loadDecryptedConfig(code));
    }

    public List<Map<String, Object>> queryByCode(String code, String sql) {
        String engine = loadEngineType(code);
        return router.executeQuery(engine, loadDecryptedConfig(code), sql);
    }

    public String loadEngineType(String code) {
        return jdbcTemplate.queryForObject("SELECT engine_type FROM dmp_datasource WHERE code = ?", String.class, code);
    }

    public DatasourceConfig loadDecryptedConfig(String code) {
        String json = jdbcTemplate.queryForObject("SELECT connection_cfg FROM dmp_datasource WHERE code = ?", String.class, code);
        DatasourceConfig cfg = decodeConfig(json);
        cfg.setPassword(crypto.decrypt(cfg.getPassword()));
        return cfg;
    }

    private Map<String, Object> probeInternal(String engineType, DatasourceConfig cfg) {
        long t0 = System.currentTimeMillis();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("engineType", engineType);
        try {
            boolean reachable = router.testConnection(engineType, cfg);
            out.put("success", reachable);
            out.put("latencyMs", System.currentTimeMillis() - t0);
            out.put("message", reachable ? "OK" : "Empty probe result");
        } catch (Exception ex) {
            out.put("success", false);
            out.put("latencyMs", System.currentTimeMillis() - t0);
            out.put("message", ex.getMessage());
        }
        return out;
    }

    private Map<String, Object> maskRow(Map<String, Object> row) {
        Map<String, Object> result = new LinkedHashMap<>(row);
        DatasourceConfig cfg = decodeConfig(String.valueOf(row.get("connection_cfg")));
        if (cfg.getPassword() != null && !cfg.getPassword().isBlank()) {
            cfg.setPassword(PASSWORD_MASK);
        }
        result.put("connection_cfg", cfg);
        return result;
    }

    private DatasourceConfig extractConfig(DatasourceRequest req) {
        DatasourceConfig cfg = new DatasourceConfig();
        cfg.setJdbcUrl(req.getJdbcUrl());
        cfg.setUsername(req.getUsername());
        cfg.setPassword(req.getPassword());
        cfg.setDriverClassName(req.getDriverClassName());
        return cfg;
    }

    private String encodeEncrypted(DatasourceConfig cfg) {
        DatasourceConfig safe = new DatasourceConfig();
        safe.setJdbcUrl(cfg.getJdbcUrl());
        safe.setUsername(cfg.getUsername());
        safe.setDriverClassName(cfg.getDriverClassName());
        safe.setPassword(crypto.encrypt(cfg.getPassword()));
        try {
            return jsonMapper.writeValueAsString(safe);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize datasource config", e);
        }
    }

    private DatasourceConfig decodeConfig(String json) {
        try {
            return jsonMapper.readValue(json, DatasourceConfig.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to parse datasource config", e);
        }
    }
}
