package com.minidmp.governance.quality.executor;

import com.minidmp.datasource.DatasourceService;
import com.minidmp.engine.DuckDbQueryEngine;
import com.minidmp.governance.quality.spi.QualityCheckExecutor;
import com.minidmp.governance.quality.spi.QualityRuleContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 多引擎质量校验执行器路由：支持内嵌 DuckDB 与外部 JDBC 数据源（MySQL/PG/H2/Oracle/ClickHouse 等）下推执行。
 */
@Component
public class QualityExecutorRouter {

    private final List<QualityCheckExecutor> executors;

    @Autowired
    public QualityExecutorRouter(DuckDbQueryEngine duckDbQueryEngine,
                                 @Autowired(required = false) DatasourceService datasourceService) {
        this.executors = List.of(
                new DuckDbQualityExecutor(duckDbQueryEngine),
                new JdbcQualityExecutor(datasourceService)
        );
    }

    public QualityCheckExecutor route(String engineType) {
        String normalized = (engineType == null || engineType.isBlank()) ? "duckdb" : engineType.trim().toLowerCase(Locale.ROOT);
        for (QualityCheckExecutor ex : executors) {
            if (ex.supports(normalized)) {
                return ex;
            }
        }
        return executors.get(0);
    }

    public List<String> listExecutorTypes() {
        return executors.stream().map(QualityCheckExecutor::executorType).toList();
    }

    public static class DuckDbQualityExecutor implements QualityCheckExecutor {
        private final DuckDbQueryEngine duckDbQueryEngine;

        public DuckDbQualityExecutor(DuckDbQueryEngine duckDbQueryEngine) {
            this.duckDbQueryEngine = duckDbQueryEngine;
        }

        @Override
        public String executorType() {
            return "DUCKDB";
        }

        @Override
        public boolean supports(String engineType) {
            return engineType == null || engineType.isBlank() || engineType.toLowerCase(Locale.ROOT).contains("duckdb");
        }

        @Override
        public List<Map<String, Object>> executeQuery(QualityRuleContext ctx, String sql) {
            if (duckDbQueryEngine == null) {
                throw new IllegalStateException("DuckDbQueryEngine 未初始化");
            }
            return duckDbQueryEngine.executeQuery(sql);
        }
    }

    public static class JdbcQualityExecutor implements QualityCheckExecutor {
        private final DatasourceService datasourceService;

        public JdbcQualityExecutor(DatasourceService datasourceService) {
            this.datasourceService = datasourceService;
        }

        @Override
        public String executorType() {
            return "JDBC";
        }

        @Override
        public boolean supports(String engineType) {
            return engineType != null && !engineType.isBlank() && !engineType.toLowerCase(Locale.ROOT).contains("duckdb");
        }

        @Override
        public List<Map<String, Object>> executeQuery(QualityRuleContext ctx, String sql) {
            if (datasourceService == null || ctx.datasourceCode() == null || ctx.datasourceCode().isBlank()) {
                throw new IllegalStateException("外部数据源查询服务不可用或缺少 datasourceCode");
            }
            return datasourceService.queryByCode(ctx.datasourceCode(), sql);
        }
    }
}
