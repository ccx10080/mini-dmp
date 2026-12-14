package com.minidmp.api;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.minidmp.config.HazelcastConfig;
import com.minidmp.engine.DuckDbQueryEngine;
import com.minidmp.semantic.ConformedDimensionService;
import com.minidmp.semantic.SemanticSqlCompiler;
import com.minidmp.semantic.model.CompiledQuery;
import com.minidmp.semantic.model.DrillAcrossQueryRequest;
import com.minidmp.semantic.model.MetricQueryRequest;
import jakarta.annotation.PreDestroy;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 统一数据服务网关：面向 mini-bi 及第三方 BI 提供模型树元数据发现、指标语义查询与性能审计统计 API。
 */
@RestController
@RequestMapping("/api/v1")
public class BiDataServiceController {

    private static final Logger log = LoggerFactory.getLogger(BiDataServiceController.class);

    private final JdbcTemplate metaJdbc;
    private final SemanticSqlCompiler sqlCompiler;
    private final DuckDbQueryEngine duckDbQueryEngine;
    private final HazelcastInstance hazelcastInstance;
    private final ConformedDimensionService conformedDimensionService;
    private final ExecutorService auditExecutor = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(4096),
            r -> {
                Thread t = new Thread(r, "dmp-query-audit-writer");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.DiscardOldestPolicy()
    );

    public BiDataServiceController(JdbcTemplate metaJdbc,
                                   SemanticSqlCompiler sqlCompiler,
                                   DuckDbQueryEngine duckDbQueryEngine,
                                   HazelcastInstance hazelcastInstance,
                                   ConformedDimensionService conformedDimensionService) {
        this.metaJdbc = metaJdbc;
        this.sqlCompiler = sqlCompiler;
        this.duckDbQueryEngine = duckDbQueryEngine;
        this.hazelcastInstance = hazelcastInstance;
        this.conformedDimensionService = conformedDimensionService;
    }

    @PreDestroy
    public void shutdownAuditExecutor() {
        auditExecutor.shutdown();
    }

    /**
     * 获取语义模型列表（内嵌维度树、指标口径与最新更新时间，供 mini-bi 一次请求渲染左侧字段树与悬浮口径）。
     */
    @GetMapping("/catalog/datasets")
    public Map<String, Object> listDatasets() {
        List<Map<String, Object>> models = metaJdbc.queryForList(
                "SELECT m.model_code, m.model_name, m.domain_code, m.time_column, m.default_filter, m.status, m.owner, t.last_sync_at " +
                "FROM dmp_semantic_model m LEFT JOIN dmp_table_asset t ON m.primary_table_id = t.id " +
                "WHERE m.status = 'published' ORDER BY m.id ASC");

        List<Map<String, Object>> enriched = new ArrayList<>();
        for (Map<String, Object> m : models) {
            Map<String, Object> item = new LinkedHashMap<>(m);
            String modelCode = String.valueOf(m.get("model_code"));
            item.put("dimensions", metaJdbc.queryForList(
                    "SELECT dim_code, dim_name, conformed_code, data_type, is_time_dim, hierarchy_cfg, granularities, folder, description " +
                    "FROM dmp_dimension WHERE model_code = ? ORDER BY id ASC", modelCode));
            item.put("metrics", metaJdbc.queryForList(
                    "SELECT metric_code, metric_name, metric_type, unit, format_pattern, biz_caliber, biz_owner, tech_owner, current_version " +
                    "FROM dmp_metric_definition WHERE model_code = ? AND status = 'published' ORDER BY id ASC", modelCode));
            enriched.add(item);
        }
        return ok(Map.of("items", enriched));
    }

    @GetMapping("/catalog/metrics")
    public Map<String, Object> listMetrics(@RequestParam(required = false) String modelCode) {
        List<Map<String, Object>> metrics = (modelCode == null || modelCode.isBlank())
                ? metaJdbc.queryForList(
                "SELECT metric_code, metric_name, metric_type, model_code, unit, format_pattern, biz_caliber, biz_owner, current_version FROM dmp_metric_definition WHERE status = 'published'")
                : metaJdbc.queryForList(
                "SELECT metric_code, metric_name, metric_type, model_code, unit, format_pattern, biz_caliber, biz_owner, current_version FROM dmp_metric_definition WHERE status = 'published' AND model_code = ?",
                modelCode);
        return ok(Map.of("items", metrics));
    }

    @PostMapping("/metrics/query")
    public Map<String, Object> queryMetrics(
            @Valid @RequestBody MetricQueryRequest request,
            @RequestHeader(value = "X-Client-Id", defaultValue = "mini-bi-web") String clientId,
            @RequestHeader(value = "X-Trace-Id", required = false) String clientTraceId,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Role", required = false) String userRole,
            @RequestHeader(value = "X-User-Region", required = false) String userRegion) {

        long start = System.currentTimeMillis();
        String traceId = (clientTraceId != null && clientTraceId.matches("^[a-zA-Z0-9_-]{4,64}$")) 
                ? clientTraceId 
                : "tr_" + UUID.randomUUID().toString().substring(0, 8);

        Map<String, String> userAttrs = new HashMap<>();
        if (userId != null) userAttrs.put("userId", decodeHeader(userId));
        if (userRegion != null) userAttrs.put("region", decodeHeader(userRegion));

        CompiledQuery compiled = sqlCompiler.compileQuery(request, userRole, userAttrs);
        String compiledSql = compiled.sql();
        String hitPreAgg = compiled.hitPreAgg();

        IMap<String, List<Map<String, Object>>> cache = hazelcastInstance.getMap(HazelcastConfig.METRIC_QUERY_CACHE);
        String cacheKey = buildCacheKey(request.getModelCode(), userRole, userAttrs.get("region"), compiledSql);
        boolean hitCache = false;
        List<Map<String, Object>> rows;

        if (Boolean.TRUE.equals(request.getUseCache()) && cache.containsKey(cacheKey)) {
            rows = cache.get(cacheKey);
            hitCache = true;
        } else {
            rows = duckDbQueryEngine.executeQuery(traceId, compiledSql);
            if (Boolean.TRUE.equals(request.getUseCache())) {
                cache.put(cacheKey, rows);
            }
        }

        long durationMs = System.currentTimeMillis() - start;
        final String reqModel = request.getModelCode();
        final String reqMetrics = String.valueOf(request.getMetrics());
        final String reqDims = String.valueOf(request.getDimensions());
        final int rowCount = rows.size();
        final boolean finalHitCache = hitCache;
        auditExecutor.execute(() -> {
            try {
                metaJdbc.update(
                        "INSERT INTO dmp_query_audit_log (trace_id, client_id, user_id, protocol, model_code, requested_metrics, requested_dims, compiled_sql, hit_pre_agg, hit_cache, row_count, duration_ms, status) " +
                        "VALUES (?, ?, ?, 'REST', ?, ?, ?, ?, ?, ?, ?, ?, 'SUCCESS')",
                        traceId, clientId, userId, reqModel, reqMetrics, reqDims,
                        compiledSql, hitPreAgg, finalHitCache, rowCount, durationMs);
            } catch (Exception e) {
                log.warn("Async query audit log write failed for {}: {}", traceId, e.getMessage());
            }
        });

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("rowCount", rows.size());
        meta.put("hitCache", hitCache);
        meta.put("hitPreAgg", hitPreAgg);
        meta.put("durationMs", durationMs);
        meta.put("compiledSql", compiledSql);
        meta.put("prunedJoins", compiled.prunedJoins() == null ? List.of() : compiled.prunedJoins());
        meta.put("warnings", compiled.warnings() == null ? List.of() : compiled.warnings());

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("rows", rows);
        payload.put("meta", meta);
        return ok(traceId, payload);
    }

    /**
     * 查询性能与缓存命中率审计统计（支持 P95 耗时、Hazelcast 缓存命中率、DWS 预聚合命中率监控）。
     */
    @GetMapping("/audit/stats")
    public Map<String, Object> auditStats() {
        List<Map<String, Object>> logs = metaJdbc.queryForList(
                "SELECT duration_ms, hit_cache, hit_pre_agg FROM dmp_query_audit_log ORDER BY created_at DESC LIMIT 1000");

        int total = logs.size();
        long cacheHits = 0;
        long preAggHits = 0;
        long sumMs = 0;
        List<Integer> durations = new ArrayList<>(total);

        for (Map<String, Object> row : logs) {
            int ms = row.get("duration_ms") instanceof Number n ? n.intValue() : 0;
            durations.add(ms);
            sumMs += ms;
            if (Boolean.TRUE.equals(row.get("hit_cache"))) cacheHits++;
            if (row.get("hit_pre_agg") != null && !String.valueOf(row.get("hit_pre_agg")).isBlank()) preAggHits++;
        }

        Collections.sort(durations);
        int p95Ms = total == 0 ? 0 : durations.get(Math.min((int) Math.ceil(total * 0.95) - 1, total - 1));
        double avgMs = total == 0 ? 0.0 : Math.round((sumMs * 100.0) / total) / 100.0;
        double cacheHitRate = total == 0 ? 0.0 : Math.round((cacheHits * 10000.0) / total) / 100.0;
        double preAggHitRate = total == 0 ? 0.0 : Math.round((preAggHits * 10000.0) / total) / 100.0;

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalQueries", total);
        stats.put("cacheHitRate", cacheHitRate);
        stats.put("preAggHitRate", preAggHitRate);
        stats.put("avgDurationMs", avgMs);
        stats.put("p95DurationMs", p95Ms);
        stats.put("cacheEntries", hazelcastInstance.getMap(HazelcastConfig.METRIC_QUERY_CACHE).size());
        return ok(stats);
    }

    @GetMapping("/audit/logs")
    public Map<String, Object> auditLogs(@RequestParam(defaultValue = "30") int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        return ok(Map.of("items", metaJdbc.queryForList(
                "SELECT trace_id, client_id, user_id, model_code, requested_metrics, hit_pre_agg, hit_cache, row_count, duration_ms, status, created_at " +
                "FROM dmp_query_audit_log ORDER BY created_at DESC LIMIT ?", safeLimit)));
    }

    /**
     * 高速流式导出接口（支持 NDJSON / CSV 零堆积流式传输，适合大批量数据导出与下游消费）。
     */
    @PostMapping("/metrics/query/stream")
    public org.springframework.http.ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> streamMetrics(
            @Valid @RequestBody MetricQueryRequest request,
            @RequestParam(defaultValue = "ndjson") String format,
            @RequestHeader(value = "X-User-Role", required = false) String userRole,
            @RequestHeader(value = "X-User-Region", required = false) String userRegion) {

        Map<String, String> userAttrs = new HashMap<>();
        if (userRegion != null) userAttrs.put("region", decodeHeader(userRegion));

        CompiledQuery compiled = sqlCompiler.compileQuery(request, userRole, userAttrs);
        boolean isCsv = "csv".equalsIgnoreCase(format);

        org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody stream = out ->
                duckDbQueryEngine.streamQueryToOutput(compiled.sql(), isCsv, out);

        String contentType = isCsv ? "text/csv; charset=UTF-8" : "application/x-ndjson; charset=UTF-8";
        String disposition = isCsv ? "attachment; filename=\"" + request.getModelCode() + "_export.csv\"" : "inline";
        return org.springframework.http.ResponseEntity.ok()
                .header("Content-Type", contentType)
                .header("Content-Disposition", disposition)
                .body(stream);
    }

    /**
     * M6.1 维度候选值级联查询接口（支持带入已有筛选上下文联动过滤、关键词模糊搜索与 RLS/CLS 隔离）。
     */
    @PostMapping("/catalog/dimensions/values")
    public Map<String, Object> queryDimensionValues(
            @RequestBody DimensionValuesRequest request,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Role", required = false) String userRole,
            @RequestHeader(value = "X-User-Region", required = false) String userRegion) {
        if (request == null || request.getModelCode() == null || request.getModelCode().isBlank()
                || request.getDimCode() == null || request.getDimCode().isBlank()) {
            throw new IllegalArgumentException("modelCode 与 dimCode 不能为空");
        }
        Map<String, String> userAttrs = new HashMap<>();
        if (userId != null) userAttrs.put("userId", decodeHeader(userId));
        if (userRegion != null) userAttrs.put("region", decodeHeader(userRegion));

        MetricQueryRequest ctx = new MetricQueryRequest();
        ctx.setModelCode(request.getModelCode());
        ctx.setStartDate(request.getStartDate());
        ctx.setEndDate(request.getEndDate());
        ctx.setDateRangePreset(request.getDateRangePreset());
        ctx.setFilters(request.getFilters());
        ctx.setFilterTree(request.getFilterTree());

        int limit = request.getLimit() == null ? 50 : request.getLimit();
        String sql = sqlCompiler.compileDimensionValuesSql(
                request.getModelCode(), request.getDimCode(), ctx,
                request.getKeyword(), limit, userRole, userAttrs, LocalDate.now());
        List<Map<String, Object>> rows = duckDbQueryEngine.executeQuery(sql);
        List<Object> values = rows.stream().map(r -> r.get("val")).toList();
        return ok(Map.of("items", values, "compiledSql", sql));
    }

    /**
     * M6.2 单元格明细穿透接口（透视表点击单元格穿透底层明细，严格套用 RLS 行级过滤与 CLS 列级脱敏）。
     */
    @PostMapping("/metrics/drillthrough")
    public Map<String, Object> drillthroughMetrics(
            @RequestBody MetricQueryRequest request,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Role", required = false) String userRole,
            @RequestHeader(value = "X-User-Region", required = false) String userRegion) {
        if (request == null || request.getModelCode() == null || request.getModelCode().isBlank()) {
            throw new IllegalArgumentException("modelCode 不能为空");
        }
        long start = System.currentTimeMillis();
        String traceId = "tr_" + UUID.randomUUID().toString().substring(0, 8);

        Map<String, String> userAttrs = new HashMap<>();
        if (userId != null) userAttrs.put("userId", decodeHeader(userId));
        if (userRegion != null) userAttrs.put("region", decodeHeader(userRegion));

        String compiledSql = sqlCompiler.compileDrillthroughSql(request, userRole, userAttrs, LocalDate.now());
        List<Map<String, Object>> rows = duckDbQueryEngine.executeQuery(compiledSql);
        long durationMs = System.currentTimeMillis() - start;

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("rowCount", rows.size());
        meta.put("durationMs", durationMs);
        meta.put("compiledSql", compiledSql);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("rows", rows);
        payload.put("meta", meta);
        return ok(traceId, payload);
    }

    /**
     * M6.3 慢查询中止接口：按 traceId 取消正在执行的 DuckDB Statement 并释放计算资源。
     */
    /**
     * 跨模型指标 Drill-Across 联合查询接口：按全局一致性维度对齐多个语义模型的指标，动态拼出逻辑宽表。
     */
    @PostMapping("/metrics/drill-across")
    public Map<String, Object> drillAcrossMetrics(
            @RequestBody DrillAcrossQueryRequest request,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Role", required = false) String userRole,
            @RequestHeader(value = "X-User-Region", required = false) String userRegion) {
        String traceId = "tr_" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, String> userAttrs = new HashMap<>();
        if (userId != null) userAttrs.put("userId", decodeHeader(userId));
        if (userRegion != null) userAttrs.put("region", decodeHeader(userRegion));
        return ok(traceId, conformedDimensionService.executeDrillAcross(request, userRole, userAttrs));
    }

    @PostMapping("/metrics/query/{traceId}/cancel")
    public Map<String, Object> cancelMetricQuery(@org.springframework.web.bind.annotation.PathVariable String traceId) {
        boolean cancelled = duckDbQueryEngine.cancelQuery(traceId);
        return ok(Map.of("traceId", traceId, "cancelled", cancelled, "activeQueries", duckDbQueryEngine.activeQueryCount()));
    }

    public static class DimensionValuesRequest {
        private String modelCode;
        private String dimCode;
        private String keyword;
        private Integer limit = 50;
        private String startDate;
        private String endDate;
        private String dateRangePreset;
        private Map<String, String> filters;
        private MetricQueryRequest.FilterNode filterTree;

        public String getModelCode() { return modelCode; }
        public void setModelCode(String modelCode) { this.modelCode = modelCode; }
        public String getDimCode() { return dimCode; }
        public void setDimCode(String dimCode) { this.dimCode = dimCode; }
        public String getKeyword() { return keyword; }
        public void setKeyword(String keyword) { this.keyword = keyword; }
        public Integer getLimit() { return limit; }
        public void setLimit(Integer limit) { this.limit = limit; }
        public String getStartDate() { return startDate; }
        public void setStartDate(String startDate) { this.startDate = startDate; }
        public String getEndDate() { return endDate; }
        public void setEndDate(String endDate) { this.endDate = endDate; }
        public String getDateRangePreset() { return dateRangePreset; }
        public void setDateRangePreset(String dateRangePreset) { this.dateRangePreset = dateRangePreset; }
        public Map<String, String> getFilters() { return filters; }
        public void setFilters(Map<String, String> filters) { this.filters = filters; }
        public MetricQueryRequest.FilterNode getFilterTree() { return filterTree; }
        public void setFilterTree(MetricQueryRequest.FilterNode filterTree) { this.filterTree = filterTree; }
    }

    private String buildCacheKey(String modelCode, String userRole, String userRegion, String compiledSql) {
        String raw = (modelCode == null ? "" : modelCode) + "|"
                + (userRole == null ? "" : userRole) + "|"
                + (userRegion == null ? "" : userRegion) + "|"
                + compiledSql;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return "mq:" + HexFormat.of().formatHex(md.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return raw;
        }
    }

    private String decodeHeader(String val) {
        if (val == null || val.isBlank()) return val;
        try {
            return URLDecoder.decode(val, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return val;
        }
    }

    private Map<String, Object> ok(Object data) {
        return ok("tr_" + UUID.randomUUID().toString().substring(0, 8), data);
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
