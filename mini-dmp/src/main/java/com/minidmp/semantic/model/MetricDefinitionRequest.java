package com.minidmp.semantic.model;

import jakarta.validation.constraints.NotBlank;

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

    private String unit = "";
    private String formatPattern = "#,##0.00";
    private String bizCaliber = "";
    private String techOwner = "data_team";
    private String bizOwner = "biz_ops";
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

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public String getChangeLog() { return changeLog; }
    public void setChangeLog(String changeLog) { this.changeLog = changeLog; }
}
