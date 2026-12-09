package com.minidmp.sync;

import jakarta.validation.constraints.NotBlank;

import java.util.List;
import java.util.Map;

public class SyncTaskRequest {

    @NotBlank(message = "taskCode 不能为空")
    private String taskCode;

    @NotBlank(message = "taskName 不能为空")
    private String taskName;

    /** 整库批量同步所属批次组（单表任务可为空） */
    private String batchGroup;

    /** INGEST（入仓采集）/ SHARE（数据共享）/ TRANSFER（跨库直传） */
    private String direction = "INGEST";

    @NotBlank(message = "sourceDsCode 不能为空")
    private String sourceDsCode;

    @NotBlank(message = "sourceTable 不能为空")
    private String sourceTable;

    private String whereClause;

    @NotBlank(message = "targetDsCode 不能为空")
    private String targetDsCode;

    @NotBlank(message = "targetTable 不能为空")
    private String targetTable;

    private List<Map<String, Object>> fieldMappings;

    /** FULL / INCREMENTAL / UPSERT */
    private String syncMode = "FULL";

    /** JDBC / ATTACH */
    private String engineMode = "JDBC";

    private String incrementalCol;
    private String primaryKeyCol;
    private String lastWatermark;
    /** 增量水位线回溯窗口秒数（防长事务/时钟漂移漏数，配合 UPSERT 自动去重） */
    private Long watermarkLookbackSec = 0L;
    private Integer batchSize = 2000;
    private String splitPk;
    private Integer parallelism = 4;
    private Long maxRowsPerSec = 0L;
    private Long maxBytesPerSec = 0L;
    private Integer maxSourceConcurrency = 0;
    private Integer maxDirtyRecords = 0;
    private Double maxDirtyRatio = 0.0;
    private Boolean atomicSwap = true;
    private String upsertStrategy = "AUTO";
    /** ADD_COLUMN（自动加列）/ IGNORE（忽略新增列）/ STRICT（严格阻断） */
    private String schemaEvolution = "ADD_COLUMN";
    /** 单分片失败最大退避重试次数（0~5） */
    private Integer maxRetries = 2;
    /** 初始重试退避毫秒数（指数退避） */
    private Long retryBackoffMs = 500L;
    private String cronExpression;
    private Boolean autoLineage = true;
    private Boolean autoMetadata = true;
    private Boolean autoDqc = false;

    public String getTaskCode() { return taskCode; }
    public void setTaskCode(String taskCode) { this.taskCode = taskCode; }

    public String getTaskName() { return taskName; }
    public void setTaskName(String taskName) { this.taskName = taskName; }

    public String getBatchGroup() { return batchGroup; }
    public void setBatchGroup(String batchGroup) { this.batchGroup = batchGroup; }

    public String getDirection() { return direction; }
    public void setDirection(String direction) { this.direction = direction; }

    public String getSourceDsCode() { return sourceDsCode; }
    public void setSourceDsCode(String sourceDsCode) { this.sourceDsCode = sourceDsCode; }

    public String getSourceTable() { return sourceTable; }
    public void setSourceTable(String sourceTable) { this.sourceTable = sourceTable; }

    public String getWhereClause() { return whereClause; }
    public void setWhereClause(String whereClause) { this.whereClause = whereClause; }

    public String getTargetDsCode() { return targetDsCode; }
    public void setTargetDsCode(String targetDsCode) { this.targetDsCode = targetDsCode; }

    public String getTargetTable() { return targetTable; }
    public void setTargetTable(String targetTable) { this.targetTable = targetTable; }

    public List<Map<String, Object>> getFieldMappings() { return fieldMappings; }
    public void setFieldMappings(List<Map<String, Object>> fieldMappings) { this.fieldMappings = fieldMappings; }

    public String getSyncMode() { return syncMode; }
    public void setSyncMode(String syncMode) { this.syncMode = syncMode; }

    public String getEngineMode() { return engineMode; }
    public void setEngineMode(String engineMode) { this.engineMode = engineMode; }

    public String getIncrementalCol() { return incrementalCol; }
    public void setIncrementalCol(String incrementalCol) { this.incrementalCol = incrementalCol; }

    public String getPrimaryKeyCol() { return primaryKeyCol; }
    public void setPrimaryKeyCol(String primaryKeyCol) { this.primaryKeyCol = primaryKeyCol; }

    public String getLastWatermark() { return lastWatermark; }
    public void setLastWatermark(String lastWatermark) { this.lastWatermark = lastWatermark; }

    public Long getWatermarkLookbackSec() { return watermarkLookbackSec; }
    public void setWatermarkLookbackSec(Long watermarkLookbackSec) { this.watermarkLookbackSec = watermarkLookbackSec; }

    public Integer getBatchSize() { return batchSize; }
    public void setBatchSize(Integer batchSize) { this.batchSize = batchSize; }

    public String getSplitPk() { return splitPk; }
    public void setSplitPk(String splitPk) { this.splitPk = splitPk; }

    public Integer getParallelism() { return parallelism; }
    public void setParallelism(Integer parallelism) { this.parallelism = parallelism; }

    public Long getMaxRowsPerSec() { return maxRowsPerSec; }
    public void setMaxRowsPerSec(Long maxRowsPerSec) { this.maxRowsPerSec = maxRowsPerSec; }

    public Long getMaxBytesPerSec() { return maxBytesPerSec; }
    public void setMaxBytesPerSec(Long maxBytesPerSec) { this.maxBytesPerSec = maxBytesPerSec; }

    public Integer getMaxSourceConcurrency() { return maxSourceConcurrency; }
    public void setMaxSourceConcurrency(Integer maxSourceConcurrency) { this.maxSourceConcurrency = maxSourceConcurrency; }

    public Integer getMaxDirtyRecords() { return maxDirtyRecords; }
    public void setMaxDirtyRecords(Integer maxDirtyRecords) { this.maxDirtyRecords = maxDirtyRecords; }

    public Double getMaxDirtyRatio() { return maxDirtyRatio; }
    public void setMaxDirtyRatio(Double maxDirtyRatio) { this.maxDirtyRatio = maxDirtyRatio; }

    public Boolean getAtomicSwap() { return atomicSwap; }
    public void setAtomicSwap(Boolean atomicSwap) { this.atomicSwap = atomicSwap; }

    public String getUpsertStrategy() { return upsertStrategy; }
    public void setUpsertStrategy(String upsertStrategy) { this.upsertStrategy = upsertStrategy; }

    public String getSchemaEvolution() { return schemaEvolution; }
    public void setSchemaEvolution(String schemaEvolution) { this.schemaEvolution = schemaEvolution; }

    public Integer getMaxRetries() { return maxRetries; }
    public void setMaxRetries(Integer maxRetries) { this.maxRetries = maxRetries; }

    public Long getRetryBackoffMs() { return retryBackoffMs; }
    public void setRetryBackoffMs(Long retryBackoffMs) { this.retryBackoffMs = retryBackoffMs; }

    public String getCronExpression() { return cronExpression; }
    public void setCronExpression(String cronExpression) { this.cronExpression = cronExpression; }

    public Boolean getAutoLineage() { return autoLineage; }
    public void setAutoLineage(Boolean autoLineage) { this.autoLineage = autoLineage; }

    public Boolean getAutoMetadata() { return autoMetadata; }
    public void setAutoMetadata(Boolean autoMetadata) { this.autoMetadata = autoMetadata; }

    public Boolean getAutoDqc() { return autoDqc; }
    public void setAutoDqc(Boolean autoDqc) { this.autoDqc = autoDqc; }
}
