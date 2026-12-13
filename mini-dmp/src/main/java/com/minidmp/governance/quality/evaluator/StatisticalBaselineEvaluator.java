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
 * 7/30 日统计动态基线判定器（ZSCORE / k-Sigma）：
 * 支持表达式：
 * - 3-SIGMA / 2.5-SIGMA / Z <= 3 / 3（默认窗口 30，k=3.0）
 * - 7D:3-SIGMA / 14D:2.5-SIGMA（指定历史窗口长度与 Sigma 倍数）
 */
@Component
public class StatisticalBaselineEvaluator implements ThresholdEvaluator {

    private static final Pattern WIN_SIGMA_PATTERN = Pattern.compile(
            "^\\s*(?:(\\d+)\\s*D\\s*[:/\\s]+)?(?:Z\\s*<=?\\s*)?(\\d+(?:\\.\\d+)?)\\s*(?:-?\\s*SIGMA)?\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final double EPS = 1e-9;

    @Override
    public String mode() {
        return "ZSCORE";
    }

    @Override
    public ThresholdEvalResult evaluate(double actualValue, String thresholdExpr, String severity, List<Double> historyValues) {
        String raw = (thresholdExpr == null || thresholdExpr.isBlank()) ? "3-SIGMA" : thresholdExpr.trim();
        int window = 30;
        double sigmaK = 3.0;

        Matcher m = WIN_SIGMA_PATTERN.matcher(raw);
        if (m.matches()) {
            if (m.group(1) != null) {
                window = Math.min(Math.max(Integer.parseInt(m.group(1)), 3), 90);
            }
            sigmaK = Double.parseDouble(m.group(2));
        }

        if (historyValues == null || historyValues.size() < 3) {
            int cnt = historyValues == null ? 0 : historyValues.size();
            double base = cnt == 0 ? actualValue : mean(historyValues, cnt);
            String desc = String.format(Locale.ROOT, "%s-SIGMA (历史样本 %d/3，基线收敛中)", fmt(sigmaK), cnt);
            return ThresholdEvalResult.of(true, severity, desc, null, round(base), 0.0);
        }

        int n = Math.min(historyValues.size(), window);
        double mean = mean(historyValues, n);
        double variance = 0.0;
        for (int i = 0; i < n; i++) {
            double diff = historyValues.get(i) - mean;
            variance += diff * diff;
        }
        double stdDev = Math.sqrt(variance / n);
        double lower = mean - sigmaK * stdDev;
        double upper = mean + sigmaK * stdDev;

        double deviationPct = Math.abs(mean) <= EPS
                ? (Math.abs(actualValue) <= EPS ? 0.0 : 100.0)
                : ((actualValue - mean) / Math.abs(mean)) * 100.0;

        boolean passed;
        double zScore;
        if (stdDev <= EPS) {
            passed = Math.abs(actualValue - mean) <= EPS;
            zScore = passed ? 0.0 : Double.POSITIVE_INFINITY;
        } else {
            zScore = Math.abs(actualValue - mean) / stdDev;
            passed = zScore <= sigmaK + EPS;
        }

        String expectedDesc = String.format(Locale.ROOT,
                "μ=%s ± %sσ [%s, %s] (N=%d)",
                fmt(mean), fmt(sigmaK), fmt(lower), fmt(upper), n);
        String msg = passed ? null : String.format(Locale.ROOT,
                "实际值=%s 偏离动态基线区间 [%s, %s] (Z=%s > %s)",
                fmt(actualValue), fmt(lower), fmt(upper),
                Double.isInfinite(zScore) ? "∞" : fmt(zScore), fmt(sigmaK));

        return ThresholdEvalResult.of(passed, severity, expectedDesc, msg, round(mean), round(deviationPct));
    }

    private double mean(List<Double> vals, int n) {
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
