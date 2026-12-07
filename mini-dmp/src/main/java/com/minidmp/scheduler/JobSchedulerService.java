package com.minidmp.scheduler;

import org.quartz.CronExpression;
import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.impl.matchers.GroupMatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 完整任务调度管理服务：基于 Quartz JDBCJobStore（单机 H2 零依赖，切共享外部库并开启 isClustered=true 即分布式调度）。
 */
@Service
public class JobSchedulerService {

    private static final Logger log = LoggerFactory.getLogger(JobSchedulerService.class);
    public static final String DEFAULT_GROUP = "dmp-etl";

    private final Scheduler scheduler;
    private final JdbcTemplate metaJdbc;

    public JobSchedulerService(Scheduler scheduler, JdbcTemplate metaJdbc) {
        this.scheduler = scheduler;
        this.metaJdbc = metaJdbc;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void initDefaultJobs() {
        try {
            if (listJobs().isEmpty()) {
                JobScheduleRequest dwsJob = new JobScheduleRequest();
                dwsJob.setJobName("job_dws_trade_daily");
                dwsJob.setJobType("SQL_ETL");
                dwsJob.setCronExpression("0 0 2 * * ?");
                dwsJob.setTargetRef("dws.dws_trade_order_1d");
                dwsJob.setDescription("每日凌晨 2:00 执行 DWD 质量阻断校验并刷新交易日汇总宽表");
                saveCronJob(dwsJob);

                JobScheduleRequest metaJob = new JobScheduleRequest();
                metaJob.setJobName("job_metadata_scan_hourly");
                metaJob.setJobType("METADATA_SCAN");
                metaJob.setCronExpression("0 0 * * * ?");
                metaJob.setTargetRef("ds_local_duckdb");
                metaJob.setDescription("每小时自动扫描本地 DuckDB 元数据并更新资产目录");
                saveCronJob(metaJob);
                log.info("Registered 2 default scheduled jobs in Quartz.");
            }
        } catch (Exception e) {
            log.warn("Skipped default Quartz job initialization: {}", e.getMessage());
        }
    }

    public List<Map<String, Object>> listJobs() throws SchedulerException {
        List<Map<String, Object>> result = new ArrayList<>();
        Set<JobKey> keys = scheduler.getJobKeys(GroupMatcher.jobGroupEquals(DEFAULT_GROUP));
        for (JobKey key : keys) {
            JobDetail detail = scheduler.getJobDetail(key);
            List<? extends Trigger> triggers = scheduler.getTriggersOfJob(key);
            Trigger trigger = triggers.isEmpty() ? null : triggers.get(0);
            JobDataMap data = detail.getJobDataMap();

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("jobName", key.getName());
            item.put("jobGroup", key.getGroup());
            item.put("jobType", data.getString("jobType"));
            item.put("targetRef", data.getString("targetRef"));
            item.put("customSql", data.getString("customSql"));
            item.put("description", detail.getDescription());
            if (trigger instanceof CronTrigger ct) {
                item.put("cronExpression", ct.getCronExpression());
            }
            if (trigger != null) {
                item.put("status", scheduler.getTriggerState(trigger.getKey()).name());
                item.put("previousFireTime", trigger.getPreviousFireTime());
                item.put("nextFireTime", trigger.getNextFireTime());
            } else {
                item.put("status", "NONE");
            }
            result.add(item);
        }
        return result;
    }

    public Map<String, Object> saveCronJob(JobScheduleRequest req) throws SchedulerException {
        if (!CronExpression.isValidExpression(req.getCronExpression())) {
            throw new IllegalArgumentException("无效的 Cron 表达式: " + req.getCronExpression());
        }
        JobKey jobKey = JobKey.jobKey(req.getJobName(), DEFAULT_GROUP);
        if (scheduler.checkExists(jobKey)) {
            scheduler.deleteJob(jobKey);
        }

        JobDataMap dataMap = new JobDataMap();
        dataMap.put("jobType", req.getJobType().toUpperCase());
        dataMap.put("targetRef", req.getTargetRef() == null ? "" : req.getTargetRef());
        if (req.getCustomSql() != null) {
            dataMap.put("customSql", req.getCustomSql());
        }

        JobDetail jobDetail = JobBuilder.newJob(EtlSyncJob.class)
                .withIdentity(jobKey)
                .withDescription(req.getDescription())
                .usingJobData(dataMap)
                .storeDurably()
                .build();

        Trigger trigger = TriggerBuilder.newTrigger()
                .withIdentity(req.getJobName() + "-trigger", DEFAULT_GROUP)
                .withSchedule(CronScheduleBuilder.cronSchedule(req.getCronExpression()))
                .build();

        scheduler.scheduleJob(jobDetail, trigger);
        return listJobs().stream()
                .filter(j -> req.getJobName().equals(j.get("jobName")))
                .findFirst()
                .orElse(Map.of("jobName", req.getJobName()));
    }

    public void triggerNow(String jobName) throws SchedulerException {
        JobKey key = JobKey.jobKey(jobName, DEFAULT_GROUP);
        if (!scheduler.checkExists(key)) {
            throw new IllegalArgumentException("调度任务不存在: " + jobName);
        }
        scheduler.triggerJob(key);
    }

    public void pauseJob(String jobName) throws SchedulerException {
        scheduler.pauseJob(JobKey.jobKey(jobName, DEFAULT_GROUP));
    }

    public void resumeJob(String jobName) throws SchedulerException {
        scheduler.resumeJob(JobKey.jobKey(jobName, DEFAULT_GROUP));
    }

    public void deleteJob(String jobName) throws SchedulerException {
        scheduler.deleteJob(JobKey.jobKey(jobName, DEFAULT_GROUP));
    }

    public List<Map<String, Object>> listExecutionLogs(String jobName, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        if (jobName != null && !jobName.isBlank()) {
            return metaJdbc.queryForList(
                    "SELECT id, job_name, job_type, trigger_type, status, message, duration_ms, started_at, finished_at " +
                    "FROM dmp_job_execution_log WHERE job_name = ? ORDER BY id DESC LIMIT ?", jobName, safeLimit);
        }
        return metaJdbc.queryForList(
                "SELECT id, job_name, job_type, trigger_type, status, message, duration_ms, started_at, finished_at " +
                "FROM dmp_job_execution_log ORDER BY id DESC LIMIT ?", safeLimit);
    }
}
