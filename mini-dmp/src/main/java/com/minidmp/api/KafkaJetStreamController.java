package com.minidmp.api;

import com.minidmp.streaming.KafkaJetStreamService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 基于 Hazelcast Jet 的 Kafka 实时流入仓管理 API。
 */
@RestController
@RequestMapping("/api/v1/streaming/kafka")
public class KafkaJetStreamController {

    private final KafkaJetStreamService kafkaJetStreamService;

    public KafkaJetStreamController(KafkaJetStreamService kafkaJetStreamService) {
        this.kafkaJetStreamService = kafkaJetStreamService;
    }

    @GetMapping("/jobs")
    public Map<String, Object> listJobs() {
        return ok(Map.of("items", kafkaJetStreamService.listJobs()));
    }

    @PostMapping("/jobs")
    public Map<String, Object> saveJob(@RequestBody Map<String, Object> req) {
        return ok(kafkaJetStreamService.saveJob(req));
    }

    @PostMapping("/jobs/{jobCode}/start")
    public Map<String, Object> startJob(@PathVariable String jobCode) {
        return ok(kafkaJetStreamService.startJob(jobCode));
    }

    @PostMapping("/jobs/{jobCode}/stop")
    public Map<String, Object> stopJob(@PathVariable String jobCode) {
        return ok(kafkaJetStreamService.stopJob(jobCode));
    }

    @PostMapping("/jobs/{jobCode}/simulate")
    public Map<String, Object> simulateJob(@PathVariable String jobCode,
                                           @RequestParam(defaultValue = "50") int count) {
        return ok(kafkaJetStreamService.simulateJetStream(jobCode, count));
    }

    @GetMapping("/jobs/{jobCode}/preview")
    public Map<String, Object> previewTarget(@PathVariable String jobCode,
                                             @RequestParam(defaultValue = "30") int limit) {
        return ok(Map.of("items", kafkaJetStreamService.previewTargetTable(jobCode, limit)));
    }

    @DeleteMapping("/jobs/{jobCode}")
    public Map<String, Object> deleteJob(@PathVariable String jobCode) {
        kafkaJetStreamService.deleteJob(jobCode);
        return ok(Map.of("deleted", jobCode));
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("code", "OK");
        res.put("message", "success");
        res.put("trace_id", "tr_" + UUID.randomUUID().toString().substring(0, 8));
        res.put("data", data);
        return res;
    }
}
