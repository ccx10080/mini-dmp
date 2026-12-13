package com.minidmp.report.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.common.DmpExecutorPools;
import com.minidmp.report.core.model.ReportCoreModels.EvaluatedGrid;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.ReportSpec;
import com.minidmp.report.spi.ExportRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * M5 异步大表导出任务中心服务：
 * 1. 基于全局隔离线程池 DmpExecutorPools.reportAsyncPool() 异步生成多 Sheet .xlsx / .pdf，不阻塞 HTTP 线程
 * 2. 将任务状态、进度（0-100%）、行数、文件大小与本地文件句柄持久化至 H2 表 dmp_report_export_task
 * 3. 严格透传查看人身份与角色（viewerUserId / viewerRole / viewerRegion），保证异步导出与在线预览 RLS/CLS 一致
 */
@Service
public class ReportAsyncExportService {

    private static final Logger log = LoggerFactory.getLogger(ReportAsyncExportService.class);

    private final JdbcTemplate metaJdbc;
    private final ReportEngineService engineService;
    private final ObjectMapper objectMapper;
    private final Path exportDir;

    @Autowired
    public ReportAsyncExportService(JdbcTemplate metaJdbc,
                                    ReportEngineService engineService,
                                    ObjectMapper objectMapper) {
        this(metaJdbc, engineService, objectMapper, Paths.get("data", "report-exports"));
    }

    public ReportAsyncExportService(JdbcTemplate metaJdbc,
                                    ReportEngineService engineService,
                                    ObjectMapper objectMapper,
                                    Path exportDir) {
        this.metaJdbc = metaJdbc;
        this.engineService = engineService;
        this.objectMapper = objectMapper;
        this.exportDir = exportDir;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void initTables() {
        try {
            Files.createDirectories(exportDir);
            metaJdbc.execute(
                    "CREATE TABLE IF NOT EXISTS dmp_report_export_task (" +
                    "task_id VARCHAR(64) PRIMARY KEY, " +
                    "report_id VARCHAR(64) NOT NULL, " +
                    "report_name VARCHAR(256) NOT NULL, " +
                    "format VARCHAR(16) NOT NULL DEFAULT 'XLSX', " +
                    "status VARCHAR(24) NOT NULL DEFAULT 'PENDING', " +
                    "progress INT NOT NULL DEFAULT 0, " +
                    "total_rows INT NOT NULL DEFAULT 0, " +
                    "total_cols INT NOT NULL DEFAULT 0, " +
                    "file_name VARCHAR(256), " +
                    "file_path VARCHAR(512), " +
                    "file_size BIGINT NOT NULL DEFAULT 0, " +
                    "viewer_user_id VARCHAR(64), " +
                    "viewer_role VARCHAR(64), " +
                    "params_json CLOB, " +
                    "duration_ms BIGINT NOT NULL DEFAULT 0, " +
                    "error_message VARCHAR(1024), " +
                    "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, " +
                    "finished_at TIMESTAMP, " +
                    "expires_at TIMESTAMP)");
        } catch (Exception e) {
            log.warn("Init dmp_report_export_task skipped: {}", e.getMessage());
        }
    }

    /**
     * 提交异步导出任务，立即返回 taskId，后台线程池异步执行并写入本地文件。
     */
    public Map<String, Object> submitExportTask(String reportId, String reportName, ReportSpec spec,
                                                Map<String, Object> params, String format, ReportExecContext ctx) {
        String safeFormat = (format == null || format.isBlank()) ? "XLSX" : format.trim().toUpperCase();
        ExportRenderer renderer = engineService.getRenderer(safeFormat);
        String taskId = "exp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String safeName = (reportName == null || reportName.isBlank() ? reportId : reportName).trim();
        String fileName = safeName + renderer.fileExtension();

        insertTaskRow(taskId, reportId, safeName, safeFormat, fileName, params, ctx);

        DmpExecutorPools.reportAsyncPool().submit(() -> runExportJob(taskId, spec, params, safeFormat, renderer, ctx));
        return getTask(taskId).orElse(Map.of("taskId", taskId, "status", "PENDING"));
    }

    /**
     * 同步执行一次导出并落盘（供定时推送任务生成可下载附件链接）。
     */
    public Map<String, Object> executeSyncForPush(String reportId, String reportName, ReportSpec spec,
                                                  Map<String, Object> params, String format, ReportExecContext ctx) {
        String safeFormat = (format == null || format.isBlank()) ? "XLSX" : format.trim().toUpperCase();
        ExportRenderer renderer = engineService.getRenderer(safeFormat);
        String taskId = "exp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String safeName = (reportName == null || reportName.isBlank() ? reportId : reportName).trim();
        String fileName = safeName + renderer.fileExtension();

        insertTaskRow(taskId, reportId, safeName, safeFormat, fileName, params, ctx);
        runExportJob(taskId, spec, params, safeFormat, renderer, ctx);
        return getTask(taskId).orElseThrow(() -> new IllegalStateException("导出任务记录丢失: " + taskId));
    }

    private void insertTaskRow(String taskId, String reportId, String reportName, String format,
                               String fileName, Map<String, Object> params, ReportExecContext ctx) {
        String paramsJson = "{}";
        try {
            paramsJson = objectMapper.writeValueAsString(params == null ? Map.of() : params);
        } catch (Exception ignored) {
        }
        Timestamp expiresAt = Timestamp.valueOf(LocalDateTime.now().plusHours(24));
        metaJdbc.update(
                "INSERT INTO dmp_report_export_task " +
                "(task_id, report_id, report_name, format, status, progress, file_name, viewer_user_id, viewer_role, params_json, expires_at) " +
                "VALUES (?, ?, ?, ?, 'PENDING', 5, ?, ?, ?, ?, ?)",
                taskId, reportId, reportName, format, fileName,
                ctx.getViewerUserId(), ctx.getViewerRole(), paramsJson, expiresAt);
    }

    private void runExportJob(String taskId, ReportSpec spec, Map<String, Object> params,
                              String format, ExportRenderer renderer, ReportExecContext ctx) {
        long start = System.currentTimeMillis();
        try {
            metaJdbc.update("UPDATE dmp_report_export_task SET status='RUNNING', progress=20 WHERE task_id=?", taskId);
            Files.createDirectories(exportDir);

            List<EvaluatedGrid> grids = engineService.executeAllSheets(spec, params, ctx);
            metaJdbc.update("UPDATE dmp_report_export_task SET progress=65 WHERE task_id=?", taskId);

            Path targetFile = exportDir.resolve(taskId + renderer.fileExtension()).toAbsolutePath().normalize();
            try (OutputStream out = Files.newOutputStream(targetFile)) {
                renderer.renderWorkbook(spec, grids, ctx, out);
            }

            int totalRows = grids.stream().mapToInt(EvaluatedGrid::getTotalRows).sum();
            int maxCols = grids.stream().mapToInt(EvaluatedGrid::getTotalCols).max().orElse(0);
            long fileSize = Files.size(targetFile);
            long elapsed = System.currentTimeMillis() - start;

            metaJdbc.update(
                    "UPDATE dmp_report_export_task SET status='SUCCESS', progress=100, total_rows=?, total_cols=?, " +
                    "file_path=?, file_size=?, duration_ms=?, finished_at=CURRENT_TIMESTAMP WHERE task_id=?",
                    totalRows, maxCols, targetFile.toString(), fileSize, elapsed, taskId);
            log.info("Async report export [{}] ({}) succeeded: {} rows, {} bytes in {}ms",
                    taskId, format, totalRows, fileSize, elapsed);
        } catch (Exception e) {
            long elapsed = System.currentTimeMillis() - start;
            String err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (err.length() > 950) err = err.substring(0, 950);
            metaJdbc.update(
                    "UPDATE dmp_report_export_task SET status='FAILED', progress=100, duration_ms=?, error_message=?, " +
                    "finished_at=CURRENT_TIMESTAMP WHERE task_id=?",
                    elapsed, err, taskId);
            log.error("Async report export [{}] failed: {}", taskId, err);
        }
    }

    public List<Map<String, Object>> listTasks(String reportId, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 100);
        List<Map<String, Object>> rows;
        if (reportId != null && !reportId.isBlank()) {
            rows = metaJdbc.queryForList(
                    "SELECT * FROM dmp_report_export_task WHERE report_id = ? ORDER BY created_at DESC LIMIT ?",
                    reportId.trim(), safeLimit);
        } else {
            rows = metaJdbc.queryForList(
                    "SELECT * FROM dmp_report_export_task ORDER BY created_at DESC LIMIT ?", safeLimit);
        }
        return rows.stream().map(this::toCamelMap).toList();
    }

    public Optional<Map<String, Object>> getTask(String taskId) {
        List<Map<String, Object>> rows = metaJdbc.queryForList(
                "SELECT * FROM dmp_report_export_task WHERE task_id = ?", taskId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(toCamelMap(rows.get(0)));
    }

    public record ExportFileHandle(Path path, String fileName, String contentType) {}

    public ExportFileHandle resolveDownloadFile(String taskId) {
        Map<String, Object> task = getTask(taskId)
                .orElseThrow(() -> new IllegalArgumentException("导出任务不存在: " + taskId));
        if (!"SUCCESS".equals(task.get("status"))) {
            throw new IllegalStateException("导出任务尚未完成，当前状态: " + task.get("status"));
        }
        String pathStr = String.valueOf(task.get("filePath") == null ? "" : task.get("filePath"));
        Path p = Paths.get(pathStr).toAbsolutePath().normalize();
        if (!Files.exists(p)) {
            throw new IllegalStateException("导出文件已过期或被清理，请重新提交导出任务");
        }
        ExportRenderer renderer = engineService.getRenderer(String.valueOf(task.get("format")));
        return new ExportFileHandle(p, String.valueOf(task.get("fileName")), renderer.contentType());
    }

    public boolean deleteTask(String taskId) {
        getTask(taskId).ifPresent(t -> {
            Object fp = t.get("filePath");
            if (fp != null && !String.valueOf(fp).isBlank()) {
                try {
                    Files.deleteIfExists(Paths.get(String.valueOf(fp)));
                } catch (Exception ignored) {
                }
            }
        });
        return metaJdbc.update("DELETE FROM dmp_report_export_task WHERE task_id = ?", taskId) > 0;
    }

    private Map<String, Object> toCamelMap(Map<String, Object> row) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("taskId", row.get("task_id"));
        m.put("reportId", row.get("report_id"));
        m.put("reportName", row.get("report_name"));
        m.put("format", row.get("format"));
        m.put("status", row.get("status"));
        m.put("progress", row.get("progress"));
        m.put("totalRows", row.get("total_rows"));
        m.put("totalCols", row.get("total_cols"));
        m.put("fileName", row.get("file_name"));
        m.put("filePath", row.get("file_path"));
        m.put("fileSize", row.get("file_size"));
        m.put("viewerUserId", row.get("viewer_user_id"));
        m.put("viewerRole", row.get("viewer_role"));
        m.put("durationMs", row.get("duration_ms"));
        m.put("errorMessage", row.get("error_message"));
        m.put("createdAt", row.get("created_at"));
        m.put("finishedAt", row.get("finished_at"));
        m.put("expiresAt", row.get("expires_at"));
        m.put("downloadUrl", "/api/v1/reports/exports/" + row.get("task_id") + "/download");
        return m;
    }
}
