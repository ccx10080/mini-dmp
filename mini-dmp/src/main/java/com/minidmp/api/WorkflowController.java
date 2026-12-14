package com.minidmp.api;

import com.minidmp.workflow.WaitingWorkflowRecoveryScheduler;
import com.minidmp.workflow.WorkflowDagEngine;
import com.minidmp.workflow.WorkflowDependencyService;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据研发工作台（DAG 流水线）REST 控制器。
 */
@RestController
@RequestMapping("/api/v1/workflows")
public class WorkflowController {

    private final WorkflowDagEngine dagEngine;
    private final WorkflowDependencyService dependencyService;
    private final WaitingWorkflowRecoveryScheduler recoveryScheduler;

    public WorkflowController(WorkflowDagEngine dagEngine,
                              WorkflowDependencyService dependencyService,
                              WaitingWorkflowRecoveryScheduler recoveryScheduler) {
        this.dagEngine = dagEngine;
        this.dependencyService = dependencyService;
        this.recoveryScheduler = recoveryScheduler;
    }

    @GetMapping
    public Map<String, Object> list() {
        return ok(Map.of("items", dagEngine.listWorkflows()));
    }

    @PostMapping
    public Map<String, Object> save(@RequestBody Map<String, Object> body) {
        return ok(dagEngine.saveWorkflow(body));
    }

    @DeleteMapping("/{code}")
    public Map<String, Object> delete(@PathVariable String code) {
        dagEngine.deleteWorkflow(code);
        return ok(Map.of("deleted", code));
    }

    @PostMapping("/{code}/run")
    public Map<String, Object> run(@PathVariable String code,
                                   @RequestParam(defaultValue = "false") boolean async,
                                   @RequestParam(defaultValue = "false") boolean skipDependencies) {
        if (async) {
            return ok(dagEngine.submitWorkflowAsync(code, "MANUAL", skipDependencies));
        }
        return ok(dagEngine.executeWorkflow(code, "MANUAL", skipDependencies));
    }

    @PostMapping("/{code}/backfill")
    public Map<String, Object> backfill(@PathVariable String code, @RequestBody Map<String, Object> body) {
        String startDate = String.valueOf(body.getOrDefault("startDate", ""));
        String endDate = String.valueOf(body.getOrDefault("endDate", ""));
        boolean stopOnError = !Boolean.FALSE.equals(body.get("stopOnError"));
        return ok(dagEngine.backfillWorkflow(code, startDate, endDate, stopOnError));
    }

    @GetMapping("/{code}/instances")
    public Map<String, Object> instances(@PathVariable String code, @RequestParam(defaultValue = "20") int limit) {
        return ok(Map.of("items", dagEngine.listInstances(code, limit)));
    }

    @GetMapping("/instances/{id}")
    public Map<String, Object> instanceDetail(@PathVariable long id) {
        return ok(dagEngine.getInstance(id));
    }

    @PostMapping("/instances/{id}/stop")
    public Map<String, Object> stopInstance(@PathVariable long id) {
        return ok(dagEngine.stopInstance(id));
    }

    @PostMapping("/instances/{id}/force-run")
    public Map<String, Object> forceRunInstance(@PathVariable long id) {
        return ok(dagEngine.forceRunWaitingInstance(id));
    }

    @GetMapping("/{code}/dependencies")
    public Map<String, Object> listDependencies(@PathVariable String code) {
        return ok(Map.of("items", dependencyService.listDependencies(code)));
    }

    @PutMapping("/{code}/dependencies")
    @SuppressWarnings("unchecked")
    public Map<String, Object> saveDependencies(@PathVariable String code, @RequestBody Map<String, Object> body) {
        List<Map<String, Object>> items = body.get("items") instanceof List<?> list
                ? (List<Map<String, Object>>) list
                : List.of();
        return ok(Map.of("items", dependencyService.saveDependencies(code, items)));
    }

    @PostMapping("/waiting/scan")
    public Map<String, Object> scanWaitingNow() {
        return ok(Map.of("resumedCount", recoveryScheduler.scanOnce()));
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
