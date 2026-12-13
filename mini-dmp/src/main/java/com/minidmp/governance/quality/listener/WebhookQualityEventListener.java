package com.minidmp.governance.quality.listener;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.governance.quality.spi.QualityEventListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 质量校验结果 Webhook 告警监听器（向后兼容 alert_channels 字段；第 4 项将扩展接入统一 AlertNotificationService）。
 */
@Component
public class WebhookQualityEventListener implements QualityEventListener {

    private static final Logger log = LoggerFactory.getLogger(WebhookQualityEventListener.class);

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public WebhookQualityEventListener(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String name() {
        return "webhook-alert-listener";
    }

    @Override
    public void onCheckCompleted(QualityCheckCompletedEvent event) {
        if (event.dryRun() || event.results() == null) return;
        for (Map<String, Object> item : event.results()) {
            String status = String.valueOf(item.getOrDefault("status", "PASSED"));
            if ("PASSED".equals(status)) continue;
            Object channelsObj = item.get("alertChannels");
            if (channelsObj == null) continue;
            dispatchWebhookAlerts(String.valueOf(channelsObj), item);
        }
    }

    private void dispatchWebhookAlerts(String alertChannelsJson, Map<String, Object> alertPayload) {
        if (alertChannelsJson == null || alertChannelsJson.isBlank() || "[]".equals(alertChannelsJson.trim())) {
            return;
        }
        try {
            List<String> urls = objectMapper.readValue(alertChannelsJson, new TypeReference<>() {});
            String body = objectMapper.writeValueAsString(Map.of("source", "mini-dmp-dqc", "alert", alertPayload));
            for (String url : urls) {
                if (url == null || !url.startsWith("http")) continue;
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(Duration.ofSeconds(3))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build();
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                        .exceptionally(ex -> {
                            log.warn("DQC webhook alert failed for {}: {}", url, ex.getMessage());
                            return null;
                        });
            }
        } catch (Exception e) {
            log.warn("Failed to parse DQC alert channels: {}", e.getMessage());
        }
    }
}
