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
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 基于 Hazelcast Jet 的 Kafka 实时流入仓管理 API（支持 JSON Path 拆列映射与死信队列 DLQ 审计/重放）。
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
                                           @RequestParam(defaultValue = "50") int count,
                                           @RequestParam(defaultValue = "0") int dirtyCount) {
        return ok(kafkaJetStreamService.simulateJetStream(jobCode, count, dirtyCount));
    }

    @GetMapping("/jobs/{jobCode}/preview")
    public Map<String, Object> previewTarget(@PathVariable String jobCode,
                                             @RequestParam(defaultValue = "30") int limit) {
        return ok(Map.of("items", kafkaJetStreamService.previewTargetTable(jobCode, limit)));
    }

    @GetMapping("/jobs/{jobCode}/dlq")
    public Map<String, Object> listDlq(@PathVariable String jobCode,
                                       @RequestParam(required = false) String status,
                                       @RequestParam(defaultValue = "100") int limit) {
        return ok(Map.of("items", kafkaJetStreamService.listDlqRecords(jobCode, status, limit)));
    }

    @PostMapping("/jobs/{jobCode}/dlq/replay")
    public Map<String, Object> replayDlq(@PathVariable String jobCode,
                                         @RequestBody(required = false) Map<String, Object> body) {
        List<Long> dlqIds = List.of();
        String overridePayload = null;
        if (body != null) {
            if (body.get("dlqIds") instanceof List<?> list) {
                dlqIds = list.stream()
                        .filter(o -> o instanceof Number || (o instanceof String s && !s.isBlank()))
                        .map(o -> o instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(o)))
                        .toList();
            }
            if (body.get("overridePayload") != null) {
                overridePayload = String.valueOf(body.get("overridePayload"));
            }
        }
        return ok(kafkaJetStreamService.replayDlqRecords(jobCode, dlqIds, overridePayload));
    }

    @DeleteMapping("/jobs/{jobCode}/dlq")
    public Map<String, Object> clearDlq(@PathVariable String jobCode,
                                        @RequestParam(required = false) String status) {
        return ok(kafkaJetStreamService.clearDlqRecords(jobCode, status));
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
