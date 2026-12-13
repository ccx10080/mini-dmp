package com.minidmp.governance.lineage;

import java.util.List;

/**
 * 可插拔血缘采集器 SPI（开闭原则）：
 * 新增资产类型或外部系统血缘来源时，只需实现此接口并注册为 Spring Bean，
 * 无需修改核心编排器或控制器即可自动参与端到端血缘同步。
 */
public interface LineageExtractor {

    /**
     * 采集器唯一编码（如 semantic_model / metric / data_api / report / dashboard）。
     */
    String extractorCode();

    /**
     * 采集器展示名称。
     */
    String displayName();

    /**
     * 采集器涵盖的资产链路说明。
     */
    default String description() {
        return "";
    }

    /**
     * 执行顺序，数值越小越先执行。
     */
    default int order() {
        return 100;
    }

    /**
     * 提取当前来源的全部血缘边。
     */
    List<LineageEdgeRecord> extract();
}
