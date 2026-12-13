package com.minidmp.report.dsl;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * mini-dmp 中国式报表标准协议模型（ReportSpec v1）。
 * 前后端通信、数据库持久化与不可变发布快照共用此套 DSL 模型。
 */
public final class ReportModels {

    private ReportModels() {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ReportSpec {
        private String specVersion = "1.0";
        private ReportMeta meta = new ReportMeta();
        private List<ParamDef> params = new ArrayList<>();
        private List<DatasetDef> datasets = new ArrayList<>();
        private Map<String, StyleDef> styles = new LinkedHashMap<>();
        private List<SheetSpec> sheets = new ArrayList<>();
        private List<AlertRuleDef> alerts = new ArrayList<>();
        private PrintConfigDef printConfig = new PrintConfigDef();

        public String getSpecVersion() { return specVersion; }
        public void setSpecVersion(String specVersion) { this.specVersion = specVersion; }
        public ReportMeta getMeta() { return meta; }
        public void setMeta(ReportMeta meta) { this.meta = meta; }
        public List<ParamDef> getParams() { return params; }
        public void setParams(List<ParamDef> params) { this.params = params; }
        public List<DatasetDef> getDatasets() { return datasets; }
        public void setDatasets(List<DatasetDef> datasets) { this.datasets = datasets; }
        public Map<String, StyleDef> getStyles() { return styles; }
        public void setStyles(Map<String, StyleDef> styles) { this.styles = styles; }
        public List<SheetSpec> getSheets() { return sheets; }
        public void setSheets(List<SheetSpec> sheets) { this.sheets = sheets; }
        public List<AlertRuleDef> getAlerts() { return alerts; }
        public void setAlerts(List<AlertRuleDef> alerts) { this.alerts = alerts; }
        public PrintConfigDef getPrintConfig() { return printConfig; }
        public void setPrintConfig(PrintConfigDef printConfig) { this.printConfig = printConfig; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ReportMeta {
        private String title = "未命名报表";
        private String orgName = "mini-dmp 经营分析中心";
        private String periodLabel = "";
        private String description = "";
        private List<String> tags = new ArrayList<>();

        public String getTitle() { return title; }
        public void setTitle(String title) { this.title = title; }
        public String getOrgName() { return orgName; }
        public void setOrgName(String orgName) { this.orgName = orgName; }
        public String getPeriodLabel() { return periodLabel; }
        public void setPeriodLabel(String periodLabel) { this.periodLabel = periodLabel; }
        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }
        public List<String> getTags() { return tags; }
        public void setTags(List<String> tags) { this.tags = tags; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ParamDef {
        private String name;
        private String label;
        private String dataType = "STRING";      // STRING / NUMBER / DATE / STRING_ARRAY
        private String widget = "INPUT";         // INPUT / SELECT / MULTI_SELECT / DATE_PICKER / MONTH_PICKER
        private boolean required = false;
        private String defaultValueExpr = "";
        private List<String> staticOptions = new ArrayList<>();
        private Map<String, Object> optionsSource;

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getLabel() { return label; }
        public void setLabel(String label) { this.label = label; }
        public String getDataType() { return dataType; }
        public void setDataType(String dataType) { this.dataType = dataType; }
        public String getWidget() { return widget; }
        public void setWidget(String widget) { this.widget = widget; }
        public boolean isRequired() { return required; }
        public void setRequired(boolean required) { this.required = required; }
        public String getDefaultValueExpr() { return defaultValueExpr; }
        public void setDefaultValueExpr(String defaultValueExpr) { this.defaultValueExpr = defaultValueExpr; }
        public List<String> getStaticOptions() { return staticOptions; }
        public void setStaticOptions(List<String> staticOptions) { this.staticOptions = staticOptions; }
        public Map<String, Object> getOptionsSource() { return optionsSource; }
        public void setOptionsSource(Map<String, Object> optionsSource) { this.optionsSource = optionsSource; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DatasetDef {
        private String id = "ds1";
        private String name = "主数据集";
        private String provider = "SEMANTIC";    // SEMANTIC / SQL / API / BEAN
        // SEMANTIC 模式字段
        private String modelCode;
        private List<String> dimensions = new ArrayList<>();
        private List<String> metrics = new ArrayList<>();
        private String startDateParam;
        private String endDateParam;
        private List<FilterBinding> filters = new ArrayList<>();
        // SQL 模式字段
        private String dsCode = "ds_local_duckdb";
        private String sql;
        private int maxRows = 50000;

        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
        public String getModelCode() { return modelCode; }
        public void setModelCode(String modelCode) { this.modelCode = modelCode; }
        public List<String> getDimensions() { return dimensions; }
        public void setDimensions(List<String> dimensions) { this.dimensions = dimensions; }
        public List<String> getMetrics() { return metrics; }
        public void setMetrics(List<String> metrics) { this.metrics = metrics; }
        public String getStartDateParam() { return startDateParam; }
        public void setStartDateParam(String startDateParam) { this.startDateParam = startDateParam; }
        public String getEndDateParam() { return endDateParam; }
        public void setEndDateParam(String endDateParam) { this.endDateParam = endDateParam; }
        public List<FilterBinding> getFilters() { return filters; }
        public void setFilters(List<FilterBinding> filters) { this.filters = filters; }
        public String getDsCode() { return dsCode; }
        public void setDsCode(String dsCode) { this.dsCode = dsCode; }
        public String getSql() { return sql; }
        public void setSql(String sql) { this.sql = sql; }
        public int getMaxRows() { return maxRows; }
        public void setMaxRows(int maxRows) { this.maxRows = maxRows; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class FilterBinding {
        private String field;
        private String op = "EQ";
        private String paramRef;
        private String staticValue;
        private boolean ignoreIfEmpty = true;

        public String getField() { return field; }
        public void setField(String field) { this.field = field; }
        public String getOp() { return op; }
        public void setOp(String op) { this.op = op; }
        public String getParamRef() { return paramRef; }
        public void setParamRef(String paramRef) { this.paramRef = paramRef; }
        public String getStaticValue() { return staticValue; }
        public void setStaticValue(String staticValue) { this.staticValue = staticValue; }
        public boolean isIgnoreIfEmpty() { return ignoreIfEmpty; }
        public void setIgnoreIfEmpty(boolean ignoreIfEmpty) { this.ignoreIfEmpty = ignoreIfEmpty; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SheetSpec {
        private String sheetId = "sheet_1";
        private String name = "Sheet1";
        private int rows = 6;
        private int cols = 6;
        private int freezeRows = 0;
        private int freezeCols = 0;
        private Map<String, Integer> colWidths = new LinkedHashMap<>();
        private Map<String, Integer> rowHeights = new LinkedHashMap<>();
        private List<MergeRegion> merges = new ArrayList<>();
        private Map<String, CellSpec> cells = new LinkedHashMap<>();

        public String getSheetId() { return sheetId; }
        public void setSheetId(String sheetId) { this.sheetId = sheetId; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public int getRows() { return rows; }
        public void setRows(int rows) { this.rows = rows; }
        public int getCols() { return cols; }
        public void setCols(int cols) { this.cols = cols; }
        public int getFreezeRows() { return freezeRows; }
        public void setFreezeRows(int freezeRows) { this.freezeRows = freezeRows; }
        public int getFreezeCols() { return freezeCols; }
        public void setFreezeCols(int freezeCols) { this.freezeCols = freezeCols; }
        public Map<String, Integer> getColWidths() { return colWidths; }
        public void setColWidths(Map<String, Integer> colWidths) { this.colWidths = colWidths; }
        public Map<String, Integer> getRowHeights() { return rowHeights; }
        public void setRowHeights(Map<String, Integer> rowHeights) { this.rowHeights = rowHeights; }
        public List<MergeRegion> getMerges() { return merges; }
        public void setMerges(List<MergeRegion> merges) { this.merges = merges; }
        public Map<String, CellSpec> getCells() { return cells; }
        public void setCells(Map<String, CellSpec> cells) { this.cells = cells; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class MergeRegion {
        private int r;
        private int c;
        private int rowSpan = 1;
        private int colSpan = 1;

        public MergeRegion() {}
        public MergeRegion(int r, int c, int rowSpan, int colSpan) {
            this.r = r; this.c = c; this.rowSpan = rowSpan; this.colSpan = colSpan;
        }
        public int getR() { return r; }
        public void setR(int r) { this.r = r; }
        public int getC() { return c; }
        public void setC(int c) { this.c = c; }
        public int getRowSpan() { return rowSpan; }
        public void setRowSpan(int rowSpan) { this.rowSpan = rowSpan; }
        public int getColSpan() { return colSpan; }
        public void setColSpan(int colSpan) { this.colSpan = colSpan; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class CellSpec {
        private String value = "";
        private int rowSpan = 1;
        private int colSpan = 1;
        private boolean hidden = false;
        private String expand = "NONE";          // NONE / DOWN / RIGHT
        private boolean mergeSame = false;
        private String agg = "SUM";              // SUM / AVG / COUNT / MAX / MIN / FIRST
        private ParentRef leftParent;
        private ParentRef topParent;
        private List<DatasetJoin> datasetJoin;
        private String styleId;
        private StyleDef style;                  // 内联样式（覆盖 styleId）
        private List<String> alertIds;
        private CellAlertInline alert;           // 兼容双阈值快捷预警
        private Map<String, Object> widget;
        private Map<String, Object> drill;

        public String getValue() { return value; }
        public void setValue(String value) { this.value = value; }
        public int getRowSpan() { return rowSpan; }
        public void setRowSpan(int rowSpan) { this.rowSpan = rowSpan; }
        public int getColSpan() { return colSpan; }
        public void setColSpan(int colSpan) { this.colSpan = colSpan; }
        public boolean isHidden() { return hidden; }
        public void setHidden(boolean hidden) { this.hidden = hidden; }
        public String getExpand() { return expand; }
        public void setExpand(String expand) { this.expand = expand; }
        public boolean isMergeSame() { return mergeSame; }
        public void setMergeSame(boolean mergeSame) { this.mergeSame = mergeSame; }
        public String getAgg() { return agg; }
        public void setAgg(String agg) { this.agg = agg; }
        public ParentRef getLeftParent() { return leftParent; }
        public void setLeftParent(ParentRef leftParent) { this.leftParent = leftParent; }
        public ParentRef getTopParent() { return topParent; }
        public void setTopParent(ParentRef topParent) { this.topParent = topParent; }
        public List<DatasetJoin> getDatasetJoin() { return datasetJoin; }
        public void setDatasetJoin(List<DatasetJoin> datasetJoin) { this.datasetJoin = datasetJoin; }
        public String getStyleId() { return styleId; }
        public void setStyleId(String styleId) { this.styleId = styleId; }
        public StyleDef getStyle() { return style; }
        public void setStyle(StyleDef style) { this.style = style; }
        public List<String> getAlertIds() { return alertIds; }
        public void setAlertIds(List<String> alertIds) { this.alertIds = alertIds; }
        public CellAlertInline getAlert() { return alert; }
        public void setAlert(CellAlertInline alert) { this.alert = alert; }
        public Map<String, Object> getWidget() { return widget; }
        public void setWidget(Map<String, Object> widget) { this.widget = widget; }
        public Map<String, Object> getDrill() { return drill; }
        public void setDrill(Map<String, Object> drill) { this.drill = drill; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ParentRef {
        private String mode = "AUTO"; // AUTO / NONE / COORD
        private String ref;

        public ParentRef() {}
        public ParentRef(String mode, String ref) { this.mode = mode; this.ref = ref; }
        public String getMode() { return mode; }
        public void setMode(String mode) { this.mode = mode; }
        public String getRef() { return ref; }
        public void setRef(String ref) { this.ref = ref; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DatasetJoin {
        private String targetField;
        private String parentField;

        public String getTargetField() { return targetField; }
        public void setTargetField(String targetField) { this.targetField = targetField; }
        public String getParentField() { return parentField; }
        public void setParentField(String parentField) { this.parentField = parentField; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class CellAlertInline {
        private boolean enabled = false;
        private Double lowThreshold;
        private Double highThreshold;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public Double getLowThreshold() { return lowThreshold; }
        public void setLowThreshold(Double lowThreshold) { this.lowThreshold = lowThreshold; }
        public Double getHighThreshold() { return highThreshold; }
        public void setHighThreshold(Double highThreshold) { this.highThreshold = highThreshold; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class StyleDef {
        private Boolean bold;
        private String align;        // left / center / right
        private String bg;
        private String color;
        private Integer fontSize;
        private String format;       // general / number / currency / percent
        private Boolean diagonal;

        public StyleDef copy() {
            StyleDef s = new StyleDef();
            s.bold = this.bold;
            s.align = this.align;
            s.bg = this.bg;
            s.color = this.color;
            s.fontSize = this.fontSize;
            s.format = this.format;
            s.diagonal = this.diagonal;
            return s;
        }

        public void mergeFrom(StyleDef other) {
            if (other == null) return;
            if (other.bold != null) this.bold = other.bold;
            if (other.align != null) this.align = other.align;
            if (other.bg != null) this.bg = other.bg;
            if (other.color != null) this.color = other.color;
            if (other.fontSize != null) this.fontSize = other.fontSize;
            if (other.format != null) this.format = other.format;
            if (other.diagonal != null) this.diagonal = other.diagonal;
        }

        public Boolean getBold() { return bold; }
        public void setBold(Boolean bold) { this.bold = bold; }
        public String getAlign() { return align; }
        public void setAlign(String align) { this.align = align; }
        public String getBg() { return bg; }
        public void setBg(String bg) { this.bg = bg; }
        public String getColor() { return color; }
        public void setColor(String color) { this.color = color; }
        public Integer getFontSize() { return fontSize; }
        public void setFontSize(Integer fontSize) { this.fontSize = fontSize; }
        public String getFormat() { return format; }
        public void setFormat(String format) { this.format = format; }
        public Boolean getDiagonal() { return diagonal; }
        public void setDiagonal(Boolean diagonal) { this.diagonal = diagonal; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class AlertRuleDef {
        private String id;
        private List<AlertCondition> rules = new ArrayList<>();

        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public List<AlertCondition> getRules() { return rules; }
        public void setRules(List<AlertCondition> rules) { this.rules = rules; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class AlertCondition {
        private String op;       // LT / LTE / GT / GTE / EQ
        private Double threshold;
        private String bg;
        private String color;
        private String alertClass;

        public String getOp() { return op; }
        public void setOp(String op) { this.op = op; }
        public Double getThreshold() { return threshold; }
        public void setThreshold(Double threshold) { this.threshold = threshold; }
        public String getBg() { return bg; }
        public void setBg(String bg) { this.bg = bg; }
        public String getColor() { return color; }
        public void setColor(String color) { this.color = color; }
        public String getAlertClass() { return alertClass; }
        public void setAlertClass(String alertClass) { this.alertClass = alertClass; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class PrintConfigDef {
        private String orientation = "LANDSCAPE";
        private String paperSize = "A4";
        private List<Integer> repeatHeaderRows = new ArrayList<>();
        private String watermarkExpr = "";

        public String getOrientation() { return orientation; }
        public void setOrientation(String orientation) { this.orientation = orientation; }
        public String getPaperSize() { return paperSize; }
        public void setPaperSize(String paperSize) { this.paperSize = paperSize; }
        public List<Integer> getRepeatHeaderRows() { return repeatHeaderRows; }
        public void setRepeatHeaderRows(List<Integer> repeatHeaderRows) { this.repeatHeaderRows = repeatHeaderRows; }
        public String getWatermarkExpr() { return watermarkExpr; }
        public void setWatermarkExpr(String watermarkExpr) { this.watermarkExpr = watermarkExpr; }
    }
}
