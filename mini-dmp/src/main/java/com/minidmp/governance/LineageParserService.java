package com.minidmp.governance;

import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.util.TablesNamesFinder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 基于 JSQLParser 5.0 的表级与字段级 SQL 血缘解析、持久化及上下游影响分析服务。
 */
@Service
public class LineageParserService {

    private static final Pattern QUALIFIED_COL = Pattern.compile("\\b([a-zA-Z_][a-zA-Z0-9_]*)\\.([a-zA-Z_][a-zA-Z0-9_]*)\\b");

    private final JdbcTemplate metaJdbc;

    public LineageParserService(JdbcTemplate metaJdbc) {
        this.metaJdbc = metaJdbc;
    }

    public Set<String> extractUpstreamTables(String sql) {
        try {
            Statement stmt = CCJSqlParserUtil.parse(sql);
            TablesNamesFinder<Void> finder = new TablesNamesFinder<>();
            return new LinkedHashSet<>(finder.getTables(stmt));
        } catch (Exception e) {
            throw new IllegalArgumentException("SQL 血缘解析失败: " + e.getMessage(), e);
        }
    }

    /**
     * 解析 SQL 的表级与字段级血缘并幂等持久化至 dmp_lineage_edge。
     */
    public Map<String, Object> parseAndPersist(String sql, String explicitTargetTable, String sourceJob) {
        try {
            Statement stmt = CCJSqlParserUtil.parse(sql);
            String targetTable = explicitTargetTable;
            Select select = null;

            if (stmt instanceof CreateTable ct) {
                if (targetTable == null || targetTable.isBlank()) {
                    targetTable = ct.getTable().getFullyQualifiedName();
                }
                select = ct.getSelect();
            } else if (stmt instanceof Insert ins) {
                if (targetTable == null || targetTable.isBlank()) {
                    targetTable = ins.getTable().getFullyQualifiedName();
                }
                select = ins.getSelect();
            } else if (stmt instanceof Select s) {
                select = s;
            }

            Set<String> allTables = extractUpstreamTables(sql);
            if (targetTable != null && !targetTable.isBlank()) {
                allTables.remove(targetTable);
            }

            List<Map<String, String>> tableEdges = new ArrayList<>();
            List<Map<String, String>> columnEdges = new ArrayList<>();

            if (targetTable != null && !targetTable.isBlank()) {
                for (String upstream : allTables) {
                    upsertEdge("TABLE", "TABLE", upstream, "TABLE", targetTable, sql, sourceJob);
                    tableEdges.add(Map.of("upstream", upstream, "downstream", targetTable));
                }

                if (select instanceof PlainSelect ps) {
                    Map<String, String> aliasToTable = buildAliasMap(ps);
                    String defaultTable = allTables.size() == 1 ? allTables.iterator().next() : null;
                    for (SelectItem<?> item : ps.getSelectItems()) {
                        String exprStr = item.getExpression().toString();
                        String targetCol = item.getAlias() != null
                                ? item.getAlias().getName()
                                : deriveColumnName(exprStr);
                        if (targetCol == null || "*".equals(targetCol)) {
                            continue;
                        }
                        String downstreamCol = targetTable + "." + targetCol;
                        Set<String> sourceCols = extractSourceColumns(exprStr, aliasToTable, defaultTable);
                        for (String srcCol : sourceCols) {
                            upsertEdge("COLUMN", "COLUMN", srcCol, "COLUMN", downstreamCol, exprStr, sourceJob);
                            columnEdges.add(Map.of("upstream", srcCol, "downstream", downstreamCol));
                        }
                    }
                }
            }

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("targetTable", targetTable);
            res.put("upstreamTables", allTables);
            res.put("tableEdges", tableEdges);
            res.put("columnEdges", columnEdges);
            return res;
        } catch (Exception e) {
            throw new IllegalArgumentException("血缘解析入库失败: " + e.getMessage(), e);
        }
    }

    /**
     * 按方向（UPSTREAM / DOWNSTREAM）递归追踪血缘图谱，用于变更影响评估。
     */
    public Map<String, Object> traceImpact(String nodeId, String direction, int maxDepth) {
        boolean isUpstream = "UPSTREAM".equalsIgnoreCase(direction);
        int limitDepth = Math.min(Math.max(maxDepth, 1), 6);

        Set<String> visitedNodes = new LinkedHashSet<>();
        List<Map<String, Object>> edges = new ArrayList<>();
        Deque<Map.Entry<String, Integer>> queue = new ArrayDeque<>();

        visitedNodes.add(nodeId);
        queue.add(Map.entry(nodeId, 0));

        while (!queue.isEmpty()) {
            Map.Entry<String, Integer> curr = queue.poll();
            String currentId = curr.getKey();
            int depth = curr.getValue();
            if (depth >= limitDepth) continue;

            String query = isUpstream
                    ? "SELECT lineage_level, upstream_type, upstream_id, downstream_type, downstream_id, source_job FROM dmp_lineage_edge WHERE downstream_id = ?"
                    : "SELECT lineage_level, upstream_type, upstream_id, downstream_type, downstream_id, source_job FROM dmp_lineage_edge WHERE upstream_id = ?";

            List<Map<String, Object>> found = metaJdbc.queryForList(query, currentId);
            for (Map<String, Object> row : found) {
                edges.add(row);
                String nextNode = String.valueOf(isUpstream ? row.get("upstream_id") : row.get("downstream_id"));
                if (visitedNodes.add(nextNode)) {
                    queue.add(Map.entry(nextNode, depth + 1));
                }
            }
        }

        Map<String, Object> graph = new LinkedHashMap<>();
        graph.put("rootNode", nodeId);
        graph.put("direction", isUpstream ? "UPSTREAM" : "DOWNSTREAM");
        graph.put("nodes", visitedNodes);
        graph.put("edges", edges);
        return graph;
    }

    /**
     * 查询指标的上游来源表血缘及最新 DQC 质量状态（供 BI 悬浮提示与血缘跳转）。
     */
    public Map<String, Object> getMetricLineage(String metricCode, int depth) {
        Map<String, Object> metric = metaJdbc.queryForMap(
                "SELECT m.metric_code, m.metric_name, m.model_code, t.id AS table_id, t.schema_name, t.table_name " +
                "FROM dmp_metric_definition m " +
                "JOIN dmp_semantic_model sm ON m.model_code = sm.model_code " +
                "JOIN dmp_table_asset t ON sm.primary_table_id = t.id " +
                "WHERE m.metric_code = ?", metricCode);

        String primaryTable = metric.get("schema_name") + "." + metric.get("table_name");
        Long tableId = ((Number) metric.get("table_id")).longValue();

        List<Map<String, Object>> recentDqc = metaJdbc.queryForList(
                "SELECT r.rule_code, r.severity, l.status, l.actual_value, l.executed_at " +
                "FROM dmp_dqc_rule r LEFT JOIN dmp_dqc_execution_log l ON r.id = l.rule_id " +
                "WHERE r.table_id = ? ORDER BY l.executed_at DESC LIMIT 10", tableId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("metricCode", metric.get("metric_code"));
        result.put("metricName", metric.get("metric_name"));
        result.put("modelCode", metric.get("model_code"));
        result.put("primaryTable", primaryTable);
        result.put("upstreamGraph", traceImpact(primaryTable, "UPSTREAM", depth));
        result.put("recentDqcLogs", recentDqc);
        return result;
    }

    private void upsertEdge(String level, String upType, String upId, String downType, String downId, String sql, String job) {
        List<Long> existing = metaJdbc.queryForList(
                "SELECT id FROM dmp_lineage_edge WHERE lineage_level = ? AND upstream_type = ? AND upstream_id = ? AND downstream_type = ? AND downstream_id = ?",
                Long.class, level, upType, upId, downType, downId);
        if (!existing.isEmpty()) {
            metaJdbc.update("UPDATE dmp_lineage_edge SET transform_sql = ?, source_job = ? WHERE id = ?",
                    sql, job, existing.get(0));
        } else {
            metaJdbc.update(
                    "INSERT INTO dmp_lineage_edge (lineage_level, upstream_type, upstream_id, downstream_type, downstream_id, transform_sql, source_job) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?)",
                    level, upType, upId, downType, downId, sql, job);
        }
    }

    private Map<String, String> buildAliasMap(PlainSelect ps) {
        Map<String, String> map = new LinkedHashMap<>();
        registerFromItem(ps.getFromItem(), map);
        if (ps.getJoins() != null) {
            for (Join join : ps.getJoins()) {
                registerFromItem(join.getFromItem(), map);
            }
        }
        return map;
    }

    private void registerFromItem(FromItem item, Map<String, String> map) {
        if (item instanceof Table t) {
            String fullName = t.getFullyQualifiedName();
            map.put(t.getName(), fullName);
            if (t.getAlias() != null) {
                map.put(t.getAlias().getName(), fullName);
            }
        }
    }

    private Set<String> extractSourceColumns(String expr, Map<String, String> aliasMap, String defaultTable) {
        Set<String> cols = new LinkedHashSet<>();
        Matcher m = QUALIFIED_COL.matcher(expr);
        while (m.find()) {
            String prefix = m.group(1);
            String col = m.group(2);
            String resolvedTable = aliasMap.getOrDefault(prefix, prefix);
            cols.add(resolvedTable + "." + col);
        }
        if (cols.isEmpty() && defaultTable != null && expr.matches("^[a-zA-Z_][a-zA-Z0-9_]*$")) {
            cols.add(defaultTable + "." + expr);
        }
        return cols;
    }

    private String deriveColumnName(String expr) {
        if (expr.contains(".")) {
            return expr.substring(expr.lastIndexOf('.') + 1).replaceAll("[^a-zA-Z0-9_]", "");
        }
        return expr.matches("^[a-zA-Z_][a-zA-Z0-9_]*$") ? expr : null;
    }
}
