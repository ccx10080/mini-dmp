package com.minidmp.api;

import com.minidmp.modeling.WarehouseModelingService;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 物理数仓建模 API：分层规范、物理表设计 CRUD、逆向导入、合规校验、多方言 DDL 预览与一键物化发布。
 */
@RestController
@RequestMapping("/api/v1/modeling")
public class WarehouseModelingController {

    private final WarehouseModelingService modelingService;

    public WarehouseModelingController(WarehouseModelingService modelingService) {
        this.modelingService = modelingService;
    }

    @GetMapping("/layers")
    public Map<String, Object> listLayers() {
        return ok(Map.of("items", modelingService.listLayers()));
    }

    @PutMapping("/layers/{layerCode}")
    public Map<String, Object> updateLayer(@PathVariable String layerCode,
                                           @RequestBody Map<String, Object> body) {
        return ok(modelingService.updateLayer(layerCode, body));
    }

    @GetMapping("/domains")
    public Map<String, Object> listDomains() {
        return ok(Map.of("items", modelingService.listDomains()));
    }

    @GetMapping("/tables")
    public Map<String, Object> listTables(@RequestParam(required = false) String layerCode,
                                          @RequestParam(required = false) String domainCode,
                                          @RequestParam(required = false) String status,
                                          @RequestParam(required = false) String keyword) {
        return ok(Map.of("items", modelingService.listTables(layerCode, domainCode, status, keyword)));
    }

    @GetMapping("/tables/{id}")
    public Map<String, Object> getTable(@PathVariable Long id) {
        return ok(modelingService.getTable(id));
    }

    @PostMapping("/tables")
    public Map<String, Object> createTable(@RequestBody Map<String, Object> body,
                                           @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String operator) {
        return ok(modelingService.createTable(body, operator));
    }

    @PutMapping("/tables/{id}")
    public Map<String, Object> updateTable(@PathVariable Long id,
                                           @RequestBody Map<String, Object> body,
                                           @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String operator) {
        return ok(modelingService.updateTable(id, body, operator));
    }

    @DeleteMapping("/tables/{id}")
    public Map<String, Object> deleteTable(@PathVariable Long id) {
        modelingService.deleteTable(id);
        return ok(Map.of("deleted", id));
    }

    @PostMapping("/tables/reverse-import")
    public Map<String, Object> reverseImport(@RequestBody Map<String, Object> body,
                                             @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String operator) {
        Object rawId = body.get("tableAssetId");
        if (!(rawId instanceof Number n)) {
            throw new IllegalArgumentException("tableAssetId 不能为空");
        }
        return ok(modelingService.reverseImportFromAsset(n.longValue(), operator));
    }

    @PostMapping("/tables/{id}/validate")
    public Map<String, Object> validateTable(@PathVariable Long id) {
        return ok(modelingService.validateTable(id));
    }

    @GetMapping("/tables/{id}/ddl")
    public Map<String, Object> previewDdl(@PathVariable Long id,
                                          @RequestParam(required = false) String dialect) {
        return ok(modelingService.generateDdl(id, dialect));
    }

    @PostMapping("/tables/{id}/materialize")
    public Map<String, Object> materializeTable(@PathVariable Long id,
                                                @RequestBody(required = false) Map<String, Object> body,
                                                @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String operator) {
        return ok(modelingService.materializeTable(id, body, operator));
    }

    @GetMapping("/tables/{id}/versions")
    public Map<String, Object> listVersions(@PathVariable Long id) {
        return ok(Map.of("items", modelingService.listVersions(id)));
    }

    @PostMapping("/tables/{id}/generate-dqc")
    public Map<String, Object> generateDqc(@PathVariable Long id,
                                           @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String operator) {
        return ok(modelingService.generateDqcRules(id, operator));
    }

    @PostMapping("/tables/{id}/generate-workflow")
    public Map<String, Object> generateWorkflow(@PathVariable Long id,
                                                @RequestBody(required = false) Map<String, Object> body,
                                                @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String operator) {
        return ok(modelingService.generateWorkflowTemplate(id, body, operator));
    }

    @PostMapping("/tables/{id}/push-semantic")
    public Map<String, Object> pushSemantic(@PathVariable Long id,
                                            @RequestBody(required = false) Map<String, Object> body,
                                            @RequestHeader(value = "X-User-Id", defaultValue = "data_team") String operator) {
        return ok(modelingService.pushToSemanticModel(id, body, operator));
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
