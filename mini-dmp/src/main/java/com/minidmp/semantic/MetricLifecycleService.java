package com.minidmp.semantic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hazelcast.core.HazelcastInstance;
import com.minidmp.config.HazelcastConfig;
import com.minidmp.semantic.model.MetricDefinitionRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 指标生命周期与版本历史服务：支持草稿/发布/下线流转、版本快照记录与一键回滚。
 */
@Service
public class MetricLifecycleService {

    private static final Set<String> VALID_STATUSES = Set.of("draft", "published", "deprecated");

    private final JdbcTemplate metaJdbc;
    private final ObjectMapper objectMapper;
    private final HazelcastInstance hazelcastInstance;

    public MetricLifecycleService(JdbcTemplate metaJdbc,
                                  ObjectMapper objectMapper,
                                  HazelcastInstance hazelcastInstance) {
        this.metaJdbc = metaJdbc;
        this.objectMapper = objectMapper;
        this.hazelcastInstance = hazelcastInstance;
    }

    public List<Map<String, Object>> listAllMetrics(String modelCode, String status) {
        StringBuilder sql = new StringBuilder(
                "SELECT id, metric_code, metric_name, metric_type, domain_code, model_code, agg_type, formula_expr, " +
                "unit, format_pattern, biz_caliber, tech_owner, biz_owner, current_version, status, updated_at " +
                "FROM dmp_metric_definition WHERE 1=1 ");
        java.util.List<Object> params = new java.util.ArrayList<>();
        if (modelCode != null && !modelCode.isBlank()) {
            sql.append("AND model_code = ? ");
            params.add(modelCode.trim());
        }
        if (status != null && !status.isBlank()) {
            sql.append("AND status = ? ");
            params.add(status.trim().toLowerCase());
        }
        sql.append("ORDER BY id ASC");
        return metaJdbc.queryForList(sql.toString(), params.toArray());
    }

    public Map<String, Object> saveMetric(MetricDefinitionRequest req, String operator) {
        String status = req.getStatus() == null ? "draft" : req.getStatus().toLowerCase();
        validateStatus(status);

        List<Map<String, Object>> existing = metaJdbc.queryForList(
                "SELECT id, current_version FROM dmp_metric_definition WHERE metric_code = ?", req.getMetricCode());

        Long metricId;
        int nextVersion;
        if (existing.isEmpty()) {
            nextVersion = 1;
            metaJdbc.update(
                    "INSERT INTO dmp_metric_definition (metric_code, metric_name, metric_type, domain_code, model_code, agg_type, formula_expr, unit, format_pattern, biz_caliber, tech_owner, biz_owner, current_version, status) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    req.getMetricCode(), req.getMetricName(), req.getMetricType().toUpperCase(),
                    req.getDomainCode(), req.getModelCode(), req.getAggType(), req.getFormulaExpr(),
                    req.getUnit(), req.getFormatPattern(), req.getBizCaliber(),
                    req.getTechOwner(), req.getBizOwner(), nextVersion, status);
            metricId = metaJdbc.queryForObject(
                    "SELECT id FROM dmp_metric_definition WHERE metric_code = ?", Long.class, req.getMetricCode());
        } else {
            metricId = ((Number) existing.get(0).get("id")).longValue();
            nextVersion = ((Number) existing.get(0).get("current_version")).intValue() + 1;
            metaJdbc.update(
                    "UPDATE dmp_metric_definition SET metric_name = ?, metric_type = ?, domain_code = ?, model_code = ?, " +
                    "agg_type = ?, formula_expr = ?, unit = ?, format_pattern = ?, biz_caliber = ?, " +
                    "tech_owner = ?, biz_owner = ?, current_version = ?, status = ?, updated_at = CURRENT_TIMESTAMP " +
                    "WHERE id = ?",
                    req.getMetricName(), req.getMetricType().toUpperCase(), req.getDomainCode(), req.getModelCode(),
                    req.getAggType(), req.getFormulaExpr(), req.getUnit(), req.getFormatPattern(), req.getBizCaliber(),
                    req.getTechOwner(), req.getBizOwner(), nextVersion, status, metricId);
        }

        recordVersionSnapshot(metricId, nextVersion, req, req.getChangeLog(), operator);
        clearQueryCache();
        return metaJdbc.queryForMap("SELECT * FROM dmp_metric_definition WHERE id = ?", metricId);
    }

    public Map<String, Object> transitionStatus(String metricCode, String targetStatus) {
        String normalized = targetStatus == null ? "" : targetStatus.toLowerCase();
        validateStatus(normalized);
        int updated = metaJdbc.update(
                "UPDATE dmp_metric_definition SET status = ?, updated_at = CURRENT_TIMESTAMP WHERE metric_code = ?",
                normalized, metricCode);
        if (updated == 0) {
            throw new IllegalArgumentException("指标不存在: " + metricCode);
        }
        clearQueryCache();
        return metaJdbc.queryForMap("SELECT * FROM dmp_metric_definition WHERE metric_code = ?", metricCode);
    }

    public List<Map<String, Object>> listVersions(String metricCode) {
        return metaJdbc.queryForList(
                "SELECT v.id, m.metric_code, v.version_no, v.change_log, v.published_by, v.published_at, v.yaml_snapshot " +
                "FROM dmp_metric_version v JOIN dmp_metric_definition m ON v.metric_id = m.id " +
                "WHERE m.metric_code = ? ORDER BY v.version_no DESC", metricCode);
    }

    public Map<String, Object> rollback(String metricCode, int targetVersion, String operator) {
        Map<String, Object> verRow = metaJdbc.queryForMap(
                "SELECT v.yaml_snapshot, m.id AS metric_id FROM dmp_metric_version v " +
                "JOIN dmp_metric_definition m ON v.metric_id = m.id " +
                "WHERE m.metric_code = ? AND v.version_no = ?", metricCode, targetVersion);
        try {
            MetricDefinitionRequest snapshot = objectMapper.readValue(
                    String.valueOf(verRow.get("yaml_snapshot")), MetricDefinitionRequest.class);
            snapshot.setChangeLog("Rollback to version " + targetVersion);
            return saveMetric(snapshot, operator);
        } catch (Exception e) {
            throw new IllegalStateException("回滚指标版本失败: " + e.getMessage(), e);
        }
    }

    private void recordVersionSnapshot(Long metricId, int versionNo, Object snapshotObj, String changeLog, String operator) {
        try {
            String snapshotJson = objectMapper.writeValueAsString(snapshotObj);
            metaJdbc.update(
                    "INSERT INTO dmp_metric_version (metric_id, version_no, yaml_snapshot, change_log, published_by) " +
                    "VALUES (?, ?, ?, ?, ?)",
                    metricId, versionNo, snapshotJson,
                    changeLog == null ? "update" : changeLog,
                    operator == null ? "system" : operator);
        } catch (Exception e) {
            throw new IllegalStateException("保存指标版本快照失败", e);
        }
    }

    private void validateStatus(String status) {
        if (!VALID_STATUSES.contains(status)) {
            throw new IllegalArgumentException("不支持的指标状态: " + status + "（仅允许 draft / published / deprecated）");
        }
    }

    private void clearQueryCache() {
        hazelcastInstance.getMap(HazelcastConfig.METRIC_QUERY_CACHE).clear();
    }
}
