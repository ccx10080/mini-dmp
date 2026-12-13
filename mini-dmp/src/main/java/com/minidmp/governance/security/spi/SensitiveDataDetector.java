package com.minidmp.governance.security.spi;

import java.util.List;

/**
 * 敏感数据自动发现识别器 SPI（供第 2 项敏感扫描与分类分级引擎扩展）。
 */
public interface SensitiveDataDetector {

    String code();

    String displayName();

    String category();

    String defaultLevel();

    DetectionResult detect(String columnName, String dataType, List<Object> sampleValues);

    record DetectionResult(
            boolean matched,
            double confidence,
            int hitCount,
            int totalSamples,
            String reason
    ) {}
}
