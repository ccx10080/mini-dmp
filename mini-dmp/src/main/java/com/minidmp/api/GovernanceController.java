package com.minidmp.api;

import com.minidmp.governance.DqcRuleEngine;
import com.minidmp.governance.LineageParserService;
import com.minidmp.governance.SecurityPolicyService;
import com.minidmp.governance.model.DqcRuleRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 数据治理中心 API：血缘解析与影响分析、指标血缘溯源、DQC 规则管理与执行日志、CLS/RLS 权限策略管理。
 */
@RestController
@RequestMapping("/api/v1")
public class GovernanceController {

    private final LineageParserService lineageService;
    private final DqcRuleEngine dqcRuleEngine;
    private final SecurityPolicyService securityPolicyService;

    public GovernanceController(LineageParserService lineageService,
                                DqcRuleEngine dqcRuleEngine,
                                SecurityPolicyService securityPolicyService) {
        this.lineageService = lineageService;
        this.dqcRuleEngine = dqcRuleEngine;
        this.securityPolicyService = securityPolicyService;
    }

    @PostMapping("/governance/lineage/parse")
    public Map<String, Object> parseOnly(@RequestBody Map<String, String> body) {
        return ok(Map.of("upstreamTables", lineageService.extractUpstreamTables(body.getOrDefault("sql", ""))));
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

    @GetMapping("/catalog/metrics/{metricCode}/lineage")
    public Map<String, Object> metricLineage(@PathVariable String metricCode,
                                             @RequestParam(defaultValue = "3") int depth) {
        return ok(lineageService.getMetricLineage(metricCode, depth));
    }

    @GetMapping("/governance/dqc/rules")
    public Map<String, Object> listRules(@RequestParam(required = false) Long tableId) {
        return ok(Map.of("items", dqcRuleEngine.listRules(tableId)));
    }

    @PostMapping("/governance/dqc/rules")
    public Map<String, Object> createRule(@Valid @RequestBody DqcRuleRequest req) {
        return ok(dqcRuleEngine.createRule(req));
    }

    @DeleteMapping("/governance/dqc/rules/{ruleId}")
    public Map<String, Object> deleteRule(@PathVariable Long ruleId) {
        dqcRuleEngine.deleteRule(ruleId);
        return ok(Map.of("deleted", ruleId));
    }

    @PostMapping("/governance/dqc/run/{tableId}")
    public Map<String, Object> runDqc(@PathVariable Long tableId) {
        return ok(Map.of("results", dqcRuleEngine.runRulesForTable(tableId)));
    }

    @GetMapping("/governance/dqc/logs")
    public Map<String, Object> listDqcLogs(@RequestParam(required = false) Long tableId,
                                           @RequestParam(defaultValue = "50") int limit) {
        return ok(Map.of("items", dqcRuleEngine.listLogs(tableId, limit)));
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
                body.get("priority") instanceof Number n ? n.intValue() : 100));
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
                body.get("maskExpr") == null ? null : String.valueOf(body.get("maskExpr"))));
    }

    @DeleteMapping("/governance/security/cls/{id}")
    public Map<String, Object> deleteCls(@PathVariable Long id) {
        securityPolicyService.deleteClsPolicy(id);
        return ok(Map.of("deleted", id));
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
