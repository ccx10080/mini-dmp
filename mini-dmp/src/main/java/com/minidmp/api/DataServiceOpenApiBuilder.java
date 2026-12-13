package com.minidmp.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 数据服务 OpenAPI 3.0.3 规范生成器、Markdown 文档渲染器与 Mock 数据合成器。
 */
public class DataServiceOpenApiBuilder {

    private static final Pattern SQL_SELECT_COLS = Pattern.compile(
            "(?is)^\\s*(?:WITH\\s+.+?\\)\\s*)?SELECT\\s+(.*?)\\s+FROM\\b"
    );

    private final ObjectMapper objectMapper;

    public DataServiceOpenApiBuilder(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> buildOpenApiSpec(List<Map<String, Object>> apis, String serverUrl, String title) {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("openapi", "3.0.3");

        Map<String, Object> info = new LinkedHashMap<>();
        info.put("title", title == null || title.isBlank() ? "Mini-DMP 数据服务开放 API" : title);
        info.put("version", "1.0.0");
        info.put("description", "由 Mini-DMP 数据服务网关自动生成的 OpenAPI 3.0.3 接口契约，可直接导入 Swagger UI、Apifox 或 Postman。");
        spec.put("info", info);

        String normalizedServer = (serverUrl == null || serverUrl.isBlank()) ? "/" : serverUrl.replaceAll("/+$", "");
        spec.put("servers", List.of(Map.of("url", normalizedServer, "description", "Mini-DMP Data Service Gateway")));

        Set<String> groupNames = new LinkedHashSet<>();
        Map<String, Object> paths = new LinkedHashMap<>();

        for (Map<String, Object> api : apis) {
            String groupName = str(api.get("groupName"));
            if (groupName.isBlank()) groupName = "默认分组";
            groupNames.add(groupName);

            String openPath = "/api/open" + str(api.get("apiPath"));
            String httpMethod = str(api.get("httpMethod")).toUpperCase(Locale.ROOT);
            Map<String, Object> pathItem = new LinkedHashMap<>();

            if ("GET".equals(httpMethod) || "BOTH".equals(httpMethod)) {
                pathItem.put("get", buildOperation(api, "GET", groupName));
            }
            if ("POST".equals(httpMethod) || "BOTH".equals(httpMethod)) {
                pathItem.put("post", buildOperation(api, "POST", groupName));
            }
            paths.put(openPath, pathItem);
        }

        List<Map<String, Object>> tags = new ArrayList<>();
        for (String g : groupNames) {
            tags.add(Map.of("name", g, "description", g + " 数据服务接口"));
        }
        spec.put("tags", tags);
        spec.put("paths", paths);
        spec.put("components", buildComponents());
        return spec;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> buildOperation(Map<String, Object> api, String method, String groupName) {
        Map<String, Object> config = api.get("config") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();
        List<Map<String, Object>> paramDefs = config.get("params") instanceof List<?> l
                ? (List<Map<String, Object>>) l : List.of();
        String authMode = "PUBLIC".equalsIgnoreCase(str(config.get("authMode"))) ? "PUBLIC" : "APP_KEY";
        int qpsLimit = toInt(config.get("qpsLimit"), 30);
        boolean cacheEnabled = config.get("cacheEnabled") == null || Boolean.parseBoolean(String.valueOf(config.get("cacheEnabled")));
        int cacheTtlSec = toInt(config.get("cacheTtlSec"), 60);

        Map<String, Object> op = new LinkedHashMap<>();
        op.put("tags", List.of(groupName));
        op.put("summary", str(api.get("apiName")));
        String desc = str(api.get("description"));
        String governanceNote = String.format(
                "模式: %s | 版本: v%s | 鉴权: %s | QPS 上限: %s | 缓存: %s",
                str(api.get("sourceMode")),
                api.getOrDefault("versionNo", 1),
                authMode,
                qpsLimit > 0 ? qpsLimit + "/s" : "不限",
                cacheEnabled && cacheTtlSec > 0 ? cacheTtlSec + "s" : "关闭"
        );
        op.put("description", desc.isBlank() ? governanceNote : desc + "\n\n" + governanceNote);
        op.put("operationId", str(api.get("apiCode")) + "_" + method.toLowerCase(Locale.ROOT));

        if ("APP_KEY".equals(authMode)) {
            op.put("security", List.of(
                    Map.of("AppKeyAuth", List.of(), "AppSecretAuth", List.of()),
                    Map.of("AppKeyAuth", List.of(), "HmacTimestamp", List.of(), "HmacSignature", List.of())
            ));
        } else {
            op.put("security", List.of());
        }

        if ("GET".equals(method)) {
            List<Map<String, Object>> parameters = new ArrayList<>();
            for (Map<String, Object> p : paramDefs) {
                Map<String, Object> paramObj = new LinkedHashMap<>();
                paramObj.put("name", str(p.get("name")));
                paramObj.put("in", "query");
                paramObj.put("required", Boolean.TRUE.equals(p.get("required")));
                paramObj.put("description", str(p.get("description")).isBlank() ? str(p.get("label")) : str(p.get("description")));
                paramObj.put("schema", toOpenApiSchema(str(p.get("type")), p.get("defaultValue")));
                parameters.add(paramObj);
            }
            parameters.add(queryIntParam("pageNo", "页码（从 1 开始）", 1));
            parameters.add(queryIntParam("pageSize", "每页条数", toInt(config.get("defaultPageSize"), 20)));
            op.put("parameters", parameters);
        } else {
            Map<String, Object> props = new LinkedHashMap<>();
            List<String> requiredList = new ArrayList<>();
            for (Map<String, Object> p : paramDefs) {
                String pName = str(p.get("name"));
                if (pName.isBlank()) continue;
                Map<String, Object> s = toOpenApiSchema(str(p.get("type")), p.get("defaultValue"));
                String pDesc = str(p.get("description")).isBlank() ? str(p.get("label")) : str(p.get("description"));
                if (!pDesc.isBlank()) s.put("description", pDesc);
                props.put(pName, s);
                if (Boolean.TRUE.equals(p.get("required"))) requiredList.add(pName);
            }
            props.put("pageNo", Map.of("type", "integer", "default", 1, "description", "页码（从 1 开始）"));
            props.put("pageSize", Map.of("type", "integer", "default", toInt(config.get("defaultPageSize"), 20), "description", "每页条数"));

            Map<String, Object> bodySchema = new LinkedHashMap<>();
            bodySchema.put("type", "object");
            bodySchema.put("properties", props);
            if (!requiredList.isEmpty()) bodySchema.put("required", requiredList);

            Map<String, Object> requestBody = new LinkedHashMap<>();
            requestBody.put("required", false);
            requestBody.put("content", Map.of("application/json", Map.of("schema", bodySchema)));
            op.put("requestBody", requestBody);
        }

        Map<String, Object> sampleData = buildMockPayload(api, 1, toInt(config.get("defaultPageSize"), 20), null);
        Map<String, Object> exampleEnvelope = new LinkedHashMap<>();
        exampleEnvelope.put("code", "OK");
        exampleEnvelope.put("message", "success");
        exampleEnvelope.put("trace_id", "ds_example01");
        exampleEnvelope.put("data", sampleData);

        Map<String, Object> responses = new LinkedHashMap<>();
        responses.put("200", Map.of(
                "description", "查询成功",
                "content", Map.of("application/json", Map.of(
                        "schema", Map.of("$ref", "#/components/schemas/StandardResponse"),
                        "example", exampleEnvelope
                ))
        ));
        responses.put("403", Map.of("description", "鉴权失败、签名过期、IP 不在白名单或接口未授权"));
        responses.put("429", Map.of("description", "触发接口/应用级 QPS 限流或日配额耗尽"));
        op.put("responses", responses);
        return op;
    }

    private Map<String, Object> buildComponents() {
        Map<String, Object> securitySchemes = new LinkedHashMap<>();
        securitySchemes.put("AppKeyAuth", Map.of(
                "type", "apiKey", "in", "header", "name", "X-App-Key",
                "description", "调用方应用 AppKey"
        ));
        securitySchemes.put("AppSecretAuth", Map.of(
                "type", "apiKey", "in", "header", "name", "X-App-Secret",
                "description", "应用密钥直连鉴权（与 HMAC 签名二选一）"
        ));
        securitySchemes.put("HmacTimestamp", Map.of(
                "type", "apiKey", "in", "header", "name", "X-Timestamp",
                "description", "秒级 Unix 时间戳（±300s 防重放窗口）"
        ));
        securitySchemes.put("HmacSignature", Map.of(
                "type", "apiKey", "in", "header", "name", "X-App-Signature",
                "description", "HMAC-SHA256(AppSecret, METHOD\\nAPI_PATH\\nTIMESTAMP) 小写 Hex"
        ));

        Map<String, Object> stdResp = new LinkedHashMap<>();
        stdResp.put("type", "object");
        stdResp.put("properties", Map.of(
                "code", Map.of("type", "string", "example", "OK"),
                "message", Map.of("type", "string", "example", "success"),
                "trace_id", Map.of("type", "string", "example", "ds_a1b2c3d4"),
                "data", Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "apiId", Map.of("type", "string"),
                                "apiPath", Map.of("type", "string"),
                                "versionNo", Map.of("type", "integer"),
                                "pageNo", Map.of("type", "integer"),
                                "pageSize", Map.of("type", "integer"),
                                "total", Map.of("type", "integer"),
                                "rows", Map.of("type", "array", "items", Map.of("type", "object")),
                                "meta", Map.of("type", "object")
                        )
                )
        ));

        return Map.of(
                "securitySchemes", securitySchemes,
                "schemas", Map.of("StandardResponse", stdResp)
        );
    }

    @SuppressWarnings("unchecked")
    public String buildMarkdownDoc(Map<String, Object> api, String baseUrl) {
        Map<String, Object> config = api.get("config") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();
        List<Map<String, Object>> params = config.get("params") instanceof List<?> l
                ? (List<Map<String, Object>>) l : List.of();
        String authMode = "PUBLIC".equalsIgnoreCase(str(config.get("authMode"))) ? "PUBLIC" : "APP_KEY";
        String openUrl = (baseUrl == null ? "" : baseUrl.replaceAll("/+$", "")) + "/api/open" + str(api.get("apiPath"));

        StringBuilder md = new StringBuilder();
        md.append("# ").append(str(api.get("apiName"))).append(" (`v").append(api.getOrDefault("versionNo", 1)).append("`)\n\n");
        if (!str(api.get("description")).isBlank()) {
            md.append("> ").append(str(api.get("description"))).append("\n\n");
        }
        md.append("## 基本信息\n\n");
        md.append("- **请求地址**: `").append(openUrl).append("`\n");
        md.append("- **HTTP 方法**: `").append(str(api.get("httpMethod"))).append("`\n");
        md.append("- **鉴权模式**: `").append(authMode).append("`");
        if ("APP_KEY".equals(authMode)) {
            md.append("（需在请求头携带 `X-App-Key` + `X-App-Secret` 或 `X-Timestamp` + `X-App-Signature`）");
        }
        md.append("\n");
        md.append("- **QPS 限流**: `").append(toInt(config.get("qpsLimit"), 30)).append(" req/s`\n");
        boolean cacheOn = config.get("cacheEnabled") == null || Boolean.parseBoolean(String.valueOf(config.get("cacheEnabled")));
        md.append("- **结果缓存**: `").append(cacheOn ? "开启 (TTL " + toInt(config.get("cacheTtlSec"), 60) + "s)" : "关闭").append("`\n\n");

        md.append("## 请求参数\n\n");
        md.append("| 参数名 | 名称 | 类型 | 必填 | 默认值 | 说明 |\n");
        md.append("| --- | --- | --- | --- | --- | --- |\n");
        for (Map<String, Object> p : params) {
            md.append("| `").append(str(p.get("name"))).append("` | ")
                    .append(str(p.get("label"))).append(" | ")
                    .append(str(p.get("type"))).append(" | ")
                    .append(Boolean.TRUE.equals(p.get("required")) ? "是" : "否").append(" | ")
                    .append(str(p.get("defaultValue"))).append(" | ")
                    .append(str(p.get("description"))).append(" |\n");
        }
        md.append("| `pageNo` | 页码 | NUMBER | 否 | 1 | 分页页码（从 1 开始） |\n");
        md.append("| `pageSize` | 每页行数 | NUMBER | 否 | ").append(toInt(config.get("defaultPageSize"), 20)).append(" | 单页最大 ")
                .append(toInt(config.get("maxPageSize"), 500)).append(" 行 |\n\n");

        Map<String, Object> sample = buildMockPayload(api, 1, toInt(config.get("defaultPageSize"), 20), null);
        md.append("## 响应示例\n\n```json\n");
        try {
            md.append(objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of(
                    "code", "OK",
                    "message", "success",
                    "trace_id", "ds_example01",
                    "data", sample
            )));
        } catch (Exception ignored) {
            md.append("{}");
        }
        md.append("\n```\n");
        return md.toString();
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> buildMockPayload(Map<String, Object> api, int pageNo, int pageSize, String overrideMockJson) {
        Map<String, Object> config = api.get("config") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();

        String rawMock = (overrideMockJson != null && !overrideMockJson.isBlank())
                ? overrideMockJson.trim()
                : str(config.get("mockData"));

        List<Map<String, Object>> fullRows = null;
        if (!rawMock.isBlank()) {
            try {
                fullRows = objectMapper.readValue(rawMock, new TypeReference<List<Map<String, Object>>>() {});
            } catch (Exception e) {
                throw new IllegalArgumentException("自定义 Mock 数据必须为合法 JSON 数组格式: " + e.getMessage());
            }
        }
        if (fullRows == null || fullRows.isEmpty()) {
            fullRows = synthesizeSampleRows(api, config);
        }

        int total = fullRows.size();
        int safePageNo = Math.max(1, pageNo);
        int safePageSize = Math.max(1, pageSize);
        int from = Math.min((safePageNo - 1) * safePageSize, total);
        int to = Math.min(from + safePageSize, total);
        List<Map<String, Object>> pageRows = new ArrayList<>(fullRows.subList(from, to));

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("durationMs", 1L);
        meta.put("hitPreAgg", null);
        meta.put("compiledSql", "-- MOCK RESPONSE (no warehouse query executed)");
        meta.put("sourceMode", str(api.get("sourceMode")));
        meta.put("isMock", true);
        meta.put("hitCache", false);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("apiId", api.get("apiId"));
        payload.put("apiPath", api.get("apiPath"));
        payload.put("versionNo", api.get("versionNo"));
        payload.put("pageNo", safePageNo);
        payload.put("pageSize", safePageSize);
        payload.put("total", total);
        payload.put("rows", pageRows);
        payload.put("meta", meta);
        return payload;
    }

    private List<Map<String, Object>> synthesizeSampleRows(Map<String, Object> api, Map<String, Object> config) {
        String sourceMode = str(api.get("sourceMode"));
        List<String> columns = new ArrayList<>();

        if ("SEMANTIC".equalsIgnoreCase(sourceMode)) {
            if (config.get("dimensions") instanceof List<?> dims) {
                for (Object d : dims) if (d != null && !str(d).isBlank()) columns.add(str(d));
            }
            if (config.get("metrics") instanceof List<?> metrics) {
                for (Object m : metrics) if (m != null && !str(m).isBlank()) columns.add(str(m));
            }
        } else {
            columns.addAll(extractSqlSelectColumns(str(api.get("sqlTemplate"))));
        }

        if (columns.isEmpty()) {
            columns = List.of("pay_date", "region_name", "channel", "pay_amount", "paid_order_cnt");
        }

        String[] regions = {"华东", "华南", "华北"};
        String[] channels = {"IOS", "ANDROID", "WEB"};
        LocalDate baseDate = LocalDate.now().minusDays(1);

        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (String col : columns) {
                String lower = col.toLowerCase(Locale.ROOT);
                if (lower.contains("date")) {
                    row.put(col, baseDate.minusDays(i).toString());
                } else if (lower.contains("region") || lower.contains("area")) {
                    row.put(col, regions[i % regions.length]);
                } else if (lower.contains("channel") || lower.contains("platform")) {
                    row.put(col, channels[i % channels.length]);
                } else if (lower.contains("aov") || lower.contains("rate") || lower.contains("ratio") || lower.contains("avg")) {
                    row.put(col, Math.round((285.5 + i * 24.3) * 100.0) / 100.0);
                } else if (lower.contains("amount") || lower.contains("gmv") || lower.contains("revenue") || lower.contains("price")) {
                    row.put(col, Math.round((128540.5 - i * 19200.25) * 100.0) / 100.0);
                } else if (lower.contains("cnt") || lower.contains("count") || lower.contains("num") || lower.contains("qty")) {
                    row.put(col, 420 - i * 65);
                } else if (lower.contains("id") || lower.contains("code")) {
                    row.put(col, col.toUpperCase(Locale.ROOT) + "_00" + (i + 1));
                } else {
                    row.put(col, "sample_" + col + "_" + (i + 1));
                }
            }
            rows.add(row);
        }
        return rows;
    }

    private List<String> extractSqlSelectColumns(String sql) {
        List<String> cols = new ArrayList<>();
        if (sql == null || sql.isBlank()) return cols;
        Matcher m = SQL_SELECT_COLS.matcher(sql);
        if (!m.find()) return cols;
        String selectClause = m.group(1);
        if (selectClause.trim().equals("*")) return cols;

        int depth = 0;
        StringBuilder cur = new StringBuilder();
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < selectClause.length(); i++) {
            char c = selectClause.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth = Math.max(0, depth - 1);
            if (c == ',' && depth == 0) {
                parts.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (!cur.isEmpty()) parts.add(cur.toString().trim());

        for (String p : parts) {
            if (p.isBlank() || p.endsWith("*")) continue;
            Matcher asM = Pattern.compile("(?i)\\bAS\\s+([a-zA-Z_][a-zA-Z0-9_]*)\\s*$").matcher(p);
            if (asM.find()) {
                cols.add(asM.group(1));
            } else {
                String cleaned = p.replaceAll("^.*\\.", "").replaceAll("[^a-zA-Z0-9_]", "");
                if (!cleaned.isBlank()) cols.add(cleaned);
            }
        }
        return cols;
    }

    private Map<String, Object> queryIntParam(String name, String desc, int defVal) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("in", "query");
        m.put("required", false);
        m.put("description", desc);
        m.put("schema", Map.of("type", "integer", "default", defVal));
        return m;
    }

    private Map<String, Object> toOpenApiSchema(String type, Object defVal) {
        Map<String, Object> schema = new LinkedHashMap<>();
        String upper = type == null ? "STRING" : type.toUpperCase(Locale.ROOT);
        switch (upper) {
            case "NUMBER" -> schema.put("type", "number");
            case "BOOLEAN" -> schema.put("type", "boolean");
            case "DATE" -> {
                schema.put("type", "string");
                schema.put("format", "date");
            }
            default -> schema.put("type", "string");
        }
        if (defVal != null && !String.valueOf(defVal).isBlank()) {
            schema.put("default", String.valueOf(defVal));
        }
        return schema;
    }

    private int toInt(Object val, int fallback) {
        if (val == null) return fallback;
        try {
            return Integer.parseInt(String.valueOf(val).trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
