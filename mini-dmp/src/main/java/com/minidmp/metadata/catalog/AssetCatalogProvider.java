package com.minidmp.metadata.catalog;

import java.util.List;
import java.util.Map;

/**
 * 全域统一资产目录采集 SPI（开闭原则扩展点）。
 * 新增资产类型时只需实现此接口并注册为 Spring Bean，无需修改编排器或控制器。
 */
public interface AssetCatalogProvider {

    /**
     * 资产类型编码（如 TABLE / METRIC / MODEL / API / DASHBOARD / REPORT）。
     */
    String assetType();

    /**
     * 采集顺序（值越小越靠前）。
     */
    default int order() {
        return 100;
    }

    /**
     * 采集该类型的全部标准化资产条目。
     */
    List<Map<String, Object>> collectAssets();
}
