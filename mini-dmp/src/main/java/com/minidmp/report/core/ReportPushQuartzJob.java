package com.minidmp.report.core;

import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobExecutionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * M5 中国式报表定时推送 Quartz 执行器。
 */
@Component
@DisallowConcurrentExecution
public class ReportPushQuartzJob implements Job {

    private static final Logger log = LoggerFactory.getLogger(ReportPushQuartzJob.class);

    private final ReportSubscriptionService subscriptionService;

    public ReportPushQuartzJob(@Lazy ReportSubscriptionService subscriptionService) {
        this.subscriptionService = subscriptionService;
    }

    @Override
    public void execute(JobExecutionContext context) {
        String subId = context.getMergedJobDataMap().getString("subId");
        if (subId == null || subId.isBlank()) return;
        try {
            subscriptionService.executeSubscription(subId, "CRON");
        } catch (Exception e) {
            log.error("Scheduled report push [{}] failed: {}", subId, e.getMessage());
        }
    }
}
