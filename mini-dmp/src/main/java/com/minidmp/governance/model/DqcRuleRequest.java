package com.minidmp.governance.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public class DqcRuleRequest {

    @NotBlank(message = "ruleCode 不能为空")
    private String ruleCode;

    private String ruleName;

    @NotNull(message = "tableId 不能为空")
    private Long tableId;

    private String columnName;

    /** NOT_NULL / UNIQUE / NON_NEGATIVE / ROW_COUNT / RANGE / ENUM_SET / REGEX / REF_INTEGRITY / FRESHNESS / CUSTOM_SQL */
    @NotBlank(message = "ruleType 不能为空")
    private String ruleType;

    /** DAMA 6 维度：COMPLETENESS / UNIQUENESS / VALIDITY / CONSISTENCY / ACCURACY / TIMELINESS */
    private String dimension;

    /** 阈值判定模式：STATIC（默认）/ FLUCTUATION / ZSCORE */
    private String thresholdMode = "STATIC";

    /** 阈值表达式，如 == 0 / > 0 / >= 100 / BETWEEN 10 AND 500 */
    private String thresholdExpr;

    /** 可选分区过滤表达式，支持 ${biz_date} 变量，如 dt = '${biz_date}' */
    private String partitionExpr;

    /** CUSTOM_SQL 时填完整 SQL；RANGE/ENUM_SET/REGEX/REF_INTEGRITY 时填模板参数；其余模板可留空自动生成 */
    private String checkExpr;

    /** 可选自定义坏数据抽样 SQL（留空则由内置模板自动生成） */
    private String sampleSql;

    /** 坏数据抽样条数上限（默认 20，最大 100） */
    private Integer sampleLimit = 20;

    /** BLOCK（强阻断）/ WARN（弱告警） */
    private String severity = "WARN";

    /** 可选 Webhook 告警地址（JSON 数组字符串） */
    private String alertChannels = "[]";

    private Boolean enabled = true;

    private String owner = "data_team";

    /** 仅用于 Dry-Run 试跑时指定业务日期，默认当天 */
    private String bizDate;

    public String getRuleCode() { return ruleCode; }
    public void setRuleCode(String ruleCode) { this.ruleCode = ruleCode; }

    public String getRuleName() { return ruleName; }
    public void setRuleName(String ruleName) { this.ruleName = ruleName; }

    public Long getTableId() { return tableId; }
    public void setTableId(Long tableId) { this.tableId = tableId; }

    public String getColumnName() { return columnName; }
    public void setColumnName(String columnName) { this.columnName = columnName; }

    public String getRuleType() { return ruleType; }
    public void setRuleType(String ruleType) { this.ruleType = ruleType; }

    public String getDimension() { return dimension; }
    public void setDimension(String dimension) { this.dimension = dimension; }

    public String getThresholdMode() { return thresholdMode; }
    public void setThresholdMode(String thresholdMode) { this.thresholdMode = thresholdMode; }

    public String getThresholdExpr() { return thresholdExpr; }
    public void setThresholdExpr(String thresholdExpr) { this.thresholdExpr = thresholdExpr; }

    public String getPartitionExpr() { return partitionExpr; }
    public void setPartitionExpr(String partitionExpr) { this.partitionExpr = partitionExpr; }

    public String getCheckExpr() { return checkExpr; }
    public void setCheckExpr(String checkExpr) { this.checkExpr = checkExpr; }

    public String getSampleSql() { return sampleSql; }
    public void setSampleSql(String sampleSql) { this.sampleSql = sampleSql; }

    public Integer getSampleLimit() { return sampleLimit; }
    public void setSampleLimit(Integer sampleLimit) { this.sampleLimit = sampleLimit; }

    public String getSeverity() { return severity; }
    public void setSeverity(String severity) { this.severity = severity; }

    public String getAlertChannels() { return alertChannels; }
    public void setAlertChannels(String alertChannels) { this.alertChannels = alertChannels; }

    public Boolean getEnabled() { return enabled; }
    public void setEnabled(Boolean enabled) { this.enabled = enabled; }

    public String getOwner() { return owner; }
    public void setOwner(String owner) { this.owner = owner; }

    public String getBizDate() { return bizDate; }
    public void setBizDate(String bizDate) { this.bizDate = bizDate; }
}
