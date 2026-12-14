package com.minidmp.api;

import com.minidmp.semantic.ConformedDimensionService;
import com.minidmp.semantic.DataModelService;
import com.minidmp.semantic.MetricGovernanceService;
import com.minidmp.semantic.MetricLifecycleService;
import com.minidmp.semantic.SemanticYamlLoaderService;
import com.minidmp.semantic.model.MetricDefinitionRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据模型与指标中心管理 API：星型数据模型 CRUD、YAML 热加载、指标生命周期、
 * 可复用业务限定词库、变更影响面、发布审批流、合规批量治理与指标异常监控告警。
 */
@RestController
@RequestMapping("/api/v1/semantic")
public class SemanticAdminController {

    private final SemanticYamlLoaderService yamlLoaderService;
    private final MetricLifecycleService lifecycleService;
    private final MetricGovernanceService governanceService;
    private final DataModelService dataModelService;
    private final ConformedDimensionService conformedDimensionService;

    public SemanticAdminController(SemanticYamlLoaderService yamlLoaderService,
                                   MetricLifecycleService lifecycleService,
                                   MetricGovernanceService governanceService,
                                   DataModelService dataModelService,
                                   ConformedDimensionService conformedDimensionService) {
        this.yamlLoaderService = yamlLoaderService;
        this.lifecycleService = lifecycleService;
        this.governanceService = governanceService;
        this.dataModelService = dataModelService;
        this.conformedDimensionService = conformedDimensionService;
    }

    @GetMapping("/models")
    public Map<String, Object> listModels() {
        return ok(Map.of("items", dataModelService.listModels()));
    }

    @PostMapping("/models")
    public Map<String, Object> saveModel(@RequestBody Map<String, Object> body) {
        return ok(dataModelService.saveModel(body));
    }

    @DeleteMapping("/models/{modelCode}")
    public Map<String, Object> deleteModel(@PathVariable String modelCode) {
        dataModelService.deleteModel(modelCode);
        return ok(Map.of("deleted", modelCode));
    }

    @PostMapping("/models/{modelCode}/pre-agg/materialize")
    public Map<String, Object> materializePreAgg(@PathVariable String modelCode,
                                                 @RequestBody Map<String, Object> body) {
        return ok(dataModelService.materializePreAgg(modelCode, body));
    }

    @GetMapping("/models/{modelCode}/yaml")
    public Map<String, Object> exportModelYaml(@PathVariable String modelCode) {
        return ok(dataModelService.exportModelYaml(modelCode));
    }

    // =========================================================================
    // 全局一致性维度注册中心与跨模型公共维度发现
    // =========================================================================

    @GetMapping("/conformed-dimensions")
    public Map<String, Object> listConformedDimensions() {
        return ok(Map.of("items", conformedDimensionService.listConformedDimensions()));
    }

    @PostMapping("/conformed-dimensions")
    public Map<String, Object> saveConformedDimension(@RequestBody Map<String, Object> body,
                                                      @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String operator) {
        return ok(conformedDimensionService.saveConformedDimension(body, operator));
    }

    @DeleteMapping("/conformed-dimensions/{conformedCode}")
    public Map<String, Object> deleteConformedDimension(@PathVariable String conformedCode) {
        return ok(conformedDimensionService.deleteConformedDimension(conformedCode));
    }

    @SuppressWarnings("unchecked")
    @PostMapping("/drill-across/common-dimensions")
    public Map<String, Object> getCommonConformedDimensions(@RequestBody Map<String, Object> body) {
        List<String> metricCodes = body != null && body.get("metricCodes") instanceof List<?> l
                ? l.stream().map(String::valueOf).toList()
                : List.of();
        return ok(conformedDimensionService.getCommonDimensionsForMetrics(metricCodes));
    }

    @PostMapping("/reload")
    public Map<String, Object> reloadYaml() {
        return ok(yamlLoaderService.reloadAll());
    }

    @GetMapping("/metrics")
    public Map<String, Object> listAllMetrics(@RequestParam(required = false) String modelCode,
                                              @RequestParam(required = false) String status) {
        return ok(Map.of("items", lifecycleService.listAllMetrics(modelCode, status)));
    }

    @PostMapping("/metrics")
    public Map<String, Object> saveMetric(@Valid @RequestBody MetricDefinitionRequest req,
                                          @RequestHeader(value = "X-User-Id", defaultValue = "admin") String operator) {
        return ok(lifecycleService.saveMetric(req, operator));
    }

    @PatchMapping("/metrics/{metricCode}/status")
    public Map<String, Object> changeStatus(@PathVariable String metricCode, @RequestBody Map<String, Object> body) {
        String status = body.get("status") == null ? "" : String.valueOf(body.get("status"));
        boolean force = Boolean.TRUE.equals(body.get("force")) || "true".equalsIgnoreCase(String.valueOf(body.get("force")));
        return ok(lifecycleService.transitionStatus(metricCode, status, force));
    }

    @PatchMapping("/metrics/{metricCode}/governance")
    public Map<String, Object> updateMetricGovernance(@PathVariable String metricCode,
                                                      @RequestBody Map<String, Object> body) {
        return ok(lifecycleService.updateGovernance(metricCode, body));
    }

    @PostMapping("/metrics/batch-action")
    public Map<String, Object> batchMetricAction(@RequestBody Map<String, Object> body) {
        return ok(lifecycleService.batchAction(body));
    }

    @GetMapping("/metrics/{metricCode}/impact")
    public Map<String, Object> analyzeMetricImpact(@PathVariable String metricCode) {
        return ok(lifecycleService.analyzeImpact(metricCode));
    }

    @DeleteMapping("/metrics/{metricCode}")
    public Map<String, Object> deleteMetric(@PathVariable String metricCode) {
        return ok(lifecycleService.deleteMetric(metricCode));
    }

    // =========================================================================
    // P1: 指标发布/变更/下线审批流
    // =========================================================================

    @GetMapping("/metrics/approvals")
    public Map<String, Object> listMetricApprovals(@RequestParam(required = false) String status,
                                                   @RequestParam(required = false) String metricCode) {
        return ok(Map.of("items", governanceService.listApprovals(status, metricCode)));
    }

    @PostMapping("/metrics/approvals")
    public Map<String, Object> submitMetricApproval(@RequestBody Map<String, Object> body,
                                                    @RequestHeader(value = "X-User-Id", defaultValue = "analyst") String applicant) {
        return ok(governanceService.submitApproval(body, applicant));
    }

    @PostMapping("/metrics/approvals/{requestId}/review")
    public Map<String, Object> reviewMetricApproval(@PathVariable String requestId,
                                                    @RequestBody Map<String, Object> body,
                                                    @RequestHeader(value = "X-User-Id", defaultValue = "admin") String reviewer) {
        String action = body.get("action") == null ? "" : String.valueOf(body.get("action"));
        String comment = body.get("reviewComment") == null ? "" : String.valueOf(body.get("reviewComment"));
        return ok(governanceService.reviewApproval(requestId, action, comment, reviewer));
    }

    @PostMapping("/metrics/approvals/{requestId}/withdraw")
    public Map<String, Object> withdrawMetricApproval(@PathVariable String requestId,
                                                      @RequestHeader(value = "X-User-Id", defaultValue = "analyst") String operator) {
        return ok(governanceService.withdrawApproval(requestId, operator));
    }

    // =========================================================================
    // P1: 指标阈值与波动异常监控告警规则
    // =========================================================================

    @GetMapping("/metrics/alerts")
    public Map<String, Object> listMetricAlerts(@RequestParam(required = false) String metricCode) {
        return ok(Map.of("items", governanceService.listAlertRules(metricCode)));
    }

    @PostMapping("/metrics/alerts")
    public Map<String, Object> saveMetricAlert(@RequestBody Map<String, Object> body,
                                               @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String operator) {
        return ok(governanceService.saveAlertRule(body, operator));
    }

    @DeleteMapping("/metrics/alerts/{ruleCode}")
    public Map<String, Object> deleteMetricAlert(@PathVariable String ruleCode) {
        return ok(governanceService.deleteAlertRule(ruleCode));
    }

    @PostMapping("/metrics/alerts/{ruleCode}/evaluate")
    public Map<String, Object> evaluateMetricAlert(@PathVariable String ruleCode) {
        return ok(governanceService.evaluateAlertRule(ruleCode));
    }

    @PostMapping("/metrics/alerts/evaluate-all")
    public Map<String, Object> evaluateAllMetricAlerts() {
        return ok(governanceService.evaluateAllAlertRules());
    }

    // =========================================================================
    // P2: 治理健康大盘、重复口径检测、多维异动归因与指标字典导入导出
    // =========================================================================

    @GetMapping("/metrics/governance/overview")
    public Map<String, Object> getGovernanceOverview(@RequestParam(required = false) String modelCode) {
        return ok(governanceService.getGovernanceOverview(modelCode));
    }

    @GetMapping("/metrics/duplicates")
    public Map<String, Object> detectMetricDuplicates(@RequestParam(required = false) String modelCode) {
        return ok(Map.of("items", governanceService.detectDuplicates(modelCode)));
    }

    @PostMapping("/metrics/{metricCode}/attribution")
    public Map<String, Object> analyzeMetricAttribution(@PathVariable String metricCode,
                                                        @RequestBody(required = false) Map<String, Object> body) {
        return ok(governanceService.analyzeAttribution(metricCode, body));
    }

    @GetMapping("/metrics/export")
    public Map<String, Object> exportMetricDictionary(@RequestParam(required = false) String modelCode) {
        return ok(governanceService.exportMetricDictionary(modelCode));
    }

    @PostMapping("/metrics/import")
    public Map<String, Object> importMetricDictionary(@RequestBody Map<String, Object> body,
                                                      @RequestHeader(value = "X-User-Id", defaultValue = "admin") String operator) {
        return ok(governanceService.importMetricDictionary(body, operator));
    }

    // =========================================================================
    // P0: 可复用业务限定词库
    // =========================================================================

    @GetMapping("/modifiers")
    public Map<String, Object> listModifiers(@RequestParam(required = false) String modelCode) {
        return ok(Map.of("items", lifecycleService.listModifiers(modelCode)));
    }

    @PostMapping("/modifiers")
    public Map<String, Object> saveModifier(@RequestBody Map<String, Object> body,
                                            @RequestHeader(value = "X-User-Id", defaultValue = "admin") String operator) {
        return ok(lifecycleService.saveModifier(body, operator));
    }

    @DeleteMapping("/modifiers/{modifierCode}")
    public Map<String, Object> deleteModifier(@PathVariable String modifierCode) {
        return ok(lifecycleService.deleteModifier(modifierCode));
    }

    @GetMapping("/metrics/{metricCode}/versions")
    public Map<String, Object> listVersions(@PathVariable String metricCode) {
        return ok(Map.of("items", lifecycleService.listVersions(metricCode)));
    }

    @PostMapping("/metrics/{metricCode}/rollback/{versionNo}")
    public Map<String, Object> rollback(@PathVariable String metricCode,
                                        @PathVariable int versionNo,
                                        @RequestHeader(value = "X-User-Id", defaultValue = "admin") String operator) {
        return ok(lifecycleService.rollback(metricCode, versionNo, operator));
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
