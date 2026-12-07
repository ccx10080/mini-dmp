package com.minidmp.semantic.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;
import java.util.Map;

public class MetricQueryRequest {

    @NotBlank(message = "modelCode 不能为空")
    private String modelCode;

    @NotEmpty(message = "metrics 不能为空")
    private List<String> metrics;

    private List<String> dimensions;
    private String startDate;
    private String endDate;

    /** 可选时间粒度：day / week / month / quarter / year */
    private String timeGranularity;

    /** 可选周期对比：YOY（同比）/ MOM（环比） */
    private String compareType;

    private Map<String, String> filters;
    private List<Map<String, Object>> having;
    private String orderBy;
    private String orderDir = "DESC";
    private Integer limit = 500;
    private Boolean useCache = true;

    public String getModelCode() { return modelCode; }
    public void setModelCode(String modelCode) { this.modelCode = modelCode; }

    public List<String> getMetrics() { return metrics; }
    public void setMetrics(List<String> metrics) { this.metrics = metrics; }

    public List<String> getDimensions() { return dimensions; }
    public void setDimensions(List<String> dimensions) { this.dimensions = dimensions; }

    public String getStartDate() { return startDate; }
    public void setStartDate(String startDate) { this.startDate = startDate; }

    public String getEndDate() { return endDate; }
    public void setEndDate(String endDate) { this.endDate = endDate; }

    public String getTimeGranularity() { return timeGranularity; }
    public void setTimeGranularity(String timeGranularity) { this.timeGranularity = timeGranularity; }

    public String getCompareType() { return compareType; }
    public void setCompareType(String compareType) { this.compareType = compareType; }

    public Map<String, String> getFilters() { return filters; }
    public void setFilters(Map<String, String> filters) { this.filters = filters; }

    public List<Map<String, Object>> getHaving() { return having; }
    public void setHaving(List<Map<String, Object>> having) { this.having = having; }

    public String getOrderBy() { return orderBy; }
    public void setOrderBy(String orderBy) { this.orderBy = orderBy; }

    public String getOrderDir() { return orderDir; }
    public void setOrderDir(String orderDir) { this.orderDir = orderDir; }

    public Integer getLimit() { return limit; }
    public void setLimit(Integer limit) { this.limit = limit; }

    public Boolean getUseCache() { return useCache; }
    public void setUseCache(Boolean useCache) { this.useCache = useCache; }
}
