package com.minidmp.governance.security.spi;

import java.util.List;

/**
 * 敏感数据访问审计事件接收器 SPI（供第 4 项安全审计大盘与风险行为预警扩展）。
 */
public interface SecurityAuditSink {

    String name();

    void record(SecurityAuditEvent event);

    record SecurityAuditEvent(
            String userId,
            List<String> roles,
            String channel,
            String datasourceCode,
            String targetResource,
            List<String> maskedColumns,
            int rowCount,
            String sqlSnippet
    ) {}
}
