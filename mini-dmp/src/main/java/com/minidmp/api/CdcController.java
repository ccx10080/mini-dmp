package com.minidmp.api;

import com.minidmp.cdc.CdcEngineService;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/cdc")
public class CdcController {

    private final CdcEngineService cdcEngineService;

    public CdcController(CdcEngineService cdcEngineService) {
        this.cdcEngineService = cdcEngineService;
    }

    @GetMapping("/streams")
    public Map<String, Object> listStreams() {
        return ok(Map.of("items", cdcEngineService.listStreams()));
    }

    @PostMapping("/streams")
    public Map<String, Object> saveStream(@RequestBody Map<String, Object> body) {
        return ok(cdcEngineService.saveStream(body));
    }

    @DeleteMapping("/streams/{code}")
    public Map<String, Object> deleteStream(@PathVariable String code) {
        cdcEngineService.deleteStream(code);
        return ok(Map.of("deleted", code));
    }

    @PostMapping("/streams/{code}/start")
    public Map<String, Object> startStream(@PathVariable String code) {
        return ok(cdcEngineService.startStream(code));
    }

    @PostMapping("/streams/{code}/stop")
    public Map<String, Object> stopStream(@PathVariable String code) {
        return ok(cdcEngineService.stopStream(code));
    }

    @PostMapping("/streams/{code}/poll")
    public Map<String, Object> pollOnce(@PathVariable String code) {
        return ok(cdcEngineService.pollOnce(code));
    }

    @PostMapping("/streams/{code}/reset-snapshot")
    public Map<String, Object> resetSnapshot(@PathVariable String code) {
        return ok(cdcEngineService.resetSnapshot(code));
    }

    @GetMapping("/streams/{code}/events")
    public Map<String, Object> listEvents(
            @PathVariable String code,
            @RequestParam(defaultValue = "50") int limit) {
        return ok(Map.of("items", cdcEngineService.listEvents(code, limit)));
    }

    @GetMapping("/oracle-guide")
    public Map<String, Object> getOracleGuide() {
        return ok(cdcEngineService.getOracleGuide());
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
