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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 指标管理 P2 智能治理与生态能力端到端测试：
 * 1) 治理健康大盘 KPI、问题分类分布、待关注指标与重复口径检测（EXACT_FORMULA）；
 * 2) 指标异常多维归因下钻（baselineDate vs currentDate 维度贡献度分析）；
 * 3) 全量告警一键巡检（evaluate-all）；
 * 4) 标准化指标字典 JSON 导出与批量导入（跳过已存在 / 新建 / 清理）。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:dmp_metric_p2;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "mini-dmp.duckdb.db-path=/tmp/dmp_metric_p2_dw.duckdb",
        "mini-dmp.hazelcast.cluster-name=mini-dmp-metric-p2"
})
@AutoConfigureMockMvc
class MetricGovernanceP2Test {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void testP2OverviewDuplicatesAttributionBatchAlertAndImportExport() throws Exception {
        // =====================================================================
        // 1. 创建两个公式指纹完全一致的指标 -> 验证重复口径检测 & 治理大盘
        // =====================================================================
        assertEquals("OK", postJson("/api/v1/semantic/metrics", Map.ofEntries(
                Map.entry("metricCode", "p2_dup_a"),
                Map.entry("metricName", "P2重复口径测试A"),
                Map.entry("metricType", "ATOMIC"),
                Map.entry("domainCode", "trade"),
                Map.entry("modelCode", "sm_trade_order"),
                Map.entry("aggType", "SUM"),
                Map.entry("formulaExpr", "SUM(t.pay_amt + 10)"),
                Map.entry("unit", "元"),
                Map.entry("bizCaliber", "用于验证公式指纹完全一致时的重复口径识别能力A"),
                Map.entry("bizOwner", "pm_a"),
                Map.entry("techOwner", "dw_a"),
                Map.entry("status", "draft")
        )).path("code").asText());

        assertEquals("OK", postJson("/api/v1/semantic/metrics", Map.ofEntries(
                Map.entry("metricCode", "p2_dup_b"),
                Map.entry("metricName", "P2重复口径测试B"),
                Map.entry("metricType", "ATOMIC"),
                Map.entry("domainCode", "trade"),
                Map.entry("modelCode", "sm_trade_order"),
                Map.entry("aggType", "SUM"),
                Map.entry("formulaExpr", " sum( t.pay_amt+10 ) "),
                Map.entry("unit", ""),
                Map.entry("bizCaliber", "短"),
                Map.entry("bizOwner", ""),
                Map.entry("techOwner", ""),
                Map.entry("status", "draft")
        )).path("code").asText());

        JsonNode dupResp = getJson("/api/v1/semantic/metrics/duplicates?modelCode=sm_trade_order");
        assertEquals("OK", dupResp.path("code").asText());
        JsonNode dupGroups = dupResp.path("data").path("items");
        boolean foundExactGroup = false;
        for (JsonNode g : dupGroups) {
            if ("EXACT_FORMULA".equals(g.path("matchType").asText())
                    && g.path("metrics").toString().contains("p2_dup_a")
                    && g.path("metrics").toString().contains("p2_dup_b")) {
                foundExactGroup = true;
                break;
            }
        }
        assertTrue(foundExactGroup, "应检测到 p2_dup_a 与 p2_dup_b 的 EXACT_FORMULA 重复口径组");

        JsonNode overviewResp = getJson("/api/v1/semantic/metrics/governance/overview?modelCode=sm_trade_order");
        assertEquals("OK", overviewResp.path("code").asText());
        JsonNode kpis = overviewResp.path("data").path("kpis");
        assertTrue(kpis.path("totalMetrics").asInt() >= 2);
        assertTrue(kpis.path("duplicateGroupCount").asInt() >= 1);
        assertTrue(kpis.path("avgComplianceScore").asInt() > 0);
        assertTrue(overviewResp.path("data").path("issueBreakdown").size() >= 1);
        assertTrue(overviewResp.path("data").path("attentionMetrics").size() >= 1);

        // =====================================================================
        // 2. 多维异动归因下钻（自动选取 DuckDB 最近 2 个活跃日期）
        // =====================================================================
        JsonNode attrResp = postJson("/api/v1/semantic/metrics/pay_amount/attribution", Map.of("topN", 5));
        assertEquals("OK", attrResp.path("code").asText());
        JsonNode attr = attrResp.path("data");
        assertTrue(attr.path("sufficientData").asBoolean(), "pay_amount 应具备至少 2 天数据用于归因");
        assertFalse(attr.path("currentDate").asText().isBlank());
        assertFalse(attr.path("baselineDate").asText().isBlank());
        assertNotEquals(attr.path("currentDate").asText(), attr.path("baselineDate").asText());
        assertTrue(attr.path("dimensions").size() >= 1, "应至少返回一个业务维度的归因明细");
        JsonNode firstDim = attr.path("dimensions").get(0);
        assertFalse(firstDim.path("dimCode").asText().isBlank());
        assertTrue(firstDim.path("items").size() >= 1);
        assertTrue(firstDim.path("items").get(0).has("contributionPct"));
        assertTrue(firstDim.path("items").get(0).has("delta"));

        // =====================================================================
        // 3. 全量告警一键巡检（evaluate-all）
        // =====================================================================
        assertEquals("OK", postJson("/api/v1/semantic/metrics/alerts", Map.of(
                "ruleCode", "alert_p2_batch_check",
                "ruleName", "P2全量巡检测试规则",
                "metricCode", "pay_amount",
                "checkType", "THRESHOLD_GT",
                "thresholdValue", 0.0,
                "severity", "WARN",
                "enabled", true
        )).path("code").asText());

        JsonNode evalAllResp = postJson("/api/v1/semantic/metrics/alerts/evaluate-all", Map.of());
        assertEquals("OK", evalAllResp.path("code").asText());
        JsonNode evalData = evalAllResp.path("data");
        assertTrue(evalData.path("totalChecked").asInt() >= 1);
        assertEquals(
                evalData.path("totalChecked").asInt(),
                evalData.path("triggeredCount").asInt() + evalData.path("okCount").asInt() + evalData.path("errorCount").asInt()
        );
        assertTrue(evalData.path("triggeredCount").asInt() >= 1);

        mockMvc.perform(delete("/api/v1/semantic/metrics/alerts/alert_p2_batch_check"))
                .andExpect(status().isOk());

        // =====================================================================
        // 4. 标准化指标字典导出与批量导入
        // =====================================================================
        JsonNode exportResp = getJson("/api/v1/semantic/metrics/export?modelCode=sm_trade_order");
        assertEquals("OK", exportResp.path("code").asText());
        JsonNode bundle = exportResp.path("data");
        assertEquals("mini-dmp-metric-dict/v1", bundle.path("schemaVersion").asText());
        assertTrue(bundle.path("count").asInt() >= 2);
        JsonNode firstExported = bundle.path("metrics").get(0);

        // 非覆盖模式导入已存在指标 -> 应跳过
        JsonNode skipImport = postJson("/api/v1/semantic/metrics/import", Map.of(
                "overwrite", false,
                "metrics", List.of(objectMapper.convertValue(firstExported, Map.class))
        ));
        assertEquals("OK", skipImport.path("code").asText());
        assertEquals(1, skipImport.path("data").path("skippedCount").asInt());
        assertEquals(0, skipImport.path("data").path("importedCount").asInt());

        // 改名作为新指标导入 -> 应成功新建
        @SuppressWarnings("unchecked")
        Map<String, Object> cloned = new LinkedHashMap<>(objectMapper.convertValue(firstExported, Map.class));
        cloned.put("metricCode", "p2_imported_metric");
        cloned.put("metricName", "P2字典导入指标");
        cloned.put("modifierCodes", List.of());
        cloned.put("status", "draft");

        JsonNode newImport = postJson("/api/v1/semantic/metrics/import", Map.of(
                "overwrite", false,
                "metrics", List.of(cloned)
        ));
        assertEquals("OK", newImport.path("code").asText());
        assertEquals(1, newImport.path("data").path("importedCount").asInt());
        assertEquals(0, newImport.path("data").path("failedCount").asInt());

        // 清理测试指标
        mockMvc.perform(delete("/api/v1/semantic/metrics/p2_dup_a")).andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/semantic/metrics/p2_dup_b")).andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/semantic/metrics/p2_imported_metric")).andExpect(status().isOk());
    }

    private JsonNode getJson(String url) throws Exception {
        MvcResult res = mockMvc.perform(get(url).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode postJson(String url, Object body) throws Exception {
        MvcResult res = mockMvc.perform(post(url)
                        .header("X-User-Id", "p2_tester")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}
