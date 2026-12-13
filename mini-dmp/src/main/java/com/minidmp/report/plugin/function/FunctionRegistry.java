package com.minidmp.report.plugin.function;

import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.spi.ReportFunction;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 报表公式函数注册中心：
 * 内置常用聚合/逻辑/数学函数，并自动吸收所有 Spring 容器中的自定义 ReportFunction SPI Bean。
 */
@Component
public class FunctionRegistry {

    private final Map<String, ReportFunction> functions = new LinkedHashMap<>();

    public FunctionRegistry(List<ReportFunction> customFunctions) {
        registerBuiltins();
        if (customFunctions != null) {
            for (ReportFunction fn : customFunctions) {
                if (fn != null && fn.name() != null && !fn.name().isBlank()) {
                    functions.put(fn.name().trim().toUpperCase(), fn);
                }
            }
        }
    }

    public ReportFunction get(String name) {
        if (name == null) return null;
        return functions.get(name.trim().toUpperCase());
    }

    public List<Map<String, String>> listMetadata() {
        List<Map<String, String>> list = new ArrayList<>();
        for (ReportFunction fn : functions.values()) {
            list.add(Map.of("name", fn.name(), "description", fn.description()));
        }
        return list;
    }

    private void register(ReportFunction fn) {
        functions.put(fn.name().toUpperCase(), fn);
    }

    private void registerBuiltins() {
        register(simple("SUM", "对区域或参数列表求和，如 =SUM(B4)", (args, ctx) -> {
            double sum = 0.0;
            for (double v : flattenNumbers(args)) sum += v;
            return sum;
        }));
        register(simple("AVG", "对区域或参数列表求平均值，如 =AVG(B4)", (args, ctx) -> {
            List<Double> nums = flattenNumbers(args);
            if (nums.isEmpty()) return 0.0;
            double sum = 0.0;
            for (double v : nums) sum += v;
            return sum / nums.size();
        }));
        register(simple("MAX", "求最大值，如 =MAX(B4)", (args, ctx) -> {
            List<Double> nums = flattenNumbers(args);
            return nums.stream().mapToDouble(Double::doubleValue).max().orElse(0.0);
        }));
        register(simple("MIN", "求最小值，如 =MIN(B4)", (args, ctx) -> {
            List<Double> nums = flattenNumbers(args);
            return nums.stream().mapToDouble(Double::doubleValue).min().orElse(0.0);
        }));
        register(simple("COUNT", "统计有效数值个数，如 =COUNT(B4)", (args, ctx) -> (double) flattenNumbers(args).size()));
        register(simple("SAFE_DIV", "安全除法（除数为 0 返回 0 或默认值），如 =SAFE_DIV(C4, E4)", (args, ctx) -> {
            double num = toSingleNumber(args, 0, 0.0);
            double den = toSingleNumber(args, 1, 0.0);
            double fallback = toSingleNumber(args, 2, 0.0);
            if (Math.abs(den) < 1e-12) return fallback;
            return num / den;
        }));
        register(simple("ROUND", "四舍五入保留指定小数位，如 =ROUND(C4/E4, 4)", (args, ctx) -> {
            double val = toSingleNumber(args, 0, 0.0);
            int scale = (int) Math.round(toSingleNumber(args, 1, 2.0));
            double factor = Math.pow(10, Math.max(0, Math.min(scale, 8)));
            return Math.round(val * factor) / factor;
        }));
        register(simple("ABS", "取绝对值，如 =ABS(C4-E4)", (args, ctx) -> Math.abs(toSingleNumber(args, 0, 0.0))));
        register(simple("COALESCE", "返回首个非空数值，如 =COALESCE(B4, 0)", (args, ctx) -> {
            for (Object a : args) {
                Double d = tryToDouble(a);
                if (d != null) return d;
            }
            return 0.0;
        }));
        register(simple("IF", "条件分支，如 =IF(C4>=E4, 1, 0)", (args, ctx) -> {
            boolean cond = toBoolean(args.isEmpty() ? null : args.get(0));
            if (cond) return args.size() > 1 ? toSingleNumber(args, 1, 1.0) : 1.0;
            return args.size() > 2 ? toSingleNumber(args, 2, 0.0) : 0.0;
        }));
    }

    @FunctionalInterface
    private interface EvalLambda {
        Object apply(List<Object> args, ReportExecContext ctx);
    }

    private ReportFunction simple(String name, String desc, EvalLambda lambda) {
        return new ReportFunction() {
            @Override public String name() { return name; }
            @Override public String description() { return desc; }
            @Override public Object eval(List<Object> args, ReportExecContext ctx) { return lambda.apply(args, ctx); }
        };
    }

    public static List<Double> flattenNumbers(List<Object> args) {
        List<Double> out = new ArrayList<>();
        if (args == null) return out;
        for (Object a : args) {
            if (a instanceof Collection<?> col) {
                for (Object item : col) {
                    Double d = tryToDouble(item);
                    if (d != null) out.add(d);
                }
            } else {
                Double d = tryToDouble(a);
                if (d != null) out.add(d);
            }
        }
        return out;
    }

    private static double toSingleNumber(List<Object> args, int idx, double def) {
        if (args == null || idx >= args.size()) return def;
        Object v = args.get(idx);
        if (v instanceof Collection<?> col) {
            double sum = 0.0;
            boolean any = false;
            for (Object item : col) {
                Double d = tryToDouble(item);
                if (d != null) { sum += d; any = true; }
            }
            return any ? sum : def;
        }
        Double d = tryToDouble(v);
        return d != null ? d : def;
    }

    private static boolean toBoolean(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        Double d = tryToDouble(v);
        if (d != null) return Math.abs(d) > 1e-12;
        return Boolean.parseBoolean(String.valueOf(v));
    }

    public static Double tryToDouble(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? d : null;
        }
        try {
            String s = String.valueOf(v).trim();
            if (s.isEmpty()) return null;
            double d = Double.parseDouble(s);
            return Double.isFinite(d) ? d : null;
        } catch (Exception ignored) {
            return null;
        }
    }
}
