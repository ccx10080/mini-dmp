package com.minidmp.etl;

import com.minidmp.config.DuckDbConfig;
import com.minidmp.datasource.DatasourceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Apache Hop RunConfig 风格 DuckDB SQL 下推编译器（ELT 模式）：
 * 将符合条件的 Kettle 可视化转换 DAG 编译为单条向量化 DuckDB CTE SQL 下推执行，
 * 亿级数据零 JVM 行级反序列化开销；若包含不支持下推的多分支/跨库算子则自动回退至流式引擎。
 */
@Service
public class EtlSqlPushdownCompiler {

    private static final Logger log = LoggerFactory.getLogger(EtlSqlPushdownCompiler.class);

    private final DuckDbConfig duckDbConfig;
    private final DatasourceService datasourceService;

    public EtlSqlPushdownCompiler(DuckDbConfig duckDbConfig, DatasourceService datasourceService) {
        this.duckDbConfig = duckDbConfig;
        this.datasourceService = datasourceService;
    }

    public record CompileResult(
            boolean eligible,
            String reason,
            String sinkType,
            String targetName,
            String writeMode,
            String selectSql,
            String executeSql,
            List<Map<String, Object>> orderedNodes
    ) {}

    @SuppressWarnings("unchecked")
    public CompileResult compile(Map<String, Object> graph) {
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) graph.getOrDefault("nodes", List.of());
        List<Map<String, Object>> edges = (List<Map<String, Object>>) graph.getOrDefault("edges", List.of());

        if (nodes.size() < 2) {
            return ineligible("至少需要 1 个输入算子和 1 个输出算子才能下推");
        }

        Map<String, Map<String, Object>> nodeMap = new LinkedHashMap<>();
        Map<String, List<Map<String, Object>>> outMap = new HashMap<>();
        Map<String, List<Map<String, Object>>> inMap = new HashMap<>();
        for (Map<String, Object> n : nodes) {
            String id = str(n.get("id"));
            nodeMap.put(id, n);
            outMap.put(id, new ArrayList<>());
            inMap.put(id, new ArrayList<>());
        }
        for (Map<String, Object> e : edges) {
            String f = str(e.get("from"));
            String t = str(e.get("to"));
            String hopType = str(e.getOrDefault("hopType", "MAIN")).toUpperCase();
            if ("ERROR".equals(hopType) || "FALSE".equals(hopType)) {
                return ineligible("包含错误分流 (ERROR) 或不满足分支 (FALSE)，需使用流式行引擎处理多路分流");
            }
            if (nodeMap.containsKey(f) && nodeMap.containsKey(t)) {
                outMap.get(f).add(e);
                inMap.get(t).add(e);
            }
        }

        // 校验线性单源单汇拓扑
        List<Map<String, Object>> sources = nodes.stream()
                .filter(n -> inMap.get(str(n.get("id"))).isEmpty())
                .toList();
        List<Map<String, Object>> sinks = nodes.stream()
                .filter(n -> outMap.get(str(n.get("id"))).isEmpty())
                .toList();
        if (sources.size() != 1 || sinks.size() != 1) {
            return ineligible("DuckDB ELT 下推要求单源单汇主链路（当前入度0节点=" + sources.size() + "，出度0节点=" + sinks.size() + "）");
        }

        List<Map<String, Object>> chain = new ArrayList<>();
        String currId = str(sources.get(0).get("id"));
        while (currId != null) {
            Map<String, Object> node = nodeMap.get(currId);
            if (chain.contains(node)) return ineligible("画布存在环路");
            chain.add(node);
            List<Map<String, Object>> outs = outMap.get(currId);
            if (outs.size() > 1) {
                return ineligible("节点 [" + str(node.get("title")) + "] 存在多路分支，回退至流式引擎");
            }
            currId = outs.isEmpty() ? null : str(outs.get(0).get("to"));
        }
        if (chain.size() != nodes.size()) {
            return ineligible("画布存在未连通的孤立节点");
        }

        // 按顺序编译每个算子为 CTE
        List<String> ctes = new ArrayList<>();
        String prevCte = null;
        String sinkType = "";
        String targetName = "";
        String writeMode = "FULL";

        for (int i = 0; i < chain.size(); i++) {
            Map<String, Object> node = chain.get(i);
            String id = sanitizeIdent(str(node.get("id")));
            String type = str(node.get("type")).toUpperCase();
            Map<String, Object> cfg = (Map<String, Object>) node.getOrDefault("cfg", Map.of());
            String cteName = "cte_" + id;

            if (i == 0) {
                if ("TABLE_INPUT".equals(type)) {
                    String dsCode = str(cfg.getOrDefault("datasourceCode", "ds_local_duckdb"));
                    if (!isDuckDb(dsCode)) {
                        return ineligible("表输入数据源 [" + dsCode + "] 非 DuckDB，回退至跨库流式引擎");
                    }
                    String customSql = str(cfg.get("customSql"));
                    String srcSql;
                    if (!customSql.isBlank()) {
                        srcSql = customSql.replaceAll(";+\\s*$", "");
                    } else {
                        String tbl = str(cfg.get("tableName"));
                        if (tbl.isBlank()) return ineligible("表输入未配置源表");
                        String where = str(cfg.get("whereClause"));
                        srcSql = "SELECT * FROM " + tbl + (where.isBlank() ? "" : " WHERE " + where);
                    }
                    ctes.add(cteName + " AS (\n  " + srcSql + "\n)");
                    prevCte = cteName;
                    continue;
                } else if ("FILE_INPUT".equals(type)) {
                    String filePath = str(cfg.get("filePath"));
                    String fmt = str(cfg.getOrDefault("format", "CSV")).toUpperCase();
                    if (filePath.isBlank()) return ineligible("文件输入未配置文件路径");
                    String fn = "PARQUET".equals(fmt)
                            ? "read_parquet('" + escapeSqlStr(filePath) + "')"
                            : "read_csv_auto('" + escapeSqlStr(filePath) + "')";
                    ctes.add(cteName + " AS (\n  SELECT * FROM " + fn + "\n)");
                    prevCte = cteName;
                    continue;
                } else {
                    return ineligible("起始算子必须为表输入或文件输入");
                }
            }

            if (i == chain.size() - 1) {
                if ("TABLE_OUTPUT".equals(type)) {
                    String dsCode = str(cfg.getOrDefault("datasourceCode", "ds_local_duckdb"));
                    if (!isDuckDb(dsCode)) {
                        return ineligible("表输出数据源 [" + dsCode + "] 非 DuckDB，回退至流式引擎");
                    }
                    targetName = str(cfg.get("targetTable"));
                    writeMode = str(cfg.getOrDefault("writeMode", "FULL")).toUpperCase();
                    if (targetName.isBlank()) return ineligible("表输出未配置目标表");
                    if ("UPSERT".equals(writeMode)) {
                        return ineligible("UPSERT 幂等合并暂由流式引擎方言原生处理");
                    }
                    sinkType = "TABLE_OUTPUT";
                    continue;
                } else if ("FILE_OUTPUT".equals(type)) {
                    targetName = str(cfg.get("filePath"));
                    writeMode = str(cfg.getOrDefault("format", "PARQUET")).toUpperCase();
                    if (targetName.isBlank()) return ineligible("文件输出未配置目标路径");
                    sinkType = "FILE_OUTPUT";
                    continue;
                } else {
                    return ineligible("末端算子必须为表输出或文件输出");
                }
            }

            // 中间加工算子编译为 CTE
            String stepSql = compileTransformCte(type, cfg, prevCte);
            if (stepSql == null) {
                return ineligible("算子 [" + str(node.get("title")) + " (" + type + ")] 暂不支持 SQL 下推");
            }
            ctes.add(cteName + " AS (\n  " + stepSql + "\n)");
            prevCte = cteName;
        }

        String selectSql = "WITH\n" + String.join(",\n", ctes) + "\nSELECT * FROM " + prevCte;
        String executeSql;
        if ("FILE_OUTPUT".equals(sinkType)) {
            String fmtOpts = "PARQUET".equals(writeMode) ? "FORMAT PARQUET" : "FORMAT CSV, HEADER TRUE";
            executeSql = "COPY (" + selectSql + ") TO '" + escapeSqlStr(targetName) + "' (" + fmtOpts + ")";
        } else if ("APPEND".equals(writeMode)) {
            executeSql = "INSERT INTO " + targetName + "\n" + selectSql;
        } else {
            executeSql = "CREATE OR REPLACE TABLE " + targetName + " AS\n" + selectSql;
        }

        return new CompileResult(true, "可全链路下推至 DuckDB 向量化引擎执行", sinkType, targetName, writeMode, selectSql, executeSql, chain);
    }

    public EtlStreamEngine.ExecutionOutcome executePushdown(CompileResult compiled) {
        long startMs = System.currentTimeMillis();
        long writtenRows = 0L;
        String status = "SUCCESS";
        String message = "DuckDB SQL 下推（ELT）执行成功";

        try (Connection conn = duckDbConfig.openConnection();
             Statement stmt = conn.createStatement()) {
            if ("TABLE_OUTPUT".equals(compiled.sinkType()) && compiled.targetName().contains(".")) {
                String schema = compiled.targetName().substring(0, compiled.targetName().indexOf('.'));
                stmt.execute("CREATE SCHEMA IF NOT EXISTS " + schema);
            }
            if ("FILE_OUTPUT".equals(compiled.sinkType())) {
                Path p = Path.of(compiled.targetName()).toAbsolutePath();
                if (p.getParent() != null) Files.createDirectories(p.getParent());
            }

            if ("TABLE_OUTPUT".equals(compiled.sinkType()) && "APPEND".equals(compiled.writeMode())) {
                // 若目标表尚不存在则自动建表
                boolean exists = false;
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + compiled.targetName())) {
                    exists = rs.next();
                } catch (Exception ignored) {
                }
                if (!exists) {
                    stmt.execute("CREATE TABLE " + compiled.targetName() + " AS\n" + compiled.selectSql());
                } else {
                    stmt.execute(compiled.executeSql());
                }
            } else {
                stmt.execute(compiled.executeSql());
            }

            // 统计输出行数
            if ("TABLE_OUTPUT".equals(compiled.sinkType())) {
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + compiled.targetName())) {
                    if (rs.next()) writtenRows = rs.getLong(1);
                }
            } else {
                String fn = "PARQUET".equals(compiled.writeMode())
                        ? "read_parquet('" + escapeSqlStr(compiled.targetName()) + "')"
                        : "read_csv_auto('" + escapeSqlStr(compiled.targetName()) + "')";
                try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + fn)) {
                    if (rs.next()) writtenRows = rs.getLong(1);
                }
            }
        } catch (Exception e) {
            status = "FAILED";
            message = "DuckDB SQL 下推执行失败: " + e.getMessage();
            log.error(message, e);
        }

        long costMs = Math.max(1L, System.currentTimeMillis() - startMs);
        long rps = (writtenRows * 1000L) / costMs;
        List<EtlModels.StepMetrics> metrics = new ArrayList<>();
        for (Map<String, Object> n : compiled.orderedNodes()) {
            metrics.add(new EtlModels.StepMetrics(
                    str(n.get("id")),
                    str(n.get("title")),
                    str(n.get("type")).toUpperCase(),
                    writtenRows,
                    writtenRows,
                    0,
                    0,
                    rps,
                    status,
                    "SUCCESS".equals(status) ? "DuckDB ELT 下推" : message
            ));
        }
        return new EtlStreamEngine.ExecutionOutcome(
                status, writtenRows, writtenRows, 0, costMs, message,
                metrics, List.of(), "DUCKDB_ELT", compiled.executeSql());
    }

    @SuppressWarnings("unchecked")
    private String compileTransformCte(String type, Map<String, Object> cfg, String prevCte) {
        return switch (type) {
            case "SELECT_VALUES" -> {
                List<Map<String, Object>> fields = (List<Map<String, Object>>) cfg.getOrDefault("fields", List.of());
                if (fields.isEmpty()) yield "SELECT * FROM " + prevCte;
                List<String> exprs = new ArrayList<>();
                for (Map<String, Object> f : fields) {
                    if (Boolean.FALSE.equals(f.get("enabled"))) continue;
                    String src = str(f.get("sourceField"));
                    String tgt = str(f.get("targetField"));
                    String castType = str(f.get("targetType")).toUpperCase();
                    if (src.isBlank()) continue;
                    String expr = switch (castType) {
                        case "STRING", "VARCHAR" -> "CAST(" + src + " AS VARCHAR)";
                        case "LONG", "BIGINT", "INT" -> "CAST(" + src + " AS BIGINT)";
                        case "DOUBLE", "DECIMAL" -> "CAST(" + src + " AS DOUBLE)";
                        case "BOOLEAN" -> "CAST(" + src + " AS BOOLEAN)";
                        default -> src;
                    };
                    String alias = tgt.isBlank() ? src : tgt;
                    exprs.add(expr.equals(alias) ? expr : expr + " AS " + alias);
                }
                yield "SELECT " + (exprs.isEmpty() ? "*" : String.join(", ", exprs)) + " FROM " + prevCte;
            }
            case "FILTER_ROWS" -> {
                String logic = str(cfg.getOrDefault("logic", "AND")).toUpperCase();
                List<Map<String, Object>> conds = (List<Map<String, Object>>) cfg.getOrDefault("conditions", List.of());
                if (conds.isEmpty()) yield "SELECT * FROM " + prevCte;
                List<String> parts = new ArrayList<>();
                for (Map<String, Object> c : conds) {
                    String f = str(c.get("field"));
                    String op = str(c.getOrDefault("op", "=")).toUpperCase();
                    String val = c.get("value") == null ? "" : String.valueOf(c.get("value")).trim();
                    String expr = switch (op) {
                        case "IS_NULL" -> f + " IS NULL";
                        case "NOT_NULL" -> f + " IS NOT NULL";
                        case ">", ">=", "<", "<=" -> f + " " + op + " " + sqlLiteral(val);
                        case "=", "!=" -> f + " " + op + " " + sqlLiteral(val);
                        case "CONTAINS" -> "CAST(" + f + " AS VARCHAR) LIKE '%" + escapeSqlStr(val) + "%'";
                        case "IN" -> {
                            List<String> items = new ArrayList<>();
                            for (String s : val.split(",")) items.add(sqlLiteral(s.trim()));
                            yield f + " IN (" + String.join(", ", items) + ")";
                        }
                        default -> "1=1";
                    };
                    parts.add(expr);
                }
                yield "SELECT * FROM " + prevCte + " WHERE " + String.join(" " + logic + " ", parts);
            }
            case "VALUE_MAPPER" -> {
                String field = str(cfg.get("field"));
                String targetField = str(cfg.get("targetField"));
                String outCol = targetField.isBlank() ? field : targetField;
                String defVal = str(cfg.get("defaultValue"));
                List<Map<String, Object>> mappings = (List<Map<String, Object>>) cfg.getOrDefault("mappings", List.of());
                if (field.isBlank() || mappings.isEmpty()) yield "SELECT * FROM " + prevCte;
                StringBuilder cb = new StringBuilder("CASE CAST(").append(field).append(" AS VARCHAR)");
                for (Map<String, Object> m : mappings) {
                    cb.append(" WHEN '").append(escapeSqlStr(str(m.get("source")))).append("' THEN '")
                      .append(escapeSqlStr(str(m.get("target")))).append("'");
                }
                if (!defVal.isBlank()) {
                    cb.append(" ELSE '").append(escapeSqlStr(defVal)).append("'");
                } else {
                    cb.append(" ELSE CAST(").append(field).append(" AS VARCHAR)");
                }
                cb.append(" END AS ").append(outCol);
                if (outCol.equalsIgnoreCase(field)) {
                    yield "SELECT * EXCLUDE (" + field + "), " + cb + " FROM " + prevCte;
                }
                yield "SELECT *, " + cb + " FROM " + prevCte;
            }
            case "FORMULA" -> {
                List<Map<String, Object>> formulas = (List<Map<String, Object>>) cfg.getOrDefault("formulas", List.of());
                if (formulas.isEmpty()) yield "SELECT * FROM " + prevCte;
                List<String> exprs = new ArrayList<>();
                for (Map<String, Object> fm : formulas) {
                    String tgt = str(fm.get("targetField"));
                    if (tgt.isBlank()) continue;
                    String op = str(fm.get("op")).toUpperCase();
                    String colA = str(fm.get("fieldA"));
                    String colB = str(fm.get("fieldB"));
                    String param = fm.get("param") == null ? "" : String.valueOf(fm.get("param"));
                    String rhs = colB.isBlank() ? sqlLiteral(param) : colB;
                    String expr = switch (op) {
                        case "ADD" -> "CAST(" + colA + " AS DOUBLE) + " + rhs;
                        case "SUB" -> "CAST(" + colA + " AS DOUBLE) - " + rhs;
                        case "MUL" -> "ROUND(CAST(" + colA + " AS DOUBLE) * " + rhs + ", 2)";
                        case "DIV" -> "CASE WHEN " + rhs + " = 0 THEN 0.0 ELSE ROUND(CAST(" + colA + " AS DOUBLE) / " + rhs + ", 4) END";
                        case "TRIM" -> "TRIM(CAST(" + colA + " AS VARCHAR))";
                        case "UPPER" -> "UPPER(CAST(" + colA + " AS VARCHAR))";
                        case "LOWER" -> "LOWER(CAST(" + colA + " AS VARCHAR))";
                        case "IF_NULL" -> "COALESCE(" + colA + ", " + sqlLiteral(param) + ")";
                        case "MASK_PHONE" -> "CASE WHEN LENGTH(CAST(" + colA + " AS VARCHAR)) >= 7 THEN SUBSTRING(CAST(" + colA + " AS VARCHAR), 1, 3) || '****' || RIGHT(CAST(" + colA + " AS VARCHAR), 4) ELSE '***' END";
                        case "MASK_NAME" -> "LEFT(CAST(" + colA + " AS VARCHAR), 1) || '***'";
                        case "CONCAT" -> "COALESCE(CAST(" + colA + " AS VARCHAR), '') || '" + escapeSqlStr(param) + "'" + (colB.isBlank() ? "" : " || COALESCE(CAST(" + colB + " AS VARCHAR), '')");
                        case "CONST" -> "'" + escapeSqlStr(param) + "'";
                        default -> colA;
                    };
                    exprs.add(expr + " AS " + tgt);
                }
                yield "SELECT *, " + String.join(", ", exprs) + " FROM " + prevCte;
            }
            case "UNIQUE_ROWS" -> {
                List<String> keys = (List<String>) cfg.getOrDefault("keyFields", List.of());
                if (keys.isEmpty()) yield "SELECT DISTINCT * FROM " + prevCte;
                yield "SELECT * FROM " + prevCte + " QUALIFY ROW_NUMBER() OVER (PARTITION BY " + String.join(", ", keys) + ") = 1";
            }
            case "GROUP_BY" -> {
                List<String> groupCols = (List<String>) cfg.getOrDefault("groupFields", List.of());
                List<Map<String, Object>> aggs = (List<Map<String, Object>>) cfg.getOrDefault("aggregations", List.of());
                List<String> selects = new ArrayList<>(groupCols);
                for (Map<String, Object> a : aggs) {
                    String func = str(a.get("func")).toUpperCase();
                    String col = str(a.get("field"));
                    String alias = str(a.get("alias"));
                    String name = !alias.isBlank() ? alias : (func.toLowerCase() + "_" + col);
                    String aggExpr = "COUNT".equals(func)
                            ? "COUNT(*)"
                            : func + "(CAST(" + col + " AS DOUBLE))";
                    selects.add(aggExpr + " AS " + name);
                }
                String gb = groupCols.isEmpty() ? "" : " GROUP BY " + String.join(", ", groupCols);
                yield "SELECT " + String.join(", ", selects) + " FROM " + prevCte + gb;
            }
            case "STREAM_LOOKUP" -> {
                String dsCode = str(cfg.getOrDefault("datasourceCode", "ds_local_duckdb"));
                String lookupTable = str(cfg.get("lookupTable"));
                String streamKey = str(cfg.get("streamKey"));
                String lookupKey = str(cfg.get("lookupKey"));
                if (!isDuckDb(dsCode) || lookupTable.isBlank() || streamKey.isBlank() || lookupKey.isBlank()) {
                    yield null;
                }
                List<Map<String, Object>> returns = (List<Map<String, Object>>) cfg.getOrDefault("returnFields", List.of());
                if (returns.isEmpty()) yield null;
                List<String> joinCols = new ArrayList<>();
                for (Map<String, Object> r : returns) {
                    String src = str(r.get("sourceField"));
                    String tgt = str(r.get("targetField"));
                    String defVal = str(r.get("defaultValue"));
                    if (src.isBlank()) continue;
                    String alias = tgt.isBlank() ? src : tgt;
                    String expr = defVal.isBlank()
                            ? "_dim." + src
                            : "COALESCE(CAST(_dim." + src + " AS VARCHAR), '" + escapeSqlStr(defVal) + "')";
                    joinCols.add(expr + " AS " + alias);
                }
                yield "SELECT _s.*, " + String.join(", ", joinCols) +
                      " FROM " + prevCte + " _s LEFT JOIN " + lookupTable + " _dim ON CAST(_s." + streamKey + " AS VARCHAR) = CAST(_dim." + lookupKey + " AS VARCHAR)";
            }
            case "JSON_EXTRACT" -> {
                String sourceField = str(cfg.get("sourceField"));
                List<Map<String, Object>> extractions = (List<Map<String, Object>>) cfg.getOrDefault("extractions", List.of());
                if (sourceField.isBlank() || extractions.isEmpty()) yield "SELECT * FROM " + prevCte;
                List<String> exprs = new ArrayList<>();
                for (Map<String, Object> ext : extractions) {
                    String path = str(ext.get("path"));
                    String tgt = str(ext.get("targetField"));
                    String defVal = str(ext.get("defaultValue"));
                    if (path.isBlank()) continue;
                    String alias = tgt.isBlank()
                            ? path.replaceAll("^\\$\\.?", "").replaceAll("[^a-zA-Z0-9_]", "_")
                            : tgt;
                    String norm = path.replaceAll("^\\$\\.?", "");
                    String jsonPath = "$." + norm.replaceAll("\\.(\\d+)(?=\\.|$)", "[$1]");
                    String rawExpr = "json_extract_string(CAST(" + sourceField + " AS VARCHAR), '" + escapeSqlStr(jsonPath) + "')";
                    String finalExpr = defVal.isBlank()
                            ? rawExpr
                            : "COALESCE(" + rawExpr + ", '" + escapeSqlStr(defVal) + "')";
                    exprs.add(finalExpr + " AS " + alias);
                }
                yield exprs.isEmpty()
                        ? "SELECT * FROM " + prevCte
                        : "SELECT *, " + String.join(", ", exprs) + " FROM " + prevCte;
            }
            default -> null;
        };
    }

    private boolean isDuckDb(String dsCode) {
        if (dsCode.isBlank() || "ds_local_duckdb".equalsIgnoreCase(dsCode)) return true;
        try {
            return "duckdb".equalsIgnoreCase(datasourceService.loadEngineType(dsCode));
        } catch (Exception e) {
            return false;
        }
    }

    private CompileResult ineligible(String reason) {
        return new CompileResult(false, reason, "", "", "", "", "", List.of());
    }

    private String sqlLiteral(String val) {
        if (val == null) return "NULL";
        if (val.matches("-?\\d+(\\.\\d+)?")) return val;
        return "'" + escapeSqlStr(val) + "'";
    }

    private String escapeSqlStr(String s) {
        return s == null ? "" : s.replace("'", "''");
    }

    private String sanitizeIdent(String s) {
        return s.replaceAll("[^a-zA-Z0-9_]", "_");
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
