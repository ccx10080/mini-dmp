package com.minidmp.sync;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

/**
 * 整库批量同步向导请求体：支持多表勾选、统一命名规则、逐表主键/增量列覆盖以及一键批量生成与执行。
 */
public class BatchSyncTaskRequest {

    /** 批次组编码（留空自动生成，用于任务分组管理与整组批量执行） */
    private String batchGroup;

    /** INGEST（入仓采集）/ SHARE（数据共享）/ TRANSFER（跨库直传） */
    private String direction = "INGEST";

    @NotBlank(message = "sourceDsCode 不能为空")
    private String sourceDsCode;

    @NotBlank(message = "targetDsCode 不能为空")
    private String targetDsCode;

    /** 目标端 Schema（可选，如 ods） */
    private String targetSchema;

    /** 目标表前缀（可选，如 ods_） */
    private String targetTablePrefix;

    /** 目标表后缀（可选，如 _snap） */
    private String targetTableSuffix;

    /** 任务编码前缀（可选，默认按 direction 自动生成） */
    private String taskCodePrefix;

    /** 默认写入模式：FULL / INCREMENTAL / UPSERT */
    private String syncMode = "FULL";

    /** 默认执行引擎：JDBC / ATTACH */
    private String engineMode = "JDBC";

    private Integer batchSize = 2000;
    private Long watermarkLookbackSec = 0L;
    private Integer parallelism = 4;
    private Long maxRowsPerSec = 0L;
    private Long maxBytesPerSec = 0L;
    private Integer maxSourceConcurrency = 0;
    private Integer maxDirtyRecords = 0;
    private Double maxDirtyRatio = 0.0;
    private Boolean atomicSwap = true;
    private String upsertStrategy = "AUTO";
    private String schemaEvolution = "ADD_COLUMN";
    private Integer maxRetries = 2;
    private Long retryBackoffMs = 500L;
    private String cronExpression;
    private Boolean autoLineage = true;
    private Boolean autoMetadata = true;
    private Boolean autoDqc = false;

    /** 同名 taskCode 已存在时是否覆盖更新（默认 true；false 则跳过） */
    private Boolean overwriteExisting = true;

    /** 批量创建完成后是否立即触发整组执行 */
    private Boolean runImmediately = false;

    /** 批量执行时的表级并发度（默认 2，最大 4） */
    private Integer concurrency = 2;

    @NotEmpty(message = "至少选择一张源表")
    private List<TableSpec> tables;

    public static class TableSpec {
        private String sourceTable;
        private String targetTable;
        private String taskCode;
        private String taskName;
        private String syncMode;
        private String primaryKeyCol;
        private String incrementalCol;
        private String splitPk;
        private String whereClause;

        public String getSourceTable() { return sourceTable; }
        public void setSourceTable(String sourceTable) { this.sourceTable = sourceTable; }

        public String getTargetTable() { return targetTable; }
        public void setTargetTable(String targetTable) { this.targetTable = targetTable; }

        public String getTaskCode() { return taskCode; }
        public void setTaskCode(String taskCode) { this.taskCode = taskCode; }

        public String getTaskName() { return taskName; }
        public void setTaskName(String taskName) { this.taskName = taskName; }

        public String getSyncMode() { return syncMode; }
        public void setSyncMode(String syncMode) { this.syncMode = syncMode; }

        public String getPrimaryKeyCol() { return primaryKeyCol; }
        public void setPrimaryKeyCol(String primaryKeyCol) { this.primaryKeyCol = primaryKeyCol; }

        public String getIncrementalCol() { return incrementalCol; }
        public void setIncrementalCol(String incrementalCol) { this.incrementalCol = incrementalCol; }

        public String getSplitPk() { return splitPk; }
        public void setSplitPk(String splitPk) { this.splitPk = splitPk; }

        public String getWhereClause() { return whereClause; }
        public void setWhereClause(String whereClause) { this.whereClause = whereClause; }
    }

    public String getBatchGroup() { return batchGroup; }
    public void setBatchGroup(String batchGroup) { this.batchGroup = batchGroup; }

    public String getDirection() { return direction; }
    public void setDirection(String direction) { this.direction = direction; }

    public String getSourceDsCode() { return sourceDsCode; }
    public void setSourceDsCode(String sourceDsCode) { this.sourceDsCode = sourceDsCode; }

    public String getTargetDsCode() { return targetDsCode; }
    public void setTargetDsCode(String targetDsCode) { this.targetDsCode = targetDsCode; }

    public String getTargetSchema() { return targetSchema; }
    public void setTargetSchema(String targetSchema) { this.targetSchema = targetSchema; }

    public String getTargetTablePrefix() { return targetTablePrefix; }
    public void setTargetTablePrefix(String targetTablePrefix) { this.targetTablePrefix = targetTablePrefix; }

    public String getTargetTableSuffix() { return targetTableSuffix; }
    public void setTargetTableSuffix(String targetTableSuffix) { this.targetTableSuffix = targetTableSuffix; }

    public String getTaskCodePrefix() { return taskCodePrefix; }
    public void setTaskCodePrefix(String taskCodePrefix) { this.taskCodePrefix = taskCodePrefix; }

    public String getSyncMode() { return syncMode; }
    public void setSyncMode(String syncMode) { this.syncMode = syncMode; }

    public String getEngineMode() { return engineMode; }
    public void setEngineMode(String engineMode) { this.engineMode = engineMode; }

    public Integer getBatchSize() { return batchSize; }
    public void setBatchSize(Integer batchSize) { this.batchSize = batchSize; }

    public Long getWatermarkLookbackSec() { return watermarkLookbackSec; }
    public void setWatermarkLookbackSec(Long watermarkLookbackSec) { this.watermarkLookbackSec = watermarkLookbackSec; }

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

    public Boolean getOverwriteExisting() { return overwriteExisting; }
    public void setOverwriteExisting(Boolean overwriteExisting) { this.overwriteExisting = overwriteExisting; }

    public Boolean getRunImmediately() { return runImmediately; }
    public void setRunImmediately(Boolean runImmediately) { this.runImmediately = runImmediately; }

    public Integer getConcurrency() { return concurrency; }
    public void setConcurrency(Integer concurrency) { this.concurrency = concurrency; }

    public List<TableSpec> getTables() { return tables; }
    public void setTables(List<TableSpec> tables) { this.tables = tables; }
}
