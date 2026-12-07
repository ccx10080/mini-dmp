package com.minidmp.governance;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.engine.DuckDbQueryEngine;
import com.minidmp.governance.model.DqcRuleRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据质量校验引擎（DQC）：支持内置模板自动建规、强弱规则阻断与 Webhook 告警通知。
 */
@Service
public class DqcRuleEngine {

    private static final Logger log = LoggerFactory.getLogger(DqcRuleEngine.class);

    private final JdbcTemplate metaJdbc;
    private final DuckDbQueryEngine duckDbQueryEngine;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public DqcRuleEngine(JdbcTemplate metaJdbc, DuckDbQueryEngine duckDbQueryEngine, ObjectMapper objectMapper) {
        this.metaJdbc = metaJdbc;
        this.duckDbQueryEngine = duckDbQueryEngine;
        this.objectMapper = objectMapper;
    }

    public List<Map<String, Object>> listRules(Long tableId) {
        if (tableId != null) {
            return metaJdbc.queryForList(
                    "SELECT id, rule_code, table_id, column_name, rule_type, check_expr, severity, alert_channels, enabled, owner " +
                    "FROM dmp_dqc_rule WHERE table_id = ? ORDER BY id ASC", tableId);
        }
        return metaJdbc.queryForList(
                "SELECT id, rule_code, table_id, column_name, rule_type, check_expr, severity, alert_channels, enabled, owner " +
                "FROM dmp_dqc_rule ORDER BY id ASC");
    }

    public Map<String, Object> createRule(DqcRuleRequest req) {
        String checkSql = buildCheckSql(req);
        metaJdbc.update(
                "INSERT INTO dmp_dqc_rule (rule_code, table_id, column_name, rule_type, check_expr, severity, alert_channels, enabled, owner) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, TRUE, ?)",
                req.getRuleCode(), req.getTableId(), req.getColumnName(),
                req.getRuleType().toUpperCase(), checkSql, req.getSeverity().toUpperCase(),
                req.getAlertChannels() == null ? "[]" : req.getAlertChannels(), req.getOwner());
        return metaJdbc.queryForMap("SELECT * FROM dmp_dqc_rule WHERE rule_code = ?", req.getRuleCode());
    }

    public void deleteRule(Long ruleId) {
        metaJdbc.update("DELETE FROM dmp_dqc_rule WHERE id = ?", ruleId);
    }

    public List<Map<String, Object>> listLogs(Long tableId, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        if (tableId != null) {
            return metaJdbc.queryForList(
                    "SELECT l.id, r.rule_code, r.table_id, r.severity, l.biz_date, l.actual_value, l.status, l.error_message, l.executed_ms, l.executed_at " +
                    "FROM dmp_dqc_execution_log l JOIN dmp_dqc_rule r ON l.rule_id = r.id " +
                    "WHERE r.table_id = ? ORDER BY l.executed_at DESC LIMIT ?", tableId, safeLimit);
        }
        return metaJdbc.queryForList(
                "SELECT l.id, r.rule_code, r.table_id, r.severity, l.biz_date, l.actual_value, l.status, l.error_message, l.executed_ms, l.executed_at " +
                "FROM dmp_dqc_execution_log l JOIN dmp_dqc_rule r ON l.rule_id = r.id " +
                "ORDER BY l.executed_at DESC LIMIT ?", safeLimit);
    }

    public List<Map<String, Object>> runRulesForTable(Long tableId) {
        List<Map<String, Object>> rules = metaJdbc.queryForList(
                "SELECT id, rule_code, check_expr, severity, alert_channels FROM dmp_dqc_rule WHERE table_id = ? AND enabled = TRUE",
                tableId);

        List<Map<String, Object>> results = new ArrayList<>();
        for (Map<String, Object> rule : rules) {
            long start = System.currentTimeMillis();
            Long ruleId = ((Number) rule.get("id")).longValue();
            String ruleCode = String.valueOf(rule.get("rule_code"));
            String checkExpr = String.valueOf(rule.get("check_expr"));
            String severity = String.valueOf(rule.get("severity"));
            String alertChannels = String.valueOf(rule.get("alert_channels"));

            List<Map<String, Object>> queryRows = duckDbQueryEngine.executeQuery(checkExpr);
            long anomalyCount = 0L;
            if (!queryRows.isEmpty()) {
                Object firstVal = queryRows.get(0).values().iterator().next();
                anomalyCount = firstVal instanceof Number n ? n.longValue() : 0L;
            }
            long costMs = System.currentTimeMillis() - start;
            String status = anomalyCount == 0 ? "PASSED" : ("BLOCK".equalsIgnoreCase(severity) ? "BLOCKED" : "FAILED");
            String errMsg = anomalyCount == 0 ? null : "异常记录数=" + anomalyCount;

            metaJdbc.update(
                    "INSERT INTO dmp_dqc_execution_log (rule_id, biz_date, actual_value, expected_desc, status, error_message, executed_ms) " +
                    "VALUES (?, ?, ?, 'anomaly_count == 0', ?, ?, ?)",
                    ruleId, LocalDate.now(), anomalyCount, status, errMsg, costMs);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("ruleCode", ruleCode);
            item.put("severity", severity);
            item.put("anomalyCount", anomalyCount);
            item.put("status", status);
            item.put("executedMs", costMs);
            results.add(item);

            if (!"PASSED".equals(status)) {
                dispatchWebhookAlerts(alertChannels, item);
            }
            if ("BLOCKED".equals(status)) {
                throw new IllegalStateException("DQC 强阻断规则未通过: " + ruleCode + " (异常行数=" + anomalyCount + ")");
            }
        }
        return results;
    }

    private String buildCheckSql(DqcRuleRequest req) {
        if ("CUSTOM_SQL".equalsIgnoreCase(req.getRuleType())
                || (req.getCheckExpr() != null && req.getCheckExpr().trim().toUpperCase().startsWith("SELECT"))) {
            return req.getCheckExpr();
        }
        Map<String, Object> table = metaJdbc.queryForMap(
                "SELECT schema_name, table_name FROM dmp_table_asset WHERE id = ?", req.getTableId());
        String fullTable = table.get("schema_name") + "." + table.get("table_name");
        String col = req.getColumnName();

        return switch (req.getRuleType().toUpperCase()) {
            case "NOT_NULL" -> "SELECT COUNT(*) FROM " + fullTable + " WHERE " + col + " IS NULL";
            case "UNIQUE" -> "SELECT COUNT(*) FROM (SELECT " + col + " FROM " + fullTable + " GROUP BY " + col + " HAVING COUNT(*) > 1) t";
            case "NON_NEGATIVE" -> "SELECT COUNT(*) FROM " + fullTable + " WHERE " + col + " < 0";
            case "ROW_COUNT_MIN" -> {
                long minRows = (req.getCheckExpr() == null || req.getCheckExpr().isBlank()) ? 1L : Long.parseLong(req.getCheckExpr().trim());
                yield "SELECT CASE WHEN COUNT(*) < " + minRows + " THEN 1 ELSE 0 END FROM " + fullTable;
            }
            default -> throw new IllegalArgumentException("不支持的 DQC 规则类型: " + req.getRuleType());
        };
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
