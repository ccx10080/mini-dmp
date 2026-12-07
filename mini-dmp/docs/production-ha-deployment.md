# mini-dmp 生产高可用与分布式演进部署指南（M5）

## 1. 元数据库外置切换（H2 → PostgreSQL / MySQL）

1. 在目标 PostgreSQL / MySQL 中创建空库 `mini_dmp`，先执行 `src/main/resources/db/schema-h2.sql`（已全部采用跨库标准 SQL）以及 Quartz 官方对应数据库的建表脚本（`tables_postgres.sql` 或 `tables_mysql_innodb.sql`）。
2. 通过环境变量指定外部库并启用生产 Profile 启动单 JAR：

```bash
export MINI_DMP_META_URL="jdbc:postgresql://10.0.1.10:5432/mini_dmp"
export MINI_DMP_META_USER="postgres"
export MINI_DMP_META_PASSWORD="your-strong-password"
export MINI_DMP_CRYPTO_SECRET="your-prod-32char-aes-secret-key"
export MINI_DMP_CLUSTER_MEMBERS="10.0.1.11,10.0.1.12"

java -Xms1g -Xmx4g -jar mini-dmp.jar --spring.profiles.active=prod-pg
```

（若使用 MySQL，将 `--spring.profiles.active=prod-pg` 改为 `prod-mysql` 即可。）

## 2. 分布式任务调度与缓存集群

- **Quartz 分布式集群**：`application-prod-pg.yml` 与 `application-prod-mysql.yml` 已默认开启 `org.quartz.jobStore.isClustered: true`，多节点启动后自动基于共享数据库实现**抢锁防重、负载均衡与宕机故障转移（Fail-over）**。
- **Hazelcast TCP 集群**：通过 `MINI_DMP_CLUSTER_MEMBERS` 指定集群内各节点 IP，多实例自动组成 `mini-dmp-prod-cluster`，实时共享 `metric-query-cache` 查询缓存。

## 3. 多节点 DuckDB 存算分离（Parquet 底座）

多节点部署时，由于单个 `.duckdb` 文件不支持多进程并发写，`prod-pg` Profile 已默认将 DuckDB 设为无状态内存模式（`:memory:`）：
- **写入侧**：由 Quartz 集群调度单节点执行 `POST /api/v1/storage/parquet/export`，将 DWD/DWS 分层表以 ZSTD 压缩导出为共享存储（NAS / MinIO / S3）上的 Parquet 文件。
- **查询侧**：所有节点的内存 DuckDB 通过 `POST /api/v1/storage/parquet/query` 或语义层直接并发读取共享 Parquet，热点结果写入 Hazelcast 集群缓存。

## 4. 外部高性能 OLAP 扩展（StarRocks / Doris / ClickHouse）

`OlapDialectQueryEngine` 已原生支持 `starrocks`、`doris`、`clickhouse` 引擎路由：
- **StarRocks / Apache Doris**：直接复用已内置的 `mysql-connector-j` 驱动，在数据源管理页面选择 `starrocks` 或 `doris` 并填写 FE 的 9030 JDBC 地址即可接入。
- **ClickHouse**：在 `pom.xml` 中补充 `com.clickhouse:clickhouse-jdbc` 依赖后即可直接纳管。

## 5. 实时 CDC（内嵌 Debezium Engine）扩展模板

如需秒级同步业务库 Binlog 而又不想部署 Kafka，可在 `pom.xml` 引入 `io.debezium:debezium-embedded` 与 `debezium-connector-mysql`（或 `postgres`），在 Java 进程内监听变更事件并直接写入 Hazelcast Jet 流水线或外部 OLAP：

```java
Configuration config = Configuration.create()
    .with("name", "mini-dmp-cdc-mysql")
    .with("connector.class", "io.debezium.connector.mysql.MySqlConnector")
    .with("database.hostname", "127.0.0.1")
    .with("database.port", "3306")
    .with("database.user", "debezium")
    .with("database.password", "dbz")
    .with("topic.prefix", "dmp_cdc")
    .build();
```
