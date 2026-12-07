package com.minidmp.engine;

import com.minidmp.datasource.model.DatasourceConfig;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 多引擎路由工厂：根据数据源 engineType 自动分发到 DuckDB 或外部 JDBC 适配器。
 */
@Service
public class QueryEngineRouter {

    private final List<QueryEngineAdapter> adapters;

    public QueryEngineRouter(List<QueryEngineAdapter> adapters) {
        this.adapters = adapters;
    }

    public QueryEngineAdapter route(String engineType) {
        return adapters.stream()
                .filter(adapter -> adapter.supports(engineType))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("暂不支持的数据源引擎类型: " + engineType));
    }

    public List<Map<String, Object>> executeQuery(String engineType, DatasourceConfig config, String sql) {
        return route(engineType).executeQuery(config, sql);
    }

    public int executeUpdate(String engineType, DatasourceConfig config, String sql) {
        return route(engineType).executeUpdate(config, sql);
    }

    public boolean testConnection(String engineType, DatasourceConfig config) {
        return route(engineType).testConnection(config);
    }
}
