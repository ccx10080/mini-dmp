package com.minidmp.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.metadata.AssetGovernanceCockpitService;
import com.minidmp.metadata.AssetGovernanceEnrichmentService;
import com.minidmp.metadata.AssetMarketplaceService;
import com.minidmp.metadata.catalog.ApiAssetCatalogProvider;
import com.minidmp.metadata.catalog.AssetRelationResolver;
import com.minidmp.metadata.catalog.DashboardAssetCatalogProvider;
import com.minidmp.metadata.catalog.MetricAssetCatalogProvider;
import com.minidmp.metadata.catalog.ModelAssetCatalogProvider;
import com.minidmp.metadata.catalog.ReportAssetCatalogProvider;
import com.minidmp.metadata.catalog.TableAssetCatalogProvider;
import com.minidmp.metadata.catalog.UnifiedAssetCatalogService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 全域统一资产目录薄壳控制器（HTTP 适配层）：
 * 1. 全域资产检索、分面统计与跨类型关联 -> {@link UnifiedAssetCatalogService} (SPI 插件化采集)
 * 2. 业务术语表、多维标签与官方认证 -> {@link AssetGovernanceEnrichmentService}
 * 3. 收藏、热度排行、权限申请与评论 -> {@link AssetMarketplaceService}
 * 4. 治理驾驶舱与冷热生命周期巡检 -> {@link AssetGovernanceCockpitService}
 */
@RestController
@RequestMapping("/api/v1/assets/catalog")
public class UnifiedAssetCatalogController {

    private final UnifiedAssetCatalogService catalogService;
    private final AssetGovernanceEnrichmentService enrichmentService;
    private final AssetMarketplaceService marketplaceService;
    private final AssetGovernanceCockpitService cockpitService;

    /**
     * 供非 Spring 上下文单元测试直接装配默认 6 类 SPI 采集器使用。
     */
    public UnifiedAssetCatalogController(JdbcTemplate metaJdbc) {
        AssetGovernanceEnrichmentService enrich = new AssetGovernanceEnrichmentService(metaJdbc, new ObjectMapper());
        AssetMarketplaceService market = new AssetMarketplaceService(metaJdbc);
        AssetGovernanceCockpitService cockpit = new AssetGovernanceCockpitService(metaJdbc);
        enrich.ensureTablesAndSeed();
        market.ensureTablesAndSeed();
        cockpit.ensureTablesAndSeed();

        this.enrichmentService = enrich;
        this.marketplaceService = market;
        this.cockpitService = cockpit;
        this.catalogService = new UnifiedAssetCatalogService(
                List.of(
                        new TableAssetCatalogProvider(metaJdbc),
                        new MetricAssetCatalogProvider(metaJdbc),
                        new ModelAssetCatalogProvider(metaJdbc),
                        new ApiAssetCatalogProvider(metaJdbc),
                        new DashboardAssetCatalogProvider(metaJdbc),
                        new ReportAssetCatalogProvider(metaJdbc)
                ),
                enrich,
                market,
                new AssetRelationResolver()
        );
    }

    @Autowired
    public UnifiedAssetCatalogController(
            UnifiedAssetCatalogService catalogService,
            AssetGovernanceEnrichmentService enrichmentService,
            AssetMarketplaceService marketplaceService,
            AssetGovernanceCockpitService cockpitService) {
        this.catalogService = catalogService;
        this.enrichmentService = enrichmentService;
        this.marketplaceService = marketplaceService;
        this.cockpitService = cockpitService;
    }

    // ==================== 全域检索与跨类型关联 ====================

    @GetMapping
    public Map<String, Object> searchCatalog(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false, defaultValue = "ALL") String assetType,
            @RequestParam(required = false) String domain,
            @RequestParam(required = false) String layer,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String certification,
            @RequestParam(required = false) String tag,
            @RequestParam(required = false, defaultValue = "admin") String userId,
            @RequestParam(required = false, defaultValue = "false") boolean onlyFavorites,
            @RequestParam(required = false, defaultValue = "DEFAULT") String sortBy) {
        return ok(catalogService.searchCatalog(
                keyword, assetType, domain, layer, status, owner, certification, tag, userId, onlyFavorites, sortBy));
    }

    @GetMapping("/relations")
    public Map<String, Object> getAssetRelations(@RequestParam String urn) {
        return ok(catalogService.getAssetRelations(urn));
    }

    // ==================== 资产认证、多维标签与业务术语表 ====================

    @PutMapping("/governance")
    public Map<String, Object> saveAssetGovernance(@RequestBody Map<String, Object> body) {
        return ok(enrichmentService.saveGovernanceMeta(body));
    }

    @GetMapping("/tags")
    public Map<String, Object> listAssetTags() {
        return ok(Map.of("items", enrichmentService.listAllTags()));
    }

    @GetMapping("/glossary")
    public Map<String, Object> listGlossary(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String category) {
        return ok(Map.of("items", enrichmentService.listGlossaryTerms(keyword, category)));
    }

    @PostMapping("/glossary")
    public Map<String, Object> saveGlossary(@RequestBody Map<String, Object> body) {
        return ok(enrichmentService.saveGlossaryTerm(body));
    }

    @DeleteMapping("/glossary/{termId}")
    public Map<String, Object> deleteGlossary(@PathVariable String termId) {
        return ok(Map.of("termId", termId, "deleted", enrichmentService.deleteGlossaryTerm(termId)));
    }

    @PostMapping("/glossary/{termId}/bindings")
    public Map<String, Object> saveGlossaryBinding(@PathVariable String termId, @RequestBody Map<String, Object> body) {
        return ok(enrichmentService.saveGlossaryBinding(termId, body));
    }

    // ==================== 数据集市消费闭环 ====================

    @PostMapping("/favorites/toggle")
    public Map<String, Object> toggleFavorite(@RequestBody Map<String, Object> body) {
        String urn = body == null ? "" : str(body.get("assetUrn"));
        String userId = body == null ? "admin" : str(body.get("userId"));
        return ok(marketplaceService.toggleFavorite(userId, urn));
    }

    @PostMapping("/view")
    public Map<String, Object> recordAssetView(@RequestBody Map<String, Object> body) {
        String urn = body == null ? "" : str(body.get("assetUrn"));
        return ok(marketplaceService.recordView(urn));
    }

    @GetMapping("/comments")
    public Map<String, Object> listAssetComments(@RequestParam(required = false) String urn) {
        return ok(Map.of("items", marketplaceService.listComments(urn)));
    }

    @PostMapping("/comments")
    public Map<String, Object> addAssetComment(@RequestBody Map<String, Object> body) {
        return ok(marketplaceService.addComment(body));
    }

    @DeleteMapping("/comments/{commentId}")
    public Map<String, Object> deleteAssetComment(@PathVariable String commentId) {
        return ok(Map.of("commentId", commentId, "deleted", marketplaceService.deleteComment(commentId)));
    }

    @GetMapping("/access-requests")
    public Map<String, Object> listAccessRequests(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String urn) {
        return ok(Map.of("items", marketplaceService.listAccessRequests(status, urn)));
    }

    @PostMapping("/access-requests")
    public Map<String, Object> createAccessRequest(@RequestBody Map<String, Object> body) {
        return ok(marketplaceService.createAccessRequest(body));
    }

    @PostMapping("/access-requests/{requestId}/review")
    public Map<String, Object> reviewAccessRequest(@PathVariable String requestId, @RequestBody Map<String, Object> body) {
        return ok(marketplaceService.reviewAccessRequest(requestId, body));
    }

    // ==================== 资产治理驾驶舱与冷热生命周期巡检 ====================

    @GetMapping("/cockpit/overview")
    public Map<String, Object> getGovernanceCockpitOverview() {
        return ok(cockpitService.buildGovernanceOverview(catalogService.collectAllAssets("admin")));
    }

    @PostMapping("/cockpit/inspect")
    public Map<String, Object> runLifecycleInspection(@RequestBody(required = false) Map<String, Object> body) {
        String tier = body == null ? null : str(body.get("tier"));
        String issueType = body == null ? null : str(body.get("issueType"));
        String domain = body == null ? null : str(body.get("domain"));
        return ok(cockpitService.runLifecycleInspection(catalogService.collectAllAssets("admin"), tier, issueType, domain));
    }

    @PostMapping("/cockpit/lifecycle-action")
    public Map<String, Object> applyLifecycleAction(@RequestBody Map<String, Object> body) {
        return ok(cockpitService.applyLifecycleAction(body, enrichmentService));
    }

    @GetMapping("/cockpit/lifecycle-actions")
    public Map<String, Object> listLifecycleActions(
            @RequestParam(required = false) String urn,
            @RequestParam(required = false, defaultValue = "30") int limit) {
        return ok(Map.of("items", cockpitService.listLifecycleActions(urn, limit)));
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("code", "OK");
        res.put("message", "success");
        res.put("trace_id", "cat_" + UUID.randomUUID().toString().substring(0, 8));
        res.put("data", data);
        return res;
    }
}
