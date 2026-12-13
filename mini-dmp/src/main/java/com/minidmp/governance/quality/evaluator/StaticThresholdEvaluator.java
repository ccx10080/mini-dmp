package com.minidmp.governance.quality.evaluator;

import com.minidmp.governance.quality.spi.ThresholdEvalResult;
import com.minidmp.governance.quality.spi.ThresholdEvaluator;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 静态阈值判定器：支持 == / = / != / <> / > / >= / < / <= / BETWEEN a AND b / [a, b]。
 */
@Component
public class StaticThresholdEvaluator implements ThresholdEvaluator {

    private static final Pattern CMP_PATTERN = Pattern.compile(
            "^\\s*(==|!=|<>|>=|<=|=|>|<)\\s*(-?\\d+(?:\\.\\d+)?)\\s*%?\\s*$");
    private static final Pattern BETWEEN_PATTERN = Pattern.compile(
            "^\\s*(?:BETWEEN\\s+(-?\\d+(?:\\.\\d+)?)\\s+AND\\s+(-?\\d+(?:\\.\\d+)?)|\\[\\s*(-?\\d+(?:\\.\\d+)?)\\s*,\\s*(-?\\d+(?:\\.\\d+)?)\\s*\\])\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final double EPS = 1e-9;

    @Override
    public String mode() {
        return "STATIC";
    }

    @Override
    public ThresholdEvalResult evaluate(double actualValue, String thresholdExpr, String severity, List<Double> historyValues) {
        String expr = (thresholdExpr == null || thresholdExpr.isBlank()) ? "== 0" : thresholdExpr.trim();
        String expectedDesc = "actual " + expr;

        Matcher bm = BETWEEN_PATTERN.matcher(expr);
        if (bm.matches()) {
            double low = Double.parseDouble(bm.group(1) != null ? bm.group(1) : bm.group(3));
            double high = Double.parseDouble(bm.group(2) != null ? bm.group(2) : bm.group(4));
            boolean passed = actualValue >= low - EPS && actualValue <= high + EPS;
            String msg = passed ? null : String.format(Locale.ROOT, "实际值 %s 超出区间 [%s, %s]", fmt(actualValue), fmt(low), fmt(high));
            return ThresholdEvalResult.of(passed, severity, expectedDesc, msg, null, null);
        }

        Matcher cm = CMP_PATTERN.matcher(expr);
        if (cm.matches()) {
            String op = cm.group(1);
            double target = Double.parseDouble(cm.group(2));
            boolean passed = switch (op) {
                case "==", "=" -> Math.abs(actualValue - target) <= EPS;
                case "!=", "<>" -> Math.abs(actualValue - target) > EPS;
                case ">" -> actualValue > target + EPS;
                case ">=" -> actualValue >= target - EPS;
                case "<" -> actualValue < target - EPS;
                case "<=" -> actualValue <= target + EPS;
                default -> false;
            };
            String msg = passed ? null : String.format(Locale.ROOT, "实际值=%s，不满足期望(%s)", fmt(actualValue), expr);
            return ThresholdEvalResult.of(passed, severity, expectedDesc, msg, target, null);
        }

        // 兜底：若用户直接填写纯数字（如旧 ROW_COUNT_MIN 的最小行数），按 >= target 处理
        try {
            double target = Double.parseDouble(expr);
            boolean passed = actualValue >= target - EPS;
            String msg = passed ? null : String.format(Locale.ROOT, "实际值=%s，小于最小阈值 %s", fmt(actualValue), fmt(target));
            return ThresholdEvalResult.of(passed, severity, "actual >= " + fmt(target), msg, target, null);
        } catch (NumberFormatException ignored) {
            boolean passed = Math.abs(actualValue) <= EPS;
            String msg = passed ? null : "异常记录数=" + fmt(actualValue);
            return ThresholdEvalResult.of(passed, severity, "actual == 0", msg, 0.0, null);
        }
    }

    private String fmt(double v) {
        if (Math.abs(v - Math.rint(v)) <= EPS) {
            return String.valueOf(Math.round(v));
        }
        return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
    }
}
