package com.minidmp.report.core;

import com.minidmp.common.DmpExecutorPools;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.DatasetDef;
import com.minidmp.report.dsl.ReportModels.ReportSpec;
import com.minidmp.report.spi.DatasetProvider;
import com.minidmp.report.spi.DatasetProvider.DatasetResult;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Stage 2：多数据集 SPI 路由与并行拉取执行器。
 */
@Component
public class DatasetExecutor {

    private final Map<String, DatasetProvider> providers = new LinkedHashMap<>();

    public DatasetExecutor(List<DatasetProvider> providerBeans) {
        if (providerBeans != null) {
            for (DatasetProvider p : providerBeans) {
                if (p != null && p.type() != null) {
                    providers.put(p.type().trim().toUpperCase(), p);
                }
            }
        }
    }

    public List<String> listProviderTypes() {
        return List.copyOf(providers.keySet());
    }

    public Map<String, DatasetResult> executeAll(ReportSpec spec, ReportExecContext ctx) {
        Map<String, DatasetResult> results = new LinkedHashMap<>();
        List<DatasetDef> datasets = spec.getDatasets();
        if (datasets == null || datasets.isEmpty()) {
            return results;
        }

        if (datasets.size() == 1) {
            DatasetDef ds = datasets.get(0);
            results.put(ds.getId(), fetchOne(ds, ctx));
            return results;
        }

        Map<String, CompletableFuture<DatasetResult>> futures = new LinkedHashMap<>();
        for (DatasetDef ds : datasets) {
            futures.put(ds.getId(), CompletableFuture.supplyAsync(
                    () -> fetchOne(ds, ctx),
                    DmpExecutorPools.workflowDagPool()
            ));
        }

        for (Map.Entry<String, CompletableFuture<DatasetResult>> entry : futures.entrySet()) {
            try {
                results.put(entry.getKey(), entry.getValue().get(35, TimeUnit.SECONDS));
            } catch (Exception e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                throw new IllegalStateException("数据集 [" + entry.getKey() + "] 执行失败: " + cause.getMessage(), cause);
            }
        }
        return results;
    }

    private DatasetResult fetchOne(DatasetDef def, ReportExecContext ctx) {
        String type = (def.getProvider() == null || def.getProvider().isBlank())
                ? "SQL" : def.getProvider().trim().toUpperCase();
        DatasetProvider provider = providers.get(type);
        if (provider == null) {
            throw new IllegalArgumentException("未注册的数据集提供者类型: " + type);
        }
        return provider.fetch(def, ctx);
    }
}
