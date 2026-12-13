package com.minidmp.governance.security.evaluator;

import com.minidmp.governance.security.masking.MaskingStrategyRegistry;
import com.minidmp.governance.security.spi.AccessPolicyEvaluator;
import com.minidmp.governance.security.spi.SecurityContext;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 默认多角色访问控制与策略冲突裁决器：
 * 1. CLS 裁决优先级：列级精准策略 (column_id) > 分级全局策略 (target_level)；
 *    同级优先按 priority ASC（数值越小越优先）；同优先级跨多角色按“最严优先”裁决（strictness DESC）。
 * 2. RLS 裁决：同角色多条策略取 AND；跨多角色存在各自过滤条件时取 OR 并集（若某角色存在明确无限制放行仍需受显式策略约束），
 *    任何缺失 {{user.xxx}} 上下文属性的模板默认 Fail-Closed 返回 1 = 0。
 */
@Component
public class DefaultAccessPolicyEvaluator implements AccessPolicyEvaluator {

    private static final Pattern USER_PLACEHOLDER = Pattern.compile("\\{\\{user\\.([a-zA-Z0-9_]+)}}");

    private final MaskingStrategyRegistry maskingRegistry;

    public DefaultAccessPolicyEvaluator(MaskingStrategyRegistry maskingRegistry) {
        this.maskingRegistry = maskingRegistry;
    }

    @Override
    public String name() {
        return "default-rbac-abac-evaluator";
    }

    @Override
    public Optional<MaskDecision> resolveColumnMask(SecurityContext ctx,
                                                    Long columnId,
                                                    String columnName,
                                                    String securityLevel,
                                                    List<Map<String, Object>> candidatePolicies) {
        if (ctx == null || !ctx.hasRoles() || candidatePolicies == null || candidatePolicies.isEmpty()) {
            return Optional.empty();
        }
        String normLevel = securityLevel == null ? "" : securityLevel.trim().toUpperCase(Locale.ROOT);
        String normCol = columnName == null ? "" : columnName.trim().toLowerCase(Locale.ROOT);

        List<CandidateMatch> matched = new ArrayList<>();
        for (Map<String, Object> p : candidatePolicies) {
            if (Boolean.FALSE.equals(p.get("enabled"))) continue;
            String role = str(p.get("role_code"));
            if (!ctx.roles().contains(role) && !"*".equals(role)) continue;

            Long pColId = toLong(p.get("column_id"));
            String pColName = str(p.get("bound_column_name")).toLowerCase(Locale.ROOT);
            String pLevel = str(p.get("target_level")).toUpperCase(Locale.ROOT);

            int specificity = -1;
            String matchSource = "";
            if (pColId != null && columnId != null && pColId.equals(columnId)) {
                specificity = 3; // 精准表+列 ID 匹配
                matchSource = "COLUMN_ID";
            } else if (pColId != null && columnId == null && !pColName.isBlank() && pColName.equals(normCol)) {
                specificity = 2; // 未定位到 tableId 时的物理列名兜底匹配
                matchSource = "COLUMN_NAME";
            } else if (pColId == null && !pLevel.isBlank() && !normLevel.isBlank() && pLevel.equals(normLevel)) {
                specificity = 1; // 敏感分级匹配（L1-L4）
                matchSource = "LEVEL:" + pLevel;
            }
            if (specificity < 0) continue;

            String strategy = str(p.get("mask_strategy")).toUpperCase(Locale.ROOT);
            int priority = toInt(p.get("priority"), 100);
            int strictness = maskingRegistry.strictnessOf(strategy);
            matched.add(new CandidateMatch(
                    specificity,
                    priority,
                    strictness,
                    str(p.get("policy_name")),
                    role,
                    strategy,
                    p.get("mask_expr") == null ? null : String.valueOf(p.get("mask_expr")),
                    matchSource
            ));
        }

        if (matched.isEmpty()) {
            return Optional.empty();
        }

        // 排序：specificity DESC（列级优于分级） -> priority ASC（数值越小越优先） -> strictness DESC（同优先级最严优先）
        matched.sort(Comparator
                .comparingInt(CandidateMatch::specificity).reversed()
                .thenComparingInt(CandidateMatch::priority)
                .thenComparing(Comparator.comparingInt(CandidateMatch::strictness).reversed()));

        CandidateMatch winner = matched.get(0);
        if ("NONE".equals(winner.strategyCode())) {
            return Optional.empty();
        }
        return Optional.of(new MaskDecision(
                winner.policyName(),
                winner.roleCode(),
                winner.strategyCode(),
                winner.customExpr(),
                winner.matchSource()
        ));
    }

    @Override
    public List<String> resolveRlsPredicates(SecurityContext ctx,
                                             String modelCode,
                                             List<Map<String, Object>> candidatePolicies) {
        if (ctx == null || !ctx.hasRoles() || candidatePolicies == null || candidatePolicies.isEmpty()) {
            return List.of();
        }

        Map<String, List<String>> predicatesByRole = new LinkedHashMap<>();
        for (Map<String, Object> p : candidatePolicies) {
            if (Boolean.FALSE.equals(p.get("enabled"))) continue;
            if (!modelCode.equalsIgnoreCase(str(p.get("model_code")))) continue;
            String role = str(p.get("role_code"));
            if (!ctx.roles().contains(role) && !"*".equals(role)) continue;

            String tpl = str(p.get("filter_expr"));
            if (tpl.isBlank()) continue;
            String resolved = resolvePlaceholders(tpl, ctx.attributes());
            predicatesByRole.computeIfAbsent(role, k -> new ArrayList<>()).add(resolved);
        }

        if (predicatesByRole.isEmpty()) {
            return List.of();
        }
        if (predicatesByRole.size() == 1) {
            return predicatesByRole.values().iterator().next();
        }
        // 多角色均配置了行级策略时，各角色内部 AND、角色之间 OR 并集
        List<String> roleBlocks = new ArrayList<>();
        for (List<String> rolePreds : predicatesByRole.values()) {
            if (rolePreds.size() == 1) {
                roleBlocks.add("(" + rolePreds.get(0) + ")");
            } else {
                roleBlocks.add("(" + String.join(" AND ", rolePreds) + ")");
            }
        }
        return List.of("(" + String.join(" OR ", roleBlocks) + ")");
    }

    private String resolvePlaceholders(String tpl, Map<String, String> userAttrs) {
        Matcher m = USER_PLACEHOLDER.matcher(tpl);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String attrKey = m.group(1);
            String val = userAttrs == null ? null : userAttrs.get(attrKey);
            if (val == null || val.isBlank()) {
                return "1 = 0"; // Fail-Closed
            }
            String safeVal = val.replace("'", "''");
            m.appendReplacement(sb, Matcher.quoteReplacement(safeVal));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private Long toLong(Object v) {
        if (v instanceof Number n) return n.longValue();
        return null;
    }

    private int toInt(Object v, int def) {
        if (v instanceof Number n) return n.intValue();
        return def;
    }

    private String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    private record CandidateMatch(
            int specificity,
            int priority,
            int strictness,
            String policyName,
            String roleCode,
            String strategyCode,
            String customExpr,
            String matchSource
    ) {}
}
