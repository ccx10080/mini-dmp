package com.minidmp.governance.quality.spi;

/**
 * 阈值判定器的标准化输出结果。
 */
public record ThresholdEvalResult(
        boolean passed,
        String status,
        String expectedDesc,
        String message,
        Double baselineValue,
        Double deviationPct
) {
    public static ThresholdEvalResult of(boolean passed, String severity, String expectedDesc,
                                         String message, Double baselineValue, Double deviationPct) {
        String st = passed ? "PASSED" : ("BLOCK".equalsIgnoreCase(severity) ? "BLOCKED" : "FAILED");
        return new ThresholdEvalResult(passed, st, expectedDesc, message, baselineValue, deviationPct);
    }
}
