package com.minidmp.workflow;

import com.minidmp.engine.DuckDbQueryEngine;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 免写 SQL 可视化清洗与脏数据分流（Quarantine）执行器：
 * 1. 按可视化勾选规则自动生成校验条件，将不合格行分流写入 <targetTable>_dirty 并标注 _dirty_reason
 * 2. 将合格行执行主键去重（可选）后写入目标表
 */
@Service
public class DataCleanExecutor {

    private final DuckDbQueryEngine duckDbQueryEngine;

    public DataCleanExecutor(DuckDbQueryEngine duckDbQueryEngine) {
        this.duckDbQueryEngine = duckDbQueryEngine;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> execute(Map<String, Object> cfg) {
        String sourceTable = str(cfg.get("sourceTable"));
        String targetTable = str(cfg.get("targetTable"));
        if (sourceTable.isBlank() || targetTable.isBlank()) {
            throw new IllegalArgumentException("清洗节点必须配置 sourceTable 与 targetTable");
        }
        String dirtyTable = str(cfg.get("dirtyTable"));
        if (dirtyTable.isBlank()) {
            dirtyTable = targetTable + "_dirty";
        }
        String dedupKey = str(cfg.get("dedupKey"));
        List<Map<String, Object>> rules = (List<Map<String, Object>>) cfg.getOrDefault("rules", List.of());

        ensureSchema(targetTable);
        ensureSchema(dirtyTable);

        List<String> validConds = new ArrayList<>();
        List<String> reasonCases = new ArrayList<>();

        for (Map<String, Object> r : rules) {
            String type = str(r.get("type")).toUpperCase();
            String col = str(r.get("column"));
            String val = str(r.get("value"));
            if (type.isBlank()) continue;

            String passExpr = switch (type) {
                case "NOT_NULL" -> col + " IS NOT NULL AND TRIM(CAST(" + col + " AS VARCHAR)) <> ''";
                case "NON_NEGATIVE" -> col + " IS NOT NULL AND " + col + " >= 0";
                case "MIN_VALUE" -> col + " IS NOT NULL AND " + col + " >= " + safeNum(val);
                case "MAX_VALUE" -> col + " IS NOT NULL AND " + col + " <= " + safeNum(val);
                case "IN_LIST" -> col + " IN (" + formatInList(val) + ")";
                case "CUSTOM_EXPR" -> "(" + val + ")";
                default -> null;
            };
            if (passExpr != null) {
                validConds.add("(" + passExpr + ")");
                String reasonLabel = (type + ":" + col).replace("'", "''");
                reasonCases.add("CASE WHEN NOT (" + passExpr + ") THEN '" + reasonLabel + "' ELSE NULL END");
            }
        }

        long dirtyRows = 0L;
        if (!validConds.isEmpty()) {
            String allValid = String.join(" AND ", validConds);
            String reasonExpr = "CONCAT_WS('; ', " + String.join(", ", reasonCases) + ")";
            String dirtySql = "CREATE OR REPLACE TABLE " + dirtyTable + " AS " +
                    "SELECT *, " + reasonExpr + " AS _dirty_reason, CURRENT_TIMESTAMP AS _quarantine_time " +
                    "FROM " + sourceTable + " WHERE NOT (" + allValid + ")";
            duckDbQueryEngine.executeUpdate(dirtySql);
            dirtyRows = countTable(dirtyTable);

            String cleanSelect = "SELECT * FROM " + sourceTable + " WHERE " + allValid;
            if (!dedupKey.isBlank()) {
                cleanSelect += " QUALIFY ROW_NUMBER() OVER (PARTITION BY " + dedupKey + " ORDER BY 1) = 1";
            }
            duckDbQueryEngine.executeUpdate("CREATE OR REPLACE TABLE " + targetTable + " AS " + cleanSelect);
        } else {
            String cleanSelect = "SELECT * FROM " + sourceTable;
            if (!dedupKey.isBlank()) {
                cleanSelect += " QUALIFY ROW_NUMBER() OVER (PARTITION BY " + dedupKey + " ORDER BY 1) = 1";
            }
            duckDbQueryEngine.executeUpdate("CREATE OR REPLACE TABLE " + targetTable + " AS " + cleanSelect);
        }

        long cleanRows = countTable(targetTable);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sourceTable", sourceTable);
        result.put("targetTable", targetTable);
        result.put("dirtyTable", dirtyTable);
        result.put("cleanRows", cleanRows);
        result.put("dirtyRows", dirtyRows);
        return result;
    }

    private void ensureSchema(String fullTable) {
        if (fullTable.contains(".")) {
            String schema = fullTable.substring(0, fullTable.indexOf('.'));
            duckDbQueryEngine.executeUpdate("CREATE SCHEMA IF NOT EXISTS " + schema);
        }
    }

    private long countTable(String table) {
        List<Map<String, Object>> rows = duckDbQueryEngine.executeQuery("SELECT COUNT(*) AS cnt FROM " + table);
        if (rows.isEmpty()) return 0L;
        Object v = rows.get(0).get("cnt");
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private String safeNum(String raw) {
        return raw.matches("-?\\d+(\\.\\d+)?") ? raw : "0";
    }

    private String formatInList(String csv) {
        List<String> items = new ArrayList<>();
        for (String part : csv.split(",")) {
            String t = part.trim();
            if (!t.isEmpty()) {
                items.add("'" + t.replace("'", "''") + "'");
            }
        }
        return items.isEmpty() ? "''" : String.join(", ", items);
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
