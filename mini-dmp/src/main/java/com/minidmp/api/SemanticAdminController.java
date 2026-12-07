package com.minidmp.api;

import com.minidmp.semantic.DataModelService;
import com.minidmp.semantic.MetricLifecycleService;
import com.minidmp.semantic.SemanticYamlLoaderService;
import com.minidmp.semantic.model.MetricDefinitionRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 数据模型与指标中心管理 API：星型数据模型 CRUD、YAML 热加载、指标生命周期与版本回滚。
 */
@RestController
@RequestMapping("/api/v1/semantic")
public class SemanticAdminController {

    private final SemanticYamlLoaderService yamlLoaderService;
    private final MetricLifecycleService lifecycleService;
    private final DataModelService dataModelService;

    public SemanticAdminController(SemanticYamlLoaderService yamlLoaderService,
                                   MetricLifecycleService lifecycleService,
                                   DataModelService dataModelService) {
        this.yamlLoaderService = yamlLoaderService;
        this.lifecycleService = lifecycleService;
        this.dataModelService = dataModelService;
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
    public Map<String, Object> changeStatus(@PathVariable String metricCode, @RequestBody Map<String, String> body) {
        return ok(lifecycleService.transitionStatus(metricCode, body.get("status")));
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
