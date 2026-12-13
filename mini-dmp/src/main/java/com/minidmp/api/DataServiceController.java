package com.minidmp.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.engine.DuckDbQueryEngine;
import com.minidmp.scheduler.AlertNotificationService;
import com.minidmp.semantic.SemanticSqlCompiler;
import com.minidmp.semantic.model.CompiledQuery;
import com.minidmp.semantic.model.MetricQueryRequest;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 数据服务 API 工厂与动态开放网关：
 * 1. 控制面 (/api/v1/data-service/**)：
 *    - API 向导/SQL 脚本定义、参数解析、草稿/发布/下线生命周期、版本快照与回滚、草稿试调。
 *    - 调用方应用 (AppKey/AppSecret) 管理、密钥轮换、RLS 角色/大区绑定、API-App 授权矩阵、单接口缓存精准清理。
 * 2. 数据面 (/api/open/**)：
 *    - 动态路径路由执行，强制执行 AppKey/AppSecret 或 HMAC-SHA256 防重放签名验签、IP 白名单、API-App 授权校验、
 *      单接口/应用级 1 秒滑动窗口 QPS 限流 (HTTP 429)、应用日配额管控、服务端 RLS 注入与单接口 TTL 缓存。
 */
@RestController
public class DataServiceController {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Pattern PARAM_PATTERN = Pattern.compile("(?:\\{\\{\\s*([a-zA-Z_][a-zA-Z0-9_]*)\\s*\\}\\}|(?<!:):([a-zA-Z_][a-zA-Z0-9_]*))");
    private static final Pattern OPTIONAL_BLOCK_PATTERN = Pattern.compile("\\[([^\\[\\]]+)\\]");
    private static final Pattern FORBIDDEN_SQL_PATTERN = Pattern.compile(
            "\\b(INSERT|UPDATE|DELETE|DROP|ALTER|TRUNCATE|CREATE|REPLACE|GRANT|REVOKE|ATTACH|DETACH|COPY|PRAGMA|CALL|MERGE)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private final JdbcTemplate metaJdbc;
    private final ObjectMapper objectMapper;
    private final SemanticSqlCompiler sqlCompiler;
    private final DuckDbQueryEngine duckDbQueryEngine;
    private final DataServiceGovernanceHelper governance = new DataServiceGovernanceHelper();
    private final DataServiceOpenApiBuilder openApiBuilder;
    private final DataServiceMonitorService monitorService;

    public DataServiceController(JdbcTemplate metaJdbc, ObjectMapper objectMapper) {
        this(metaJdbc, objectMapper, null, null, null);
    }

    @Autowired
    public DataServiceController(JdbcTemplate metaJdbc,
                                 ObjectMapper objectMapper,
                                 @Autowired(required = false) SemanticSqlCompiler sqlCompiler,
                                 @Autowired(required = false) DuckDbQueryEngine duckDbQueryEngine,
                                 @Autowired(required = false) AlertNotificationService alertNotificationService) {
        this.metaJdbc = metaJdbc;
        this.objectMapper = objectMapper;
        this.sqlCompiler = sqlCompiler;
        this.duckDbQueryEngine = duckDbQueryEngine;
        this.openApiBuilder = new DataServiceOpenApiBuilder(objectMapper);
        this.monitorService = new DataServiceMonitorService(metaJdbc, objectMapper, alertNotificationService);
    }

    public DataServiceGovernanceHelper getGovernanceHelper() {
        return governance;
    }

    public DataServiceMonitorService getMonitorService() {
        return monitorService;
    }

    @PostConstruct
    public void init() {
        ensureTables();
        seedBuiltinApisIfEmpty();
        seedBuiltinAppsAndGrantsIfEmpty();
    }

    public void ensureTables() {
        metaJdbc.execute("""
                CREATE TABLE IF NOT EXISTS dmp_data_api (
                    api_id          VARCHAR(64) PRIMARY KEY,
                    api_code        VARCHAR(64) UNIQUE NOT NULL,
                    api_name        VARCHAR(128) NOT NULL,
                    group_name      VARCHAR(64) NOT NULL DEFAULT '交易域',
                    api_path        VARCHAR(128) UNIQUE NOT NULL,
                    http_method     VARCHAR(16) NOT NULL DEFAULT 'BOTH',
                    source_mode     VARCHAR(24) NOT NULL DEFAULT 'SEMANTIC',
                    model_code      VARCHAR(64),
                    sql_template    TEXT,
                    config_json     TEXT NOT NULL,
                    status          VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
                    version_no      INT NOT NULL DEFAULT 1,
                    description     TEXT,
                    owner           VARCHAR(64) NOT NULL DEFAULT 'data_team',
                    updated_at      VARCHAR(32) NOT NULL,
                    created_at      TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
                )""");

        metaJdbc.execute("""
                CREATE TABLE IF NOT EXISTS dmp_data_api_version (
                    id              BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    api_id          VARCHAR(64) NOT NULL,
                    version_no      INT NOT NULL,
                    snapshot_json   TEXT NOT NULL,
                    change_log      VARCHAR(256),
                    created_at      TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
                )""");

        metaJdbc.execute("""
                CREATE TABLE IF NOT EXISTS dmp_data_api_app (
                    app_id          VARCHAR(64) PRIMARY KEY,
                    app_name        VARCHAR(128) NOT NULL,
                    app_key         VARCHAR(64) UNIQUE NOT NULL,
                    app_secret      VARCHAR(128) NOT NULL,
                    bound_role      VARCHAR(64) NOT NULL DEFAULT 'analyst',
                    bound_region    VARCHAR(64) NOT NULL DEFAULT '',
                    qps_limit       INT NOT NULL DEFAULT 20,
                    daily_quota     INT NOT NULL DEFAULT 50000,
                    ip_whitelist    VARCHAR(512) NOT NULL DEFAULT '',
                    status          VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
                    description     TEXT,
                    updated_at      VARCHAR(32) NOT NULL,
                    created_at      TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
                )""");

        metaJdbc.execute("""
                CREATE TABLE IF NOT EXISTS dmp_data_api_grant (
                    id              BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    api_id          VARCHAR(64) NOT NULL,
                    app_id          VARCHAR(64) NOT NULL,
                    qps_override    INT,
                    granted_at      VARCHAR(32) NOT NULL,
                    UNIQUE (api_id, app_id)
                )""");

        monitorService.ensureTablesAndSeed();
    }

    private void seedBuiltinApisIfEmpty() {
        Integer cnt = metaJdbc.queryForObject("SELECT COUNT(*) FROM dmp_data_api", Integer.class);
        if (cnt != null && cnt > 0) return;

        String now = nowStr();
        try {
            Map<String, Object> semanticCfg = new LinkedHashMap<>();
            semanticCfg.put("metrics", List.of("pay_amount", "paid_order_cnt", "aov"));
            semanticCfg.put("dimensions", List.of("region_name"));
            semanticCfg.put("defaultPageSize", 20);
            semanticCfg.put("maxPageSize", 500);
            semanticCfg.put("authMode", "APP_KEY");
            semanticCfg.put("qpsLimit", 30);
            semanticCfg.put("cacheEnabled", true);
            semanticCfg.put("cacheTtlSec", 60);
            semanticCfg.put("params", List.of(
                    paramDef("region_name", "大区", "STRING", false, "", "按大区精确过滤，如 华东"),
                    paramDef("channel", "下单渠道", "STRING", false, "", "按渠道过滤，如 IOS / ANDROID / WEB"),
                    paramDef("startDate", "开始日期", "DATE", false, "", "格式 YYYY-MM-DD"),
                    paramDef("endDate", "结束日期", "DATE", false, "", "格式 YYYY-MM-DD")
            ));
            insertSeedApi(
                    "api_trade_region_gmv", "trade_region_gmv", "大区成交额与客单价汇总 API",
                    "交易域", "/trade/region-gmv", "BOTH", "SEMANTIC",
                    "sm_trade_order", "", semanticCfg, "PUBLISHED",
                    "基于交易订单语义模型自动编译（命中 DWS 预聚合与 RLS 行级权限）", now
            );

            Map<String, Object> sqlCfg = new LinkedHashMap<>();
            sqlCfg.put("defaultPageSize", 30);
            sqlCfg.put("maxPageSize", 500);
            sqlCfg.put("authMode", "APP_KEY");
            sqlCfg.put("qpsLimit", 30);
            sqlCfg.put("cacheEnabled", true);
            sqlCfg.put("cacheTtlSec", 60);
            sqlCfg.put("params", List.of(
                    paramDef("region", "大区", "STRING", false, "", "可选，传入时自动拼接大区条件"),
                    paramDef("channel", "渠道", "STRING", false, "", "可选，如 IOS / ANDROID / WEB"),
                    paramDef("minAmount", "最低成交额", "NUMBER", false, "0", "过滤日成交额下限")
            ));
            String demoSql = """
                    SELECT pay_date, region_name, channel,
                           SUM(pay_amount) AS pay_amount,
                           SUM(paid_order_cnt) AS paid_order_cnt
                    FROM dws.dws_trade_order_1d
                    WHERE 1 = 1
                      [AND region_name = :region]
                      [AND channel = :channel]
                    GROUP BY pay_date, region_name, channel
                    HAVING SUM(pay_amount) >= :minAmount
                    ORDER BY pay_date DESC, pay_amount DESC""";
            insertSeedApi(
                    "api_trade_daily_sql", "trade_daily_sql", "交易日汇总参数化 SQL API",
                    "交易域", "/trade/daily-summary", "BOTH", "SQL",
                    "", demoSql, sqlCfg, "PUBLISHED",
                    "参数化动态 SQL 脚本示范：支持 [AND col = :param] 可选条件块与自动分页", now
            );
        } catch (Exception ignored) {
            // 忽略初始化并发冲突
        }
    }

    private void seedBuiltinAppsAndGrantsIfEmpty() {
        Integer cnt = metaJdbc.queryForObject("SELECT COUNT(*) FROM dmp_data_api_app", Integer.class);
        if (cnt != null && cnt > 0) return;

        String now = nowStr();
        try {
            metaJdbc.update(
                    "INSERT INTO dmp_data_api_app (app_id, app_name, app_key, app_secret, bound_role, bound_region, qps_limit, daily_quota, ip_whitelist, status, description, updated_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    "app_bi_portal", "企业 BI 门户", "ak_bi_portal_prod", "sk_bi_portal_8f3a9c2e1d7b4a60",
                    "admin", "", 50, 100000, "", "ACTIVE",
                    "总部经营分析与看板门户，拥有全量大区只读访问权限", now
            );
            metaJdbc.update(
                    "INSERT INTO dmp_data_api_app (app_id, app_name, app_key, app_secret, bound_role, bound_region, qps_limit, daily_quota, ip_whitelist, status, description, updated_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    "app_east_crm", "华东 CRM 业务系统", "ak_east_crm_01", "sk_east_crm_5e2d8b4c9a1f7e30",
                    "east_manager", "华东", 15, 20000, "", "ACTIVE",
                    "华东大区销售 CRM 集成应用，网关自动注入华东行级 RLS 隔离", now
            );

            // 初始化默认授权矩阵
            insertGrantQuietly("api_trade_region_gmv", "app_bi_portal", null, now);
            insertGrantQuietly("api_trade_daily_sql", "app_bi_portal", null, now);
            insertGrantQuietly("api_trade_region_gmv", "app_east_crm", null, now);
        } catch (Exception ignored) {
            // 忽略初始化并发冲突
        }
    }

    private void insertGrantQuietly(String apiId, String appId, Integer qpsOverride, String now) {
        try {
            Integer apiExists = metaJdbc.queryForObject("SELECT COUNT(*) FROM dmp_data_api WHERE api_id = ?", Integer.class, apiId);
            if (apiExists != null && apiExists > 0) {
                metaJdbc.update(
                        "INSERT INTO dmp_data_api_grant (api_id, app_id, qps_override, granted_at) VALUES (?, ?, ?, ?)",
                        apiId, appId, qpsOverride, now
                );
            }
        } catch (Exception ignored) {
        }
    }

    private void insertSeedApi(String apiId, String apiCode, String apiName, String groupName,
                               String apiPath, String httpMethod, String sourceMode,
                               String modelCode, String sqlTemplate, Map<String, Object> config,
                               String status, String desc, String now) throws Exception {
        String cfgJson = objectMapper.writeValueAsString(config);
        metaJdbc.update(
                "INSERT INTO dmp_data_api (api_id, api_code, api_name, group_name, api_path, http_method, source_mode, model_code, sql_template, config_json, status, version_no, description, updated_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)",
                apiId, apiCode, apiName, groupName, apiPath, httpMethod, sourceMode,
                modelCode, sqlTemplate, cfgJson, status, desc, now
        );
        Map<String, Object> snap = hydrateRow(metaJdbc.queryForMap("SELECT * FROM dmp_data_api WHERE api_id = ?", apiId));
        metaJdbc.update(
                "INSERT INTO dmp_data_api_version (api_id, version_no, snapshot_json, change_log) VALUES (?, 1, ?, ?)",
                apiId, objectMapper.writeValueAsString(snap), "内置示范 API 初始化"
        );
    }

    private Map<String, Object> paramDef(String name, String label, String type, boolean required, String defVal, String desc) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("label", label);
        m.put("type", type);
        m.put("required", required);
        m.put("defaultValue", defVal);
        m.put("description", desc);
        return m;
    }

    // ==================== 控制面：API 工厂 CRUD / 生命周期 / 版本管理 ====================

    @GetMapping("/api/v1/data-service/apis")
    public Map<String, Object> listApis(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String groupName,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String sourceMode) {
        List<Map<String, Object>> rows = metaJdbc.queryForList(
                "SELECT * FROM dmp_data_api ORDER BY updated_at DESC, created_at DESC");
        List<Map<String, Object>> items = new ArrayList<>();
        String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        for (Map<String, Object> r : rows) {
            Map<String, Object> item = hydrateRow(r);
            if (groupName != null && !groupName.isBlank() && !"ALL".equalsIgnoreCase(groupName)
                    && !groupName.equals(item.get("groupName"))) continue;
            if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)
                    && !status.equalsIgnoreCase(String.valueOf(item.get("status")))) continue;
            if (sourceMode != null && !sourceMode.isBlank() && !"ALL".equalsIgnoreCase(sourceMode)
                    && !sourceMode.equalsIgnoreCase(String.valueOf(item.get("sourceMode")))) continue;
            if (!kw.isBlank()) {
                String haystack = (str(item.get("apiName")) + " " + str(item.get("apiPath")) + " "
                        + str(item.get("apiCode")) + " " + str(item.get("description"))).toLowerCase(Locale.ROOT);
                if (!haystack.contains(kw)) continue;
            }
            items.add(item);
        }
        return ok(Map.of("items", items));
    }

    @GetMapping("/api/v1/data-service/apis/{apiId}")
    public Map<String, Object> getApi(@PathVariable String apiId) {
        return ok(hydrateRow(requireApiRow(apiId)));
    }

    @PostMapping("/api/v1/data-service/apis")
    public Map<String, Object> saveApi(@RequestBody Map<String, Object> body) throws Exception {
        if (body == null) throw new IllegalArgumentException("请求体不能为空");
        String apiName = str(body.get("apiName"));
        String apiPath = normalizeApiPath(str(body.get("apiPath")));
        if (apiName.isBlank()) throw new IllegalArgumentException("API 名称不能为空");
        if (apiPath.length() < 2) throw new IllegalArgumentException("API 路径不能为空，例如 /trade/region-gmv");

        String sourceMode = "SQL".equalsIgnoreCase(str(body.get("sourceMode"))) ? "SQL" : "SEMANTIC";
        String httpMethod = normalizeHttpMethod(str(body.get("httpMethod")));
        String groupName = str(body.get("groupName"));
        if (groupName.isBlank()) groupName = "默认分组";
        String modelCode = str(body.get("modelCode"));
        String sqlTemplate = body.get("sqlTemplate") == null ? "" : String.valueOf(body.get("sqlTemplate")).trim();
        String description = str(body.get("description"));
        String changeLog = str(body.get("changeLog"));

        if ("SQL".equals(sourceMode)) {
            validateReadOnlySql(sqlTemplate);
        } else if (modelCode.isBlank()) {
            throw new IllegalArgumentException("语义向导模式必须选择语义模型 (modelCode)");
        }

        String apiId = str(body.get("apiId"));
        boolean isNew = apiId.isBlank();
        if (isNew) {
            apiId = "api_" + System.currentTimeMillis();
        }

        String apiCode = str(body.get("apiCode"));
        if (apiCode.isBlank()) {
            apiCode = apiPath.replaceAll("^/+", "").replaceAll("[^a-zA-Z0-9_]+", "_");
            if (apiCode.isBlank()) apiCode = apiId;
        }

        List<Map<String, Object>> pathConflicts = metaJdbc.queryForList(
                "SELECT api_id FROM dmp_data_api WHERE api_path = ? AND api_id <> ?", apiPath, apiId);
        if (!pathConflicts.isEmpty()) {
            throw new IllegalArgumentException("API 路径已存在: " + apiPath);
        }

        Map<String, Object> config = new LinkedHashMap<>();
        if (body.get("config") instanceof Map<?, ?> cfgMap) {
            cfgMap.forEach((k, v) -> config.put(String.valueOf(k), v));
        }
        config.putIfAbsent("defaultPageSize", 20);
        config.putIfAbsent("maxPageSize", 500);
        config.putIfAbsent("params", List.of());
        config.put("authMode", "PUBLIC".equalsIgnoreCase(str(config.get("authMode"))) ? "PUBLIC" : "APP_KEY");
        config.put("qpsLimit", Math.max(0, toInt(config.get("qpsLimit"), 30)));
        config.put("cacheEnabled", config.get("cacheEnabled") == null || Boolean.parseBoolean(String.valueOf(config.get("cacheEnabled"))));
        config.put("cacheTtlSec", Math.max(0, toInt(config.get("cacheTtlSec"), 60)));
        config.put("mockEnabled", Boolean.parseBoolean(String.valueOf(config.getOrDefault("mockEnabled", false))));
        config.put("mockData", config.get("mockData") == null ? "" : String.valueOf(config.get("mockData")).trim());

        String cfgJson = objectMapper.writeValueAsString(config);
        String now = nowStr();

        List<Map<String, Object>> existing = metaJdbc.queryForList(
                "SELECT version_no, status FROM dmp_data_api WHERE api_id = ?", apiId);
        int versionNo;
        String status;
        if (!existing.isEmpty()) {
            Number vObj = (Number) existing.get(0).get("version_no");
            versionNo = (vObj == null ? 1 : vObj.intValue()) + 1;
            status = body.get("status") != null && !str(body.get("status")).isBlank()
                    ? normalizeStatus(str(body.get("status")))
                    : str(existing.get(0).get("status"));
            metaJdbc.update(
                    "UPDATE dmp_data_api SET api_code=?, api_name=?, group_name=?, api_path=?, http_method=?, source_mode=?, model_code=?, sql_template=?, config_json=?, status=?, version_no=?, description=?, updated_at=? WHERE api_id=?",
                    apiCode, apiName, groupName, apiPath, httpMethod, sourceMode,
                    modelCode, sqlTemplate, cfgJson, status, versionNo, description, now, apiId
            );
        } else {
            versionNo = 1;
            status = body.get("status") != null && !str(body.get("status")).isBlank()
                    ? normalizeStatus(str(body.get("status"))) : "DRAFT";
            metaJdbc.update(
                    "INSERT INTO dmp_data_api (api_id, api_code, api_name, group_name, api_path, http_method, source_mode, model_code, sql_template, config_json, status, version_no, description, updated_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)",
                    apiId, apiCode, apiName, groupName, apiPath, httpMethod, sourceMode,
                    modelCode, sqlTemplate, cfgJson, status, description, now
            );
        }

        governance.evictCacheByApi(apiId);
        Map<String, Object> saved = hydrateRow(requireApiRow(apiId));
        metaJdbc.update(
                "INSERT INTO dmp_data_api_version (api_id, version_no, snapshot_json, change_log) VALUES (?, ?, ?, ?)",
                apiId, versionNo, objectMapper.writeValueAsString(saved),
                changeLog.isBlank() ? (versionNo == 1 ? "新建 API" : "更新 API 定义 v" + versionNo) : changeLog
        );
        return ok(saved);
    }

    @PostMapping("/api/v1/data-service/apis/{apiId}/status")
    public Map<String, Object> changeApiStatus(@PathVariable String apiId, @RequestBody Map<String, Object> body) {
        requireApiRow(apiId);
        String nextStatus = normalizeStatus(body != null ? str(body.get("status")) : "PUBLISHED");
        metaJdbc.update("UPDATE dmp_data_api SET status = ?, updated_at = ? WHERE api_id = ?",
                nextStatus, nowStr(), apiId);
        governance.evictCacheByApi(apiId);
        return ok(hydrateRow(requireApiRow(apiId)));
    }

    @PostMapping("/api/v1/data-service/apis/{apiId}/cache/clear")
    public Map<String, Object> clearApiCache(@PathVariable String apiId) {
        requireApiRow(apiId);
        int evicted = governance.evictCacheByApi(apiId);
        return ok(Map.of("apiId", apiId, "evicted", evicted));
    }

    @GetMapping("/api/v1/data-service/apis/{apiId}/versions")
    public Map<String, Object> listApiVersions(@PathVariable String apiId) {
        requireApiRow(apiId);
        List<Map<String, Object>> rows = metaJdbc.queryForList(
                "SELECT id, api_id, version_no, change_log, created_at FROM dmp_data_api_version WHERE api_id = ? ORDER BY version_no DESC LIMIT 30",
                apiId);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("apiId", r.get("api_id"));
            m.put("versionNo", r.get("version_no"));
            m.put("changeLog", r.get("change_log"));
            m.put("createdAt", r.get("created_at") == null ? "" : String.valueOf(r.get("created_at")));
            items.add(m);
        }
        return ok(Map.of("items", items));
    }

    @PostMapping("/api/v1/data-service/apis/{apiId}/rollback/{versionNo}")
    public Map<String, Object> rollbackApiVersion(@PathVariable String apiId, @PathVariable int versionNo) throws Exception {
        Map<String, Object> current = requireApiRow(apiId);
        List<Map<String, Object>> verRows = metaJdbc.queryForList(
                "SELECT snapshot_json FROM dmp_data_api_version WHERE api_id = ? AND version_no = ?", apiId, versionNo);
        if (verRows.isEmpty()) {
            throw new IllegalArgumentException("未找到历史版本 v" + versionNo);
        }
        Map<String, Object> snap = objectMapper.readValue(String.valueOf(verRows.get(0).get("snapshot_json")), new TypeReference<>() {});
        int nextVer = (current.get("version_no") instanceof Number n ? n.intValue() : 1) + 1;
        String now = nowStr();
        String cfgJson = objectMapper.writeValueAsString(snap.getOrDefault("config", Map.of()));

        metaJdbc.update(
                "UPDATE dmp_data_api SET api_name=?, group_name=?, api_path=?, http_method=?, source_mode=?, model_code=?, sql_template=?, config_json=?, description=?, version_no=?, updated_at=? WHERE api_id=?",
                str(snap.get("apiName")), str(snap.get("groupName")), normalizeApiPath(str(snap.get("apiPath"))),
                normalizeHttpMethod(str(snap.get("httpMethod"))), str(snap.get("sourceMode")),
                str(snap.get("modelCode")), snap.get("sqlTemplate") == null ? "" : String.valueOf(snap.get("sqlTemplate")),
                cfgJson, str(snap.get("description")), nextVer, now, apiId
        );
        governance.evictCacheByApi(apiId);
        Map<String, Object> restored = hydrateRow(requireApiRow(apiId));
        metaJdbc.update(
                "INSERT INTO dmp_data_api_version (api_id, version_no, snapshot_json, change_log) VALUES (?, ?, ?, ?)",
                apiId, nextVer, objectMapper.writeValueAsString(restored), "回滚至历史版本 v" + versionNo
        );
        return ok(restored);
    }

    @DeleteMapping("/api/v1/data-service/apis/{apiId}")
    public Map<String, Object> deleteApi(@PathVariable String apiId) {
        int deleted = metaJdbc.update("DELETE FROM dmp_data_api WHERE api_id = ?", apiId);
        metaJdbc.update("DELETE FROM dmp_data_api_version WHERE api_id = ?", apiId);
        metaJdbc.update("DELETE FROM dmp_data_api_grant WHERE api_id = ?", apiId);
        governance.evictCacheByApi(apiId);
        return ok(Map.of("apiId", apiId, "deleted", deleted > 0));
    }

    @PostMapping("/api/v1/data-service/apis/parse-sql-params")
    public Map<String, Object> parseSqlParams(@RequestBody Map<String, Object> body) {
        String sql = body == null || body.get("sql") == null ? "" : String.valueOf(body.get("sql"));
        Set<String> names = extractParamNames(sql);
        List<Map<String, Object>> params = new ArrayList<>();
        for (String name : names) {
            boolean optional = isParamInsideOptionalBlock(sql, name);
            params.add(paramDef(name, name, inferParamType(name), !optional, "", optional ? "可选动态条件参数" : "SQL 必填参数"));
        }
        return ok(Map.of("params", params));
    }

    @PostMapping("/api/v1/data-service/apis/{apiId}/test")
    public Map<String, Object> testApi(
            @PathVariable String apiId,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-User-Role", required = false) String userRole,
            @RequestHeader(value = "X-User-Region", required = false) String userRegion) {
        Map<String, Object> api = hydrateRow(requireApiRow(apiId));
        Map<String, Object> inputParams = new LinkedHashMap<>();
        if (body != null) {
            if (body.get("params") instanceof Map<?, ?> pMap) {
                pMap.forEach((k, v) -> inputParams.put(String.valueOf(k), v));
            } else {
                inputParams.putAll(body);
            }
        }
        String effectiveRole = body != null && body.get("viewerRole") != null
                ? str(body.get("viewerRole")) : userRole;
        return executeApiDefinition(api, inputParams, effectiveRole, userRegion, true, null);
    }

    // ==================== 控制面：调用方应用 (AppKey/AppSecret) 与授权矩阵 ====================

    @GetMapping("/api/v1/data-service/apps")
    public Map<String, Object> listApps(@RequestParam(required = false) String keyword) {
        List<Map<String, Object>> rows = metaJdbc.queryForList(
                "SELECT * FROM dmp_data_api_app ORDER BY updated_at DESC, created_at DESC");
        String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> item = hydrateAppRow(r);
            if (!kw.isBlank()) {
                String hay = (str(item.get("appName")) + " " + str(item.get("appKey")) + " "
                        + str(item.get("boundRole")) + " " + str(item.get("description"))).toLowerCase(Locale.ROOT);
                if (!hay.contains(kw)) continue;
            }
            items.add(item);
        }
        return ok(Map.of("items", items));
    }

    @PostMapping("/api/v1/data-service/apps")
    public Map<String, Object> saveApp(@RequestBody Map<String, Object> body) {
        if (body == null) throw new IllegalArgumentException("请求体不能为空");
        String appName = str(body.get("appName"));
        if (appName.isBlank()) throw new IllegalArgumentException("应用名称不能为空");

        String appId = str(body.get("appId"));
        boolean isNew = appId.isBlank();
        if (isNew) {
            appId = "app_" + System.currentTimeMillis();
        }

        String boundRole = str(body.get("boundRole"));
        if (boundRole.isBlank()) boundRole = "analyst";
        String boundRegion = str(body.get("boundRegion"));
        int qpsLimit = Math.max(0, toInt(body.get("qpsLimit"), 20));
        int dailyQuota = Math.max(0, toInt(body.get("dailyQuota"), 50000));
        String ipWhitelist = str(body.get("ipWhitelist"));
        String status = "DISABLED".equalsIgnoreCase(str(body.get("status"))) ? "DISABLED" : "ACTIVE";
        String description = str(body.get("description"));
        String now = nowStr();

        List<Map<String, Object>> existing = metaJdbc.queryForList(
                "SELECT app_id FROM dmp_data_api_app WHERE app_id = ?", appId);
        if (!existing.isEmpty()) {
            metaJdbc.update(
                    "UPDATE dmp_data_api_app SET app_name=?, bound_role=?, bound_region=?, qps_limit=?, daily_quota=?, ip_whitelist=?, status=?, description=?, updated_at=? WHERE app_id=?",
                    appName, boundRole, boundRegion, qpsLimit, dailyQuota, ipWhitelist, status, description, now, appId
            );
        } else {
            String appKey = str(body.get("appKey"));
            if (appKey.isBlank()) appKey = "ak_" + randomHex(12);
            String appSecret = str(body.get("appSecret"));
            if (appSecret.isBlank()) appSecret = "sk_" + randomHex(24);
            List<Map<String, Object>> keyConflicts = metaJdbc.queryForList(
                    "SELECT app_id FROM dmp_data_api_app WHERE app_key = ?", appKey);
            if (!keyConflicts.isEmpty()) {
                throw new IllegalArgumentException("AppKey 已存在: " + appKey);
            }
            metaJdbc.update(
                    "INSERT INTO dmp_data_api_app (app_id, app_name, app_key, app_secret, bound_role, bound_region, qps_limit, daily_quota, ip_whitelist, status, description, updated_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    appId, appName, appKey, appSecret, boundRole, boundRegion, qpsLimit, dailyQuota, ipWhitelist, status, description, now
            );
        }
        return ok(hydrateAppRow(requireAppRow(appId)));
    }

    @PostMapping("/api/v1/data-service/apps/{appId}/rotate-secret")
    public Map<String, Object> rotateAppSecret(@PathVariable String appId) {
        requireAppRow(appId);
        String newSecret = "sk_" + randomHex(24);
        metaJdbc.update("UPDATE dmp_data_api_app SET app_secret = ?, updated_at = ? WHERE app_id = ?",
                newSecret, nowStr(), appId);
        return ok(hydrateAppRow(requireAppRow(appId)));
    }

    @PostMapping("/api/v1/data-service/apps/{appId}/status")
    public Map<String, Object> changeAppStatus(@PathVariable String appId, @RequestBody Map<String, Object> body) {
        requireAppRow(appId);
        String nextStatus = "DISABLED".equalsIgnoreCase(body != null ? str(body.get("status")) : "")
                ? "DISABLED" : "ACTIVE";
        metaJdbc.update("UPDATE dmp_data_api_app SET status = ?, updated_at = ? WHERE app_id = ?",
                nextStatus, nowStr(), appId);
        return ok(hydrateAppRow(requireAppRow(appId)));
    }

    @DeleteMapping("/api/v1/data-service/apps/{appId}")
    public Map<String, Object> deleteApp(@PathVariable String appId) {
        int deleted = metaJdbc.update("DELETE FROM dmp_data_api_app WHERE app_id = ?", appId);
        metaJdbc.update("DELETE FROM dmp_data_api_grant WHERE app_id = ?", appId);
        return ok(Map.of("appId", appId, "deleted", deleted > 0));
    }

    @GetMapping("/api/v1/data-service/grants")
    public Map<String, Object> listGrants(
            @RequestParam(required = false) String apiId,
            @RequestParam(required = false) String appId) {
        List<Map<String, Object>> rows;
        if (apiId != null && !apiId.isBlank() && appId != null && !appId.isBlank()) {
            rows = metaJdbc.queryForList("SELECT * FROM dmp_data_api_grant WHERE api_id = ? AND app_id = ?", apiId, appId);
        } else if (apiId != null && !apiId.isBlank()) {
            rows = metaJdbc.queryForList("SELECT * FROM dmp_data_api_grant WHERE api_id = ? ORDER BY granted_at DESC", apiId);
        } else if (appId != null && !appId.isBlank()) {
            rows = metaJdbc.queryForList("SELECT * FROM dmp_data_api_grant WHERE app_id = ? ORDER BY granted_at DESC", appId);
        } else {
            rows = metaJdbc.queryForList("SELECT * FROM dmp_data_api_grant ORDER BY granted_at DESC");
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("apiId", r.get("api_id"));
            m.put("appId", r.get("app_id"));
            m.put("qpsOverride", r.get("qps_override"));
            m.put("grantedAt", r.get("granted_at"));
            items.add(m);
        }
        return ok(Map.of("items", items));
    }

    @PostMapping("/api/v1/data-service/grants")
    public Map<String, Object> saveGrants(@RequestBody Map<String, Object> body) {
        if (body == null) throw new IllegalArgumentException("请求体不能为空");
        String now = nowStr();

        // 模式 1：按 API 批量覆盖授权应用列表 { apiId, appIds: [...] }
        if (body.get("apiId") != null && body.get("appIds") instanceof List<?> appIdList) {
            String apiId = str(body.get("apiId"));
            requireApiRow(apiId);
            metaJdbc.update("DELETE FROM dmp_data_api_grant WHERE api_id = ?", apiId);
            int count = 0;
            for (Object idObj : appIdList) {
                String aid = str(idObj);
                if (aid.isBlank()) continue;
                metaJdbc.update(
                        "INSERT INTO dmp_data_api_grant (api_id, app_id, qps_override, granted_at) VALUES (?, ?, NULL, ?)",
                        apiId, aid, now
                );
                count++;
            }
            return ok(Map.of("apiId", apiId, "grantedCount", count));
        }

        // 模式 2：按 App 批量覆盖授权 API 列表 { appId, apiIds: [...] }
        if (body.get("appId") != null && body.get("apiIds") instanceof List<?> apiIdList) {
            String appId = str(body.get("appId"));
            requireAppRow(appId);
            metaJdbc.update("DELETE FROM dmp_data_api_grant WHERE app_id = ?", appId);
            int count = 0;
            for (Object idObj : apiIdList) {
                String aid = str(idObj);
                if (aid.isBlank()) continue;
                metaJdbc.update(
                        "INSERT INTO dmp_data_api_grant (api_id, app_id, qps_override, granted_at) VALUES (?, ?, NULL, ?)",
                        aid, appId, now
                );
                count++;
            }
            return ok(Map.of("appId", appId, "grantedCount", count));
        }

        // 模式 3：单条授权/取消授权 { apiId, appId, granted, qpsOverride }
        String apiId = str(body.get("apiId"));
        String appId = str(body.get("appId"));
        if (apiId.isBlank() || appId.isBlank()) {
            throw new IllegalArgumentException("请提供 apiId 与 appId");
        }
        requireApiRow(apiId);
        requireAppRow(appId);
        boolean granted = body.get("granted") == null || Boolean.parseBoolean(String.valueOf(body.get("granted")));
        if (!granted) {
            metaJdbc.update("DELETE FROM dmp_data_api_grant WHERE api_id = ? AND app_id = ?", apiId, appId);
            return ok(Map.of("apiId", apiId, "appId", appId, "granted", false));
        }
        Integer qpsOverride = body.get("qpsOverride") == null || str(body.get("qpsOverride")).isBlank()
                ? null : Math.max(0, toInt(body.get("qpsOverride"), 0));
        int updated = metaJdbc.update(
                "UPDATE dmp_data_api_grant SET qps_override = ?, granted_at = ? WHERE api_id = ? AND app_id = ?",
                qpsOverride, now, apiId, appId
        );
        if (updated == 0) {
            metaJdbc.update(
                    "INSERT INTO dmp_data_api_grant (api_id, app_id, qps_override, granted_at) VALUES (?, ?, ?, ?)",
                    apiId, appId, qpsOverride, now
            );
        }
        return ok(Map.of("apiId", apiId, "appId", appId, "granted", true, "qpsOverride", qpsOverride == null ? 0 : qpsOverride));
    }

    // ==================== 控制面：OpenAPI 3.0 文档导出与 Mock 响应 ====================

    @GetMapping("/api/v1/data-service/openapi.json")
    public Map<String, Object> exportOpenApiSpec(
            @RequestParam(required = false) String apiId,
            @RequestParam(required = false, defaultValue = "false") boolean includeDraft,
            HttpServletRequest request) {
        List<Map<String, Object>> targets = new ArrayList<>();
        if (apiId != null && !apiId.isBlank()) {
            targets.add(hydrateRow(requireApiRow(apiId)));
        } else {
            List<Map<String, Object>> rows = metaJdbc.queryForList(
                    "SELECT * FROM dmp_data_api ORDER BY group_name ASC, updated_at DESC");
            for (Map<String, Object> r : rows) {
                Map<String, Object> item = hydrateRow(r);
                if (includeDraft || "PUBLISHED".equalsIgnoreCase(str(item.get("status")))) {
                    targets.add(item);
                }
            }
        }
        String title = (apiId != null && !apiId.isBlank() && !targets.isEmpty())
                ? "Mini-DMP API · " + str(targets.get(0).get("apiName"))
                : "Mini-DMP 数据服务开放 API";
        return openApiBuilder.buildOpenApiSpec(targets, resolveBaseUrl(request), title);
    }

    @GetMapping("/api/v1/data-service/apis/{apiId}/doc")
    @SuppressWarnings("unchecked")
    public Map<String, Object> getApiDoc(@PathVariable String apiId, HttpServletRequest request) {
        Map<String, Object> api = hydrateRow(requireApiRow(apiId));
        String baseUrl = resolveBaseUrl(request);
        Map<String, Object> config = api.get("config") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();
        int defaultPageSize = toInt(config.get("defaultPageSize"), 20);
        Map<String, Object> spec = openApiBuilder.buildOpenApiSpec(
                List.of(api), baseUrl, "Mini-DMP API · " + str(api.get("apiName")));
        String markdown = openApiBuilder.buildMarkdownDoc(api, baseUrl);
        Map<String, Object> sample = openApiBuilder.buildMockPayload(api, 1, defaultPageSize, null);
        return ok(Map.of(
                "apiId", apiId,
                "openApiSpec", spec,
                "markdownDoc", markdown,
                "sampleResponse", sample
        ));
    }

    @PostMapping("/api/v1/data-service/apis/{apiId}/mock")
    @SuppressWarnings("unchecked")
    public Map<String, Object> previewMockApi(
            @PathVariable String apiId,
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> api = hydrateRow(requireApiRow(apiId));
        Map<String, Object> config = api.get("config") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();
        int defaultPageSize = toInt(config.get("defaultPageSize"), 20);
        int pageNo = body != null ? Math.max(1, toInt(body.get("pageNo"), 1)) : 1;
        int pageSize = body != null ? Math.max(1, toInt(body.get("pageSize"), defaultPageSize)) : defaultPageSize;
        String overrideMock = body != null && body.get("mockData") != null ? String.valueOf(body.get("mockData")) : null;
        return ok(openApiBuilder.buildMockPayload(api, pageNo, pageSize, overrideMock));
    }

    private String resolveBaseUrl(HttpServletRequest request) {
        if (request == null) return "/";
        String scheme = request.getScheme() == null ? "http" : request.getScheme();
        String host = request.getServerName() == null ? "localhost" : request.getServerName();
        int port = request.getServerPort();
        boolean isDefault = ("http".equalsIgnoreCase(scheme) && port == 80)
                || ("https".equalsIgnoreCase(scheme) && port == 443)
                || port <= 0;
        return scheme + "://" + host + (isDefault ? "" : ":" + port);
    }

    // ==================== 控制面：API 专属监控大盘与 SLA 告警 ====================

    @GetMapping("/api/v1/data-service/monitor/overview")
    public Map<String, Object> getMonitorOverview(
            @RequestParam(defaultValue = "24") int hours,
            @RequestParam(required = false) String apiId,
            @RequestParam(required = false) String appId) {
        return ok(monitorService.getOverview(hours, apiId, appId));
    }

    @GetMapping("/api/v1/data-service/monitor/logs")
    public Map<String, Object> listMonitorLogs(
            @RequestParam(required = false) String apiId,
            @RequestParam(required = false) String appId,
            @RequestParam(required = false) String outcome,
            @RequestParam(defaultValue = "50") int limit) {
        return ok(Map.of("items", monitorService.listLogs(apiId, appId, outcome, limit)));
    }

    @GetMapping("/api/v1/data-service/monitor/sla/rules")
    public Map<String, Object> listSlaRules() {
        return ok(Map.of("items", monitorService.listSlaRules()));
    }

    @PostMapping("/api/v1/data-service/monitor/sla/rules")
    public Map<String, Object> saveSlaRule(@RequestBody Map<String, Object> body) {
        return ok(monitorService.saveSlaRule(body));
    }

    @DeleteMapping("/api/v1/data-service/monitor/sla/rules/{ruleId}")
    public Map<String, Object> deleteSlaRule(@PathVariable String ruleId) {
        return ok(Map.of("ruleId", ruleId, "deleted", monitorService.deleteSlaRule(ruleId)));
    }

    @PostMapping("/api/v1/data-service/monitor/sla/evaluate")
    public Map<String, Object> evaluateSlaRules() {
        return ok(monitorService.evaluateSlaRules(true));
    }

    @GetMapping("/api/v1/data-service/monitor/sla/events")
    public Map<String, Object> listSlaEvents(@RequestParam(defaultValue = "50") int limit) {
        return ok(Map.of("items", monitorService.listSlaEvents(limit)));
    }

    // ==================== 数据面：动态开放网关 (/api/open/**) ====================

    @SuppressWarnings("unchecked")
    @RequestMapping(value = "/api/open/**", method = {RequestMethod.GET, RequestMethod.POST})
    public Map<String, Object> invokeOpenApi(
            HttpServletRequest request,
            @RequestParam Map<String, String> queryParams,
            @RequestBody(required = false) Map<String, Object> bodyParams,
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-App-Secret", required = false) String appSecret,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-App-Signature", required = false) String signature,
            @RequestHeader(value = "X-User-Role", required = false) String userRole,
            @RequestHeader(value = "X-User-Region", required = false) String userRegion) {
        long startMs = System.currentTimeMillis();
        String uri = request.getRequestURI();
        String apiPath = normalizeApiPath(uri.substring("/api/open".length()));
        String actualMethod = request.getMethod();
        String clientIp = extractClientIp(request);

        String apiId = "";
        String apiName = "";
        String callerAppId = "";
        String callerAppName = null;
        int statusCode = 200;
        String outcome = "SUCCESS";
        int rowCount = 0;
        boolean hitCache = false;
        boolean isMock = false;
        String traceId = "";
        String errorMsg = "";

        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList(
                    "SELECT * FROM dmp_data_api WHERE api_path = ?", apiPath);
            if (rows.isEmpty()) {
                throw new java.util.NoSuchElementException("开放 API 路径不存在: " + apiPath);
            }
            Map<String, Object> api = hydrateRow(rows.get(0));
            apiId = str(api.get("apiId"));
            apiName = str(api.get("apiName"));
            if (!"PUBLISHED".equalsIgnoreCase(str(api.get("status")))) {
                throw new SecurityException("API 尚未发布或已下线，无法通过开放网关调用: " + apiPath);
            }
            String allowedMethod = str(api.get("httpMethod"));
            if (!"BOTH".equalsIgnoreCase(allowedMethod) && !allowedMethod.equalsIgnoreCase(actualMethod)) {
                throw new IllegalArgumentException("该 API 仅允许 " + allowedMethod + " 请求，当前为 " + actualMethod);
            }

            Map<String, Object> config = api.get("config") instanceof Map<?, ?> m
                    ? (Map<String, Object>) m : Map.of();
            String authMode = "PUBLIC".equalsIgnoreCase(str(config.get("authMode"))) ? "PUBLIC" : "APP_KEY";

            String effectiveRole = userRole;
            String effectiveRegion = userRegion;

            if ("APP_KEY".equals(authMode)) {
                if (appKey == null || appKey.isBlank()) {
                    throw new SecurityException("该接口已启用 AppKey 鉴权，请在请求头中提供 X-App-Key");
                }
                List<Map<String, Object>> appRows = metaJdbc.queryForList(
                        "SELECT * FROM dmp_data_api_app WHERE app_key = ?", appKey.trim());
                if (appRows.isEmpty()) {
                    throw new SecurityException("无效的 X-App-Key: " + appKey);
                }
                Map<String, Object> app = appRows.get(0);
                callerAppId = str(app.get("app_id"));
                callerAppName = str(app.get("app_name"));
                if (!"ACTIVE".equalsIgnoreCase(str(app.get("status")))) {
                    throw new SecurityException("调用方应用已被禁用: " + callerAppName);
                }

                String expectedSecret = str(app.get("app_secret"));
                if (signature != null && !signature.isBlank()) {
                    boolean valid = governance.verifySignature(expectedSecret, actualMethod, apiPath, timestamp, signature);
                    if (!valid) {
                        throw new SecurityException("HMAC-SHA256 签名校验失败");
                    }
                } else if (appSecret != null && !appSecret.isBlank()) {
                    boolean valid = MessageDigest.isEqual(
                            expectedSecret.getBytes(StandardCharsets.UTF_8),
                            appSecret.trim().getBytes(StandardCharsets.UTF_8)
                    );
                    if (!valid) {
                        throw new SecurityException("X-App-Secret 校验失败");
                    }
                } else {
                    throw new SecurityException("缺少鉴权凭证：请提供 X-App-Secret 或 X-Timestamp + X-App-Signature");
                }

                if (!governance.isIpAllowed(str(app.get("ip_whitelist")), clientIp)) {
                    throw new SecurityException("来源 IP (" + clientIp + ") 不在应用 [" + callerAppName + "] 的白名单内");
                }

                List<Map<String, Object>> grantRows = metaJdbc.queryForList(
                        "SELECT qps_override FROM dmp_data_api_grant WHERE api_id = ? AND app_id = ?", apiId, callerAppId);
                if (grantRows.isEmpty()) {
                    throw new SecurityException("应用 [" + callerAppName + "] 未获得接口 " + apiPath + " 的调用授权");
                }

                int appQps = toInt(app.get("qps_limit"), 20);
                Object overrideObj = grantRows.get(0).get("qps_override");
                if (overrideObj != null && toInt(overrideObj, 0) > 0) {
                    appQps = toInt(overrideObj, appQps);
                }
                governance.checkAndAcquireQps("app:" + callerAppId + ":" + apiId, appQps, "应用 " + callerAppName);

                int dailyQuota = toInt(app.get("daily_quota"), 50000);
                governance.checkAndIncrementDailyQuota(callerAppId, dailyQuota);

                // 服务端强制注入应用绑定的 RLS 角色与大区，防止客户端伪造 Header
                effectiveRole = str(app.get("bound_role"));
                effectiveRegion = str(app.get("bound_region"));
            }

            // 单接口全局 QPS 限流保护
            int apiQps = toInt(config.get("qpsLimit"), 30);
            governance.checkAndAcquireQps("api:" + apiId, apiQps, "接口 " + apiPath);

            Map<String, Object> mergedParams = new LinkedHashMap<>();
            if (queryParams != null) mergedParams.putAll(queryParams);
            if (bodyParams != null) mergedParams.putAll(bodyParams);

            if (Boolean.parseBoolean(String.valueOf(config.getOrDefault("mockEnabled", false)))) {
                isMock = true;
                int defaultPageSize = toInt(config.get("defaultPageSize"), 20);
                int maxPageSize = Math.max(1, Math.min(toInt(config.get("maxPageSize"), 500), 2000));
                int pageNo = Math.max(1, toInt(mergedParams.get("pageNo"), 1));
                int pageSize = Math.max(1, Math.min(toInt(mergedParams.get("pageSize"), defaultPageSize), maxPageSize));
                Map<String, Object> mockPayload = openApiBuilder.buildMockPayload(api, pageNo, pageSize, null);
                if (mockPayload.get("meta") instanceof Map<?, ?> metaRaw) {
                    Map<String, Object> metaMap = (Map<String, Object>) metaRaw;
                    metaMap.put("appName", callerAppName);
                    metaMap.put("effectiveRole", effectiveRole == null ? "" : effectiveRole);
                    metaMap.put("effectiveRegion", effectiveRegion == null ? "" : decodeHeader(effectiveRegion));
                }
                if (mockPayload.get("rows") instanceof List<?> rList) {
                    rowCount = rList.size();
                }
                Map<String, Object> res = ok(mockPayload);
                traceId = str(res.get("trace_id"));
                return res;
            }

            Map<String, Object> res = executeApiDefinition(api, mergedParams, effectiveRole, effectiveRegion, false, callerAppName);
            traceId = str(res.get("trace_id"));
            if (res.get("data") instanceof Map<?, ?> dataMap) {
                if (dataMap.get("rows") instanceof List<?> rList) {
                    rowCount = rList.size();
                }
                if (dataMap.get("meta") instanceof Map<?, ?> metaMap) {
                    hitCache = Boolean.TRUE.equals(metaMap.get("hitCache"));
                }
            }
            return res;
        } catch (ResponseStatusException e) {
            statusCode = e.getStatusCode().value();
            outcome = statusCode == 429 ? "RATE_LIMITED" : (statusCode == 401 || statusCode == 403 ? "AUTH_FAILED" : "ERROR");
            errorMsg = e.getReason() != null ? e.getReason() : e.getMessage();
            throw e;
        } catch (SecurityException e) {
            statusCode = 403;
            outcome = "AUTH_FAILED";
            errorMsg = e.getMessage();
            throw e;
        } catch (java.util.NoSuchElementException e) {
            statusCode = 404;
            outcome = "ERROR";
            errorMsg = e.getMessage();
            throw e;
        } catch (IllegalArgumentException e) {
            statusCode = 400;
            outcome = "ERROR";
            errorMsg = e.getMessage();
            throw e;
        } catch (RuntimeException e) {
            statusCode = 500;
            outcome = "ERROR";
            errorMsg = e.getMessage();
            throw e;
        } finally {
            long durationMs = System.currentTimeMillis() - startMs;
            monitorService.recordCall(
                    traceId, apiId, apiName, apiPath, callerAppId, callerAppName,
                    actualMethod, statusCode, outcome, durationMs, rowCount,
                    hitCache, isMock, clientIp, errorMsg
            );
        }
    }

    // ==================== 执行引擎（SEMANTIC 向导 / SQL 动态脚本 + 单接口 TTL 缓存） ====================

    @SuppressWarnings("unchecked")
    private Map<String, Object> executeApiDefinition(
            Map<String, Object> api,
            Map<String, Object> rawInput,
            String userRole,
            String userRegion,
            boolean isTestMode,
            String callerAppName) {
        long start = System.currentTimeMillis();
        String traceId = "ds_" + UUID.randomUUID().toString().substring(0, 8);
        String apiId = str(api.get("apiId"));
        Map<String, Object> config = api.get("config") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();

        int defaultPageSize = toInt(config.get("defaultPageSize"), 20);
        int maxPageSize = Math.max(1, Math.min(toInt(config.get("maxPageSize"), 500), 2000));
        int pageNo = Math.max(1, toInt(rawInput.get("pageNo"), 1));
        int pageSize = Math.max(1, Math.min(toInt(rawInput.get("pageSize"), defaultPageSize), maxPageSize));

        List<Map<String, Object>> paramDefs = config.get("params") instanceof List<?> list
                ? (List<Map<String, Object>>) list : List.of();
        Map<String, Object> resolvedParams = resolveAndValidateParams(paramDefs, rawInput);
        Map<String, String> paramTypes = new HashMap<>();
        for (Map<String, Object> p : paramDefs) {
            paramTypes.put(str(p.get("name")), str(p.get("type")).toUpperCase(Locale.ROOT));
        }

        boolean cacheEnabled = config.get("cacheEnabled") == null || Boolean.parseBoolean(String.valueOf(config.get("cacheEnabled")));
        int cacheTtlSec = Math.max(0, toInt(config.get("cacheTtlSec"), 60));
        boolean useCache = !isTestMode && cacheEnabled && cacheTtlSec > 0;
        String cacheKey = useCache ? buildCacheKey(apiId, userRole, userRegion, pageNo, pageSize, resolvedParams) : null;

        String sourceMode = str(api.get("sourceMode"));
        String compiledSql;
        String hitPreAgg = null;
        List<Map<String, Object>> allRows;
        int total;
        boolean hitCache = false;

        DataServiceGovernanceHelper.CachedApiResult cached = useCache ? governance.getCache(cacheKey) : null;
        if (cached != null) {
            allRows = cached.rows();
            total = cached.total();
            compiledSql = cached.compiledSql();
            hitPreAgg = cached.hitPreAgg();
            hitCache = true;
        } else {
            if ("SQL".equalsIgnoreCase(sourceMode)) {
                String sqlTemplate = str(api.get("sqlTemplate"));
                validateReadOnlySql(sqlTemplate);
                String renderedSql = renderDynamicSql(sqlTemplate, resolvedParams, paramTypes);
                int offset = (pageNo - 1) * pageSize;
                compiledSql = "SELECT * FROM (" + stripTrailingSemicolon(renderedSql) + ") AS _api_sub LIMIT " + pageSize + " OFFSET " + offset;
                String countSql = "SELECT COUNT(*) AS cnt FROM (" + stripTrailingSemicolon(renderedSql) + ") AS _api_cnt";
                if (duckDbQueryEngine != null) {
                    List<Map<String, Object>> cntRows = duckDbQueryEngine.executeQuery(traceId + "_cnt", countSql);
                    total = cntRows.isEmpty() ? 0 : toInt(cntRows.get(0).get("cnt"), 0);
                    allRows = duckDbQueryEngine.executeQuery(traceId, compiledSql);
                } else {
                    allRows = List.of();
                    total = 0;
                }
            } else {
                if (sqlCompiler == null || duckDbQueryEngine == null) {
                    compiledSql = "-- semantic engine unavailable in standalone unit test";
                    allRows = List.of();
                    total = 0;
                } else {
                    MetricQueryRequest req = new MetricQueryRequest();
                    req.setModelCode(str(api.get("modelCode")));
                    List<String> metrics = toStringList(config.get("metrics"));
                    List<String> dims = toStringList(config.get("dimensions"));
                    req.setMetrics(metrics);
                    req.setDimensions(dims);
                    if (!str(resolvedParams.get("startDate")).isBlank()) req.setStartDate(str(resolvedParams.get("startDate")));
                    if (!str(resolvedParams.get("endDate")).isBlank()) req.setEndDate(str(resolvedParams.get("endDate")));
                    if (!str(resolvedParams.get("dateRangePreset")).isBlank()) req.setDateRangePreset(str(resolvedParams.get("dateRangePreset")));

                    Map<String, String> filters = new LinkedHashMap<>();
                    for (Map.Entry<String, Object> e : resolvedParams.entrySet()) {
                        String k = e.getKey();
                        if (Set.of("startDate", "endDate", "dateRangePreset", "pageNo", "pageSize", "viewerRole").contains(k)) continue;
                        String v = str(e.getValue());
                        if (!v.isBlank()) filters.put(k, v);
                    }
                    req.setFilters(filters);
                    req.setLimit(maxPageSize);

                    Map<String, String> userAttrs = new HashMap<>();
                    if (userRegion != null && !userRegion.isBlank()) {
                        userAttrs.put("region", decodeHeader(userRegion));
                    }
                    CompiledQuery compiled = sqlCompiler.compileQuery(req, userRole, userAttrs);
                    compiledSql = compiled.sql();
                    hitPreAgg = compiled.hitPreAgg();
                    List<Map<String, Object>> fullRows = duckDbQueryEngine.executeQuery(traceId, compiledSql);
                    total = fullRows.size();
                    int fromIdx = Math.min((pageNo - 1) * pageSize, total);
                    int toIdx = Math.min(fromIdx + pageSize, total);
                    allRows = fullRows.subList(fromIdx, toIdx);
                }
            }
            if (useCache) {
                governance.putCache(cacheKey, allRows, total, compiledSql, hitPreAgg, cacheTtlSec);
            }
        }

        long durationMs = System.currentTimeMillis() - start;
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("durationMs", durationMs);
        meta.put("hitPreAgg", hitPreAgg);
        meta.put("compiledSql", compiledSql);
        meta.put("sourceMode", sourceMode);
        meta.put("testMode", isTestMode);
        meta.put("hitCache", hitCache);
        meta.put("cacheTtlSec", cacheEnabled ? cacheTtlSec : 0);
        meta.put("appName", callerAppName);
        meta.put("effectiveRole", userRole == null ? "" : userRole);
        meta.put("effectiveRegion", userRegion == null ? "" : decodeHeader(userRegion));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("apiId", api.get("apiId"));
        payload.put("apiPath", api.get("apiPath"));
        payload.put("versionNo", api.get("versionNo"));
        payload.put("pageNo", pageNo);
        payload.put("pageSize", pageSize);
        payload.put("total", total);
        payload.put("rows", allRows);
        payload.put("meta", meta);
        return ok(traceId, payload);
    }

    private String buildCacheKey(String apiId, String role, String region, int pageNo, int pageSize, Map<String, Object> params) {
        TreeMap<String, String> sorted = new TreeMap<>();
        if (params != null) {
            params.forEach((k, v) -> sorted.put(k, v == null ? "" : String.valueOf(v)));
        }
        return apiId + "|" + str(role) + "|" + str(region) + "|" + pageNo + "|" + pageSize + "|" + sorted;
    }

    private String extractClientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        return request.getRemoteAddr() == null ? "127.0.0.1" : request.getRemoteAddr();
    }

    // ==================== SQL 安全校验与动态模板渲染（包级可见便于单测） ====================

    public void validateReadOnlySql(String sql) {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("SQL 脚本不能为空");
        }
        String stripped = sql.trim();
        String upper = stripped.toUpperCase(Locale.ROOT);
        if (!upper.startsWith("SELECT") && !upper.startsWith("WITH")) {
            throw new IllegalArgumentException("数据服务 SQL 仅允许只读 SELECT / WITH 查询");
        }
        if (FORBIDDEN_SQL_PATTERN.matcher(stripped).find()) {
            throw new IllegalArgumentException("检测到禁止的写操作或系统关键字，数据服务仅支持只读查询");
        }
        if (stripped.replaceFirst(";\\s*$", "").contains(";")) {
            throw new IllegalArgumentException("数据服务 SQL 不允许包含多条语句");
        }
    }

    public String renderDynamicSql(String template, Map<String, Object> params, Map<String, String> paramTypes) {
        Matcher blockMatcher = OPTIONAL_BLOCK_PATTERN.matcher(template);
        StringBuffer sb = new StringBuffer();
        while (blockMatcher.find()) {
            String blockContent = blockMatcher.group(1);
            Set<String> blockParams = extractParamNames(blockContent);
            boolean allPresent = !blockParams.isEmpty();
            for (String p : blockParams) {
                Object v = params.get(p);
                if (v == null || String.valueOf(v).isBlank()) {
                    allPresent = false;
                    break;
                }
            }
            blockMatcher.appendReplacement(sb, Matcher.quoteReplacement(allPresent ? blockContent : ""));
        }
        blockMatcher.appendTail(sb);

        Matcher paramMatcher = PARAM_PATTERN.matcher(sb.toString());
        StringBuffer finalSql = new StringBuffer();
        while (paramMatcher.find()) {
            String name = paramMatcher.group(1) != null ? paramMatcher.group(1) : paramMatcher.group(2);
            Object val = params.get(name);
            String type = paramTypes.getOrDefault(name, "STRING");
            String literal = formatSqlLiteral(name, val, type);
            paramMatcher.appendReplacement(finalSql, Matcher.quoteReplacement(literal));
        }
        paramMatcher.appendTail(finalSql);
        return finalSql.toString();
    }

    private String formatSqlLiteral(String name, Object val, String type) {
        if (val == null || String.valueOf(val).isBlank()) {
            return "NULL";
        }
        String raw = String.valueOf(val).trim();
        if ("NUMBER".equalsIgnoreCase(type)) {
            if (!raw.matches("^-?\\d+(\\.\\d+)?$")) {
                throw new IllegalArgumentException("参数 " + name + " 必须为数字类型，当前值: " + raw);
            }
            return raw;
        }
        if ("BOOLEAN".equalsIgnoreCase(type)) {
            if (!"true".equalsIgnoreCase(raw) && !"false".equalsIgnoreCase(raw)) {
                throw new IllegalArgumentException("参数 " + name + " 必须为布尔类型 (true/false)");
            }
            return raw.toUpperCase(Locale.ROOT);
        }
        return "'" + raw.replace("'", "''") + "'";
    }

    private Map<String, Object> resolveAndValidateParams(List<Map<String, Object>> defs, Map<String, Object> rawInput) {
        Map<String, Object> resolved = new LinkedHashMap<>();
        if (rawInput != null) resolved.putAll(rawInput);
        for (Map<String, Object> d : defs) {
            String name = str(d.get("name"));
            if (name.isBlank()) continue;
            Object val = resolved.get(name);
            boolean empty = val == null || String.valueOf(val).isBlank();
            if (empty) {
                Object defVal = d.get("defaultValue");
                if (defVal != null && !String.valueOf(defVal).isBlank()) {
                    resolved.put(name, defVal);
                    empty = false;
                }
            }
            if (empty && Boolean.TRUE.equals(d.get("required"))) {
                throw new IllegalArgumentException("缺少必填参数: " + name);
            }
            if (!empty) {
                String type = str(d.get("type")).toUpperCase(Locale.ROOT);
                String sVal = String.valueOf(resolved.get(name)).trim();
                if ("NUMBER".equals(type) && !sVal.matches("^-?\\d+(\\.\\d+)?$")) {
                    throw new IllegalArgumentException("参数 " + name + " 格式错误，期望数字");
                }
                if ("DATE".equals(type) && !sVal.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
                    throw new IllegalArgumentException("参数 " + name + " 格式错误，期望日期 YYYY-MM-DD");
                }
            }
        }
        return resolved;
    }

    public Set<String> extractParamNames(String sql) {
        Set<String> names = new LinkedHashSet<>();
        Matcher m = PARAM_PATTERN.matcher(sql == null ? "" : sql);
        while (m.find()) {
            String n = m.group(1) != null ? m.group(1) : m.group(2);
            if (n != null && !n.isBlank()) names.add(n);
        }
        return names;
    }

    private boolean isParamInsideOptionalBlock(String sql, String paramName) {
        Matcher bm = OPTIONAL_BLOCK_PATTERN.matcher(sql == null ? "" : sql);
        while (bm.find()) {
            if (extractParamNames(bm.group(1)).contains(paramName)) return true;
        }
        return false;
    }

    private String inferParamType(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("date")) return "DATE";
        if (lower.contains("min") || lower.contains("max") || lower.contains("amount")
                || lower.contains("count") || lower.contains("limit") || lower.contains("num")) return "NUMBER";
        return "STRING";
    }

    private Map<String, Object> requireApiRow(String apiId) {
        List<Map<String, Object>> rows = metaJdbc.queryForList(
                "SELECT * FROM dmp_data_api WHERE api_id = ?", apiId);
        if (rows.isEmpty()) {
            throw new java.util.NoSuchElementException("API 不存在: " + apiId);
        }
        return rows.get(0);
    }

    private Map<String, Object> requireAppRow(String appId) {
        List<Map<String, Object>> rows = metaJdbc.queryForList(
                "SELECT * FROM dmp_data_api_app WHERE app_id = ?", appId);
        if (rows.isEmpty()) {
            throw new java.util.NoSuchElementException("调用方应用不存在: " + appId);
        }
        return rows.get(0);
    }

    private Map<String, Object> hydrateRow(Map<String, Object> r) {
        String apiId = str(r.get("api_id"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("apiId", apiId);
        m.put("apiCode", r.get("api_code"));
        m.put("apiName", r.get("api_name"));
        m.put("groupName", r.get("group_name"));
        m.put("apiPath", r.get("api_path"));
        m.put("openUrl", "/api/open" + r.get("api_path"));
        m.put("httpMethod", r.get("http_method"));
        m.put("sourceMode", r.get("source_mode"));
        m.put("modelCode", r.get("model_code") == null ? "" : String.valueOf(r.get("model_code")));
        m.put("sqlTemplate", r.get("sql_template") == null ? "" : String.valueOf(r.get("sql_template")));
        m.put("status", r.get("status"));
        m.put("versionNo", r.get("version_no") instanceof Number n ? n.intValue() : 1);
        m.put("description", r.get("description") == null ? "" : String.valueOf(r.get("description")));
        m.put("owner", r.get("owner") == null ? "data_team" : String.valueOf(r.get("owner")));
        m.put("updatedAt", r.get("updated_at") == null ? "" : String.valueOf(r.get("updated_at")));

        String rawCfg = r.get("config_json") == null ? "{}" : String.valueOf(r.get("config_json"));
        Map<String, Object> cfg = new LinkedHashMap<>();
        try {
            Map<String, Object> parsed = objectMapper.readValue(rawCfg, new TypeReference<>() {});
            cfg.putAll(parsed);
        } catch (Exception ignored) {
        }
        cfg.putIfAbsent("authMode", "APP_KEY");
        cfg.putIfAbsent("qpsLimit", 30);
        cfg.putIfAbsent("cacheEnabled", true);
        cfg.putIfAbsent("cacheTtlSec", 60);
        cfg.putIfAbsent("mockEnabled", false);
        cfg.putIfAbsent("mockData", "");
        m.put("config", cfg);

        Integer grantCnt = 0;
        try {
            grantCnt = metaJdbc.queryForObject(
                    "SELECT COUNT(*) FROM dmp_data_api_grant WHERE api_id = ?", Integer.class, apiId);
        } catch (Exception ignored) {
        }
        m.put("grantedAppCount", grantCnt == null ? 0 : grantCnt);
        m.put("cachedEntries", governance.countCacheByApi(apiId));
        return m;
    }

    private Map<String, Object> hydrateAppRow(Map<String, Object> r) {
        String appId = str(r.get("app_id"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("appId", appId);
        m.put("appName", r.get("app_name"));
        m.put("appKey", r.get("app_key"));
        m.put("appSecret", r.get("app_secret"));
        m.put("boundRole", r.get("bound_role"));
        m.put("boundRegion", r.get("bound_region") == null ? "" : String.valueOf(r.get("bound_region")));
        m.put("qpsLimit", r.get("qps_limit") instanceof Number n ? n.intValue() : 20);
        m.put("dailyQuota", r.get("daily_quota") instanceof Number n ? n.intValue() : 50000);
        m.put("todayUsage", governance.getTodayUsage(appId));
        m.put("ipWhitelist", r.get("ip_whitelist") == null ? "" : String.valueOf(r.get("ip_whitelist")));
        m.put("status", r.get("status"));
        m.put("description", r.get("description") == null ? "" : String.valueOf(r.get("description")));
        m.put("updatedAt", r.get("updated_at") == null ? "" : String.valueOf(r.get("updated_at")));
        Integer grantCnt = 0;
        try {
            grantCnt = metaJdbc.queryForObject(
                    "SELECT COUNT(*) FROM dmp_data_api_grant WHERE app_id = ?", Integer.class, appId);
        } catch (Exception ignored) {
        }
        m.put("grantedApiCount", grantCnt == null ? 0 : grantCnt);
        return m;
    }

    private String randomHex(int byteLen) {
        byte[] bytes = new byte[byteLen];
        SECURE_RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes).substring(0, byteLen);
    }

    private String normalizeApiPath(String raw) {
        String p = raw == null ? "" : raw.trim().replaceAll("\\s+", "");
        p = p.replaceFirst("^/api/open", "");
        if (!p.startsWith("/")) p = "/" + p;
        p = p.replaceAll("/+", "/");
        if (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }

    private String normalizeHttpMethod(String raw) {
        if ("GET".equalsIgnoreCase(raw)) return "GET";
        if ("POST".equalsIgnoreCase(raw)) return "POST";
        return "BOTH";
    }

    private String normalizeStatus(String raw) {
        if ("PUBLISHED".equalsIgnoreCase(raw)) return "PUBLISHED";
        if ("OFFLINE".equalsIgnoreCase(raw)) return "OFFLINE";
        return "DRAFT";
    }

    private String stripTrailingSemicolon(String sql) {
        return sql == null ? "" : sql.trim().replaceFirst(";\\s*$", "");
    }

    private List<String> toStringList(Object obj) {
        List<String> out = new ArrayList<>();
        if (obj instanceof List<?> list) {
            for (Object o : list) {
                if (o != null && !String.valueOf(o).isBlank()) out.add(String.valueOf(o));
            }
        }
        return out;
    }

    private int toInt(Object val, int fallback) {
        if (val == null) return fallback;
        try {
            return Integer.parseInt(String.valueOf(val).trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private String nowStr() {
        return LocalDateTime.now().format(TS_FMT);
    }

    private String decodeHeader(String val) {
        try {
            return URLDecoder.decode(val, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return val;
        }
    }

    private Map<String, Object> ok(Object data) {
        return ok("ds_" + UUID.randomUUID().toString().substring(0, 8), data);
    }

    private Map<String, Object> ok(String traceId, Object data) {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("code", "OK");
        res.put("message", "success");
        res.put("trace_id", traceId);
        res.put("data", data);
        return res;
    }
}
