package com.minidmp.governance.quality;

import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobDataMap;
import org.quartz.JobExecutionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 独立数据质量巡检计划的 Quartz Job 执行器。
 */
@Component
@DisallowConcurrentExecution
public class QualityInspectionJob implements Job {

    private static final Logger log = LoggerFactory.getLogger(QualityInspectionJob.class);

    private final QualityInspectionPlanService planService;

    public QualityInspectionJob(QualityInspectionPlanService planService) {
        this.planService = planService;
    }

    @Override
    public void execute(JobExecutionContext context) {
        JobDataMap data = context.getMergedJobDataMap();
        long planId = data.getLong("planId");
        String planCode = data.getString("planCode");
        try {
            planService.executePlanNow(planId, "CRON");
            log.info("DQC inspection plan [{}] (id={}) finished.", planCode, planId);
        } catch (Exception e) {
            log.error("DQC inspection plan [{}] (id={}) failed: {}", planCode, planId, e.getMessage());
        }
    }
}
