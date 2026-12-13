package com.minidmp.governance.lineage;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 数据服务开放 API 血缘采集器 SPI（MODEL / TABLE -> API）。
 */
@Component
public class DataApiLineageExtractor implements LineageExtractor {

    private final JdbcTemplate metaJdbc;
    private final ComplexSqlLineageParser sqlParser;

    public DataApiLineageExtractor(JdbcTemplate metaJdbc, ComplexSqlLineageParser sqlParser) {
        this.metaJdbc = metaJdbc;
        this.sqlParser = sqlParser;
    }

    @Override
    public String extractorCode() {
        return "data_api";
    }

    @Override
    public String displayName() {
        return "开放数据 API 血缘采集器";
    }

    @Override
    public String description() {
        return "自动提取语义模型与 SQL 模板到对外开放数据 API 的血缘依赖（MODEL/TABLE -> API）";
    }

    @Override
    public int order() {
        return 30;
    }

    @Override
    public List<LineageEdgeRecord> extract() {
        List<LineageEdgeRecord> edges = new ArrayList<>();
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList("""
                    SELECT api_id, api_code, api_name, api_path, source_mode, model_code, sql_template
                    FROM dmp_data_api
                    """);
            for (Map<String, Object> r : rows) {
                String apiCode = str(r.get("api_code"));
                String apiId = str(r.get("api_id"));
                String key = !apiCode.isBlank() ? apiCode : apiId;
                if (key.isBlank()) continue;
                String apiNode = "api:" + key;
                String apiPath = str(r.get("api_path"));
                String modelCode = str(r.get("model_code"));
                String sqlTemplate = str(r.get("sql_template"));

                if (!modelCode.isBlank()) {
                    edges.add(new LineageEdgeRecord(
                            "ASSET", "MODEL", "model:" + modelCode,
                            "API", apiNode,
                            "语义模型服务开放 " + apiPath,
                            "API_QUERY",
                            "extractor:data_api"
                    ));
                }

                if (!sqlTemplate.isBlank()) {
                    try {
                        String sanitized = sqlParser.sanitizeParamSql(sqlTemplate);
                        Set<String> tables = sqlParser.extractUpstreamTables(sanitized);
                        for (String tbl : tables) {
                            edges.add(new LineageEdgeRecord(
                                    "ASSET", "TABLE", tbl,
                                    "API", apiNode,
                                    "SQL 模板查询 " + apiPath,
                                    "API_QUERY",
                                    "extractor:data_api"
                            ));
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return edges;
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
