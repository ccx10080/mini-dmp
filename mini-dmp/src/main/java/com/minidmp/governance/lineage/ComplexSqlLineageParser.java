package com.minidmp.governance.lineage;

import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.CaseExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.WhenClause;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.util.TablesNamesFinder;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 基于 JSQLParser 5.0 AST 的复杂 SQL 血缘解析器：
 * 支持 WITH 多层 CTE、嵌套子查询/派生表、UNION / UNION ALL、窗口函数 OVER(PARTITION BY/ORDER BY)、
 * CASE WHEN 表达式、多表 JOIN 别名消解、SELECT * / t.* 展开以及字段转换类型标记。
 */
@Component
public class ComplexSqlLineageParser {

    private static final Set<String> AGG_FUNCTIONS = Set.of(
            "SUM", "COUNT", "AVG", "MIN", "MAX", "GROUP_CONCAT", "STRING_AGG", "ARRAY_AGG",
            "STDDEV", "VARIANCE", "MEDIAN", "PERCENTILE_CONT", "PERCENTILE_DISC", "APPROX_COUNT_DISTINCT"
    );

    private static final Pattern MYBATIS_PARAM = Pattern.compile("#\\{[^}]+\\}|\\$\\{[^}]+\\}");
    private static final Pattern NAMED_PARAM = Pattern.compile("(?<!:):([a-zA-Z_][a-zA-Z0-9_]*)");

    /**
     * 表字段元数据查询回调（用于 SELECT * / t.* 展开）。
     */
    @FunctionalInterface
    public interface TableColumnResolver {
        List<String> resolveColumns(String fullTableName);
    }

    /**
     * 单个字段级血缘解析结果。
     */
    public record ColumnLineage(
            String upstreamColumn,
            String downstreamColumn,
            String expression,
            String transformType
    ) {}

    /**
     * SQL 血缘完整解析结果。
     */
    public record ParseResult(
            String targetTable,
            Set<String> upstreamTables,
            Set<String> ctes,
            List<ColumnLineage> columnLineages
    ) {}

    /**
     * 清理模板 SQL 中的参数占位符（:param / #{param} / ${param}），使其可被 JSQLParser 正确解析。
     */
    public String sanitizeParamSql(String sql) {
        if (sql == null) return "";
        String cleaned = MYBATIS_PARAM.matcher(sql).replaceAll("NULL");
        cleaned = NAMED_PARAM.matcher(cleaned).replaceAll("NULL");
        return cleaned;
    }

    /**
     * 仅提取物理上游表集合（自动排除 CTE 虚拟表名）。
     */
    public Set<String> extractUpstreamTables(String sql) {
        if (sql == null || sql.isBlank()) return new LinkedHashSet<>();
        try {
            Statement stmt = CCJSqlParserUtil.parse(sql);
            return extractPhysicalTables(stmt);
        } catch (Exception e) {
            throw new IllegalArgumentException("SQL 血缘解析失败: " + e.getMessage(), e);
        }
    }

    /**
     * 完整解析 SQL 的目标表、上游物理表、CTE 清单以及字段级血缘（含转换类型）。
     */
    public ParseResult parse(String sql, String explicitTargetTable, TableColumnResolver columnResolver) {
        if (sql == null || sql.isBlank()) {
            return new ParseResult(explicitTargetTable, new LinkedHashSet<>(), new LinkedHashSet<>(), List.of());
        }
        try {
            Statement stmt = CCJSqlParserUtil.parse(sql);
            String targetTable = explicitTargetTable;
            Select select = null;
            List<String> insertTargetCols = List.of();

            if (stmt instanceof CreateTable ct) {
                if (targetTable == null || targetTable.isBlank()) {
                    targetTable = cleanIdent(ct.getTable().getFullyQualifiedName());
                }
                select = ct.getSelect();
            } else if (stmt instanceof Insert ins) {
                if (targetTable == null || targetTable.isBlank()) {
                    targetTable = cleanIdent(ins.getTable().getFullyQualifiedName());
                }
                if (ins.getColumns() != null && !ins.getColumns().isEmpty()) {
                    insertTargetCols = ins.getColumns().stream()
                            .map(c -> cleanIdent(c.getColumnName()))
                            .toList();
                }
                select = ins.getSelect();
            } else if (stmt instanceof Select s) {
                select = s;
            }

            Set<String> cteNames = new LinkedHashSet<>();
            Map<String, VirtualTable> cteScope = new LinkedHashMap<>();
            if (select != null && select.getWithItemsList() != null) {
                for (WithItem wi : select.getWithItemsList()) {
                    String cteName = wi.getAlias() != null ? cleanIdent(wi.getAlias().getName()) : "";
                    if (!cteName.isBlank()) {
                        cteNames.add(cteName);
                        Select cteBody = wi.getSelect();
                        if (cteBody != null) {
                            VirtualTable vt = resolveSelect(cteBody, cteScope, columnResolver);
                            cteScope.put(cteName.toLowerCase(Locale.ROOT), vt);
                        }
                    }
                }
            }

            Set<String> physicalTables = extractPhysicalTables(stmt);
            for (String cte : cteNames) {
                physicalTables.removeIf(t -> t.equalsIgnoreCase(cte));
            }
            if (targetTable != null && !targetTable.isBlank()) {
                String finalTarget = targetTable;
                physicalTables.removeIf(t -> t.equalsIgnoreCase(finalTarget));
            }

            List<ColumnLineage> columnLineages = new ArrayList<>();
            if (select != null) {
                VirtualTable topResult = resolveSelect(select, cteScope, columnResolver);
                String tgtPrefix = (targetTable != null && !targetTable.isBlank()) ? targetTable + "." : "";
                int idx = 0;
                for (Map.Entry<String, ResolvedOutputCol> entry : topResult.columns.entrySet()) {
                    String outColName = (idx < insertTargetCols.size() && !insertTargetCols.get(idx).isBlank())
                            ? insertTargetCols.get(idx)
                            : entry.getKey();
                    ResolvedOutputCol resolved = entry.getValue();
                    String downstreamCol = tgtPrefix + outColName;
                    for (SourceOrigin origin : resolved.origins) {
                        columnLineages.add(new ColumnLineage(
                                origin.columnId,
                                downstreamCol,
                                resolved.expression,
                                combineTransformType(resolved.transformType, origin.transformType)
                        ));
                    }
                    idx++;
                }
            }

            return new ParseResult(targetTable, physicalTables, cteNames, dedupeColumnLineages(columnLineages));
        } catch (Exception e) {
            throw new IllegalArgumentException("SQL 血缘解析失败: " + e.getMessage(), e);
        }
    }

    private Set<String> extractPhysicalTables(Statement stmt) {
        TablesNamesFinder<Void> finder = new TablesNamesFinder<>();
        Set<String> raw = new LinkedHashSet<>(finder.getTables(stmt));
        Set<String> cleaned = new LinkedHashSet<>();
        for (String t : raw) {
            String c = cleanIdent(t);
            if (!c.isBlank()) cleaned.add(c);
        }
        return cleaned;
    }

    /**
     * 递归解析 Select（PlainSelect / SetOperationList / ParenthesedSelect），输出每个目标列对应的物理源列集合。
     */
    private VirtualTable resolveSelect(Select select,
                                       Map<String, VirtualTable> outerCteScope,
                                       TableColumnResolver columnResolver) {
        Map<String, VirtualTable> localScope = new LinkedHashMap<>(outerCteScope);
        if (select.getWithItemsList() != null) {
            for (WithItem wi : select.getWithItemsList()) {
                String cteName = wi.getAlias() != null ? cleanIdent(wi.getAlias().getName()) : "";
                if (!cteName.isBlank() && wi.getSelect() != null && !localScope.containsKey(cteName.toLowerCase(Locale.ROOT))) {
                    VirtualTable vt = resolveSelect(wi.getSelect(), localScope, columnResolver);
                    localScope.put(cteName.toLowerCase(Locale.ROOT), vt);
                }
            }
        }

        if (select instanceof ParenthesedSelect ps) {
            return ps.getSelect() != null ? resolveSelect(ps.getSelect(), localScope, columnResolver) : new VirtualTable();
        }
        if (select instanceof SetOperationList sol) {
            return resolveSetOperation(sol, localScope, columnResolver);
        }
        if (select instanceof PlainSelect ps) {
            return resolvePlainSelect(ps, localScope, columnResolver);
        }
        return new VirtualTable();
    }

    private VirtualTable resolveSetOperation(SetOperationList sol,
                                             Map<String, VirtualTable> cteScope,
                                             TableColumnResolver columnResolver) {
        List<Select> branches = sol.getSelects();
        if (branches == null || branches.isEmpty()) {
            return new VirtualTable();
        }
        List<VirtualTable> resolvedBranches = new ArrayList<>();
        for (Select branch : branches) {
            resolvedBranches.add(resolveSelect(branch, cteScope, columnResolver));
        }
        VirtualTable primary = resolvedBranches.get(0);
        List<String> colNames = new ArrayList<>(primary.columns.keySet());
        VirtualTable merged = new VirtualTable();

        for (int i = 0; i < colNames.size(); i++) {
            String colName = colNames.get(i);
            Set<SourceOrigin> mergedOrigins = new LinkedHashSet<>();
            List<String> exprs = new ArrayList<>();
            for (VirtualTable b : resolvedBranches) {
                ResolvedOutputCol bCol = b.getByIndex(i);
                if (bCol != null) {
                    if (bCol.expression != null && !bCol.expression.isBlank()) {
                        exprs.add(bCol.expression);
                    }
                    for (SourceOrigin o : bCol.origins) {
                        mergedOrigins.add(new SourceOrigin(o.columnId, "UNION"));
                    }
                }
            }
            String mergedExpr = exprs.size() <= 1 ? (exprs.isEmpty() ? colName : exprs.get(0)) : String.join(" UNION ", exprs);
            merged.columns.put(colName, new ResolvedOutputCol(colName, mergedExpr, "UNION", mergedOrigins));
        }
        return merged;
    }

    private VirtualTable resolvePlainSelect(PlainSelect ps,
                                            Map<String, VirtualTable> cteScope,
                                            TableColumnResolver columnResolver) {
        // 1. 解析 FROM 与 JOIN 源表（物理表、CTE、或派生子查询）
        Map<String, SourceBinding> aliasBindings = new LinkedHashMap<>();
        List<SourceBinding> orderedSources = new ArrayList<>();
        registerFromItem(ps.getFromItem(), cteScope, columnResolver, aliasBindings, orderedSources);
        if (ps.getJoins() != null) {
            for (Join join : ps.getJoins()) {
                registerFromItem(join.getFromItem(), cteScope, columnResolver, aliasBindings, orderedSources);
            }
        }

        VirtualTable result = new VirtualTable();
        if (ps.getSelectItems() == null) return result;

        for (SelectItem<?> item : ps.getSelectItems()) {
            Expression expr = item.getExpression();

            // 处理 SELECT * 或 alias.*
            if (expr instanceof AllTableColumns atc) {
                String tblAlias = cleanIdent(atc.getTable().getFullyQualifiedName());
                SourceBinding binding = findBinding(tblAlias, aliasBindings);
                if (binding != null) {
                    expandWildcard(binding, result, columnResolver);
                }
                continue;
            }
            if (expr instanceof AllColumns) {
                for (SourceBinding binding : orderedSources) {
                    expandWildcard(binding, result, columnResolver);
                }
                continue;
            }

            String exprStr = expr.toString();
            String outCol = item.getAlias() != null
                    ? cleanIdent(item.getAlias().getName())
                    : deriveColumnName(expr);
            if (outCol == null || outCol.isBlank()) continue;

            // 使用 AST Visitor 提取所有引用列与转换类型
            ColumnRefCollector collector = new ColumnRefCollector();
            expr.accept(collector);
            String transformType = collector.detectTransformType(expr);

            Set<SourceOrigin> origins = new LinkedHashSet<>();
            for (Column colRef : collector.columns) {
                resolveColumnRef(colRef, aliasBindings, orderedSources, transformType, origins);
            }
            result.columns.put(outCol, new ResolvedOutputCol(outCol, exprStr, transformType, origins));
        }
        return result;
    }

    private void registerFromItem(FromItem item,
                                  Map<String, VirtualTable> cteScope,
                                  TableColumnResolver columnResolver,
                                  Map<String, SourceBinding> aliasBindings,
                                  List<SourceBinding> orderedSources) {
        if (item == null) return;
        if (item instanceof Table t) {
            String fullName = cleanIdent(t.getFullyQualifiedName());
            String shortName = cleanIdent(t.getName());
            String alias = t.getAlias() != null ? cleanIdent(t.getAlias().getName()) : "";

            VirtualTable cteTable = cteScope.get(fullName.toLowerCase(Locale.ROOT));
            if (cteTable == null) {
                cteTable = cteScope.get(shortName.toLowerCase(Locale.ROOT));
            }
            SourceBinding binding = new SourceBinding(fullName, alias, cteTable);
            orderedSources.add(binding);
            aliasBindings.put(fullName.toLowerCase(Locale.ROOT), binding);
            if (!shortName.isBlank()) {
                aliasBindings.put(shortName.toLowerCase(Locale.ROOT), binding);
            }
            if (!alias.isBlank()) {
                aliasBindings.put(alias.toLowerCase(Locale.ROOT), binding);
            }
        } else if (item instanceof ParenthesedSelect ps) {
            VirtualTable subTable = ps.getSelect() != null
                    ? resolveSelect(ps.getSelect(), cteScope, columnResolver)
                    : new VirtualTable();
            String alias = ps.getAlias() != null ? cleanIdent(ps.getAlias().getName()) : "__subquery_" + orderedSources.size();
            SourceBinding binding = new SourceBinding(alias, alias, subTable);
            orderedSources.add(binding);
            aliasBindings.put(alias.toLowerCase(Locale.ROOT), binding);
        }
    }

    private void expandWildcard(SourceBinding binding, VirtualTable target, TableColumnResolver columnResolver) {
        if (binding.virtualTable != null) {
            for (Map.Entry<String, ResolvedOutputCol> entry : binding.virtualTable.columns.entrySet()) {
                String col = entry.getKey();
                Set<SourceOrigin> origins = new LinkedHashSet<>();
                for (SourceOrigin o : entry.getValue().origins) {
                    origins.add(new SourceOrigin(o.columnId, combineTransformType("WILDCARD", o.transformType)));
                }
                target.columns.put(col, new ResolvedOutputCol(col, binding.displayRef() + "." + col, "WILDCARD", origins));
            }
        } else if (columnResolver != null) {
            List<String> cols = columnResolver.resolveColumns(binding.tableName);
            if (cols != null) {
                for (String col : cols) {
                    if (col == null || col.isBlank()) continue;
                    String physicalCol = binding.tableName + "." + col;
                    target.columns.put(col, new ResolvedOutputCol(
                            col,
                            binding.tableName + ".*",
                            "WILDCARD",
                            new LinkedHashSet<>(List.of(new SourceOrigin(physicalCol, "WILDCARD")))
                    ));
                }
            }
        }
    }

    private void resolveColumnRef(Column colRef,
                                  Map<String, SourceBinding> aliasBindings,
                                  List<SourceBinding> orderedSources,
                                  String transformType,
                                  Set<SourceOrigin> outOrigins) {
        String colName = cleanIdent(colRef.getColumnName());
        if (colName.isBlank()) return;

        String tablePrefix = colRef.getTable() != null ? cleanIdent(colRef.getTable().getFullyQualifiedName()) : "";
        SourceBinding binding = null;
        if (!tablePrefix.isBlank()) {
            binding = findBinding(tablePrefix, aliasBindings);
        } else {
            // 无表前缀时：先从虚拟表(CTE/子查询)中按列名精确查找，再退化到唯一源表
            for (SourceBinding sb : orderedSources) {
                if (sb.virtualTable != null && sb.virtualTable.getIgnoreCase(colName) != null) {
                    binding = sb;
                    break;
                }
            }
            if (binding == null && orderedSources.size() == 1) {
                binding = orderedSources.get(0);
            }
        }

        if (binding != null) {
            if (binding.virtualTable != null) {
                ResolvedOutputCol upstreamResolved = binding.virtualTable.getIgnoreCase(colName);
                if (upstreamResolved != null && !upstreamResolved.origins.isEmpty()) {
                    for (SourceOrigin o : upstreamResolved.origins) {
                        outOrigins.add(new SourceOrigin(o.columnId, combineTransformType(transformType, o.transformType)));
                    }
                    return;
                }
            } else {
                outOrigins.add(new SourceOrigin(binding.tableName + "." + colName, transformType));
                return;
            }
        } else if (!tablePrefix.isBlank()) {
            outOrigins.add(new SourceOrigin(tablePrefix + "." + colName, transformType));
        }
    }

    private SourceBinding findBinding(String aliasOrTable, Map<String, SourceBinding> aliasBindings) {
        if (aliasOrTable == null || aliasOrTable.isBlank()) return null;
        return aliasBindings.get(aliasOrTable.toLowerCase(Locale.ROOT));
    }

    private String deriveColumnName(Expression expr) {
        if (expr instanceof Column c) {
            return cleanIdent(c.getColumnName());
        }
        String raw = expr.toString().trim();
        if (raw.contains(".") && !raw.contains("(") && !raw.contains(" ")) {
            return cleanIdent(raw.substring(raw.lastIndexOf('.') + 1));
        }
        return raw.matches("^[a-zA-Z_][a-zA-Z0-9_]*$") ? raw : null;
    }

    private String combineTransformType(String outer, String inner) {
        if (outer == null || outer.isBlank()) return inner == null ? "DIRECT" : inner;
        if (inner == null || inner.isBlank() || "DIRECT".equals(inner)) return outer;
        if ("DIRECT".equals(outer) || "WILDCARD".equals(outer)) return inner;
        if ("WINDOW".equals(outer) || "WINDOW".equals(inner)) return "WINDOW";
        if ("UNION".equals(outer) || "UNION".equals(inner)) return "UNION";
        if ("AGGREGATION".equals(outer) || "AGGREGATION".equals(inner)) return "AGGREGATION";
        return outer;
    }

    private List<ColumnLineage> dedupeColumnLineages(List<ColumnLineage> list) {
        Map<String, ColumnLineage> map = new LinkedHashMap<>();
        for (ColumnLineage cl : list) {
            String key = cl.upstreamColumn() + "->" + cl.downstreamColumn();
            map.putIfAbsent(key, cl);
        }
        return new ArrayList<>(map.values());
    }

    private String cleanIdent(String raw) {
        if (raw == null) return "";
        return raw.replace("`", "").replace("\"", "").replace("[", "").replace("]", "").trim();
    }

    /**
     * AST 表达式遍历器：收集所有引用列并识别窗口函数、聚合函数、CASE/算术表达式或直接透传。
     */
    private static class ColumnRefCollector extends ExpressionVisitorAdapter<Void> {
        final List<Column> columns = new ArrayList<>();
        boolean hasWindow = false;
        boolean hasAggregation = false;
        boolean hasComplexExpr = false;

        @Override
        public <S> Void visit(Column column, S context) {
            columns.add(column);
            return null;
        }

        @Override
        public <S> Void visit(AnalyticExpression expr, S context) {
            hasWindow = true;
            if (expr.getExpression() != null) {
                expr.getExpression().accept(this, context);
            }
            if (expr.getDefaultValue() != null) {
                expr.getDefaultValue().accept(this, context);
            }
            if (expr.getOffset() != null) {
                expr.getOffset().accept(this, context);
            }
            if (expr.getPartitionExpressionList() != null) {
                for (Expression pe : expr.getPartitionExpressionList()) {
                    if (pe != null) pe.accept(this, context);
                }
            }
            if (expr.getOrderByElements() != null) {
                for (OrderByElement obe : expr.getOrderByElements()) {
                    if (obe != null && obe.getExpression() != null) {
                        obe.getExpression().accept(this, context);
                    }
                }
            }
            return null;
        }

        @Override
        public <S> Void visit(Function function, S context) {
            String name = function.getName() == null ? "" : function.getName().toUpperCase(Locale.ROOT);
            if (AGG_FUNCTIONS.contains(name)) {
                hasAggregation = true;
            } else {
                hasComplexExpr = true;
            }
            return super.visit(function, context);
        }

        @Override
        public <S> Void visit(CaseExpression expr, S context) {
            hasComplexExpr = true;
            if (expr.getSwitchExpression() != null) {
                expr.getSwitchExpression().accept(this, context);
            }
            if (expr.getWhenClauses() != null) {
                for (WhenClause wc : expr.getWhenClauses()) {
                    if (wc.getWhenExpression() != null) wc.getWhenExpression().accept(this, context);
                    if (wc.getThenExpression() != null) wc.getThenExpression().accept(this, context);
                }
            }
            if (expr.getElseExpression() != null) {
                expr.getElseExpression().accept(this, context);
            }
            return null;
        }

        @Override
        protected <S> Void visitBinaryExpression(BinaryExpression expr, S context) {
            hasComplexExpr = true;
            return super.visitBinaryExpression(expr, context);
        }

        @Override
        public <S> Void visit(CastExpression expr, S context) {
            hasComplexExpr = true;
            return super.visit(expr, context);
        }

        String detectTransformType(Expression root) {
            if (hasWindow) return "WINDOW";
            if (hasAggregation) return "AGGREGATION";
            if (hasComplexExpr || !(root instanceof Column)) return "EXPRESSION";
            return "DIRECT";
        }
    }

    private record SourceOrigin(String columnId, String transformType) {}

    private record ResolvedOutputCol(
            String columnName,
            String expression,
            String transformType,
            Set<SourceOrigin> origins
    ) {}

    private static class VirtualTable {
        final Map<String, ResolvedOutputCol> columns = new LinkedHashMap<>();

        ResolvedOutputCol getIgnoreCase(String colName) {
            if (colName == null) return null;
            ResolvedOutputCol exact = columns.get(colName);
            if (exact != null) return exact;
            for (Map.Entry<String, ResolvedOutputCol> e : columns.entrySet()) {
                if (e.getKey().equalsIgnoreCase(colName)) return e.getValue();
            }
            return null;
        }

        ResolvedOutputCol getByIndex(int idx) {
            if (idx < 0 || idx >= columns.size()) return null;
            int i = 0;
            for (ResolvedOutputCol v : columns.values()) {
                if (i == idx) return v;
                i++;
            }
            return null;
        }
    }

    private record SourceBinding(String tableName, String alias, VirtualTable virtualTable) {
        String displayRef() {
            return (alias != null && !alias.isBlank()) ? alias : tableName;
        }
    }
}
