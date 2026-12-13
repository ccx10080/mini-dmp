# mini-dmp 开发路线图（ROADMAP）

> **项目定位**：轻量级单 JAR 数据中台（Spring Boot 3.3 + H2 + Quartz + Hazelcast + DuckDB），与 `mini-bi` 配套演进。  
> **跟踪方式**：每完成一项任务请勾选 `[x]`，并同步更新对应的接口文档或测试脚本。

---

## M0：项目骨架与基础环境（已完成）

- [x] 确定纯 Java 单 JAR 极简自研架构（`数据中台架构设计文档.md`）
- [x] 初始化 Maven 工程骨架、阿里云镜像配置（`settings-aliyun.xml`）与启动脚本（`scripts/start.sh`）
- [x] 完成 15 张元数据库表 H2/PG 通用 DDL（`schema-h2.sql`）与种子数据（`data-init.sql`）
- [x] 完成本地 DuckDB 示例数仓初始化脚本（`scripts/init-sample-dw.sql`）
- [x] 完成基础语义查询接口、JSQLParser 表级血缘、DQC 校验、Quartz 调度与 Hazelcast 缓存雏形

---

## M1：核心底座跑通与多源数据接入（第 1–2 周）

**核心目标**：验证单 JAR 启动闭环，打通多数据源纳管、离线同步与元数据自动扫描。

- [x] **启动与冒烟验证**：本地执行 `./scripts/start.sh` 成功启动，`GET /api/v1/catalog/datasets` 与 `POST /api/v1/metrics/query` 返回正常数据
- [x] **数据源管理 CRUD**：实现 `dmp_datasource` 的增删改查、连通性测试（Test Connection）与密码加密存储
- [x] **多引擎适配器路由**：扩展 `QueryEngineAdapter` 工厂，支持内置 DuckDB 以及外部 MySQL / PostgreSQL JDBC 引擎动态路由
- [x] **离线数据采集同步**：实现 DuckDB `ATTACH` 直拉（PG/MySQL/Parquet）与通用 JDBC 批量同步任务，支持全量/按更新时间增量同步
- [x] **元数据自动采集**：实现定时扫描数据源 `information_schema`，自动同步库/表/字段结构至 `dmp_table_asset` 与 `dmp_column_asset`

**验收标准**：在本地通过接口注册一个外部业务库，一键完成 ODS/DWD 数据同步，并在资产目录接口中查到自动采集的表与字段清单。

---

## M2：数据治理闭环（血缘、DQC 与安全权限）（第 3–4 周）

**核心目标**：建立自动化的数据质量护栏、字段级影响分析与细粒度权限控制。

- [x] **字段级血缘解析**：升级 `LineageParserService`，解析 `INSERT/CREATE TABLE AS/SELECT` 的字段级映射关系并持久化至 `dmp_lineage_edge`
- [x] **上下游影响分析接口**：提供 `GET /api/v1/catalog/metrics/{metricCode}/lineage` 与表变更影响范围查询接口
- [x] **DQC 规则引擎完善**：补齐非空、唯一、非负、最小行数等内置规则模板 CRUD，并接入异常 Webhook 告警
- [x] **任务阻断联动**：确保 Quartz/Jet 分层任务在 DWD 强规则（`BLOCK`）失败时立即终止下游 DWS 刷新与缓存清理
- [x] **安全与权限管控（CLS / RLS）**：在 `SemanticSqlCompiler` 中接入 L1–L4 字段敏感分级脱敏函数（掩码/哈希）及基于用户上下文的动态 RLS 谓词替换

**验收标准**：故意注入一条非法数据能准确触发 `BLOCK` 阻断；不同角色调用同一指标接口自动返回隔离后的行数据与脱敏列。

---

## M3：指标管理与语义层增强（第 5–6 周）

**核心目标**：彻底消除硬编码，实现完整的 OneData 指标体系与自动化预聚合加速。

- [x] **YAML 语义模型热加载**：启动与变更时自动扫描 `semantic/models/*.yaml` 与 `semantic/metrics/*.yaml` 同步至元数据库
- [x] **指标生命周期与版本管理**：提供指标草稿/发布/下线状态流转及 `dmp_metric_version` 历史快照对比与回滚
- [x] **动态 Join 路径解析**：改造 `SemanticSqlCompiler`，依据 `dmp_semantic_model.joins_cfg` 动态生成关联 SQL（移除硬编码的 `dim_store`）
- [x] **高级分析计算**：支持时间粒度自动聚合（日/周/月/季/年）、同比（YoY）/环比（MoM）及修饰词自动组合
- [x] **物化预聚合路由（Query Rewrite）**：查询前自动匹配 `pre_aggs_cfg`，维度与指标均被 DWS 宽表覆盖时透明改写查询目标表

**验收标准**：新增一个业务域只需编写 YAML 即可被查询；高频指标查询自动命中 DWS 宽表并在审计日志中记录 `hit_pre_agg`。

---

## M4：管理控制台前端与 `mini-bi` 深度联调（第 7–8 周）

**核心目标**：补齐可视化配置界面，完成与 `mini-bi` 的端到端业务闭环。

- [x] **搭建 `mini-dmp-web` 前端**：沿用 `mini-bi` 技术栈（Vue 3 + Arco Design + 现代极简/经典商务双主题 + 明暗模式）
- [x] **核心管理页面**：实现总览与指标试算台、数据源管理与 SQL 调试、资产目录与离线同步、指标中心（含热加载与版本回滚）、血缘影响分析、DQC 与 RLS/CLS 权限策略管理
- [x] **`mini-bi` 语义接口对接（中台侧就绪）**：后端已开放 CORS、升级 `/api/v1/catalog/datasets` 一次返回模型树+维度+指标口径，并提供即插即用 [mini-dmp-client.ts](sdk/mini-dmp-client.ts) 与联调文档（待在 `mini-bi` 仓库合入）
- [x] **口径透出与血缘跳转（协议与 SDK 就绪）**：指标元数据内置 `biz_caliber`、`biz_owner`、`last_sync_at` 及 `/api/v1/catalog/metrics/{code}/lineage` 溯源接口
- [x] **性能压测与缓存调优**：上线 `/api/v1/audit/stats`（实时统计 Hazelcast 命中率、DWS 预聚合命中率与 P95 耗时）并集成至 `mini-dmp-web` 概览监控条

**验收标准**：业务人员在 `mini-bi` 中无需编写 SQL 即可直接拖拽 `mini-dmp` 发布的统一指标生成看板，并可一键溯源数据血缘。

---

## M5：生产高可用与分布式演进（按需扩展）

**核心目标**：支撑多节点集群部署、亿级数据分析与秒级实时同步。

- [x] **元数据库外置切换**：提供 [application-prod-pg.yml](src/main/resources/application-prod-pg.yml) 与 [application-prod-mysql.yml](src/main/resources/application-prod-mysql.yml) 生产 Profile，零代码改动即可切换外部 PostgreSQL / MySQL
- [x] **分布式任务调度**：生产 Profile 默认开启 Quartz `isClustered=true` 与 Hazelcast TCP 集群发现（`MINI_DMP_CLUSTER_MEMBERS`）
- [x] **多节点 DuckDB 存算分离**：落地 [ParquetStorageService.java](src/main/java/com/minidmp/engine/ParquetStorageService.java) 与 `/api/v1/storage/parquet/*` 接口，支持 ZSTD Parquet 导出及无状态内存 DuckDB 并发直读
- [x] **外部高性能 OLAP 扩展**：实现 [OlapDialectQueryEngine.java](src/main/java/com/minidmp/engine/OlapDialectQueryEngine.java)，支持 StarRocks / Apache Doris / ClickHouse 路由适配
- [x] **实时 CDC 与高速传输**：开放 `/api/v1/metrics/query/stream`（NDJSON / CSV 流式导出），并在 [production-ha-deployment.md](docs/production-ha-deployment.md) 中提供内嵌 Debezium Engine 实时 CDC 接入指南

---

## M6：多维分析生产级升级（P0 / P1 / P2，预估 24–30 人天）

**核心目标**：对标主流商业/开源 BI（Tableau / Power BI / FineBI / Quick BI / Superset），补齐多维分析在查询语义深度、非可加指标真汇总、交互式 OLAP 钻取、ECharts 可视化引擎及团队协作治理上的关键差距。

### 阶段与工期拆解

| 子阶段 | 里程碑目标 | 核心改造范围 | 预估工期 |
| :--- | :--- | :--- | :--- |
| **M6.1（P0）** | 查询语义与数据准确性底座 | `MetricQueryRequest`、`SemanticSqlCompiler`、复合筛选/动态时间/真汇总/窗口下推 | **9–11 人天** |
| **M6.2（P1）** | 交互式 OLAP 与可视化引擎升级 | 拆解 `AdhocAnalysisView.vue`、引入 ECharts、冻结透视表、层级下钻与明细穿透 | **9–11 人天** |
| **M6.3（P2）** | 衍生计算、服务端协作与查询治理 | 临时计算字段、H2 持久化应用与短链、DuckDB 查询中止、AI 探索入口 | **6–8 人天** |

### M6.1（P0）：查询语义与数据准确性底座（9–11 人天，已完成）

- [x] **复合筛选器与级联候选值（2.5 人天）**：`MetricQueryRequest` 新增递归 `filterTree`（向后兼容旧 `filters`），支持 `EQ / NE / IN / NOT_IN / LIKE / NOT_LIKE / BETWEEN / IS_NULL / IS_NOT_NULL` 及 `AND/OR` 嵌套；`BiDataServiceController` 新增 `POST /api/v1/catalog/dimensions/values` 实现多维级联过滤与高基数远程模糊搜索
- [x] **动态相对时间与同比/环比修复（2 人天）**：新增 `dateRangePreset`（`LAST_7D / LAST_30D / WTD / MTD / QTD / YTD / LAST_MONTH`）由服务端动态解析并移除前端硬编码基准日；修复 `SemanticSqlCompiler.compileCompareSql` 带时间维度时的关联错位（`prev_period` 时间列反向偏移对齐），并补充 `WOW` / `DOD`
- [x] **`GROUPING SETS` 真汇总（2.5 人天）**：`MetricQueryRequest` 新增 `pivotTotalMode`（`NONE / ROW / COL / BOTH`）与行列维配置；`SemanticSqlCompiler` 编译 DuckDB 原生 `GROUP BY GROUPING SETS` 并返回 `_grouping_id`，解决 UV（`COUNT DISTINCT`）、客单价、转化率等非可加指标前端硬 `SUM` 失真问题
- [x] **SQL 窗口函数下推与多列排序（2–3 人天）**：单列 `orderBy` 升级为 `sorts: List<SortSpec>`；新增 `tableCalcs`（`RANK / DENSE_RANK / RUNNING_SUM / PCT_OF_TOTAL`，支持 `partitionBy`）在 SQL 外层子查询执行窗口函数后再施加 `LIMIT`，消除截断计算误差
- [x] **缓存键与预聚合边界治理**：Hazelcast 查询缓存键改为标准化 `compiledSql + userRole + userRegion` 的 SHA-256 摘要；遇到 `COUNT DISTINCT`、复杂 `OR` 或非可加衍生计算时显式回退动态 Join 并在 `meta.hitPreAgg` 标注原因

**验收标准**：带时间维度的同比/环比结果准确；含 UV 与比率指标的透视表小计/总计与直接 SQL 聚合结果一致；复合筛选与级联搜索均通过自动化单测与接口验证。

### M6.2（P1）：交互式 OLAP 与可视化引擎升级（9–11 人天，已完成）

- [x] **前端组件模块化拆解（1 人天）**：将 `AdhocAnalysisView.vue` 按职责拆分为 `OlapShelfBar.vue`、`OlapPivotTable.vue`、`OlapChartPanel.vue`、`SqlAdhocPanel.vue` 与 `olapTypes.ts`
- [x] **接入 ECharts 替换手写 SVG 图表（3.5 人天）**：`mini-dmp-web` 按需引入 `echarts`（6.1.0），覆盖分组/堆叠柱状、水平条形、多系列折线、堆叠面积、环形、双轴组合、散点、漏斗、热力图共 10 类图表，补齐坐标轴刻度、交互式 Tooltip、DataZoom 缩放、均值参考线/预警线、图例联动、点击下钻与 2x 高清 PNG 导出
- [x] **透视表冻结、条件格式与层级钻取（3.5 人天）**：实现多级表头与行维列 `position: sticky` 双向冻结、`hierarchy_cfg` 预设层级下钻 + 自由下钻、独立数值格式与色阶/数据条/红绿灯条件格式；新增 `POST /api/v1/metrics/drillthrough` 单元格明细穿透（严格套用 RLS/CLS 权限隔离与明细抽屉导出）
- [x] **多级表头 Excel 导出与 Undo/Redo（1.5–2 人天）**：引入 `xlsx`（0.18.5）原样导出带合并单元格的多级表头交叉透视表；维护 30 步分析状态快照栈支持 `Cmd/Ctrl + Z` 撤销与 `Cmd/Ctrl + Shift + Z` 重做

**验收标准**：10 种以上主流图表可一键切换且支持点击下钻；多级交叉透视表滚动时行列头稳定冻结，导出的 `.xlsx` 保留完整合并表头结构。

### M6.3（P2）：衍生计算、服务端协作与查询治理（6–8 人天，已完成）

- [x] **画布临时计算字段与动态聚合切换（2.5 人天）**：`MetricQueryRequest` 新增 `adHocMetrics`，在 `SemanticSqlCompiler` 实现逐 Token 表达式白名单校验（仅允许当前模型已发布指标 + 安全算术与聚合函数 `SUM / AVG / COUNT / COUNT_DISTINCT / MAX / MIN`），前端支持在画布指标架临时创建派生指标或动态聚合字段并直接参与透视表与图表
- [x] **数据应用与 SQL 历史服务端持久化（2 人天）**：在 `schema-h2.sql` 新增 `dmp_data_app` 与 `dmp_sql_history` 表，新增 `DataAppController` 提供 `/api/v1/apps` CRUD、8 位短链分享（`/api/v1/apps/share` & `/api/v1/apps/short/{code}`）与 `/api/v1/sql-history` 持久化接口，前端 `dataAppsStore.ts`、`DataAppsView.vue`、`AdhocAnalysisView.vue` 与 `SqlAdhocPanel.vue` 均已完成迁移并保留离线降级
- [x] **慢查询中止（Query Cancellation）（2–3 人天）**：`DuckDbQueryEngine` 按 `traceId` 注册运行中 `Statement` 并开放 `POST /api/v1/metrics/query/{traceId}/cancel` 调用 `stmt.cancel()`，前端多维查询联动 `AbortController` 与顶部「中止查询」按钮即时取消并释放执行资源

**验收标准**：分析卡片与查询历史支持跨设备持久化与短链共享；长时间查询可从前端即时中止并释放 DuckDB 执行资源。
