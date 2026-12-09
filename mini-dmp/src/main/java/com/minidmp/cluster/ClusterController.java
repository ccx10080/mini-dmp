package com.minidmp.cluster;

import com.minidmp.common.DmpExecutorPools;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/cluster")
public class ClusterController {

    private final ClusterMonitorService monitorService;

    public ClusterController(ClusterMonitorService monitorService) {
        this.monitorService = monitorService;
    }

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        return ok(monitorService.getClusterOverview());
    }

    @GetMapping("/executors")
    public Map<String, Object> executors() {
        return ok(DmpExecutorPools.getPoolStats());
    }

    @PutMapping("/thresholds")
    public Map<String, Object> updateThresholds(@RequestBody Map<String, Object> body) {
        Double cpu = body.get("cpuThresholdPct") instanceof Number n ? n.doubleValue() : null;
        Double heap = body.get("heapThresholdPct") instanceof Number n ? n.doubleValue() : null;
        Integer slots = body.get("maxSlots") instanceof Number n ? n.intValue() : null;
        return ok(monitorService.updateThresholds(cpu, heap, slots));
    }

    @PostMapping("/nodes/{nodeId}/drain")
    public Map<String, Object> toggleDrain(
            @PathVariable String nodeId,
            @RequestBody Map<String, Object> body) {
        boolean draining = Boolean.TRUE.equals(body.get("draining"));
        monitorService.setNodeDraining(nodeId, draining);
        return ok(monitorService.getClusterOverview());
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
