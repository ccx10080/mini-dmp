package com.minidmp.governance;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 安全与权限策略服务：统一管理列级脱敏（CLS）与行级权限（RLS），并在语义层编译 SQL 时动态生效。
 */
@Service
public class SecurityPolicyService {

    private static final Pattern USER_PLACEHOLDER = Pattern.compile("\\{\\{user\\.([a-zA-Z0-9_]+)}}");

    private final JdbcTemplate metaJdbc;

    public SecurityPolicyService(JdbcTemplate metaJdbc) {
        this.metaJdbc = metaJdbc;
    }

    public List<Map<String, Object>> listRlsPolicies(String modelCode) {
        if (modelCode != null && !modelCode.isBlank()) {
            return metaJdbc.queryForList(
                    "SELECT * FROM dmp_row_level_policy WHERE model_code = ? ORDER BY priority ASC, id ASC", modelCode);
        }
        return metaJdbc.queryForList("SELECT * FROM dmp_row_level_policy ORDER BY priority ASC, id ASC");
    }

    public Map<String, Object> createRlsPolicy(String policyName, String modelCode, String roleCode, String filterExpr, Integer priority) {
        int prio = priority == null ? 100 : priority;
        metaJdbc.update(
                "INSERT INTO dmp_row_level_policy (policy_name, model_code, role_code, filter_expr, priority, enabled) " +
                "VALUES (?, ?, ?, ?, ?, TRUE)",
                policyName, modelCode, roleCode, filterExpr, prio);
        return metaJdbc.queryForMap("SELECT * FROM dmp_row_level_policy WHERE policy_name = ?", policyName);
    }

    public void deleteRlsPolicy(Long id) {
        metaJdbc.update("DELETE FROM dmp_row_level_policy WHERE id = ?", id);
    }

    public List<Map<String, Object>> listClsPolicies() {
        return metaJdbc.queryForList("SELECT * FROM dmp_security_policy ORDER BY id ASC");
    }

    public Map<String, Object> createClsPolicy(String policyName, String targetLevel, Long columnId,
                                               String roleCode, String maskStrategy, String maskExpr) {
        metaJdbc.update(
                "INSERT INTO dmp_security_policy (policy_name, target_level, column_id, role_code, mask_strategy, mask_expr, enabled) " +
                "VALUES (?, ?, ?, ?, ?, ?, TRUE)",
                policyName, targetLevel, columnId, roleCode, maskStrategy.toUpperCase(), maskExpr);
        return metaJdbc.queryForMap("SELECT * FROM dmp_security_policy WHERE policy_name = ?", policyName);
    }

    public void deleteClsPolicy(Long id) {
        metaJdbc.update("DELETE FROM dmp_security_policy WHERE id = ?", id);
    }

    /**
     * 解析并替换 RLS 行级权限谓词中的 {{user.xxx}} 动态上下文变量。
     */
    public List<String> resolveRlsPredicates(String modelCode, String userRole, Map<String, String> userAttrs) {
        if (userRole == null || userRole.isBlank()) {
            return List.of();
        }
        List<String> templates = metaJdbc.queryForList(
                "SELECT filter_expr FROM dmp_row_level_policy " +
                "WHERE model_code = ? AND role_code = ? AND enabled = TRUE ORDER BY priority ASC",
                String.class, modelCode, userRole);

        List<String> resolved = new ArrayList<>();
        for (String tpl : templates) {
            Matcher m = USER_PLACEHOLDER.matcher(tpl);
            StringBuilder sb = new StringBuilder();
            boolean missingAttr = false;
            while (m.find()) {
                String attrKey = m.group(1);
                String val = userAttrs == null ? null : userAttrs.get(attrKey);
                if (val == null || val.isBlank()) {
                    missingAttr = true;
                    break;
                }
                String safeVal = val.replace("'", "''");
                m.appendReplacement(sb, Matcher.quoteReplacement(safeVal));
            }
            if (missingAttr) {
                resolved.add("1 = 0");
            } else {
                m.appendTail(sb);
                resolved.add(sb.toString());
            }
        }
        return resolved;
    }

    /**
     * 根据角色与字段敏感等级（或列级绑定策略）对维度 SQL 表达式动态改写脱敏函数。
     */
    public String applyColumnMasking(String modelCode, String dimCode, String rawSqlExpr, String userRole) {
        if (userRole == null || userRole.isBlank()) {
            return rawSqlExpr;
        }
        String physicalCol = rawSqlExpr.contains(".")
                ? rawSqlExpr.substring(rawSqlExpr.lastIndexOf('.') + 1)
                : dimCode;

        List<Map<String, Object>> policies = metaJdbc.queryForList(
                "SELECT p.mask_strategy, p.mask_expr FROM dmp_security_policy p " +
                "LEFT JOIN dmp_column_asset c ON p.column_id = c.id " +
                "WHERE p.role_code = ? AND p.enabled = TRUE " +
                "AND (c.column_name = ? OR p.target_level IN (" +
                "  SELECT security_level FROM dmp_column_asset WHERE column_name = ?)) " +
                "ORDER BY p.column_id DESC LIMIT 1",
                userRole, physicalCol, physicalCol);

        if (policies.isEmpty()) {
            return rawSqlExpr;
        }
        String strategy = String.valueOf(policies.get(0).get("mask_strategy")).toUpperCase();
        String customExpr = policies.get(0).get("mask_expr") == null ? null : String.valueOf(policies.get(0).get("mask_expr"));

        return switch (strategy) {
            case "NONE" -> rawSqlExpr;
            case "NULLIFY" -> "CAST(NULL AS VARCHAR)";
            case "HASH_SHA256" -> "sha256(CAST(" + rawSqlExpr + " AS VARCHAR))";
            case "MASK_PHONE" -> "CONCAT(LEFT(CAST(" + rawSqlExpr + " AS VARCHAR), 3), '****', RIGHT(CAST(" + rawSqlExpr + " AS VARCHAR), 4))";
            case "MASK_IDCARD" -> "CONCAT(LEFT(CAST(" + rawSqlExpr + " AS VARCHAR), 4), '**********', RIGHT(CAST(" + rawSqlExpr + " AS VARCHAR), 4))";
            case "MASK_ALL" -> "CONCAT(LEFT(CAST(" + rawSqlExpr + " AS VARCHAR), 1), '***')";
            case "CUSTOM" -> (customExpr != null && !customExpr.isBlank())
                    ? customExpr.replace("{{col}}", rawSqlExpr)
                    : rawSqlExpr;
            default -> rawSqlExpr;
        };
    }
}
