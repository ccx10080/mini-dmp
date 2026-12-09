package com.minidmp.api;

import com.minidmp.engine.ParquetStorageService;
import com.minidmp.metadata.MetadataCollectorService;
import com.minidmp.sync.OfflineSyncService;
import com.minidmp.sync.SyncRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class SyncAndMetadataController {

    private final OfflineSyncService syncService;
    private final MetadataCollectorService metadataService;
    private final ParquetStorageService parquetStorageService;

    public SyncAndMetadataController(OfflineSyncService syncService,
                                     MetadataCollectorService metadataService,
                                     ParquetStorageService parquetStorageService) {
        this.syncService = syncService;
        this.metadataService = metadataService;
        this.parquetStorageService = parquetStorageService;
    }

    @PostMapping("/sync/execute")
    public Map<String, Object> executeSync(@Valid @RequestBody SyncRequest req) {
        return ok(syncService.executeSync(req));
    }

    @PostMapping("/metadata/scan/{datasourceCode}")
    public Map<String, Object> scanMetadata(@PathVariable String datasourceCode) {
        return ok(metadataService.scanDatasource(datasourceCode));
    }

    @GetMapping("/metadata/diff/{datasourceCode}")
    public Map<String, Object> previewSchemaDiff(@PathVariable String datasourceCode) {
        return ok(metadataService.previewSchemaDiff(datasourceCode));
    }

    @GetMapping("/metadata/changes")
    public Map<String, Object> listMetadataChanges(@RequestParam(required = false) String datasourceCode,
                                                   @RequestParam(required = false) Long tableId,
                                                   @RequestParam(required = false) String changeType,
                                                   @RequestParam(defaultValue = "100") int limit) {
        return ok(Map.of("items", metadataService.listMetadataChanges(datasourceCode, tableId, changeType, limit)));
    }

    @GetMapping("/metadata/tables")
    public Map<String, Object> listTables(@RequestParam(required = false) String datasourceCode,
                                          @RequestParam(required = false) String layer) {
        return ok(Map.of("items", metadataService.listTables(datasourceCode, layer)));
    }

    @GetMapping("/metadata/tables/{tableId}/columns")
    public Map<String, Object> listColumns(@PathVariable Long tableId) {
        return ok(Map.of("items", metadataService.listColumns(tableId)));
    }

    @GetMapping("/metadata/columns/search")
    public Map<String, Object> searchColumns(@RequestParam(defaultValue = "") String keyword) {
        return ok(Map.of("items", metadataService.searchColumns(keyword)));
    }

    @PostMapping("/metadata/tables")
    public Map<String, Object> createTable(@RequestBody Map<String, Object> body) {
        return ok(metadataService.createTableAsset(body));
    }

    @PutMapping("/metadata/tables/{tableId}")
    public Map<String, Object> updateTable(@PathVariable Long tableId, @RequestBody Map<String, Object> body) {
        return ok(metadataService.updateTableAsset(tableId, body));
    }

    @PatchMapping("/metadata/columns/{columnId}")
    public Map<String, Object> updateColumn(@PathVariable Long columnId, @RequestBody Map<String, Object> body) {
        return ok(metadataService.updateColumnMeta(columnId, body));
    }

    @PostMapping("/storage/parquet/export")
    public Map<String, Object> exportParquet(@RequestBody Map<String, String> body) {
        return ok(parquetStorageService.exportTableToParquet(
                body.getOrDefault("sourceTable", "dws.dws_trade_order_1d"),
                body.getOrDefault("outputPath", "./data/parquet/dws_trade_order_1d.parquet")));
    }

    @PostMapping("/storage/parquet/query")
    public Map<String, Object> queryParquet(@RequestBody Map<String, Object> body) {
        String path = String.valueOf(body.getOrDefault("parquetPath", "./data/parquet/*.parquet"));
        int limit = body.get("limit") instanceof Number n ? n.intValue() : 500;
        List<Map<String, Object>> rows = parquetStorageService.queryParquetStateless(path, limit);
        return ok(Map.of("rowCount", rows.size(), "rows", rows));
    }

    private Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", "OK");
        resp.put("message", "success");
        resp.put("data", data);
        return resp;
    }
}
