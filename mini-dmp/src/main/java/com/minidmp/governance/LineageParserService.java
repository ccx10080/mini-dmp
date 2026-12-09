package com.minidmp.governance;

import jakarta.annotation.PostConstruct;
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
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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

    /**
     * 首次启动时若尚无字段级血缘，自动注册内置示例交易数仓的表级与字段级血缘，开箱可体验字段级影响分析。
     */
    @PostConstruct
    public void seedDefaultColumnLineageIfEmpty() {
        try {
            Integer cnt = metaJdbc.queryForObject(
                    "SELECT COUNT(*) FROM dmp_lineage_edge WHERE lineage_level = 'COLUMN'", Integer.class);
            if (cnt != null && cnt == 0) {
                String dwsSql = """
                        SELECT o.pay_date AS pay_date,
                               s.region_name AS region_name,
                               o.channel_code AS channel_code,
                               COUNT(DISTINCT o.order_id) AS paid_order_cnt,
                               SUM(o.pay_amt) AS pay_amount
                        FROM dwd.dwd_trade_order_detail o
                        LEFT JOIN dim.dim_store s ON o.store_id = s.store_id
                        GROUP BY o.pay_date, s.region_name, o.channel_code
                        """;
                parseAndPersist(dwsSql, "dws.dws_trade_order_1d", "etl_dws_trade_order_1d");
            }
        } catch (Exception ignored) {
            // 测试或表尚未就绪时跳过
        }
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
        return traceImpactInternal(nodeId, direction, maxDepth, null);
    }

    private Map<String, Object> traceImpactInternal(String nodeId, String direction, int maxDepth, String lineageLevel) {
        boolean isUpstream = "UPSTREAM".equalsIgnoreCase(direction);
        int limitDepth = Math.min(Math.max(maxDepth, 1), 6);

        Set<String> visitedNodes = new LinkedHashSet<>();
        List<Map<String, Object>> edges = new ArrayList<>();
        Set<String> seenEdges = new LinkedHashSet<>();
        Deque<Map.Entry<String, Integer>> queue = new ArrayDeque<>();

        visitedNodes.add(nodeId);
        queue.add(Map.entry(nodeId, 0));

        while (!queue.isEmpty()) {
            Map.Entry<String, Integer> curr = queue.poll();
            String currentId = curr.getKey();
            int depth = curr.getValue();
            if (depth >= limitDepth) continue;

            String levelClause = (lineageLevel != null && !lineageLevel.isBlank()) ? " AND lineage_level = ?" : "";
            String query = isUpstream
                    ? "SELECT lineage_level, upstream_type, upstream_id, downstream_type, downstream_id, transform_sql, source_job " +
                      "FROM dmp_lineage_edge WHERE downstream_id = ?" + levelClause
                    : "SELECT lineage_level, upstream_type, upstream_id, downstream_type, downstream_id, transform_sql, source_job " +
                      "FROM dmp_lineage_edge WHERE upstream_id = ?" + levelClause;

            List<Map<String, Object>> found = (lineageLevel != null && !lineageLevel.isBlank())
                    ? metaJdbc.queryForList(query, currentId, lineageLevel)
                    : metaJdbc.queryForList(query, currentId);

            for (Map<String, Object> row : found) {
                String edgeKey = row.get("upstream_id") + "->" + row.get("downstream_id") + "::" + row.get("lineage_level");
                if (seenEdges.add(edgeKey)) {
                    edges.add(row);
                }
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
     * 列出已建立字段级血缘关系的全部字段节点（支持按表名或关键词筛选）。
     */
    public List<Map<String, Object>> listLineageColumns(String tableName, String keyword) {
        List<Map<String, Object>> edges = metaJdbc.queryForList(
                "SELECT upstream_id, downstream_id FROM dmp_lineage_edge WHERE lineage_level = 'COLUMN'");
        Map<String, int[]> counts = new LinkedHashMap<>();
        for (Map<String, Object> e : edges) {
            String up = String.valueOf(e.get("upstream_id"));
            String down = String.valueOf(e.get("downstream_id"));
            counts.computeIfAbsent(up, k -> new int[2])[1]++;   // downstream count
            counts.computeIfAbsent(down, k -> new int[2])[0]++; // upstream count
        }

        String tblFilter = tableName == null ? "" : tableName.trim().toLowerCase(Locale.ROOT);
        String kwFilter = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);

        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, int[]> entry : counts.entrySet()) {
            String colId = entry.getKey();
            String tbl = extractTableFromColumnId(colId);
            String col = extractColumnNameFromColumnId(colId);
            if (!tblFilter.isEmpty() && !tbl.toLowerCase(Locale.ROOT).equals(tblFilter)) {
                continue;
            }
            if (!kwFilter.isEmpty() && !colId.toLowerCase(Locale.ROOT).contains(kwFilter)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("columnId", colId);
            item.put("tableName", tbl);
            item.put("columnName", col);
            item.put("layer", inferLayerFromName(tbl));
            item.put("upstreamCount", entry.getValue()[0]);
            item.put("downstreamCount", entry.getValue()[1]);
            result.add(item);
        }
        result.sort(Comparator.comparing(m -> String.valueOf(m.get("columnId"))));
        return result;
    }

    /**
     * 字段级上下游影响分析：返回字段血缘图、受影响下游表/字段、关联受影响 BI 指标及 DQC 规则。
     */
    public Map<String, Object> analyzeColumnImpact(String columnId, String direction, int maxDepth) {
        String cleanId = columnId == null ? "" : columnId.trim();
        if (cleanId.isEmpty()) {
            throw new IllegalArgumentException("columnId 不能为空");
        }
        String dir = direction == null ? "BOTH" : direction.trim().toUpperCase(Locale.ROOT);
        int limitDepth = Math.min(Math.max(maxDepth, 1), 6);

        Map<String, Object> upGraph = "DOWNSTREAM".equals(dir)
                ? Map.of("nodes", Set.of(cleanId), "edges", List.of())
                : traceImpactInternal(cleanId, "UPSTREAM", limitDepth, "COLUMN");
        Map<String, Object> downGraph = "UPSTREAM".equals(dir)
                ? Map.of("nodes", Set.of(cleanId), "edges", List.of())
                : traceImpactInternal(cleanId, "DOWNSTREAM", limitDepth, "COLUMN");

        @SuppressWarnings("unchecked")
        Set<String> upNodes = new LinkedHashSet<>((Set<String>) upGraph.get("nodes"));
        @SuppressWarnings("unchecked")
        Set<String> downNodes = new LinkedHashSet<>((Set<String>) downGraph.get("nodes"));

        Set<String> allNodes = new LinkedHashSet<>();
        allNodes.addAll(upNodes);
        allNodes.addAll(downNodes);

        Map<String, Map<String, Object>> edgeMap = new LinkedHashMap<>();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> upEdges = (List<Map<String, Object>>) upGraph.get("edges");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> downEdges = (List<Map<String, Object>>) downGraph.get("edges");
        for (Map<String, Object> e : upEdges) {
            edgeMap.put(e.get("upstream_id") + "->" + e.get("downstream_id"), e);
        }
        for (Map<String, Object> e : downEdges) {
            edgeMap.put(e.get("upstream_id") + "->" + e.get("downstream_id"), e);
        }

        // 构建带元信息的节点列表
        List<Map<String, Object>> nodeDetails = new ArrayList<>();
        for (String n : allNodes) {
            String tbl = extractTableFromColumnId(n);
            String col = extractColumnNameFromColumnId(n);
            String relation = n.equals(cleanId) ? "ROOT" : (downNodes.contains(n) ? "DOWNSTREAM" : "UPSTREAM");
            Map<String, Object> nd = new LinkedHashMap<>();
            nd.put("id", n);
            nd.put("tableName", tbl);
            nd.put("columnName", col);
            nd.put("layer", inferLayerFromName(tbl));
            nd.put("relation", relation);
            nodeDetails.add(nd);
        }

        // 受影响下游字段与下游表
        List<String> affectedColumns = new ArrayList<>();
        Set<String> affectedTables = new LinkedHashSet<>();
        String rootTable = extractTableFromColumnId(cleanId);
        String rootColName = extractColumnNameFromColumnId(cleanId);

        for (String dn : downNodes) {
            if (!dn.equals(cleanId)) {
                affectedColumns.add(dn);
                String t = extractTableFromColumnId(dn);
                if (!t.isBlank()) affectedTables.add(t);
            }
        }

        // 用于关联检索指标与 DQC 的表与字段集合（包含根节点本身 + 全部下游影响节点）
        Set<String> impactScopeTables = new LinkedHashSet<>();
        if (!rootTable.isBlank()) impactScopeTables.add(rootTable.toLowerCase(Locale.ROOT));
        for (String t : affectedTables) impactScopeTables.add(t.toLowerCase(Locale.ROOT));

        Set<String> impactScopeColNames = new LinkedHashSet<>();
        if (!rootColName.isBlank()) impactScopeColNames.add(rootColName.toLowerCase(Locale.ROOT));
        for (String ac : affectedColumns) {
            String cn = extractColumnNameFromColumnId(ac).toLowerCase(Locale.ROOT);
            if (!cn.isBlank()) impactScopeColNames.add(cn);
        }

        List<Map<String, Object>> affectedMetrics = findAffectedMetrics(impactScopeTables, impactScopeColNames);
        List<Map<String, Object>> affectedDqcRules = findAffectedDqcRules(impactScopeTables, impactScopeColNames);

        String riskLevel = (!affectedMetrics.isEmpty() || !affectedDqcRules.isEmpty() || affectedTables.size() >= 2)
                ? "HIGH"
                : (!affectedColumns.isEmpty() ? "MEDIUM" : "LOW");

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("rootColumn", cleanId);
        resp.put("rootTable", rootTable);
        resp.put("columnName", rootColName);
        resp.put("direction", dir);
        resp.put("depth", limitDepth);
        resp.put("nodes", allNodes);
        resp.put("nodeDetails", nodeDetails);
        resp.put("edges", new ArrayList<>(edgeMap.values()));
        resp.put("upstreamCount", Math.max(0, upNodes.size() - 1));
        resp.put("downstreamCount", affectedColumns.size());
        resp.put("affectedTables", affectedTables);
        resp.put("affectedColumns", affectedColumns);
        resp.put("affectedMetrics", affectedMetrics);
        resp.put("affectedDqcRules", affectedDqcRules);
        resp.put("riskLevel", riskLevel);
        return resp;
    }

    private List<Map<String, Object>> findAffectedMetrics(Set<String> scopeTables, Set<String> scopeColNames) {
        if (scopeTables.isEmpty() || scopeColNames.isEmpty()) return List.of();
        List<Map<String, Object>> metrics = metaJdbc.queryForList(
                "SELECT m.metric_code, m.metric_name, m.model_code, m.formula_expr, m.status, " +
                "t.schema_name, t.table_name, sm.joins_cfg, sm.pre_aggs_cfg " +
                "FROM dmp_metric_definition m " +
                "JOIN dmp_semantic_model sm ON m.model_code = sm.model_code " +
                "JOIN dmp_table_asset t ON sm.primary_table_id = t.id");
        List<Map<String, Object>> matched = new ArrayList<>();
        for (Map<String, Object> m : metrics) {
            String primaryTbl = (m.get("schema_name") + "." + m.get("table_name")).toLowerCase(Locale.ROOT);
            String joinsCfg = String.valueOf(m.getOrDefault("joins_cfg", "")).toLowerCase(Locale.ROOT);
            String preAggsCfg = String.valueOf(m.getOrDefault("pre_aggs_cfg", "")).toLowerCase(Locale.ROOT);
            boolean tableMatched = scopeTables.contains(primaryTbl);
            if (!tableMatched) {
                for (String st : scopeTables) {
                    if (joinsCfg.contains(st) || preAggsCfg.contains(st)) {
                        tableMatched = true;
                        break;
                    }
                }
            }
            if (!tableMatched) continue;

            String formula = String.valueOf(m.getOrDefault("formula_expr", "")).toLowerCase(Locale.ROOT);
            String metricCode = String.valueOf(m.getOrDefault("metric_code", "")).toLowerCase(Locale.ROOT);
            boolean colMatched = false;
            for (String col : scopeColNames) {
                if (metricCode.equals(col) || Pattern.compile("\\b" + Pattern.quote(col) + "\\b").matcher(formula).find()) {
                    colMatched = true;
                    break;
                }
            }
            if (colMatched) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("metricCode", m.get("metric_code"));
                item.put("metricName", m.get("metric_name"));
                item.put("modelCode", m.get("model_code"));
                item.put("formulaExpr", m.get("formula_expr"));
                item.put("status", m.get("status"));
                matched.add(item);
            }
        }
        return matched;
    }

    private List<Map<String, Object>> findAffectedDqcRules(Set<String> scopeTables, Set<String> scopeColNames) {
        if (scopeTables.isEmpty() || scopeColNames.isEmpty()) return List.of();
        List<Map<String, Object>> rules = metaJdbc.queryForList(
                "SELECT r.rule_code, r.column_name, r.rule_type, r.severity, r.check_expr, t.schema_name, t.table_name " +
                "FROM dmp_dqc_rule r JOIN dmp_table_asset t ON r.table_id = t.id WHERE r.enabled = TRUE");
        List<Map<String, Object>> matched = new ArrayList<>();
        for (Map<String, Object> r : rules) {
            String fullTbl = (r.get("schema_name") + "." + r.get("table_name")).toLowerCase(Locale.ROOT);
            if (!scopeTables.contains(fullTbl)) continue;
            String rCol = r.get("column_name") == null ? "" : String.valueOf(r.get("column_name")).toLowerCase(Locale.ROOT);
            String expr = String.valueOf(r.getOrDefault("check_expr", "")).toLowerCase(Locale.ROOT);
            boolean hit = scopeColNames.contains(rCol);
            if (!hit) {
                for (String col : scopeColNames) {
                    if (Pattern.compile("\\b" + Pattern.quote(col) + "\\b").matcher(expr).find()) {
                        hit = true;
                        break;
                    }
                }
            }
            if (hit) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("ruleCode", r.get("rule_code"));
                item.put("tableName", r.get("schema_name") + "." + r.get("table_name"));
                item.put("columnName", r.get("column_name"));
                item.put("ruleType", r.get("rule_type"));
                item.put("severity", r.get("severity"));
                matched.add(item);
            }
        }
        return matched;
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

    private String extractTableFromColumnId(String colId) {
        int idx = colId.lastIndexOf('.');
        return idx > 0 ? colId.substring(0, idx) : "";
    }

    private String extractColumnNameFromColumnId(String colId) {
        int idx = colId.lastIndexOf('.');
        return idx >= 0 && idx < colId.length() - 1 ? colId.substring(idx + 1) : colId;
    }

    private String inferLayerFromName(String tableName) {
        String lower = tableName == null ? "" : tableName.toLowerCase(Locale.ROOT);
        if (lower.startsWith("ods.")) return "ODS";
        if (lower.startsWith("dwd.")) return "DWD";
        if (lower.startsWith("dim.")) return "DIM";
        if (lower.startsWith("dws.")) return "DWS";
        if (lower.startsWith("ads.")) return "ADS";
        return "OTHER";
    }
}
