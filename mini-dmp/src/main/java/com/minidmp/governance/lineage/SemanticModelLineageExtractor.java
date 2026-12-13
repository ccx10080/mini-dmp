package com.minidmp.governance.lineage;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 语义模型血缘采集器 SPI（TABLE -> MODEL）：
 * 解析语义模型的主事实表、维度关联表（joins_cfg）与预聚合加速表（pre_aggs_cfg）。
 */
@Component
public class SemanticModelLineageExtractor implements LineageExtractor {

    private final JdbcTemplate metaJdbc;
    private final ObjectMapper objectMapper;

    public SemanticModelLineageExtractor(JdbcTemplate metaJdbc, ObjectMapper objectMapper) {
        this.metaJdbc = metaJdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public String extractorCode() {
        return "semantic_model";
    }

    @Override
    public String displayName() {
        return "语义模型血缘采集器";
    }

    @Override
    public String description() {
        return "自动提取物理表（主表/JOIN维表/预聚合表）到语义模型的依赖关系（TABLE -> MODEL）";
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public List<LineageEdgeRecord> extract() {
        List<LineageEdgeRecord> edges = new ArrayList<>();
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList("""
                    SELECT sm.model_code, sm.model_name, sm.joins_cfg, sm.pre_aggs_cfg,
                           t.schema_name, t.table_name
                    FROM dmp_semantic_model sm
                    LEFT JOIN dmp_table_asset t ON sm.primary_table_id = t.id
                    """);
            for (Map<String, Object> r : rows) {
                String modelCode = str(r.get("model_code"));
                if (modelCode.isBlank()) continue;
                String modelNode = "model:" + modelCode;
                String modelName = str(r.get("model_name"));
                String schema = str(r.get("schema_name"));
                String table = str(r.get("table_name"));

                if (!schema.isBlank() && !table.isBlank()) {
                    edges.add(new LineageEdgeRecord(
                            "ASSET", "TABLE", schema + "." + table,
                            "MODEL", modelNode,
                            "主事实/宽表绑定 -> " + (modelName.isBlank() ? modelCode : modelName),
                            "SEMANTIC_BIND",
                            "extractor:semantic_model"
                    ));
                }

                for (String joinTable : extractTableNamesFromJson(r.get("joins_cfg"), "table", "targetTable", "rightTable")) {
                    edges.add(new LineageEdgeRecord(
                            "ASSET", "TABLE", joinTable,
                            "MODEL", modelNode,
                            "语义模型 JOIN 关联表",
                            "SEMANTIC_JOIN",
                            "extractor:semantic_model"
                    ));
                }

                for (String preAggTable : extractTableNamesFromJson(r.get("pre_aggs_cfg"), "targetTable", "table")) {
                    edges.add(new LineageEdgeRecord(
                            "ASSET", "TABLE", preAggTable,
                            "MODEL", modelNode,
                            "语义模型物化预聚合加速表",
                            "SEMANTIC_PRE_AGG",
                            "extractor:semantic_model"
                    ));
                }
            }
        } catch (Exception ignored) {
        }
        return edges;
    }

    private Set<String> extractTableNamesFromJson(Object raw, String... keys) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null) return out;
        String text = String.valueOf(raw).trim();
        if (text.isBlank() || "[]".equals(text)) return out;
        try {
            List<Map<String, Object>> list = objectMapper.readValue(text, new TypeReference<>() {});
            for (Map<String, Object> item : list) {
                for (String k : keys) {
                    String v = str(item.get(k));
                    if (!v.isBlank()) out.add(v);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
