package com.minidmp.api;

import com.minidmp.common.SqlIdentifierValidator;
import com.minidmp.datasource.DatasourceService;
import com.minidmp.governance.DqcRuleEngine;
import com.minidmp.governance.LineageParserService;
import com.minidmp.governance.SecurityPolicyService;
import com.minidmp.governance.security.SecurityGatewayService;
import com.minidmp.governance.security.audit.SecurityAuditService;
import com.minidmp.governance.security.discovery.SensitiveDiscoveryService;
import com.minidmp.governance.security.grant.SecurityTempGrantService;
import com.minidmp.governance.security.spi.SecurityAuditSink;
import com.minidmp.governance.security.spi.SecurityContext;
import com.minidmp.governance.security.watermark.WatermarkTraceService;
import com.minidmp.governance.lineage.LineageImpactAnalyzerService;
import com.minidmp.governance.lineage.LineageObservabilityService;
import com.minidmp.governance.lineage.LineageOrchestratorService;
import com.minidmp.governance.lineage.OpenLineageProtocolService;
import com.minidmp.governance.model.DqcRuleRequest;
import com.minidmp.governance.quality.QualityIncidentService;
import com.minidmp.governance.quality.QualityInspectionPlanService;
import com.minidmp.governance.quality.QualityProfilerService;
import com.minidmp.governance.quality.QualityScoreService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 数据治理中心 API：血缘解析与影响分析、端到端 6 类资产血缘（SPI）、What-If 变更评估与 Schema 漂移联动预警、版本快照 Diff 与可观测性叠加、OpenLineage 标准协议接入导出、指标血缘溯源、DQC 与 CLS/RLS 策略管理。
 */
@RestController
@RequestMapping("/api/v1")
public class GovernanceController {

    private final LineageParserService lineageService;
    private final LineageOrchestratorService lineageOrchestratorService;
    private final LineageImpactAnalyzerService impactAnalyzerService;
    private final LineageObservabilityService observabilityService;
    private final OpenLineageProtocolService openLineageProtocolService;
    private final DqcRuleEngine dqcRuleEngine;
    private final QualityProfilerService qualityProfilerService;
    private final QualityScoreService qualityScoreService;
    private final QualityIncidentService qualityIncidentService;
    private final QualityInspectionPlanService qualityInspectionPlanService;
    private final SecurityPolicyService securityPolicyService;
    private final SensitiveDiscoveryService sensitiveDiscoveryService;
    private final SecurityTempGrantService securityTempGrantService;
    private final SecurityAuditService securityAuditService;
    private final WatermarkTraceService watermarkTraceService;
    private final DatasourceService datasourceService;

    public GovernanceController(LineageParserService lineageService,
                                LineageOrchestratorService lineageOrchestratorService,
                                LineageImpactAnalyzerService impactAnalyzerService,
                                LineageObservabilityService observabilityService,
                                OpenLineageProtocolService openLineageProtocolService,
                                DqcRuleEngine dqcRuleEngine,
                                QualityProfilerService qualityProfilerService,
                                QualityScoreService qualityScoreService,
                                QualityIncidentService qualityIncidentService,
                                QualityInspectionPlanService qualityInspectionPlanService,
                                SecurityPolicyService securityPolicyService,
                                SensitiveDiscoveryService sensitiveDiscoveryService,
                                SecurityTempGrantService securityTempGrantService,
                                SecurityAuditService securityAuditService,
                                WatermarkTraceService watermarkTraceService,
                                DatasourceService datasourceService) {
        this.lineageService = lineageService;
        this.lineageOrchestratorService = lineageOrchestratorService;
        this.impactAnalyzerService = impactAnalyzerService;
        this.observabilityService = observabilityService;
        this.openLineageProtocolService = openLineageProtocolService;
        this.dqcRuleEngine = dqcRuleEngine;
        this.qualityProfilerService = qualityProfilerService;
        this.qualityScoreService = qualityScoreService;
        this.qualityIncidentService = qualityIncidentService;
        this.qualityInspectionPlanService = qualityInspectionPlanService;
        this.securityPolicyService = securityPolicyService;
        this.sensitiveDiscoveryService = sensitiveDiscoveryService;
        this.securityTempGrantService = securityTempGrantService;
        this.securityAuditService = securityAuditService;
        this.watermarkTraceService = watermarkTraceService;
        this.datasourceService = datasourceService;
    }

    @PostMapping("/governance/lineage/parse")
    public Map<String, Object> parseOnly(@RequestBody Map<String, String> body) {
        return ok(lineageService.parseSqlDetailed(
                body.getOrDefault("sql", ""),
                body.get("targetTable")));
    }

    @PostMapping("/governance/lineage/register")
    public Map<String, Object> registerLineage(@RequestBody Map<String, String> body) {
        return ok(lineageService.parseAndPersist(
                body.getOrDefault("sql", ""),
                body.get("targetTable"),
                body.getOrDefault("sourceJob", "manual_api")));
    }

    @GetMapping("/governance/lineage/impact")
    public Map<String, Object> traceImpact(@RequestParam String nodeId,
                                           @RequestParam(defaultValue = "DOWNSTREAM") String direction,
                                           @RequestParam(defaultValue = "3") int depth) {
        return ok(lineageService.traceImpact(nodeId, direction, depth));
    }

    @GetMapping("/governance/lineage/columns")
    public Map<String, Object> listLineageColumns(@RequestParam(required = false) String tableName,
                                                  @RequestParam(required = false) String keyword) {
        return ok(Map.of("items", lineageService.listLineageColumns(tableName, keyword)));
    }

    @GetMapping("/governance/lineage/column-impact")
    public Map<String, Object> analyzeColumnImpact(@RequestParam String columnId,
                                                   @RequestParam(defaultValue = "BOTH") String direction,
                                                   @RequestParam(defaultValue = "4") int depth) {
        return ok(lineageService.analyzeColumnImpact(columnId, direction, depth));
    }

    @PostMapping("/governance/lineage/sync")
    public Map<String, Object> syncEndToEndLineage() {
        return ok(lineageOrchestratorService.syncAllExtractors());
    }

    @GetMapping("/governance/lineage/extractors")
    public Map<String, Object> listLineageExtractors() {
        return ok(Map.of("items", lineageOrchestratorService.listExtractors()));
    }

    @GetMapping("/governance/lineage/assets")
    public Map<String, Object> listEndToEndAssetNodes(@RequestParam(required = false) String assetType,
                                                      @RequestParam(required = false) String keyword) {
        return ok(Map.of("items", lineageOrchestratorService.listAssetNodes(assetType, keyword)));
    }

    @GetMapping("/governance/lineage/end-to-end")
    public Map<String, Object> traceEndToEndLineage(@RequestParam String nodeId,
                                                    @RequestParam(defaultValue = "BOTH") String direction,
                                                    @RequestParam(defaultValue = "5") int depth,
                                                    @RequestParam(required = false) String assetTypes) {
        Set<String> filter = null;
        if (assetTypes != null && !assetTypes.isBlank()) {
            filter = Arrays.stream(assetTypes.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isBlank())
                    .collect(Collectors.toCollection(LinkedHashSet::new));
        }
        return ok(lineageOrchestratorService.traceEndToEndAssetLineage(nodeId, direction, depth, filter));
    }

    @PostMapping("/governance/lineage/impact-assess")
    public Map<String, Object> assessChangeImpact(@RequestBody Map<String, Object> body) {
        String targetNodeId = body.get("targetNodeId") == null ? "" : String.valueOf(body.get("targetNodeId"));
        String changeType = body.get("changeType") == null ? "LOGIC_CHANGE" : String.valueOf(body.get("changeType"));
        int depth = body.get("depth") instanceof Number n ? n.intValue() : 6;
        return ok(impactAnalyzerService.evaluateChangeImpact(targetNodeId, changeType, depth));
    }

    @PostMapping("/governance/lineage/impact-notify")
    public Map<String, Object> notifyChangeImpact(@RequestBody Map<String, Object> body) {
        String targetNodeId = body.get("targetNodeId") == null ? "" : String.valueOf(body.get("targetNodeId"));
        String changeType = body.get("changeType") == null ? "LOGIC_CHANGE" : String.valueOf(body.get("changeType"));
        int depth = body.get("depth") instanceof Number n ? n.intValue() : 6;
        String channelCode = body.get("channelCode") == null ? null : String.valueOf(body.get("channelCode"));
        String note = body.get("note") == null ? null : String.valueOf(body.get("note"));
        Long sourceChangeId = body.get("sourceChangeId") instanceof Number n ? n.longValue() : null;
        return ok(impactAnalyzerService.notifyChangeImpact(targetNodeId, changeType, depth, channelCode, note, sourceChangeId));
    }

    @GetMapping("/governance/lineage/schema-drift-impacts")
    public Map<String, Object> scanSchemaDriftImpacts(@RequestParam(defaultValue = "20") int limit,
                                                      @RequestParam(defaultValue = "false") boolean autoNotify) {
        return ok(impactAnalyzerService.scanSchemaDriftImpacts(limit, autoNotify));
    }

    @GetMapping("/governance/lineage/impact-alerts")
    public Map<String, Object> listImpactAlerts(@RequestParam(defaultValue = "30") int limit) {
        return ok(Map.of("items", impactAnalyzerService.listImpactAlerts(limit)));
    }

    @PostMapping("/governance/lineage/snapshots")
    public Map<String, Object> captureLineageSnapshot(@RequestBody(required = false) Map<String, String> body) {
        Map<String, String> req = body == null ? Map.of() : body;
        return ok(observabilityService.captureSnapshot(
                req.get("snapshotName"),
                req.get("triggerType"),
                req.get("createdBy"),
                req.get("note")));
    }

    @GetMapping("/governance/lineage/snapshots")
    public Map<String, Object> listLineageSnapshots(@RequestParam(defaultValue = "30") int limit) {
        return ok(Map.of("items", observabilityService.listSnapshots(limit)));
    }

    @GetMapping("/governance/lineage/snapshots/{snapshotId}/graph")
    public Map<String, Object> getLineageSnapshotGraph(@PathVariable Long snapshotId,
                                                       @RequestParam(required = false) String nodeId,
                                                       @RequestParam(defaultValue = "BOTH") String direction,
                                                       @RequestParam(defaultValue = "5") int depth) {
        return ok(observabilityService.getSnapshotGraph(snapshotId, nodeId, direction, depth));
    }

    @GetMapping("/governance/lineage/snapshots/diff")
    public Map<String, Object> diffLineageSnapshots(@RequestParam Long baseSnapshotId,
                                                    @RequestParam(required = false) Long targetSnapshotId) {
        return ok(observabilityService.diffSnapshots(baseSnapshotId, targetSnapshotId));
    }

    @PostMapping("/governance/lineage/observability-overlay")
    @SuppressWarnings("unchecked")
    public Map<String, Object> getLineageObservabilityOverlay(@RequestBody Map<String, Object> body) {
        List<String> nodeIds = body != null && body.get("nodeIds") instanceof List<?> list
                ? list.stream().map(String::valueOf).toList()
                : List.of();
        return ok(observabilityService.getNodeObservabilityOverlay(nodeIds));
    }

    @PostMapping("/governance/lineage/openlineage/events")
    public Map<String, Object> ingestOpenLineageEvents(@RequestBody Object payload) {
        return ok(openLineageProtocolService.ingestRunEvents(payload));
    }

    @GetMapping("/governance/lineage/openlineage/export")
    public Map<String, Object> exportOpenLineageEvents(@RequestParam(required = false) String nodeId,
                                                       @RequestParam(defaultValue = "BOTH") String direction,
                                                       @RequestParam(defaultValue = "5") int depth) {
        return ok(openLineageProtocolService.exportOpenLineageEvents(nodeId, direction, depth));
    }

    @GetMapping("/governance/lineage/openlineage/logs")
    public Map<String, Object> listOpenLineageLogs(@RequestParam(defaultValue = "30") int limit) {
        return ok(Map.of("items", openLineageProtocolService.listIngestedEvents(limit)));
    }

    @GetMapping("/catalog/metrics/{metricCode}/lineage")
    public Map<String, Object> metricLineage(@PathVariable String metricCode,
                                             @RequestParam(defaultValue = "3") int depth) {
        return ok(lineageService.getMetricLineage(metricCode, depth));
    }

    @GetMapping("/governance/dqc/templates")
    public Map<String, Object> listDqcTemplates() {
        return ok(Map.of("items", dqcRuleEngine.listTemplates(), "executors", dqcRuleEngine.listExecutors()));
    }

    @GetMapping("/governance/dqc/rules")
    public Map<String, Object> listRules(@RequestParam(required = false) Long tableId,
                                         @RequestParam(required = false) String dimension,
                                         @RequestParam(required = false) Boolean enabledOnly) {
        return ok(Map.of("items", dqcRuleEngine.listRules(tableId, dimension, enabledOnly)));
    }

    @PostMapping("/governance/dqc/rules")
    public Map<String, Object> createRule(@Valid @RequestBody DqcRuleRequest req) {
        return ok(dqcRuleEngine.createRule(req));
    }

    @PutMapping("/governance/dqc/rules/{ruleId}")
    public Map<String, Object> updateRule(@PathVariable Long ruleId,
                                          @Valid @RequestBody DqcRuleRequest req) {
        return ok(dqcRuleEngine.updateRule(ruleId, req));
    }

    @PatchMapping("/governance/dqc/rules/{ruleId}/toggle")
    public Map<String, Object> toggleRule(@PathVariable Long ruleId,
                                          @RequestBody Map<String, Object> body) {
        boolean enabled = body != null && Boolean.TRUE.equals(body.get("enabled"));
        return ok(dqcRuleEngine.toggleRule(ruleId, enabled));
    }

    @DeleteMapping("/governance/dqc/rules/{ruleId}")
    public Map<String, Object> deleteRule(@PathVariable Long ruleId) {
        dqcRuleEngine.deleteRule(ruleId);
        return ok(Map.of("deleted", ruleId));
    }

    @PostMapping("/governance/dqc/rules/dry-run")
    public Map<String, Object> dryRunDqcRule(@RequestBody DqcRuleRequest req,
                                             @RequestParam(required = false) String bizDate) {
        return ok(dqcRuleEngine.dryRunRule(req, bizDate));
    }

    @PostMapping("/governance/dqc/rules/{ruleId}/run")
    public Map<String, Object> runSingleDqcRule(@PathVariable Long ruleId,
                                                @RequestParam(required = false) String bizDate) {
        return ok(dqcRuleEngine.runSingleRule(ruleId, bizDate));
    }

    @PostMapping("/governance/dqc/run/{tableId}")
    public Map<String, Object> runDqc(@PathVariable Long tableId,
                                      @RequestParam(required = false) String bizDate,
                                      @RequestParam(defaultValue = "true") boolean throwOnBlock) {
        return ok(Map.of("results", dqcRuleEngine.runRulesForTable(tableId, bizDate, throwOnBlock)));
    }

    @GetMapping("/governance/dqc/logs")
    public Map<String, Object> listDqcLogs(@RequestParam(required = false) Long tableId,
                                           @RequestParam(defaultValue = "50") int limit) {
        return ok(Map.of("items", dqcRuleEngine.listLogs(tableId, limit)));
    }

    @GetMapping("/governance/dqc/logs/{logId}/samples")
    public Map<String, Object> getDqcLogSamples(@PathVariable Long logId) {
        return ok(dqcRuleEngine.getLogSamples(logId));
    }

    @PostMapping("/governance/dqc/profile/{tableId}")
    public Map<String, Object> profileDqcTable(@PathVariable Long tableId,
                                               @RequestBody(required = false) Map<String, String> body) {
        Map<String, String> req = body == null ? Map.of() : body;
        return ok(qualityProfilerService.profileTable(tableId, req.get("bizDate"), req.get("partitionExpr")));
    }

    @GetMapping("/governance/dqc/profile/{tableId}/latest")
    public Map<String, Object> getLatestDqcProfile(@PathVariable Long tableId) {
        return ok(qualityProfilerService.getLatestProfile(tableId));
    }

    @PostMapping("/governance/dqc/profile/{tableId}/adopt")
    public Map<String, Object> adoptDqcRecommendations(@PathVariable Long tableId,
                                                       @RequestBody List<DqcRuleRequest> rules) {
        return ok(qualityProfilerService.adoptRecommendations(tableId, rules));
    }

    @GetMapping("/governance/dqc/dashboard")
    public Map<String, Object> getDqcDashboard(@RequestParam(defaultValue = "30") int days) {
        return ok(qualityScoreService.getQualityDashboard(days));
    }

    @GetMapping("/governance/dqc/rules/{ruleId}/trend")
    public Map<String, Object> getDqcRuleTrend(@PathVariable Long ruleId,
                                               @RequestParam(defaultValue = "30") int limit) {
        return ok(qualityScoreService.getRuleMetricTrend(ruleId, limit));
    }

    @GetMapping("/governance/dqc/incidents")
    public Map<String, Object> listDqcIncidents(@RequestParam(required = false) String status,
                                                @RequestParam(required = false) String severity,
                                                @RequestParam(required = false) Long tableId,
                                                @RequestParam(defaultValue = "50") int limit) {
        return ok(qualityIncidentService.listIncidents(status, severity, tableId, limit));
    }

    @GetMapping("/governance/dqc/incidents/{incidentId}")
    public Map<String, Object> getDqcIncidentDetail(@PathVariable Long incidentId) {
        return ok(qualityIncidentService.getIncidentDetail(incidentId));
    }

    @PostMapping("/governance/dqc/incidents/{incidentId}/transition")
    public Map<String, Object> transitionDqcIncident(@PathVariable Long incidentId,
                                                     @RequestBody Map<String, Object> body) {
        String status = body.get("status") == null ? "" : String.valueOf(body.get("status"));
        String assignee = body.get("assignee") == null ? null : String.valueOf(body.get("assignee"));
        String resolutionNote = body.get("resolutionNote") == null ? null : String.valueOf(body.get("resolutionNote"));
        return ok(qualityIncidentService.transitionIncident(incidentId, status, assignee, resolutionNote));
    }

    @PostMapping("/governance/dqc/incidents/{incidentId}/rerun")
    public Map<String, Object> rerunDqcIncident(@PathVariable Long incidentId,
                                                @RequestBody(required = false) Map<String, String> body) {
        Map<String, String> req = body == null ? Map.of() : body;
        return ok(qualityIncidentService.rerunAndResolve(incidentId, req.get("bizDate"), req.get("operator")));
    }

    @GetMapping("/governance/dqc/plans")
    public Map<String, Object> listDqcPlans() {
        return ok(Map.of("items", qualityInspectionPlanService.listPlans()));
    }

    @PostMapping("/governance/dqc/plans")
    public Map<String, Object> createDqcPlan(@RequestBody Map<String, Object> body) {
        return ok(qualityInspectionPlanService.savePlan(null, body));
    }

    @PutMapping("/governance/dqc/plans/{planId}")
    public Map<String, Object> updateDqcPlan(@PathVariable Long planId,
                                             @RequestBody Map<String, Object> body) {
        return ok(qualityInspectionPlanService.savePlan(planId, body));
    }

    @PatchMapping("/governance/dqc/plans/{planId}/toggle")
    public Map<String, Object> toggleDqcPlan(@PathVariable Long planId,
                                             @RequestBody Map<String, Object> body) {
        boolean enabled = body != null && Boolean.TRUE.equals(body.get("enabled"));
        return ok(qualityInspectionPlanService.togglePlan(planId, enabled));
    }

    @DeleteMapping("/governance/dqc/plans/{planId}")
    public Map<String, Object> deleteDqcPlan(@PathVariable Long planId) {
        qualityInspectionPlanService.deletePlan(planId);
        return ok(Map.of("deleted", planId));
    }

    @PostMapping("/governance/dqc/plans/{planId}/run")
    public Map<String, Object> runDqcPlanNow(@PathVariable Long planId) {
        return ok(qualityInspectionPlanService.executePlanNow(planId, "MANUAL"));
    }

    @GetMapping("/governance/security/strategies")
    public Map<String, Object> listMaskingStrategies() {
        return ok(Map.of("items", securityPolicyService.listMaskingStrategies()));
    }

    @GetMapping("/governance/security/rls")
    public Map<String, Object> listRls(@RequestParam(required = false) String modelCode) {
        return ok(Map.of("items", securityPolicyService.listRlsPolicies(modelCode)));
    }

    @PostMapping("/governance/security/rls")
    public Map<String, Object> createRls(@RequestBody Map<String, Object> body) {
        return ok(securityPolicyService.createRlsPolicy(
                String.valueOf(body.get("policyName")),
                String.valueOf(body.get("modelCode")),
                String.valueOf(body.get("roleCode")),
                String.valueOf(body.get("filterExpr")),
                body.get("priority") instanceof Number n ? n.intValue() : 100,
                body.get("description") == null ? null : String.valueOf(body.get("description"))));
    }

    @PutMapping("/governance/security/rls/{id}")
    public Map<String, Object> updateRls(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Boolean enabled = body.get("enabled") instanceof Boolean b ? b : null;
        return ok(securityPolicyService.updateRlsPolicy(
                id,
                String.valueOf(body.get("policyName")),
                String.valueOf(body.get("modelCode")),
                String.valueOf(body.get("roleCode")),
                String.valueOf(body.get("filterExpr")),
                body.get("priority") instanceof Number n ? n.intValue() : 100,
                body.get("description") == null ? null : String.valueOf(body.get("description")),
                enabled));
    }

    @PatchMapping("/governance/security/rls/{id}/toggle")
    public Map<String, Object> toggleRls(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        boolean enabled = body != null && Boolean.TRUE.equals(body.get("enabled"));
        return ok(securityPolicyService.toggleRlsPolicy(id, enabled));
    }

    @DeleteMapping("/governance/security/rls/{id}")
    public Map<String, Object> deleteRls(@PathVariable Long id) {
        securityPolicyService.deleteRlsPolicy(id);
        return ok(Map.of("deleted", id));
    }

    @GetMapping("/governance/security/cls")
    public Map<String, Object> listCls() {
        return ok(Map.of("items", securityPolicyService.listClsPolicies()));
    }

    @PostMapping("/governance/security/cls")
    public Map<String, Object> createCls(@RequestBody Map<String, Object> body) {
        Long colId = body.get("columnId") instanceof Number n ? n.longValue() : null;
        return ok(securityPolicyService.createClsPolicy(
                String.valueOf(body.get("policyName")),
                body.get("targetLevel") == null ? null : String.valueOf(body.get("targetLevel")),
                colId,
                String.valueOf(body.get("roleCode")),
                String.valueOf(body.get("maskStrategy")),
                body.get("maskExpr") == null ? null : String.valueOf(body.get("maskExpr")),
                body.get("priority") instanceof Number n ? n.intValue() : 100,
                body.get("description") == null ? null : String.valueOf(body.get("description"))));
    }

    @PutMapping("/governance/security/cls/{id}")
    public Map<String, Object> updateCls(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Long colId = body.get("columnId") instanceof Number n ? n.longValue() : null;
        Boolean enabled = body.get("enabled") instanceof Boolean b ? b : null;
        return ok(securityPolicyService.updateClsPolicy(
                id,
                String.valueOf(body.get("policyName")),
                body.get("targetLevel") == null ? null : String.valueOf(body.get("targetLevel")),
                colId,
                String.valueOf(body.get("roleCode")),
                String.valueOf(body.get("maskStrategy")),
                body.get("maskExpr") == null ? null : String.valueOf(body.get("maskExpr")),
                body.get("priority") instanceof Number n ? n.intValue() : 100,
                body.get("description") == null ? null : String.valueOf(body.get("description")),
                enabled));
    }

    @PatchMapping("/governance/security/cls/{id}/toggle")
    public Map<String, Object> toggleCls(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        boolean enabled = body != null && Boolean.TRUE.equals(body.get("enabled"));
        return ok(securityPolicyService.toggleClsPolicy(id, enabled));
    }

    @DeleteMapping("/governance/security/cls/{id}")
    public Map<String, Object> deleteCls(@PathVariable Long id) {
        securityPolicyService.deleteClsPolicy(id);
        return ok(Map.of("deleted", id));
    }

    @PostMapping("/governance/security/simulate-sql")
    public Map<String, Object> simulateSqlSecurity(@RequestBody Map<String, Object> body) {
        String datasourceCode = String.valueOf(body.getOrDefault("datasourceCode", "local_duckdb")).trim();
        String sql = String.valueOf(body.getOrDefault("sql", "")).trim().replaceAll(";+$", "");
        String roleCode = body.get("roleCode") == null ? "" : String.valueOf(body.get("roleCode"));
        String userId = body.get("userId") == null ? "sandbox_user" : String.valueOf(body.get("userId"));
        int maxRows = body.get("maxRows") instanceof Number n ? Math.min(Math.max(n.intValue(), 1), 100) : 20;

        SqlIdentifierValidator.validateReadOnlySql(sql);
        String upper = sql.toUpperCase();
        String finalSql = sql;
        if ((upper.startsWith("SELECT") || upper.startsWith("WITH")) && !upper.matches("(?s).*\\bLIMIT\\s+\\d+\\s*$")) {
            finalSql = "SELECT * FROM (" + sql + ") _dmp_sec_sim LIMIT " + maxRows;
        }

        List<Map<String, Object>> baselineRows = datasourceService.queryByCode(datasourceCode, finalSql);
        SecurityContext ctx = SecurityContext.of(userId, roleCode, Map.of(), "SANDBOX_SQL");
        SecurityGatewayService.ResultMaskOutcome outcome = securityPolicyService.maskResultSet(ctx, datasourceCode, sql, baselineRows);

        List<String> columns = baselineRows.isEmpty() ? List.of() : List.copyOf(baselineRows.get(0).keySet());
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("datasourceCode", datasourceCode);
        resp.put("sql", finalSql);
        resp.put("roles", ctx.roles());
        resp.put("columns", columns);
        resp.put("baselineRows", baselineRows);
        resp.put("controlledRows", outcome.rows());
        resp.put("maskedColumns", outcome.maskedColumns());
        resp.put("appliedPolicies", outcome.appliedPolicies());
        return ok(resp);
    }

    @GetMapping("/governance/security/discovery/detectors")
    public Map<String, Object> listSensitiveDetectors() {
        return ok(Map.of("items", sensitiveDiscoveryService.listDetectors()));
    }

    @GetMapping("/governance/security/discovery/summary")
    public Map<String, Object> getSensitiveDiscoverySummary() {
        return ok(sensitiveDiscoveryService.getClassificationSummary());
    }

    @PostMapping("/governance/security/discovery/scan")
    public Map<String, Object> runSensitiveDiscoveryScan(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> req = body == null ? Map.of() : body;
        Long tableId = req.get("tableId") instanceof Number n ? n.longValue() : null;
        Integer sampleSize = req.get("sampleSize") instanceof Number n ? n.intValue() : 50;
        String operator = req.get("operator") == null ? "admin" : String.valueOf(req.get("operator"));
        return ok(sensitiveDiscoveryService.runScan(tableId, sampleSize, operator));
    }

    @GetMapping("/governance/security/discovery/tasks")
    public Map<String, Object> listSensitiveDiscoveryTasks(@RequestParam(defaultValue = "20") int limit) {
        return ok(Map.of("items", sensitiveDiscoveryService.listTasks(limit)));
    }

    @GetMapping("/governance/security/discovery/results")
    public Map<String, Object> listSensitiveDiscoveryResults(@RequestParam(required = false) Long taskId,
                                                             @RequestParam(required = false) Long tableId,
                                                             @RequestParam(required = false) String status,
                                                             @RequestParam(required = false) String suggestedLevel,
                                                             @RequestParam(required = false) String category) {
        return ok(Map.of("items", sensitiveDiscoveryService.listResults(taskId, tableId, status, suggestedLevel, category)));
    }

    @PostMapping("/governance/security/discovery/results/confirm")
    public Map<String, Object> confirmSensitiveDiscoveryResults(@RequestBody Map<String, Object> body) {
        List<Long> ids = body.get("resultIds") instanceof List<?> list
                ? list.stream().filter(Number.class::isInstance).map(n -> ((Number) n).longValue()).toList()
                : List.of();
        String overrideLevel = body.get("overrideLevel") == null ? null : String.valueOf(body.get("overrideLevel"));
        boolean autoCreateCls = Boolean.TRUE.equals(body.get("autoCreateClsPolicy"));
        String clsRoleCode = body.get("clsRoleCode") == null ? "guest" : String.valueOf(body.get("clsRoleCode"));
        String operator = body.get("operator") == null ? "admin" : String.valueOf(body.get("operator"));
        return ok(sensitiveDiscoveryService.confirmResults(ids, overrideLevel, autoCreateCls, clsRoleCode, operator));
    }

    @PostMapping("/governance/security/discovery/results/ignore")
    public Map<String, Object> ignoreSensitiveDiscoveryResults(@RequestBody Map<String, Object> body) {
        List<Long> ids = body.get("resultIds") instanceof List<?> list
                ? list.stream().filter(Number.class::isInstance).map(n -> ((Number) n).longValue()).toList()
                : List.of();
        String operator = body.get("operator") == null ? "admin" : String.valueOf(body.get("operator"));
        return ok(sensitiveDiscoveryService.ignoreResults(ids, operator));
    }

    @GetMapping("/governance/security/grants")
    public Map<String, Object> listSecurityTempGrants(@RequestParam(required = false) String status,
                                                      @RequestParam(required = false) String granteeId,
                                                      @RequestParam(required = false) String assetUrn) {
        return ok(Map.of("items", securityTempGrantService.listGrants(status, granteeId, assetUrn)));
    }

    @GetMapping("/governance/security/grants/summary")
    public Map<String, Object> getSecurityTempGrantSummary() {
        return ok(securityTempGrantService.getSummary());
    }

    @PostMapping("/governance/security/grants")
    public Map<String, Object> createSecurityTempGrant(@RequestBody Map<String, Object> body) {
        return ok(securityTempGrantService.createGrant(body));
    }

    @PostMapping("/governance/security/grants/{id}/extend")
    public Map<String, Object> extendSecurityTempGrant(@PathVariable Long id,
                                                       @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> req = body == null ? Map.of() : body;
        int extraDays = req.get("extraDays") instanceof Number n ? n.intValue() : 7;
        String operator = req.get("operator") == null ? "admin" : String.valueOf(req.get("operator"));
        return ok(securityTempGrantService.extendGrant(id, extraDays, operator));
    }

    @PostMapping("/governance/security/grants/{id}/revoke")
    public Map<String, Object> revokeSecurityTempGrant(@PathVariable Long id,
                                                       @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> req = body == null ? Map.of() : body;
        String operator = req.get("operator") == null ? "admin" : String.valueOf(req.get("operator"));
        String reason = req.get("reason") == null ? null : String.valueOf(req.get("reason"));
        return ok(securityTempGrantService.revokeGrant(id, operator, reason));
    }

    @PostMapping("/governance/security/grants/sweep-expired")
    public Map<String, Object> sweepExpiredSecurityGrants() {
        int expiredCount = securityTempGrantService.sweepExpiredGrants();
        return ok(Map.of("expiredCount", expiredCount));
    }

    @GetMapping("/governance/security/audit/dashboard")
    public Map<String, Object> getSecurityAuditDashboard(@RequestParam(defaultValue = "7") int days) {
        return ok(securityAuditService.getAuditDashboard(days));
    }

    @GetMapping("/governance/security/audit/logs")
    public Map<String, Object> listSecurityAuditLogs(@RequestParam(required = false) String riskLevel,
                                                     @RequestParam(required = false) String userId,
                                                     @RequestParam(required = false) String channel,
                                                     @RequestParam(defaultValue = "50") int limit) {
        return ok(Map.of("items", securityAuditService.listAuditLogs(riskLevel, userId, channel, limit)));
    }

    @PostMapping("/governance/security/audit/simulate-risk")
    public Map<String, Object> simulateSecurityRisk(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> req = body == null ? Map.of() : body;
        String userId = req.get("userId") == null ? "risk_test_user" : String.valueOf(req.get("userId"));
        String roleCode = req.get("roleCode") == null ? "analyst" : String.valueOf(req.get("roleCode"));
        String channel = req.get("channel") == null ? "EXPORT" : String.valueOf(req.get("channel"));
        String resource = req.get("targetResource") == null ? "ods.customer_info" : String.valueOf(req.get("targetResource"));
        int rowCount = req.get("rowCount") instanceof Number n ? n.intValue() : 2500;
        SecurityAuditSink.SecurityAuditEvent evt = new SecurityAuditSink.SecurityAuditEvent(
                userId, List.of(roleCode), channel, "local_duckdb", resource,
                List.of("mobile", "id_card", "bank_card", "email", "salary"), rowCount,
                "SELECT mobile, id_card, bank_card, email, salary FROM " + resource + " LIMIT " + rowCount);
        return ok(securityAuditService.recordAndReturn(evt));
    }

    @PostMapping("/governance/security/watermark/embed")
    public Map<String, Object> embedSecurityWatermark(@RequestBody Map<String, Object> body) {
        String text = body.get("text") == null ? "" : String.valueOf(body.get("text"));
        String userId = body.get("userId") == null ? "admin" : String.valueOf(body.get("userId"));
        String roleCode = body.get("roleCode") == null ? "analyst" : String.valueOf(body.get("roleCode"));
        String resourceName = body.get("resourceName") == null ? "export_report" : String.valueOf(body.get("resourceName"));
        return ok(watermarkTraceService.embedAndRecord(text, userId, roleCode, resourceName));
    }

    @PostMapping("/governance/security/watermark/trace")
    public Map<String, Object> traceSecurityWatermark(@RequestBody Map<String, Object> body) {
        String leakedText = body.get("leakedText") == null ? "" : String.valueOf(body.get("leakedText"));
        return ok(watermarkTraceService.traceLeakedText(leakedText));
    }

    @GetMapping("/governance/security/watermark/logs")
    public Map<String, Object> listSecurityWatermarkLogs(@RequestParam(defaultValue = "20") int limit) {
        return ok(Map.of("items", watermarkTraceService.listWatermarkLogs(limit)));
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
