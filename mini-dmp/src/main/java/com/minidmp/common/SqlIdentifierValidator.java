package com.minidmp.common;

import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.WithItem;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 统一 SQL 标识符白名单校验、只读 AST 门禁与敏感凭据脱敏工具类。
 */
public final class SqlIdentifierValidator {

    private static final Pattern SAFE_IDENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final Pattern SAFE_TABLE = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?$");
    private static final Pattern SHOW_OR_DESC_ONLY = Pattern.compile("(?is)^(SHOW|DESC|DESCRIBE)\\s+[A-Za-z0-9_.*\\s\"`]+$");
    private static final Pattern FORBIDDEN_WRITE_KW = Pattern.compile(
            "(?i)\\b(INSERT|UPDATE|DELETE|MERGE|DROP|ALTER|CREATE|TRUNCATE|GRANT|REVOKE|COPY|ATTACH|DETACH|CALL|EXEC|EXECUTE)\\b");
    private static final Pattern CREDENTIAL_KV = Pattern.compile(
            "(?i)(password|passwd|pwd|secret|token|api_key|apikey)\\s*([=:])\\s*([^&\\s'\",;\\])}]+)");

    private SqlIdentifierValidator() {
    }

    public static String requireSafeIdentifier(String ident, String fieldName) {
        if (ident == null || ident.isBlank() || !SAFE_IDENT.matcher(ident.trim()).matches()) {
            throw new IllegalArgumentException("非法的 " + fieldName + " 标识符: " + ident);
        }
        return ident.trim();
    }

    public static String requireSafeTableName(String table, String fieldName) {
        if (table == null || table.isBlank() || !SAFE_TABLE.matcher(table.trim()).matches()) {
            throw new IllegalArgumentException("非法的 " + fieldName + " 表名标识符: " + table);
        }
        return table.trim();
    }

    /**
     * 基于 JSQLParser 校验调试 SQL 严格为单条只读查询（SELECT / WITH / SHOW / DESC），
     * 拦截多语句拼接、写操作 CTE（如 PostgreSQL WITH ... DELETE）及注释绕过。
     */
    public static void validateReadOnlySql(String rawSql) {
        if (rawSql == null || rawSql.isBlank()) {
            throw new IllegalArgumentException("查询 SQL 不能为空");
        }
        String trimmed = rawSql.trim().replaceAll(";+$", "").trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("查询 SQL 不能为空");
        }
        // 去除前置块注释/行注释后再判断
        String uncommented = stripLeadingComments(trimmed);
        String upper = uncommented.toUpperCase();

        if (upper.startsWith("SHOW") || upper.startsWith("DESC")) {
            if (uncommented.contains(";") || !SHOW_OR_DESC_ONLY.matcher(uncommented).matches()
                    || FORBIDDEN_WRITE_KW.matcher(uncommented).find()) {
                throw new IllegalArgumentException("非法的 SHOW / DESC 只读查询语句");
            }
            return;
        }

        if (!upper.startsWith("SELECT") && !upper.startsWith("WITH")) {
            throw new IllegalArgumentException("仅允许执行只读 SELECT / WITH / SHOW / DESC 调试查询");
        }

        try {
            Statements stmts = CCJSqlParserUtil.parseStatements(trimmed);
            List<Statement> list = stmts.getStatements();
            if (list == null || list.size() != 1) {
                throw new IllegalArgumentException("只读调试接口禁止执行多条 SQL 语句");
            }
            Statement stmt = list.get(0);
            if (!(stmt instanceof Select select)) {
                throw new IllegalArgumentException("仅允许执行只读 SELECT / WITH 查询，已拦截写操作语句");
            }
            if (select.getWithItemsList() != null) {
                for (WithItem wi : select.getWithItemsList()) {
                    if (wi != null && wi.getSelect() == null) {
                        throw new IllegalArgumentException("CTE 中禁止包含非只读子句");
                    }
                    String wiSql = wi == null ? "" : wi.toString();
                    if (FORBIDDEN_WRITE_KW.matcher(wiSql).find()) {
                        throw new IllegalArgumentException("CTE 中禁止包含写操作关键字");
                    }
                }
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception parseEx) {
            // 某些方言 SELECT（如 DuckDB 特有语法）若无法被 JSQLParser 解析，降级做严格单语句 + 写关键字阻断
            if (uncommented.contains(";") || FORBIDDEN_WRITE_KW.matcher(uncommented).find()) {
                throw new IllegalArgumentException("只读查询包含禁止的写操作或非法多语句语法");
            }
        }
    }

    /**
     * 对异常信息或日志中的敏感凭据（password=... / secret=... / token=...）进行脱敏替换。
     */
    public static String redactCredentials(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return CREDENTIAL_KV.matcher(text).replaceAll("$1$2******");
    }

    private static String stripLeadingComments(String sql) {
        String s = sql.trim();
        boolean changed = true;
        while (changed) {
            changed = false;
            if (s.startsWith("--")) {
                int nl = s.indexOf('\n');
                s = nl >= 0 ? s.substring(nl + 1).trim() : "";
                changed = true;
            } else if (s.startsWith("/*")) {
                int end = s.indexOf("*/");
                if (end < 0) {
                    throw new IllegalArgumentException("SQL 包含未闭合的块注释");
                }
                s = s.substring(end + 2).trim();
                changed = true;
            }
        }
        return s;
    }
}
