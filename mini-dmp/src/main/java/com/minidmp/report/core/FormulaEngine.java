package com.minidmp.report.core;

import com.minidmp.report.core.model.ReportCoreModels.EvaluatedCell;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.plugin.function.FunctionRegistry;
import com.minidmp.report.spi.ReportFunction;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * M2 核心公式引擎：
 * 1. 手写词法分析器 + 递归下降 AST 解析器（支持四则、比较、括号、SPI 函数、区间 B4:E4、层次坐标 C4[A4:-1]）
 * 2. 基于扩展后实例网格构建依赖图并执行 Kahn 拓扑排序
 * 3. 自动检测循环依赖并标记 #CYCLE!，彻底告别固定轮次迭代
 */
@Component
public class FormulaEngine {

    private final FunctionRegistry functionRegistry;

    public FormulaEngine(FunctionRegistry functionRegistry) {
        this.functionRegistry = functionRegistry;
    }

    /**
     * 公式实例节点上下文，由 ReportGridEvaluator 在网格展开后注入。
     */
    public record FormulaCellTask(
            int outRow,
            int outCol,
            int tplRow,
            int tplCol,
            String rawExpr,
            List<Integer> scopeRows // 若属于分组小计行，记录其对应的父格分组行范围；null 表示全表作用域
    ) {}

    /**
     * 展开网格的坐标索引视图，用于将模板坐标/区间/层次坐标解析为实例坐标列表。
     */
    public interface GridRefResolver {
        List<int[]> resolveCell(String colLetters, int row1Based, FormulaCellTask current);
        List<int[]> resolveRange(String c1, int r1, String c2, int r2, FormulaCellTask current);
        List<int[]> resolveHierarchyOffset(String targetCol, int targetRow1Based,
                                           String anchorCol, Integer anchorRow1Based,
                                           int offset, FormulaCellTask current);
        default List<Double> resolveCrossSheet(String sheetName, String colLetters, int row1Based) {
            return List.of();
        }
    }

    /**
     * 对网格中所有公式单元格执行 AST 解析 -> 依赖图构建 -> Kahn 拓扑排序 -> 按序求值。
     */
    public void evaluateAll(List<FormulaCellTask> tasks,
                            List<List<EvaluatedCell>> grid,
                            GridRefResolver resolver,
                            ReportExecContext ctx) {
        if (tasks == null || tasks.isEmpty()) return;

        Map<String, FormulaCellTask> taskByKey = new LinkedHashMap<>();
        Map<String, AstNode> astByKey = new LinkedHashMap<>();
        for (FormulaCellTask t : tasks) {
            String key = cellKey(t.outRow(), t.outCol());
            taskByKey.put(key, t);
            String body = t.rawExpr() == null ? "" : t.rawExpr().trim();
            if (body.startsWith("=")) body = body.substring(1).trim();
            try {
                astByKey.put(key, new Parser(tokenize(body)).parse());
            } catch (Exception e) {
                EvaluatedCell cell = grid.get(t.outRow()).get(t.outCol());
                cell.setRawNum(null);
                cell.setText("#ERR!");
            }
        }

        // 构建依赖图：dep -> dependents
        Map<String, Set<String>> dependents = new LinkedHashMap<>();
        Map<String, Integer> inDegree = new LinkedHashMap<>();
        for (String key : astByKey.keySet()) {
            dependents.put(key, new LinkedHashSet<>());
            inDegree.put(key, 0);
        }

        for (Map.Entry<String, AstNode> entry : astByKey.entrySet()) {
            String key = entry.getKey();
            FormulaCellTask task = taskByKey.get(key);
            Set<String> deps = new LinkedHashSet<>();
            collectFormulaDeps(entry.getValue(), task, resolver, taskByKey, deps);
            for (String dep : deps) {
                if (dependents.containsKey(dep)) {
                    if (dependents.get(dep).add(key)) {
                        inDegree.put(key, inDegree.get(key) + 1);
                    }
                }
            }
        }

        // Kahn 拓扑排序
        Deque<String> queue = new ArrayDeque<>();
        for (Map.Entry<String, Integer> e : inDegree.entrySet()) {
            if (e.getValue() == 0) {
                queue.addLast(e.getKey());
            }
        }

        Set<String> evaluated = new LinkedHashSet<>();
        while (!queue.isEmpty()) {
            String key = queue.pollFirst();
            evaluated.add(key);
            FormulaCellTask task = taskByKey.get(key);
            AstNode ast = astByKey.get(key);
            EvaluatedCell outCell = grid.get(task.outRow()).get(task.outCol());

            try {
                Object val = evalNode(ast, task, grid, resolver, ctx);
                Double num = FunctionRegistry.tryToDouble(val);
                if (num != null && Double.isFinite(num)) {
                    outCell.setRawNum(num);
                    outCell.setText(ReportGridEvaluator.formatNumber(num, outCell.getStyle().getFormat()));
                } else if (val instanceof String s) {
                    outCell.setRawNum(null);
                    outCell.setText(s);
                } else {
                    outCell.setRawNum(0.0);
                    outCell.setText(ReportGridEvaluator.formatNumber(0.0, outCell.getStyle().getFormat()));
                }
            } catch (ArithmeticException divZero) {
                outCell.setRawNum(null);
                outCell.setText("#DIV/0!");
            } catch (Exception ex) {
                outCell.setRawNum(null);
                outCell.setText("#ERR!");
            }

            for (String next : dependents.getOrDefault(key, Set.of())) {
                int deg = inDegree.get(next) - 1;
                inDegree.put(next, deg);
                if (deg == 0) {
                    queue.addLast(next);
                }
            }
        }

        // 任何未在拓扑排序中出队的公式节点均存在循环依赖（或依赖循环节点）
        for (String key : astByKey.keySet()) {
            if (!evaluated.contains(key)) {
                FormulaCellTask task = taskByKey.get(key);
                EvaluatedCell outCell = grid.get(task.outRow()).get(task.outCol());
                outCell.setRawNum(null);
                outCell.setText("#CYCLE!");
            }
        }
    }

    private void collectFormulaDeps(AstNode node, FormulaCellTask task, GridRefResolver resolver,
                                    Map<String, FormulaCellTask> taskByKey, Set<String> outDeps) {
        if (node == null) return;
        if (node instanceof CellRefNode ref) {
            for (int[] rc : resolver.resolveCell(ref.col, ref.row, task)) {
                String k = cellKey(rc[0], rc[1]);
                if (taskByKey.containsKey(k)) outDeps.add(k);
            }
        } else if (node instanceof RangeRefNode rng) {
            for (int[] rc : resolver.resolveRange(rng.c1, rng.r1, rng.c2, rng.r2, task)) {
                String k = cellKey(rc[0], rc[1]);
                if (taskByKey.containsKey(k)) outDeps.add(k);
            }
        } else if (node instanceof HierarchyRefNode hr) {
            for (int[] rc : resolver.resolveHierarchyOffset(hr.col, hr.row, hr.anchorCol, hr.anchorRow, hr.offset, task)) {
                String k = cellKey(rc[0], rc[1]);
                if (taskByKey.containsKey(k)) outDeps.add(k);
            }
        } else if (node instanceof UnaryNode u) {
            collectFormulaDeps(u.expr, task, resolver, taskByKey, outDeps);
        } else if (node instanceof BinaryNode b) {
            collectFormulaDeps(b.left, task, resolver, taskByKey, outDeps);
            collectFormulaDeps(b.right, task, resolver, taskByKey, outDeps);
        } else if (node instanceof FuncCallNode fn) {
            for (AstNode arg : fn.args) {
                collectFormulaDeps(arg, task, resolver, taskByKey, outDeps);
            }
        }
    }

    private Object evalNode(AstNode node, FormulaCellTask task, List<List<EvaluatedCell>> grid,
                            GridRefResolver resolver, ReportExecContext ctx) {
        if (node instanceof NumberNode n) return n.value;
        if (node instanceof StringNode s) return s.value;

        if (node instanceof CellRefNode ref) {
            List<Double> nums = readNums(resolver.resolveCell(ref.col, ref.row, task), grid);
            return nums.stream().mapToDouble(Double::doubleValue).sum();
        }
        if (node instanceof RangeRefNode rng) {
            List<Double> nums = readNums(resolver.resolveRange(rng.c1, rng.r1, rng.c2, rng.r2, task), grid);
            return nums.stream().mapToDouble(Double::doubleValue).sum();
        }
        if (node instanceof HierarchyRefNode hr) {
            List<Double> nums = readNums(
                    resolver.resolveHierarchyOffset(hr.col, hr.row, hr.anchorCol, hr.anchorRow, hr.offset, task), grid);
            return nums.isEmpty() ? 0.0 : nums.stream().mapToDouble(Double::doubleValue).sum();
        }
        if (node instanceof CrossSheetRefNode cs) {
            List<Double> nums = resolver.resolveCrossSheet(cs.sheetName, cs.col, cs.row);
            return nums.isEmpty() ? 0.0 : nums.stream().mapToDouble(Double::doubleValue).sum();
        }
        if (node instanceof UnaryNode u) {
            double v = toDoubleOrZero(evalNode(u.expr, task, grid, resolver, ctx));
            return "-".equals(u.op) ? -v : v;
        }
        if (node instanceof BinaryNode b) {
            double l = toDoubleOrZero(evalNode(b.left, task, grid, resolver, ctx));
            double r = toDoubleOrZero(evalNode(b.right, task, grid, resolver, ctx));
            return switch (b.op) {
                case "+" -> l + r;
                case "-" -> l - r;
                case "*" -> l * r;
                case "/" -> Math.abs(r) < 1e-12 ? 0.0 : l / r;
                case ">" -> l > r ? 1.0 : 0.0;
                case ">=" -> l >= r ? 1.0 : 0.0;
                case "<" -> l < r ? 1.0 : 0.0;
                case "<=" -> l <= r ? 1.0 : 0.0;
                case "==" -> Math.abs(l - r) < 1e-9 ? 1.0 : 0.0;
                case "!=" -> Math.abs(l - r) >= 1e-9 ? 1.0 : 0.0;
                default -> 0.0;
            };
        }
        if (node instanceof FuncCallNode fnNode) {
            ReportFunction fn = functionRegistry.get(fnNode.name);
            if (fn == null) {
                throw new IllegalArgumentException("未知函数: " + fnNode.name);
            }
            List<Object> evalArgs = new ArrayList<>(fnNode.args.size());
            for (AstNode arg : fnNode.args) {
                if (arg instanceof CellRefNode ref) {
                    evalArgs.add(readNums(resolver.resolveCell(ref.col, ref.row, task), grid));
                } else if (arg instanceof RangeRefNode rng) {
                    evalArgs.add(readNums(resolver.resolveRange(rng.c1, rng.r1, rng.c2, rng.r2, task), grid));
                } else if (arg instanceof HierarchyRefNode hr) {
                    evalArgs.add(readNums(
                            resolver.resolveHierarchyOffset(hr.col, hr.row, hr.anchorCol, hr.anchorRow, hr.offset, task), grid));
                } else if (arg instanceof CrossSheetRefNode cs) {
                    evalArgs.add(resolver.resolveCrossSheet(cs.sheetName, cs.col, cs.row));
                } else {
                    evalArgs.add(evalNode(arg, task, grid, resolver, ctx));
                }
            }
            return fn.eval(evalArgs, ctx);
        }
        return 0.0;
    }

    private List<Double> readNums(List<int[]> coords, List<List<EvaluatedCell>> grid) {
        List<Double> out = new ArrayList<>();
        for (int[] rc : coords) {
            int r = rc[0], c = rc[1];
            if (r >= 0 && r < grid.size() && c >= 0 && c < grid.get(r).size()) {
                Double v = grid.get(r).get(c).getRawNum();
                if (v != null && Double.isFinite(v)) {
                    out.add(v);
                }
            }
        }
        return out;
    }

    private double toDoubleOrZero(Object o) {
        Double d = FunctionRegistry.tryToDouble(o);
        return (d != null && Double.isFinite(d)) ? d : 0.0;
    }

    private static String cellKey(int r, int c) {
        return r + "," + c;
    }

    // ==================== Lexer ====================

    private enum TokType {
        NUMBER, STRING, IDENT, CELL,
        PLUS, MINUS, STAR, SLASH,
        LPAREN, RPAREN, LBRACKET, RBRACKET,
        COMMA, COLON, SEMICOLON, BANG,
        GT, GTE, LT, LTE, EQ, NEQ,
        EOF
    }

    private record Token(TokType type, String text) {}

    private List<Token> tokenize(String s) {
        List<Token> tokens = new ArrayList<>();
        int i = 0, n = s.length();
        while (i < n) {
            char ch = s.charAt(i);
            if (Character.isWhitespace(ch)) { i++; continue; }

            if (ch == '"' || ch == '\'') {
                char quote = ch;
                i++;
                StringBuilder sb = new StringBuilder();
                while (i < n && s.charAt(i) != quote) {
                    sb.append(s.charAt(i++));
                }
                if (i < n) i++;
                tokens.add(new Token(TokType.STRING, sb.toString()));
                continue;
            }

            if ((ch >= '0' && ch <= '9') || (ch == '.' && i + 1 < n && Character.isDigit(s.charAt(i + 1)))) {
                int start = i;
                while (i < n && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
                tokens.add(new Token(TokType.NUMBER, s.substring(start, i)));
                continue;
            }

            if (ch == '$' || Character.isLetter(ch) || ch == '_') {
                int start = i;
                while (i < n && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_' || s.charAt(i) == '$')) {
                    i++;
                }
                String word = s.substring(start, i);
                if (isCellRef(word)) {
                    tokens.add(new Token(TokType.CELL, word.toUpperCase()));
                } else {
                    tokens.add(new Token(TokType.IDENT, word.toUpperCase()));
                }
                continue;
            }

            if (ch == '>' && i + 1 < n && s.charAt(i + 1) == '=') { tokens.add(new Token(TokType.GTE, ">=")); i += 2; continue; }
            if (ch == '<' && i + 1 < n && s.charAt(i + 1) == '=') { tokens.add(new Token(TokType.LTE, "<=")); i += 2; continue; }
            if (ch == '=' && i + 1 < n && s.charAt(i + 1) == '=') { tokens.add(new Token(TokType.EQ, "==")); i += 2; continue; }
            if (ch == '!' && i + 1 < n && s.charAt(i + 1) == '=') { tokens.add(new Token(TokType.NEQ, "!=")); i += 2; continue; }

            switch (ch) {
                case '+' -> tokens.add(new Token(TokType.PLUS, "+"));
                case '-' -> tokens.add(new Token(TokType.MINUS, "-"));
                case '*' -> tokens.add(new Token(TokType.STAR, "*"));
                case '/' -> tokens.add(new Token(TokType.SLASH, "/"));
                case '(' -> tokens.add(new Token(TokType.LPAREN, "("));
                case ')' -> tokens.add(new Token(TokType.RPAREN, ")"));
                case '[' -> tokens.add(new Token(TokType.LBRACKET, "["));
                case ']' -> tokens.add(new Token(TokType.RBRACKET, "]"));
                case ',' -> tokens.add(new Token(TokType.COMMA, ","));
                case ':' -> tokens.add(new Token(TokType.COLON, ":"));
                case ';' -> tokens.add(new Token(TokType.SEMICOLON, ";"));
                case '!' -> tokens.add(new Token(TokType.BANG, "!"));
                case '>' -> tokens.add(new Token(TokType.GT, ">"));
                case '<' -> tokens.add(new Token(TokType.LT, "<"));
                case '=' -> tokens.add(new Token(TokType.EQ, "=="));
                default -> throw new IllegalArgumentException("非法公式字符: " + ch);
            }
            i++;
        }
        tokens.add(new Token(TokType.EOF, ""));
        return tokens;
    }

    private static boolean isCellRef(String word) {
        String clean = word.replace("$", "");
        int i = 0, n = clean.length();
        while (i < n && Character.isLetter(clean.charAt(i))) i++;
        if (i == 0 || i == n) return false;
        while (i < n && Character.isDigit(clean.charAt(i))) i++;
        return i == n;
    }

    private static String[] splitCellRef(String word) {
        String clean = word.replace("$", "").toUpperCase();
        int i = 0;
        while (i < clean.length() && Character.isLetter(clean.charAt(i))) i++;
        return new String[]{clean.substring(0, i), clean.substring(i)};
    }

    // ==================== AST Nodes ====================

    private sealed interface AstNode permits NumberNode, StringNode, CellRefNode, RangeRefNode, HierarchyRefNode, CrossSheetRefNode, UnaryNode, BinaryNode, FuncCallNode {}
    private record NumberNode(double value) implements AstNode {}
    private record StringNode(String value) implements AstNode {}
    private record CellRefNode(String col, int row) implements AstNode {}
    private record RangeRefNode(String c1, int r1, String c2, int r2) implements AstNode {}
    private record HierarchyRefNode(String col, int row, String anchorCol, Integer anchorRow, int offset) implements AstNode {}
    private record CrossSheetRefNode(String sheetName, String col, int row) implements AstNode {}
    private record UnaryNode(String op, AstNode expr) implements AstNode {}
    private record BinaryNode(String op, AstNode left, AstNode right) implements AstNode {}
    private record FuncCallNode(String name, List<AstNode> args) implements AstNode {}

    // ==================== Recursive Descent Parser ====================

    private static final class Parser {
        private final List<Token> tokens;
        private int pos = 0;

        Parser(List<Token> tokens) { this.tokens = tokens; }

        Token peek() { return tokens.get(pos); }
        Token next() { return tokens.get(pos++); }
        boolean match(TokType t) {
            if (peek().type() == t) { pos++; return true; }
            return false;
        }

        AstNode parse() {
            AstNode node = parseComparison();
            return node;
        }

        AstNode parseComparison() {
            AstNode left = parseAdditive();
            while (peek().type() == TokType.GT || peek().type() == TokType.GTE
                    || peek().type() == TokType.LT || peek().type() == TokType.LTE
                    || peek().type() == TokType.EQ || peek().type() == TokType.NEQ) {
                String op = next().text();
                AstNode right = parseAdditive();
                left = new BinaryNode(op, left, right);
            }
            return left;
        }

        AstNode parseAdditive() {
            AstNode left = parseMultiplicative();
            while (peek().type() == TokType.PLUS || peek().type() == TokType.MINUS) {
                String op = next().text();
                AstNode right = parseMultiplicative();
                left = new BinaryNode(op, left, right);
            }
            return left;
        }

        AstNode parseMultiplicative() {
            AstNode left = parseUnary();
            while (peek().type() == TokType.STAR || peek().type() == TokType.SLASH) {
                String op = next().text();
                AstNode right = parseUnary();
                left = new BinaryNode(op, left, right);
            }
            return left;
        }

        AstNode parseUnary() {
            if (match(TokType.PLUS)) return new UnaryNode("+", parseUnary());
            if (match(TokType.MINUS)) return new UnaryNode("-", parseUnary());
            return parsePrimary();
        }

        AstNode parsePrimary() {
            Token t = peek();
            if (t.type() == TokType.NUMBER) {
                next();
                return new NumberNode(Double.parseDouble(t.text()));
            }
            if (t.type() == TokType.STRING) {
                next();
                if (match(TokType.BANG) && peek().type() == TokType.CELL) {
                    String[] p = splitCellRef(next().text());
                    return new CrossSheetRefNode(t.text(), p[0], Integer.parseInt(p[1]));
                }
                return new StringNode(t.text());
            }
            if (match(TokType.LPAREN)) {
                AstNode inner = parseComparison();
                match(TokType.RPAREN);
                return inner;
            }
            if (t.type() == TokType.IDENT) {
                next();
                if (match(TokType.BANG) && peek().type() == TokType.CELL) {
                    String[] p = splitCellRef(next().text());
                    return new CrossSheetRefNode(t.text(), p[0], Integer.parseInt(p[1]));
                }
                if (match(TokType.LPAREN)) {
                    List<AstNode> args = new ArrayList<>();
                    if (peek().type() != TokType.RPAREN && peek().type() != TokType.EOF) {
                        do {
                            args.add(parseComparison());
                        } while (match(TokType.COMMA));
                    }
                    match(TokType.RPAREN);
                    return new FuncCallNode(t.text(), args);
                }
                return new StringNode(t.text());
            }
            if (t.type() == TokType.CELL) {
                next();
                if (match(TokType.BANG) && peek().type() == TokType.CELL) {
                    String[] p = splitCellRef(next().text());
                    return new CrossSheetRefNode(t.text(), p[0], Integer.parseInt(p[1]));
                }
                String[] p1 = splitCellRef(t.text());
                String c1 = p1[0];
                int r1 = Integer.parseInt(p1[1]);
                // 区间引用 B4:E4
                if (match(TokType.COLON)) {
                    Token t2 = next();
                    String[] p2 = splitCellRef(t2.text());
                    return new RangeRefNode(c1, r1, p2[0], Integer.parseInt(p2[1]));
                }
                // 层次坐标 / 相对偏移 C4[A4:-1] 或 C4[;-1]
                if (match(TokType.LBRACKET)) {
                    String anchorCol = null;
                    Integer anchorRow = null;
                    if (peek().type() == TokType.CELL) {
                        String[] ap = splitCellRef(next().text());
                        anchorCol = ap[0];
                        anchorRow = Integer.parseInt(ap[1]);
                        match(TokType.COLON);
                    } else {
                        match(TokType.SEMICOLON);
                    }
                    int sign = 1;
                    if (match(TokType.MINUS)) sign = -1;
                    else match(TokType.PLUS);
                    int offset = 0;
                    if (peek().type() == TokType.NUMBER) {
                        offset = sign * (int) Double.parseDouble(next().text());
                    }
                    match(TokType.RBRACKET);
                    return new HierarchyRefNode(c1, r1, anchorCol, anchorRow, offset);
                }
                return new CellRefNode(c1, r1);
            }
            throw new IllegalArgumentException("无法解析的表达式 Token: " + t.text());
        }
    }
}
