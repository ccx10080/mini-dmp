package com.minidmp.report.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.report.core.ReportAsyncExportService;
import com.minidmp.report.core.ReportEngineService;
import com.minidmp.report.core.ReportSubscriptionService;
import com.minidmp.report.core.model.ReportCoreModels.EvaluatedGridPage;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.ReportSpec;
import com.minidmp.report.plugin.function.FunctionRegistry;
import com.minidmp.report.spi.ExportRenderer;
import com.minidmp.report.spi.ReportRepository;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 中国式报表 REST API 控制器（M1-M5 完整闭环）：
 * 支持模板持久化 CRUD、不可变版本发布与回滚、多 Sheet 实时渲染、
 * 发布态按查看人 RLS/CLS 渲染、原生 .xlsx/.pdf 导出、异步大表导出任务中心及定时推送订阅。
 */
@RestController
@RequestMapping("/api/v1/reports")
public class ReportController {

    private final ReportRepository repository;
    private final ReportEngineService engineService;
    private final ReportAsyncExportService asyncExportService;
    private final ReportSubscriptionService subscriptionService;
    private final FunctionRegistry functionRegistry;
    private final ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Autowired
    public ReportController(ReportRepository repository,
                            ReportEngineService engineService,
                            ReportAsyncExportService asyncExportService,
                            ReportSubscriptionService subscriptionService,
                            FunctionRegistry functionRegistry,
                            ObjectMapper objectMapper) {
        this.repository = repository;
        this.engineService = engineService;
        this.asyncExportService = asyncExportService;
        this.subscriptionService = subscriptionService;
        this.functionRegistry = functionRegistry;
        this.objectMapper = objectMapper;
    }

    public ReportController(ReportRepository repository,
                            ReportEngineService engineService,
                            FunctionRegistry functionRegistry,
                            ObjectMapper objectMapper) {
        this(repository, engineService, null, null, functionRegistry, objectMapper);
    }

    @GetMapping
    public Map<String, Object> listReports(@RequestParam(required = false) String keyword,
                                           @RequestParam(required = false) String status) {
        return ok(Map.of("items", repository.listAll(keyword, status)));
    }

    @GetMapping("/{reportId}")
    public Map<String, Object> getReport(@PathVariable String reportId) {
        Map<String, Object> detail = repository.findById(reportId)
                .orElseThrow(() -> new IllegalArgumentException("报表不存在: " + reportId));
        return ok(detail);
    }

    @PostMapping
    public Map<String, Object> saveDraft(@RequestBody Map<String, Object> body,
                                         @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String userId) {
        if (body == null) throw new IllegalArgumentException("请求体不能为空");
        return ok(repository.saveDraft(body, decodeHeader(userId)));
    }

    @DeleteMapping("/{reportId}")
    public Map<String, Object> deleteReport(@PathVariable String reportId) {
        boolean deleted = repository.deleteById(reportId);
        return ok(Map.of("reportId", reportId, "deleted", deleted));
    }

    @PostMapping("/{reportId}/publish")
    public Map<String, Object> publishReport(@PathVariable String reportId,
                                             @RequestBody(required = false) Map<String, Object> body,
                                             @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String userId) {
        String changeLog = body != null && body.get("changeLog") != null ? String.valueOf(body.get("changeLog")) : "";
        return ok(repository.publishVersion(reportId, changeLog, decodeHeader(userId)));
    }

    @GetMapping("/{reportId}/versions")
    public Map<String, Object> listVersions(@PathVariable String reportId) {
        return ok(Map.of("items", repository.listVersions(reportId)));
    }

    @PostMapping("/{reportId}/rollback/{versionNo}")
    public Map<String, Object> rollbackVersion(@PathVariable String reportId,
                                               @PathVariable int versionNo,
                                               @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String userId) {
        return ok(repository.rollbackToVersion(reportId, versionNo, decodeHeader(userId)));
    }

    /**
     * 设计态实时渲染（支持传入未保存的 specOverride，便于边改边看）。
     */
    @PostMapping("/{reportId}/render")
    public Map<String, Object> renderDraft(
            @PathVariable String reportId,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String userId,
            @RequestHeader(value = "X-User-Role", defaultValue = "admin") String userRole,
            @RequestHeader(value = "X-User-Region", required = false) String userRegion) {

        ReportSpec spec;
        if (body != null && body.get("specOverride") != null) {
            spec = objectMapper.convertValue(body.get("specOverride"), ReportSpec.class);
        } else {
            Map<String, Object> detail = repository.findById(reportId)
                    .orElseThrow(() -> new IllegalArgumentException("报表不存在: " + reportId));
            spec = objectMapper.convertValue(detail.get("spec"), ReportSpec.class);
        }

        Map<String, Object> params = extractParams(body);
        int sheetIndex = extractInt(body, "sheetIndex", 0);
        int pageNo = extractInt(body, "pageNo", 1);
        int pageSize = extractInt(body, "pageSize", 100);

        ReportExecContext ctx = buildContext(reportId, null, "DESIGN_PREVIEW", userId, userRole, userRegion);
        EvaluatedGridPage page = engineService.renderPage(spec, params, sheetIndex, pageNo, pageSize, ctx);
        return ok(ctx.getTraceId(), page);
    }

    /**
     * 发布态只读元信息（仅返回标题、参数定义和版本信息，不泄露底层 SQL 与设计细节）。
     */
    @GetMapping("/pub/{shortCode}")
    public Map<String, Object> getPublishedMeta(@PathVariable String shortCode) {
        Map<String, Object> pub = repository.findPublishedByShortCode(shortCode)
                .orElseThrow(() -> new IllegalArgumentException("发布报表不存在或尚未发布: " + shortCode));
        ReportSpec spec = objectMapper.convertValue(pub.get("spec"), ReportSpec.class);

        Map<String, Object> safe = new LinkedHashMap<>();
        safe.put("reportId", pub.get("reportId"));
        safe.put("shortCode", pub.get("shortCode"));
        safe.put("name", pub.get("name"));
        safe.put("orgName", pub.get("orgName"));
        safe.put("description", pub.get("description"));
        safe.put("publishedVersion", pub.get("publishedVersion"));
        safe.put("publishedBy", pub.get("publishedBy"));
        safe.put("publishedAt", pub.get("publishedAt"));
        safe.put("meta", spec.getMeta());
        safe.put("params", spec.getParams());
        safe.put("printConfig", spec.getPrintConfig());
        List<Map<String, Object>> sheetsMeta = new java.util.ArrayList<>();
        if (spec.getSheets() != null) {
            for (int i = 0; i < spec.getSheets().size(); i++) {
                var sh = spec.getSheets().get(i);
                sheetsMeta.add(Map.of(
                        "index", i,
                        "sheetId", sh.getSheetId() == null ? ("sheet_" + (i + 1)) : sh.getSheetId(),
                        "name", sh.getName() == null ? ("Sheet" + (i + 1)) : sh.getName()
                ));
            }
        }
        safe.put("sheets", sheetsMeta);
        return ok(safe);
    }

    /**
     * 发布态只读按权限渲染：强制读取不可变发布快照，严格按当前查看人角色执行 RLS/CLS。
     */
    @PostMapping("/pub/{shortCode}/render")
    public Map<String, Object> renderPublished(
            @PathVariable String shortCode,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-User-Id", defaultValue = "viewer") String userId,
            @RequestHeader(value = "X-User-Role", defaultValue = "analyst") String userRole,
            @RequestHeader(value = "X-User-Region", required = false) String userRegion) {

        Map<String, Object> pub = repository.findPublishedByShortCode(shortCode)
                .orElseThrow(() -> new IllegalArgumentException("发布报表不存在或尚未发布: " + shortCode));
        ReportSpec spec = objectMapper.convertValue(pub.get("spec"), ReportSpec.class);
        String reportId = String.valueOf(pub.get("reportId"));
        Integer ver = pub.get("publishedVersion") instanceof Number n ? n.intValue() : null;

        Map<String, Object> params = extractParams(body);
        int sheetIndex = extractInt(body, "sheetIndex", 0);
        int pageNo = extractInt(body, "pageNo", 1);
        int pageSize = extractInt(body, "pageSize", 100);

        ReportExecContext ctx = buildContext(reportId, ver, "PUBLISHED_VIEW", userId, userRole, userRegion);
        EvaluatedGridPage page = engineService.renderPage(spec, params, sheetIndex, pageNo, pageSize, ctx);
        return ok(ctx.getTraceId(), page);
    }

    /**
     * 设计态/草稿导出原生文件（默认 .xlsx）。
     */
    @PostMapping("/{reportId}/export")
    public ResponseEntity<StreamingResponseBody> exportDraft(
            @PathVariable String reportId,
            @RequestParam(defaultValue = "XLSX") String format,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String userId,
            @RequestHeader(value = "X-User-Role", defaultValue = "admin") String userRole,
            @RequestHeader(value = "X-User-Region", required = false) String userRegion) {

        String reportName;
        ReportSpec spec;
        if (body != null && body.get("specOverride") != null) {
            spec = objectMapper.convertValue(body.get("specOverride"), ReportSpec.class);
            reportName = spec.getMeta() != null && spec.getMeta().getTitle() != null ? spec.getMeta().getTitle() : reportId;
        } else {
            Map<String, Object> detail = repository.findById(reportId)
                    .orElseThrow(() -> new IllegalArgumentException("报表不存在: " + reportId));
            spec = objectMapper.convertValue(detail.get("spec"), ReportSpec.class);
            reportName = String.valueOf(detail.get("name"));
        }

        return buildExportResponse(reportId, null, reportName, spec, extractParams(body), format,
                "EXPORT_" + format.toUpperCase(), userId, userRole, userRegion);
    }

    /**
     * 发布态按查看人权限导出原生文件（默认 .xlsx）。
     */
    @PostMapping("/pub/{shortCode}/export")
    public ResponseEntity<StreamingResponseBody> exportPublished(
            @PathVariable String shortCode,
            @RequestParam(defaultValue = "XLSX") String format,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-User-Id", defaultValue = "viewer") String userId,
            @RequestHeader(value = "X-User-Role", defaultValue = "analyst") String userRole,
            @RequestHeader(value = "X-User-Region", required = false) String userRegion) {

        Map<String, Object> pub = repository.findPublishedByShortCode(shortCode)
                .orElseThrow(() -> new IllegalArgumentException("发布报表不存在或尚未发布: " + shortCode));
        ReportSpec spec = objectMapper.convertValue(pub.get("spec"), ReportSpec.class);
        String reportId = String.valueOf(pub.get("reportId"));
        Integer ver = pub.get("publishedVersion") instanceof Number n ? n.intValue() : null;
        String reportName = String.valueOf(pub.get("name"));

        return buildExportResponse(reportId, ver, reportName, spec, extractParams(body), format,
                "PUB_EXPORT_" + format.toUpperCase(), userId, userRole, userRegion);
    }

    @GetMapping("/{reportId}/audit-logs")
    public Map<String, Object> listAuditLogs(@PathVariable String reportId,
                                             @RequestParam(defaultValue = "30") int limit) {
        return ok(Map.of("items", repository.listExecLogs(reportId, limit)));
    }

    @GetMapping("/meta/functions")
    public Map<String, Object> listFunctions() {
        return ok(Map.of("items", functionRegistry.listMetadata()));
    }

    @GetMapping("/meta/plugins")
    public Map<String, Object> listPlugins() {
        Map<String, Object> summary = new LinkedHashMap<>(engineService.listPluginSummary());
        summary.put("functions", functionRegistry.listMetadata());
        return ok(summary);
    }

    // ==================== M5 异步大表导出任务中心 ====================

    @PostMapping("/{reportId}/exports")
    public Map<String, Object> submitAsyncExportDraft(
            @PathVariable String reportId,
            @RequestParam(defaultValue = "XLSX") String format,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String userId,
            @RequestHeader(value = "X-User-Role", defaultValue = "admin") String userRole,
            @RequestHeader(value = "X-User-Region", required = false) String userRegion) {

        String reportName;
        ReportSpec spec;
        if (body != null && body.get("specOverride") != null) {
            spec = objectMapper.convertValue(body.get("specOverride"), ReportSpec.class);
            reportName = spec.getMeta() != null && spec.getMeta().getTitle() != null ? spec.getMeta().getTitle() : reportId;
        } else {
            Map<String, Object> detail = repository.findById(reportId)
                    .orElseThrow(() -> new IllegalArgumentException("报表不存在: " + reportId));
            spec = objectMapper.convertValue(detail.get("spec"), ReportSpec.class);
            reportName = String.valueOf(detail.get("name"));
        }
        String fmt = (body != null && body.get("format") != null) ? String.valueOf(body.get("format")) : format;
        ReportExecContext ctx = buildContext(reportId, null, "ASYNC_EXPORT_" + fmt.toUpperCase(), userId, userRole, userRegion);
        return ok(ctx.getTraceId(), asyncExportService.submitExportTask(reportId, reportName, spec, extractParams(body), fmt, ctx));
    }

    @PostMapping("/pub/{shortCode}/exports")
    public Map<String, Object> submitAsyncExportPublished(
            @PathVariable String shortCode,
            @RequestParam(defaultValue = "XLSX") String format,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-User-Id", defaultValue = "viewer") String userId,
            @RequestHeader(value = "X-User-Role", defaultValue = "analyst") String userRole,
            @RequestHeader(value = "X-User-Region", required = false) String userRegion) {

        Map<String, Object> pub = repository.findPublishedByShortCode(shortCode)
                .orElseThrow(() -> new IllegalArgumentException("发布报表不存在或尚未发布: " + shortCode));
        ReportSpec spec = objectMapper.convertValue(pub.get("spec"), ReportSpec.class);
        String reportId = String.valueOf(pub.get("reportId"));
        Integer ver = pub.get("publishedVersion") instanceof Number n ? n.intValue() : null;
        String reportName = String.valueOf(pub.get("name"));
        String fmt = (body != null && body.get("format") != null) ? String.valueOf(body.get("format")) : format;
        ReportExecContext ctx = buildContext(reportId, ver, "PUB_ASYNC_EXPORT_" + fmt.toUpperCase(), userId, userRole, userRegion);
        return ok(ctx.getTraceId(), asyncExportService.submitExportTask(reportId, reportName, spec, extractParams(body), fmt, ctx));
    }

    @GetMapping("/exports")
    public Map<String, Object> listAsyncExports(@RequestParam(required = false) String reportId,
                                                @RequestParam(defaultValue = "30") int limit) {
        return ok(Map.of("items", asyncExportService.listTasks(reportId, limit)));
    }

    @GetMapping("/exports/{taskId}")
    public Map<String, Object> getAsyncExport(@PathVariable String taskId) {
        Map<String, Object> task = asyncExportService.getTask(taskId)
                .orElseThrow(() -> new IllegalArgumentException("导出任务不存在: " + taskId));
        return ok(task);
    }

    @GetMapping("/exports/{taskId}/download")
    public ResponseEntity<StreamingResponseBody> downloadAsyncExport(@PathVariable String taskId) {
        var handle = asyncExportService.resolveDownloadFile(taskId);
        String safeFileName = URLEncoder.encode(handle.fileName(), StandardCharsets.UTF_8).replace("+", "%20");
        StreamingResponseBody stream = out -> Files.copy(handle.path(), out);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, handle.contentType())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + safeFileName)
                .body(stream);
    }

    @DeleteMapping("/exports/{taskId}")
    public Map<String, Object> deleteAsyncExport(@PathVariable String taskId) {
        return ok(Map.of("taskId", taskId, "deleted", asyncExportService.deleteTask(taskId)));
    }

    // ==================== M5 定时推送与订阅管理 ====================

    @GetMapping("/subscriptions")
    public Map<String, Object> listSubscriptions(@RequestParam(required = false) String reportId) {
        return ok(Map.of("items", subscriptionService.listSubscriptions(reportId)));
    }

    @PostMapping("/subscriptions")
    public Map<String, Object> saveSubscription(
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String userId) throws Exception {
        return ok(subscriptionService.saveSubscription(body, decodeHeader(userId)));
    }

    @PostMapping("/subscriptions/{subId}/toggle")
    public Map<String, Object> toggleSubscription(@PathVariable String subId,
                                                  @RequestBody Map<String, Object> body) throws Exception {
        boolean enabled = !Boolean.FALSE.equals(body.get("enabled"));
        return ok(subscriptionService.toggleSubscription(subId, enabled));
    }

    @PostMapping("/subscriptions/{subId}/trigger")
    public Map<String, Object> triggerSubscription(@PathVariable String subId) {
        return ok(subscriptionService.executeSubscription(subId, "MANUAL"));
    }

    @DeleteMapping("/subscriptions/{subId}")
    public Map<String, Object> deleteSubscription(@PathVariable String subId) throws Exception {
        return ok(Map.of("subId", subId, "deleted", subscriptionService.deleteSubscription(subId)));
    }

    @GetMapping("/subscriptions/logs")
    public Map<String, Object> listPushLogs(@RequestParam(required = false) String reportId,
                                            @RequestParam(required = false) String subId,
                                            @RequestParam(defaultValue = "30") int limit) {
        return ok(Map.of("items", subscriptionService.listPushLogs(reportId, subId, limit)));
    }

    private ResponseEntity<StreamingResponseBody> buildExportResponse(
            String reportId, Integer ver, String reportName, ReportSpec spec,
            Map<String, Object> params, String format, String accessMode,
            String userId, String userRole, String userRegion) {

        ExportRenderer renderer = engineService.getRenderer(format);
        ReportExecContext ctx = buildContext(reportId, ver, accessMode, userId, userRole, userRegion);
        String safeFileName = URLEncoder.encode(reportName + renderer.fileExtension(), StandardCharsets.UTF_8)
                .replace("+", "%20");

        StreamingResponseBody stream = out -> {
            try {
                engineService.export(spec, params, format, ctx, out);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, renderer.contentType())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + safeFileName)
                .body(stream);
    }

    private ReportExecContext buildContext(String reportId, Integer versionNo, String accessMode,
                                           String userId, String userRole, String userRegion) {
        ReportExecContext ctx = new ReportExecContext();
        ctx.setTraceId("rpt_" + UUID.randomUUID().toString().substring(0, 8));
        ctx.setReportId(reportId);
        ctx.setVersionNo(versionNo);
        ctx.setAccessMode(accessMode);
        ctx.setViewerUserId(decodeHeader(userId));
        ctx.setViewerRole(decodeHeader(userRole));
        ctx.setViewerRegion(decodeHeader(userRegion));
        return ctx;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> extractParams(Map<String, Object> body) {
        if (body == null || !(body.get("params") instanceof Map<?, ?> m)) return Map.of();
        Map<String, Object> out = new LinkedHashMap<>();
        m.forEach((k, v) -> {
            if (k != null) out.put(String.valueOf(k), v);
        });
        return out;
    }

    private int extractInt(Map<String, Object> body, String key, int def) {
        if (body == null || !(body.get(key) instanceof Number n)) return def;
        return n.intValue();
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
