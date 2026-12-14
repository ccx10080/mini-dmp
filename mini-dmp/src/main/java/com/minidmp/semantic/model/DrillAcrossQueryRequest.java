package com.minidmp.semantic.model;

import java.util.List;
import java.util.Map;

/**
 * 跨模型指标 Drill-Across 联合查询请求：
 * 按全局一致性维度对齐来自不同语义模型（不同事实表）的指标，动态拼出逻辑宽表。
 */
public class DrillAcrossQueryRequest {

    private List<String> metricCodes;
    private List<String> conformedDims;
    private String startDate;
    private String endDate;
    private String dateRangePreset;
    private String timeGranularity;
    private Map<String, String> filters;
    private String orderBy;
    private String orderDir = "DESC";
    private Integer limit = 500;
    private Boolean dryRun = false;

    public List<String> getMetricCodes() { return metricCodes; }
    public void setMetricCodes(List<String> metricCodes) { this.metricCodes = metricCodes; }
    public List<String> getConformedDims() { return conformedDims; }
    public void setConformedDims(List<String> conformedDims) { this.conformedDims = conformedDims; }
    public String getStartDate() { return startDate; }
    public void setStartDate(String startDate) { this.startDate = startDate; }
    public String getEndDate() { return endDate; }
    public void setEndDate(String endDate) { this.endDate = endDate; }
    public String getDateRangePreset() { return dateRangePreset; }
    public void setDateRangePreset(String dateRangePreset) { this.dateRangePreset = dateRangePreset; }
    public String getTimeGranularity() { return timeGranularity; }
    public void setTimeGranularity(String timeGranularity) { this.timeGranularity = timeGranularity; }
    public Map<String, String> getFilters() { return filters; }
    public void setFilters(Map<String, String> filters) { this.filters = filters; }
    public String getOrderBy() { return orderBy; }
    public void setOrderBy(String orderBy) { this.orderBy = orderBy; }
    public String getOrderDir() { return orderDir; }
    public void setOrderDir(String orderDir) { this.orderDir = orderDir; }
    public Integer getLimit() { return limit; }
    public void setLimit(Integer limit) { this.limit = limit; }
    public Boolean getDryRun() { return dryRun; }
    public void setDryRun(Boolean dryRun) { this.dryRun = dryRun; }
}
