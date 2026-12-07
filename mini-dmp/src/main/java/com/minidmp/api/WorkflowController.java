package com.minidmp.api;

import com.minidmp.workflow.WorkflowDagEngine;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 数据研发工作台（DAG 流水线）REST 控制器。
 */
@RestController
@RequestMapping("/api/v1/workflows")
public class WorkflowController {

    private final WorkflowDagEngine dagEngine;

    public WorkflowController(WorkflowDagEngine dagEngine) {
        this.dagEngine = dagEngine;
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
    public Map<String, Object> run(@PathVariable String code) {
        return ok(dagEngine.executeWorkflow(code, "MANUAL"));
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

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
