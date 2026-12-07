package com.minidmp.sync;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.datasource.DatasourceService;
import com.minidmp.datasource.model.DatasourceConfig;
import com.minidmp.governance.LineageParserService;
import com.minidmp.metadata.MetadataCollectorService;
import com.minidmp.scheduler.JobScheduleRequest;
import com.minidmp.scheduler.JobSchedulerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 统一数据集成服务：接入 HighSpeedSyncEngine（DataX 级流式分片 + DuckDBAppender + 外部库并发重写），
 * 支持入仓采集（INGEST）、数据共享导出（SHARE）与跨库直传（TRANSFER）。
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

    public DataIntegrationService(JdbcTemplate metaJdbc,
                                  ObjectMapper objectMapper,
                                  DatasourceService datasourceService,
                                  HighSpeedSyncEngine highSpeedSyncEngine,
                                  LineageParserService lineageParserService,
                                  MetadataCollectorService metadataCollectorService,
                                  JobSchedulerService jobSchedulerService) {
        this.metaJdbc = metaJdbc;
        this.objectMapper = objectMapper;
        this.datasourceService = datasourceService;
        this.highSpeedSyncEngine = highSpeedSyncEngine;
        this.lineageParserService = lineageParserService;
        this.metadataCollectorService = metadataCollectorService;
        this.jobSchedulerService = jobSchedulerService;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void initAndSeed() {
        // 兼容老 H2 数据库文件，自动补齐新增列（无需删库）
        try {
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS split_pk VARCHAR(64)");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS parallelism INT NOT NULL DEFAULT 4");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS max_rows_per_sec BIGINT NOT NULL DEFAULT 0");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS max_bytes_per_sec BIGINT NOT NULL DEFAULT 0");
            metaJdbc.execute("ALTER TABLE dmp_sync_task ADD COLUMN IF NOT EXISTS max_source_concurrency INT NOT NULL DEFAULT 0");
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
        List<Map<String, Object>> rows = (direction != null && !direction.isBlank() && !"ALL".equalsIgnoreCase(direction))
                ? metaJdbc.queryForList("SELECT * FROM dmp_sync_task WHERE direction = ? ORDER BY id DESC", direction.toUpperCase())
                : metaJdbc.queryForList("SELECT * FROM dmp_sync_task ORDER BY id DESC");
        return rows.stream().map(this::enrichTaskRow).toList();
    }

    public Map<String, Object> saveTask(SyncTaskRequest req) {
        String mappingsJson = toJson(req.getFieldMappings() == null ? List.of() : req.getFieldMappings());
        int batch = req.getBatchSize() == null ? 2000 : Math.max(100, Math.min(req.getBatchSize(), 50000));
        int parallel = req.getParallelism() == null ? 4 : Math.max(1, Math.min(req.getParallelism(), 16));
        long maxRowsPerSec = req.getMaxRowsPerSec() == null ? 0L : Math.max(0L, req.getMaxRowsPerSec());
        long maxBytesPerSec = req.getMaxBytesPerSec() == null ? 0L : Math.max(0L, req.getMaxBytesPerSec());
        int maxSrcConc = req.getMaxSourceConcurrency() == null ? 0 : Math.max(0, req.getMaxSourceConcurrency());

        List<Long> existing = metaJdbc.queryForList(
                "SELECT id FROM dmp_sync_task WHERE task_code = ?", Long.class, req.getTaskCode());
        if (!existing.isEmpty()) {
            metaJdbc.update(
                    "UPDATE dmp_sync_task SET task_name=?, direction=?, source_ds_code=?, source_table=?, where_clause=?, " +
                    "target_ds_code=?, target_table=?, field_mappings=?, sync_mode=?, engine_mode=?, incremental_col=?, " +
                    "primary_key_col=?, last_watermark=?, batch_size=?, split_pk=?, parallelism=?, " +
                    "max_rows_per_sec=?, max_bytes_per_sec=?, max_source_concurrency=?, cron_expression=?, " +
                    "auto_lineage=?, auto_metadata=?, auto_dqc=?, updated_at=CURRENT_TIMESTAMP WHERE task_code=?",
                    req.getTaskName(), req.getDirection().toUpperCase(), req.getSourceDsCode(), req.getSourceTable(),
                    req.getWhereClause(), req.getTargetDsCode(), req.getTargetTable(), mappingsJson,
                    req.getSyncMode().toUpperCase(), req.getEngineMode().toUpperCase(), req.getIncrementalCol(),
                    req.getPrimaryKeyCol(), req.getLastWatermark(), batch, req.getSplitPk(), parallel,
                    maxRowsPerSec, maxBytesPerSec, maxSrcConc, req.getCronExpression(),
                    Boolean.TRUE.equals(req.getAutoLineage()), Boolean.TRUE.equals(req.getAutoMetadata()),
                    Boolean.TRUE.equals(req.getAutoDqc()), req.getTaskCode());
        } else {
            metaJdbc.update(
                    "INSERT INTO dmp_sync_task (task_code, task_name, direction, source_ds_code, source_table, where_clause, " +
                    "target_ds_code, target_table, field_mappings, sync_mode, engine_mode, incremental_col, primary_key_col, " +
                    "last_watermark, batch_size, split_pk, parallelism, max_rows_per_sec, max_bytes_per_sec, max_source_concurrency, " +
                    "cron_expression, auto_lineage, auto_metadata, auto_dqc) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    req.getTaskCode(), req.getTaskName(), req.getDirection().toUpperCase(), req.getSourceDsCode(),
                    req.getSourceTable(), req.getWhereClause(), req.getTargetDsCode(), req.getTargetTable(), mappingsJson,
                    req.getSyncMode().toUpperCase(), req.getEngineMode().toUpperCase(), req.getIncrementalCol(),
                    req.getPrimaryKeyCol(), req.getLastWatermark(), batch, req.getSplitPk(), parallel,
                    maxRowsPerSec, maxBytesPerSec, maxSrcConc, req.getCronExpression(),
                    Boolean.TRUE.equals(req.getAutoLineage()), Boolean.TRUE.equals(req.getAutoMetadata()),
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

    public Map<String, Object> executeTask(String taskCode, String triggerType) {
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
        int batchSize = task.get("batch_size") instanceof Number n ? n.intValue() : 2000;
        int parallelism = task.get("parallelism") instanceof Number n ? n.intValue() : 4;
        long maxRowsPerSec = task.get("max_rows_per_sec") instanceof Number n ? n.longValue() : 0L;
        long maxBytesPerSec = task.get("max_bytes_per_sec") instanceof Number n ? n.longValue() : 0L;
        int maxSrcConc = task.get("max_source_concurrency") instanceof Number n ? n.intValue() : 0;
        List<Map<String, Object>> mappings = parseMappings(String.valueOf(task.get("field_mappings")));

        String selectSql = buildSelectSql(srcTable, mappings, whereClause, syncMode, incCol, prevWatermark);
        String srcEngine = datasourceService.loadEngineType(srcDs);
        DatasourceConfig srcCfg = datasourceService.loadDecryptedConfig(srcDs);
        String tgtEngine = datasourceService.loadEngineType(tgtDs);
        DatasourceConfig tgtCfg = datasourceService.loadDecryptedConfig(tgtDs);

        String status = "SUCCESS";
        String message;
        long readRows = 0;
        long writtenRows = 0;
        long rowsPerSec = 0;
        boolean usedAppender = false;
        String newWatermark = prevWatermark;

        try {
            HighSpeedSyncEngine.SyncExecutionResult exec = highSpeedSyncEngine.execute(
                    srcEngine, srcCfg, selectSql, tgtEngine, tgtCfg, tgtTable,
                    syncMode, pkCol, incCol, splitPk, batchSize, parallelism,
                    srcDs, maxRowsPerSec, maxBytesPerSec, maxSrcConc);
            readRows = exec.readRows();
            writtenRows = exec.writtenRows();
            rowsPerSec = exec.rowsPerSec();
            usedAppender = exec.usedDuckDbAppender();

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
            message = String.format("高速同步完成（%s，并发=%d，吞吐 %d 行/秒）",
                    usedAppender ? "DuckDBAppender" : "JDBC批量重写", exec.effectiveParallelism(), rowsPerSec);
        } catch (Exception e) {
            status = "FAILED";
            message = e.getMessage();
            log.error("Integration task [{}] failed: {}", taskCode, e.getMessage());
        }

        long costMs = System.currentTimeMillis() - start;
        metaJdbc.update(
                "INSERT INTO dmp_sync_execution_log (task_code, trigger_type, read_rows, written_rows, prev_watermark, new_watermark, status, message, duration_ms) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                taskCode, triggerType == null ? "MANUAL" : triggerType, readRows, writtenRows,
                prevWatermark, newWatermark, status, message, costMs);

        if ("FAILED".equals(status)) {
            throw new IllegalStateException("集成任务执行失败: " + message);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("taskCode", taskCode);
        summary.put("readRows", readRows);
        summary.put("writtenRows", writtenRows);
        summary.put("rowsPerSec", rowsPerSec);
        summary.put("usedDuckDbAppender", usedAppender);
        summary.put("prevWatermark", prevWatermark);
        summary.put("newWatermark", newWatermark);
        summary.put("durationMs", costMs);
        summary.put("status", status);
        return summary;
    }

    public List<Map<String, Object>> listLogs(String taskCode, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        if (taskCode != null && !taskCode.isBlank()) {
            return metaJdbc.queryForList(
                    "SELECT * FROM dmp_sync_execution_log WHERE task_code = ? ORDER BY id DESC LIMIT ?", taskCode, safeLimit);
        }
        return metaJdbc.queryForList("SELECT * FROM dmp_sync_execution_log ORDER BY id DESC LIMIT ?", safeLimit);
    }

    private String buildSelectSql(String srcTable, List<Map<String, Object>> mappings,
                                  String whereClause, String syncMode, String incCol, String prevWatermark) {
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
            conds.add(incCol + " > '" + prevWatermark.replace("'", "''") + "'");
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
