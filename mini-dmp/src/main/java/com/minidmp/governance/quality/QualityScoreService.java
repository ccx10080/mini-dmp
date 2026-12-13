package com.minidmp.governance.quality;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 数据质量评分与趋势驾驶舱服务：
 * - 计算 DAMA 6 维度（完整性/唯一性/有效性/一致性/准确性/及时性）0-100 质量评分；
 * - 统计数仓分层（ODS/DWD/DWS/DIM/ADS）与业务域的 DQC 覆盖率及健康度；
 * - 聚合近 N 天全局通过率趋势、低分风险表排行及单规则历史指标波动曲线。
 */
@Service
public class QualityScoreService {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final List<String> DAMA_DIMENSIONS = List.of(
            "COMPLETENESS", "UNIQUENESS", "VALIDITY", "CONSISTENCY", "ACCURACY", "TIMELINESS");
    private static final Map<String, String> DIM_LABELS = Map.of(
            "COMPLETENESS", "完整性",
            "UNIQUENESS", "唯一性",
            "VALIDITY", "有效性",
            "CONSISTENCY", "一致性",
            "ACCURACY", "准确性",
            "TIMELINESS", "及时性"
    );

    private final JdbcTemplate metaJdbc;
    private final QualityOrchestratorService orchestratorService;

    public QualityScoreService(JdbcTemplate metaJdbc, QualityOrchestratorService orchestratorService) {
        this.metaJdbc = metaJdbc;
        this.orchestratorService = orchestratorService;
    }

    /**
     * 获取数据质量驾驶舱全局概览（6 维度评分、分层/域覆盖率、日趋势、低分表排行）。
     */
    public Map<String, Object> getQualityDashboard(int days) {
        orchestratorService.ensureSchema();
        int safeDays = Math.min(Math.max(days, 7), 90);
        LocalDate sinceDate = LocalDate.now().minusDays(safeDays - 1L);

        List<Map<String, Object>> tables = metaJdbc.queryForList("""
                SELECT id, schema_name, table_name,
                       COALESCE(layer, 'ODS') AS layer,
                       COALESCE(domain_code, 'UNASSIGNED') AS domain_code
                FROM dmp_table_asset
                ORDER BY id ASC
                """);

        List<Map<String, Object>> rules = orchestratorService.listRules(null, null, null);

        List<Map<String, Object>> logs = metaJdbc.queryForList("""
                SELECT l.id, l.rule_id, r.table_id, r.rule_code,
                       COALESCE(r.dimension, 'ACCURACY') AS dimension,
                       r.severity, l.biz_date, l.actual_value, l.baseline_value,
                       l.deviation_pct, l.status, l.executed_at
                FROM dmp_dqc_execution_log l
                JOIN dmp_dqc_rule r ON l.rule_id = r.id
                WHERE l.biz_date >= ?
                ORDER BY l.biz_date ASC, l.executed_at ASC
                """, sinceDate);

        // 索引表信息
        Map<Long, TableInfo> tableMap = new LinkedHashMap<>();
        for (Map<String, Object> t : tables) {
            Long id = toLong(t.get("id"));
            String schema = str(t.get("schema_name"));
            String name = str(t.get("table_name"));
            String fullName = schema.isEmpty() ? name : (schema + "." + name);
            String layer = str(t.get("layer")).isEmpty() ? "ODS" : str(t.get("layer")).toUpperCase(Locale.ROOT);
            String domain = str(t.get("domain_code")).isEmpty() ? "UNASSIGNED" : str(t.get("domain_code"));
            tableMap.put(id, new TableInfo(id, fullName, layer, domain));
        }

        // 统计规则覆盖与分布
        Set<Long> coveredTableIds = new LinkedHashSet<>();
        Map<Long, Integer> ruleCountByTable = new LinkedHashMap<>();
        Map<Long, Integer> blockRuleCountByTable = new LinkedHashMap<>();
        Map<String, Integer> ruleCountByDim = new LinkedHashMap<>();
        int enabledRuleCount = 0;
        int blockRuleCount = 0;

        for (Map<String, Object> r : rules) {
            boolean enabled = !Boolean.FALSE.equals(r.get("enabled"));
            if (!enabled) continue;
            enabledRuleCount++;
            Long tid = toLong(r.get("table_id"));
            coveredTableIds.add(tid);
            ruleCountByTable.merge(tid, 1, Integer::sum);
            if ("BLOCK".equalsIgnoreCase(str(r.get("severity")))) {
                blockRuleCount++;
                blockRuleCountByTable.merge(tid, 1, Integer::sum);
            }
            String dim = normalizeDim(str(r.get("dimension")));
            ruleCountByDim.merge(dim, 1, Integer::sum);
        }

        // 按维度、表、日期聚合执行日志
        Map<String, StatBucket> dimBuckets = new LinkedHashMap<>();
        for (String d : DAMA_DIMENSIONS) dimBuckets.put(d, new StatBucket());
        Map<Long, StatBucket> tableBuckets = new LinkedHashMap<>();
        Map<String, StatBucket> dailyBuckets = new LinkedHashMap<>();

        StatBucket globalBucket = new StatBucket();
        for (Map<String, Object> l : logs) {
            String status = str(l.get("status")).toUpperCase(Locale.ROOT);
            String dim = normalizeDim(str(l.get("dimension")));
            Long tid = toLong(l.get("table_id"));
            String dateKey = l.get("biz_date") == null ? LocalDate.now().toString() : String.valueOf(l.get("biz_date"));
            String execAt = formatTs(l.get("executed_at"));

            globalBucket.record(status, execAt);
            dimBuckets.computeIfAbsent(dim, k -> new StatBucket()).record(status, execAt);
            tableBuckets.computeIfAbsent(tid, k -> new StatBucket()).record(status, execAt);
            dailyBuckets.computeIfAbsent(dateKey, k -> new StatBucket()).record(status, execAt);
        }

        // 1. DAMA 6 维度评分
        List<Map<String, Object>> dimList = new ArrayList<>();
        double dimScoreSum = 0.0;
        int activeDimCount = 0;
        for (String dim : DAMA_DIMENSIONS) {
            StatBucket b = dimBuckets.get(dim);
            int rc = ruleCountByDim.getOrDefault(dim, 0);
            double score = b.score();
            if (b.total > 0 || rc > 0) {
                dimScoreSum += score;
                activeDimCount++;
            }
            Map<String, Object> dm = new LinkedHashMap<>();
            dm.put("dimension", dim);
            dm.put("label", DIM_LABELS.getOrDefault(dim, dim));
            dm.put("ruleCount", rc);
            dm.put("runCount", b.total);
            dm.put("passedCount", b.passed);
            dm.put("failedCount", b.failed + b.blocked);
            dm.put("blockedCount", b.blocked);
            dm.put("passRate", b.passRate());
            dm.put("score", score);
            dimList.add(dm);
        }

        double overallScore = activeDimCount == 0
                ? (globalBucket.total == 0 ? 100.0 : globalBucket.score())
                : round1(dimScoreSum / activeDimCount);

        // 2. 分层与业务域覆盖率 + 健康度
        List<Map<String, Object>> byLayer = aggregateGroupStats(tableMap, coveredTableIds, ruleCountByTable, tableBuckets, true);
        List<Map<String, Object>> byDomain = aggregateGroupStats(tableMap, coveredTableIds, ruleCountByTable, tableBuckets, false);

        // 3. 日维度趋势序列
        List<Map<String, Object>> dailyTrend = new ArrayList<>();
        for (Map.Entry<String, StatBucket> e : dailyBuckets.entrySet()) {
            StatBucket b = e.getValue();
            Map<String, Object> pt = new LinkedHashMap<>();
            pt.put("date", e.getKey());
            pt.put("totalRuns", b.total);
            pt.put("passedRuns", b.passed);
            pt.put("failedRuns", b.failed);
            pt.put("blockedRuns", b.blocked);
            pt.put("passRate", b.passRate());
            pt.put("score", b.score());
            dailyTrend.add(pt);
        }

        // 4. 低分风险表排行（仅包含已配置规则或有校验记录的表，按分数升序）
        List<Map<String, Object>> tableRankings = new ArrayList<>();
        for (Long tid : coveredTableIds) {
            TableInfo ti = tableMap.get(tid);
            if (ti == null) continue;
            StatBucket b = tableBuckets.getOrDefault(tid, new StatBucket());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tableId", tid);
            row.put("fullTable", ti.fullName());
            row.put("layer", ti.layer());
            row.put("domain", ti.domain());
            row.put("ruleCount", ruleCountByTable.getOrDefault(tid, 0));
            row.put("blockRuleCount", blockRuleCountByTable.getOrDefault(tid, 0));
            row.put("runCount", b.total);
            row.put("failedCount", b.failed + b.blocked);
            row.put("blockedCount", b.blocked);
            row.put("passRate", b.passRate());
            row.put("score", b.score());
            row.put("lastRunAt", b.lastRunAt);
            tableRankings.add(row);
        }
        tableRankings.sort(Comparator
                .comparingDouble((Map<String, Object> m) -> ((Number) m.get("score")).doubleValue())
                .thenComparingInt(m -> -((Number) m.get("failedCount")).intValue()));

        int totalTables = tableMap.size();
        int coveredCount = (int) coveredTableIds.stream().filter(tableMap::containsKey).count();
        double coverageRate = totalTables == 0 ? 0.0 : round1((coveredCount * 100.0) / totalTables);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("days", safeDays);
        summary.put("overallScore", overallScore);
        summary.put("healthGrade", gradeOf(overallScore));
        summary.put("totalTables", totalTables);
        summary.put("coveredTables", coveredCount);
        summary.put("coverageRate", coverageRate);
        summary.put("totalRules", rules.size());
        summary.put("enabledRules", enabledRuleCount);
        summary.put("blockRules", blockRuleCount);
        summary.put("totalRuns", globalBucket.total);
        summary.put("passedRuns", globalBucket.passed);
        summary.put("failedRuns", globalBucket.failed);
        summary.put("blockedRuns", globalBucket.blocked);
        summary.put("overallPassRate", globalBucket.passRate());

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("summary", summary);
        resp.put("dimensions", dimList);
        resp.put("byLayer", byLayer);
        resp.put("byDomain", byDomain);
        resp.put("dailyTrend", dailyTrend);
        resp.put("tableRankings", tableRankings);
        resp.put("evaluatedAt", LocalDateTime.now().format(TS_FMT));
        return resp;
    }

    /**
     * 获取单条 DQC 规则的历史指标值与动态基线波动曲线。
     */
    public Map<String, Object> getRuleMetricTrend(Long ruleId, int limit) {
        orchestratorService.ensureSchema();
        int safeLimit = Math.min(Math.max(limit, 5), 100);
        List<Map<String, Object>> ruleRows = metaJdbc.queryForList("""
                SELECT id, rule_code, rule_name, table_id,
                       COALESCE(dimension, 'ACCURACY') AS dimension,
                       COALESCE(threshold_mode, 'STATIC') AS threshold_mode,
                       COALESCE(threshold_expr, '== 0') AS threshold_expr,
                       severity
                FROM dmp_dqc_rule WHERE id = ?
                """, ruleId);
        if (ruleRows.isEmpty()) {
            throw new IllegalArgumentException("未找到指定的 DQC 规则: id=" + ruleId);
        }
        Map<String, Object> rule = ruleRows.get(0);

        List<Map<String, Object>> rows = metaJdbc.queryForList("""
                SELECT id, biz_date, actual_value, baseline_value, deviation_pct,
                       expected_desc, status, executed_ms, executed_at
                FROM dmp_dqc_execution_log
                WHERE rule_id = ?
                ORDER BY executed_at DESC, id DESC
                LIMIT ?
                """, ruleId, safeLimit);

        // 反转为时间升序便于折线图绘制
        List<Map<String, Object>> points = new ArrayList<>();
        for (int i = rows.size() - 1; i >= 0; i--) {
            Map<String, Object> r = rows.get(i);
            Map<String, Object> pt = new LinkedHashMap<>();
            pt.put("logId", r.get("id"));
            pt.put("bizDate", r.get("biz_date") == null ? "" : String.valueOf(r.get("biz_date")));
            pt.put("actualValue", r.get("actual_value"));
            pt.put("baselineValue", r.get("baseline_value"));
            pt.put("deviationPct", r.get("deviation_pct"));
            pt.put("expectedDesc", r.get("expected_desc"));
            pt.put("status", r.get("status"));
            pt.put("executedMs", r.get("executed_ms"));
            pt.put("executedAt", formatTs(r.get("executed_at")));
            points.add(pt);
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("ruleId", rule.get("id"));
        resp.put("ruleCode", rule.get("rule_code"));
        resp.put("ruleName", rule.get("rule_name"));
        resp.put("tableId", rule.get("table_id"));
        resp.put("dimension", rule.get("dimension"));
        resp.put("thresholdMode", rule.get("threshold_mode"));
        resp.put("thresholdExpr", rule.get("threshold_expr"));
        resp.put("severity", rule.get("severity"));
        resp.put("pointCount", points.size());
        resp.put("points", points);
        return resp;
    }

    private List<Map<String, Object>> aggregateGroupStats(Map<Long, TableInfo> tableMap,
                                                          Set<Long> coveredTableIds,
                                                          Map<Long, Integer> ruleCountByTable,
                                                          Map<Long, StatBucket> tableBuckets,
                                                          boolean groupByLayer) {
        Map<String, GroupAgg> groups = new LinkedHashMap<>();
        for (TableInfo ti : tableMap.values()) {
            String key = groupByLayer ? ti.layer() : ti.domain();
            GroupAgg g = groups.computeIfAbsent(key, k -> new GroupAgg());
            g.totalTables++;
            if (coveredTableIds.contains(ti.id())) {
                g.coveredTables++;
                g.ruleCount += ruleCountByTable.getOrDefault(ti.id(), 0);
            }
            StatBucket tb = tableBuckets.get(ti.id());
            if (tb != null) {
                g.bucket.merge(tb);
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, GroupAgg> e : groups.entrySet()) {
            GroupAgg g = e.getValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put(groupByLayer ? "layer" : "domain", e.getKey());
            m.put("totalTables", g.totalTables);
            m.put("coveredTables", g.coveredTables);
            m.put("coverageRate", g.totalTables == 0 ? 0.0 : round1((g.coveredTables * 100.0) / g.totalTables));
            m.put("ruleCount", g.ruleCount);
            m.put("runCount", g.bucket.total);
            m.put("passRate", g.bucket.passRate());
            m.put("score", g.bucket.score());
            out.add(m);
        }
        return out;
    }

    private String normalizeDim(String dim) {
        String up = dim == null ? "ACCURACY" : dim.trim().toUpperCase(Locale.ROOT);
        return DIM_LABELS.containsKey(up) ? up : "ACCURACY";
    }

    private String gradeOf(double score) {
        if (score >= 95.0) return "EXCELLENT";
        if (score >= 85.0) return "GOOD";
        if (score >= 70.0) return "WARNING";
        return "CRITICAL";
    }

    private static double round1(double v) {
        return BigDecimal.valueOf(v).setScale(1, RoundingMode.HALF_UP).doubleValue();
    }

    private long toLong(Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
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

    private record TableInfo(Long id, String fullName, String layer, String domain) {}

    private static class GroupAgg {
        int totalTables = 0;
        int coveredTables = 0;
        int ruleCount = 0;
        StatBucket bucket = new StatBucket();
    }

    private static class StatBucket {
        int total = 0;
        int passed = 0;
        int failed = 0;
        int blocked = 0;
        String lastRunAt = "";

        void record(String status, String executedAt) {
            total++;
            if ("PASSED".equals(status)) passed++;
            else if ("BLOCKED".equals(status)) blocked++;
            else failed++;
            if (executedAt != null && !executedAt.isEmpty()) {
                lastRunAt = executedAt;
            }
        }

        void merge(StatBucket other) {
            total += other.total;
            passed += other.passed;
            failed += other.failed;
            blocked += other.blocked;
        }

        double passRate() {
            return total == 0 ? 100.0 : round1((passed * 100.0) / total);
        }

        /**
         * 质量分（0-100）：对 BLOCKED 施加 1.5x 扣分权重，对 WARN FAILED 施加 1.0x 扣分权重。
         */
        double score() {
            if (total == 0) return 100.0;
            double penaltyUnits = failed + (blocked * 1.5);
            double raw = 100.0 - (penaltyUnits / total) * 100.0;
            return round1(Math.max(0.0, Math.min(100.0, raw)));
        }
    }
}
