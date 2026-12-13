package com.minidmp.governance.lineage;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 标准化血缘边模型（统一承载表级、字段级与 6 类全链路资产血缘）。
 */
public record LineageEdgeRecord(
        String lineageLevel,
        String upstreamType,
        String upstreamId,
        String downstreamType,
        String downstreamId,
        String transformSql,
        String transformType,
        String sourceJob
) {
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("lineage_level", lineageLevel);
        m.put("upstream_type", upstreamType);
        m.put("upstream_id", upstreamId);
        m.put("downstream_type", downstreamType);
        m.put("downstream_id", downstreamId);
        m.put("transform_sql", transformSql == null ? "" : transformSql);
        m.put("transform_type", transformType == null ? "DIRECT" : transformType);
        m.put("source_job", sourceJob == null ? "" : sourceJob);
        return m;
    }
}
