package com.minidmp.governance.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public class DqcRuleRequest {

    @NotBlank(message = "ruleCode 不能为空")
    private String ruleCode;

    @NotNull(message = "tableId 不能为空")
    private Long tableId;

    private String columnName;

    /** NOT_NULL / UNIQUE / NON_NEGATIVE / ROW_COUNT_MIN / CUSTOM_SQL */
    @NotBlank(message = "ruleType 不能为空")
    private String ruleType;

    /** CUSTOM_SQL 时必填完整 SQL；ROW_COUNT_MIN 时填最小行数阈值；其余内置模板可留空自动生成 */
    private String checkExpr;

    /** BLOCK（强阻断）/ WARN（弱告警） */
    private String severity = "WARN";

    /** 可选 Webhook 告警地址（JSON 数组字符串，如 ["https://hook.example.com/alert"]） */
    private String alertChannels = "[]";

    private String owner = "data_team";

    public String getRuleCode() { return ruleCode; }
    public void setRuleCode(String ruleCode) { this.ruleCode = ruleCode; }

    public Long getTableId() { return tableId; }
    public void setTableId(Long tableId) { this.tableId = tableId; }

    public String getColumnName() { return columnName; }
    public void setColumnName(String columnName) { this.columnName = columnName; }

    public String getRuleType() { return ruleType; }
    public void setRuleType(String ruleType) { this.ruleType = ruleType; }

    public String getCheckExpr() { return checkExpr; }
    public void setCheckExpr(String checkExpr) { this.checkExpr = checkExpr; }

    public String getSeverity() { return severity; }
    public void setSeverity(String severity) { this.severity = severity; }

    public String getAlertChannels() { return alertChannels; }
    public void setAlertChannels(String alertChannels) { this.alertChannels = alertChannels; }

    public String getOwner() { return owner; }
    public void setOwner(String owner) { this.owner = owner; }
}
