package com.minidmp.governance.quality.spi;

import java.time.LocalDate;

/**
 * 单次数据质量规则编译与执行上下文。
 */
public record QualityRuleContext(
        Long tableId,
        Long datasourceId,
        String datasourceCode,
        String engineType,
        String fullTable,
        String columnName,
        String ruleType,
        String checkExpr,
        String partitionExpr,
        String thresholdMode,
        String thresholdExpr,
        String sampleSql,
        int sampleLimit,
        String bizDate
) {
    public String effectiveBizDate() {
        return (bizDate == null || bizDate.isBlank()) ? LocalDate.now().toString() : bizDate.trim();
    }

    public int safeSampleLimit() {
        return Math.min(Math.max(sampleLimit <= 0 ? 20 : sampleLimit, 1), 100);
    }

    /**
     * 替换分区或 SQL 中的 ${biz_date} / ${bizdate} 占位符。
     */
    public String resolveVars(String sql) {
        if (sql == null) return "";
        String d = effectiveBizDate();
        return sql.replace("${biz_date}", d)
                .replace("${bizdate}", d)
                .replace("${BIZ_DATE}", d);
    }

    public String resolvedPartitionPredicate() {
        if (partitionExpr == null || partitionExpr.isBlank()) return "";
        return resolveVars(partitionExpr.trim());
    }
}
