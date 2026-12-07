package com.minidmp.scheduler;

import jakarta.validation.constraints.NotBlank;

public class JobScheduleRequest {

    @NotBlank(message = "jobName 不能为空")
    private String jobName;

    /** SQL_ETL / METADATA_SCAN / DQC_CHECK */
    @NotBlank(message = "jobType 不能为空")
    private String jobType = "SQL_ETL";

    /** 标准 6/7 位 Quartz Cron 表达式，例如 0 0 2 * * ? */
    @NotBlank(message = "cronExpression 不能为空")
    private String cronExpression;

    /** 目标对象：METADATA_SCAN 填数据源编码；DQC_CHECK 填表ID；SQL_ETL 可填目标表说明 */
    private String targetRef = "ds_local_duckdb";

    /** SQL_ETL 可选自定义 SQL（留空则执行默认 DWS 日汇总刷新） */
    private String customSql;

    private String description = "";

    public String getJobName() { return jobName; }
    public void setJobName(String jobName) { this.jobName = jobName; }

    public String getJobType() { return jobType; }
    public void setJobType(String jobType) { this.jobType = jobType; }

    public String getCronExpression() { return cronExpression; }
    public void setCronExpression(String cronExpression) { this.cronExpression = cronExpression; }

    public String getTargetRef() { return targetRef; }
    public void setTargetRef(String targetRef) { this.targetRef = targetRef; }

    public String getCustomSql() { return customSql; }
    public void setCustomSql(String customSql) { this.customSql = customSql; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
}
