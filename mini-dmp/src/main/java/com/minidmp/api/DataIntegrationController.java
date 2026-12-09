package com.minidmp.api;

import com.minidmp.sync.BatchSyncTaskRequest;
import com.minidmp.sync.DataIntegrationService;
import com.minidmp.sync.SyncTaskRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据集成中心 API：管理入仓采集、数据共享、跨库直传与整库批量同步任务，支持源表/字段自动联动与执行日志查询。
 */
@RestController
@RequestMapping("/api/v1/integration")
public class DataIntegrationController {

    private final DataIntegrationService service;

    public DataIntegrationController(DataIntegrationService service) {
        this.service = service;
    }

    @GetMapping("/tasks")
    public Map<String, Object> listTasks(@RequestParam(required = false) String direction,
                                         @RequestParam(required = false) String batchGroup) {
        return ok(Map.of("items", service.listTasks(direction, batchGroup)));
    }

    @PostMapping("/tasks")
    public Map<String, Object> saveTask(@Valid @RequestBody SyncTaskRequest req) {
        return ok(service.saveTask(req));
    }

    @PostMapping("/tasks/batch")
    public Map<String, Object> createBatchTasks(@Valid @RequestBody BatchSyncTaskRequest req) {
        return ok(service.createBatchTasks(req));
    }

    @PostMapping("/tasks/batch-run")
    public Map<String, Object> runBatchTasks(@RequestBody Map<String, Object> body) {
        List<String> taskCodes = body.get("taskCodes") instanceof List<?> list
                ? list.stream().map(String::valueOf).toList() : List.of();
        String batchGroup = body.get("batchGroup") == null ? null : String.valueOf(body.get("batchGroup"));
        Integer concurrency = body.get("concurrency") instanceof Number n ? n.intValue() : 2;
        return ok(service.executeBatchTasks(taskCodes, batchGroup, concurrency));
    }

    @PostMapping("/tasks/batch-delete")
    public Map<String, Object> deleteBatchTasks(@RequestBody Map<String, Object> body) {
        List<String> taskCodes = body.get("taskCodes") instanceof List<?> list
                ? list.stream().map(String::valueOf).toList() : List.of();
        return ok(service.deleteBatchTasks(taskCodes));
    }

    @DeleteMapping("/tasks/{taskCode}")
    public Map<String, Object> deleteTask(@PathVariable String taskCode) {
        service.deleteTask(taskCode);
        return ok(Map.of("deleted", taskCode));
    }

    @PostMapping("/tasks/{taskCode}/run")
    public Map<String, Object> runTask(@PathVariable String taskCode) {
        return ok(service.executeTask(taskCode, "MANUAL"));
    }

    @PostMapping("/tasks/{taskCode}/resume")
    public Map<String, Object> resumeTask(@PathVariable String taskCode,
                                          @RequestParam(required = false) String runId,
                                          @RequestBody(required = false) Map<String, Object> body) {
        String resolvedRunId = (runId != null && !runId.isBlank())
                ? runId
                : (body != null && body.get("runId") != null ? String.valueOf(body.get("runId")) : null);
        return ok(service.resumeTask(taskCode, resolvedRunId));
    }

    @GetMapping("/checkpoints")
    public Map<String, Object> listCheckpoints(@RequestParam(required = false) String taskCode,
                                               @RequestParam(required = false) String runId,
                                               @RequestParam(defaultValue = "100") int limit) {
        return ok(Map.of("items", service.listShardCheckpoints(taskCode, runId, limit)));
    }

    @GetMapping("/logs")
    public Map<String, Object> listLogs(@RequestParam(required = false) String taskCode,
                                        @RequestParam(defaultValue = "50") int limit) {
        return ok(Map.of("items", service.listLogs(taskCode, limit)));
    }

    @GetMapping("/dirty-records")
    public Map<String, Object> listDirtyRecords(@RequestParam(required = false) String taskCode,
                                                @RequestParam(required = false) String runId,
                                                @RequestParam(defaultValue = "100") int limit) {
        return ok(Map.of("items", service.listDirtyRecords(taskCode, runId, limit)));
    }

    @GetMapping("/introspect/tables")
    public Map<String, Object> introspectTables(@RequestParam String datasourceCode) {
        return ok(Map.of("items", service.listSourceTables(datasourceCode)));
    }

    @GetMapping("/introspect/tables-detail")
    public Map<String, Object> introspectTablesDetail(@RequestParam String datasourceCode) {
        return ok(Map.of("items", service.listSourceTablesWithMeta(datasourceCode)));
    }

    @GetMapping("/introspect/columns")
    public Map<String, Object> introspectColumns(@RequestParam String datasourceCode,
                                                 @RequestParam String tableName) {
        return ok(Map.of("items", service.listSourceColumns(datasourceCode, tableName)));
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
