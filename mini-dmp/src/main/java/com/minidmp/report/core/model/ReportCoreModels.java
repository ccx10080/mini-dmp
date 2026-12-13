package com.minidmp.report.core.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.minidmp.report.dsl.ReportModels.StyleDef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 服务端报表计算微内核的运行时模型（执行上下文、求值单元格、完整矩阵与分页视图）。
 */
public final class ReportCoreModels {

    private ReportCoreModels() {}

    public static class ReportExecContext {
        private String traceId;
        private String reportId;
        private Integer versionNo;
        private String accessMode = "DESIGN_PREVIEW"; // DESIGN_PREVIEW / PUBLISHED_VIEW / EXPORT_XLSX
        private String viewerUserId = "anonymous";
        private String viewerRole = "admin";
        private String viewerRegion;
        private Map<String, Object> resolvedParams = new LinkedHashMap<>();
        private int defaultMaxRows = 50000;
        private int maxEvaluatedCells = 200000;

        public String getTraceId() { return traceId; }
        public void setTraceId(String traceId) { this.traceId = traceId; }
        public String getReportId() { return reportId; }
        public void setReportId(String reportId) { this.reportId = reportId; }
        public Integer getVersionNo() { return versionNo; }
        public void setVersionNo(Integer versionNo) { this.versionNo = versionNo; }
        public String getAccessMode() { return accessMode; }
        public void setAccessMode(String accessMode) { this.accessMode = accessMode; }
        public String getViewerUserId() { return viewerUserId; }
        public void setViewerUserId(String viewerUserId) { this.viewerUserId = viewerUserId; }
        public String getViewerRole() { return viewerRole; }
        public void setViewerRole(String viewerRole) { this.viewerRole = viewerRole; }
        public String getViewerRegion() { return viewerRegion; }
        public void setViewerRegion(String viewerRegion) { this.viewerRegion = viewerRegion; }
        public Map<String, Object> getResolvedParams() { return resolvedParams; }
        public void setResolvedParams(Map<String, Object> resolvedParams) { this.resolvedParams = resolvedParams; }
        public int getDefaultMaxRows() { return defaultMaxRows; }
        public void setDefaultMaxRows(int defaultMaxRows) { this.defaultMaxRows = defaultMaxRows; }
        public int getMaxEvaluatedCells() { return maxEvaluatedCells; }
        public void setMaxEvaluatedCells(int maxEvaluatedCells) { this.maxEvaluatedCells = maxEvaluatedCells; }
    }

    public static class EvaluatedCell {
        private int r;
        private int c;
        private String text = "";
        private Double rawNum;
        private int rowSpan = 1;
        private int colSpan = 1;
        private boolean hidden = false;
        private StyleDef style = new StyleDef();
        private String alertClass = "";
        private Map<String, Object> widgetData;

        public EvaluatedCell() {}

        public EvaluatedCell(int r, int c) {
            this.r = r;
            this.c = c;
            this.style.setAlign("left");
        }

        public EvaluatedCell copyAtRow(int newR) {
            EvaluatedCell copy = new EvaluatedCell(newR, this.c);
            copy.text = this.text;
            copy.rawNum = this.rawNum;
            copy.rowSpan = this.rowSpan;
            copy.colSpan = this.colSpan;
            copy.hidden = this.hidden;
            copy.style = this.style != null ? this.style.copy() : new StyleDef();
            copy.alertClass = this.alertClass;
            copy.widgetData = this.widgetData != null ? new LinkedHashMap<>(this.widgetData) : null;
            return copy;
        }

        public int getR() { return r; }
        public void setR(int r) { this.r = r; }
        public int getC() { return c; }
        public void setC(int c) { this.c = c; }
        public String getText() { return text; }
        public void setText(String text) { this.text = text; }
        public Double getRawNum() { return rawNum; }
        public void setRawNum(Double rawNum) { this.rawNum = rawNum; }
        public int getRowSpan() { return rowSpan; }
        public void setRowSpan(int rowSpan) { this.rowSpan = rowSpan; }
        public int getColSpan() { return colSpan; }
        public void setColSpan(int colSpan) { this.colSpan = colSpan; }
        public boolean isHidden() { return hidden; }
        public void setHidden(boolean hidden) { this.hidden = hidden; }
        public StyleDef getStyle() { return style; }
        public void setStyle(StyleDef style) { this.style = style; }
        public String getAlertClass() { return alertClass; }
        public void setAlertClass(String alertClass) { this.alertClass = alertClass; }
        public Map<String, Object> getWidgetData() { return widgetData; }
        public void setWidgetData(Map<String, Object> widgetData) { this.widgetData = widgetData; }
    }

    public static class EvaluatedGrid {
        private String sheetId = "sheet_1";
        private String sheetName = "Sheet1";
        private int totalRows;
        private int totalCols;
        private int freezeRows;
        private int freezeCols;
        private Map<String, Integer> colWidths = new LinkedHashMap<>();
        private List<List<EvaluatedCell>> rows = new ArrayList<>();
        private boolean truncated = false;
        private Map<String, Object> datasetStats = new LinkedHashMap<>();
        @JsonIgnore
        private Map<String, List<Double>> tplCoordNums = new LinkedHashMap<>();

        public String getSheetId() { return sheetId; }
        public void setSheetId(String sheetId) { this.sheetId = sheetId; }
        public String getSheetName() { return sheetName; }
        public void setSheetName(String sheetName) { this.sheetName = sheetName; }
        public int getTotalRows() { return totalRows; }
        public void setTotalRows(int totalRows) { this.totalRows = totalRows; }
        public int getTotalCols() { return totalCols; }
        public void setTotalCols(int totalCols) { this.totalCols = totalCols; }
        public int getFreezeRows() { return freezeRows; }
        public void setFreezeRows(int freezeRows) { this.freezeRows = freezeRows; }
        public int getFreezeCols() { return freezeCols; }
        public void setFreezeCols(int freezeCols) { this.freezeCols = freezeCols; }
        public Map<String, Integer> getColWidths() { return colWidths; }
        public void setColWidths(Map<String, Integer> colWidths) { this.colWidths = colWidths; }
        public List<List<EvaluatedCell>> getRows() { return rows; }
        public void setRows(List<List<EvaluatedCell>> rows) { this.rows = rows; }
        public boolean isTruncated() { return truncated; }
        public void setTruncated(boolean truncated) { this.truncated = truncated; }
        public Map<String, Object> getDatasetStats() { return datasetStats; }
        public void setDatasetStats(Map<String, Object> datasetStats) { this.datasetStats = datasetStats; }
        public Map<String, List<Double>> getTplCoordNums() { return tplCoordNums; }
        public void setTplCoordNums(Map<String, List<Double>> tplCoordNums) { this.tplCoordNums = tplCoordNums; }
    }

    public static class EvaluatedGridPage {
        private int sheetIndex;
        private String sheetName;
        private List<Map<String, Object>> sheets = new ArrayList<>();
        private int pageNo;
        private int pageSize;
        private int totalRows;
        private int totalCols;
        private int totalPages;
        private int freezeRows;
        private int freezeCols;
        private boolean truncated;
        private long durationMs;
        private String traceId;
        private Map<String, Object> resolvedParams = new LinkedHashMap<>();
        private Map<String, Object> datasetStats = new LinkedHashMap<>();
        private List<List<EvaluatedCell>> rows = new ArrayList<>();

        public int getSheetIndex() { return sheetIndex; }
        public void setSheetIndex(int sheetIndex) { this.sheetIndex = sheetIndex; }
        public List<Map<String, Object>> getSheets() { return sheets; }
        public void setSheets(List<Map<String, Object>> sheets) { this.sheets = sheets; }

        public String getSheetName() { return sheetName; }
        public void setSheetName(String sheetName) { this.sheetName = sheetName; }
        public int getPageNo() { return pageNo; }
        public void setPageNo(int pageNo) { this.pageNo = pageNo; }
        public int getPageSize() { return pageSize; }
        public void setPageSize(int pageSize) { this.pageSize = pageSize; }
        public int getTotalRows() { return totalRows; }
        public void setTotalRows(int totalRows) { this.totalRows = totalRows; }
        public int getTotalCols() { return totalCols; }
        public void setTotalCols(int totalCols) { this.totalCols = totalCols; }
        public int getTotalPages() { return totalPages; }
        public void setTotalPages(int totalPages) { this.totalPages = totalPages; }
        public int getFreezeRows() { return freezeRows; }
        public void setFreezeRows(int freezeRows) { this.freezeRows = freezeRows; }
        public int getFreezeCols() { return freezeCols; }
        public void setFreezeCols(int freezeCols) { this.freezeCols = freezeCols; }
        public boolean isTruncated() { return truncated; }
        public void setTruncated(boolean truncated) { this.truncated = truncated; }
        public long getDurationMs() { return durationMs; }
        public void setDurationMs(long durationMs) { this.durationMs = durationMs; }
        public String getTraceId() { return traceId; }
        public void setTraceId(String traceId) { this.traceId = traceId; }
        public Map<String, Object> getResolvedParams() { return resolvedParams; }
        public void setResolvedParams(Map<String, Object> resolvedParams) { this.resolvedParams = resolvedParams; }
        public Map<String, Object> getDatasetStats() { return datasetStats; }
        public void setDatasetStats(Map<String, Object> datasetStats) { this.datasetStats = datasetStats; }
        public List<List<EvaluatedCell>> getRows() { return rows; }
        public void setRows(List<List<EvaluatedCell>> rows) { this.rows = rows; }
    }
}
