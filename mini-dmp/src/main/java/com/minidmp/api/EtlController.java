package com.minidmp.api;

import com.minidmp.etl.EtlMdiService;
import com.minidmp.etl.EtlTransformService;
import com.minidmp.etl.EtlUnitTestService;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 可视化 ETL（Kettle + Apache Hop 风格转换、单元测试与元数据注入 MDI）REST 控制器。
 */
@RestController
@RequestMapping("/api/v1/etl")
public class EtlController {

    private final EtlTransformService etlTransformService;
    private final EtlUnitTestService etlUnitTestService;
    private final EtlMdiService etlMdiService;

    public EtlController(EtlTransformService etlTransformService,
                         EtlUnitTestService etlUnitTestService,
                         EtlMdiService etlMdiService) {
        this.etlTransformService = etlTransformService;
        this.etlUnitTestService = etlUnitTestService;
        this.etlMdiService = etlMdiService;
    }

    @GetMapping("/transforms")
    public Map<String, Object> listTransforms() {
        return ok(Map.of("items", etlTransformService.listTransforms()));
    }

    @PostMapping("/transforms")
    public Map<String, Object> saveTransform(@RequestBody Map<String, Object> body) {
        return ok(etlTransformService.saveTransform(body));
    }

    @DeleteMapping("/transforms/{code}")
    public Map<String, Object> deleteTransform(@PathVariable String code) {
        etlTransformService.deleteTransform(code);
        return ok(Map.of("deleted", code));
    }

    @SuppressWarnings("unchecked")
    @PostMapping("/schema")
    public Map<String, Object> inferSchema(@RequestBody Map<String, Object> body) {
        Map<String, Object> graph = (Map<String, Object>) body.getOrDefault("graph", body);
        return ok(Map.of("schemas", etlTransformService.inferSchema(graph)));
    }

    @SuppressWarnings("unchecked")
    @PostMapping("/preview")
    public Map<String, Object> previewStep(@RequestBody Map<String, Object> body) {
        Map<String, Object> graph = (Map<String, Object>) body.get("graph");
        String stepId = String.valueOf(body.getOrDefault("stepId", ""));
        int limit = body.get("limit") instanceof Number n ? n.intValue() : 50;
        return ok(etlTransformService.previewStep(graph, stepId, limit));
    }

    @SuppressWarnings("unchecked")
    @PostMapping("/compile-sql")
    public Map<String, Object> compileSql(@RequestBody Map<String, Object> body) {
        Map<String, Object> graph = (Map<String, Object>) body.getOrDefault("graph", body);
        return ok(etlTransformService.compilePushdownSql(graph));
    }

    @PostMapping("/transforms/{code}/run")
    public Map<String, Object> runTransform(@PathVariable String code) {
        return ok(etlTransformService.executeTransform(code, "MANUAL"));
    }

    @PostMapping("/transforms/{code}/stream/start")
    public Map<String, Object> startStreamingTransform(
            @PathVariable String code,
            @RequestBody(required = false) Map<String, Object> body) {
        return ok(etlTransformService.startStreamingTransform(code, body));
    }

    @PostMapping("/transforms/{code}/stream/stop")
    public Map<String, Object> stopStreamingTransform(@PathVariable String code) {
        return ok(etlTransformService.stopStreamingTransform(code));
    }

    @GetMapping("/transforms/{code}/stream/status")
    public Map<String, Object> getStreamingStatus(@PathVariable String code) {
        return ok(etlTransformService.getStreamingStatus(code));
    }

    @GetMapping("/streams/running")
    public Map<String, Object> listRunningStreams() {
        return ok(Map.of("items", etlTransformService.listRunningStreams()));
    }

    @GetMapping("/checkpoints")
    public Map<String, Object> listCheckpoints(@RequestParam(required = false) String transformCode) {
        return ok(Map.of("items", etlTransformService.listCheckpoints(transformCode)));
    }

    @DeleteMapping("/checkpoints/{transformCode}")
    public Map<String, Object> resetCheckpoint(@PathVariable String transformCode) {
        return ok(etlTransformService.resetCheckpoint(transformCode));
    }

    @GetMapping("/logs")
    public Map<String, Object> listLogs(
            @RequestParam(required = false) String transformCode,
            @RequestParam(defaultValue = "30") int limit) {
        return ok(Map.of("items", etlTransformService.listLogs(transformCode, limit)));
    }

    // ========== Apache Hop 风格画布单元测试（Golden Data Set） ==========

    @GetMapping("/transforms/{code}/tests")
    public Map<String, Object> listUnitTests(@PathVariable String code) {
        return ok(Map.of("items", etlUnitTestService.listUnitTests(code)));
    }

    @PostMapping("/tests")
    public Map<String, Object> saveUnitTest(@RequestBody Map<String, Object> body) {
        return ok(etlUnitTestService.saveUnitTest(body));
    }

    @DeleteMapping("/tests/{testCode}")
    public Map<String, Object> deleteUnitTest(@PathVariable String testCode) {
        etlUnitTestService.deleteUnitTest(testCode);
        return ok(Map.of("deleted", testCode));
    }

    @SuppressWarnings("unchecked")
    @PostMapping("/tests/{testCode}/run")
    public Map<String, Object> runUnitTest(
            @PathVariable String testCode,
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> graph = body == null ? null : (Map<String, Object>) body.get("graph");
        return ok(etlUnitTestService.runUnitTest(testCode, graph));
    }

    @SuppressWarnings("unchecked")
    @PostMapping("/transforms/{code}/tests/run-all")
    public Map<String, Object> runAllUnitTests(
            @PathVariable String code,
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> graph = body == null ? null : (Map<String, Object>) body.get("graph");
        return ok(etlUnitTestService.runAllForTransform(code, graph));
    }

    // ========== Apache Hop / Kettle 元数据注入（MDI 批量模板） ==========

    @GetMapping("/mdi")
    public Map<String, Object> listMdiJobs() {
        return ok(Map.of("items", etlMdiService.listMdiJobs()));
    }

    @PostMapping("/mdi")
    public Map<String, Object> saveMdiJob(@RequestBody Map<String, Object> body) {
        return ok(etlMdiService.saveMdiJob(body));
    }

    @DeleteMapping("/mdi/{code}")
    public Map<String, Object> deleteMdiJob(@PathVariable String code) {
        etlMdiService.deleteMdiJob(code);
        return ok(Map.of("deleted", code));
    }

    @PostMapping("/mdi/{code}/run")
    public Map<String, Object> runMdiJob(@PathVariable String code) {
        return ok(etlMdiService.executeMdiJob(code));
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
