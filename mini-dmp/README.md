# mini-dmp

轻量级单 JAR 数据中台（Data Middle Platform），与 `mini-bi` 配套设计。默认内置 **H2 元数据库 + Quartz 调度 + Hazelcast 缓存/Jet 引擎 + DuckDB OLAP 数仓**，无需预先部署任何外部数据库或中间件，一条命令即可启动；后续可通过配置无缝扩展至外部 PostgreSQL/MySQL 与多节点集群。

## 快速启动（JDK 17+ / Maven 3.9+）

```bash
cd mini-dmp
chmod +x scripts/start.sh
./scripts/start.sh
```

启动后自动在 `./data/` 目录下初始化：
- `data/dmp_meta.mv.db`：15 张元数据库表与示例指标种子数据（H2 控制台：`http://localhost:8090/h2-console`）
- `data/dmp_dw.duckdb`：ODS / DIM / DWD / DWS 示例数仓表与测试数据

## 核心接口示例（对接 mini-bi）

```bash
# 1. 查询可用语义模型
curl http://localhost:8090/api/v1/catalog/datasets

# 2. 查询已发布指标及业务口径
curl "http://localhost:8090/api/v1/catalog/metrics?modelCode=sm_trade_order"

# 3. 语义指标查询（自动编译 SQL、写入 Hazelcast 缓存与审计日志）
curl -X POST http://localhost:8090/api/v1/metrics/query \
  -H "Content-Type: application/json" \
  -d '{
    "modelCode": "sm_trade_order",
    "metrics": ["pay_amount", "paid_order_cnt", "aov"],
    "dimensions": ["pay_date", "region_name"],
    "startDate": "2026-11-01",
    "endDate": "2026-11-30"
  }'

# 4. SQL 血缘解析
curl -X POST http://localhost:8090/api/v1/governance/lineage/parse \
  -H "Content-Type: application/json" \
  -d '{"sql": "SELECT * FROM dwd.dwd_trade_order_detail t LEFT JOIN dim.dim_store s ON t.store_id = s.store_id"}'
```

## 后续扩展外部数据库与分布式调度

1. **切换外部元数据库**：在 `pom.xml` 中取消 `postgresql` 或 `mysql-connector-j` 注释，并将 `application.yml` 中的 `spring.datasource.url` 指向外部库即可。
2. **开启分布式任务调度**：切到共享外部元数据库后，将 `spring.quartz.properties.org.quartz.jobStore.isClustered` 设为 `true`，多节点自动抢锁与故障转移。
3. **接入外部 OLAP / 业务库**：实现 `QueryEngineAdapter` 或通过 `DuckDbQueryEngine.syncFromPostgresViaAttach` / Hazelcast Jet JDBC Connector 接入多源数据。
