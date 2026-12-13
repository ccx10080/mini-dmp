package com.minidmp.governance.quality.spi;

import java.util.Set;

/**
 * 数据质量规则模板 SPI：按 DAMA 6 维度扩展，负责生成校验 SQL 与坏数据抽样 SQL。
 */
public interface QualityRuleTemplate {

    /** 规范规则类型编码，如 NOT_NULL / UNIQUE / ROW_COUNT / RANGE / REGEX */
    String code();

    /** 兼容历史别名，如 UNIQUENESS -> UNIQUE, ROW_COUNT_MIN -> ROW_COUNT */
    default Set<String> aliases() {
        return Set.of();
    }

    /** DAMA 6 维度：COMPLETENESS / UNIQUENESS / VALIDITY / CONSISTENCY / ACCURACY / TIMELINESS */
    String dimension();

    String displayName();

    String description();

    /** 默认阈值表达式，如 == 0 或 > 0 */
    String defaultThresholdExpr();

    /** 是否需要指定列名 */
    default boolean requiresColumn() {
        return true;
    }

    /** 构建返回单个数值指标的校验 SQL */
    String buildCheckSql(QualityRuleContext ctx);

    /** 构建返回异常明细样本行的 SQL（聚合类规则无明细时可返回 null） */
    default String buildSampleSql(QualityRuleContext ctx) {
        return null;
    }
}
