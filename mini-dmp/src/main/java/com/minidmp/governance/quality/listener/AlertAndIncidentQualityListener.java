package com.minidmp.governance.quality.listener;

import com.minidmp.governance.quality.QualityIncidentService;
import com.minidmp.governance.quality.spi.QualityEventListener;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 统一告警与工单闭环监听器（QualityEventListener SPI 实现）：
 * - 规则失败/阻断时自动触发工单去重归并、血缘归因与统一静默告警；
 * - 规则后续恢复通过时自动关闭关联活跃工单。
 */
@Component
public class AlertAndIncidentQualityListener implements QualityEventListener {

    private final QualityIncidentService incidentService;

    public AlertAndIncidentQualityListener(QualityIncidentService incidentService) {
        this.incidentService = incidentService;
    }

    @Override
    public String name() {
        return "alert-and-incident-listener";
    }

    @Override
    public void onCheckCompleted(QualityCheckCompletedEvent event) {
        if (event.dryRun() || event.results() == null || event.results().isEmpty()) {
            return;
        }
        for (Map<String, Object> item : event.results()) {
            String status = String.valueOf(item.getOrDefault("status", "PASSED"));
            if ("PASSED".equalsIgnoreCase(status)) {
                Object ruleIdObj = item.get("ruleId");
                Object actualObj = item.get("actualValue");
                if (ruleIdObj instanceof Number n) {
                    Double actual = actualObj instanceof Number a ? a.doubleValue() : null;
                    incidentService.autoResolveOnPass(n.longValue(), actual);
                }
            } else {
                incidentService.handleRuleFailure(event.tableId(), event.fullTable(), item);
            }
        }
    }
}
