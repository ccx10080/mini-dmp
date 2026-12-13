package com.minidmp.semantic.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;
import java.util.Map;

public class MetricQueryRequest {

    @NotBlank(message = "modelCode 不能为空")
    private String modelCode;

    private List<String> metrics = List.of();

    /** M6.3 画布临时计算字段与动态聚合切换（表达式白名单校验） */
    private List<AdHocMetricSpec> adHocMetrics;

    private List<String> dimensions;
    private String startDate;
    private String endDate;

    /** 可选动态相对时间预设：LAST_7D / LAST_30D / WTD / MTD / QTD / YTD / LAST_MONTH */
    private String dateRangePreset;

    /** 可选时间粒度：day / week / month / quarter / year */
    private String timeGranularity;

    /** 可选周期对比：YOY（同比）/ MOM（环比）/ WOW（周环比）/ DOD（日环比） */
    private String compareType;

    /** 兼容旧版简单筛选（key=dim, value=单值或逗号分隔多值） */
    private Map<String, String> filters;

    /** M6.1 复合筛选条件树（支持 AND/OR 嵌套与多操作符） */
    private FilterNode filterTree;

    private List<Map<String, Object>> having;

    /** 兼容旧版单列排序 */
    private String orderBy;
    private String orderDir = "DESC";

    /** M6.1 多列复合排序（优先于 orderBy/orderDir） */
    private List<SortSpec> sorts;

    /** M6.1 透视表真汇总模式（DuckDB GROUPING SETS）：NONE / ROW / COL / BOTH */
    private String pivotTotalMode;
    private List<String> rowDims;
    private List<String> colDims;

    /** M6.1 下推至 SQL 窗口函数的表计算 */
    private List<TableCalcSpec> tableCalcs;

    private Integer limit = 500;
    private Boolean useCache = true;

    public static class AdHocMetricSpec {
        /** 结果列别名（须符合标识符规范） */
        private String code;
        /** 前端展示名称 */
        private String label;
        /** 动态聚合模式：SUM / AVG / COUNT / COUNT_DISTINCT / MAX / MIN（与 field 搭配） */
        private String aggType;
        /** 动态聚合目标字段（维度或主表列名） */
        private String field;
        /** 派生计算表达式（基于当前模型已发布指标的算术组合，如 pay_amount / NULLIF(paid_order_cnt, 0)） */
        private String expr;

        public String getCode() { return code; }
        public void setCode(String code) { this.code = code; }

        public String getLabel() { return label; }
        public void setLabel(String label) { this.label = label; }

        public String getAggType() { return aggType; }
        public void setAggType(String aggType) { this.aggType = aggType; }

        public String getField() { return field; }
        public void setField(String field) { this.field = field; }

        public String getExpr() { return expr; }
        public void setExpr(String expr) { this.expr = expr; }
    }

    public static class FilterNode {
        /** 逻辑组节点：AND / OR；若 children 非空则按逻辑组解析 */
        private String logic;
        private List<FilterNode> children;

        /** 叶子条件节点 */
        private String dim;
        /** 操作符：EQ / NE / IN / NOT_IN / LIKE / NOT_LIKE / BETWEEN / IS_NULL / IS_NOT_NULL / GT / GTE / LT / LTE */
        private String op;
        private List<String> values;

        public String getLogic() { return logic; }
        public void setLogic(String logic) { this.logic = logic; }

        public List<FilterNode> getChildren() { return children; }
        public void setChildren(List<FilterNode> children) { this.children = children; }

        public String getDim() { return dim; }
        public void setDim(String dim) { this.dim = dim; }

        public String getOp() { return op; }
        public void setOp(String op) { this.op = op; }

        public List<String> getValues() { return values; }
        public void setValues(List<String> values) { this.values = values; }
    }

    public static class SortSpec {
        private String field;
        private String dir = "DESC";

        public SortSpec() {}

        public SortSpec(String field, String dir) {
            this.field = field;
            this.dir = dir;
        }

        public String getField() { return field; }
        public void setField(String field) { this.field = field; }

        public String getDir() { return dir; }
        public void setDir(String dir) { this.dir = dir; }
    }

    public static class TableCalcSpec {
        /** RANK / DENSE_RANK / RUNNING_SUM / PCT_OF_TOTAL */
        private String type;
        private String metric;
        private List<String> partitionBy;
        private String orderBy;
        private String orderDir = "DESC";
        private String alias;

        public String getType() { return type; }
        public void setType(String type) { this.type = type; }

        public String getMetric() { return metric; }
        public void setMetric(String metric) { this.metric = metric; }

        public List<String> getPartitionBy() { return partitionBy; }
        public void setPartitionBy(List<String> partitionBy) { this.partitionBy = partitionBy; }

        public String getOrderBy() { return orderBy; }
        public void setOrderBy(String orderBy) { this.orderBy = orderBy; }

        public String getOrderDir() { return orderDir; }
        public void setOrderDir(String orderDir) { this.orderDir = orderDir; }

        public String getAlias() { return alias; }
        public void setAlias(String alias) { this.alias = alias; }
    }

    public String getModelCode() { return modelCode; }
    public void setModelCode(String modelCode) { this.modelCode = modelCode; }

    public List<String> getMetrics() { return metrics; }
    public void setMetrics(List<String> metrics) { this.metrics = metrics; }

    public List<AdHocMetricSpec> getAdHocMetrics() { return adHocMetrics; }
    public void setAdHocMetrics(List<AdHocMetricSpec> adHocMetrics) { this.adHocMetrics = adHocMetrics; }

    public List<String> getDimensions() { return dimensions; }
    public void setDimensions(List<String> dimensions) { this.dimensions = dimensions; }

    public String getStartDate() { return startDate; }
    public void setStartDate(String startDate) { this.startDate = startDate; }

    public String getEndDate() { return endDate; }
    public void setEndDate(String endDate) { this.endDate = endDate; }

    public String getDateRangePreset() { return dateRangePreset; }
    public void setDateRangePreset(String dateRangePreset) { this.dateRangePreset = dateRangePreset; }

    public String getTimeGranularity() { return timeGranularity; }
    public void setTimeGranularity(String timeGranularity) { this.timeGranularity = timeGranularity; }

    public String getCompareType() { return compareType; }
    public void setCompareType(String compareType) { this.compareType = compareType; }

    public Map<String, String> getFilters() { return filters; }
    public void setFilters(Map<String, String> filters) { this.filters = filters; }

    public FilterNode getFilterTree() { return filterTree; }
    public void setFilterTree(FilterNode filterTree) { this.filterTree = filterTree; }

    public List<Map<String, Object>> getHaving() { return having; }
    public void setHaving(List<Map<String, Object>> having) { this.having = having; }

    public String getOrderBy() { return orderBy; }
    public void setOrderBy(String orderBy) { this.orderBy = orderBy; }

    public String getOrderDir() { return orderDir; }
    public void setOrderDir(String orderDir) { this.orderDir = orderDir; }

    public List<SortSpec> getSorts() { return sorts; }
    public void setSorts(List<SortSpec> sorts) { this.sorts = sorts; }

    public String getPivotTotalMode() { return pivotTotalMode; }
    public void setPivotTotalMode(String pivotTotalMode) { this.pivotTotalMode = pivotTotalMode; }

    public List<String> getRowDims() { return rowDims; }
    public void setRowDims(List<String> rowDims) { this.rowDims = rowDims; }

    public List<String> getColDims() { return colDims; }
    public void setColDims(List<String> colDims) { this.colDims = colDims; }

    public List<TableCalcSpec> getTableCalcs() { return tableCalcs; }
    public void setTableCalcs(List<TableCalcSpec> tableCalcs) { this.tableCalcs = tableCalcs; }

    public Integer getLimit() { return limit; }
    public void setLimit(Integer limit) { this.limit = limit; }

    public Boolean getUseCache() { return useCache; }
    public void setUseCache(Boolean useCache) { this.useCache = useCache; }
}
