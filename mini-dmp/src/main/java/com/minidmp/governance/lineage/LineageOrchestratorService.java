package com.minidmp.governance.lineage;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 端到端 6 类资产血缘编排服务：
 * 基于 {@link LineageExtractor} SPI 自动聚合 TABLE / MODEL / METRIC / API / REPORT / DASHBOARD 全链路血缘，
 * 提供一键同步、SPI 扩展清单、全资产节点检索与双向端到端图谱追踪。
 */
@Service
public class LineageOrchestratorService {

    private final JdbcTemplate metaJdbc;
    private final List<LineageExtractor> extractors;
    private volatile boolean schemaChecked = false;
    private volatile boolean hasTransformTypeCol = false;

    public LineageOrchestratorService(JdbcTemplate metaJdbc, List<LineageExtractor> extractors) {
        this.metaJdbc = metaJdbc;
        this.extractors = extractors == null
                ? List.of()
                : extractors.stream().sorted(Comparator.comparingInt(LineageExtractor::order)).toList();
    }

    public void ensureTransformTypeColumn() {
        if (schemaChecked) return;
        synchronized (this) {
            if (schemaChecked) return;
            try {
                metaJdbc.execute("ALTER TABLE dmp_lineage_edge ADD COLUMN IF NOT EXISTS transform_type VARCHAR(32) DEFAULT 'DIRECT'");
                hasTransformTypeCol = true;
            } catch (Exception ignored) {
                try {
                    metaJdbc.queryForList("SELECT transform_type FROM dmp_lineage_edge LIMIT 1");
                    hasTransformTypeCol = true;
                } catch (Exception ignored2) {
                    hasTransformTypeCol = false;
                }
            }
            schemaChecked = true;
        }
    }

    public List<Map<String, Object>> listExtractors() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (LineageExtractor ext : extractors) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("extractorCode", ext.extractorCode());
            m.put("displayName", ext.displayName());
            m.put("description", ext.description());
            m.put("order", ext.order());
            out.add(m);
        }
        return out;
    }

    /**
     * 触发所有已注册的 LineageExtractor SPI 采集器执行全链路血缘同步并幂等落库。
     */
    public Map<String, Object> syncAllExtractors() {
        ensureTransformTypeColumn();
        int totalEdges = 0;
        List<Map<String, Object>> results = new ArrayList<>();

        for (LineageExtractor ext : extractors) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("extractorCode", ext.extractorCode());
            item.put("displayName", ext.displayName());
            item.put("description", ext.description());
            item.put("order", ext.order());
            try {
                List<LineageEdgeRecord> edges = ext.extract();
                Set<String> dedupe = new LinkedHashSet<>();
                int persisted = 0;
                if (edges != null) {
                    for (LineageEdgeRecord edge : edges) {
                        if (edge == null || isBlank(edge.upstreamId()) || isBlank(edge.downstreamId())) continue;
                        String key = edge.lineageLevel() + "|" + edge.upstreamType() + "|" + edge.upstreamId()
                                + "|" + edge.downstreamType() + "|" + edge.downstreamId();
                        if (dedupe.add(key)) {
                            upsertEdge(edge);
                            persisted++;
                        }
                    }
                }
                totalEdges += persisted;
                item.put("edgeCount", persisted);
                item.put("status", "OK");
            } catch (Exception e) {
                item.put("edgeCount", 0);
                item.put("status", "ERROR");
                item.put("error", e.getMessage());
            }
            results.add(item);
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("totalExtractors", extractors.size());
        resp.put("totalEdges", totalEdges);
        resp.put("syncedAt", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        resp.put("extractors", results);
        return resp;
    }

    public void upsertEdge(LineageEdgeRecord edge) {
        ensureTransformTypeColumn();
        List<Long> existing = metaJdbc.queryForList(
                "SELECT id FROM dmp_lineage_edge WHERE lineage_level = ? AND upstream_type = ? AND upstream_id = ? AND downstream_type = ? AND downstream_id = ?",
                Long.class,
                edge.lineageLevel(), edge.upstreamType(), edge.upstreamId(), edge.downstreamType(), edge.downstreamId());
        String tType = isBlank(edge.transformType()) ? "DIRECT" : edge.transformType();
        if (!existing.isEmpty()) {
            if (hasTransformTypeCol) {
                metaJdbc.update("UPDATE dmp_lineage_edge SET transform_sql = ?, transform_type = ?, source_job = ? WHERE id = ?",
                        edge.transformSql(), tType, edge.sourceJob(), existing.get(0));
            } else {
                metaJdbc.update("UPDATE dmp_lineage_edge SET transform_sql = ?, source_job = ? WHERE id = ?",
                        edge.transformSql(), edge.sourceJob(), existing.get(0));
            }
        } else {
            if (hasTransformTypeCol) {
                metaJdbc.update(
                        "INSERT INTO dmp_lineage_edge (lineage_level, upstream_type, upstream_id, downstream_type, downstream_id, transform_sql, transform_type, source_job) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        edge.lineageLevel(), edge.upstreamType(), edge.upstreamId(),
                        edge.downstreamType(), edge.downstreamId(), edge.transformSql(), tType, edge.sourceJob());
            } else {
                metaJdbc.update(
                        "INSERT INTO dmp_lineage_edge (lineage_level, upstream_type, upstream_id, downstream_type, downstream_id, transform_sql, source_job) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?)",
                        edge.lineageLevel(), edge.upstreamType(), edge.upstreamId(),
                        edge.downstreamType(), edge.downstreamId(), edge.transformSql(), edge.sourceJob());
            }
        }
    }

    /**
     * 列出已建立端到端血缘的 6 类资产节点（支持按 assetType 与关键词筛选）。
     */
    public List<Map<String, Object>> listAssetNodes(String assetType, String keyword) {
        ensureAssetEdgesSeeded();
        List<Map<String, Object>> edges = metaJdbc.queryForList(
                "SELECT upstream_type, upstream_id, downstream_type, downstream_id " +
                "FROM dmp_lineage_edge WHERE lineage_level IN ('TABLE', 'ASSET')");

        Map<String, String> nodeTypes = new LinkedHashMap<>();
        Map<String, int[]> counts = new LinkedHashMap<>();
        for (Map<String, Object> e : edges) {
            String upId = str(e.get("upstream_id"));
            String upType = str(e.get("upstream_type"));
            String downId = str(e.get("downstream_id"));
            String downType = str(e.get("downstream_type"));
            if (!upId.isBlank()) {
                nodeTypes.putIfAbsent(upId, upType.isBlank() ? inferAssetType(upId) : upType);
                counts.computeIfAbsent(upId, k -> new int[2])[1]++;
            }
            if (!downId.isBlank()) {
                nodeTypes.putIfAbsent(downId, downType.isBlank() ? inferAssetType(downId) : downType);
                counts.computeIfAbsent(downId, k -> new int[2])[0]++;
            }
        }

        Map<String, String> displayNames = loadDisplayNameIndex();
        String typeFilter = assetType == null ? "" : assetType.trim().toUpperCase(Locale.ROOT);
        String kwFilter = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, String> entry : nodeTypes.entrySet()) {
            String id = entry.getKey();
            String type = entry.getValue().toUpperCase(Locale.ROOT);
            String label = displayNames.getOrDefault(id, stripPrefix(id));
            if (!typeFilter.isEmpty() && !"ALL".equals(typeFilter) && !type.equals(typeFilter)) {
                continue;
            }
            if (!kwFilter.isEmpty()
                    && !id.toLowerCase(Locale.ROOT).contains(kwFilter)
                    && !label.toLowerCase(Locale.ROOT).contains(kwFilter)) {
                continue;
            }
            int[] c = counts.getOrDefault(id, new int[2]);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("nodeId", id);
            item.put("assetType", type);
            item.put("displayName", label);
            item.put("layer", "TABLE".equals(type) ? inferTableLayer(id) : type);
            item.put("upstreamCount", c[0]);
            item.put("downstreamCount", c[1]);
            out.add(item);
        }
        out.sort(Comparator.comparingInt((Map<String, Object> m) -> assetTypeRank(str(m.get("assetType"))))
                .thenComparing(m -> str(m.get("nodeId"))));
        return out;
    }

    /**
     * 6 类资产端到端全链路血缘追踪（TABLE <-> MODEL <-> METRIC <-> API / REPORT / DASHBOARD）。
     */
    public Map<String, Object> traceEndToEndAssetLineage(String nodeId,
                                                         String direction,
                                                         int maxDepth,
                                                         Set<String> assetTypesFilter) {
        String cleanId = str(nodeId);
        if (cleanId.isBlank()) {
            throw new IllegalArgumentException("nodeId 不能为空");
        }
        ensureAssetEdgesSeeded();
        ensureTransformTypeColumn();

        String dir = direction == null ? "BOTH" : direction.trim().toUpperCase(Locale.ROOT);
        int limitDepth = Math.min(Math.max(maxDepth, 1), 8);

        Set<String> upNodes = new LinkedHashSet<>();
        Set<String> downNodes = new LinkedHashSet<>();
        Map<String, Map<String, Object>> edgeMap = new LinkedHashMap<>();
        Map<String, String> discoveredTypes = new HashMap<>();
        discoveredTypes.put(cleanId, inferAssetType(cleanId));

        if (!"DOWNSTREAM".equals(dir)) {
            bfsAssetTraverse(cleanId, true, limitDepth, upNodes, edgeMap, discoveredTypes);
        } else {
            upNodes.add(cleanId);
        }
        if (!"UPSTREAM".equals(dir)) {
            bfsAssetTraverse(cleanId, false, limitDepth, downNodes, edgeMap, discoveredTypes);
        } else {
            downNodes.add(cleanId);
        }

        Set<String> allNodes = new LinkedHashSet<>();
        allNodes.addAll(upNodes);
        allNodes.addAll(downNodes);

        List<Map<String, Object>> finalEdges = new ArrayList<>(edgeMap.values());

        // 可选按资产类型过滤（始终保留焦点节点）
        if (assetTypesFilter != null && !assetTypesFilter.isEmpty()) {
            Set<String> allowed = new LinkedHashSet<>();
            for (String t : assetTypesFilter) {
                if (t != null && !t.isBlank()) allowed.add(t.trim().toUpperCase(Locale.ROOT));
            }
            if (!allowed.isEmpty()) {
                Set<String> keptNodes = new LinkedHashSet<>();
                keptNodes.add(cleanId);
                for (String n : allNodes) {
                    String t = discoveredTypes.getOrDefault(n, inferAssetType(n));
                    if (allowed.contains(t)) {
                        keptNodes.add(n);
                    }
                }
                allNodes = keptNodes;
                List<Map<String, Object>> filteredEdges = new ArrayList<>();
                for (Map<String, Object> e : finalEdges) {
                    if (keptNodes.contains(str(e.get("upstream_id"))) && keptNodes.contains(str(e.get("downstream_id")))) {
                        filteredEdges.add(e);
                    }
                }
                finalEdges = filteredEdges;
            }
        }

        Map<String, String> displayNames = loadDisplayNameIndex();
        List<Map<String, Object>> nodeDetails = new ArrayList<>();
        Map<String, Integer> typeCounts = new LinkedHashMap<>();
        for (String n : allNodes) {
            String type = discoveredTypes.getOrDefault(n, inferAssetType(n));
            typeCounts.merge(type, 1, Integer::sum);
            String relation = n.equals(cleanId) ? "ROOT" : (downNodes.contains(n) ? "DOWNSTREAM" : "UPSTREAM");
            Map<String, Object> nd = new LinkedHashMap<>();
            nd.put("id", n);
            nd.put("assetType", type);
            nd.put("displayName", displayNames.getOrDefault(n, stripPrefix(n)));
            nd.put("layer", "TABLE".equals(type) ? inferTableLayer(n) : type);
            nd.put("relation", relation);
            nodeDetails.add(nd);
        }

        Set<String> finalNodes = allNodes;
        long upCount = upNodes.stream().filter(n -> !n.equals(cleanId) && finalNodes.contains(n)).count();
        long downCount = downNodes.stream().filter(n -> !n.equals(cleanId) && finalNodes.contains(n)).count();

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("rootNode", cleanId);
        resp.put("rootAssetType", discoveredTypes.getOrDefault(cleanId, inferAssetType(cleanId)));
        resp.put("direction", dir);
        resp.put("depth", limitDepth);
        resp.put("nodes", allNodes);
        resp.put("nodeDetails", nodeDetails);
        resp.put("edges", finalEdges);
        resp.put("assetTypeCounts", typeCounts);
        resp.put("upstreamCount", upCount);
        resp.put("downstreamCount", downCount);
        return resp;
    }

    private void bfsAssetTraverse(String rootId,
                                  boolean isUpstream,
                                  int limitDepth,
                                  Set<String> visited,
                                  Map<String, Map<String, Object>> edgeMap,
                                  Map<String, String> discoveredTypes) {
        Deque<Map.Entry<String, Integer>> queue = new ArrayDeque<>();
        visited.add(rootId);
        queue.add(Map.entry(rootId, 0));

        String selectCols = hasTransformTypeCol
                ? "lineage_level, upstream_type, upstream_id, downstream_type, downstream_id, transform_sql, transform_type, source_job"
                : "lineage_level, upstream_type, upstream_id, downstream_type, downstream_id, transform_sql, 'DIRECT' AS transform_type, source_job";

        String sql = isUpstream
                ? "SELECT " + selectCols + " FROM dmp_lineage_edge WHERE downstream_id = ? AND lineage_level IN ('TABLE', 'ASSET')"
                : "SELECT " + selectCols + " FROM dmp_lineage_edge WHERE upstream_id = ? AND lineage_level IN ('TABLE', 'ASSET')";

        while (!queue.isEmpty()) {
            Map.Entry<String, Integer> curr = queue.poll();
            String currId = curr.getKey();
            int depth = curr.getValue();
            if (depth >= limitDepth) continue;

            List<Map<String, Object>> rows = metaJdbc.queryForList(sql, currId);
            for (Map<String, Object> row : rows) {
                String upId = str(row.get("upstream_id"));
                String downId = str(row.get("downstream_id"));
                String upType = str(row.get("upstream_type")).toUpperCase(Locale.ROOT);
                String downType = str(row.get("downstream_type")).toUpperCase(Locale.ROOT);
                if (!upType.isBlank()) discoveredTypes.put(upId, upType);
                if (!downType.isBlank()) discoveredTypes.put(downId, downType);

                String edgeKey = upId + "->" + downId + "::" + row.get("lineage_level");
                edgeMap.putIfAbsent(edgeKey, row);

                String next = isUpstream ? upId : downId;
                if (visited.add(next)) {
                    queue.add(Map.entry(next, depth + 1));
                }
            }
        }
    }

    private void ensureAssetEdgesSeeded() {
        try {
            Integer cnt = metaJdbc.queryForObject(
                    "SELECT COUNT(*) FROM dmp_lineage_edge WHERE lineage_level = 'ASSET'", Integer.class);
            if (cnt != null && cnt == 0 && !extractors.isEmpty()) {
                syncAllExtractors();
            }
        } catch (Exception ignored) {
        }
    }

    private Map<String, String> loadDisplayNameIndex() {
        Map<String, String> names = new HashMap<>();
        safeLoadNames("SELECT schema_name, table_name, cn_name FROM dmp_table_asset", r -> {
            String full = str(r.get("schema_name")) + "." + str(r.get("table_name"));
            String cn = str(r.get("cn_name"));
            if (!cn.isBlank()) names.put(full, cn + " (" + full + ")");
        });
        safeLoadNames("SELECT model_code, model_name FROM dmp_semantic_model", r -> {
            String code = str(r.get("model_code"));
            String name = str(r.get("model_name"));
            if (!code.isBlank()) names.put("model:" + code, name.isBlank() ? code : name);
        });
        safeLoadNames("SELECT metric_code, metric_name FROM dmp_metric_definition", r -> {
            String code = str(r.get("metric_code"));
            String name = str(r.get("metric_name"));
            if (!code.isBlank()) names.put("metric:" + code, name.isBlank() ? code : name);
        });
        safeLoadNames("SELECT api_id, api_code, api_name FROM dmp_data_api", r -> {
            String key = !str(r.get("api_code")).isBlank() ? str(r.get("api_code")) : str(r.get("api_id"));
            String name = str(r.get("api_name"));
            if (!key.isBlank()) names.put("api:" + key, name.isBlank() ? key : name);
        });
        safeLoadNames("SELECT report_id, name FROM dmp_report_template", r -> {
            String id = str(r.get("report_id"));
            String name = str(r.get("name"));
            if (!id.isBlank()) names.put("report:" + id, name.isBlank() ? id : name);
        });
        safeLoadNames("SELECT dashboard_id, name FROM dmp_dashboard", r -> {
            String id = str(r.get("dashboard_id"));
            String name = str(r.get("name"));
            if (!id.isBlank()) names.put("dashboard:" + id, name.isBlank() ? id : name);
        });
        return names;
    }

    private void safeLoadNames(String sql, java.util.function.Consumer<Map<String, Object>> consumer) {
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList(sql);
            for (Map<String, Object> r : rows) consumer.accept(r);
        } catch (Exception ignored) {
        }
    }

    public static String inferAssetType(String nodeId) {
        if (nodeId == null) return "TABLE";
        String lower = nodeId.toLowerCase(Locale.ROOT);
        if (lower.startsWith("model:")) return "MODEL";
        if (lower.startsWith("metric:")) return "METRIC";
        if (lower.startsWith("api:")) return "API";
        if (lower.startsWith("report:")) return "REPORT";
        if (lower.startsWith("dashboard:")) return "DASHBOARD";
        if (lower.contains(":")) {
            return lower.substring(0, lower.indexOf(':')).toUpperCase(Locale.ROOT);
        }
        return "TABLE";
    }

    private String stripPrefix(String nodeId) {
        int idx = nodeId.indexOf(':');
        return idx >= 0 && idx < nodeId.length() - 1 ? nodeId.substring(idx + 1) : nodeId;
    }

    private String inferTableLayer(String tableName) {
        String lower = tableName == null ? "" : tableName.toLowerCase(Locale.ROOT);
        if (lower.startsWith("ods.")) return "ODS";
        if (lower.startsWith("dwd.")) return "DWD";
        if (lower.startsWith("dim.")) return "DIM";
        if (lower.startsWith("dws.")) return "DWS";
        if (lower.startsWith("ads.")) return "ADS";
        return "TABLE";
    }

    private int assetTypeRank(String type) {
        return switch (type) {
            case "TABLE" -> 1;
            case "MODEL" -> 2;
            case "METRIC" -> 3;
            case "API" -> 4;
            case "REPORT" -> 5;
            case "DASHBOARD" -> 6;
            default -> 9;
        };
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
