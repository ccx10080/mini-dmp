package com.minidmp.governance.security.spi;

/**
 * 双模数据脱敏算法 SPI：
 * 1. rewriteSql：用于语义层 SQL 编译期下推（支持 DuckDB / PostgreSQL / MySQL 方言适配）；
 * 2. maskValue：用于即席 SQL 工作台、外部异构 JDBC 数据源、开放 API 与报表导出的 Java 结果集后置脱敏。
 */
public interface DataMaskingStrategy {

    String code();

    String displayName();

    String samplePreview();

    /**
     * 脱敏严格度分值（0=明文放行，100=置空最严），用于多角色冲突时“最严优先”裁决。
     */
    int strictness();

    String rewriteSql(String rawExpr, String dialect, String customExpr);

    Object maskValue(Object rawVal, String customExpr);
}
