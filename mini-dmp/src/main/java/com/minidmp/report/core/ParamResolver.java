package com.minidmp.report.core;

import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.ParamDef;
import com.minidmp.report.dsl.ReportModels.ReportSpec;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stage 1：报表参数解析、必填校验、日期宏展开与防篡改系统上下文注入。
 */
@Component
public class ParamResolver {

    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\$\\{(param\\.)?([a-zA-Z0-9_\\.]+)\\}");

    public Map<String, Object> resolve(ReportSpec spec, Map<String, Object> rawInput, ReportExecContext ctx) {
        Map<String, Object> resolved = new LinkedHashMap<>();

        // 1) 先合入前端非系统参数（严禁前端伪造 _ 开头的系统安全参数）
        if (rawInput != null) {
            for (Map.Entry<String, Object> entry : rawInput.entrySet()) {
                String k = entry.getKey();
                if (k == null || k.isBlank() || k.startsWith("_")) continue;
                resolved.put(k.trim(), entry.getValue());
            }
        }

        // 2) 按参数定义补齐默认值并做必填校验
        List<ParamDef> defs = spec.getParams();
        if (defs != null) {
            for (ParamDef def : defs) {
                if (def == null || def.getName() == null || def.getName().isBlank()) continue;
                String name = def.getName().trim();
                Object val = resolved.get(name);
                if (isEmpty(val) && def.getDefaultValueExpr() != null && !def.getDefaultValueExpr().isBlank()) {
                    val = evalDefaultMacro(def.getDefaultValueExpr().trim());
                    resolved.put(name, val);
                }
                if (def.isRequired() && isEmpty(val)) {
                    throw new IllegalArgumentException("必填查询参数 [" + (def.getLabel() != null ? def.getLabel() : name) + "] 不能为空");
                }
            }
        }

        // 3) 强制注入后端可信系统安全上下文
        LocalDate today = LocalDate.now();
        resolved.put("_user_id", ctx.getViewerUserId() == null ? "anonymous" : ctx.getViewerUserId());
        resolved.put("_user_role", ctx.getViewerRole() == null ? "admin" : ctx.getViewerRole());
        resolved.put("_user_region", ctx.getViewerRegion() == null ? "" : ctx.getViewerRegion());
        resolved.put("_now_date", today.toString());
        resolved.put("_current_month", today.format(DateTimeFormatter.ofPattern("yyyy-MM")));

        ctx.setResolvedParams(resolved);
        return resolved;
    }

    public String interpolateText(String template, Map<String, Object> resolvedParams) {
        if (template == null || !template.contains("${") || resolvedParams == null) {
            return template;
        }
        Matcher m = PLACEHOLDER_PATTERN.matcher(template);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String prefix = m.group(1);
            String key = m.group(2);
            // 仅替换 ${param.xxx} 或 ${_xxx} 系统变量，避免误伤 ${ds1.field} 数据集绑定
            if (prefix != null || key.startsWith("_")) {
                Object val = resolvedParams.get(key);
                String rep = val == null ? "" : String.valueOf(val);
                m.appendReplacement(sb, Matcher.quoteReplacement(rep));
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private String evalDefaultMacro(String expr) {
        LocalDate today = LocalDate.now();
        return switch (expr) {
            case "${today}" -> today.toString();
            case "${yesterday}" -> today.minusDays(1).toString();
            case "${current_month}" -> today.format(DateTimeFormatter.ofPattern("yyyy-MM"));
            case "${year_start}" -> today.withDayOfYear(1).toString();
            default -> expr;
        };
    }

    private boolean isEmpty(Object val) {
        if (val == null) return true;
        if (val instanceof String s) return s.isBlank();
        if (val instanceof java.util.Collection<?> c) return c.isEmpty();
        return false;
    }
}
