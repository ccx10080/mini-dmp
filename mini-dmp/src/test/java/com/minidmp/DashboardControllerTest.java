package com.minidmp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.api.DashboardController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DashboardControllerTest {

    private DashboardController controller;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:dash_test_" + System.nanoTime() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
                "sa",
                ""
        );
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        controller = new DashboardController(jdbc, new ObjectMapper());
        controller.init();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldSeedAndSupportFullCrudPublishClone() throws Exception {
        Map<String, Object> listRes = controller.listDashboards();
        Map<String, Object> listData = (Map<String, Object>) listRes.get("data");
        List<Map<String, Object>> items = (List<Map<String, Object>>) listData.get("items");
        assertEquals(1, items.size());
        assertEquals("dash_exec_overview", items.get(0).get("id"));
        assertEquals("PUBLISHED", items.get(0).get("status"));
        List<Map<String, Object>> seededWidgets = (List<Map<String, Object>>) items.get(0).get("widgets");
        assertTrue(seededWidgets.stream().anyMatch(w -> "chinese-report".equals(w.get("type"))
                && "w_chinese_report".equals(w.get("id"))));

        // Save new dashboard
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", "渠道转化专项看板");
        payload.put("folder", "渠道分析");
        payload.put("status", "DRAFT");
        payload.put("widgets", List.of(Map.of(
                "id", "w1",
                "type", "markdown-text",
                "title", "说明",
                "pos", Map.of("x", 0, "y", 0, "w", 6, "h", 3),
                "props", Map.of("content", "Hello")
        )));

        Map<String, Object> saved = (Map<String, Object>) controller.saveDashboard(payload).get("data");
        String newId = String.valueOf(saved.get("id"));
        String shortCode = String.valueOf(saved.get("shortCode"));
        assertEquals(1, ((Number) saved.get("versionNo")).intValue());
        assertNotNull(shortCode);

        // Draft cannot be resolved via public short link
        assertThrows(IllegalArgumentException.class, () -> controller.getPublishedDashboard(shortCode));

        // Update bumps version
        saved.put("name", "渠道转化专项看板 v2");
        Map<String, Object> updated = (Map<String, Object>) controller.saveDashboard(saved).get("data");
        assertEquals(2, ((Number) updated.get("versionNo")).intValue());

        // Publish allows public short link resolution
        controller.publishDashboard(newId, Map.of("status", "PUBLISHED"));
        Map<String, Object> pub = (Map<String, Object>) controller.getPublishedDashboard(shortCode).get("data");
        assertEquals("渠道转化专项看板 v2", pub.get("name"));

        // Clone creates draft copy with new id
        Map<String, Object> cloned = (Map<String, Object>) controller.cloneDashboard(newId).get("data");
        assertNotEquals(newId, cloned.get("id"));
        assertEquals("DRAFT", cloned.get("status"));

        // Delete removes dashboard
        Map<String, Object> del = (Map<String, Object>) controller.deleteDashboard(newId).get("data");
        assertEquals(true, del.get("deleted"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldSupportSubscriptionsAndPublicAccessPolicy() throws Exception {
        Map<String, Object> subPayload = new LinkedHashMap<>();
        subPayload.put("subName", "每日晨报推送");
        subPayload.put("dashboardId", "dash_exec_overview");
        subPayload.put("cronExpression", "0 0 9 * * ?");
        subPayload.put("channelCode", "alert_feishu_ops");
        subPayload.put("viewerRole", "east_manager");
        subPayload.put("notifyMode", "ALERT_ONLY");
        subPayload.put("enabled", true);

        Map<String, Object> savedSub = (Map<String, Object>) controller.saveSubscription(subPayload).get("data");
        String subId = String.valueOf(savedSub.get("subId"));
        assertEquals("每日晨报推送", savedSub.get("subName"));

        Map<String, Object> trigRes = (Map<String, Object>) controller.triggerSubscription(
                subId, Map.of("alertSummary", "GMV 低于阈值")).get("data");
        assertEquals("DRY_RUN", trigRes.get("status"));

        Map<String, Object> logsData = (Map<String, Object>) controller.listSubscriptionLogs("dash_exec_overview", 10).get("data");
        List<Map<String, Object>> logs = (List<Map<String, Object>>) logsData.get("items");
        assertEquals(1, logs.size());

        // Disable public short link via accessPolicy
        Map<String, Object> overview = (Map<String, Object>) controller.getDashboard("dash_exec_overview").get("data");
        overview.put("accessPolicy", Map.of("allowPublicLink", false, "allowedRoles", List.of("admin")));
        controller.saveDashboard(overview);
        assertThrows(IllegalArgumentException.class, () -> controller.getPublishedDashboard("exec0001"));
    }
}
