package com.minidmp.governance.quality.spi;

import java.util.List;
import java.util.Map;

/**
 * 多引擎质量校验执行器 SPI：将 SQL 下推至 DuckDB 或外部 JDBC 数据源执行。
 */
public interface QualityCheckExecutor {

    /** 执行器标识：DUCKDB / JDBC */
    String executorType();

    /** 是否支持指定引擎类型 */
    boolean supports(String engineType);

    /** 执行只读校验或抽样 SQL */
    List<Map<String, Object>> executeQuery(QualityRuleContext ctx, String sql);
}
