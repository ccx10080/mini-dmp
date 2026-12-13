package com.minidmp.metadata.catalog;

import com.minidmp.metadata.AssetGovernanceEnrichmentService;
import com.minidmp.metadata.AssetMarketplaceService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 全域统一资产目录编排服务（高内聚门面）：
 * 1. 通过 Spring 自动注入的 {@link AssetCatalogProvider} SPI 列表聚合全域多类型资产。
 * 2. 统一串联语义治理富化（认证/标签/术语）与数据集市热度统计。
 * 3. 提供跨资产全文检索、多维分面统计、排序与跨类型关联解析。
 */
@Service
public class UnifiedAssetCatalogService {

    private final List<AssetCatalogProvider> providers;
    private final AssetGovernanceEnrichmentService enrichmentService;
    private final AssetMarketplaceService marketplaceService;
    private final AssetRelationResolver relationResolver;

    public UnifiedAssetCatalogService(
            List<AssetCatalogProvider> providers,
            AssetGovernanceEnrichmentService enrichmentService,
            AssetMarketplaceService marketplaceService,
            AssetRelationResolver relationResolver) {
        this.providers = providers == null ? List.of()
                : providers.stream().sorted(Comparator.comparingInt(AssetCatalogProvider::order)).toList();
        this.enrichmentService = enrichmentService;
        this.marketplaceService = marketplaceService;
        this.relationResolver = relationResolver;
    }

    /**
     * 聚合所有已注册 SPI 采集器的资产，并完成治理元数据与集市热度富化。
     */
    public List<Map<String, Object>> collectAllAssets(String userId) {
        List<Map<String, Object>> all = new ArrayList<>();
        for (AssetCatalogProvider provider : providers) {
            try {
                List<Map<String, Object>> batch = provider.collectAssets();
                if (batch != null && !batch.isEmpty()) {
                    all.addAll(batch);
                }
            } catch (Exception ignored) {
            }
        }
        enrichGovernanceAndGlossary(all);
        marketplaceService.enrichMarketplaceStats(all, userId);
        return all;
    }

    public Map<String, Object> searchCatalog(
            String keyword,
            String assetType,
            String domain,
            String layer,
            String status,
            String owner,
            String certification,
            String tag,
            String userId,
            boolean onlyFavorites,
            String sortBy) {

        List<Map<String, Object>> allItems = collectAllAssets(userId);

        String kw = normalize(keyword);
        String typeFilter = normalizeUpper(assetType);
        String domainFilter = normalize(domain);
        String layerFilter = normalizeUpper(layer);
        String statusFilter = normalizeUpper(status);
        String ownerFilter = normalize(owner);
        String certFilter = normalizeUpper(certification);
        String tagFilter = normalize(tag);

        List<Map<String, Object>> baseMatched = new ArrayList<>();
        for (Map<String, Object> item : allItems) {
            if (!matchesKeyword(item, kw)) continue;
            if (!domainFilter.isBlank() && !"all".equals(domainFilter)
                    && !normalize(str(item.get("domain"))).equals(domainFilter)) continue;
            if (!layerFilter.isBlank() && !"ALL".equals(layerFilter)
                    && !normalizeUpper(str(item.get("layer"))).equals(layerFilter)) continue;
            if (!statusFilter.isBlank() && !"ALL".equals(statusFilter)
                    && !normalizeUpper(str(item.get("status"))).equals(statusFilter)) continue;
            if (!ownerFilter.isBlank() && !"all".equals(ownerFilter)) {
                String o1 = normalize(str(item.get("owner")));
                String o2 = normalize(str(item.get("bizOwner")));
                String o3 = normalize(str(item.get("steward")));
                if (!o1.equals(ownerFilter) && !o2.equals(ownerFilter) && !o3.equals(ownerFilter)) continue;
            }
            if (!certFilter.isBlank() && !"ALL".equals(certFilter)
                    && !normalizeUpper(str(item.get("certification"))).equals(certFilter)) continue;
            if (!tagFilter.isBlank() && !"all".equals(tagFilter)) {
                boolean hasTag = false;
                if (item.get("tags") instanceof List<?> tList) {
                    for (Object t : tList) {
                        if (normalize(str(t)).equals(tagFilter)) {
                            hasTag = true;
                            break;
                        }
                    }
                }
                if (!hasTag) continue;
            }
            if (onlyFavorites && !Boolean.TRUE.equals(item.get("favorited"))) continue;
            baseMatched.add(item);
        }

        Map<String, Integer> typeCounts = new LinkedHashMap<>();
        typeCounts.put("ALL", baseMatched.size());
        for (AssetCatalogProvider p : providers) {
            typeCounts.putIfAbsent(p.assetType(), 0);
        }
        for (Map<String, Object> item : baseMatched) {
            String t = str(item.get("assetType"));
            typeCounts.put(t, typeCounts.getOrDefault(t, 0) + 1);
        }

        List<Map<String, Object>> filtered = new ArrayList<>();
        for (Map<String, Object> item : baseMatched) {
            if (!typeFilter.isBlank() && !"ALL".equals(typeFilter)
                    && !typeFilter.equalsIgnoreCase(str(item.get("assetType")))) {
                continue;
            }
            filtered.add(item);
        }

        String sortMode = normalizeUpper(sortBy);
        if ("HOT".equals(sortMode)) {
            filtered.sort(Comparator.comparingInt((Map<String, Object> m) -> toInt(m.get("heatScore"))).reversed());
        } else if ("FAVORITES".equals(sortMode)) {
            filtered.sort(Comparator
                    .comparing((Map<String, Object> m) -> Boolean.TRUE.equals(m.get("favorited")) ? 0 : 1)
                    .thenComparingInt(m -> -toInt(m.get("favoriteCount")))
                    .thenComparingInt(m -> -toInt(m.get("heatScore"))));
        }

        List<Map<String, Object>> kwMatched = new ArrayList<>();
        for (Map<String, Object> item : allItems) {
            if (matchesKeyword(item, kw)) kwMatched.add(item);
        }

        Map<String, Object> facets = new LinkedHashMap<>();
        facets.put("domains", buildFacetList(kwMatched, "domain"));
        facets.put("owners", buildFacetList(kwMatched, "owner"));
        facets.put("statuses", buildFacetList(kwMatched, "status"));
        facets.put("layers", buildFacetList(kwMatched, "layer"));
        facets.put("certifications", buildCertificationFacets(kwMatched));
        facets.put("tags", buildTagFacets(kwMatched));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", filtered.size());
        data.put("globalTotal", allItems.size());
        data.put("typeCounts", typeCounts);
        data.put("facets", facets);
        data.put("hotAssets", marketplaceService.buildHotAssets(allItems, 5));
        data.put("marketplaceSummary", marketplaceService.buildMarketplaceSummary(userId));
        data.put("items", filtered);
        return data;
    }

    public Map<String, Object> getAssetRelations(String urn) {
        return relationResolver.resolveRelations(urn, collectAllAssets("admin"));
    }

    private void enrichGovernanceAndGlossary(List<Map<String, Object>> items) {
        Map<String, Map<String, Object>> govMap = enrichmentService.loadAllGovernanceMeta();
        Map<String, List<Map<String, Object>>> termMap = enrichmentService.loadBindingsGroupedByUrn();
        for (Map<String, Object> item : items) {
            String urn = str(item.get("urn"));
            Map<String, Object> gov = govMap.get(urn);
            if (gov != null) {
                item.put("certification", gov.getOrDefault("certification", "NONE"));
                item.put("certificationNote", gov.getOrDefault("certificationNote", ""));
                item.put("tags", gov.getOrDefault("tags", List.of()));
                item.put("steward", gov.getOrDefault("steward", ""));
            } else {
                item.put("certification", "NONE");
                item.put("certificationNote", "");
                item.put("tags", List.of());
                item.put("steward", "");
            }
            item.put("glossaryTerms", termMap.getOrDefault(urn, List.of()));
        }
    }

    private boolean matchesKeyword(Map<String, Object> item, String kw) {
        if (kw.isBlank()) return true;
        StringBuilder sb = new StringBuilder();
        sb.append(str(item.get("name"))).append(' ')
                .append(str(item.get("code"))).append(' ')
                .append(str(item.get("subTitle"))).append(' ')
                .append(str(item.get("domain"))).append(' ')
                .append(str(item.get("owner"))).append(' ')
                .append(str(item.get("bizOwner"))).append(' ')
                .append(str(item.get("steward"))).append(' ')
                .append(str(item.get("description"))).append(' ')
                .append(str(item.get("assetTypeLabel"))).append(' ');
        if (item.get("tags") instanceof List<?> tList) {
            for (Object t : tList) sb.append(str(t)).append(' ');
        }
        if (item.get("glossaryTerms") instanceof List<?> gList) {
            for (Object g : gList) {
                if (g instanceof Map<?, ?> gm) {
                    sb.append(str(gm.get("termName"))).append(' ').append(str(gm.get("enName"))).append(' ');
                }
            }
        }
        return sb.toString().toLowerCase(Locale.ROOT).contains(kw);
    }

    private List<Map<String, Object>> buildFacetList(List<Map<String, Object>> items, String field) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Map<String, Object> item : items) {
            String v = str(item.get(field));
            if (v.isBlank()) continue;
            counts.put(v, counts.getOrDefault(v, 0) + 1);
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            list.add(Map.of("value", e.getKey(), "count", e.getValue()));
        }
        list.sort(Comparator.comparingInt((Map<String, Object> m) -> ((Number) m.get("count")).intValue()).reversed());
        return list;
    }

    private List<Map<String, Object>> buildCertificationFacets(List<Map<String, Object>> items) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Map<String, Object> item : items) {
            String v = str(item.get("certification"));
            if (v.isBlank() || "NONE".equalsIgnoreCase(v)) continue;
            counts.put(v, counts.getOrDefault(v, 0) + 1);
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            list.add(Map.of("value", e.getKey(), "count", e.getValue()));
        }
        list.sort(Comparator.comparingInt((Map<String, Object> m) -> ((Number) m.get("count")).intValue()).reversed());
        return list;
    }

    private List<Map<String, Object>> buildTagFacets(List<Map<String, Object>> items) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Map<String, Object> item : items) {
            if (item.get("tags") instanceof List<?> tList) {
                for (Object t : tList) {
                    String s = str(t);
                    if (!s.isBlank()) counts.put(s, counts.getOrDefault(s, 0) + 1);
                }
            }
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            list.add(Map.of("value", e.getKey(), "count", e.getValue()));
        }
        list.sort(Comparator.comparingInt((Map<String, Object> m) -> ((Number) m.get("count")).intValue()).reversed());
        return list;
    }

    private int toInt(Object o) {
        if (o instanceof Number n) return n.intValue();
        try {
            return o == null ? 0 : Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private String normalize(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeUpper(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
