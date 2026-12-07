# mini-bi 对接 mini-dmp 联调指南

## 1. 引入 SDK

将 [mini-dmp-client.ts](../sdk/mini-dmp-client.ts) 复制到 `mini-bi-web/src/api/` 目录中（`mini-dmp` 后端已通过 `CorsConfig` 放开跨域及权限 Header）：

```ts
import { MiniDmpClient } from './mini-dmp-client';

export const dmpClient = new MiniDmpClient('http://localhost:8090', 'mini-bi-web');
```

## 2. 左侧模型树与悬浮业务口径

调用 `dmpClient.fetchModelTree()` 一次即可拉取所有已发布语义模型及其内嵌的 `dimensions`、`metrics`（包含 `biz_caliber` 口径说明、`biz_owner` 负责人、`unit`、`format_pattern` 与 `last_sync_at` 最新更新时间），可直接绑定到 `mini-bi` 左侧字段树的 `<a-tooltip>` 中。

## 3. 图表取数与血缘溯源

- 图表取数调用 `dmpClient.queryMetrics(payload, userContext)`，自动命中 DWS 物化预聚合与 Hazelcast 缓存，并按角色注入 RLS/CLS。
- 指标右键“查看血缘”调用 `dmpClient.fetchMetricLineage(metricCode)`，获取上游表图谱及最近 DQC 质量状态。

## 4. 查询性能与缓存监控

访问 `GET /api/v1/audit/stats` 或直接打开 `mini-dmp-web` 概览页即可查看累计查询次数、Hazelcast 缓存命中率、DWS 预聚合命中率与 P95 响应耗时。
