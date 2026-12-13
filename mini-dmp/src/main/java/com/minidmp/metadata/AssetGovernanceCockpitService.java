package com.minidmp.metadata;

import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 资产治理驾驶舱与冷热生命周期巡检服务（第 4 项）：
 * 1. 全域治理健康分与覆盖率统计（认证率、描述完整率、标签/术语覆盖率、DQC 覆盖率、存储占用）。
 * 2. 资产冷热生命周期分层诊断（HOT / WARM / COLD / ZOMBIE / ARCHIVED）。
 * 3. 治理缺陷巡检与一键处置闭环（标记待下线、归档清理、设置 TTL 保留期、恢复激活）及审计追踪。
 */
@Service
public class AssetGovernanceCockpitService {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> VALID_ACTIONS = Set.of("MARK_DEPRECATED", "ARCHIVE", "SET_TTL", "KEEP_ACTIVE");

    private final JdbcTemplate metaJdbc;

    public AssetGovernanceCockpitService(JdbcTemplate metaJdbc) {
        this.metaJdbc = metaJdbc;
    }

    @PostConstruct
    public void ensureTablesAndSeed() {
        metaJdbc.execute("""
                CREATE TABLE IF NOT EXISTS dmp_asset_lifecycle_action (
                    action_id       VARCHAR(64) PRIMARY KEY,
                    asset_urn       VARCHAR(256) NOT NULL,
                    asset_name      VARCHAR(128) NOT NULL,
                    asset_type      VARCHAR(32) NOT NULL,
                    action_type     VARCHAR(32) NOT NULL,
                    ttl_days        INT NOT NULL DEFAULT 0,
                    operator        VARCHAR(64) NOT NULL DEFAULT 'admin',
                    reason          VARCHAR(512) DEFAULT '',
                    created_at      VARCHAR(32) NOT NULL
                )""");

        seedIfEmpty();
    }

    private void seedIfEmpty() {
        try {
            Integer cnt = metaJdbc.queryForObject("SELECT COUNT(*) FROM dmp_asset_lifecycle_action", Integer.class);
            if (cnt == null || cnt == 0) {
                String now = nowStr();
                metaJdbc.update("""
                        INSERT INTO dmp_asset_lifecycle_action
                        (action_id, asset_urn, asset_name, asset_type, action_type, ttl_days, operator, reason, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                        "lc_seed_01", "urn:dmp:table:dws.dws_trade_order_1d", "交易日汇总宽表", "TABLE",
                        "SET_TTL", 365, "data_admin", "核心经营宽表，保留 365 天历史分区供同比分析", now);
            }
        } catch (Exception ignored) {
        }
    }

    // ==================== 治理驾驶舱全景总览 ====================

    public Map<String, Object> buildGovernanceOverview(List<Map<String, Object>> allAssets) {
        Map<String, String> lastAccessedMap = loadLastAccessedMap();
        Map<String, Map<String, Object>> latestActions = loadLatestActionByUrn();

        List<Map<String, Object>> inspectionItems = new ArrayList<>();
        int totalAssets = allAssets.size();
        int certifiedCount = 0;
        int documentedCount = 0;
        int taggedCount = 0;
        int totalTables = 0;
        int dqcCoveredTables = 0;
        int issueAssetCount = 0;
        long totalStorageBytes = 0L;
        int totalScoreSum = 0;

        Map<String, Integer> lifecycleCounts = new LinkedHashMap<>();
        lifecycleCounts.put("HOT", 0);
        lifecycleCounts.put("WARM", 0);
        lifecycleCounts.put("COLD", 0);
        lifecycleCounts.put("ZOMBIE", 0);
        lifecycleCounts.put("ARCHIVED", 0);

        Map<String, Integer> issueCounts = new LinkedHashMap<>();
        issueCounts.put("MISSING_DESCRIPTION", 0);
        issueCounts.put("UNCERTIFIED", 0);
        issueCounts.put("UNTAGGED", 0);
        issueCounts.put("NO_DQC_RULE", 0);
        issueCounts.put("ZOMBIE_ASSET", 0);
        issueCounts.put("DEPRECATED_ACTIVE", 0);

        Map<String, int[]> typeStats = new LinkedHashMap<>();
        for (String t : List.of("TABLE", "METRIC", "MODEL", "API", "DASHBOARD", "REPORT")) {
            // [total, certified, documented, tagged, scoreSum, coldOrZombie]
            typeStats.put(t, new int[6]);
        }

        Map<String, int[]> domainStats = new LinkedHashMap<>();
        // [total, scoreSum, certified, cold, zombie, issueCount]

        for (Map<String, Object> item : allAssets) {
            String urn = str(item.get("urn"));
            String assetType = str(item.get("assetType"));
            String domain = str(item.get("domain")).isBlank() ? "未分类" : str(item.get("domain"));
            String cert = str(item.get("certification")).toUpperCase(Locale.ROOT);
            String desc = str(item.get("description"));
            String owner = str(item.get("owner"));
            String steward = str(item.get("steward"));
            String status = str(item.get("status")).toUpperCase(Locale.ROOT);
            int heatScore = toInt(item.get("heatScore"));
            int viewCount = toInt(item.get("viewCount"));
            int favCount = toInt(item.get("favoriteCount"));
            int commentCount = toInt(item.get("commentCount"));
            boolean favorited = Boolean.TRUE.equals(item.get("favorited"));
            Map<String, Object> meta = asMap(item.get("meta"));

            boolean hasCert = "OFFICIAL".equals(cert) || "VERIFIED".equals(cert);
            boolean hasDesc = !desc.isBlank();
            boolean hasTags = (item.get("tags") instanceof List<?> tl && !tl.isEmpty())
                    || (item.get("glossaryTerms") instanceof List<?> gl && !gl.isEmpty());
            boolean hasOwner = !owner.isBlank() || !steward.isBlank();
            int dqcCnt = "TABLE".equals(assetType) ? toInt(meta.get("dqcRuleCount")) : -1;
            long storageBytes = "TABLE".equals(assetType) ? toLong(meta.get("storageBytes")) : 0L;
            totalStorageBytes += storageBytes;

            if (hasCert) certifiedCount++;
            if (hasDesc) documentedCount++;
            if (hasTags) taggedCount++;
            if ("TABLE".equals(assetType)) {
                totalTables++;
                if (dqcCnt > 0) dqcCoveredTables++;
            }

            // 计算单资产治理健康分（0-100）
            int score = 0;
            if ("TABLE".equals(assetType)) {
                if (hasDesc) score += 25;
                if (hasOwner) score += 15;
                if (hasCert) score += 20;
                if (hasTags) score += 20;
                if (dqcCnt > 0) score += 20;
            } else {
                if (hasDesc) score += 30;
                if (hasOwner) score += 20;
                if (hasCert) score += 25;
                if (hasTags) score += 25;
            }
            totalScoreSum += score;

            // 计算闲置天数与冷热分层
            String lastAccessed = lastAccessedMap.getOrDefault(urn, str(item.get("updatedAt")));
            int inactiveDays = computeInactiveDays(lastAccessed);
            Map<String, Object> latestAct = latestActions.get(urn);
            String actType = latestAct == null ? "" : str(latestAct.get("actionType"));
            int ttlDays = latestAct == null ? 0 : toInt(latestAct.get("ttlDays"));

            String lifecycleTier;
            if ("ARCHIVE".equals(actType)) {
                lifecycleTier = "ARCHIVED";
            } else if ("KEEP_ACTIVE".equals(actType) && heatScore < 10) {
                lifecycleTier = "WARM";
            } else if ("DEPRECATED".equals(cert) || (heatScore == 0 && ("DRAFT".equals(status) || inactiveDays >= 90))) {
                lifecycleTier = "ZOMBIE";
            } else if (heatScore >= 60 || viewCount >= 50) {
                lifecycleTier = "HOT";
            } else if (heatScore >= 10 || favorited || commentCount > 0) {
                lifecycleTier = "WARM";
            } else {
                lifecycleTier = "COLD";
            }
            lifecycleCounts.put(lifecycleTier, lifecycleCounts.getOrDefault(lifecycleTier, 0) + 1);

            // 识别具体治理缺陷
            List<String> issues = new ArrayList<>();
            if (!hasDesc) {
                issues.add("MISSING_DESCRIPTION");
                issueCounts.put("MISSING_DESCRIPTION", issueCounts.get("MISSING_DESCRIPTION") + 1);
            }
            if (!hasCert && !"DEPRECATED".equals(cert)) {
                issues.add("UNCERTIFIED");
                issueCounts.put("UNCERTIFIED", issueCounts.get("UNCERTIFIED") + 1);
            }
            if (!hasTags) {
                issues.add("UNTAGGED");
                issueCounts.put("UNTAGGED", issueCounts.get("UNTAGGED") + 1);
            }
            if ("TABLE".equals(assetType) && dqcCnt == 0) {
                issues.add("NO_DQC_RULE");
                issueCounts.put("NO_DQC_RULE", issueCounts.get("NO_DQC_RULE") + 1);
            }
            if ("ZOMBIE".equals(lifecycleTier)) {
                issues.add("ZOMBIE_ASSET");
                issueCounts.put("ZOMBIE_ASSET", issueCounts.get("ZOMBIE_ASSET") + 1);
            }
            if ("DEPRECATED".equals(cert) && !"ARCHIVED".equals(lifecycleTier)) {
                issues.add("DEPRECATED_ACTIVE");
                issueCounts.put("DEPRECATED_ACTIVE", issueCounts.get("DEPRECATED_ACTIVE") + 1);
            }
            if (!issues.isEmpty()) issueAssetCount++;

            // 聚合各资产类型 & 业务域维度统计
            int[] ts = typeStats.computeIfAbsent(assetType, k -> new int[6]);
            ts[0]++;
            if (hasCert) ts[1]++;
            if (hasDesc) ts[2]++;
            if (hasTags) ts[3]++;
            ts[4] += score;
            if ("COLD".equals(lifecycleTier) || "ZOMBIE".equals(lifecycleTier)) ts[5]++;

            int[] ds = domainStats.computeIfAbsent(domain, k -> new int[6]);
            ds[0]++;
            ds[1] += score;
            if (hasCert) ds[2]++;
            if ("COLD".equals(lifecycleTier)) ds[3]++;
            if ("ZOMBIE".equals(lifecycleTier)) ds[4]++;
            if (!issues.isEmpty()) ds[5]++;

            Map<String, Object> diag = new LinkedHashMap<>();
            diag.put("urn", urn);
            diag.put("name", item.get("name"));
            diag.put("code", item.get("code"));
            diag.put("assetType", assetType);
            diag.put("assetTypeLabel", item.get("assetTypeLabel"));
            diag.put("domain", domain);
            diag.put("owner", owner);
            diag.put("steward", steward);
            diag.put("certification", cert);
            diag.put("status", status);
            diag.put("heatScore", heatScore);
            diag.put("viewCount", viewCount);
            diag.put("favoriteCount", favCount);
            diag.put("lastAccessedAt", lastAccessed);
            diag.put("inactiveDays", inactiveDays);
            diag.put("storageBytes", storageBytes);
            diag.put("lifecycleTier", lifecycleTier);
            diag.put("govScore", score);
            diag.put("issues", issues);
            diag.put("suggestion", buildSuggestion(lifecycleTier, issues));
            diag.put("ttlDays", ttlDays);
            diag.put("lifecycleAction", actType);
            diag.put("targetMenu", item.get("targetMenu"));
            diag.put("refId", item.get("refId"));
            diag.put("meta", meta);
            inspectionItems.add(diag);
        }

        // 优先把僵尸/冷资产及健康分低的资产排前面，方便治理人员一眼定位
        inspectionItems.sort(Comparator
                .comparingInt((Map<String, Object> m) -> tierPriority(str(m.get("lifecycleTier"))))
                .thenComparingInt(m -> toInt(m.get("govScore"))));

        int avgHealthScore = totalAssets == 0 ? 100 : Math.round((float) totalScoreSum / totalAssets);
        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("totalAssets", totalAssets);
        kpis.put("healthScore", avgHealthScore);
        kpis.put("certifiedCount", certifiedCount);
        kpis.put("certifiedRate", pct(certifiedCount, totalAssets));
        kpis.put("documentedCount", documentedCount);
        kpis.put("documentedRate", pct(documentedCount, totalAssets));
        kpis.put("taggedCount", taggedCount);
        kpis.put("taggedRate", pct(taggedCount, totalAssets));
        kpis.put("totalTables", totalTables);
        kpis.put("dqcCoveredTables", dqcCoveredTables);
        kpis.put("dqcCoverageRate", totalTables == 0 ? 100 : pct(dqcCoveredTables, totalTables));
        kpis.put("hotCount", lifecycleCounts.get("HOT"));
        kpis.put("warmCount", lifecycleCounts.get("WARM"));
        kpis.put("coldCount", lifecycleCounts.get("COLD"));
        kpis.put("zombieCount", lifecycleCounts.get("ZOMBIE"));
        kpis.put("archivedCount", lifecycleCounts.get("ARCHIVED"));
        kpis.put("issueAssetCount", issueAssetCount);
        kpis.put("totalStorageBytes", totalStorageBytes);

        List<Map<String, Object>> byAssetType = new ArrayList<>();
        for (Map.Entry<String, int[]> e : typeStats.entrySet()) {
            int[] v = e.getValue();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("assetType", e.getKey());
            row.put("label", assetTypeLabel(e.getKey()));
            row.put("total", v[0]);
            row.put("certified", v[1]);
            row.put("documented", v[2]);
            row.put("tagged", v[3]);
            row.put("avgScore", v[0] == 0 ? 0 : Math.round((float) v[4] / v[0]));
            row.put("coldOrZombie", v[5]);
            byAssetType.add(row);
        }

        List<Map<String, Object>> byDomain = new ArrayList<>();
        for (Map.Entry<String, int[]> e : domainStats.entrySet()) {
            int[] v = e.getValue();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("domain", e.getKey());
            row.put("total", v[0]);
            row.put("avgScore", v[0] == 0 ? 0 : Math.round((float) v[1] / v[0]));
            row.put("certifiedCount", v[2]);
            row.put("coldCount", v[3]);
            row.put("zombieCount", v[4]);
            row.put("issueCount", v[5]);
            byDomain.add(row);
        }
        byDomain.sort(Comparator.comparingInt((Map<String, Object> m) -> toInt(m.get("total"))).reversed());

        List<Map<String, Object>> lifecycleDist = new ArrayList<>();
        for (Map.Entry<String, Integer> e : lifecycleCounts.entrySet()) {
            lifecycleDist.add(Map.of("tier", e.getKey(), "label", tierLabel(e.getKey()), "count", e.getValue()));
        }

        List<Map<String, Object>> issueSummary = new ArrayList<>();
        for (Map.Entry<String, Integer> e : issueCounts.entrySet()) {
            issueSummary.add(Map.of("issueType", e.getKey(), "label", issueLabel(e.getKey()), "count", e.getValue()));
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("inspectedAt", nowStr());
        res.put("kpis", kpis);
        res.put("byAssetType", byAssetType);
        res.put("byDomain", byDomain);
        res.put("lifecycleDistribution", lifecycleDist);
        res.put("issueSummary", issueSummary);
        res.put("inspectionItems", inspectionItems);
        res.put("recentActions", listLifecycleActions(null, 20));
        return res;
    }

    public Map<String, Object> runLifecycleInspection(
            List<Map<String, Object>> allAssets,
            String tierFilter,
            String issueFilter,
            String domainFilter) {
        Map<String, Object> overview = buildGovernanceOverview(allAssets);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> allItems = (List<Map<String, Object>>) overview.get("inspectionItems");

        String tf = str(tierFilter).toUpperCase(Locale.ROOT);
        String isf = str(issueFilter).toUpperCase(Locale.ROOT);
        String df = str(domainFilter).toLowerCase(Locale.ROOT);

        List<Map<String, Object>> matched = new ArrayList<>();
        for (Map<String, Object> item : allItems) {
            if (!tf.isBlank() && !"ALL".equals(tf) && !tf.equals(str(item.get("lifecycleTier")))) continue;
            if (!df.isBlank() && !"all".equals(df) && !df.equals(str(item.get("domain")).toLowerCase(Locale.ROOT))) continue;
            if (!isf.isBlank() && !"ALL".equals(isf)) {
                @SuppressWarnings("unchecked")
                List<String> issues = item.get("issues") instanceof List<?> l ? (List<String>) l : List.of();
                if (!issues.contains(isf)) continue;
            }
            matched.add(item);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("inspectedAt", overview.get("inspectedAt"));
        out.put("kpis", overview.get("kpis"));
        out.put("total", matched.size());
        out.put("items", matched);
        return out;
    }

    // ==================== 生命周期处置闭环与审计日志 ====================

    public Map<String, Object> applyLifecycleAction(
            Map<String, Object> body,
            AssetGovernanceEnrichmentService enrichmentService) {
        if (body == null) throw new IllegalArgumentException("请求体不能为空");
        String urn = str(body.get("assetUrn"));
        String actionType = str(body.get("actionType")).toUpperCase(Locale.ROOT);
        if (urn.isBlank()) throw new IllegalArgumentException("assetUrn 不能为空");
        if (!VALID_ACTIONS.contains(actionType)) {
            throw new IllegalArgumentException("不支持的生命周期处置动作: " + actionType);
        }

        String assetName = str(body.get("assetName"));
        if (assetName.isBlank()) assetName = urn;
        String assetType = str(body.get("assetType")).toUpperCase(Locale.ROOT);
        if (assetType.isBlank()) assetType = "TABLE";
        String operator = str(body.get("operator"));
        if (operator.isBlank()) operator = "admin";
        String reason = str(body.get("reason"));
        int ttlDays = toInt(body.get("ttlDays"));
        if ("SET_TTL".equals(actionType) && ttlDays <= 0) ttlDays = 90;

        String actionId = "lc_" + UUID.randomUUID().toString().substring(0, 8);
        String now = nowStr();

        metaJdbc.update("""
                INSERT INTO dmp_asset_lifecycle_action
                (action_id, asset_urn, asset_name, asset_type, action_type, ttl_days, operator, reason, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                actionId, urn, assetName, assetType, actionType, ttlDays, operator, reason, now);

        // 与资产认证元数据联动：标记待下线或归档时同步设置 DEPRECATED，保留激活时如原为 DEPRECATED 则恢复为 NONE
        if (enrichmentService != null) {
            Map<String, Object> existingGov = enrichmentService.loadAllGovernanceMeta().get(urn);
            List<?> existingTags = existingGov != null && existingGov.get("tags") instanceof List<?> tl ? tl : List.of();
            String existingSteward = existingGov == null ? "" : str(existingGov.get("steward"));
            String existingCert = existingGov == null ? "NONE" : str(existingGov.get("certification"));
            String existingNote = existingGov == null ? "" : str(existingGov.get("certificationNote"));

            if ("MARK_DEPRECATED".equals(actionType) || "ARCHIVE".equals(actionType)) {
                Map<String, Object> govPayload = new LinkedHashMap<>();
                govPayload.put("assetUrn", urn);
                govPayload.put("certification", "DEPRECATED");
                govPayload.put("certificationNote", reason.isBlank()
                        ? ("ARCHIVE".equals(actionType) ? "已由治理驾驶舱归档清理" : "已由治理驾驶舱标记待下线")
                        : reason);
                govPayload.put("tags", existingTags);
                govPayload.put("steward", existingSteward);
                enrichmentService.saveGovernanceMeta(govPayload);
            } else if ("KEEP_ACTIVE".equals(actionType) && "DEPRECATED".equalsIgnoreCase(existingCert)) {
                Map<String, Object> govPayload = new LinkedHashMap<>();
                govPayload.put("assetUrn", urn);
                govPayload.put("certification", "NONE");
                govPayload.put("certificationNote", existingNote);
                govPayload.put("tags", existingTags);
                govPayload.put("steward", existingSteward);
                enrichmentService.saveGovernanceMeta(govPayload);
            }
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("actionId", actionId);
        res.put("assetUrn", urn);
        res.put("assetName", assetName);
        res.put("assetType", assetType);
        res.put("actionType", actionType);
        res.put("ttlDays", ttlDays);
        res.put("operator", operator);
        res.put("reason", reason);
        res.put("createdAt", now);
        return res;
    }

    public List<Map<String, Object>> listLifecycleActions(String assetUrn, int limit) {
        int cap = limit <= 0 ? 30 : Math.min(limit, 200);
        String urn = str(assetUrn);
        List<Map<String, Object>> rows = urn.isBlank()
                ? metaJdbc.queryForList("SELECT * FROM dmp_asset_lifecycle_action ORDER BY created_at DESC LIMIT ?", cap)
                : metaJdbc.queryForList("SELECT * FROM dmp_asset_lifecycle_action WHERE asset_urn = ? ORDER BY created_at DESC LIMIT ?", urn, cap);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("actionId", str(r.get("action_id")));
            m.put("assetUrn", str(r.get("asset_urn")));
            m.put("assetName", str(r.get("asset_name")));
            m.put("assetType", str(r.get("asset_type")));
            m.put("actionType", str(r.get("action_type")));
            m.put("ttlDays", toInt(r.get("ttl_days")));
            m.put("operator", str(r.get("operator")));
            m.put("reason", str(r.get("reason")));
            m.put("createdAt", str(r.get("created_at")));
            out.add(m);
        }
        return out;
    }

    // ==================== 内部辅助 ====================

    private Map<String, String> loadLastAccessedMap() {
        Map<String, String> map = new HashMap<>();
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList("SELECT asset_urn, last_accessed_at FROM dmp_asset_usage_stats");
            for (Map<String, Object> r : rows) {
                map.put(str(r.get("asset_urn")), str(r.get("last_accessed_at")));
            }
        } catch (Exception ignored) {
        }
        return map;
    }

    private Map<String, Map<String, Object>> loadLatestActionByUrn() {
        Map<String, Map<String, Object>> map = new HashMap<>();
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList(
                    "SELECT * FROM dmp_asset_lifecycle_action ORDER BY created_at DESC");
            for (Map<String, Object> r : rows) {
                String urn = str(r.get("asset_urn"));
                if (!map.containsKey(urn)) {
                    Map<String, Object> m = new HashMap<>();
                    m.put("actionType", str(r.get("action_type")));
                    m.put("ttlDays", toInt(r.get("ttl_days")));
                    m.put("createdAt", str(r.get("created_at")));
                    map.put(urn, m);
                }
            }
        } catch (Exception ignored) {
        }
        return map;
    }

    private int computeInactiveDays(String ts) {
        if (ts == null || ts.isBlank()) return 30;
        try {
            String clean = ts.replace('T', ' ');
            if (clean.length() > 19) clean = clean.substring(0, 19);
            LocalDateTime dt = LocalDateTime.parse(clean, TS_FMT);
            long days = Duration.between(dt, LocalDateTime.now()).toDays();
            return (int) Math.max(0, days);
        } catch (Exception e) {
            return 0;
        }
    }

    private int tierPriority(String tier) {
        return switch (tier) {
            case "ZOMBIE" -> 0;
            case "COLD" -> 1;
            case "WARM" -> 2;
            case "HOT" -> 3;
            default -> 4; // ARCHIVED
        };
    }

    private String tierLabel(String tier) {
        return switch (tier) {
            case "HOT" -> "热资产";
            case "WARM" -> "温资产";
            case "COLD" -> "冷资产";
            case "ZOMBIE" -> "僵尸资产";
            case "ARCHIVED" -> "已归档";
            default -> tier;
        };
    }

    private String issueLabel(String code) {
        return switch (code) {
            case "MISSING_DESCRIPTION" -> "缺少业务描述";
            case "UNCERTIFIED" -> "未完成认证";
            case "UNTAGGED" -> "未打标/无术语";
            case "NO_DQC_RULE" -> "缺少 DQC 规则";
            case "ZOMBIE_ASSET" -> "僵尸待清理";
            case "DEPRECATED_ACTIVE" -> "待下线未归档";
            default -> code;
        };
    }

    private String assetTypeLabel(String type) {
        return switch (type) {
            case "TABLE" -> "物理表";
            case "METRIC" -> "语义指标";
            case "MODEL" -> "语义模型";
            case "API" -> "开放 API";
            case "DASHBOARD" -> "业务看板";
            case "REPORT" -> "中国式报表";
            default -> type;
        };
    }

    private String buildSuggestion(String tier, List<String> issues) {
        if ("ARCHIVED".equals(tier)) return "已完成归档，保持只读留存";
        if ("ZOMBIE".equals(tier)) return "建议核实下游依赖后执行归档或标记待下线";
        if (issues.contains("NO_DQC_RULE")) return "建议配置核心字段 DQC 质量校验规则";
        if (issues.contains("MISSING_DESCRIPTION")) return "建议补全业务口径描述与数据管家";
        if ("COLD".equals(tier)) return "低频冷资产，建议设置生命周期 TTL 或评估下线";
        if (issues.contains("UNCERTIFIED")) return "建议完成官方/校验认证并补充资产标签";
        return "治理状态健康，保持常态化巡检";
    }

    private int pct(int part, int total) {
        if (total <= 0) return 0;
        return Math.round((part * 100.0f) / total);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private int toInt(Object o) {
        if (o instanceof Number n) return n.intValue();
        try {
            return o == null ? 0 : Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private long toLong(Object o) {
        if (o instanceof Number n) return n.longValue();
        try {
            return o == null ? 0L : Long.parseLong(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private String nowStr() {
        return LocalDateTime.now().format(TS_FMT);
    }
}
