package com.minidmp.governance.quality.spi;

import java.util.List;

/**
 * 阈值判定器 SPI：解耦指标计算与异常判定（静态阈值 / 同比环比波动率 / 动态基线）。
 */
public interface ThresholdEvaluator {

    /** 判定模式标识：STATIC / FLUCTUATION / ZSCORE */
    String mode();

    ThresholdEvalResult evaluate(double actualValue, String thresholdExpr, String severity, List<Double> historyValues);
}
