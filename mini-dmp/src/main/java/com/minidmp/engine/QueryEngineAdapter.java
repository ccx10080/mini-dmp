package com.minidmp.engine;

import com.minidmp.datasource.model.DatasourceConfig;

import java.util.List;
import java.util.Map;

/**
 * 可插拔计算引擎适配器接口。
 * 默认支持 DuckDB 及标准 JDBC 数据库（PostgreSQL / MySQL / H2 等），后续可扩展 StarRocks / Doris / ClickHouse。
 */
public interface QueryEngineAdapter {

    boolean supports(String engineType);

    List<Map<String, Object>> executeQuery(DatasourceConfig config, String sql);

    int executeUpdate(DatasourceConfig config, String sql);

    boolean testConnection(DatasourceConfig config);
}
