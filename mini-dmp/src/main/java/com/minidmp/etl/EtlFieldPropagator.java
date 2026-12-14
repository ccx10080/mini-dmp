package com.minidmp.etl;

import com.minidmp.datasource.DatasourceService;
import com.minidmp.sync.DataIntegrationService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Kettle 风格字段沿连线自动向下游传递推导器（Field Propagation）：
 * 按拓扑顺序计算画布上每个算子的输入字段与输出字段，供前端下游节点直接下拉选字段。
 */
@Service
public class EtlFieldPropagator {

    private final DataIntegrationService dataIntegrationService;
    private final DatasourceService datasourceService;
    private final EtlStreamEngine etlStreamEngine;

    public EtlFieldPropagator(DataIntegrationService dataIntegrationService,
                              DatasourceService datasourceService,
                              EtlStreamEngine etlStreamEngine) {
        this.dataIntegrationService = dataIntegrationService;
        this.datasourceService = datasourceService;
        this.etlStreamEngine = etlStreamEngine;
    }

    @SuppressWarnings("unchecked")
    public Map<String, EtlModels.NodeSchema> inferGraphSchema(Map<String, Object> graph) {
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) graph.getOrDefault("nodes", List.of());
        List<Map<String, Object>> edges = (List<Map<String, Object>>) graph.getOrDefault("edges", List.of());

        Map<String, Map<String, Object>> nodeMap = new LinkedHashMap<>();
        Map<String, List<Map<String, Object>>> inEdges = new HashMap<>();
        Map<String, Integer> indeg = new HashMap<>();
        Map<String, List<String>> adj = new HashMap<>();

        for (Map<String, Object> n : nodes) {
            String id = str(n.get("id"));
            nodeMap.put(id, n);
            inEdges.put(id, new ArrayList<>());
            indeg.put(id, 0);
            adj.put(id, new ArrayList<>());
        }
        for (Map<String, Object> e : edges) {
            String from = str(e.get("from"));
            String to = str(e.get("to"));
            if (nodeMap.containsKey(from) && nodeMap.containsKey(to)) {
                inEdges.get(to).add(e);
                adj.get(from).add(to);
                indeg.put(to, indeg.get(to) + 1);
            }
        }

        List<String> topo = new ArrayList<>();
        List<String> q = new ArrayList<>();
        for (var entry : indeg.entrySet()) {
            if (entry.getValue() == 0) q.add(entry.getKey());
        }
        while (!q.isEmpty()) {
            String curr = q.remove(0);
            topo.add(curr);
            for (String nxt : adj.get(curr)) {
                int d = indeg.get(nxt) - 1;
                indeg.put(nxt, d);
                if (d == 0) q.add(nxt);
            }
        }
        for (String id : nodeMap.keySet()) {
            if (!topo.contains(id)) topo.add(id);
        }

        Map<String, EtlModels.NodeSchema> result = new LinkedHashMap<>();
        for (String id : topo) {
            Map<String, Object> node = nodeMap.get(id);
            String type = str(node.get("type")).toUpperCase();
            Map<String, Object> cfg = (Map<String, Object>) node.getOrDefault("cfg", Map.of());

            List<EtlModels.FieldMeta> inputFields = collectInputFields(inEdges.get(id), result);
            List<EtlModels.FieldMeta> outputFields = computeOutputFields(id, type, cfg, inputFields);
            result.put(id, new EtlModels.NodeSchema(inputFields, outputFields));
        }
        return result;
    }

    private List<EtlModels.FieldMeta> collectInputFields(
            List<Map<String, Object>> incoming,
            Map<String, EtlModels.NodeSchema> computed) {
        List<EtlModels.FieldMeta> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> edge : incoming) {
            String fromId = str(edge.get("from"));
            String hopType = str(edge.getOrDefault("hopType", "MAIN")).toUpperCase();
            EtlModels.NodeSchema parent = computed.get(fromId);
            if (parent == null) continue;
            for (EtlModels.FieldMeta fm : parent.outputFields()) {
                if (seen.add(fm.name().toLowerCase())) {
                    out.add(fm);
                }
            }
            if ("ERROR".equals(hopType)) {
                for (String errCol : List.of("_error_step", "_error_msg", "_error_time")) {
                    if (seen.add(errCol)) {
                        out.add(new EtlModels.FieldMeta(errCol, "VARCHAR", fromId));
                    }
                }
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<EtlModels.FieldMeta> computeOutputFields(
            String stepId, String type, Map<String, Object> cfg, List<EtlModels.FieldMeta> inputFields) {

        return switch (type) {
            case "TABLE_INPUT" -> introspectTableInput(stepId, cfg);
            case "FILE_INPUT" -> introspectFileInput(stepId, cfg);
            case "HTTP_INPUT" -> introspectHttpInput(stepId, cfg);
            case "CDC_INPUT" -> introspectCdcInput(stepId, cfg);
            case "KAFKA_INPUT" -> introspectKafkaInput(stepId, cfg);
            case "JSON_EXTRACT" -> {
                List<EtlModels.FieldMeta> out = new ArrayList<>(inputFields);
                Set<String> seen = new HashSet<>();
                out.forEach(f -> seen.add(f.name().toLowerCase()));
                List<Map<String, Object>> extractions = (List<Map<String, Object>>) cfg.getOrDefault("extractions", List.of());
                for (Map<String, Object> ext : extractions) {
                    String tgt = str(ext.get("targetField"));
                    if (tgt.isBlank()) {
                        tgt = str(ext.get("path")).replaceAll("^\\$\\.?", "").replaceAll("[^a-zA-Z0-9_]", "_");
                    }
                    if (!tgt.isBlank() && seen.add(tgt.toLowerCase())) {
                        out.add(new EtlModels.FieldMeta(tgt, "VARCHAR", stepId));
                    }
                }
                yield out;
            }
            case "UNION_STREAMS" -> inputFields;
            case "STREAM_LOOKUP" -> {
                List<EtlModels.FieldMeta> out = new ArrayList<>(inputFields);
                Set<String> seen = new HashSet<>();
                out.forEach(f -> seen.add(f.name().toLowerCase()));
                List<Map<String, Object>> returns = (List<Map<String, Object>>) cfg.getOrDefault("returnFields", List.of());
                for (Map<String, Object> r : returns) {
                    String src = str(r.get("sourceField"));
                    String tgt = str(r.get("targetField"));
                    String finalName = tgt.isBlank() ? src : tgt;
                    if (!finalName.isBlank() && seen.add(finalName.toLowerCase())) {
                        out.add(new EtlModels.FieldMeta(finalName, "VARCHAR", stepId));
                    }
                }
                yield out;
            }
            case "SELECT_VALUES" -> {
                List<Map<String, Object>> fields = (List<Map<String, Object>>) cfg.getOrDefault("fields", List.of());
                if (fields.isEmpty()) yield inputFields;
                List<EtlModels.FieldMeta> out = new ArrayList<>();
                for (Map<String, Object> f : fields) {
                    if (Boolean.FALSE.equals(f.get("enabled"))) continue;
                    String src = str(f.get("sourceField"));
                    String tgt = str(f.get("targetField"));
                    String castType = str(f.get("targetType"));
                    if (src.isBlank()) continue;
                    String finalName = tgt.isBlank() ? src : tgt;
                    String finalType = !castType.isBlank() ? castType : findType(inputFields, src);
                    out.add(new EtlModels.FieldMeta(finalName, finalType, stepId));
                }
                yield out.isEmpty() ? inputFields : out;
            }
            case "FORMULA" -> {
                List<EtlModels.FieldMeta> out = new ArrayList<>(inputFields);
                Set<String> seen = new HashSet<>();
                out.forEach(f -> seen.add(f.name().toLowerCase()));
                List<Map<String, Object>> formulas = (List<Map<String, Object>>) cfg.getOrDefault("formulas", List.of());
                for (Map<String, Object> fm : formulas) {
                    String target = str(fm.get("targetField"));
                    if (!target.isBlank() && seen.add(target.toLowerCase())) {
                        String op = str(fm.get("op")).toUpperCase();
                        String dt = (op.equals("ADD") || op.equals("SUB") || op.equals("MUL") || op.equals("DIV"))
                                ? "DOUBLE" : "VARCHAR";
                        out.add(new EtlModels.FieldMeta(target, dt, stepId));
                    }
                }
                yield out;
            }
            case "GROUP_BY" -> {
                List<String> groupCols = (List<String>) cfg.getOrDefault("groupFields", List.of());
                List<Map<String, Object>> aggs = (List<Map<String, Object>>) cfg.getOrDefault("aggregations", List.of());
                List<EtlModels.FieldMeta> out = new ArrayList<>();
                for (String g : groupCols) {
                    if (g != null && !g.isBlank()) {
                        out.add(new EtlModels.FieldMeta(g, findType(inputFields, g), stepId));
                    }
                }
                for (Map<String, Object> a : aggs) {
                    String alias = str(a.get("alias"));
                    String func = str(a.get("func")).toUpperCase();
                    String col = str(a.get("field"));
                    String name = !alias.isBlank() ? alias : (func.toLowerCase() + "_" + col);
                    String dt = "COUNT".equals(func) ? "BIGINT" : "DOUBLE";
                    out.add(new EtlModels.FieldMeta(name, dt, stepId));
                }
                yield out.isEmpty() ? inputFields : out;
            }
            default -> inputFields;
        };
    }

    private List<EtlModels.FieldMeta> introspectTableInput(String stepId, Map<String, Object> cfg) {
        String dsCode = str(cfg.getOrDefault("datasourceCode", "ds_local_duckdb"));
        String table = str(cfg.get("tableName"));
        String customSql = str(cfg.get("customSql"));

        if (!customSql.isBlank()) {
            try {
                List<Map<String, Object>> sample = datasourceService.queryByCode(
                        dsCode, "SELECT * FROM (" + customSql.replaceAll(";+\\s*$", "") + ") _p LIMIT 1");
                if (!sample.isEmpty()) {
                    List<EtlModels.FieldMeta> out = new ArrayList<>();
                    for (var entry : sample.get(0).entrySet()) {
                        String dt = entry.getValue() instanceof Number ? "DOUBLE" : "VARCHAR";
                        out.add(new EtlModels.FieldMeta(entry.getKey(), dt, stepId));
                    }
                    return out;
                }
            } catch (Exception ignored) {
            }
        }
        if (!table.isBlank()) {
            try {
                List<Map<String, Object>> cols = dataIntegrationService.listSourceColumns(dsCode, table);
                List<EtlModels.FieldMeta> out = new ArrayList<>();
                for (Map<String, Object> c : cols) {
                    String name = pickIgnoreCase(c, "column_name");
                    String dtype = pickIgnoreCase(c, "data_type");
                    if (!name.isBlank()) {
                        out.add(new EtlModels.FieldMeta(name, dtype.isBlank() ? "VARCHAR" : dtype, stepId));
                    }
                }
                return out;
            } catch (Exception ignored) {
            }
        }
        return List.of();
    }

    private List<EtlModels.FieldMeta> introspectFileInput(String stepId, Map<String, Object> cfg) {
        String filePath = str(cfg.get("filePath"));
        String fmt = str(cfg.getOrDefault("format", "CSV")).toUpperCase();
        if (filePath.isBlank()) return List.of();
        try {
            String escaped = filePath.replace("'", "''");
            String fn = "PARQUET".equals(fmt)
                    ? "read_parquet('" + escaped + "')"
                    : "read_csv_auto('" + escaped + "')";
            List<Map<String, Object>> sample = datasourceService.queryByCode(
                    "ds_local_duckdb", "SELECT * FROM " + fn + " LIMIT 1");
            if (!sample.isEmpty()) {
                List<EtlModels.FieldMeta> out = new ArrayList<>();
                for (var entry : sample.get(0).entrySet()) {
                    String dt = entry.getValue() instanceof Number ? "DOUBLE" : "VARCHAR";
                    out.add(new EtlModels.FieldMeta(entry.getKey(), dt, stepId));
                }
                return out;
            }
        } catch (Exception ignored) {
        }
        return List.of();
    }

    private List<EtlModels.FieldMeta> introspectHttpInput(String stepId, Map<String, Object> cfg) {
        if (str(cfg.get("url")).isBlank()) return List.of();
        try {
            List<Map<String, Object>> sample = etlStreamEngine.fetchHttpInputRows(cfg, 1);
            if (!sample.isEmpty()) {
                List<EtlModels.FieldMeta> out = new ArrayList<>();
                for (var entry : sample.get(0).entrySet()) {
                    String dt = entry.getValue() instanceof Number ? "DOUBLE" : "VARCHAR";
                    out.add(new EtlModels.FieldMeta(entry.getKey(), dt, stepId));
                }
                return out;
            }
        } catch (Exception ignored) {
        }
        return List.of();
    }

    private List<EtlModels.FieldMeta> introspectCdcInput(String stepId, Map<String, Object> cfg) {
        try {
            List<Map<String, Object>> sample = etlStreamEngine.readCdcInputPreview(cfg, 1);
            if (!sample.isEmpty()) {
                List<EtlModels.FieldMeta> out = new ArrayList<>();
                for (var entry : sample.get(0).entrySet()) {
                    if ("_row_kind".equals(entry.getKey()) || "_cdc_offset".equals(entry.getKey())) continue;
                    String dt = entry.getValue() instanceof Number ? "DOUBLE" : "VARCHAR";
                    out.add(new EtlModels.FieldMeta(entry.getKey(), dt, stepId));
                }
                return out;
            }
        } catch (Exception ignored) {
        }
        return List.of();
    }

    private List<EtlModels.FieldMeta> introspectKafkaInput(String stepId, Map<String, Object> cfg) {
        try {
            List<Map<String, Object>> sample = etlStreamEngine.readKafkaInputPreview(cfg, 1);
            if (!sample.isEmpty()) {
                List<EtlModels.FieldMeta> out = new ArrayList<>();
                for (var entry : sample.get(0).entrySet()) {
                    if ("_row_kind".equals(entry.getKey()) || "_kafka_offset".equals(entry.getKey())) continue;
                    String dt = entry.getValue() instanceof Number ? "DOUBLE" : "VARCHAR";
                    out.add(new EtlModels.FieldMeta(entry.getKey(), dt, stepId));
                }
                return out;
            }
        } catch (Exception ignored) {
        }
        return List.of();
    }

    private String findType(List<EtlModels.FieldMeta> fields, String name) {
        for (EtlModels.FieldMeta f : fields) {
            if (f.name().equalsIgnoreCase(name)) return f.type();
        }
        return "VARCHAR";
    }

    private String pickIgnoreCase(Map<String, Object> row, String key) {
        for (var e : row.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key) && e.getValue() != null) return String.valueOf(e.getValue());
        }
        return "";
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
