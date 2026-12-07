package com.minidmp.api;

import com.minidmp.env.EnvironmentContext;
import com.minidmp.env.EnvironmentService;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/environments")
public class EnvironmentController {

    private final EnvironmentService environmentService;

    public EnvironmentController(EnvironmentService environmentService) {
        this.environmentService = environmentService;
    }

    @GetMapping
    public Map<String, Object> listEnvironments() {
        return ok(Map.of(
                "currentEnv", EnvironmentContext.currentEnv(),
                "items", environmentService.listEnvironments()
        ));
    }

    @PutMapping("/{envCode}")
    public Map<String, Object> updateEnvironment(
            @PathVariable String envCode,
            @RequestBody Map<String, Object> body) {
        return ok(environmentService.updateEnvironment(envCode, body));
    }

    @PostMapping("/preview-routing")
    public Map<String, Object> previewRouting(@RequestBody Map<String, Object> body) {
        String transformCode = String.valueOf(body.getOrDefault("transformCode", "")).trim();
        String targetEnv = String.valueOf(body.getOrDefault("targetEnv", EnvironmentContext.currentEnv())).trim();
        return ok(environmentService.previewEtlRouting(transformCode, targetEnv));
    }

    @PostMapping("/promote")
    public Map<String, Object> promote(@RequestBody Map<String, Object> body) {
        return ok(environmentService.promoteAsset(body));
    }

    @PostMapping("/releases/{id}/rollback")
    public Map<String, Object> rollback(@PathVariable Long id) {
        return ok(environmentService.rollbackRelease(id));
    }

    @GetMapping("/releases")
    public Map<String, Object> listReleases(
            @RequestParam(required = false) String assetCode,
            @RequestParam(required = false) String toEnv,
            @RequestParam(defaultValue = "30") int limit) {
        return ok(Map.of("items", environmentService.listReleases(assetCode, toEnv, limit)));
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
