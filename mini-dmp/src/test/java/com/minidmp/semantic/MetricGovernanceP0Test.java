package com.minidmp.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 指标管理 P0 治理能力端到端测试：
 * 1) 可复用业务限定词库（dmp_metric_modifier）+ 结构化 modifiers_cfg / time_window_cfg 编译与修改联动；
 * 2) 指标变更影响面分析、下线 409 拦截、force 强制下线与草稿/下线安全删除；
 * 3) 近 30 日查询热度（HOT / WARM / ZOMBIE）聚合识别。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:dmp_metric_p0;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "mini-dmp.duckdb.db-path=/tmp/dmp_metric_p0_dw.duckdb",
        "mini-dmp.hazelcast.cluster-name=mini-dmp-metric-p0"
})
@AutoConfigureMockMvc
class MetricGovernanceP0Test {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate metaJdbc;

    @Test
    void testP0ModifiersImpactGuardAndQueryHeat() throws Exception {
        // 1. 校验预置业务限定词已自动初始化
        JsonNode initMods = getJson("/api/v1/semantic/modifiers?modelCode=sm_trade_order").path("data").path("items");
        assertTrue(initMods.isArray() && initMods.size() >= 2, "sm_trade_order 应预置至少 2 个默认业务限定词");

        // 2. 新建自定义业务限定词 mod_p0_vip
        JsonNode savedMod = postJson("/api/v1/semantic/modifiers", Map.of(
                "modifierCode", "mod_p0_vip",
                "modifierName", "P0高价值订单",
                "modelCode", "sm_trade_order",
                "filterExpr", "t.pay_amt >= 100",
                "description", "单笔金额大于等于100元",
                "owner", "qa_owner"
        ));
        assertEquals("OK", savedMod.path("code").asText());
        assertEquals(0, savedMod.path("data").path("referencedCount").asInt());

        // 3. 新建绑定结构化限定词 + 滚动30天时间窗的派生指标 p0_vip_pay_amt
        JsonNode saveDer = postJson("/api/v1/semantic/metrics", Map.ofEntries(
                Map.entry("metricCode", "p0_vip_pay_amt"),
                Map.entry("metricName", "近30天高价值实付金额"),
                Map.entry("metricType", "DERIVED"),
                Map.entry("domainCode", "trade"),
                Map.entry("modelCode", "sm_trade_order"),
                Map.entry("aggType", "SUM"),
                Map.entry("formulaExpr", "{{pay_amount}}"),
                Map.entry("modifierCodes", List.of("mod_p0_vip")),
                Map.entry("timeWindowCfg", Map.of("type", "ROLLING_30D")),
                Map.entry("unit", "元"),
                Map.entry("status", "published")
        ));
        assertEquals("OK", saveDer.path("code").asText());

        // 校验列表返回 modifierCodes / timeWindowCfg / resolvedFormula
        JsonNode derMetric = findMetric("p0_vip_pay_amt");
        assertNotNull(derMetric);
        assertEquals("mod_p0_vip", derMetric.path("modifierCodes").get(0).asText());
        assertEquals("ROLLING_30D", derMetric.path("timeWindowCfg").path("type").asText());
        String resolvedBefore = derMetric.path("resolvedFormula").asText();
        assertTrue(resolvedBefore.contains("t.pay_amt >= 100"), "展开 SQL 应包含限定词条件: " + resolvedBefore);
        assertTrue(resolvedBefore.contains("CASE WHEN"), "展开 SQL 应以 CASE WHEN 包裹限定条件: " + resolvedBefore);

        // 4. 实际在 DuckDB 查询该指标，验证 SQL 编译注入限定词+时间窗且不误命中静态预聚合
        JsonNode q1 = postJson("/api/v1/metrics/query", Map.of(
                "modelCode", "sm_trade_order",
                "dimensions", List.of("pay_date"),
                "metrics", List.of("p0_vip_pay_amt"),
                "useCache", false,
                "limit", 10
        ));
        assertEquals("OK", q1.path("code").asText());
        String compiledSql1 = q1.path("data").path("meta").path("compiledSql").asText();
        assertTrue(compiledSql1.contains("t.pay_amt >= 100"), "编译 SQL 应注入业务限定词: " + compiledSql1);
        assertFalse(q1.path("data").path("meta").path("hitPreAgg").asBoolean(), "含动态时间窗指标不应误命中预聚合");

        // 5. 修改业务限定词条件 -> 自动联动派生指标的展开公式与下次查询 SQL
        assertEquals("OK", postJson("/api/v1/semantic/modifiers", Map.of(
                "modifierCode", "mod_p0_vip",
                "modifierName", "P0高价值订单(升级)",
                "modelCode", "sm_trade_order",
                "filterExpr", "t.pay_amt >= 250",
                "description", "门槛上调至250元",
                "owner", "qa_owner"
        )).path("code").asText());

        JsonNode derMetricAfter = findMetric("p0_vip_pay_amt");
        assertNotNull(derMetricAfter);
        String resolvedAfter = derMetricAfter.path("resolvedFormula").asText();
        assertTrue(resolvedAfter.contains("t.pay_amt >= 250"), "修改限定词后派生指标展开公式应自动联动: " + resolvedAfter);

        // 6. 删除被指标引用的限定词应返回 409 CONFLICT
        mockMvc.perform(delete("/api/v1/semantic/modifiers/mod_p0_vip"))
                .andExpect(status().isConflict());

        // 7. 创建下游复合指标 p0_vip_share 引用 p0_vip_pay_amt -> 校验影响面与下线拦截
        assertEquals("OK", postJson("/api/v1/semantic/metrics", Map.of(
                "metricCode", "p0_vip_share",
                "metricName", "高价值金额占比",
                "metricType", "COMPOSITE",
                "domainCode", "trade",
                "modelCode", "sm_trade_order",
                "aggType", "EXPR",
                "formulaExpr", "({{p0_vip_pay_amt}}) * 1.0 / NULLIF(({{pay_amount}}), 0)",
                "unit", "%",
                "status", "published"
        )).path("code").asText());

        JsonNode impact = getJson("/api/v1/semantic/metrics/p0_vip_pay_amt/impact").path("data");
        assertTrue(impact.path("blockingCount").asInt() >= 1, "存在下游复合指标时 blockingCount 应 >= 1");
        assertFalse(impact.path("canDeprecate").asBoolean());
        assertTrue(impact.path("downstreamMetrics").toString().contains("p0_vip_share"));

        // 普通下线应被 409 拦截
        mockMvc.perform(patch("/api/v1/semantic/metrics/p0_vip_pay_amt/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("status", "deprecated"))))
                .andExpect(status().isConflict());

        // 已发布指标直接删除应被 409 拦截
        mockMvc.perform(delete("/api/v1/semantic/metrics/p0_vip_pay_amt"))
                .andExpect(status().isConflict());

        // 携带 force=true 可强制下线
        MvcResult forceRes = mockMvc.perform(patch("/api/v1/semantic/metrics/p0_vip_pay_amt/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("status", "deprecated", "force", true))))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("deprecated", objectMapper.readTree(forceRes.getResponse().getContentAsString())
                .path("data").path("status").asText());

        // 8. 30日查询热度与僵尸指标识别
        // 新建一个从未查询过的草稿指标 p0_zombie_metric
        assertEquals("OK", postJson("/api/v1/semantic/metrics", Map.of(
                "metricCode", "p0_zombie_metric",
                "metricName", "P0僵尸测试指标",
                "metricType", "ATOMIC",
                "domainCode", "trade",
                "modelCode", "sm_trade_order",
                "aggType", "SUM",
                "formulaExpr", "SUM(t.pay_amt)",
                "status", "draft"
        )).path("code").asText());

        // 注入 10 条近 30 日查询审计日志让 pay_amount 达到 HOT 级别
        for (int i = 0; i < 10; i++) {
            metaJdbc.update(
                    "INSERT INTO dmp_query_audit_log (trace_id, client_id, user_id, protocol, model_code, requested_metrics, compiled_sql, hit_cache, row_count, duration_ms, status) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    "trace-p0-" + i, "bi_console", "tester", "REST", "sm_trade_order", "[pay_amount, p0_vip_pay_amt]", "SELECT 1", false, 1, 12, "SUCCESS");
        }

        JsonNode hotMetric = findMetric("pay_amount");
        JsonNode zombieMetric = findMetric("p0_zombie_metric");
        assertNotNull(hotMetric);
        assertNotNull(zombieMetric);
        assertTrue(hotMetric.path("queryCount30d").asInt() >= 10, "pay_amount 近30日查询数应 >= 10");
        assertEquals("HOT", hotMetric.path("heatLevel").asText());
        assertFalse(hotMetric.path("lastQueriedAt").isNull());

        assertEquals(0, zombieMetric.path("queryCount30d").asInt());
        assertEquals("ZOMBIE", zombieMetric.path("heatLevel").asText());

        // 9. 安全删除草稿指标，并按依赖倒序清理测试指标与限定词
        mockMvc.perform(delete("/api/v1/semantic/metrics/p0_zombie_metric"))
                .andExpect(status().isOk());

        mockMvc.perform(patch("/api/v1/semantic/metrics/p0_vip_share/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("status", "deprecated"))))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/semantic/metrics/p0_vip_share"))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/semantic/metrics/p0_vip_pay_amt"))
                .andExpect(status().isOk());

        // 解绑后限定词可顺利删除
        mockMvc.perform(delete("/api/v1/semantic/modifiers/mod_p0_vip"))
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
        return objectMapper.readTree(res.getResponse().getContentAsString());
    }

    private JsonNode postJson(String url, Object body) throws Exception {
        MvcResult res = mockMvc.perform(post(url)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString());
    }
}
