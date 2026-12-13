package com.minidmp.governance.quality.evaluator;

import com.minidmp.governance.quality.spi.ThresholdEvalResult;
import com.minidmp.governance.quality.spi.ThresholdEvaluator;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 同比/环比波动率判定器（FLUCTUATION）：
 * 支持表达式：
 * - DOD <= 20% / <= 20%（默认：与上一次执行值环比波动不超过 20%）
 * - WOW <= 30%（与 7 次前同比值波动不超过 30%，不足 7 次则回退历史均值）
 * - AVG7 <= 25% / AVG30 <= 25%（与近 7/30 次滚动均值波动不超过 25%）
 * - DROP <= 15%（仅校验相对上一次跌幅不超过 15%）
 * - RISE <= 50%（仅校验相对上一次涨幅不超过 50%）
 */
@Component
public class FluctuationThresholdEvaluator implements ThresholdEvaluator {

    private static final Pattern EXPR_PATTERN = Pattern.compile(
            "^\\s*(?:(DOD|WOW|AVG7|AVG30|DROP|RISE)\\s+)?(?:<=|<)?\\s*(\\d+(?:\\.\\d+)?)\\s*%?\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final double EPS = 1e-9;

    @Override
    public String mode() {
        return "FLUCTUATION";
    }

    @Override
    public ThresholdEvalResult evaluate(double actualValue, String thresholdExpr, String severity, List<Double> historyValues) {
        String raw = (thresholdExpr == null || thresholdExpr.isBlank()) ? "DOD <= 20%" : thresholdExpr.trim();
        String refType = "DOD";
        double maxPct = 20.0;

        Matcher m = EXPR_PATTERN.matcher(raw);
        if (m.matches()) {
            if (m.group(1) != null) {
                refType = m.group(1).toUpperCase(Locale.ROOT);
            }
            maxPct = Double.parseDouble(m.group(2));
        }

        if (historyValues == null || historyValues.isEmpty()) {
            String desc = refType + " <= " + fmt(maxPct) + "% (冷启动基线)";
            return ThresholdEvalResult.of(true, severity, desc, null, round(actualValue), 0.0);
        }

        double baseline = computeBaseline(refType, historyValues);
        double deviationPct;
        if (Math.abs(baseline) <= EPS) {
            deviationPct = Math.abs(actualValue) <= EPS ? 0.0 : 100.0;
        } else {
            deviationPct = ((actualValue - baseline) / Math.abs(baseline)) * 100.0;
        }
        double roundedDev = round(deviationPct);
        double roundedBase = round(baseline);

        boolean passed;
        if ("DROP".equals(refType)) {
            passed = deviationPct >= -(maxPct + EPS);
        } else if ("RISE".equals(refType)) {
            passed = deviationPct <= (maxPct + EPS);
        } else {
            passed = Math.abs(deviationPct) <= (maxPct + EPS);
        }

        String expectedDesc = String.format(Locale.ROOT, "%s 基线=%s, 允许波动<=%s%%", refType, fmt(roundedBase), fmt(maxPct));
        String msg = passed ? null : String.format(Locale.ROOT,
                "实际值=%s 相对 %s 基线(%s) 波动 %s%%，超过阈值 %s%%",
                fmt(actualValue), refType, fmt(roundedBase), (roundedDev > 0 ? "+" : "") + fmt(roundedDev), fmt(maxPct));

        return ThresholdEvalResult.of(passed, severity, expectedDesc, msg, roundedBase, roundedDev);
    }

    private double computeBaseline(String refType, List<Double> history) {
        return switch (refType) {
            case "WOW" -> history.size() >= 7 ? history.get(6) : mean(history, 7);
            case "AVG7" -> mean(history, 7);
            case "AVG30" -> mean(history, 30);
            default -> history.get(0); // DOD / DROP / RISE
        };
    }

    private double mean(List<Double> vals, int limit) {
        int n = Math.min(vals.size(), limit);
        double sum = 0.0;
        for (int i = 0; i < n; i++) sum += vals.get(i);
        return n == 0 ? 0.0 : sum / n;
    }

    private double round(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    private String fmt(double v) {
        if (Math.abs(v - Math.rint(v)) <= EPS) {
            return String.valueOf(Math.round(v));
        }
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }
}
