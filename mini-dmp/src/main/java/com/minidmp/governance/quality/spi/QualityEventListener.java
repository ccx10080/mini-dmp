package com.minidmp.governance.quality.spi;

import java.util.List;
import java.util.Map;

/**
 * 质量校验完成后的结果处置监听器 SPI（告警分发、工单建单、血缘归因、质量分刷新等）。
 */
public interface QualityEventListener {

    String name();

    void onCheckCompleted(QualityCheckCompletedEvent event);

    record QualityCheckCompletedEvent(
            String runBatchId,
            Long tableId,
            String fullTable,
            boolean dryRun,
            List<Map<String, Object>> results,
            List<String> blockedRuleCodes
    ) {}
}
