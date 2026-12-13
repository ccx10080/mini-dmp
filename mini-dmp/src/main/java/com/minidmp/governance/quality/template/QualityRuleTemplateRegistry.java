package com.minidmp.governance.quality.template;

import com.minidmp.governance.quality.spi.QualityRuleContext;
import com.minidmp.governance.quality.spi.QualityRuleTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 规则模板注册中心：内置 DAMA 6 维度 10 套标准模板，同时支持通过 Spring 注入自定义 QualityRuleTemplate SPI。
 */
@Component
public class QualityRuleTemplateRegistry {

    private final List<QualityRuleTemplate> orderedTemplates = new ArrayList<>();
    private final Map<String, QualityRuleTemplate> index = new LinkedHashMap<>();

    public QualityRuleTemplateRegistry() {
        registerAll(builtinTemplates());
    }

    @Autowired(required = false)
    public QualityRuleTemplateRegistry(List<QualityRuleTemplate> customTemplates) {
        registerAll(builtinTemplates());
        if (customTemplates != null) {
            registerAll(customTemplates);
        }
    }

    private void registerAll(List<QualityRuleTemplate> list) {
        for (QualityRuleTemplate tpl : list) {
            String key = tpl.code().toUpperCase(Locale.ROOT);
            if (!index.containsKey(key)) {
                orderedTemplates.add(tpl);
            }
            index.put(key, tpl);
            for (String alias : tpl.aliases()) {
                index.put(alias.toUpperCase(Locale.ROOT), tpl);
            }
        }
    }

    public QualityRuleTemplate resolve(String ruleType) {
        if (ruleType == null || ruleType.isBlank()) {
            return index.get("CUSTOM_SQL");
        }
        QualityRuleTemplate tpl = index.get(ruleType.trim().toUpperCase(Locale.ROOT));
        if (tpl == null) {
            throw new IllegalArgumentException("不支持的 DQC 规则类型: " + ruleType);
        }
        return tpl;
    }

    public List<Map<String, Object>> listTemplateMetadata() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (QualityRuleTemplate t : orderedTemplates) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", t.code());
            m.put("aliases", t.aliases());
            m.put("dimension", t.dimension());
            m.put("displayName", t.displayName());
            m.put("description", t.description());
            m.put("defaultThresholdExpr", t.defaultThresholdExpr());
            m.put("requiresColumn", t.requiresColumn());
            out.add(m);
        }
        return out;
    }

    private static String whereClause(String baseCond, String partPred) {
        boolean hasBase = baseCond != null && !baseCond.isBlank();
        boolean hasPart = partPred != null && !partPred.isBlank();
        if (hasBase && hasPart) {
            return " WHERE (" + partPred + ") AND (" + baseCond + ")";
        }
        if (hasBase) {
            return " WHERE " + baseCond;
        }
        if (hasPart) {
            return " WHERE " + partPred;
        }
        return "";
    }

    private static String requireCol(QualityRuleContext ctx, String ruleCode) {
        if (ctx.columnName() == null || ctx.columnName().isBlank()) {
            throw new IllegalArgumentException("规则类型 " + ruleCode + " 必须指定 columnName");
        }
        return ctx.columnName().trim();
    }

    private static List<QualityRuleTemplate> builtinTemplates() {
        return List.of(
                // 1. COMPLETENESS - NOT_NULL
                new QualityRuleTemplate() {
                    @Override public String code() { return "NOT_NULL"; }
                    @Override public String dimension() { return "COMPLETENESS"; }
                    @Override public String displayName() { return "字段非空检查"; }
                    @Override public String description() { return "统计目标字段为 NULL 的异常行数，默认期望 == 0"; }
                    @Override public String defaultThresholdExpr() { return "== 0"; }

                    @Override
                    public String buildCheckSql(QualityRuleContext ctx) {
                        String col = requireCol(ctx, code());
                        return "SELECT COUNT(*) FROM " + ctx.fullTable()
                                + whereClause(col + " IS NULL", ctx.resolvedPartitionPredicate());
                    }

                    @Override
                    public String buildSampleSql(QualityRuleContext ctx) {
                        if (ctx.columnName() == null || ctx.columnName().isBlank()) return null;
                        String col = ctx.columnName().trim();
                        return "SELECT * FROM " + ctx.fullTable()
                                + whereClause(col + " IS NULL", ctx.resolvedPartitionPredicate())
                                + " LIMIT " + ctx.safeSampleLimit();
                    }
                },

                // 2. UNIQUENESS - UNIQUE (alias: UNIQUENESS)
                new QualityRuleTemplate() {
                    @Override public String code() { return "UNIQUE"; }
                    @Override public Set<String> aliases() { return Set.of("UNIQUENESS"); }
                    @Override public String dimension() { return "UNIQUENESS"; }
                    @Override public String displayName() { return "字段唯一性检查"; }
                    @Override public String description() { return "统计目标字段出现重复值的键数量，默认期望 == 0"; }
                    @Override public String defaultThresholdExpr() { return "== 0"; }

                    @Override
                    public String buildCheckSql(QualityRuleContext ctx) {
                        String col = requireCol(ctx, code());
                        String part = ctx.resolvedPartitionPredicate();
                        String where = part.isEmpty() ? "" : " WHERE " + part;
                        return "SELECT COUNT(*) FROM (SELECT " + col + " FROM " + ctx.fullTable() + where
                                + " GROUP BY " + col + " HAVING COUNT(*) > 1) t";
                    }

                    @Override
                    public String buildSampleSql(QualityRuleContext ctx) {
                        if (ctx.columnName() == null || ctx.columnName().isBlank()) return null;
                        String col = ctx.columnName().trim();
                        String part = ctx.resolvedPartitionPredicate();
                        String where = part.isEmpty() ? "" : " WHERE " + part;
                        return "SELECT " + col + ", COUNT(*) AS duplicate_count FROM " + ctx.fullTable() + where
                                + " GROUP BY " + col + " HAVING COUNT(*) > 1 ORDER BY duplicate_count DESC LIMIT "
                                + ctx.safeSampleLimit();
                    }
                },

                // 3. COMPLETENESS - ROW_COUNT (alias: ROW_COUNT_MIN)
                new QualityRuleTemplate() {
                    @Override public String code() { return "ROW_COUNT"; }
                    @Override public Set<String> aliases() { return Set.of("ROW_COUNT_MIN"); }
                    @Override public String dimension() { return "COMPLETENESS"; }
                    @Override public String displayName() { return "表行数校验"; }
                    @Override public String description() { return "统计表或分区总行数，结合阈值表达式（如 > 0 或 >= 100）判定"; }
                    @Override public String defaultThresholdExpr() { return "> 0"; }
                    @Override public boolean requiresColumn() { return false; }

                    @Override
                    public String buildCheckSql(QualityRuleContext ctx) {
                        return "SELECT COUNT(*) FROM " + ctx.fullTable()
                                + whereClause(null, ctx.resolvedPartitionPredicate());
                    }
                },

                // 4. ACCURACY - NON_NEGATIVE (alias: NON_NEG)
                new QualityRuleTemplate() {
                    @Override public String code() { return "NON_NEGATIVE"; }
                    @Override public Set<String> aliases() { return Set.of("NON_NEG"); }
                    @Override public String dimension() { return "ACCURACY"; }
                    @Override public String displayName() { return "数值非负检查"; }
                    @Override public String description() { return "统计金额/数量等数值字段小于 0 的异常行数，默认期望 == 0"; }
                    @Override public String defaultThresholdExpr() { return "== 0"; }

                    @Override
                    public String buildCheckSql(QualityRuleContext ctx) {
                        String col = requireCol(ctx, code());
                        return "SELECT COUNT(*) FROM " + ctx.fullTable()
                                + whereClause(col + " < 0", ctx.resolvedPartitionPredicate());
                    }

                    @Override
                    public String buildSampleSql(QualityRuleContext ctx) {
                        if (ctx.columnName() == null || ctx.columnName().isBlank()) return null;
                        String col = ctx.columnName().trim();
                        return "SELECT * FROM " + ctx.fullTable()
                                + whereClause(col + " < 0", ctx.resolvedPartitionPredicate())
                                + " LIMIT " + ctx.safeSampleLimit();
                    }
                },

                // 5. VALIDITY - RANGE (checkExpr: "min,max", e.g. "0,10000")
                new QualityRuleTemplate() {
                    @Override public String code() { return "RANGE"; }
                    @Override public String dimension() { return "VALIDITY"; }
                    @Override public String displayName() { return "数值范围检查"; }
                    @Override public String description() { return "在表达式中填写 min,max（如 0,10000），统计越界异常行数"; }
                    @Override public String defaultThresholdExpr() { return "== 0"; }

                    private String cond(QualityRuleContext ctx) {
                        String col = requireCol(ctx, code());
                        String raw = ctx.checkExpr() == null ? "" : ctx.checkExpr().trim();
                        String[] parts = raw.split(",");
                        if (parts.length != 2) {
                            throw new IllegalArgumentException("RANGE 规则需在 checkExpr 填写 min,max（如 0,10000）");
                        }
                        double min = Double.parseDouble(parts[0].trim());
                        double max = Double.parseDouble(parts[1].trim());
                        return col + " < " + min + " OR " + col + " > " + max;
                    }

                    @Override
                    public String buildCheckSql(QualityRuleContext ctx) {
                        return "SELECT COUNT(*) FROM " + ctx.fullTable()
                                + whereClause(cond(ctx), ctx.resolvedPartitionPredicate());
                    }

                    @Override
                    public String buildSampleSql(QualityRuleContext ctx) {
                        if (ctx.columnName() == null || ctx.columnName().isBlank() || ctx.checkExpr() == null) return null;
                        try {
                            return "SELECT * FROM " + ctx.fullTable()
                                    + whereClause(cond(ctx), ctx.resolvedPartitionPredicate())
                                    + " LIMIT " + ctx.safeSampleLimit();
                        } catch (Exception e) {
                            return null;
                        }
                    }
                },

                // 6. VALIDITY - ENUM_SET (checkExpr: "PAID,SHIPPED,DONE")
                new QualityRuleTemplate() {
                    @Override public String code() { return "ENUM_SET"; }
                    @Override public String dimension() { return "VALIDITY"; }
                    @Override public String displayName() { return "枚举值域检查"; }
                    @Override public String description() { return "在表达式中填写逗号分隔合法枚举值，统计越界异常行数"; }
                    @Override public String defaultThresholdExpr() { return "== 0"; }

                    private String cond(QualityRuleContext ctx) {
                        String col = requireCol(ctx, code());
                        String raw = ctx.checkExpr() == null ? "" : ctx.checkExpr().trim();
                        if (raw.isEmpty()) {
                            throw new IllegalArgumentException("ENUM_SET 规则需在 checkExpr 填写逗号分隔的合法枚举值");
                        }
                        StringBuilder inList = new StringBuilder();
                        for (String item : raw.split(",")) {
                            String v = item.trim().replace("'", "''");
                            if (!v.isEmpty()) {
                                if (!inList.isEmpty()) inList.append(", ");
                                inList.append("'").append(v).append("'");
                            }
                        }
                        return col + " IS NOT NULL AND CAST(" + col + " AS VARCHAR) NOT IN (" + inList + ")";
                    }

                    @Override
                    public String buildCheckSql(QualityRuleContext ctx) {
                        return "SELECT COUNT(*) FROM " + ctx.fullTable()
                                + whereClause(cond(ctx), ctx.resolvedPartitionPredicate());
                    }

                    @Override
                    public String buildSampleSql(QualityRuleContext ctx) {
                        if (ctx.columnName() == null || ctx.columnName().isBlank() || ctx.checkExpr() == null) return null;
                        try {
                            return "SELECT * FROM " + ctx.fullTable()
                                    + whereClause(cond(ctx), ctx.resolvedPartitionPredicate())
                                    + " LIMIT " + ctx.safeSampleLimit();
                        } catch (Exception e) {
                            return null;
                        }
                    }
                },

                // 7. VALIDITY - REGEX (checkExpr: regex pattern)
                new QualityRuleTemplate() {
                    @Override public String code() { return "REGEX"; }
                    @Override public String dimension() { return "VALIDITY"; }
                    @Override public String displayName() { return "正则格式检查"; }
                    @Override public String description() { return "在表达式中填写正则表达式（如手机号/邮箱格式），统计不匹配行数"; }
                    @Override public String defaultThresholdExpr() { return "== 0"; }

                    private String cond(QualityRuleContext ctx) {
                        String col = requireCol(ctx, code());
                        String pattern = ctx.checkExpr() == null ? "" : ctx.checkExpr().trim().replace("'", "''");
                        if (pattern.isEmpty()) {
                            throw new IllegalArgumentException("REGEX 规则需在 checkExpr 填写正则表达式");
                        }
                        String eng = ctx.engineType() == null ? "duckdb" : ctx.engineType().toLowerCase(Locale.ROOT);
                        if (eng.contains("duckdb")) {
                            return col + " IS NOT NULL AND NOT regexp_matches(CAST(" + col + " AS VARCHAR), '" + pattern + "')";
                        }
                        return col + " IS NOT NULL AND NOT REGEXP_LIKE(CAST(" + col + " AS VARCHAR), '" + pattern + "')";
                    }

                    @Override
                    public String buildCheckSql(QualityRuleContext ctx) {
                        return "SELECT COUNT(*) FROM " + ctx.fullTable()
                                + whereClause(cond(ctx), ctx.resolvedPartitionPredicate());
                    }

                    @Override
                    public String buildSampleSql(QualityRuleContext ctx) {
                        if (ctx.columnName() == null || ctx.columnName().isBlank() || ctx.checkExpr() == null) return null;
                        try {
                            return "SELECT * FROM " + ctx.fullTable()
                                    + whereClause(cond(ctx), ctx.resolvedPartitionPredicate())
                                    + " LIMIT " + ctx.safeSampleLimit();
                        } catch (Exception e) {
                            return null;
                        }
                    }
                },

                // 8. CONSISTENCY - REF_INTEGRITY (checkExpr: "dim.dim_store.store_id")
                new QualityRuleTemplate() {
                    @Override public String code() { return "REF_INTEGRITY"; }
                    @Override public String dimension() { return "CONSISTENCY"; }
                    @Override public String displayName() { return "跨表引用一致性"; }
                    @Override public String description() { return "在表达式中填写父表及关联键（如 dim.dim_store.store_id），统计孤儿外键行数"; }
                    @Override public String defaultThresholdExpr() { return "== 0"; }

                    private String cond(QualityRuleContext ctx) {
                        String col = requireCol(ctx, code());
                        String ref = ctx.checkExpr() == null ? "" : ctx.checkExpr().trim();
                        int lastDot = ref.lastIndexOf('.');
                        if (lastDot <= 0 || lastDot >= ref.length() - 1) {
                            throw new IllegalArgumentException("REF_INTEGRITY 规则需在 checkExpr 填写 目标表.目标列（如 dim.dim_store.store_id）");
                        }
                        String refTable = ref.substring(0, lastDot);
                        String refCol = ref.substring(lastDot + 1);
                        return col + " IS NOT NULL AND " + col + " NOT IN (SELECT " + refCol + " FROM " + refTable + " WHERE " + refCol + " IS NOT NULL)";
                    }

                    @Override
                    public String buildCheckSql(QualityRuleContext ctx) {
                        return "SELECT COUNT(*) FROM " + ctx.fullTable()
                                + whereClause(cond(ctx), ctx.resolvedPartitionPredicate());
                    }

                    @Override
                    public String buildSampleSql(QualityRuleContext ctx) {
                        if (ctx.columnName() == null || ctx.columnName().isBlank() || ctx.checkExpr() == null) return null;
                        try {
                            return "SELECT * FROM " + ctx.fullTable()
                                    + whereClause(cond(ctx), ctx.resolvedPartitionPredicate())
                                    + " LIMIT " + ctx.safeSampleLimit();
                        } catch (Exception e) {
                            return null;
                        }
                    }
                },

                // 9. TIMELINESS - FRESHNESS (returns hours since max timestamp, default <= 24)
                new QualityRuleTemplate() {
                    @Override public String code() { return "FRESHNESS"; }
                    @Override public String dimension() { return "TIMELINESS"; }
                    @Override public String displayName() { return "数据新鲜度延迟"; }
                    @Override public String description() { return "计算时间字段最新值距当前的小时数，默认期望 <= 24"; }
                    @Override public String defaultThresholdExpr() { return "<= 24"; }

                    @Override
                    public String buildCheckSql(QualityRuleContext ctx) {
                        String col = requireCol(ctx, code());
                        String where = whereClause(null, ctx.resolvedPartitionPredicate());
                        String eng = ctx.engineType() == null ? "duckdb" : ctx.engineType().toLowerCase(Locale.ROOT);
                        if (eng.contains("duckdb")) {
                            return "SELECT COALESCE(EXTRACT(EPOCH FROM (CURRENT_TIMESTAMP - MAX(CAST(" + col + " AS TIMESTAMP)))) / 3600.0, 999999) FROM "
                                    + ctx.fullTable() + where;
                        }
                        return "SELECT COALESCE(TIMESTAMPDIFF(HOUR, MAX(" + col + "), CURRENT_TIMESTAMP), 999999) FROM "
                                + ctx.fullTable() + where;
                    }
                },

                // 10. ACCURACY - CUSTOM_SQL
                new QualityRuleTemplate() {
                    @Override public String code() { return "CUSTOM_SQL"; }
                    @Override public String dimension() { return "ACCURACY"; }
                    @Override public String displayName() { return "自定义 SQL 校验"; }
                    @Override public String description() { return "自定义返回单个数值指标的 SQL，支持 ${biz_date} 变量及可选坏数据抽样 SQL"; }
                    @Override public String defaultThresholdExpr() { return "== 0"; }
                    @Override public boolean requiresColumn() { return false; }

                    @Override
                    public String buildCheckSql(QualityRuleContext ctx) {
                        if (ctx.checkExpr() == null || ctx.checkExpr().isBlank()) {
                            throw new IllegalArgumentException("CUSTOM_SQL 规则必须提供 checkExpr SQL");
                        }
                        return ctx.resolveVars(ctx.checkExpr().trim());
                    }

                    @Override
                    public String buildSampleSql(QualityRuleContext ctx) {
                        if (ctx.sampleSql() == null || ctx.sampleSql().isBlank()) return null;
                        return ctx.resolveVars(ctx.sampleSql().trim());
                    }
                }
        );
    }
}
