package com.minidmp.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 指标管理 P1 治理能力端到端测试：
 * 1) 指标发布/变更/下线审批流（字段级 Diff、审批通过自动生效、驳回、撤回）；
 * 2) 认证等级（GOLD/SILVER/NONE）、安全分级（L1-L4）、标签、规范巡检评分与批量治理；
 * 3) 指标阈值与日环比波动监控规则（DuckDB 实时巡检 + 告警渠道 DRY_RUN 闭环）。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:dmp_metric_p1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "mini-dmp.duckdb.db-path=/tmp/dmp_metric_p1_dw.duckdb",
        "mini-dmp.hazelcast.cluster-name=mini-dmp-metric-p1"
})
@AutoConfigureMockMvc
class MetricGovernanceP1Test {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void testP1ApprovalWorkflowComplianceBatchAndAlerts() throws Exception {
        // =====================================================================
        // 1. 审批流：提交 PUBLISH 审批 -> 字段 Diff -> APPROVE 自动生效
        // =====================================================================
        Map<String, Object> publishPayload = Map.ofEntries(
                Map.entry("metricCode", "p1_approved_gmv"),
                Map.entry("metricName", "P1审批发布实付额"),
                Map.entry("metricType", "ATOMIC"),
                Map.entry("domainCode", "trade"),
                Map.entry("modelCode", "sm_trade_order"),
                Map.entry("aggType", "SUM"),
                Map.entry("formulaExpr", "SUM(t.pay_amt)"),
                Map.entry("unit", "元"),
                Map.entry("bizCaliber", "统计所有已支付订单的实付总金额（审批流发布）"),
                Map.entry("bizOwner", "cfo_office"),
                Map.entry("techOwner", "dw_lead"),
                Map.entry("certLevel", "GOLD"),
                Map.entry("securityLevel", "L3"),
                Map.entry("tags", List.of("核心KPI", "大促")),
                Map.entry("status", "draft")
        );
        JsonNode submitResp = postJson("/api/v1/semantic/metrics/approvals", Map.of(
                "actionType", "PUBLISH",
                "metricCode", "p1_approved_gmv",
                "reason", "大促核心指标上线申请",
                "payload", publishPayload
        ), "alice_analyst");
        assertEquals("OK", submitResp.path("code").asText());
        String reqId1 = submitResp.path("data").path("request_id").asText();
        assertTrue(reqId1.startsWith("apr_"));
        assertEquals("PENDING", submitResp.path("data").path("status").asText());
        assertTrue(submitResp.path("data").path("diffItems").size() >= 3, "新建发布审批应生成字段级 Diff");

        // 审批通过 -> 自动发布生效
        JsonNode approveResp = postJson("/api/v1/semantic/metrics/approvals/" + reqId1 + "/review", Map.of(
                "action", "APPROVE",
                "reviewComment", "口径清晰，准予发布"
        ), "bob_admin");
        assertEquals("OK", approveResp.path("code").asText());
        assertEquals("APPROVED", approveResp.path("data").path("status").asText());
        assertEquals("published", approveResp.path("data").path("appliedMetric").path("status").asText());

        JsonNode createdMetric = findMetric("p1_approved_gmv");
        assertNotNull(createdMetric, "审批通过后指标应出现在列表中");
        assertEquals("published", createdMetric.path("status").asText());
        assertEquals("GOLD", createdMetric.path("certLevel").asText());
        assertEquals("L3", createdMetric.path("securityLevel").asText());
        assertEquals(2, createdMetric.path("tags").size());

        // 提交 UPDATE 审批 -> 校验 Before/After Diff -> 驳回（REJECT）不生效
        Map<String, Object> updatePayload = new java.util.LinkedHashMap<>(publishPayload);
        updatePayload.put("unit", "万元");
        updatePayload.put("bizCaliber", "尝试改成万元单位（应被驳回）");
        JsonNode submitUpdate = postJson("/api/v1/semantic/metrics/approvals", Map.of(
                "actionType", "UPDATE",
                "metricCode", "p1_approved_gmv",
                "reason", "调整单位为万元",
                "payload", updatePayload
        ), "alice_analyst");
        String reqId2 = submitUpdate.path("data").path("request_id").asText();
        assertTrue(submitUpdate.path("data").path("diffItems").toString().contains("万元"));

        JsonNode rejectResp = postJson("/api/v1/semantic/metrics/approvals/" + reqId2 + "/review", Map.of(
                "action", "REJECT",
                "reviewComment", "财务统一保持元为单位"
        ), "bob_admin");
        assertEquals("REJECTED", rejectResp.path("data").path("status").asText());
        assertEquals("元", findMetric("p1_approved_gmv").path("unit").asText(), "驳回后原指标单位不应变化");

        // 提交 DEPRECATE 审批 -> 申请人撤回（WITHDRAW）
        JsonNode submitDep = postJson("/api/v1/semantic/metrics/approvals", Map.of(
                "actionType", "DEPRECATE",
                "metricCode", "p1_approved_gmv",
                "reason", "误操作申请下线"
        ), "alice_analyst");
        String reqId3 = submitDep.path("data").path("request_id").asText();
        JsonNode withdrawResp = postJson("/api/v1/semantic/metrics/approvals/" + reqId3 + "/withdraw", Map.of(), "alice_analyst");
        assertEquals("WITHDRAWN", withdrawResp.path("data").path("status").asText());

        // =====================================================================
        // 2. 规范巡检评分、单指标治理更新与批量治理
        // =====================================================================
        assertEquals("OK", postJson("/api/v1/semantic/metrics", Map.ofEntries(
                Map.entry("metricCode", "p1_incomplete_metric"),
                Map.entry("metricName", "待治理草稿指标"),
                Map.entry("metricType", "ATOMIC"),
                Map.entry("domainCode", "trade"),
                Map.entry("modelCode", "sm_trade_order"),
                Map.entry("aggType", "COUNT"),
                Map.entry("formulaExpr", "COUNT(t.order_id)"),
                Map.entry("bizCaliber", "短"),
                Map.entry("bizOwner", ""),
                Map.entry("techOwner", ""),
                Map.entry("unit", ""),
                Map.entry("status", "draft")
        ), "tester").path("code").asText());

        JsonNode beforeGov = findMetric("p1_incomplete_metric");
        assertNotNull(beforeGov);
        assertTrue(beforeGov.path("complianceScore").asInt() < 60, "缺少口径/负责人/单位时评分应 < 60");
        assertEquals("FAIL", beforeGov.path("complianceLevel").asText());
        assertTrue(beforeGov.path("complianceIssues").size() >= 4);

        // 单指标治理属性补齐 -> 合规评分提升至 PASS
        JsonNode govPatch = patchJson("/api/v1/semantic/metrics/p1_incomplete_metric/governance", Map.of(
                "certLevel", "SILVER",
                "securityLevel", "L2",
                "bizCaliber", "统计平台当日已创建的所有交易订单总数（已补齐规范口径）",
                "bizOwner", "trade_pm",
                "techOwner", "dw_dev",
                "unit", "单",
                "tags", List.of("交易域", "基础指标")
        ));
        assertEquals("OK", govPatch.path("code").asText());

        JsonNode afterGov = findMetric("p1_incomplete_metric");
        assertEquals(100, afterGov.path("complianceScore").asInt(), "草稿指标补齐口径/负责人/单位后应得满分 100");
        assertEquals("PASS", afterGov.path("complianceLevel").asText());
        assertEquals("SILVER", afterGov.path("certLevel").asText());

        // 批量治理：CERTIFY + ADD_TAG + ASSIGN_OWNER + PUBLISH
        JsonNode batchCert = postJson("/api/v1/semantic/metrics/batch-action", Map.of(
                "action", "CERTIFY",
                "metricCodes", List.of("p1_incomplete_metric"),
                "params", Map.of("certLevel", "GOLD", "securityLevel", "L3")
        ), "admin");
        assertEquals(1, batchCert.path("data").path("succeededCount").asInt());

        JsonNode batchTag = postJson("/api/v1/semantic/metrics/batch-action", Map.of(
                "action", "ADD_TAG",
                "metricCodes", List.of("p1_incomplete_metric", "p1_approved_gmv"),
                "params", Map.of("tag", "P1治理")
        ), "admin");
        assertEquals(2, batchTag.path("data").path("succeededCount").asInt());

        JsonNode batchPub = postJson("/api/v1/semantic/metrics/batch-action", Map.of(
                "action", "PUBLISH",
                "metricCodes", List.of("p1_incomplete_metric")
        ), "admin");
        assertEquals(1, batchPub.path("data").path("succeededCount").asInt());

        JsonNode afterBatch = findMetric("p1_incomplete_metric");
        assertEquals("GOLD", afterBatch.path("certLevel").asText());
        assertEquals("L3", afterBatch.path("securityLevel").asText());
        assertEquals("published", afterBatch.path("status").asText());
        assertTrue(afterBatch.path("tags").toString().contains("P1治理"));

        // =====================================================================
        // 3. 指标阈值与日环比波动监控规则（DuckDB 实时巡检 + 告警渠道）
        // =====================================================================
        JsonNode savedRule1 = postJson("/api/v1/semantic/metrics/alerts", Map.of(
                "ruleCode", "alert_p1_pay_gt_zero",
                "ruleName", "实付金额大于零巡检",
                "metricCode", "pay_amount",
                "checkType", "THRESHOLD_GT",
                "thresholdValue", 0.0,
                "channelCode", "alert_feishu_ops",
                "severity", "CRITICAL",
                "enabled", true
        ), "sre_ops");
        assertEquals("OK", savedRule1.path("code").asText());

        JsonNode eval1 = postJson("/api/v1/semantic/metrics/alerts/alert_p1_pay_gt_zero/evaluate", Map.of(), "sre_ops");
        assertEquals("OK", eval1.path("code").asText());
        assertTrue(eval1.path("data").path("triggered").asBoolean(), "种子数据实付金额 > 0 应触发告警");
        assertEquals("TRIGGERED", eval1.path("data").path("status").asText());
        assertTrue(eval1.path("data").path("observedValue").asDouble() > 0.0);
        assertFalse(eval1.path("data").path("notification").isMissingNode(), "触发告警且绑定渠道时应返回通知回执");

        JsonNode savedRule2 = postJson("/api/v1/semantic/metrics/alerts", Map.of(
                "ruleCode", "alert_p1_pay_dod_drop",
                "ruleName", "实付金额日环比暴跌监控",
                "metricCode", "pay_amount",
                "checkType", "DOD_DROP_PCT",
                "thresholdValue", 30.0,
                "severity", "WARN",
                "enabled", true
        ), "sre_ops");
        assertEquals("OK", savedRule2.path("code").asText());

        JsonNode eval2 = postJson("/api/v1/semantic/metrics/alerts/alert_p1_pay_dod_drop/evaluate", Map.of(), "sre_ops");
        assertEquals("OK", eval2.path("code").asText());
        assertTrue(List.of("OK", "TRIGGERED").contains(eval2.path("data").path("status").asText()));

        // 清理告警规则
        mockMvc.perform(delete("/api/v1/semantic/metrics/alerts/alert_p1_pay_gt_zero"))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/semantic/metrics/alerts/alert_p1_pay_dod_drop"))
                .andExpect(status().isOk());
    }

    private JsonNode findMetric(String metricCode) throws Exception {
        JsonNode items = getJson("/api/v1/semantic/metrics?modelCode=sm_trade_order").path("data").path("items");
        for (JsonNode item : items) {
            if (metricCode.equals(item.path("metric_code").asText())) {
                return item;
            }
        }
        return null;
    }

    private JsonNode getJson(String url) throws Exception {
        MvcResult res = mockMvc.perform(get(url).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode postJson(String url, Object body, String userId) throws Exception {
        MvcResult res = mockMvc.perform(post(url)
                        .header("X-User-Id", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode patchJson(String url, Object body) throws Exception {
        MvcResult res = mockMvc.perform(patch(url)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}
