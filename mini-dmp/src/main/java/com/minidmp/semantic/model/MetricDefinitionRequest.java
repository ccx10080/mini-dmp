package com.minidmp.semantic.model;

import jakarta.validation.constraints.NotBlank;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class MetricDefinitionRequest {

    @NotBlank(message = "metricCode 不能为空")
    private String metricCode;

    @NotBlank(message = "metricName 不能为空")
    private String metricName;

    /** ATOMIC / DERIVED / COMPOSITE */
    @NotBlank(message = "metricType 不能为空")
    private String metricType;

    @NotBlank(message = "domainCode 不能为空")
    private String domainCode;

    @NotBlank(message = "modelCode 不能为空")
    private String modelCode;

    private String aggType = "SUM";

    @NotBlank(message = "formulaExpr 不能为空")
    private String formulaExpr;

    /** 绑定的可复用业务限定词编码列表（映射到 dmp_metric_definition.modifiers_cfg） */
    private List<String> modifierCodes = new ArrayList<>();

    /** 结构化统计周期配置，如 {"type":"ROLLING_7D"}（映射到 dmp_metric_definition.time_window_cfg） */
    private Map<String, Object> timeWindowCfg = new LinkedHashMap<>();

    private String unit = "";
    private String formatPattern = "#,##0.00";
    private String bizCaliber = "";
    private String techOwner = "data_team";
    private String bizOwner = "biz_ops";
    /** 认证等级：GOLD（权威认证）/ SILVER（团队认证）/ NONE（未认证） */
    private String certLevel = "NONE";
    /** 安全密级：L1 / L2 / L3 / L4 */
    private String securityLevel = "L1";
    /** 业务治理标签 */
    private List<String> tags = new ArrayList<>();
    private String status = "draft";
    private String changeLog = "update metric definition";

    public String getMetricCode() { return metricCode; }
    public void setMetricCode(String metricCode) { this.metricCode = metricCode; }

    public String getMetricName() { return metricName; }
    public void setMetricName(String metricName) { this.metricName = metricName; }

    public String getMetricType() { return metricType; }
    public void setMetricType(String metricType) { this.metricType = metricType; }

    public String getDomainCode() { return domainCode; }
    public void setDomainCode(String domainCode) { this.domainCode = domainCode; }

    public String getModelCode() { return modelCode; }
    public void setModelCode(String modelCode) { this.modelCode = modelCode; }

    public String getAggType() { return aggType; }
    public void setAggType(String aggType) { this.aggType = aggType; }

    public String getFormulaExpr() { return formulaExpr; }
    public void setFormulaExpr(String formulaExpr) { this.formulaExpr = formulaExpr; }

    public List<String> getModifierCodes() { return modifierCodes; }
    public void setModifierCodes(List<String> modifierCodes) {
        this.modifierCodes = modifierCodes == null ? new ArrayList<>() : modifierCodes;
    }

    public Map<String, Object> getTimeWindowCfg() { return timeWindowCfg; }
    public void setTimeWindowCfg(Map<String, Object> timeWindowCfg) {
        this.timeWindowCfg = timeWindowCfg == null ? new LinkedHashMap<>() : timeWindowCfg;
    }

    public String getUnit() { return unit; }
    public void setUnit(String unit) { this.unit = unit; }

    public String getFormatPattern() { return formatPattern; }
    public void setFormatPattern(String formatPattern) { this.formatPattern = formatPattern; }

    public String getBizCaliber() { return bizCaliber; }
    public void setBizCaliber(String bizCaliber) { this.bizCaliber = bizCaliber; }

    public String getTechOwner() { return techOwner; }
    public void setTechOwner(String techOwner) { this.techOwner = techOwner; }

    public String getBizOwner() { return bizOwner; }
    public void setBizOwner(String bizOwner) { this.bizOwner = bizOwner; }

    public String getCertLevel() { return certLevel; }
    public void setCertLevel(String certLevel) { this.certLevel = certLevel; }

    public String getSecurityLevel() { return securityLevel; }
    public void setSecurityLevel(String securityLevel) { this.securityLevel = securityLevel; }

    public List<String> getTags() { return tags; }
    public void setTags(List<String> tags) {
        this.tags = tags == null ? new ArrayList<>() : tags;
    }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public String getChangeLog() { return changeLog; }
    public void setChangeLog(String changeLog) { this.changeLog = changeLog; }
}
