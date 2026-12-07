package com.minidmp.api;

import com.minidmp.scheduler.AlertNotificationService;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 运维告警通道与发送历史 REST 控制器。
 */
@RestController
@RequestMapping("/api/v1/alerts")
public class AlertController {

    private final AlertNotificationService alertService;

    public AlertController(AlertNotificationService alertService) {
        this.alertService = alertService;
    }

    @GetMapping("/channels")
    public Map<String, Object> listChannels() {
        return ok(Map.of("items", alertService.listChannels()));
    }

    @PostMapping("/channels")
    public Map<String, Object> saveChannel(@RequestBody Map<String, Object> body) {
        return ok(alertService.saveChannel(body));
    }

    @DeleteMapping("/channels/{code}")
    public Map<String, Object> deleteChannel(@PathVariable String code) {
        alertService.deleteChannel(code);
        return ok(Map.of("deleted", code));
    }

    @PostMapping("/channels/{code}/test")
    public Map<String, Object> testChannel(@PathVariable String code) {
        return ok(alertService.testChannel(code));
    }

    @GetMapping("/logs")
    public Map<String, Object> listLogs(@RequestParam(defaultValue = "50") int limit) {
        return ok(Map.of("items", alertService.listAlertLogs(limit)));
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
