package com.minidmp.sync;

import jakarta.validation.constraints.NotBlank;

public class SyncRequest {

    @NotBlank(message = "sourceDatasourceCode 不能为空")
    private String sourceDatasourceCode;

    @NotBlank(message = "sourceTable 不能为空")
    private String sourceTable;

    @NotBlank(message = "targetTable 不能为空（例如 ods.ods_orders）")
    private String targetTable;

    /** FULL（全量覆盖）或 INCREMENTAL（按增量列追加） */
    private String syncMode = "FULL";

    /** JDBC（通用批量同步，默认）或 ATTACH（DuckDB 原生扩展直拉） */
    private String engineMode = "JDBC";

    private String incrementalColumn;
    private String lastWatermark;
    private Boolean refreshMetadata = true;

    public String getSourceDatasourceCode() { return sourceDatasourceCode; }
    public void setSourceDatasourceCode(String sourceDatasourceCode) { this.sourceDatasourceCode = sourceDatasourceCode; }

    public String getSourceTable() { return sourceTable; }
    public void setSourceTable(String sourceTable) { this.sourceTable = sourceTable; }

    public String getTargetTable() { return targetTable; }
    public void setTargetTable(String targetTable) { this.targetTable = targetTable; }

    public String getSyncMode() { return syncMode; }
    public void setSyncMode(String syncMode) { this.syncMode = syncMode; }

    public String getEngineMode() { return engineMode; }
    public void setEngineMode(String engineMode) { this.engineMode = engineMode; }

    public String getIncrementalColumn() { return incrementalColumn; }
    public void setIncrementalColumn(String incrementalColumn) { this.incrementalColumn = incrementalColumn; }

    public String getLastWatermark() { return lastWatermark; }
    public void setLastWatermark(String lastWatermark) { this.lastWatermark = lastWatermark; }

    public Boolean getRefreshMetadata() { return refreshMetadata; }
    public void setRefreshMetadata(Boolean refreshMetadata) { this.refreshMetadata = refreshMetadata; }
}
