package com.minidmp.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.report.core.DatasetExecutor;
import com.minidmp.report.core.FormulaEngine;
import com.minidmp.report.core.ParamResolver;
import com.minidmp.report.core.ReportAsyncExportService;
import com.minidmp.report.core.ReportEngineService;
import com.minidmp.report.core.ReportGridEvaluator;
import com.minidmp.report.core.ReportSubscriptionService;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.CellSpec;
import com.minidmp.report.dsl.ReportModels.ReportSpec;
import com.minidmp.report.dsl.ReportModels.SheetSpec;
import com.minidmp.report.plugin.export.XlsxPoiRenderer;
import com.minidmp.report.plugin.function.FunctionRegistry;
import com.minidmp.report.spi.ReportRepository;
import com.minidmp.scheduler.AlertNotificationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * M5 异步大表导出任务中心 + 报表定时推送（Quartz + 飞书/钉钉通道）验证测试。
 */
class ChineseReportM5Test {

    @TempDir
    Path tempDir;

    private JdbcTemplate createInMemoryMetaJdbc() {
        String dbName = "m5_test_" + UUID.randomUUID().toString().replace("-", "");
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        return new JdbcTemplate(ds);
    }

    private ReportSpec buildSampleSpec() {
        ReportSpec spec = new ReportSpec();
        SheetSpec s1 = new SheetSpec();
        s1.setSheetId("sheet_1");
        s1.setName("经营日报");
        s1.setRows(2);
        s1.setCols(2);

        CellSpec c00 = new CellSpec();
        c00.setValue("指标");
        s1.getCells().put("0,0", c00);

        CellSpec c01 = new CellSpec();
        c01.setValue("数值");
        s1.getCells().put("0,1", c01);

        CellSpec c10 = new CellSpec();
        c10.setValue("总 GMV");
        s1.getCells().put("1,0", c10);

        CellSpec c11 = new CellSpec();
        c11.setValue("98500");
        s1.getCells().put("1,1", c11);

        spec.setSheets(List.of(s1));
        return spec;
    }

    private ReportEngineService createEngineService(ObjectMapper mapper) {
        ParamResolver paramResolver = new ParamResolver();
        DatasetExecutor datasetExecutor = new DatasetExecutor(List.of());
        FunctionRegistry fnReg = new FunctionRegistry(List.of());
        FormulaEngine formulaEngine = new FormulaEngine(fnReg);
        ReportGridEvaluator evaluator = new ReportGridEvaluator(paramResolver, formulaEngine, List.of());
        ReportRepository noopRepo = new NoopReportRepository(buildSampleSpec());
        return new ReportEngineService(paramResolver, datasetExecutor, evaluator, noopRepo, mapper, List.of(new XlsxPoiRenderer()));
    }

    @Test
    void testAsyncExportTaskLifecycleAndDownload() throws Exception {
        JdbcTemplate jdbc = createInMemoryMetaJdbc();
        ObjectMapper mapper = new ObjectMapper();
        ReportEngineService engine = createEngineService(mapper);

        ReportAsyncExportService exportService = new ReportAsyncExportService(jdbc, engine, mapper, tempDir);
        exportService.initTables();

        ReportExecContext ctx = new ReportExecContext();
        ctx.setReportId("rpt_m5_demo");
        ctx.setViewerUserId("data_team");
        ctx.setViewerRole("admin");

        Map<String, Object> submitted = exportService.submitExportTask(
                "rpt_m5_demo", "M5异步大表测试", buildSampleSpec(), Map.of(), "XLSX", ctx);
        String taskId = String.valueOf(submitted.get("taskId"));
        assertNotNull(taskId);

        // 等待异步线程完成（最长 5 秒）
        Map<String, Object> finalTask = null;
        for (int i = 0; i < 50; i++) {
            finalTask = exportService.getTask(taskId).orElseThrow();
            String st = String.valueOf(finalTask.get("status"));
            if ("SUCCESS".equals(st) || "FAILED".equals(st)) break;
            Thread.sleep(50);
        }

        assertNotNull(finalTask);
        assertEquals("SUCCESS", finalTask.get("status"), "Error: " + finalTask.get("errorMessage"));
        assertEquals(100, ((Number) finalTask.get("progress")).intValue());
        assertEquals(2, ((Number) finalTask.get("totalRows")).intValue());
        assertTrue(((Number) finalTask.get("fileSize")).longValue() > 200);

        var handle = exportService.resolveDownloadFile(taskId);
        assertTrue(Files.exists(handle.path()));
        assertTrue(handle.fileName().endsWith(".xlsx"));
    }

    @Test
    void testSubscriptionSaveAndImmediatePushDryRun() throws Exception {
        JdbcTemplate jdbc = createInMemoryMetaJdbc();
        ObjectMapper mapper = new ObjectMapper();
        ReportSpec spec = buildSampleSpec();
        ReportEngineService engine = createEngineService(mapper);

        AlertNotificationService alertService = new AlertNotificationService(jdbc, mapper);
        alertService.initTablesAndSeed();

        ReportAsyncExportService exportService = new ReportAsyncExportService(jdbc, engine, mapper, tempDir);
        exportService.initTables();

        ReportRepository stubRepo = new NoopReportRepository(spec);
        // 单元测试无需启动 Quartz 线程，传 null 验证订阅持久化、生成文件与 mock:// 推送闭环
        ReportSubscriptionService subService = new ReportSubscriptionService(
                jdbc, null, stubRepo, exportService, alertService, mapper);
        subService.initTablesAndRestoreJobs();

        Map<String, Object> saved = subService.saveSubscription(Map.of(
                "subName", "每日晨报飞书推送",
                "reportId", "rpt_m5_demo",
                "cronExpression", "0 30 8 * * ?",
                "exportFormat", "XLSX",
                "channelCode", "alert_feishu_ops",
                "viewerRole", "admin",
                "enabled", true
        ), "data_team");

        String subId = String.valueOf(saved.get("subId"));
        assertNotNull(subId);

        Map<String, Object> pushRes = subService.executeSubscription(subId, "MANUAL");
        assertEquals("DRY_RUN", pushRes.get("status"));
        assertNotNull(pushRes.get("exportTaskId"));

        // 校验生成的推送附件可读
        var handle = exportService.resolveDownloadFile(String.valueOf(pushRes.get("exportTaskId")));
        assertTrue(Files.exists(handle.path()));

        // 校验推送日志与告警审计表均已记录
        List<Map<String, Object>> logs = subService.listPushLogs("rpt_m5_demo", subId, 10);
        assertEquals(1, logs.size());
        assertEquals("DRY_RUN", logs.get(0).get("status"));
        assertFalse(alertService.listAlertLogs(10).isEmpty());
    }

    private static final class NoopReportRepository implements ReportRepository {
        private final ReportSpec spec;
        NoopReportRepository(ReportSpec spec) { this.spec = spec; }

        @Override public List<Map<String, Object>> listAll(String keyword, String status) { return List.of(); }
        @Override public Optional<Map<String, Object>> findById(String reportId) {
            return Optional.of(Map.of("reportId", reportId, "name", "经营日报测试", "spec", spec));
        }
        @Override public Optional<Map<String, Object>> findPublishedByShortCode(String shortCode) { return Optional.empty(); }
        @Override public Map<String, Object> saveDraft(Map<String, Object> payload, String operator) { return Map.of(); }
        @Override public Map<String, Object> publishVersion(String reportId, String changeLog, String operator) { return Map.of(); }
        @Override public List<Map<String, Object>> listVersions(String reportId) { return List.of(); }
        @Override public Map<String, Object> rollbackToVersion(String reportId, int versionNo, String operator) { return Map.of(); }
        @Override public boolean deleteById(String reportId) { return false; }
        @Override public void recordExecLog(String traceId, String reportId, Integer versionNo, String accessMode, String viewerUserId, String viewerRole, String paramsJson, int totalRows, int totalCols, long durationMs, String status, String errorMessage) {}
        @Override public List<Map<String, Object>> listExecLogs(String reportId, int limit) { return List.of(); }
    }
}
