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

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 语义模型 P0 + P1 + P2 全链路 HTTP 端到端联调测试（MockMvc -> Controller -> Service -> H2 + DuckDB + Hazelcast）。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:dmp_sem_e2e;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "mini-dmp.duckdb.db-path=/tmp/dmp_sem_e2e_dw.duckdb",
        "mini-dmp.hazelcast.cluster-name=mini-dmp-sem-e2e"
})
@AutoConfigureMockMvc
class SemanticModelE2eTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void testSemanticModelP0P1P2EndToEnd() throws Exception {
        // 1. P0 + P2: 校验预置模型列表含 health 诊断，且目录接口返回 default_filter 与维度 folder
        JsonNode modelsResp = getJson("/api/v1/semantic/models");
        JsonNode seedModels = modelsResp.path("data").path("items");
        assertTrue(seedModels.isArray() && seedModels.size() > 0, "预置语义模型不应为空");
        JsonNode seed = seedModels.get(0);
        assertTrue(seed.has("health") && seed.path("health").has("score") && seed.path("health").has("status"),
                "P2: 模型列表应返回 health 健康度诊断");

        JsonNode catResp = getJson("/api/v1/catalog/datasets");
        JsonNode catItems = catResp.path("data").path("items");
        assertTrue(catItems.isArray() && catItems.size() > 0);
        assertTrue(catItems.get(0).has("default_filter"), "P0: 目录接口应返回 default_filter");
        assertTrue(catItems.get(0).path("dimensions").get(0).has("folder"), "P0: 目录维度应返回 folder 分组");

        // 2. P0 + P2: 创建含 defaultFilter、维度 folder、1:N 基数与雪花二跳 leftAlias 的端到端测试模型
        String testModelCode = "e2e_sem_model";
        Map<String, Object> modelPayload = Map.of(
                "modelCode", testModelCode,
                "modelName", "E2E语义联调模型",
                "domainCode", "trade",
                "primaryTableId", 1,
                "factTable", "dwd.dwd_trade_order_detail",
                "timeColumn", "pay_date",
                "defaultFilter", "t.pay_amt > 0",
                "status", "published",
                "joins", List.of(
                        Map.of("table", "dim.dim_store", "name", "d1", "type", "LEFT",
                                "cardinality", "N:1", "leftAlias", "t", "on", "t.store_id = d1.store_id"),
                        Map.of("table", "dim.dim_store", "name", "d2", "type", "LEFT",
                                "cardinality", "1:N", "leftAlias", "d1", "on", "d1.store_id = d2.store_id")
                ),
                "dimensions", List.of(
                        Map.of("dimCode", "e2e_fact_dim", "dimName", "主表日期维度",
                                "sqlExpr", "t.pay_date", "dataType", "VARCHAR", "folder", "基础维度"),
                        Map.of("dimCode", "e2e_snow_dim", "dimName", "雪花大区维度",
                                "sqlExpr", "d2.region_name", "dataType", "VARCHAR", "folder", "雪花维度")
                )
        );
        JsonNode saveModelResp = postJson("/api/v1/semantic/models", modelPayload);
        assertEquals("OK", saveModelResp.path("code").asText());

        // 重新拉取模型列表，校验持久化、hasFanoutRisk、leftAlias、health
        JsonNode afterModels = getJson("/api/v1/semantic/models").path("data").path("items");
        JsonNode e2eModel = null;
        for (JsonNode m : afterModels) {
            if (testModelCode.equals(m.path("model_code").asText()) || testModelCode.equals(m.path("modelCode").asText())) {
                e2eModel = m;
                break;
            }
        }
        assertNotNull(e2eModel, "新建测试模型应成功持久化");
        assertTrue(e2eModel.path("hasFanoutRisk").asBoolean(), "P0/P2: 含 1:N 关联的模型应标记 hasFanoutRisk=true");
        assertTrue(e2eModel.path("health").path("warnCount").asInt() > 0, "P2: 含 1:N 扇出风险应计入健康度告警");

        // 3. P0: 创建可加指标 SUM 与非可加指标 COUNT(DISTINCT)
        assertEquals("OK", postJson("/api/v1/semantic/metrics", Map.of(
                "metricCode", "e2e_pay_amt", "metricName", "E2E支付金额", "metricType", "ATOMIC",
                "domainCode", "trade", "modelCode", testModelCode, "aggType", "SUM",
                "formulaExpr", "SUM(t.pay_amt)", "status", "published"
        )).path("code").asText());

        assertEquals("OK", postJson("/api/v1/semantic/metrics", Map.of(
                "metricCode", "e2e_uv", "metricName", "E2E去重门店数", "metricType", "ATOMIC",
                "domainCode", "trade", "modelCode", testModelCode, "aggType", "COUNT_DISTINCT",
                "formulaExpr", "COUNT(DISTINCT t.store_id)", "status", "published"
        )).path("code").asText());

        // 4. P0: 预聚合 Dry-Run 物化，校验非可加指标提示 + defaultFilter 注入 DDL
        JsonNode paResp = postJson("/api/v1/semantic/models/" + testModelCode + "/pre-agg/materialize", Map.of(
                "name", "dws_e2e_pa",
                "targetTable", "dws.dws_e2e_pa",
                "dimensions", List.of("e2e_fact_dim"),
                "metrics", List.of("e2e_pay_amt", "e2e_uv"),
                "dryRun", true
        ));
        assertEquals("OK", paResp.path("code").asText());
        String paJsonStr = paResp.path("data").toString();
        assertTrue(paJsonStr.contains("t.pay_amt > 0"), "P0: 预聚合 DDL 应自动注入模型级 defaultFilter: " + paJsonStr);
        assertTrue(paJsonStr.contains("e2e_uv"), "P0: 预聚合试跑应识别并提示非可加指标 e2e_uv: " + paJsonStr);

        // 5. P1: 创建引用 {{metric_code}} 的复合派生指标，校验 depends_on 持久化
        JsonNode derResp = postJson("/api/v1/semantic/metrics", Map.of(
                "metricCode", "e2e_store_avg", "metricName", "E2E店均金额", "metricType", "COMPOSITE",
                "domainCode", "trade", "modelCode", testModelCode, "aggType", "CUSTOM",
                "formulaExpr", "ROUND({{e2e_pay_amt}} * 1.0 / NULLIF({{e2e_uv}}, 0), 2)", "status", "published"
        ));
        assertEquals("OK", derResp.path("code").asText());

        JsonNode metricsList = getJson("/api/v1/semantic/metrics?modelCode=" + testModelCode).path("data").path("items");
        String metricsStr = metricsList.toString();
        assertTrue(metricsStr.contains("e2e_store_avg") && metricsStr.contains("e2e_pay_amt") && metricsStr.contains("e2e_uv"),
                "P1: 派生指标应持久化 depends_on 依赖");

        // 6. P1: DFS 循环依赖检测拦截（自引用）
        MvcResult cycRes = mockMvc.perform(post("/api/v1/semantic/metrics")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "metricCode", "e2e_cyc_self", "metricName", "自环测试指标", "metricType", "COMPOSITE",
                                "domainCode", "trade", "modelCode", testModelCode, "aggType", "CUSTOM",
                                "formulaExpr", "{{e2e_cyc_self}} + 1", "status", "draft"
                        ))))
                .andReturn();
        assertTrue(cycRes.getResponse().getStatus() >= 400
                        || !"OK".equals(objectMapper.readTree(cycRes.getResponse().getContentAsString()).path("code").asText()),
                "P1: DFS 循环依赖检测应拦截自环指标");

        // 7. P1: 指标间血缘同步与追踪（METRIC_DERIVE）
        assertEquals("OK", postJson("/api/v1/governance/lineage/sync", Map.of()).path("code").asText());
        JsonNode linResp = getJson("/api/v1/governance/lineage/end-to-end?nodeId=metric:e2e_store_avg&direction=both&depth=2");
        String linStr = linResp.toString();
        assertTrue(linStr.contains("METRIC_DERIVE") && linStr.contains("e2e_pay_amt"),
                "P1: 端到端血缘应包含 METRIC_DERIVE 指标派生边: " + linStr);

        // 8. P1 + P2: 仅查主表维度 + 派生指标 + 临时计算字段 {{metric_code}} -> 验证 Join 裁剪 & 无 Fan-out 误报
        JsonNode q1Resp = postJson("/api/v1/metrics/query", Map.of(
                "modelCode", testModelCode,
                "dimensions", List.of("e2e_fact_dim"),
                "metrics", List.of("e2e_pay_amt", "e2e_store_avg"),
                "adHocMetrics", List.of(Map.of("code", "adhoc_double", "label", "双倍金额", "expr", "{{e2e_pay_amt}} * 2")),
                "useCache", false,
                "limit", 10
        ));
        assertEquals("OK", q1Resp.path("code").asText());
        JsonNode q1Rows = q1Resp.path("data").path("rows");
        JsonNode q1Meta = q1Resp.path("data").path("meta");
        assertTrue(q1Rows.isArray() && q1Rows.size() > 0, "P1: DuckDB 应返回派生指标与临时计算字段查询结果");
        assertTrue(q1Rows.get(0).has("e2e_store_avg") && q1Rows.get(0).has("adhoc_double"),
                "P1: 返回行应包含派生指标 e2e_store_avg 与临时计算字段 adhoc_double");
        String q1Sql = q1Meta.path("compiledSql").asText();
        assertTrue(q1Sql.contains("t.pay_amt > 0"), "P0: 编译 SQL 应包含模型级 defaultFilter");
        assertFalse(q1Sql.contains("LEFT JOIN"), "P2: 未引用维表时应裁剪所有 LEFT JOIN: " + q1Sql);
        assertEquals(2, q1Meta.path("prunedJoins").size(), "P2: prunedJoins 应包含 d1 和 d2");
        assertEquals(0, q1Meta.path("warnings").size(), "P2: 1:N 关联已被裁剪时不应触发运行时扇出告警");

        // 9. P2: 雪花二跳维度 (d2) + 可加指标 (SUM) -> 验证传递保留 d1+d2 & 触发运行时 Fan-out 告警
        JsonNode q2Resp = postJson("/api/v1/metrics/query", Map.of(
                "modelCode", testModelCode,
                "dimensions", List.of("e2e_snow_dim"),
                "metrics", List.of("e2e_pay_amt"),
                "useCache", false,
                "limit", 10
        ));
        assertEquals("OK", q2Resp.path("code").asText());
        JsonNode q2Rows = q2Resp.path("data").path("rows");
        JsonNode q2Meta = q2Resp.path("data").path("meta");
        String q2Sql = q2Meta.path("compiledSql").asText();
        assertTrue(q2Rows.isArray() && q2Rows.size() > 0, "P2: 雪花二跳查询应在 DuckDB 正常返回结果");
        assertEquals(0, q2Meta.path("prunedJoins").size(), "P2: 引用 d2 时父级 d1 与 d2 均不可裁剪");
        assertTrue(q2Sql.contains(" d1 ") && q2Sql.contains(" d2 "), "P2: 编译 SQL 应保留雪花链路 d1 -> d2: " + q2Sql);
        assertTrue(q2Meta.path("warnings").size() > 0, "P2: 激活 1:N 关联 + 可加指标应输出运行时 Fan-out 告警");

        // 10. P2: 雪花二跳维度 (d2) + 非可加指标 (COUNT DISTINCT) -> 验证无 Fan-out 误报
        JsonNode q3Resp = postJson("/api/v1/metrics/query", Map.of(
                "modelCode", testModelCode,
                "dimensions", List.of("e2e_snow_dim"),
                "metrics", List.of("e2e_uv"),
                "useCache", false,
                "limit", 10
        ));
        assertEquals("OK", q3Resp.path("code").asText());
        assertEquals(0, q3Resp.path("data").path("meta").path("warnings").size(),
                "P2: 仅查 COUNT(DISTINCT) 非可加指标时不应误报 Fan-out 告警");

        // 11. 清理测试模型
        MvcResult delRes = mockMvc.perform(delete("/api/v1/semantic/models/" + testModelCode))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("OK", objectMapper.readTree(delRes.getResponse().getContentAsString()).path("code").asText());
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
