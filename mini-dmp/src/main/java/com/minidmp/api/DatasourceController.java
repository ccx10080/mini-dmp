package com.minidmp.api;

import com.minidmp.datasource.DatasourceHealthMonitorService;
import com.minidmp.datasource.DatasourceService;
import com.minidmp.datasource.DynamicJdbcDriverManager;
import com.minidmp.datasource.model.DatasourceRequest;
import com.minidmp.engine.JdbcConnectionPoolManager;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping("/api/v1/datasources")
public class DatasourceController {

    private static final Set<String> NON_SQL_ENGINES = Set.of("redis", "kafka", "s3", "minio", "oss", "elasticsearch", "es");

    private final DatasourceService service;
    private final DatasourceHealthMonitorService healthMonitor;
    private final DynamicJdbcDriverManager driverManager;
    private final JdbcConnectionPoolManager poolManager;

    public DatasourceController(DatasourceService service,
                                DatasourceHealthMonitorService healthMonitor,
                                DynamicJdbcDriverManager driverManager,
                                JdbcConnectionPoolManager poolManager) {
        this.service = service;
        this.healthMonitor = healthMonitor;
        this.driverManager = driverManager;
        this.poolManager = poolManager;
    }

    @GetMapping("/pools")
    public Map<String, Object> listPools() {
        return ok(poolManager.getPoolStats());
    }

    @PostMapping("/pools/evict")
    public Map<String, Object> evictPools(@RequestBody(required = false) Map<String, String> body) {
        int evicted;
        if (body == null || body.isEmpty()) {
            evicted = poolManager.evictAll();
        } else if (body.get("code") != null && !body.get("code").isBlank()) {
            evicted = service.evictPoolByCode(body.get("code"));
        } else if (body.get("poolName") != null && !body.get("poolName").isBlank()) {
            evicted = poolManager.evictByPoolName(body.get("poolName"));
        } else if (body.get("jdbcUrl") != null && !body.get("jdbcUrl").isBlank()) {
            evicted = poolManager.evictByUrl(body.get("jdbcUrl"));
        } else {
            evicted = poolManager.evictAll();
        }
        return ok(Map.of("evicted", evicted, "remaining", poolManager.activePoolCount()));
    }

    @GetMapping("/drivers")
    public Map<String, Object> listDrivers() {
        return ok(driverManager.listDrivers());
    }

    @PostMapping("/drivers/upload")
    public Map<String, Object> uploadDriver(@RequestParam("file") MultipartFile file) throws Exception {
        return ok(driverManager.uploadDriverJar(file.getOriginalFilename(), file.getBytes()));
    }

    @GetMapping
    public Map<String, Object> list() {
        return ok(Map.of("items", service.findAll()));
    }

    @GetMapping("/{code}")
    public Map<String, Object> detail(@PathVariable String code) {
        return ok(service.findByCode(code));
    }

    @PostMapping
    public Map<String, Object> create(@Valid @RequestBody DatasourceRequest req) {
        return ok(service.register(req));
    }

    @PutMapping("/{code}")
    public Map<String, Object> update(@PathVariable String code, @Valid @RequestBody DatasourceRequest req) {
        return ok(service.modify(code, req));
    }

    @PatchMapping("/{code}/status")
    public Map<String, Object> updateStatus(@PathVariable String code, @RequestBody Map<String, String> body) {
        String status = body == null ? "active" : body.getOrDefault("status", "active");
        return ok(service.updateStatus(code, status));
    }

    @DeleteMapping("/{code}")
    public Map<String, Object> delete(@PathVariable String code) {
        service.remove(code);
        return ok(Map.of("deleted", code));
    }

    @GetMapping("/{code}/references")
    public Map<String, Object> references(@PathVariable String code) {
        List<Map<String, Object>> refs = service.findReferences(code);
        return ok(Map.of("count", refs.size(), "items", refs));
    }

    @PostMapping("/test")
    public Map<String, Object> testBeforeSave(@Valid @RequestBody DatasourceRequest req) {
        return ok(service.probe(req));
    }

    @PostMapping("/{code}/test")
    public Map<String, Object> testSaved(@PathVariable String code) {
        return ok(healthMonitor.probeAndRecord(code));
    }

    @PostMapping("/probe-all")
    public Map<String, Object> probeAll() {
        return ok(healthMonitor.probeAllAndRecord());
    }

    @GetMapping("/{code}/health-history")
    public Map<String, Object> healthHistory(@PathVariable String code,
                                             @RequestParam(defaultValue = "30") int limit) {
        return ok(Map.of("items", healthMonitor.listHealthHistory(code, limit)));
    }

    @PostMapping("/{code}/query")
    public Map<String, Object> runSql(@PathVariable String code, @RequestBody Map<String, Object> body) {
        String sql = String.valueOf(body.getOrDefault("sql", "")).trim().replaceAll(";+$", "");
        String engine = service.loadEngineType(code);
        boolean isNonSql = engine != null && NON_SQL_ENGINES.contains(engine.toLowerCase());
        String upper = sql.toUpperCase();
        if (!isNonSql && !upper.startsWith("SELECT") && !upper.startsWith("WITH")
                && !upper.startsWith("SHOW") && !upper.startsWith("DESC")) {
            throw new IllegalArgumentException("仅允许执行只读 SELECT / WITH / SHOW / DESC 调试查询");
        }

        int maxRows = 1000;
        if (body.get("maxRows") instanceof Number n) {
            maxRows = Math.min(Math.max(n.intValue(), 1), 5000);
        }

        String finalSql = sql;
        boolean autoLimited = false;
        if (!isNonSql && (upper.startsWith("SELECT") || upper.startsWith("WITH"))
                && !upper.matches("(?s).*\\bLIMIT\\s+\\d+\\s*$")) {
            finalSql = "SELECT * FROM (" + sql + ") _dmp_guard LIMIT " + maxRows;
            autoLimited = true;
        }

        List<Map<String, Object>> rows = service.queryByCode(code, finalSql);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("rowCount", rows.size());
        data.put("rows", rows);
        data.put("autoLimited", autoLimited);
        data.put("appliedLimit", autoLimited ? maxRows : null);
        return ok(data);
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
