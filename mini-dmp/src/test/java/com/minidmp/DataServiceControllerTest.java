package com.minidmp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.api.DataServiceController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DataServiceControllerTest {

    private DataServiceController controller;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:ds_api_test_" + System.nanoTime() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
                "sa",
                ""
        );
        controller = new DataServiceController(new JdbcTemplate(ds), new ObjectMapper());
        controller.init();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldSeedApisAndSupportCrudVersionsRollback() throws Exception {
        Map<String, Object> listData = (Map<String, Object>) controller.listApis(null, null, null, null).get("data");
        List<Map<String, Object>> items = (List<Map<String, Object>>) listData.get("items");
        assertEquals(2, items.size());

        // Create SQL API
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("apiName", "门店明细查询 API");
        req.put("groupName", "门店域");
        req.put("apiPath", "/store/detail");
        req.put("httpMethod", "GET");
        req.put("sourceMode", "SQL");
        req.put("sqlTemplate", "SELECT * FROM dim.dim_store WHERE 1=1 [AND region_name = :region]");
        req.put("config", Map.of(
                "defaultPageSize", 10,
                "maxPageSize", 100,
                "params", List.of(Map.of("name", "region", "type", "STRING", "required", false))
        ));
        Map<String, Object> saved = (Map<String, Object>) controller.saveApi(req).get("data");
        String apiId = String.valueOf(saved.get("apiId"));
        assertEquals("DRAFT", saved.get("status"));
        assertEquals(1, ((Number) saved.get("versionNo")).intValue());

        // Update bumps version
        saved.put("apiName", "门店明细查询 API v2");
        Map<String, Object> updated = (Map<String, Object>) controller.saveApi(saved).get("data");
        assertEquals(2, ((Number) updated.get("versionNo")).intValue());

        // Publish & Offline lifecycle
        Map<String, Object> pub = (Map<String, Object>) controller.changeApiStatus(apiId, Map.of("status", "PUBLISHED")).get("data");
        assertEquals("PUBLISHED", pub.get("status"));

        // Rollback to v1
        Map<String, Object> rolled = (Map<String, Object>) controller.rollbackApiVersion(apiId, 1).get("data");
        assertEquals("门店明细查询 API", rolled.get("apiName"));
        assertEquals(3, ((Number) rolled.get("versionNo")).intValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldParseSqlParamsRenderDynamicBlocksAndRejectMutations() {
        String sql = "SELECT * FROM dws.dws_trade_order_1d WHERE 1=1 [AND region_name = :region] AND pay_amount >= :minAmount";
        Map<String, Object> parsed = (Map<String, Object>) controller.parseSqlParams(Map.of("sql", sql)).get("data");
        List<Map<String, Object>> params = (List<Map<String, Object>>) parsed.get("params");
        assertEquals(2, params.size());

        String renderedWithoutRegion = controller.renderDynamicSql(
                sql, Map.of("minAmount", 100), Map.of("region", "STRING", "minAmount", "NUMBER"));
        assertFalse(renderedWithoutRegion.contains("region_name"));
        assertTrue(renderedWithoutRegion.contains("pay_amount >= 100"));

        String renderedWithRegion = controller.renderDynamicSql(
                sql, Map.of("region", "华东", "minAmount", 100), Map.of("region", "STRING", "minAmount", "NUMBER"));
        assertTrue(renderedWithRegion.contains("AND region_name = '华东'"));

        assertThrows(IllegalArgumentException.class, () -> controller.validateReadOnlySql("DELETE FROM dmp_data_api"));
        assertThrows(IllegalArgumentException.class, () -> controller.validateReadOnlySql("SELECT 1; DROP TABLE x"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldEnforceAppAuthHmacGrantsRateLimitQuotaAndCache() {
        // 1. 验证预置应用与密钥轮换
        Map<String, Object> appsData = (Map<String, Object>) controller.listApps(null).get("data");
        List<Map<String, Object>> apps = (List<Map<String, Object>>) appsData.get("items");
        assertEquals(2, apps.size());

        Map<String, Object> rotated = (Map<String, Object>) controller.rotateAppSecret("app_east_crm").get("data");
        String newSecret = String.valueOf(rotated.get("appSecret"));
        assertNotEquals("sk_east_crm_5e2d8b4c9a1f7e30", newSecret);
        assertTrue(newSecret.startsWith("sk_"));

        // 2. 缺少 AppKey 被拒绝
        MockHttpServletRequest reqRegion = new MockHttpServletRequest("POST", "/api/open/trade/region-gmv");
        reqRegion.setRemoteAddr("127.0.0.1");
        assertThrows(SecurityException.class, () ->
                controller.invokeOpenApi(reqRegion, Map.of(), Map.of(), null, null, null, null, null, null));

        // 3. AppKey + AppSecret 直连调用成功，且服务端强制注入 RLS 角色/大区，第 2 次命中缓存
        Map<String, Object> firstResp = (Map<String, Object>) controller.invokeOpenApi(
                reqRegion, Map.of(), Map.of(),
                "ak_east_crm_01", newSecret, null, null, "admin", ""
        ).get("data");
        Map<String, Object> firstMeta = (Map<String, Object>) firstResp.get("meta");
        assertEquals("华东 CRM 业务系统", firstMeta.get("appName"));
        assertEquals("east_manager", firstMeta.get("effectiveRole"));
        assertEquals("华东", firstMeta.get("effectiveRegion"));
        assertEquals(false, firstMeta.get("hitCache"));

        Map<String, Object> secondResp = (Map<String, Object>) controller.invokeOpenApi(
                reqRegion, Map.of(), Map.of(),
                "ak_east_crm_01", newSecret, null, null, null, null
        ).get("data");
        Map<String, Object> secondMeta = (Map<String, Object>) secondResp.get("meta");
        assertEquals(true, secondMeta.get("hitCache"));

        // 4. 单接口缓存精准清理
        Map<String, Object> clearRes = (Map<String, Object>) controller.clearApiCache("api_trade_region_gmv").get("data");
        assertTrue(((Number) clearRes.get("evicted")).intValue() >= 1);

        // 5. HMAC-SHA256 签名验签与防重放校验
        String ts = String.valueOf(Instant.now().getEpochSecond());
        String sig = controller.getGovernanceHelper().computeHmacSha256(newSecret, "POST", "/trade/region-gmv", ts);
        Map<String, Object> hmacResp = (Map<String, Object>) controller.invokeOpenApi(
                reqRegion, Map.of(), Map.of(),
                "ak_east_crm_01", null, ts, sig, null, null
        ).get("data");
        assertEquals(false, ((Map<String, Object>) hmacResp.get("meta")).get("hitCache"));

        // 过期时间戳被拒绝
        String expiredTs = String.valueOf(Instant.now().getEpochSecond() - 600);
        String expiredSig = controller.getGovernanceHelper().computeHmacSha256(newSecret, "POST", "/trade/region-gmv", expiredTs);
        assertThrows(SecurityException.class, () -> controller.invokeOpenApi(
                reqRegion, Map.of(), Map.of(), "ak_east_crm_01", null, expiredTs, expiredSig, null, null));

        // 6. 未授权接口被拒绝（app_east_crm 未被授权访问 /trade/daily-summary）
        MockHttpServletRequest reqSql = new MockHttpServletRequest("GET", "/api/open/trade/daily-summary");
        assertThrows(SecurityException.class, () -> controller.invokeOpenApi(
                reqSql, Map.of(), null, "ak_east_crm_01", newSecret, null, null, null, null));

        // 7. 创建受限应用测试 IP 白名单、QPS 限流 (429) 与日配额 (429)
        Map<String, Object> appReq = new LinkedHashMap<>();
        appReq.put("appName", "限流测试应用");
        appReq.put("appKey", "ak_rate_limit_test");
        appReq.put("appSecret", "sk_rate_limit_test");
        appReq.put("boundRole", "analyst");
        appReq.put("qpsLimit", 1);
        appReq.put("dailyQuota", 2);
        appReq.put("ipWhitelist", "10.0.0.*");
        Map<String, Object> createdApp = (Map<String, Object>) controller.saveApp(appReq).get("data");
        String testAppId = String.valueOf(createdApp.get("appId"));
        controller.saveGrants(Map.of("apiId", "api_trade_daily_sql", "appId", testAppId, "granted", true));

        // 非白名单 IP 被拒绝
        MockHttpServletRequest badIpReq = new MockHttpServletRequest("GET", "/api/open/trade/daily-summary");
        badIpReq.setRemoteAddr("192.168.1.99");
        assertThrows(SecurityException.class, () -> controller.invokeOpenApi(
                badIpReq, Map.of(), null, "ak_rate_limit_test", "sk_rate_limit_test", null, null, null, null));

        // 白名单 IP 第 1 次成功，1 秒内第 2 次触发 QPS 429
        MockHttpServletRequest okIpReq = new MockHttpServletRequest("GET", "/api/open/trade/daily-summary");
        okIpReq.setRemoteAddr("10.0.0.8");
        assertNotNull(controller.invokeOpenApi(
                okIpReq, Map.of(), null, "ak_rate_limit_test", "sk_rate_limit_test", null, null, null, null));
        ResponseStatusException qpsEx = assertThrows(ResponseStatusException.class, () -> controller.invokeOpenApi(
                okIpReq, Map.of(), null, "ak_rate_limit_test", "sk_rate_limit_test", null, null, null, null));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, qpsEx.getStatusCode());

        // 日配额耗尽校验
        controller.getGovernanceHelper().checkAndIncrementDailyQuota(testAppId, 2); // 第 2 次
        ResponseStatusException quotaEx = assertThrows(ResponseStatusException.class, () ->
                controller.getGovernanceHelper().checkAndIncrementDailyQuota(testAppId, 2)); // 第 3 次超限
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, quotaEx.getStatusCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldGenerateOpenApiSpecMarkdownAndServeMockResponses() throws Exception {
        // 1. 全量 OpenAPI 3.0.3 规范导出
        MockHttpServletRequest docReq = new MockHttpServletRequest("GET", "/api/v1/data-service/openapi.json");
        docReq.setScheme("http");
        docReq.setServerName("example.local");
        docReq.setServerPort(8090);

        Map<String, Object> spec = controller.exportOpenApiSpec(null, false, docReq);
        assertEquals("3.0.3", spec.get("openapi"));
        Map<String, Object> paths = (Map<String, Object>) spec.get("paths");
        assertTrue(paths.containsKey("/api/open/trade/region-gmv"));
        assertTrue(paths.containsKey("/api/open/trade/daily-summary"));
        Map<String, Object> components = (Map<String, Object>) spec.get("components");
        assertTrue(((Map<String, Object>) components.get("securitySchemes")).containsKey("HmacSignature"));

        // 2. 单接口文档与 Markdown 渲染
        Map<String, Object> docData = (Map<String, Object>) controller.getApiDoc("api_trade_region_gmv", docReq).get("data");
        String md = String.valueOf(docData.get("markdownDoc"));
        assertTrue(md.contains("/api/open/trade/region-gmv"));
        assertTrue(md.contains("X-App-Key"));

        // 3. 自动合成 Mock 响应预览（基于语义模型指标/维度）
        Map<String, Object> mockRes = (Map<String, Object>) controller.previewMockApi("api_trade_region_gmv", Map.of()).get("data");
        List<Map<String, Object>> mockRows = (List<Map<String, Object>>) mockRes.get("rows");
        assertEquals(3, mockRows.size());
        assertTrue(mockRows.get(0).containsKey("region_name"));
        assertTrue(mockRows.get(0).containsKey("pay_amount"));
        assertEquals(true, ((Map<String, Object>) mockRes.get("meta")).get("isMock"));

        // 4. 开启网关 Mock 开关 + 自定义 JSON 数组后，/api/open/** 直接返回自定义 Mock 数据
        Map<String, Object> api = (Map<String, Object>) controller.getApi("api_trade_region_gmv").get("data");
        Map<String, Object> cfg = new LinkedHashMap<>((Map<String, Object>) api.get("config"));
        cfg.put("mockEnabled", true);
        cfg.put("mockData", "[{\"region_name\":\"华东Mock\",\"pay_amount\":99999.5,\"paid_order_cnt\":123,\"aov\":813.0}]");
        api.put("config", cfg);
        controller.saveApi(api);

        MockHttpServletRequest openReq = new MockHttpServletRequest("POST", "/api/open/trade/region-gmv");
        openReq.setRemoteAddr("127.0.0.1");
        Map<String, Object> openMock = (Map<String, Object>) controller.invokeOpenApi(
                openReq, Map.of(), Map.of(),
                "ak_bi_portal_prod", "sk_bi_portal_8f3a9c2e1d7b4a60", null, null, null, null
        ).get("data");
        List<Map<String, Object>> openRows = (List<Map<String, Object>>) openMock.get("rows");
        assertEquals(1, openRows.size());
        assertEquals("华东Mock", openRows.get(0).get("region_name"));
        assertEquals(true, ((Map<String, Object>) openMock.get("meta")).get("isMock"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldTrackGatewayMetricsPercentilesAndTriggerSlaAlert() {
        // 1. 触发多次成功调用（含缓存命中）与 1 次鉴权失败
        MockHttpServletRequest okReq = new MockHttpServletRequest("POST", "/api/open/trade/region-gmv");
        okReq.setRemoteAddr("10.1.2.3");
        controller.invokeOpenApi(okReq, Map.of(), Map.of(),
                "ak_bi_portal_prod", "sk_bi_portal_8f3a9c2e1d7b4a60", null, null, null, null);
        controller.invokeOpenApi(okReq, Map.of(), Map.of(),
                "ak_bi_portal_prod", "sk_bi_portal_8f3a9c2e1d7b4a60", null, null, null, null);
        assertThrows(SecurityException.class, () -> controller.invokeOpenApi(
                okReq, Map.of(), Map.of(), "ak_invalid", "sk_bad", null, null, null, null));

        // 2. 校验监控大盘总览统计、分位耗时、API/App 排行与日志列表
        Map<String, Object> overview = (Map<String, Object>) controller.getMonitorOverview(24, null, null).get("data");
        Map<String, Object> summary = (Map<String, Object>) overview.get("summary");
        assertEquals(3, ((Number) summary.get("totalCalls")).intValue());
        assertEquals(2, ((Number) summary.get("successCalls")).intValue());
        assertEquals(1, ((Number) summary.get("authFailedCalls")).intValue());
        assertEquals(1, ((Number) summary.get("cacheHitCalls")).intValue());
        assertTrue(((Number) summary.get("errorRatePct")).doubleValue() > 30.0);
        assertNotNull(summary.get("p95Ms"));

        List<Map<String, Object>> apiRanking = (List<Map<String, Object>>) overview.get("apiRanking");
        assertFalse(apiRanking.isEmpty());
        assertEquals("/trade/region-gmv", apiRanking.get(0).get("apiPath"));

        List<Map<String, Object>> logs = (List<Map<String, Object>>)
                ((Map<String, Object>) controller.listMonitorLogs(null, null, "AUTH_FAILED", 20).get("data")).get("items");
        assertEquals(1, logs.size());
        assertEquals(403, ((Number) logs.get(0).get("statusCode")).intValue());

        // 3. 校验预置 SLA 规则存在，并新建一条严格规则触发告警巡检与事件落库
        List<Map<String, Object>> rules = (List<Map<String, Object>>)
                ((Map<String, Object>) controller.listSlaRules().get("data")).get("items");
        assertFalse(rules.isEmpty());

        Map<String, Object> ruleReq = new LinkedHashMap<>();
        ruleReq.put("ruleName", "大区 GMV 异常率严控规则");
        ruleReq.put("apiId", "api_trade_region_gmv");
        ruleReq.put("windowMinutes", 60);
        ruleReq.put("maxP95Ms", 5000);
        ruleReq.put("maxErrorRatePct", 10.0);
        ruleReq.put("maxRateLimitCnt", 5);
        ruleReq.put("enabled", true);
        Map<String, Object> savedRule = (Map<String, Object>) controller.saveSlaRule(ruleReq).get("data");
        String ruleId = String.valueOf(savedRule.get("ruleId"));

        Map<String, Object> evalRes = (Map<String, Object>) controller.evaluateSlaRules().get("data");
        assertTrue(((Number) evalRes.get("triggeredCount")).intValue() >= 1);

        List<Map<String, Object>> events = (List<Map<String, Object>>)
                ((Map<String, Object>) controller.listSlaEvents(20).get("data")).get("items");
        assertFalse(events.isEmpty());
        assertTrue(events.stream().anyMatch(ev -> ruleId.equals(ev.get("ruleId")) && "CRITICAL".equals(ev.get("severity"))));

        // 4. 删除自定义规则
        Map<String, Object> delRes = (Map<String, Object>) controller.deleteSlaRule(ruleId).get("data");
        assertEquals(true, delRes.get("deleted"));
    }
}
