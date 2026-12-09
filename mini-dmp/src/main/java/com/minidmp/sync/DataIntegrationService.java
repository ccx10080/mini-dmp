package com.minidmp.sync;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.common.DmpExecutorPools;
import com.minidmp.datasource.DatasourceService;
import com.minidmp.datasource.model.DatasourceConfig;
import com.minidmp.governance.DqcRuleEngine;
import com.minidmp.governance.LineageParserService;
import com.minidmp.metadata.MetadataCollectorService;
import com.minidmp.scheduler.AlertNotificationService;
import com.minidmp.scheduler.JobScheduleRequest;
import com.minidmp.scheduler.JobSchedulerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 统一数据集成服务：接入 HighSpeedSyncEngine（DataX 级流式分片 + DuckDBAppender + 外部库并发重写），
 * 支持入仓采集（INGEST）、数据共享导出（SHARE）、跨库直传（TRANSFER）以及整库批量同步向导。
 */
@Service
public class DataIntegrationService {

    private static final Logger log = LoggerFactory.getLogger(DataIntegrationService.class);
    private static final Set<String> IGNORED_SCHEMAS = Set.of("information_schema", "pg_catalog", "mysql", "performance_schema", "sys");

    private final JdbcTemplate metaJdbc;
    private final ObjectMapper objectMapper;
    private final DatasourceService datasourceService;
    private final HighSpeedSyncEngine highSpeedSyncEngine;
    private final LineageParserService lineageParserService;
    private final MetadataCollectorService metadataCollectorService;
    private final JobSchedulerService jobSchedulerService;
    private final DqcRuleEngine dqcRuleEngine;
    private final AlertNotificationService alertNotificationService;

    public DataIntegrationService(JdbcTemplate metaJdbc,
                                  ObjectMapper objectMapper,
                                  DatasourceService datasourceService,
                                  HighSpeedSyncEngine highSpeedSyncEngine,
                                  LineageParserService lineageParserService,
                                  MetadataCollectorService metadataCollectorService,
                                  JobSchedulerService jobSchedulerService) {
        this(metaJdbc, objectMapper, datasourceService, highSpeedSyncEngine,
                lineageParserService, metadataCollectorService, jobSchedulerService, null, null);
    }

    @Autowired
    public DataIntegrationService(JdbcTemplate metaJdbc,
                                  ObjectMapper objectMapper,
                                  DatasourceService datasourceService,
                                  HighSpeedSyncEngine highSpeedSyncEngine,
                                  LineageParserService lineageParserService,
                                  MetadataCollectorService metadataCollectorService,
                                  JobSchedulerService jobSchedulerService,
                                  DqcRuleEngine dqcRuleEngine,
                                  AlertNotificationService alertNotificationService) {
        this.metaJdbc = metaJdbc;
        this.objectMapper = objectMapper;
        this.datasourceService = datasourceService;
        this.highSpeedSyncEngine = highSpeedSyncEngine;
        this.lineageParserService = lineageParserService;
        this.metadataCollectorService = metadataCollectorService;
        this.jobSchedulerService = jobSchedulerService;
        this.dqcRuleEngine = dqcRuleEngine;
        this.alertNotificationService = alertNotificationService;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void initAndSeed() {
        // 兼容老 H2 数据库文件，自动补齐新增列与脏数据审计表（无需删库）
        try {
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS batch_group VARCHAR(64)");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS split_pk VARCHAR(64)");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS parallelism INT NOT NULL DEFAULT 4");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS max_rows_per_sec BIGINT NOT NULL DEFAULT 0");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS max_bytes_per_sec BIGINT NOT NULL DEFAULT 0");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS max_source_concurrency INT NOT NULL DEFAULT 0");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS max_dirty_records INT NOT NULL DEFAULT 0");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS max_dirty_ratio DOUBLE NOT NULL DEFAULT 0.0");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS atomic_swap BOOLEAN NOT NULL DEFAULT TRUE");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS upsert_strategy VARCHAR(24) NOT NULL DEFAULT 'AUTO'");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS schema_evolution VARCHAR(24) NOT NULL DEFAULT 'ADD_COLUMN'");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS watermark_lookback_sec BIGINT NOT NULL DEFAULT 0");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS max_retries INT NOT NULL DEFAULT 2");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS retry_backoff_ms BIGINT NOT NULL DEFAULT 500");
            metaJdbc.execute("ALTER TABLE dmp_sync_execution_log ADD COLUMN IF NOT EXISTS run_id VARCHAR(64)");
            metaJdbc.execute("ALTER TABLE dmp_sync_execution_log ADD COLUMN IF NOT EXISTS dirty_rows BIGINT NOT NULL DEFAULT 0");
            metaJdbc.execute("ALTER TABLE dmp_sync_execution_log ADD COLUMN IF NOT EXISTS write_strategy VARCHAR(64)");
            metaJdbc.execute("ALTER TABLE dmp_sync_execution_log ADD COLUMN IF NOT EXISTS evolved_columns TEXT");
            metaJdbc.execute("ALTER TABLE dmp_sync_execution_log ADD COLUMN IF NOT EXISTS retry_count INT NOT NULL DEFAULT 0");
            metaJdbc.execute("ALTER TABLE dmp_sync_execution_log ADD COLUMN IF NOT EXISTS resumed_from_run_id VARCHAR(64)");
            metaJdbc.execute("""
                    CREATE TABLE IF NOT EXISTS dmp_sync_dirty_record (
                        id              BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                        run_id          VARCHAR(64) NOT NULL,
                        task_code       VARCHAR(64) NOT NULL,
                        source_table    VARCHAR(128),
                        target_table    VARCHAR(128),
                        row_index       BIGINT NOT NULL DEFAULT 0,
                        error_reason    VARCHAR(512),
                        row_json        TEXT,
                        created_at      TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
                    )
                    """);
            metaJdbc.execute("""
                    CREATE TABLE IF NOT EXISTS dmp_sync_shard_checkpoint (
                        id              BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                        run_id          VARCHAR(64) NOT NULL,
                        task_code       VARCHAR(64) NOT NULL,
                        shard_index     INT NOT NULL,
                        shard_total     INT NOT NULL DEFAULT 1,
                        range_low       BIGINT,
                        range_high      BIGINT,
                        shard_sql       TEXT NOT NULL,
                        status          VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                        read_rows       BIGINT NOT NULL DEFAULT 0,
                        written_rows    BIGINT NOT NULL DEFAULT 0,
                        dirty_rows      BIGINT NOT NULL DEFAULT 0,
                        retry_count     INT NOT NULL DEFAULT 0,
                        error_message   VARCHAR(512),
                        updated_at      TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        CONSTRAINT uk_sync_shard_ckpt UNIQUE (run_id, shard_index)
                    )
                    """);
        } catch (Exception e) {
            log.debug("Column migration check: {}", e.getMessage());
        }
        try {
            Long cnt = metaJdbc.queryForObject("SELECT COUNT(*) FROM dmp_sync_task", Long.class);
            if (cnt != null && cnt == 0) {
                SyncTaskRequest ingest = new SyncTaskRequest();
                ingest.setTaskCode("ingest_order_ods");
                ingest.setTaskName("交易订单入仓采集（示例）");
                ingest.setDirection("INGEST");
                ingest.setSourceDsCode("ds_local_duckdb");
                ingest.setSourceTable("dwd.dwd_trade_order_detail");
                ingest.setTargetDsCode("ds_local_duckdb");
                ingest.setTargetTable("ods.ods_order_snapshot");
                ingest.setSyncMode("UPSERT");
                ingest.setPrimaryKeyCol("order_id");
                ingest.setIncrementalCol("pay_date");
                ingest.setBatchSize(2000);
                ingest.setParallelism(4);
                saveTask(ingest);

                SyncTaskRequest share = new SyncTaskRequest();
                share.setTaskCode("share_trade_summary");
                share.setTaskName("交易日汇总共享表（示例）");
                share.setDirection("SHARE");
                share.setSourceDsCode("ds_local_duckdb");
                share.setSourceTable("dws.dws_trade_order_1d");
                share.setTargetDsCode("ds_local_duckdb");
                share.setTargetTable("ods.share_trade_region_rpt");
                share.setSyncMode("FULL");
                share.setBatchSize(2000);
                share.setParallelism(4);
                saveTask(share);
            }
        } catch (Exception e) {
            log.warn("Skipped default integration task seed: {}", e.getMessage());
        }
    }

    public List<Map<String, Object>> listTasks(String direction) {
        return listTasks(direction, null);
    }

    public List<Map<String, Object>> listTasks(String direction, String batchGroup) {
        StringBuilder sql = new StringBuilder("SELECT * FROM dmp_sync_task WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (direction != null && !direction.isBlank() && !"ALL".equalsIgnoreCase(direction)) {
            sql.append("AND direction = ? ");
            args.add(direction.trim().toUpperCase());
        }
        if (batchGroup != null && !batchGroup.isBlank()) {
            sql.append("AND batch_group = ? ");
            args.add(batchGroup.trim());
        }
        sql.append("ORDER BY id DESC");
        List<Map<String, Object>> rows = metaJdbc.queryForList(sql.toString(), args.toArray());
        return rows.stream().map(this::enrichTaskRow).toList();
    }

    public Map<String, Object> saveTask(SyncTaskRequest req) {
        String mappingsJson = toJson(req.getFieldMappings() == null ? List.of() : req.getFieldMappings());
        String batchGroup = (req.getBatchGroup() == null || req.getBatchGroup().isBlank()) ? null : req.getBatchGroup().trim();
        int batch = req.getBatchSize() == null ? 2000 : Math.max(100, Math.min(req.getBatchSize(), 50000));
        int parallel = req.getParallelism() == null ? 4 : Math.max(1, Math.min(req.getParallelism(), 16));
        long maxRowsPerSec = req.getMaxRowsPerSec() == null ? 0L : Math.max(0L, req.getMaxRowsPerSec());
        long maxBytesPerSec = req.getMaxBytesPerSec() == null ? 0L : Math.max(0L, req.getMaxBytesPerSec());
        int maxSrcConc = req.getMaxSourceConcurrency() == null ? 0 : Math.max(0, req.getMaxSourceConcurrency());
        int maxDirtyRecords = req.getMaxDirtyRecords() == null ? 0 : Math.max(0, req.getMaxDirtyRecords());
        double maxDirtyRatio = req.getMaxDirtyRatio() == null ? 0.0 : Math.max(0.0, Math.min(1.0, req.getMaxDirtyRatio()));
        boolean atomicSwap = req.getAtomicSwap() == null || Boolean.TRUE.equals(req.getAtomicSwap());
        String upsertStrategy = (req.getUpsertStrategy() == null || req.getUpsertStrategy().isBlank())
                ? "AUTO" : req.getUpsertStrategy().trim().toUpperCase();
        String schemaEvolution = (req.getSchemaEvolution() == null || req.getSchemaEvolution().isBlank())
                ? "ADD_COLUMN" : req.getSchemaEvolution().trim().toUpperCase();
        long watermarkLookbackSec = req.getWatermarkLookbackSec() == null ? 0L : Math.max(0L, req.getWatermarkLookbackSec());
        if (watermarkLookbackSec > 0 && "APPEND".equalsIgnoreCase(req.getSyncMode())) {
            throw new IllegalArgumentException("启用水位线回溯窗口（watermarkLookbackSec > 0）会重读重叠区间数据，请将同步模式设为 UPSERT 以确保幂等去重");
        }
        int maxRetries = req.getMaxRetries() == null ? 2 : Math.max(0, Math.min(req.getMaxRetries(), 5));
        long retryBackoffMs = req.getRetryBackoffMs() == null ? 500L : Math.max(0L, Math.min(req.getRetryBackoffMs(), 30000L));

        List<Long> existing = metaJdbc.queryForList(
                "SELECT id FROM dmp_sync_task WHERE task_code = ?", Long.class, req.getTaskCode());
        if (!existing.isEmpty()) {
            metaJdbc.update(
                    "UPDATE dmp_sync_task SET task_name=?, batch_group=?, direction=?, source_ds_code=?, source_table=?, where_clause=?, " +
                    "target_ds_code=?, target_table=?, field_mappings=?, sync_mode=?, engine_mode=?, incremental_col=?, " +
                    "primary_key_col=?, last_watermark=?, watermark_lookback_sec=?, batch_size=?, split_pk=?, parallelism=?, " +
                    "max_rows_per_sec=?, max_bytes_per_sec=?, max_source_concurrency=?, " +
                    "max_dirty_records=?, max_dirty_ratio=?, atomic_swap=?, upsert_strategy=?, " +
                    "schema_evolution=?, max_retries=?, retry_backoff_ms=?, cron_expression=?, " +
                    "auto_lineage=?, auto_metadata=?, auto_dqc=?, updated_at=CURRENT_TIMESTAMP WHERE task_code=?",
                    req.getTaskName(), batchGroup, req.getDirection().toUpperCase(), req.getSourceDsCode(), req.getSourceTable(),
                    req.getWhereClause(), req.getTargetDsCode(), req.getTargetTable(), mappingsJson,
                    req.getSyncMode().toUpperCase(), req.getEngineMode().toUpperCase(), req.getIncrementalCol(),
                    req.getPrimaryKeyCol(), req.getLastWatermark(), watermarkLookbackSec, batch, req.getSplitPk(), parallel,
                    maxRowsPerSec, maxBytesPerSec, maxSrcConc,
                    maxDirtyRecords, maxDirtyRatio, atomicSwap, upsertStrategy,
                    schemaEvolution, maxRetries, retryBackoffMs, req.getCronExpression(),
                    Boolean.TRUE.equals(req.getAutoLineage()), Boolean.TRUE.equals(req.getAutoMetadata()),
                    Boolean.TRUE.equals(req.getAutoDqc()), req.getTaskCode());
        } else {
            metaJdbc.update(
                    "INSERT INTO dmp_sync_task (task_code, task_name, batch_group, direction, source_ds_code, source_table, where_clause, " +
                    "target_ds_code, target_table, field_mappings, sync_mode, engine_mode, incremental_col, primary_key_col, " +
                    "last_watermark, watermark_lookback_sec, batch_size, split_pk, parallelism, max_rows_per_sec, max_bytes_per_sec, max_source_concurrency, " +
                    "max_dirty_records, max_dirty_ratio, atomic_swap, upsert_strategy, schema_evolution, max_retries, retry_backoff_ms, " +
                    "cron_expression, auto_lineage, auto_metadata, auto_dqc) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    req.getTaskCode(), req.getTaskName(), batchGroup, req.getDirection().toUpperCase(), req.getSourceDsCode(),
                    req.getSourceTable(), req.getWhereClause(), req.getTargetDsCode(), req.getTargetTable(), mappingsJson,
                    req.getSyncMode().toUpperCase(), req.getEngineMode().toUpperCase(), req.getIncrementalCol(),
                    req.getPrimaryKeyCol(), req.getLastWatermark(), watermarkLookbackSec, batch, req.getSplitPk(), parallel,
                    maxRowsPerSec, maxBytesPerSec, maxSrcConc,
                    maxDirtyRecords, maxDirtyRatio, atomicSwap, upsertStrategy, schemaEvolution, maxRetries, retryBackoffMs,
                    req.getCronExpression(), Boolean.TRUE.equals(req.getAutoLineage()), Boolean.TRUE.equals(req.getAutoMetadata()),
                    Boolean.TRUE.equals(req.getAutoDqc()));
        }

        if (req.getCronExpression() != null && !req.getCronExpression().isBlank()) {
            try {
                JobScheduleRequest jobReq = new JobScheduleRequest();
                jobReq.setJobName("sync_" + req.getTaskCode());
                jobReq.setJobType("SYNC_TASK");
                jobReq.setCronExpression(req.getCronExpression());
                jobReq.setTargetRef(req.getTaskCode());
                jobReq.setDescription("数据集成自动调度: " + req.getTaskName());
                jobSchedulerService.saveCronJob(jobReq);
            } catch (Exception e) {
                log.warn("Failed to bind Quartz schedule for sync task {}: {}", req.getTaskCode(), e.getMessage());
            }
        }
        return enrichTaskRow(metaJdbc.queryForMap("SELECT * FROM dmp_sync_task WHERE task_code = ?", req.getTaskCode()));
    }

    public void deleteTask(String taskCode) {
        metaJdbc.update("DELETE FROM dmp_sync_task WHERE task_code = ?", taskCode);
        try {
            jobSchedulerService.deleteJob("sync_" + taskCode);
        } catch (Exception ignored) {
        }
    }

    public List<String> listSourceTables(String datasourceCode) {
        String sql = "SELECT table_schema, table_name FROM information_schema.tables " +
                "WHERE table_type IN ('BASE TABLE', 'VIEW') ORDER BY table_schema, table_name";
        List<Map<String, Object>> rows = datasourceService.queryByCode(datasourceCode, sql);
        List<String> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            String schema = str(r, "table_schema");
            String name = str(r, "table_name");
            if (!IGNORED_SCHEMAS.contains(schema.toLowerCase()) && !name.isBlank()) {
                out.add(schema.isBlank() ? name : schema + "." + name);
            }
        }
        return out;
    }

    public List<Map<String, Object>> listSourceColumns(String datasourceCode, String fullTableName) {
        String schema = fullTableName.contains(".") ? fullTableName.substring(0, fullTableName.indexOf('.')) : null;
        String table = fullTableName.contains(".") ? fullTableName.substring(fullTableName.indexOf('.') + 1) : fullTableName;
        String sql = "SELECT column_name, data_type FROM information_schema.columns WHERE table_name = '" +
                table.replace("'", "''") + "'" +
                (schema != null ? " AND table_schema = '" + schema.replace("'", "''") + "'" : "") +
                " ORDER BY ordinal_position";
        return datasourceService.queryByCode(datasourceCode, sql);
    }

    /**
     * 整库嗅探：两次元数据查询获取源库全部表、字段清单，并智能推荐主键列与增量水位线列。
     */
    public List<Map<String, Object>> listSourceTablesWithMeta(String datasourceCode) {
        String tableSql = "SELECT table_schema, table_name, table_type FROM information_schema.tables " +
                "WHERE table_type IN ('BASE TABLE', 'VIEW') ORDER BY table_schema, table_name";
        String colSql = "SELECT table_schema, table_name, column_name, data_type FROM information_schema.columns " +
                "ORDER BY table_schema, table_name, ordinal_position";
        List<Map<String, Object>> tableRows = datasourceService.queryByCode(datasourceCode, tableSql);
        List<Map<String, Object>> colRows = List.of();
        try {
            colRows = datasourceService.queryByCode(datasourceCode, colSql);
        } catch (Exception e) {
            log.warn("Bulk column introspection failed for {}: {}", datasourceCode, e.getMessage());
        }

        Map<String, List<Map<String, String>>> colsByTable = new LinkedHashMap<>();
        for (Map<String, Object> cr : colRows) {
            String schema = str(cr, "table_schema");
            String table = str(cr, "table_name");
            if (IGNORED_SCHEMAS.contains(schema.toLowerCase(Locale.ROOT)) || table.isBlank()) continue;
            String key = (schema.isBlank() ? table : schema + "." + table).toLowerCase(Locale.ROOT);
            Map<String, String> colInfo = new LinkedHashMap<>();
            colInfo.put("columnName", str(cr, "column_name"));
            colInfo.put("dataType", str(cr, "data_type"));
            colsByTable.computeIfAbsent(key, k -> new ArrayList<>()).add(colInfo);
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> tr : tableRows) {
            String schema = str(tr, "table_schema");
            String table = str(tr, "table_name");
            String tableType = str(tr, "table_type");
            if (IGNORED_SCHEMAS.contains(schema.toLowerCase(Locale.ROOT)) || table.isBlank()) continue;
            String fullTable = schema.isBlank() ? table : schema + "." + table;
            List<Map<String, String>> colDetails = colsByTable.getOrDefault(fullTable.toLowerCase(Locale.ROOT), List.of());
            List<String> colNames = colDetails.stream().map(c -> c.get("columnName")).toList();

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("sourceTable", fullTable);
            item.put("schemaName", schema);
            item.put("tableName", table);
            item.put("tableType", tableType.isBlank() ? "BASE TABLE" : tableType);
            item.put("columnCount", colNames.size());
            item.put("columns", colNames);
            item.put("columnDetails", colDetails);
            item.put("suggestedPk", suggestPrimaryKey(table, colDetails));
            item.put("suggestedIncrementalCol", suggestIncrementalCol(colDetails));
            result.add(item);
        }
        return result;
    }

    /**
     * 整库批量生成同步任务（支持统一命名规则、逐表主键/增量覆盖、同名跳过及创建后立即并发执行）。
     */
    public Map<String, Object> createBatchTasks(BatchSyncTaskRequest req) {
        if (req.getTables() == null || req.getTables().isEmpty()) {
            throw new IllegalArgumentException("至少选择一张源表");
        }
        String direction = (req.getDirection() == null || req.getDirection().isBlank())
                ? "INGEST" : req.getDirection().trim().toUpperCase(Locale.ROOT);
        String batchGroup = (req.getBatchGroup() != null && !req.getBatchGroup().isBlank())
                ? sanitizeIdentifier(req.getBatchGroup().trim(), 64)
                : sanitizeIdentifier("batch_" + req.getSourceDsCode() + "_" + (System.currentTimeMillis() % 100000), 64);
        String targetSchema = req.getTargetSchema() == null ? "" : req.getTargetSchema().trim();
        String tablePrefix = req.getTargetTablePrefix() == null ? "" : req.getTargetTablePrefix().trim();
        String tableSuffix = req.getTargetTableSuffix() == null ? "" : req.getTargetTableSuffix().trim();
        String codePrefix = (req.getTaskCodePrefix() != null && !req.getTaskCodePrefix().isBlank())
                ? req.getTaskCodePrefix().trim()
                : direction.toLowerCase(Locale.ROOT) + "_";
        String defaultSyncMode = (req.getSyncMode() == null || req.getSyncMode().isBlank())
                ? "FULL" : req.getSyncMode().trim().toUpperCase(Locale.ROOT);
        String defaultEngineMode = (req.getEngineMode() == null || req.getEngineMode().isBlank())
                ? "JDBC" : req.getEngineMode().trim().toUpperCase(Locale.ROOT);
        boolean overwrite = req.getOverwriteExisting() == null || Boolean.TRUE.equals(req.getOverwriteExisting());

        int createdCount = 0;
        int updatedCount = 0;
        int skippedCount = 0;
        List<String> savedTaskCodes = new ArrayList<>();
        List<String> skippedTaskCodes = new ArrayList<>();
        List<Map<String, Object>> taskSummaries = new ArrayList<>();
        Set<String> usedCodesInBatch = new HashSet<>();

        for (BatchSyncTaskRequest.TableSpec spec : req.getTables()) {
            if (spec == null || spec.getSourceTable() == null || spec.getSourceTable().isBlank()) continue;
            String srcTable = spec.getSourceTable().trim();
            String srcSchema = srcTable.contains(".") ? srcTable.substring(0, srcTable.indexOf('.')) : "";
            String bareTable = srcTable.contains(".") ? srcTable.substring(srcTable.indexOf('.') + 1) : srcTable;

            String tgtTable = (spec.getTargetTable() != null && !spec.getTargetTable().isBlank())
                    ? spec.getTargetTable().trim()
                    : buildBatchTargetTable(targetSchema, tablePrefix, bareTable, tableSuffix);

            String rawCode = (spec.getTaskCode() != null && !spec.getTaskCode().isBlank())
                    ? spec.getTaskCode().trim()
                    : codePrefix + bareTable;
            String taskCode = sanitizeIdentifier(rawCode, 64);
            if (usedCodesInBatch.contains(taskCode) && !srcSchema.isBlank()) {
                taskCode = sanitizeIdentifier(codePrefix + srcSchema + "_" + bareTable, 64);
            }
            int dupSeq = 2;
            String baseCode = taskCode;
            while (usedCodesInBatch.contains(taskCode)) {
                taskCode = sanitizeIdentifier(baseCode + "_" + (dupSeq++), 64);
            }
            usedCodesInBatch.add(taskCode);

            List<Long> existing = metaJdbc.queryForList(
                    "SELECT id FROM dmp_sync_task WHERE task_code = ?", Long.class, taskCode);
            boolean alreadyExists = !existing.isEmpty();
            if (alreadyExists && !overwrite) {
                skippedCount++;
                skippedTaskCodes.add(taskCode);
                Map<String, Object> skippedItem = new LinkedHashMap<>();
                skippedItem.put("taskCode", taskCode);
                skippedItem.put("sourceTable", srcTable);
                skippedItem.put("targetTable", tgtTable);
                skippedItem.put("action", "SKIPPED");
                taskSummaries.add(skippedItem);
                continue;
            }

            String effectiveSyncMode = (spec.getSyncMode() != null && !spec.getSyncMode().isBlank())
                    ? spec.getSyncMode().trim().toUpperCase(Locale.ROOT) : defaultSyncMode;
            String pkCol = spec.getPrimaryKeyCol() == null ? "" : spec.getPrimaryKeyCol().trim();
            String incCol = spec.getIncrementalCol() == null ? "" : spec.getIncrementalCol().trim();
            String fallbackNote = null;
            if ("UPSERT".equals(effectiveSyncMode) && pkCol.isBlank()) {
                effectiveSyncMode = "FULL";
                fallbackNote = "未指定主键，已自动降级为 FULL";
            }

            SyncTaskRequest taskReq = new SyncTaskRequest();
            taskReq.setTaskCode(taskCode);
            taskReq.setTaskName((spec.getTaskName() != null && !spec.getTaskName().isBlank())
                    ? spec.getTaskName().trim() : "整库同步 · " + bareTable);
            taskReq.setBatchGroup(batchGroup);
            taskReq.setDirection(direction);
            taskReq.setSourceDsCode(req.getSourceDsCode().trim());
            taskReq.setSourceTable(srcTable);
            taskReq.setWhereClause(spec.getWhereClause());
            taskReq.setTargetDsCode(req.getTargetDsCode().trim());
            taskReq.setTargetTable(tgtTable);
            taskReq.setSyncMode(effectiveSyncMode);
            taskReq.setEngineMode(defaultEngineMode);
            taskReq.setPrimaryKeyCol(pkCol.isBlank() ? null : pkCol);
            taskReq.setIncrementalCol(incCol.isBlank() ? null : incCol);
            taskReq.setSplitPk(spec.getSplitPk());
            taskReq.setWatermarkLookbackSec(req.getWatermarkLookbackSec());
            taskReq.setBatchSize(req.getBatchSize());
            taskReq.setParallelism(req.getParallelism());
            taskReq.setMaxRowsPerSec(req.getMaxRowsPerSec());
            taskReq.setMaxBytesPerSec(req.getMaxBytesPerSec());
            taskReq.setMaxSourceConcurrency(req.getMaxSourceConcurrency());
            taskReq.setMaxDirtyRecords(req.getMaxDirtyRecords());
            taskReq.setMaxDirtyRatio(req.getMaxDirtyRatio());
            taskReq.setAtomicSwap(req.getAtomicSwap());
            taskReq.setUpsertStrategy(req.getUpsertStrategy());
            taskReq.setSchemaEvolution(req.getSchemaEvolution());
            taskReq.setMaxRetries(req.getMaxRetries());
            taskReq.setRetryBackoffMs(req.getRetryBackoffMs());
            taskReq.setCronExpression(req.getCronExpression());
            taskReq.setAutoLineage(req.getAutoLineage());
            taskReq.setAutoMetadata(req.getAutoMetadata());
            taskReq.setAutoDqc(req.getAutoDqc());

            saveTask(taskReq);
            savedTaskCodes.add(taskCode);
            if (alreadyExists) {
                updatedCount++;
            } else {
                createdCount++;
            }

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("taskCode", taskCode);
            item.put("sourceTable", srcTable);
            item.put("targetTable", tgtTable);
            item.put("syncMode", effectiveSyncMode);
            item.put("primaryKeyCol", pkCol);
            item.put("incrementalCol", incCol);
            item.put("action", alreadyExists ? "UPDATED" : "CREATED");
            if (fallbackNote != null) {
                item.put("note", fallbackNote);
            }
            taskSummaries.add(item);
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("batchGroup", batchGroup);
        resp.put("totalRequested", req.getTables().size());
        resp.put("createdCount", createdCount);
        resp.put("updatedCount", updatedCount);
        resp.put("skippedCount", skippedCount);
        resp.put("savedTaskCodes", savedTaskCodes);
        resp.put("skippedTaskCodes", skippedTaskCodes);
        resp.put("tasks", taskSummaries);

        if (Boolean.TRUE.equals(req.getRunImmediately()) && !savedTaskCodes.isEmpty()) {
            resp.put("execution", executeBatchTasks(savedTaskCodes, null, req.getConcurrency()));
        }
        return resp;
    }

    /**
     * 整库/多表批量执行：受控并发逐表同步，单表失败隔离不中断整组。
     */
    public Map<String, Object> executeBatchTasks(List<String> taskCodes, String batchGroup, Integer concurrency) {
        long start = System.currentTimeMillis();
        List<String> resolvedCodes = new ArrayList<>();
        if (taskCodes != null && !taskCodes.isEmpty()) {
            for (String code : taskCodes) {
                if (code != null && !code.isBlank() && !resolvedCodes.contains(code.trim())) {
                    resolvedCodes.add(code.trim());
                }
            }
        } else if (batchGroup != null && !batchGroup.isBlank()) {
            resolvedCodes.addAll(metaJdbc.queryForList(
                    "SELECT task_code FROM dmp_sync_task WHERE batch_group = ? ORDER BY id ASC",
                    String.class, batchGroup.trim()));
        }
        if (resolvedCodes.isEmpty()) {
            throw new IllegalArgumentException("没有可执行的同步任务");
        }

        int threads = Math.min(resolvedCodes.size(), Math.max(1, Math.min(concurrency == null ? 2 : concurrency, 4)));
        java.util.concurrent.Semaphore limiter = new java.util.concurrent.Semaphore(threads);
        ExecutorService pool = DmpExecutorPools.syncBatchPool();
        List<Map<String, Object>> results = new ArrayList<>();
        List<CompletableFuture<Map<String, Object>>> futures = new ArrayList<>();
        for (String code : resolvedCodes) {
            futures.add(CompletableFuture.supplyAsync(() -> {
                limiter.acquireUninterruptibly();
                try {
                    return runSingleForBatch(code);
                } finally {
                    limiter.release();
                }
            }, pool));
        }
        for (CompletableFuture<Map<String, Object>> f : futures) {
            results.add(f.join());
        }

        int successCount = 0;
        int failedCount = 0;
        long totalRead = 0;
        long totalWritten = 0;
        long totalDirty = 0;
        for (Map<String, Object> r : results) {
            if ("SUCCESS".equals(r.get("status"))) {
                successCount++;
            } else {
                failedCount++;
            }
            totalRead += r.get("readRows") instanceof Number n ? n.longValue() : 0L;
            totalWritten += r.get("writtenRows") instanceof Number n ? n.longValue() : 0L;
            totalDirty += r.get("dirtyRows") instanceof Number n ? n.longValue() : 0L;
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("batchGroup", batchGroup);
        summary.put("total", results.size());
        summary.put("successCount", successCount);
        summary.put("failedCount", failedCount);
        summary.put("totalReadRows", totalRead);
        summary.put("totalWrittenRows", totalWritten);
        summary.put("totalDirtyRows", totalDirty);
        summary.put("concurrency", threads);
        summary.put("durationMs", System.currentTimeMillis() - start);
        summary.put("results", results);
        return summary;
    }

    public Map<String, Object> deleteBatchTasks(List<String> taskCodes) {
        List<String> deleted = new ArrayList<>();
        if (taskCodes != null) {
            for (String code : taskCodes) {
                if (code != null && !code.isBlank()) {
                    deleteTask(code.trim());
                    deleted.add(code.trim());
                }
            }
        }
        return Map.of("deletedCount", deleted.size(), "deletedTaskCodes", deleted);
    }

    private Map<String, Object> runSingleForBatch(String taskCode) {
        long t0 = System.currentTimeMillis();
        String srcTable = "";
        String tgtTable = "";
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList(
                    "SELECT source_table, target_table FROM dmp_sync_task WHERE task_code = ?", taskCode);
            if (!rows.isEmpty()) {
                srcTable = String.valueOf(rows.get(0).getOrDefault("source_table", ""));
                tgtTable = String.valueOf(rows.get(0).getOrDefault("target_table", ""));
            }
            Map<String, Object> exec = executeTask(taskCode, "BATCH");
            Map<String, Object> item = new LinkedHashMap<>(exec);
            item.put("sourceTable", srcTable);
            item.put("targetTable", tgtTable);
            return item;
        } catch (Exception e) {
            Map<String, Object> failed = new LinkedHashMap<>();
            failed.put("taskCode", taskCode);
            failed.put("sourceTable", srcTable);
            failed.put("targetTable", tgtTable);
            failed.put("status", "FAILED");
            failed.put("readRows", 0L);
            failed.put("writtenRows", 0L);
            failed.put("dirtyRows", 0L);
            failed.put("durationMs", System.currentTimeMillis() - t0);
            failed.put("error", e.getMessage());
            return failed;
        }
    }

    private String buildBatchTargetTable(String targetSchema, String prefix, String bareTable, String suffix) {
        String name = prefix + bareTable + suffix;
        return targetSchema.isBlank() ? name : targetSchema + "." + name;
    }

    private String sanitizeIdentifier(String raw, int maxLen) {
        String cleaned = raw.replaceAll("[^A-Za-z0-9_]", "_").replaceAll("_+", "_");
        if (cleaned.startsWith("_")) cleaned = cleaned.substring(1);
        if (cleaned.endsWith("_")) cleaned = cleaned.substring(0, cleaned.length() - 1);
        if (cleaned.isBlank()) cleaned = "sync_task";
        return cleaned.length() > maxLen ? cleaned.substring(0, maxLen) : cleaned;
    }

    private String suggestPrimaryKey(String bareTable, List<Map<String, String>> cols) {
        if (cols == null || cols.isEmpty()) return "";
        String lowerTable = bareTable.toLowerCase(Locale.ROOT);
        for (Map<String, String> c : cols) {
            String name = c.get("columnName");
            if ("id".equalsIgnoreCase(name)) return name;
        }
        for (Map<String, String> c : cols) {
            String name = c.get("columnName");
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.equals(lowerTable + "_id") || (lowerTable.endsWith("s") && lower.equals(lowerTable.substring(0, lowerTable.length() - 1) + "_id"))) {
                return name;
            }
        }
        for (Map<String, String> c : cols) {
            String name = c.get("columnName");
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith("_id") || lower.startsWith("pk_")) return name;
        }
        for (Map<String, String> c : cols) {
            String name = c.get("columnName");
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith("_code") || lower.endsWith("_no")) return name;
        }
        return "";
    }

    private String suggestIncrementalCol(List<Map<String, String>> cols) {
        if (cols == null || cols.isEmpty()) return "";
        List<String> preferred = List.of(
                "updated_at", "update_time", "gmt_modified", "modify_time", "modified_at",
                "last_modified", "update_date", "created_at", "create_time",
                "pay_date", "biz_date", "dt", "etl_time", "event_time");
        for (String p : preferred) {
            for (Map<String, String> c : cols) {
                if (p.equalsIgnoreCase(c.get("columnName"))) return c.get("columnName");
            }
        }
        for (Map<String, String> c : cols) {
            String dt = c.getOrDefault("dataType", "").toUpperCase(Locale.ROOT);
            if (dt.contains("TIMESTAMP") || dt.contains("DATETIME") || dt.contains("DATE")) {
                return c.get("columnName");
            }
        }
        return "";
    }

    public Map<String, Object> executeTask(String taskCode, String triggerType) {
        return executeTaskInternal(taskCode, triggerType, null);
    }

    /**
     * 分片级断点续传：跳过上次失败批次中已 COMPLETED 的分片，仅重跑 PENDING/FAILED 分片。
     */
    public Map<String, Object> resumeTask(String taskCode, String runId) {
        String targetRunId = (runId != null && !runId.isBlank()) ? runId.trim() : findLatestFailedRunId(taskCode);
        if (targetRunId == null || targetRunId.isBlank()) {
            throw new IllegalArgumentException("未找到任务 [" + taskCode + "] 可续传的失败执行批次");
        }
        return executeTaskInternal(taskCode, "RESUME", targetRunId);
    }

    private String findLatestFailedRunId(String taskCode) {
        List<String> rows = metaJdbc.queryForList(
                "SELECT run_id FROM dmp_sync_execution_log WHERE task_code = ? AND status = 'FAILED' AND run_id IS NOT NULL ORDER BY id DESC LIMIT 1",
                String.class, taskCode);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String, Object> executeTaskInternal(String taskCode, String triggerType, String resumeFromRunId) {
        long start = System.currentTimeMillis();
        Map<String, Object> task = metaJdbc.queryForMap("SELECT * FROM dmp_sync_task WHERE task_code = ?", taskCode);

        String srcDs = String.valueOf(task.get("source_ds_code"));
        String srcTable = String.valueOf(task.get("source_table"));
        String tgtDs = String.valueOf(task.get("target_ds_code"));
        datasourceService.assertWritable(tgtDs);
        String tgtTable = String.valueOf(task.get("target_table"));
        String whereClause = task.get("where_clause") == null ? "" : String.valueOf(task.get("where_clause")).trim();
        String syncMode = String.valueOf(task.get("sync_mode")).toUpperCase();
        String incCol = task.get("incremental_col") == null ? "" : String.valueOf(task.get("incremental_col")).trim();
        String pkCol = task.get("primary_key_col") == null ? "" : String.valueOf(task.get("primary_key_col")).trim();
        String splitPk = task.get("split_pk") == null ? "" : String.valueOf(task.get("split_pk")).trim();
        String prevWatermark = task.get("last_watermark") == null ? "" : String.valueOf(task.get("last_watermark")).trim();
        long watermarkLookbackSec = task.get("watermark_lookback_sec") instanceof Number n ? n.longValue() : 0L;
        int batchSize = task.get("batch_size") instanceof Number n ? n.intValue() : 2000;
        int parallelism = task.get("parallelism") instanceof Number n ? n.intValue() : 4;
        long maxRowsPerSec = task.get("max_rows_per_sec") instanceof Number n ? n.longValue() : 0L;
        long maxBytesPerSec = task.get("max_bytes_per_sec") instanceof Number n ? n.longValue() : 0L;
        int maxSrcConc = task.get("max_source_concurrency") instanceof Number n ? n.intValue() : 0;
        int maxDirtyRecords = task.get("max_dirty_records") instanceof Number n ? n.intValue() : 0;
        double maxDirtyRatio = task.get("max_dirty_ratio") instanceof Number n ? n.doubleValue() : 0.0;
        boolean atomicSwap = task.get("atomic_swap") == null || Boolean.TRUE.equals(task.get("atomic_swap"));
        String upsertStrategy = task.get("upsert_strategy") == null ? "AUTO" : String.valueOf(task.get("upsert_strategy"));
        String schemaEvolution = task.get("schema_evolution") == null ? "ADD_COLUMN" : String.valueOf(task.get("schema_evolution"));
        int maxRetries = task.get("max_retries") instanceof Number n ? n.intValue() : 2;
        long retryBackoffMs = task.get("retry_backoff_ms") instanceof Number n ? n.longValue() : 500L;
        List<Map<String, Object>> mappings = parseMappings(String.valueOf(task.get("field_mappings")));

        String effectiveWatermark = computeEffectiveWatermark(prevWatermark, watermarkLookbackSec);
        String selectSql = buildSelectSql(srcTable, mappings, whereClause, syncMode, incCol, prevWatermark, watermarkLookbackSec);
        String srcEngine = datasourceService.loadEngineType(srcDs);
        DatasourceConfig srcCfg = datasourceService.loadDecryptedConfig(srcDs);
        String tgtEngine = datasourceService.loadEngineType(tgtDs);
        DatasourceConfig tgtCfg = datasourceService.loadDecryptedConfig(tgtDs);

        String runId = "run_" + taskCode + "_" + start;
        boolean resumeMode = resumeFromRunId != null && !resumeFromRunId.isBlank();
        List<HighSpeedSyncEngine.ShardSpec> presetShards = List.of();
        Set<Integer> completedShardIndexes = new HashSet<>();

        if (resumeMode) {
            List<Map<String, Object>> prevShards = metaJdbc.queryForList(
                    "SELECT * FROM dmp_sync_shard_checkpoint WHERE run_id = ? ORDER BY shard_index ASC",
                    resumeFromRunId);
            if (prevShards.isEmpty()) {
                throw new IllegalArgumentException("批次 [" + resumeFromRunId + "] 没有分片断点记录，无法续传");
            }
            List<HighSpeedSyncEngine.ShardSpec> loaded = new ArrayList<>();
            for (Map<String, Object> row : prevShards) {
                int idx = row.get("shard_index") instanceof Number n ? n.intValue() : 0;
                int total = row.get("shard_total") instanceof Number n ? n.intValue() : prevShards.size();
                Long low = row.get("range_low") instanceof Number n ? n.longValue() : null;
                Long high = row.get("range_high") instanceof Number n ? n.longValue() : null;
                String shardSql = String.valueOf(row.get("shard_sql"));
                String st = String.valueOf(row.get("status"));
                loaded.add(new HighSpeedSyncEngine.ShardSpec(idx, total, low, high, shardSql));
                if ("COMPLETED".equalsIgnoreCase(st)) {
                    completedShardIndexes.add(idx);
                    long rRows = row.get("read_rows") instanceof Number n ? n.longValue() : 0L;
                    long wRows = row.get("written_rows") instanceof Number n ? n.longValue() : 0L;
                    long dRows = row.get("dirty_rows") instanceof Number n ? n.longValue() : 0L;
                    int rCnt = row.get("retry_count") instanceof Number n ? n.intValue() : 0;
                    upsertShardCheckpoint(runId, taskCode, new HighSpeedSyncEngine.ShardProgress(
                            idx, total, low, high, shardSql, "COMPLETED", rRows, wRows, dRows, rCnt, null));
                }
            }
            presetShards = loaded;
        }

        String status = "SUCCESS";
        String message;
        long readRows = 0;
        long writtenRows = 0;
        long dirtyRows = 0;
        long rowsPerSec = 0;
        boolean usedAppender = false;
        boolean atomicSwapped = false;
        String writeStrategy = "";
        String newWatermark = prevWatermark;
        List<String> evolvedColumns = List.of();
        int retryCount = 0;
        int totalShards = 0;
        int completedShards = 0;
        int skippedShards = 0;
        Map<String, Object> dqcSummary = null;

        HighSpeedSyncEngine.ShardCheckpointListener ckptListener = progress -> upsertShardCheckpoint(runId, taskCode, progress);

        try {
            HighSpeedSyncEngine.SyncOptions opts = new HighSpeedSyncEngine.SyncOptions(
                    srcDs, maxRowsPerSec, maxBytesPerSec, maxSrcConc,
                    maxDirtyRecords, maxDirtyRatio, atomicSwap, upsertStrategy,
                    schemaEvolution, maxRetries, retryBackoffMs,
                    resumeMode, presetShards, completedShardIndexes, ckptListener);
            HighSpeedSyncEngine.SyncExecutionResult exec = highSpeedSyncEngine.execute(
                    srcEngine, srcCfg, selectSql, tgtEngine, tgtCfg, tgtTable,
                    syncMode, pkCol, incCol, splitPk, batchSize, parallelism, opts);
            readRows = exec.readRows();
            writtenRows = exec.writtenRows();
            dirtyRows = exec.dirtyRows();
            rowsPerSec = exec.rowsPerSec();
            usedAppender = exec.usedDuckDbAppender();
            atomicSwapped = exec.atomicSwapped();
            writeStrategy = exec.writeStrategy();
            evolvedColumns = exec.evolvedColumns() == null ? List.of() : exec.evolvedColumns();
            retryCount = exec.retryCount();
            totalShards = exec.totalShards();
            completedShards = exec.completedShards();
            skippedShards = exec.skippedShards();

            if (exec.dirtyRecords() != null && !exec.dirtyRecords().isEmpty()) {
                for (HighSpeedSyncEngine.DirtyRecord dr : exec.dirtyRecords()) {
                    metaJdbc.update(
                            "INSERT INTO dmp_sync_dirty_record (run_id, task_code, source_table, target_table, row_index, error_reason, row_json) " +
                            "VALUES (?, ?, ?, ?, ?, ?, ?)",
                            runId, taskCode, srcTable, tgtTable, dr.rowIndex(), dr.errorReason(), toJson(dr.rowData()));
                }
            }

            if (exec.newWatermark() != null && !exec.newWatermark().isBlank()) {
                newWatermark = exec.newWatermark();
                metaJdbc.update("UPDATE dmp_sync_task SET last_watermark = ?, updated_at = CURRENT_TIMESTAMP WHERE task_code = ?",
                        newWatermark, taskCode);
            }
            if (Boolean.TRUE.equals(task.get("auto_lineage"))) {
                lineageParserService.parseAndPersist(selectSql, tgtTable, "integration:" + taskCode);
            }
            if (Boolean.TRUE.equals(task.get("auto_metadata"))) {
                metadataCollectorService.scanDatasource(tgtDs);
            }
            if (Boolean.TRUE.equals(task.get("auto_dqc")) && dqcRuleEngine != null) {
                dqcSummary = runAutoDqcForTarget(tgtDs, tgtTable, taskCode);
            }
            if (dirtyRows > 0) {
                notifySyncAlert("SYNC_DIRTY", taskCode,
                        "数据同步脏数据隔离告警: " + taskCode,
                        String.format("任务 %s (%s -> %s, runId=%s) 隔离脏数据 %d 行，正常写入 %d 行", taskCode, srcTable, tgtTable, runId, dirtyRows, writtenRows));
            }

            StringBuilder msgSb = new StringBuilder();
            msgSb.append(resumeMode ? "断点续传完成" : "高速同步完成")
                 .append("（").append(writeStrategy)
                 .append("，分片 ").append(completedShards).append("/").append(totalShards);
            if (skippedShards > 0) msgSb.append("，跳过已完成 ").append(skippedShards).append(" 片");
            msgSb.append("，吞吐 ").append(rowsPerSec).append(" 行/秒");
            if (watermarkLookbackSec > 0 && !prevWatermark.isBlank()) {
                msgSb.append("，水位回溯 ").append(watermarkLookbackSec).append("s");
            }
            if (dirtyRows > 0) msgSb.append("，隔离脏数据 ").append(dirtyRows).append(" 行");
            if (!evolvedColumns.isEmpty()) msgSb.append("，自动加列 ").append(String.join(",", evolvedColumns));
            if (retryCount > 0) msgSb.append("，退避重试 ").append(retryCount).append(" 次");
            if (dqcSummary != null && dqcSummary.get("totalRules") instanceof Number totalR && totalR.intValue() > 0) {
                msgSb.append("，DQC 通过 ").append(dqcSummary.get("passedCount")).append("/").append(totalR);
            }
            msgSb.append("）");
            message = msgSb.toString();
        } catch (Exception e) {
            status = "FAILED";
            message = e.getMessage();
            log.error("Integration task [{}] failed: {}", taskCode, e.getMessage());
            String alertSource = message != null && message.contains("DQC") ? "SYNC_DQC" : "SYNC_TASK";
            notifySyncAlert(alertSource, taskCode,
                    "数据同步任务异常: " + taskCode,
                    String.format("任务 %s (%s -> %s, runId=%s) 执行失败：%s", taskCode, srcTable, tgtTable, runId, message));
        }

        long costMs = System.currentTimeMillis() - start;
        metaJdbc.update(
                "INSERT INTO dmp_sync_execution_log (run_id, task_code, trigger_type, read_rows, written_rows, dirty_rows, write_strategy, evolved_columns, retry_count, resumed_from_run_id, prev_watermark, new_watermark, status, message, duration_ms) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                runId, taskCode, triggerType == null ? "MANUAL" : triggerType, readRows, writtenRows, dirtyRows,
                writeStrategy, evolvedColumns.isEmpty() ? null : String.join(",", evolvedColumns), retryCount,
                resumeMode ? resumeFromRunId : null, prevWatermark, newWatermark, status, message, costMs);

        if ("FAILED".equals(status)) {
            throw new IllegalStateException("集成任务执行失败: " + message);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("runId", runId);
        summary.put("taskCode", taskCode);
        summary.put("readRows", readRows);
        summary.put("writtenRows", writtenRows);
        summary.put("dirtyRows", dirtyRows);
        summary.put("rowsPerSec", rowsPerSec);
        summary.put("usedDuckDbAppender", usedAppender);
        summary.put("atomicSwapped", atomicSwapped);
        summary.put("writeStrategy", writeStrategy);
        summary.put("evolvedColumns", evolvedColumns);
        summary.put("retryCount", retryCount);
        summary.put("totalShards", totalShards);
        summary.put("completedShards", completedShards);
        summary.put("skippedShards", skippedShards);
        summary.put("resumedFromRunId", resumeMode ? resumeFromRunId : null);
        summary.put("prevWatermark", prevWatermark);
        summary.put("effectiveWatermark", effectiveWatermark);
        summary.put("watermarkLookbackSec", watermarkLookbackSec);
        summary.put("newWatermark", newWatermark);
        if (dqcSummary != null) {
            summary.put("dqc", dqcSummary);
        }
        summary.put("durationMs", costMs);
        summary.put("status", status);
        return summary;
    }

    private synchronized void upsertShardCheckpoint(String runId, String taskCode, HighSpeedSyncEngine.ShardProgress p) {
        try {
            metaJdbc.update(
                    "MERGE INTO dmp_sync_shard_checkpoint (run_id, task_code, shard_index, shard_total, range_low, range_high, shard_sql, status, read_rows, written_rows, dirty_rows, retry_count, error_message, updated_at) " +
                    "KEY (run_id, shard_index) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)",
                    runId, taskCode, p.shardIndex(), p.shardTotal(), p.rangeLow(), p.rangeHigh(),
                    p.shardSql(), p.status(), p.readRows(), p.writtenRows(), p.dirtyRows(),
                    p.retryCount(), p.errorMessage());
        } catch (Exception e) {
            log.debug("Failed to persist shard checkpoint ({}#{}): {}", runId, p.shardIndex(), e.getMessage());
        }
    }

    public List<Map<String, Object>> listShardCheckpoints(String taskCode, String runId, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        StringBuilder sql = new StringBuilder("SELECT * FROM dmp_sync_shard_checkpoint WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (taskCode != null && !taskCode.isBlank()) {
            sql.append("AND task_code = ? ");
            args.add(taskCode.trim());
        }
        if (runId != null && !runId.isBlank()) {
            sql.append("AND run_id = ? ");
            args.add(runId.trim());
        }
        sql.append("ORDER BY id DESC, shard_index ASC LIMIT ?");
        args.add(safeLimit);
        return metaJdbc.queryForList(sql.toString(), args.toArray());
    }

    public List<Map<String, Object>> listDirtyRecords(String taskCode, String runId, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 300);
        StringBuilder sql = new StringBuilder("SELECT * FROM dmp_sync_dirty_record WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (taskCode != null && !taskCode.isBlank()) {
            sql.append("AND task_code = ? ");
            args.add(taskCode.trim());
        }
        if (runId != null && !runId.isBlank()) {
            sql.append("AND run_id = ? ");
            args.add(runId.trim());
        }
        sql.append("ORDER BY id DESC LIMIT ?");
        args.add(safeLimit);
        return metaJdbc.queryForList(sql.toString(), args.toArray());
    }

    public List<Map<String, Object>> listLogs(String taskCode, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        if (taskCode != null && !taskCode.isBlank()) {
            return metaJdbc.queryForList(
                    "SELECT * FROM dmp_sync_execution_log WHERE task_code = ? ORDER BY id DESC LIMIT ?", taskCode, safeLimit);
        }
        return metaJdbc.queryForList("SELECT * FROM dmp_sync_execution_log ORDER BY id DESC LIMIT ?", safeLimit);
    }

    private Map<String, Object> runAutoDqcForTarget(String tgtDsCode, String tgtTable, String taskCode) {
        String schema = tgtTable.contains(".") ? tgtTable.substring(0, tgtTable.indexOf('.')).trim() : null;
        String table = tgtTable.contains(".") ? tgtTable.substring(tgtTable.indexOf('.') + 1).trim() : tgtTable.trim();
        List<Long> ids;
        if (schema != null && !schema.isBlank()) {
            ids = metaJdbc.queryForList(
                    "SELECT t.id FROM dmp_table_asset t JOIN dmp_datasource d ON t.datasource_id = d.id " +
                    "WHERE d.code = ? AND LOWER(t.schema_name) = LOWER(?) AND LOWER(t.table_name) = LOWER(?) ORDER BY t.id DESC LIMIT 1",
                    Long.class, tgtDsCode, schema, table);
        } else {
            ids = metaJdbc.queryForList(
                    "SELECT t.id FROM dmp_table_asset t JOIN dmp_datasource d ON t.datasource_id = d.id " +
                    "WHERE d.code = ? AND LOWER(t.table_name) = LOWER(?) ORDER BY t.id DESC LIMIT 1",
                    Long.class, tgtDsCode, table);
        }
        if (ids.isEmpty()) {
            return Map.of("status", "SKIPPED", "totalRules", 0, "passedCount", 0, "failedCount", 0,
                    "reason", "目标表 " + tgtTable + " 尚未注册资产目录");
        }
        Long tableId = ids.get(0);
        List<Map<String, Object>> results = dqcRuleEngine.runRulesForTable(tableId);
        int passed = 0;
        int failed = 0;
        List<String> failedCodes = new ArrayList<>();
        for (Map<String, Object> r : results) {
            String st = String.valueOf(r.getOrDefault("status", ""));
            if ("PASSED".equalsIgnoreCase(st)) {
                passed++;
            } else {
                failed++;
                failedCodes.add(String.valueOf(r.getOrDefault("ruleCode", "unknown")));
            }
        }
        if (failed > 0) {
            notifySyncAlert("SYNC_DQC", taskCode,
                    "同步后 DQC 质量校验告警: " + taskCode,
                    String.format("任务 %s 目标表 %s 触发自动 DQC，共 %d 条规则，失败 %d 条（%s）",
                            taskCode, tgtTable, results.size(), failed, String.join(", ", failedCodes)));
        }
        Map<String, Object> dqc = new LinkedHashMap<>();
        dqc.put("tableId", tableId);
        dqc.put("totalRules", results.size());
        dqc.put("passedCount", passed);
        dqc.put("failedCount", failed);
        dqc.put("status", results.isEmpty() ? "NO_RULES" : (failed > 0 ? "WARN" : "PASSED"));
        dqc.put("results", results);
        return dqc;
    }

    private void notifySyncAlert(String sourceType, String taskCode, String title, String content) {
        if (alertNotificationService == null) return;
        try {
            alertNotificationService.notifyFailure(sourceType, taskCode, title, content);
        } catch (Exception e) {
            log.warn("Failed to push sync alert for {}: {}", taskCode, e.getMessage());
        }
    }

    /**
     * 计算回溯后的有效水位线：支持 TIMESTAMP（空格或 T 分隔）、DATE（按天回溯）与纯数字/Epoch 水位线。
     */
    public static String computeEffectiveWatermark(String prevWatermark, long lookbackSec) {
        if (prevWatermark == null || prevWatermark.isBlank() || lookbackSec <= 0) {
            return prevWatermark == null ? "" : prevWatermark.trim();
        }
        String w = prevWatermark.trim();
        if (w.matches("^-?\\d+$")) {
            try {
                return String.valueOf(Long.parseLong(w) - lookbackSec);
            } catch (Exception ignored) {
                return w;
            }
        }
        if (w.length() == 10 && w.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
            try {
                LocalDate d = LocalDate.parse(w);
                long days = lookbackSec >= 86400L ? (lookbackSec / 86400L) : 0L;
                return d.minusDays(days).toString();
            } catch (Exception ignored) {
                return w;
            }
        }
        boolean usesSpace = w.contains(" ") && !w.contains("T");
        String isoCandidate = usesSpace ? w.replace(' ', 'T') : w;
        try {
            LocalDateTime ldt = LocalDateTime.parse(isoCandidate);
            LocalDateTime shifted = ldt.minusSeconds(lookbackSec);
            if (usesSpace) {
                DateTimeFormatter fmt = w.contains(".")
                        ? DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
                        : DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
                return shifted.format(fmt);
            }
            return shifted.toString();
        } catch (Exception ignored) {
            return w;
        }
    }

    public String buildSelectSql(String srcTable, List<Map<String, Object>> mappings,
                                 String whereClause, String syncMode, String incCol,
                                 String prevWatermark, long watermarkLookbackSec) {
        List<String> projections = new ArrayList<>();
        for (Map<String, Object> m : mappings) {
            if (Boolean.FALSE.equals(m.get("enabled"))) continue;
            String srcCol = String.valueOf(m.getOrDefault("sourceCol", "")).trim();
            String tgtCol = String.valueOf(m.getOrDefault("targetCol", srcCol)).trim();
            String expr = m.get("expression") == null ? "" : String.valueOf(m.get("expression")).trim();
            if (srcCol.isBlank() && expr.isBlank()) continue;
            String finalExpr = !expr.isBlank() ? expr : srcCol;
            projections.add(tgtCol.isBlank() || tgtCol.equals(finalExpr) ? finalExpr : finalExpr + " AS " + tgtCol);
        }

        StringBuilder sql = new StringBuilder("SELECT ");
        sql.append(projections.isEmpty() ? "*" : String.join(", ", projections))
           .append(" FROM ").append(srcTable);

        List<String> conds = new ArrayList<>();
        if (!whereClause.isBlank()) {
            conds.add("(" + whereClause + ")");
        }
        if (!"FULL".equals(syncMode) && !incCol.isBlank() && !prevWatermark.isBlank()) {
            String effectiveWm = computeEffectiveWatermark(prevWatermark, watermarkLookbackSec);
            String op = watermarkLookbackSec > 0 ? " >= " : " > ";
            if (effectiveWm.matches("^-?\\d+$")) {
                conds.add(incCol + op + effectiveWm);
            } else {
                conds.add(incCol + op + "'" + effectiveWm.replace("'", "''") + "'");
            }
        }
        if (!conds.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", conds));
        }
        return sql.toString();
    }

    private Map<String, Object> enrichTaskRow(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>(row);
        out.put("fieldMappings", parseMappings(String.valueOf(row.get("field_mappings"))));
        return out;
    }

    private List<Map<String, Object>> parseMappings(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return "[]";
        }
    }

    private String str(Map<String, Object> row, String key) {
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key) && e.getValue() != null) return String.valueOf(e.getValue());
        }
        return "";
    }
}
