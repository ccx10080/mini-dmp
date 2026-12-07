package com.minidmp.api;

import com.minidmp.governance.ReconcileService;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ODS 与生产库数据对账及差异一键补齐 API。
 */
@RestController
@RequestMapping("/api/v1/reconcile")
public class ReconcileController {

    private final ReconcileService reconcileService;

    public ReconcileController(ReconcileService reconcileService) {
        this.reconcileService = reconcileService;
    }

    @GetMapping("/rules")
    public Map<String, Object> listRules() {
        return ok(Map.of("items", reconcileService.listRules()));
    }

    @PostMapping("/rules")
    public Map<String, Object> saveRule(@RequestBody Map<String, Object> body) {
        return ok(reconcileService.saveRule(body));
    }

    @DeleteMapping("/rules/{ruleCode}")
    public Map<String, Object> deleteRule(@PathVariable String ruleCode) {
        reconcileService.deleteRule(ruleCode);
        return ok(Map.of("deleted", ruleCode));
    }

    @PostMapping("/rules/{ruleCode}/run")
    public Map<String, Object> runRule(@PathVariable String ruleCode) {
        return ok(reconcileService.runReconcile(ruleCode));
    }

    @PostMapping("/runs/{runId}/heal")
    public Map<String, Object> healRun(@PathVariable Long runId,
                                       @RequestBody(required = false) Map<String, String> body) {
        String mode = body == null ? "AUTO" : body.getOrDefault("mode", "AUTO");
        return ok(reconcileService.healRun(runId, mode));
    }

    @GetMapping("/runs")
    public Map<String, Object> listRuns(@RequestParam(defaultValue = "30") int limit) {
        return ok(Map.of("items", reconcileService.listRuns(limit)));
    }

    @PostMapping("/demo/inject-diff")
    public Map<String, Object> injectDemoDiff() {
        return ok(reconcileService.injectDemoDiscrepancy());
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
