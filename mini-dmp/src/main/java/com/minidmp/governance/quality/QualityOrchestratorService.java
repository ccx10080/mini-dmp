package com.minidmp.governance.quality;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.governance.model.DqcRuleRequest;
import com.minidmp.governance.quality.evaluator.StaticThresholdEvaluator;
import com.minidmp.governance.quality.executor.QualityExecutorRouter;
import com.minidmp.governance.quality.spi.QualityCheckExecutor;
import com.minidmp.governance.quality.spi.QualityEventListener;
import com.minidmp.governance.quality.spi.QualityRuleContext;
import com.minidmp.governance.quality.spi.QualityRuleTemplate;
import com.minidmp.governance.quality.spi.ThresholdEvalResult;
import com.minidmp.governance.quality.spi.ThresholdEvaluator;
import com.minidmp.governance.quality.template.QualityRuleTemplateRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 数据质量核心编排服务：
 * - 基于 4 大正交 SPI（模板、多引擎执行器、阈值判定器、事件监听器）实现高内聚低耦合编排；
 * - 支持规则编辑/启停/Dry-Run 试跑、Collect-Then-Gate 汇总门禁、${biz_date} 分区变量与 Top-N 坏数据抽样。
 */
@Service
public class QualityOrchestratorService {

    private static final Logger log = LoggerFactory.getLogger(QualityOrchestratorService.class);
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate metaJdbc;
    private final ObjectMapper objectMapper;
    private final QualityRuleTemplateRegistry templateRegistry;
    private final QualityExecutorRouter executorRouter;
    private final Map<String, ThresholdEvaluator> evaluators = new LinkedHashMap<>();
    private final List<QualityEventListener> listeners;
    private volatile boolean schemaInitialized = false;

    @Autowired
    public QualityOrchestratorService(JdbcTemplate metaJdbc,
                                      ObjectMapper objectMapper,
                                      QualityRuleTemplateRegistry templateRegistry,
                                      QualityExecutorRouter executorRouter,
                                      List<ThresholdEvaluator> evaluatorList,
                                      List<QualityEventListener> listeners) {
        this.metaJdbc = metaJdbc;
        this.objectMapper = objectMapper;
        this.templateRegistry = templateRegistry;
        this.executorRouter = executorRouter;
        if (evaluatorList != null) {
            for (ThresholdEvaluator ev : evaluatorList) {
                this.evaluators.put(ev.mode().toUpperCase(Locale.ROOT), ev);
            }
        }
        if (!this.evaluators.containsKey("STATIC")) {
            this.evaluators.put("STATIC", new StaticThresholdEvaluator());
        }
        this.listeners = listeners == null ? List.of() : listeners;
    }

    public void ensureSchema() {
        if (schemaInitialized) return;
        synchronized (this) {
            if (schemaInitialized) return;
            tryAlter("ALTER TABLE dmp_dqc_rule ADD COLUMN IF NOT EXISTS rule_name VARCHAR(128)");
            tryAlter("ALTER TABLE dmp_dqc_rule ADD COLUMN IF NOT EXISTS dimension VARCHAR(32) DEFAULT 'ACCURACY'");
            tryAlter("ALTER TABLE dmp_dqc_rule ADD COLUMN IF NOT EXISTS threshold_mode VARCHAR(32) DEFAULT 'STATIC'");
            tryAlter("ALTER TABLE dmp_dqc_rule ADD COLUMN IF NOT EXISTS threshold_expr VARCHAR(128) DEFAULT '== 0'");
            tryAlter("ALTER TABLE dmp_dqc_rule ADD COLUMN IF NOT EXISTS partition_expr VARCHAR(512)");
            tryAlter("ALTER TABLE dmp_dqc_rule ADD COLUMN IF NOT EXISTS sample_sql TEXT");
            tryAlter("ALTER TABLE dmp_dqc_rule ADD COLUMN IF NOT EXISTS sample_limit INT DEFAULT 20");
            tryAlter("ALTER TABLE dmp_dqc_rule ADD COLUMN IF NOT EXISTS alert_channel_code VARCHAR(64)");

            tryAlter("ALTER TABLE dmp_dqc_execution_log ADD COLUMN IF NOT EXISTS run_batch_id VARCHAR(64)");
            tryAlter("ALTER TABLE dmp_dqc_execution_log ADD COLUMN IF NOT EXISTS baseline_value DECIMAL(24, 6)");
            tryAlter("ALTER TABLE dmp_dqc_execution_log ADD COLUMN IF NOT EXISTS deviation_pct DECIMAL(12, 4)");
            tryAlter("ALTER TABLE dmp_dqc_execution_log ADD COLUMN IF NOT EXISTS sample_rows_json TEXT");
            tryAlter("ALTER TABLE dmp_dqc_execution_log ADD COLUMN IF NOT EXISTS engine_type VARCHAR(32)");
            schemaInitialized = true;
        }
    }

    private void tryAlter(String ddl) {
        try {
            metaJdbc.execute(ddl);
        } catch (Exception ignored) {
            // 字段已存在或方言差异时忽略
        }
    }

    public List<Map<String, Object>> listTemplates() {
        return templateRegistry.listTemplateMetadata();
    }

    public List<String> listExecutors() {
        return executorRouter.listExecutorTypes();
    }

    public List<Map<String, Object>> listRules(Long tableId, String dimension, Boolean enabledOnly) {
        ensureSchema();
        StringBuilder sql = new StringBuilder("""
                SELECT id, rule_code, rule_name, table_id, column_name, rule_type,
                       COALESCE(dimension, 'ACCURACY') AS dimension,
                       COALESCE(threshold_mode, 'STATIC') AS threshold_mode,
                       COALESCE(threshold_expr, '== 0') AS threshold_expr,
                       partition_expr, check_expr, sample_sql,
                       COALESCE(sample_limit, 20) AS sample_limit,
                       severity, alert_channels, alert_channel_code, enabled, owner, updated_at
                FROM dmp_dqc_rule WHERE 1=1
                """);
        List<Object> args = new ArrayList<>();
        if (tableId != null) {
            sql.append(" AND table_id = ?");
            args.add(tableId);
        }
        if (dimension != null && !dimension.isBlank()) {
            sql.append(" AND UPPER(COALESCE(dimension, 'ACCURACY')) = ?");
            args.add(dimension.trim().toUpperCase(Locale.ROOT));
        }
        if (Boolean.TRUE.equals(enabledOnly)) {
            sql.append(" AND enabled = TRUE");
        }
        sql.append(" ORDER BY id ASC");

        List<Map<String, Object>> rows = metaJdbc.queryForList(sql.toString(), args.toArray());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            out.add(normalizeRuleRow(r));
        }
        return out;
    }

    public Map<String, Object> createRule(DqcRuleRequest req) {
        ensureSchema();
        CompiledRule compiled = compileRule(req);
        metaJdbc.update("""
                INSERT INTO dmp_dqc_rule
                    (rule_code, rule_name, table_id, column_name, rule_type, dimension,
                     threshold_mode, threshold_expr, partition_expr, check_expr, sample_sql, sample_limit,
                     severity, alert_channels, enabled, owner)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                req.getRuleCode().trim(),
                compiled.ruleName(),
                req.getTableId(),
                trimOrNull(req.getColumnName()),
                compiled.canonicalType(),
                compiled.dimension(),
                compiled.thresholdMode(),
                compiled.thresholdExpr(),
                trimOrNull(req.getPartitionExpr()),
                compiled.checkSql(),
                trimOrNull(compiled.sampleSql()),
                compiled.sampleLimit(),
                compiled.severity(),
                req.getAlertChannels() == null ? "[]" : req.getAlertChannels(),
                req.getEnabled() == null ? Boolean.TRUE : req.getEnabled(),
                req.getOwner() == null || req.getOwner().isBlank() ? "data_team" : req.getOwner().trim());
        return findRuleByCode(req.getRuleCode().trim());
    }

    public Map<String, Object> updateRule(Long ruleId, DqcRuleRequest req) {
        ensureSchema();
        CompiledRule compiled = compileRule(req);
        int updated = metaJdbc.update("""
                UPDATE dmp_dqc_rule
                SET rule_code = ?, rule_name = ?, table_id = ?, column_name = ?, rule_type = ?,
                    dimension = ?, threshold_mode = ?, threshold_expr = ?, partition_expr = ?,
                    check_expr = ?, sample_sql = ?, sample_limit = ?, severity = ?,
                    alert_channels = ?, enabled = ?, owner = ?, updated_at = CURRENT_TIMESTAMP
                WHERE id = ?
                """,
                req.getRuleCode().trim(),
                compiled.ruleName(),
                req.getTableId(),
                trimOrNull(req.getColumnName()),
                compiled.canonicalType(),
                compiled.dimension(),
                compiled.thresholdMode(),
                compiled.thresholdExpr(),
                trimOrNull(req.getPartitionExpr()),
                compiled.checkSql(),
                trimOrNull(compiled.sampleSql()),
                compiled.sampleLimit(),
                compiled.severity(),
                req.getAlertChannels() == null ? "[]" : req.getAlertChannels(),
                req.getEnabled() == null ? Boolean.TRUE : req.getEnabled(),
                req.getOwner() == null || req.getOwner().isBlank() ? "data_team" : req.getOwner().trim(),
                ruleId);
        if (updated == 0) {
            throw new IllegalArgumentException("未找到指定的 DQC 规则: id=" + ruleId);
        }
        return findRuleById(ruleId);
    }

    public Map<String, Object> toggleRule(Long ruleId, boolean enabled) {
        ensureSchema();
        int updated = metaJdbc.update(
                "UPDATE dmp_dqc_rule SET enabled = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                enabled, ruleId);
        if (updated == 0) {
            throw new IllegalArgumentException("未找到指定的 DQC 规则: id=" + ruleId);
        }
        return findRuleById(ruleId);
    }

    public void deleteRule(Long ruleId) {
        ensureSchema();
        metaJdbc.update("DELETE FROM dmp_dqc_execution_log WHERE rule_id = ?", ruleId);
        metaJdbc.update("DELETE FROM dmp_dqc_rule WHERE id = ?", ruleId);
    }

    public List<Map<String, Object>> listLogs(Long tableId, int limit) {
        ensureSchema();
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        String baseSql = """
                SELECT l.id, l.rule_id, r.rule_code, r.rule_name, r.table_id,
                       COALESCE(r.dimension, 'ACCURACY') AS dimension,
                       r.severity, l.run_batch_id, l.biz_date, l.actual_value,
                       l.expected_desc, l.baseline_value, l.deviation_pct,
                       l.status, l.error_message, l.engine_type, l.executed_ms, l.executed_at,
                       CASE WHEN l.sample_rows_json IS NOT NULL AND LENGTH(l.sample_rows_json) > 2 THEN TRUE ELSE FALSE END AS has_samples
                FROM dmp_dqc_execution_log l
                JOIN dmp_dqc_rule r ON l.rule_id = r.id
                """;
        List<Map<String, Object>> rows;
        if (tableId != null) {
            rows = metaJdbc.queryForList(baseSql + " WHERE r.table_id = ? ORDER BY l.executed_at DESC, l.id DESC LIMIT ?", tableId, safeLimit);
        } else {
            rows = metaJdbc.queryForList(baseSql + " ORDER BY l.executed_at DESC, l.id DESC LIMIT ?", safeLimit);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            out.add(normalizeLogRow(r));
        }
        return out;
    }

    /**
     * 查询某条质量校验日志留存的 Top-N 坏数据抽样明细。
     */
    public Map<String, Object> getLogSamples(Long logId) {
        ensureSchema();
        List<Map<String, Object>> rows = metaJdbc.queryForList("""
                SELECT l.id, l.rule_id, r.rule_code, r.table_id, l.status, l.actual_value,
                       l.expected_desc, l.error_message, l.sample_rows_json, l.executed_at
                FROM dmp_dqc_execution_log l
                JOIN dmp_dqc_rule r ON l.rule_id = r.id
                WHERE l.id = ?
                """, logId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("未找到指定的 DQC 执行日志: id=" + logId);
        }
        Map<String, Object> r = rows.get(0);
        List<Map<String, Object>> samples = parseSampleJson(str(r.get("sample_rows_json")));
        List<String> columns = samples.isEmpty() ? List.of() : new ArrayList<>(samples.get(0).keySet());

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("logId", r.get("id"));
        resp.put("ruleCode", r.get("rule_code"));
        resp.put("tableId", r.get("table_id"));
        resp.put("status", r.get("status"));
        resp.put("actualValue", r.get("actual_value"));
        resp.put("expectedDesc", r.get("expected_desc"));
        resp.put("errorMessage", r.get("error_message"));
        resp.put("executedAt", formatTs(r.get("executed_at")));
        resp.put("sampleCount", samples.size());
        resp.put("columns", columns);
        resp.put("rows", samples);
        return resp;
    }

    /**
     * 规则保存前 Dry-Run 试跑：复用真实模板 + 多引擎下推 + 阈值判定 + 坏数据抽样，不落库、不告警、不阻断。
     */
    public Map<String, Object> dryRunRule(DqcRuleRequest req, String bizDate) {
        ensureSchema();
        CompiledRule compiled = compileRule(req);
        TableMeta meta = loadTableMeta(req.getTableId());
        String effectiveBizDate = (bizDate == null || bizDate.isBlank()) ? req.getBizDate() : bizDate;

        QualityRuleContext ctx = new QualityRuleContext(
                req.getTableId(), meta.datasourceId(), meta.datasourceCode(), meta.engineType(),
                meta.fullTable(), trimOrNull(req.getColumnName()), compiled.canonicalType(),
                compiled.checkSql(), trimOrNull(req.getPartitionExpr()), compiled.thresholdMode(),
                compiled.thresholdExpr(), compiled.sampleSql(), compiled.sampleLimit(), effectiveBizDate);

        Map<String, Object> execRes = executeOneRule(
                null,
                req.getRuleCode() == null || req.getRuleCode().isBlank() ? "dry_run_preview" : req.getRuleCode().trim(),
                compiled.dimension(),
                compiled.severity(),
                "[]",
                ctx,
                "dryrun-" + UUID.randomUUID().toString().substring(0, 8),
                true);
        execRes.put("compiledCheckSql", ctx.resolveVars(compiled.checkSql()));
        execRes.put("compiledSampleSql", compiled.sampleSql() == null ? null : ctx.resolveVars(compiled.sampleSql()));
        execRes.put("dryRun", true);
        return execRes;
    }

    /**
     * 执行单条已保存的规则（不抛出 BLOCK 异常，直接返回明细结果供 UI 展示）。
     */
    public Map<String, Object> runSingleRule(Long ruleId, String bizDate) {
        ensureSchema();
        Map<String, Object> rule = findRuleById(ruleId);
        Long tableId = ((Number) rule.get("table_id")).longValue();
        TableMeta meta = loadTableMeta(tableId);
        String batchId = "dqc-" + UUID.randomUUID().toString().substring(0, 8);
        QualityRuleContext ctx = contextFromRuleRow(rule, meta, bizDate);
        Map<String, Object> item = executeOneRule(
                ruleId,
                str(rule.get("rule_code")),
                str(rule.get("dimension")),
                str(rule.get("severity")),
                str(rule.get("alert_channels")),
                ctx,
                batchId,
                false);
        List<String> blocked = "BLOCKED".equals(item.get("status")) ? List.of(str(rule.get("rule_code"))) : List.of();
        publishCompletedEvent(new QualityEventListener.QualityCheckCompletedEvent(
                batchId, tableId, meta.fullTable(), false, List.of(item), blocked));
        return item;
    }

    /**
     * Collect-Then-Gate 汇总门禁执行：执行目标表全部启用规则，完整记录所有结果与坏数据样本，最后再统一判定是否阻断。
     */
    public List<Map<String, Object>> runRulesForTable(Long tableId, String bizDate, boolean throwOnBlock) {
        ensureSchema();
        TableMeta meta = loadTableMeta(tableId);
        List<Map<String, Object>> rules = listRules(tableId, null, true);
        String batchId = "dqc-" + UUID.randomUUID().toString().substring(0, 8);

        List<Map<String, Object>> results = new ArrayList<>();
        List<String> blockedCodes = new ArrayList<>();
        List<String> blockedDetails = new ArrayList<>();

        for (Map<String, Object> rule : rules) {
            Long ruleId = ((Number) rule.get("id")).longValue();
            String ruleCode = str(rule.get("rule_code"));
            String dimension = str(rule.get("dimension"));
            String severity = str(rule.get("severity"));
            String alertChannels = str(rule.get("alert_channels"));
            QualityRuleContext ctx = contextFromRuleRow(rule, meta, bizDate);

            Map<String, Object> item = executeOneRule(ruleId, ruleCode, dimension, severity, alertChannels, ctx, batchId, false);
            results.add(item);

            if ("BLOCKED".equals(item.get("status"))) {
                blockedCodes.add(ruleCode);
                blockedDetails.add(ruleCode + "(" + item.getOrDefault("errorMessage", "未通过") + ")");
            }
        }

        publishCompletedEvent(new QualityEventListener.QualityCheckCompletedEvent(
                batchId, tableId, meta.fullTable(), false, results, blockedCodes));

        if (throwOnBlock && !blockedDetails.isEmpty()) {
            throw new IllegalStateException("DQC 强阻断规则未通过(" + blockedDetails.size() + "条): " + String.join("; ", blockedDetails));
        }
        return results;
    }

    private Map<String, Object> executeOneRule(Long ruleId,
                                               String ruleCode,
                                               String dimension,
                                               String severity,
                                               String alertChannels,
                                               QualityRuleContext ctx,
                                               String batchId,
                                               boolean dryRun) {
        long start = System.currentTimeMillis();
        QualityCheckExecutor executor = executorRouter.route(ctx.engineType());
        String resolvedCheckSql = ctx.resolveVars(ctx.checkExpr());

        double actualValue = 0.0;
        ThresholdEvalResult eval;
        List<Map<String, Object>> sampleRows = List.of();
        String execError = null;

        try {
            List<Map<String, Object>> queryRows = executor.executeQuery(ctx, resolvedCheckSql);
            if (!queryRows.isEmpty()) {
                Object firstVal = queryRows.get(0).values().iterator().next();
                if (firstVal instanceof Number n) {
                    actualValue = n.doubleValue();
                } else if (firstVal != null) {
                    actualValue = Double.parseDouble(String.valueOf(firstVal).trim());
                }
            }

            ThresholdEvaluator evaluator = evaluators.getOrDefault(
                    ctx.thresholdMode() == null ? "STATIC" : ctx.thresholdMode().toUpperCase(Locale.ROOT),
                    evaluators.get("STATIC"));
            List<Double> history = ruleId == null ? List.of() : loadRecentHistoryValues(ruleId, 30);
            eval = evaluator.evaluate(actualValue, ctx.thresholdExpr(), severity, history);

            if (!eval.passed()) {
                sampleRows = fetchSampleRows(ctx, executor);
            }
        } catch (Exception e) {
            execError = "SQL 执行异常: " + e.getMessage();
            String st = "BLOCK".equalsIgnoreCase(severity) ? "BLOCKED" : "FAILED";
            eval = new ThresholdEvalResult(false, st, ctx.thresholdExpr(), execError, null, null);
        }

        long costMs = System.currentTimeMillis() - start;
        String finalMsg = execError != null ? execError : eval.message();
        String sampleJson = sampleRows.isEmpty() ? null : toJson(sampleRows);

        Long logId = null;
        if (!dryRun && ruleId != null) {
            metaJdbc.update("""
                    INSERT INTO dmp_dqc_execution_log
                        (rule_id, run_batch_id, biz_date, actual_value, expected_desc,
                         baseline_value, deviation_pct, status, error_message,
                         sample_rows_json, engine_type, executed_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    ruleId, batchId, LocalDate.parse(ctx.effectiveBizDate()), actualValue, eval.expectedDesc(),
                    eval.baselineValue(), eval.deviationPct(), eval.status(), finalMsg,
                    sampleJson, executor.executorType(), costMs);
            try {
                logId = metaJdbc.queryForObject("SELECT MAX(id) FROM dmp_dqc_execution_log WHERE rule_id = ?", Long.class, ruleId);
            } catch (Exception ignored) {
            }
        }

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("logId", logId);
        item.put("ruleId", ruleId);
        item.put("ruleCode", ruleCode);
        item.put("dimension", dimension);
        item.put("severity", severity);
        item.put("engineType", executor.executorType());
        item.put("actualValue", actualValue);
        item.put("anomalyCount", Math.round(actualValue));
        item.put("expectedDesc", eval.expectedDesc());
        item.put("baselineValue", eval.baselineValue());
        item.put("deviationPct", eval.deviationPct());
        item.put("status", eval.status());
        item.put("passed", eval.passed());
        item.put("errorMessage", finalMsg);
        item.put("sampleCount", sampleRows.size());
        item.put("sampleRows", sampleRows);
        item.put("executedMs", costMs);
        item.put("runBatchId", batchId);
        item.put("alertChannels", alertChannels);
        return item;
    }

    private List<Map<String, Object>> fetchSampleRows(QualityRuleContext ctx, QualityCheckExecutor executor) {
        String sampleSql = ctx.sampleSql();
        if (sampleSql == null || sampleSql.isBlank()) {
            try {
                QualityRuleTemplate tpl = templateRegistry.resolve(ctx.ruleType());
                sampleSql = tpl.buildSampleSql(ctx);
            } catch (Exception ignored) {
                sampleSql = null;
            }
        }
        if (sampleSql == null || sampleSql.isBlank()) {
            return List.of();
        }
        try {
            List<Map<String, Object>> rows = executor.executeQuery(ctx, ctx.resolveVars(sampleSql));
            int limit = ctx.safeSampleLimit();
            if (rows.size() > limit) {
                return new ArrayList<>(rows.subList(0, limit));
            }
            return rows;
        } catch (Exception e) {
            log.debug("Failed to fetch DQC bad-row samples for {}: {}", ctx.fullTable(), e.getMessage());
            return List.of();
        }
    }

    private CompiledRule compileRule(DqcRuleRequest req) {
        TableMeta meta = loadTableMeta(req.getTableId());
        QualityRuleTemplate tpl = templateRegistry.resolve(req.getRuleType());
        String canonicalType = tpl.code();
        String dimension = (req.getDimension() == null || req.getDimension().isBlank())
                ? tpl.dimension() : req.getDimension().trim().toUpperCase(Locale.ROOT);
        String thresholdMode = (req.getThresholdMode() == null || req.getThresholdMode().isBlank())
                ? "STATIC" : req.getThresholdMode().trim().toUpperCase(Locale.ROOT);

        String rawCheck = req.getCheckExpr() == null ? "" : req.getCheckExpr().trim();
        String thresholdExpr = req.getThresholdExpr() == null ? "" : req.getThresholdExpr().trim();

        // 向后兼容旧 ROW_COUNT_MIN：若用户将最小行数写在 checkExpr（纯数字）且未填 thresholdExpr，自动转为 ">= N"
        if ("ROW_COUNT".equals(canonicalType) && thresholdExpr.isEmpty() && rawCheck.matches("\\d+(\\.\\d+)?")) {
            thresholdExpr = ">= " + rawCheck;
            rawCheck = "";
        }
        if (thresholdExpr.isEmpty()) {
            thresholdExpr = tpl.defaultThresholdExpr();
        }

        int sampleLimit = Math.min(Math.max(req.getSampleLimit() == null ? 20 : req.getSampleLimit(), 1), 100);
        QualityRuleContext ctx = new QualityRuleContext(
                req.getTableId(), meta.datasourceId(), meta.datasourceCode(), meta.engineType(),
                meta.fullTable(), trimOrNull(req.getColumnName()), canonicalType,
                rawCheck, trimOrNull(req.getPartitionExpr()), thresholdMode,
                thresholdExpr, trimOrNull(req.getSampleSql()), sampleLimit, req.getBizDate());

        String checkSql;
        if ("CUSTOM_SQL".equals(canonicalType) || rawCheck.toUpperCase(Locale.ROOT).startsWith("SELECT")) {
            if (rawCheck.isEmpty()) {
                throw new IllegalArgumentException("自定义 SQL 规则的 checkExpr 不能为空");
            }
            checkSql = rawCheck;
        } else {
            checkSql = tpl.buildCheckSql(ctx);
        }

        String sampleSql = trimOrNull(req.getSampleSql());
        if (sampleSql == null) {
            sampleSql = tpl.buildSampleSql(ctx);
        }

        String severity = (req.getSeverity() == null || req.getSeverity().isBlank())
                ? "WARN" : req.getSeverity().trim().toUpperCase(Locale.ROOT);
        String ruleName = (req.getRuleName() == null || req.getRuleName().isBlank())
                ? (tpl.displayName() + (ctx.columnName() != null ? " (" + ctx.columnName() + ")" : ""))
                : req.getRuleName().trim();

        return new CompiledRule(ruleName, canonicalType, dimension, thresholdMode, thresholdExpr, checkSql, sampleSql, sampleLimit, severity);
    }

    private QualityRuleContext contextFromRuleRow(Map<String, Object> rule, TableMeta meta, String bizDate) {
        int sampleLimit = rule.get("sample_limit") instanceof Number n ? n.intValue() : 20;
        return new QualityRuleContext(
                meta.tableId(), meta.datasourceId(), meta.datasourceCode(), meta.engineType(),
                meta.fullTable(), trimOrNull(str(rule.get("column_name"))),
                str(rule.get("rule_type")), str(rule.get("check_expr")),
                trimOrNull(str(rule.get("partition_expr"))),
                str(rule.get("threshold_mode")).isEmpty() ? "STATIC" : str(rule.get("threshold_mode")),
                str(rule.get("threshold_expr")).isEmpty() ? "== 0" : str(rule.get("threshold_expr")),
                trimOrNull(str(rule.get("sample_sql"))),
                sampleLimit, bizDate);
    }

    private TableMeta loadTableMeta(Long tableId) {
        List<Map<String, Object>> rows = metaJdbc.queryForList("""
                SELECT t.id, t.datasource_id, t.schema_name, t.table_name,
                       d.code AS ds_code, d.engine_type
                FROM dmp_table_asset t
                LEFT JOIN dmp_datasource d ON t.datasource_id = d.id
                WHERE t.id = ?
                """, tableId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("未找到目标资产表: tableId=" + tableId);
        }
        Map<String, Object> r = rows.get(0);
        String schema = str(r.get("schema_name"));
        String tbl = str(r.get("table_name"));
        String fullTable = schema.isEmpty() ? tbl : (schema + "." + tbl);
        Long dsId = r.get("datasource_id") instanceof Number n ? n.longValue() : null;
        String dsCode = str(r.get("ds_code"));
        String eng = str(r.get("engine_type")).isEmpty() ? "duckdb" : str(r.get("engine_type"));
        return new TableMeta(tableId, dsId, dsCode, eng, fullTable);
    }

    private List<Double> loadRecentHistoryValues(Long ruleId, int limit) {
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList(
                    "SELECT actual_value FROM dmp_dqc_execution_log WHERE rule_id = ? AND actual_value IS NOT NULL ORDER BY executed_at DESC LIMIT ?",
                    ruleId, limit);
            List<Double> vals = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                Object v = r.get("actual_value");
                if (v instanceof Number n) vals.add(n.doubleValue());
            }
            return vals;
        } catch (Exception e) {
            return List.of();
        }
    }

    private void publishCompletedEvent(QualityEventListener.QualityCheckCompletedEvent event) {
        for (QualityEventListener listener : listeners) {
            try {
                listener.onCheckCompleted(event);
            } catch (Exception e) {
                log.warn("QualityEventListener [{}] failed: {}", listener.name(), e.getMessage());
            }
        }
    }

    private Map<String, Object> findRuleById(Long ruleId) {
        List<Map<String, Object>> rows = metaJdbc.queryForList("""
                SELECT id, rule_code, rule_name, table_id, column_name, rule_type,
                       COALESCE(dimension, 'ACCURACY') AS dimension,
                       COALESCE(threshold_mode, 'STATIC') AS threshold_mode,
                       COALESCE(threshold_expr, '== 0') AS threshold_expr,
                       partition_expr, check_expr, sample_sql,
                       COALESCE(sample_limit, 20) AS sample_limit,
                       severity, alert_channels, alert_channel_code, enabled, owner, updated_at
                FROM dmp_dqc_rule WHERE id = ?
                """, ruleId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("未找到指定的 DQC 规则: id=" + ruleId);
        }
        return normalizeRuleRow(rows.get(0));
    }

    private Map<String, Object> findRuleByCode(String ruleCode) {
        List<Map<String, Object>> rows = metaJdbc.queryForList("""
                SELECT id, rule_code, rule_name, table_id, column_name, rule_type,
                       COALESCE(dimension, 'ACCURACY') AS dimension,
                       COALESCE(threshold_mode, 'STATIC') AS threshold_mode,
                       COALESCE(threshold_expr, '== 0') AS threshold_expr,
                       partition_expr, check_expr, sample_sql,
                       COALESCE(sample_limit, 20) AS sample_limit,
                       severity, alert_channels, alert_channel_code, enabled, owner, updated_at
                FROM dmp_dqc_rule WHERE rule_code = ?
                """, ruleCode);
        return rows.isEmpty() ? Map.of() : normalizeRuleRow(rows.get(0));
    }

    private Map<String, Object> normalizeRuleRow(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("rule_code", r.get("rule_code"));
        m.put("rule_name", r.get("rule_name"));
        m.put("table_id", r.get("table_id"));
        m.put("column_name", r.get("column_name"));
        m.put("rule_type", r.get("rule_type"));
        m.put("dimension", r.get("dimension"));
        m.put("threshold_mode", r.get("threshold_mode"));
        m.put("threshold_expr", r.get("threshold_expr"));
        m.put("partition_expr", r.get("partition_expr"));
        m.put("check_expr", r.get("check_expr"));
        m.put("sample_sql", r.get("sample_sql"));
        m.put("sample_limit", r.get("sample_limit"));
        m.put("severity", r.get("severity"));
        m.put("alert_channels", r.get("alert_channels"));
        m.put("alert_channel_code", r.get("alert_channel_code"));
        m.put("enabled", r.get("enabled"));
        m.put("owner", r.get("owner"));
        m.put("updated_at", formatTs(r.get("updated_at")));
        return m;
    }

    private Map<String, Object> normalizeLogRow(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("rule_id", r.get("rule_id"));
        m.put("rule_code", r.get("rule_code"));
        m.put("rule_name", r.get("rule_name"));
        m.put("table_id", r.get("table_id"));
        m.put("dimension", r.get("dimension"));
        m.put("severity", r.get("severity"));
        m.put("run_batch_id", r.get("run_batch_id"));
        m.put("biz_date", r.get("biz_date") == null ? "" : String.valueOf(r.get("biz_date")));
        m.put("actual_value", r.get("actual_value"));
        m.put("expected_desc", r.get("expected_desc"));
        m.put("baseline_value", r.get("baseline_value"));
        m.put("deviation_pct", r.get("deviation_pct"));
        m.put("status", r.get("status"));
        m.put("error_message", r.get("error_message"));
        m.put("engine_type", r.get("engine_type"));
        m.put("executed_ms", r.get("executed_ms"));
        m.put("executed_at", formatTs(r.get("executed_at")));
        m.put("has_samples", Boolean.TRUE.equals(r.get("has_samples")));
        return m;
    }

    private List<Map<String, Object>> parseSampleJson(String json) {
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

    private String formatTs(Object obj) {
        if (obj == null) return "";
        if (obj instanceof Timestamp ts) return ts.toLocalDateTime().format(TS_FMT);
        if (obj instanceof LocalDateTime ldt) return ldt.format(TS_FMT);
        return String.valueOf(obj);
    }

    private String str(Object obj) {
        return obj == null ? "" : String.valueOf(obj).trim();
    }

    private String trimOrNull(String s) {
        if (s == null || s.isBlank()) return null;
        return s.trim();
    }

    private record TableMeta(Long tableId, Long datasourceId, String datasourceCode, String engineType, String fullTable) {}

    private record CompiledRule(
            String ruleName, String canonicalType, String dimension,
            String thresholdMode, String thresholdExpr,
            String checkSql, String sampleSql, int sampleLimit, String severity) {}
}
