package com.minidmp.report.plugin.dataset;

import com.minidmp.datasource.DatasourceService;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.DatasetDef;
import com.minidmp.report.spi.DatasetProvider;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.Select;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 受控参数化 SQL 数据集插件：
 * 1) 强制校验单条只读 SELECT（通过 JSQLParser AST 拦截 DDL/DML 与多语句注入）；
 * 2) 安全转义绑定 :paramName 命名参数，杜绝 SQL 注入；
 * 3) 自动施加 maxRows 熔断防止 OOM。
 */
@Component
public class SqlDatasetProvider implements DatasetProvider {

    private static final Pattern NAMED_PARAM_PATTERN = Pattern.compile("(?<!:):([a-zA-Z_][a-zA-Z0-9_]*)");

    private final DatasourceService datasourceService;

    public SqlDatasetProvider(DatasourceService datasourceService) {
        this.datasourceService = datasourceService;
    }

    @Override
    public String type() {
        return "SQL";
    }

    @Override
    public DatasetResult fetch(DatasetDef def, ReportExecContext ctx) {
        if (def.getSql() == null || def.getSql().isBlank()) {
            throw new IllegalArgumentException("SQL 数据集 [" + def.getId() + "] 缺少 sql 定义");
        }
        String dsCode = (def.getDsCode() == null || def.getDsCode().isBlank()) ? "ds_local_duckdb" : def.getDsCode().trim();
        long start = System.currentTimeMillis();

        String boundSql = bindNamedParameters(def.getSql().trim(), ctx.getResolvedParams());
        assertReadOnlySelect(boundSql);

        int limit = def.getMaxRows() > 0 ? Math.min(def.getMaxRows(), ctx.getDefaultMaxRows()) : ctx.getDefaultMaxRows();
        List<Map<String, Object>> rawRows = datasourceService.queryByCode(dsCode, boundSql);

        boolean truncated = rawRows.size() > limit;
        List<Map<String, Object>> finalRows = truncated ? new ArrayList<>(rawRows.subList(0, limit)) : rawRows;
        List<String> columns = finalRows.isEmpty() ? List.of() : new ArrayList<>(finalRows.get(0).keySet());

        return new DatasetResult(columns, finalRows, truncated, System.currentTimeMillis() - start, boundSql);
    }

    /**
     * 安全替换命名参数 :paramName，支持字符串/数值/集合以及空值降级为 NULL。
     */
    String bindNamedParameters(String sql, Map<String, Object> params) {
        Matcher m = NAMED_PARAM_PATTERN.matcher(sql);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String paramName = m.group(1);
            Object val = params != null ? params.get(paramName) : null;
            String literal = toSafeSqlLiteral(val);
            m.appendReplacement(sb, Matcher.quoteReplacement(literal));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private String toSafeSqlLiteral(Object val) {
        if (val == null) return "NULL";
        if (val instanceof Number n) {
            return String.valueOf(n);
        }
        if (val instanceof Boolean b) {
            return b ? "TRUE" : "FALSE";
        }
        if (val instanceof Collection<?> col) {
            List<String> items = col.stream()
                    .filter(v -> v != null && !String.valueOf(v).isBlank())
                    .map(v -> "'" + escapeSqlString(String.valueOf(v)) + "'")
                    .collect(Collectors.toList());
            return items.isEmpty() ? "NULL" : String.join(", ", items);
        }
        String s = String.valueOf(val).trim();
        if (s.isEmpty()) return "NULL";
        return "'" + escapeSqlString(s) + "'";
    }

    private String escapeSqlString(String s) {
        return s.replace("'", "''").replace("\0", "");
    }

    void assertReadOnlySelect(String sql) {
        String cleaned = sql.trim();
        if (cleaned.endsWith(";")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }
        if (cleaned.contains(";")) {
            throw new IllegalArgumentException("SQL 数据集禁止包含多条语句（检测到分号）");
        }
        try {
            Statement stmt = CCJSqlParserUtil.parse(cleaned);
            if (!(stmt instanceof Select)) {
                throw new IllegalArgumentException("SQL 数据集仅允许只读 SELECT 查询，已拦截: " + stmt.getClass().getSimpleName());
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("SQL 语法校验失败或包含不允许的语句: " + e.getMessage());
        }
    }
}
