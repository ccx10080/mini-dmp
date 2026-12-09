package com.minidmp.streaming;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.jet.Job;
import com.hazelcast.jet.config.JobConfig;
import com.hazelcast.jet.core.JobStatus;
import com.hazelcast.jet.kafka.KafkaSources;
import com.hazelcast.jet.pipeline.BatchSource;
import com.hazelcast.jet.pipeline.Pipeline;
import com.hazelcast.jet.pipeline.Sink;
import com.hazelcast.jet.pipeline.SinkBuilder;
import com.hazelcast.jet.pipeline.SourceBuilder;
import com.hazelcast.map.IMap;
import com.minidmp.config.DuckDbConfig;
import com.minidmp.datasource.DatasourceService;
import com.minidmp.datasource.model.DatasourceConfig;
import com.minidmp.engine.DuckDbQueryEngine;
import com.minidmp.scheduler.AlertNotificationService;
import jakarta.annotation.PostConstruct;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.Serializable;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 基于 Hazelcast Jet 的 Kafka 实时流式入仓引擎：
 * - 真实模式：通过 Hazelcast Jet KafkaSources.kafka(...) 提交分布式流处理 DAG，微批写入 DuckDB ODS 表。
 * - 演练模式：通过 Hazelcast Jet BatchSource 模拟实时事件流（支持注入脏消息），端到端走同一套 Jet Sink。
 * - 字段提取：支持 JSON Path（含嵌套路径与数组下标）拆列映射与强类型转换，自动演进 DuckDB 目标表列。
 * - 死信队列（DLQ）：JSON 格式错误、必填字段缺失或类型转换失败自动隔离至 dmp_kafka_dlq_record，支持审计与修复重放。
 */
@Service
public class KafkaJetStreamService {

    private static final Logger log = LoggerFactory.getLogger(KafkaJetStreamService.class);
    private static final String STREAM_METRICS_MAP = "dmp-kafka-jet-metrics";
    private static final String STREAM_DLQ_MAP = "dmp-kafka-jet-dlq-metrics";
    private static final Pattern SAFE_IDENT = Pattern.compile("^[a-zA-Z0-9_\\.]+$");
    private static final Pattern SAFE_COL = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_]*$");
    private static final Pattern ARRAY_SEGMENT = Pattern.compile("^([^\\[]+)\\[(\\d+)\\]$");
    private static final Set<String> ALLOWED_TYPES = Set.of("VARCHAR", "BIGINT", "DOUBLE", "BOOLEAN", "DATE", "TIMESTAMP");
    private static final ObjectMapper SHARED_MAPPER = new ObjectMapper();

    // 静态桥接供 Hazelcast Jet 序列化 Sink 安全获取当前节点复用的 DuckDB、元数据库与告警服务
    private static volatile DuckDbConfig duckDbBridge;
    private static volatile JdbcTemplate metaJdbcBridge;
    private static volatile AlertNotificationService alertBridge;
    private static final ConcurrentHashMap<String, Long> LAST_ALERT_MS = new ConcurrentHashMap<>();

    private final JdbcTemplate metaJdbc;
    private final HazelcastInstance hazelcastInstance;
    private final DuckDbConfig duckDbConfig;
    private final DuckDbQueryEngine duckDbQueryEngine;
    private final DatasourceService datasourceService;
    private final AlertNotificationService alertNotificationService;

    public KafkaJetStreamService(JdbcTemplate metaJdbc,
                                 HazelcastInstance hazelcastInstance,
                                 DuckDbConfig duckDbConfig,
                                 DuckDbQueryEngine duckDbQueryEngine,
                                 DatasourceService datasourceService) {
        this(metaJdbc, hazelcastInstance, duckDbConfig, duckDbQueryEngine, datasourceService, null);
    }

    @Autowired
    public KafkaJetStreamService(JdbcTemplate metaJdbc,
                                 HazelcastInstance hazelcastInstance,
                                 DuckDbConfig duckDbConfig,
                                 DuckDbQueryEngine duckDbQueryEngine,
                                 DatasourceService datasourceService,
                                 AlertNotificationService alertNotificationService) {
        this.metaJdbc = metaJdbc;
        this.hazelcastInstance = hazelcastInstance;
        this.duckDbConfig = duckDbConfig;
        this.duckDbQueryEngine = duckDbQueryEngine;
        this.datasourceService = datasourceService;
        this.alertNotificationService = alertNotificationService;
        duckDbBridge = duckDbConfig;
        metaJdbcBridge = metaJdbc;
        alertBridge = alertNotificationService;
    }

    public static void resetAlertThrottle() {
        LAST_ALERT_MS.clear();
    }

    @PostConstruct
    public void initSchemaAndSeed() {
        metaJdbc.execute("""
            CREATE TABLE IF NOT EXISTS dmp_kafka_stream_job (
                job_code          VARCHAR(64) PRIMARY KEY,
                job_name          VARCHAR(128) NOT NULL,
                kafka_ds_code     VARCHAR(64) NOT NULL,
                topic             VARCHAR(128) NOT NULL,
                consumer_group    VARCHAR(128) NOT NULL,
                target_table      VARCHAR(128) NOT NULL,
                auto_offset_reset VARCHAR(16) NOT NULL DEFAULT 'latest',
                batch_size        INT NOT NULL DEFAULT 100,
                field_mappings    TEXT DEFAULT '[]',
                keep_raw_payload  BOOLEAN NOT NULL DEFAULT TRUE,
                dlq_enabled       BOOLEAN NOT NULL DEFAULT TRUE,
                write_mode        VARCHAR(16) NOT NULL DEFAULT 'APPEND',
                primary_key_col   VARCHAR(64),
                status            VARCHAR(32) NOT NULL DEFAULT 'STOPPED',
                jet_job_id        BIGINT,
                ingested_rows     BIGINT NOT NULL DEFAULT 0,
                dlq_rows          BIGINT NOT NULL DEFAULT 0,
                last_message      VARCHAR(512),
                updated_at        TIMESTAMP DEFAULT CURRENT_TIMESTAMP
            )
            """);

        // 兼容老 H2 数据库文件，自动补齐新增列与死信队列表（无需删库）
        try {
            metaJdbc.execute("ALTER TABLE dmp_kafka_stream_job ADD COLUMN IF NOT EXISTS field_mappings TEXT DEFAULT '[]'");
            metaJdbc.execute("ALTER TABLE dmp_kafka_stream_job ADD COLUMN IF NOT EXISTS keep_raw_payload BOOLEAN NOT NULL DEFAULT TRUE");
            metaJdbc.execute("ALTER TABLE dmp_kafka_stream_job ADD COLUMN IF NOT EXISTS dlq_enabled BOOLEAN NOT NULL DEFAULT TRUE");
            metaJdbc.execute("ALTER TABLE dmp_kafka_stream_job ADD COLUMN IF NOT EXISTS write_mode VARCHAR(16) NOT NULL DEFAULT 'APPEND'");
            metaJdbc.execute("ALTER TABLE dmp_kafka_stream_job ADD COLUMN IF NOT EXISTS primary_key_col VARCHAR(64)");
            metaJdbc.execute("ALTER TABLE dmp_kafka_stream_job ADD COLUMN IF NOT EXISTS dlq_rows BIGINT NOT NULL DEFAULT 0");
        } catch (Exception e) {
            log.debug("Kafka stream column migration check: {}", e.getMessage());
        }

        metaJdbc.execute("""
            CREATE TABLE IF NOT EXISTS dmp_kafka_dlq_record (
                id              BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                job_code        VARCHAR(64) NOT NULL,
                kafka_topic     VARCHAR(128),
                kafka_partition INT NOT NULL DEFAULT 0,
                kafka_offset    BIGINT NOT NULL DEFAULT 0,
                kafka_key       VARCHAR(256),
                raw_payload     TEXT,
                error_reason    VARCHAR(512),
                status          VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                replayed_at     TIMESTAMP,
                created_at      TIMESTAMP DEFAULT CURRENT_TIMESTAMP
            )
            """);

        String defaultMappingsJson = serializeRules(defaultTradeFieldRules());
        Integer cnt = metaJdbc.queryForObject("SELECT COUNT(*) FROM dmp_kafka_stream_job", Integer.class);
        if (cnt == null || cnt == 0) {
            metaJdbc.update("""
                INSERT INTO dmp_kafka_stream_job
                (job_code, job_name, kafka_ds_code, topic, consumer_group, target_table, auto_offset_reset, batch_size,
                 field_mappings, keep_raw_payload, dlq_enabled, status, ingested_rows, dlq_rows, last_message)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, TRUE, TRUE, ?, ?, ?, ?)
                """,
                    "kafka_trade_events_to_ods",
                    "交易实时埋点流入仓 (Hazelcast Jet)",
                    "ds_kafka_demo",
                    "ods_trade_events",
                    "mini-dmp-jet-trade-cg",
                    "ods.ods_kafka_trade_events",
                    "latest",
                    50,
                    defaultMappingsJson,
                    "STOPPED",
                    0L,
                    0L,
                    "就绪：已预置 JSON Path 拆列规则与 DLQ 死信隔离，可直接点击「模拟演练」体验"
            );
        } else {
            // 兼容老演示任务：若未配置拆列映射，补齐默认交易拆列规则
            metaJdbc.update("""
                UPDATE dmp_kafka_stream_job
                SET field_mappings = ?
                WHERE job_code = 'kafka_trade_events_to_ods'
                  AND (field_mappings IS NULL OR TRIM(field_mappings) = '' OR TRIM(field_mappings) = '[]')
                """, defaultMappingsJson);
        }
    }

    public List<Map<String, Object>> listJobs() {
        List<Map<String, Object>> rows = metaJdbc.queryForList(
                "SELECT * FROM dmp_kafka_stream_job ORDER BY updated_at DESC, job_code ASC");
        IMap<String, Long> metricsMap = hazelcastInstance.getMap(STREAM_METRICS_MAP);
        IMap<String, Long> dlqMap = hazelcastInstance.getMap(STREAM_DLQ_MAP);

        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> item = new LinkedHashMap<>(r);
            String jobCode = String.valueOf(r.get("job_code"));
            Object jetIdObj = r.get("jet_job_id");
            String status = String.valueOf(r.get("status"));

            if (jetIdObj instanceof Number n) {
                Job jetJob = hazelcastInstance.getJet().getJob(n.longValue());
                if (jetJob != null) {
                    JobStatus js = jetJob.getStatus();
                    status = js.name();
                    item.put("jet_status", js.name());
                } else if ("RUNNING".equals(status)) {
                    status = "STOPPED";
                }
            }
            Long liveCount = metricsMap.get(jobCode);
            long dbCount = r.get("ingested_rows") instanceof Number num ? num.longValue() : 0L;
            long mergedCount = Math.max(dbCount, liveCount == null ? 0L : liveCount);

            Long liveDlq = dlqMap.get(jobCode);
            long dbDlq = r.get("dlq_rows") instanceof Number num ? num.longValue() : 0L;
            long mergedDlq = Math.max(dbDlq, liveDlq == null ? 0L : liveDlq);

            if (mergedCount > dbCount || mergedDlq > dbDlq) {
                metaJdbc.update("UPDATE dmp_kafka_stream_job SET ingested_rows = ?, dlq_rows = ?, status = ?, updated_at = CURRENT_TIMESTAMP WHERE job_code = ?",
                        mergedCount, mergedDlq, status, jobCode);
            }
            item.put("status", status);
            item.put("ingested_rows", mergedCount);
            item.put("dlq_rows", mergedDlq);
            item.put("fieldMappings", parseFieldRules(r.get("field_mappings")));
            result.add(item);
        }
        return result;
    }

    public Map<String, Object> saveJob(Map<String, Object> req) {
        String jobCode = requireSafeIdent(str(req.get("jobCode")), "jobCode");
        String jobName = str(req.getOrDefault("jobName", jobCode));
        String kafkaDsCode = str(req.get("kafkaDsCode"));
        String topic = str(req.get("topic"));
        String consumerGroup = str(req.getOrDefault("consumerGroup", "mini-dmp-jet-" + jobCode));
        String targetTable = requireSafeIdent(str(req.getOrDefault("targetTable", "ods.ods_kafka_" + jobCode)), "targetTable");
        String offsetReset = "earliest".equalsIgnoreCase(str(req.get("autoOffsetReset"))) ? "earliest" : "latest";
        int batchSize = Math.min(Math.max(toInt(req.get("batchSize"), 100), 1), 5000);
        boolean keepRawPayload = req.get("keepRawPayload") == null || Boolean.parseBoolean(String.valueOf(req.get("keepRawPayload")));
        boolean dlqEnabled = req.get("dlqEnabled") == null || Boolean.parseBoolean(String.valueOf(req.get("dlqEnabled")));
        String writeMode = "UPSERT".equalsIgnoreCase(str(req.get("writeMode"))) ? "UPSERT" : "APPEND";
        String primaryKeyCol = str(req.get("primaryKeyCol"));
        List<FieldExtractionRule> rules = normalizeFieldRules(req.get("fieldMappings"));
        String mappingsJson = serializeRules(rules);

        if (kafkaDsCode.isBlank() || topic.isBlank()) {
            throw new IllegalArgumentException("kafkaDsCode 和 topic 不能为空");
        }
        if ("UPSERT".equals(writeMode)) {
            if (primaryKeyCol.isBlank() || !SAFE_COL.matcher(primaryKeyCol).matches()) {
                throw new IllegalArgumentException("UPSERT 幂等模式必须指定合法的主键列名 primaryKeyCol");
            }
            final String pkCandidate = primaryKeyCol;
            boolean validPk = "kafka_key".equalsIgnoreCase(pkCandidate)
                    || rules.stream().anyMatch(r -> pkCandidate.equalsIgnoreCase(r.getTargetCol()));
            if (!validPk) {
                throw new IllegalArgumentException("UPSERT 主键列 [" + pkCandidate + "] 必须为 kafka_key 或已配置的拆列目标字段");
            }
        } else {
            primaryKeyCol = primaryKeyCol.isBlank() ? null : primaryKeyCol;
        }
        if (!targetTable.contains(".")) {
            targetTable = "ods." + targetTable;
        }

        Integer exists = metaJdbc.queryForObject("SELECT COUNT(*) FROM dmp_kafka_stream_job WHERE job_code = ?", Integer.class, jobCode);
        if (exists != null && exists > 0) {
            metaJdbc.update("""
                UPDATE dmp_kafka_stream_job
                SET job_name = ?, kafka_ds_code = ?, topic = ?, consumer_group = ?, target_table = ?,
                    auto_offset_reset = ?, batch_size = ?, field_mappings = ?, keep_raw_payload = ?, dlq_enabled = ?,
                    write_mode = ?, primary_key_col = ?, updated_at = CURRENT_TIMESTAMP
                WHERE job_code = ?
                """, jobName, kafkaDsCode, topic, consumerGroup, targetTable, offsetReset, batchSize,
                    mappingsJson, keepRawPayload, dlqEnabled, writeMode, primaryKeyCol, jobCode);
        } else {
            metaJdbc.update("""
                INSERT INTO dmp_kafka_stream_job
                (job_code, job_name, kafka_ds_code, topic, consumer_group, target_table, auto_offset_reset, batch_size,
                 field_mappings, keep_raw_payload, dlq_enabled, write_mode, primary_key_col, status, ingested_rows, dlq_rows, last_message)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'STOPPED', 0, 0, '已创建，等待启动')
                """, jobCode, jobName, kafkaDsCode, topic, consumerGroup, targetTable, offsetReset, batchSize,
                    mappingsJson, keepRawPayload, dlqEnabled, writeMode, primaryKeyCol);
        }
        return enrichJobRow(getJobRow(jobCode));
    }

    /**
     * 启动真实的 Hazelcast Jet Kafka 流式作业（KafkaSources.kafka -> JSON Path 拆列 + DLQ -> DuckDB ODS Sink）。
     */
    public Map<String, Object> startJob(String jobCode) {
        Map<String, Object> jobRow = getJobRow(jobCode);
        stopExistingJetJobIfRunning(jobRow);

        String kafkaDsCode = String.valueOf(jobRow.get("kafka_ds_code"));
        String topic = String.valueOf(jobRow.get("topic"));
        String groupId = String.valueOf(jobRow.get("consumer_group"));
        String targetTable = String.valueOf(jobRow.get("target_table"));
        String offsetReset = String.valueOf(jobRow.get("auto_offset_reset"));
        int batchSize = toInt(jobRow.get("batch_size"), 100);
        List<FieldExtractionRule> rules = parseFieldRules(jobRow.get("field_mappings"));
        boolean keepRawPayload = jobRow.get("keep_raw_payload") == null || Boolean.TRUE.equals(jobRow.get("keep_raw_payload"));
        boolean dlqEnabled = jobRow.get("dlq_enabled") == null || Boolean.TRUE.equals(jobRow.get("dlq_enabled"));
        String writeMode = jobRow.get("write_mode") == null ? "APPEND" : String.valueOf(jobRow.get("write_mode")).toUpperCase(Locale.ROOT);
        String primaryKeyCol = jobRow.get("primary_key_col") == null ? "" : String.valueOf(jobRow.get("primary_key_col")).trim();

        String engineType;
        DatasourceConfig ds;
        try {
            engineType = datasourceService.loadEngineType(kafkaDsCode);
            ds = datasourceService.loadDecryptedConfig(kafkaDsCode);
        } catch (Exception e) {
            throw new IllegalArgumentException("数据源 [" + kafkaDsCode + "] 不存在，请先在数据源管理中创建 Kafka 数据源");
        }
        if (ds == null || !"kafka".equalsIgnoreCase(engineType)) {
            throw new IllegalArgumentException("数据源 [" + kafkaDsCode + "] 不是 Kafka 类型（当前：" + engineType + "），请绑定 Apache Kafka 数据源");
        }

        Properties kafkaProps = buildConsumerProps(ds, groupId, offsetReset);
        String defaultJdbcUrl = duckDbConfig.getDefaultJdbcUrl();
        long baseRows = jobRow.get("ingested_rows") instanceof Number n ? n.longValue() : 0L;
        long baseDlq = jobRow.get("dlq_rows") instanceof Number n ? n.longValue() : 0L;
        hazelcastInstance.getMap(STREAM_METRICS_MAP).putIfAbsent(jobCode, baseRows);
        hazelcastInstance.getMap(STREAM_DLQ_MAP).putIfAbsent(jobCode, baseDlq);

        Pipeline p = Pipeline.create();
        p.readFrom(KafkaSources.kafka(kafkaProps,
                        record -> new KafkaRecordEnvelope(
                                record.topic(),
                                record.partition(),
                                record.offset(),
                                record.key() == null ? "" : String.valueOf(record.key()),
                                record.value() == null ? "" : String.valueOf(record.value())
                        ),
                        topic))
                .withoutTimestamps()
                .writeTo(buildDuckDbOdsSink(jobCode, targetTable, defaultJdbcUrl, batchSize, rules, keepRawPayload, dlqEnabled, writeMode, primaryKeyCol));

        JobConfig cfg = new JobConfig().setName("kafka-jet-" + jobCode + "-" + System.currentTimeMillis());
        Job jetJob;
        try {
            jetJob = hazelcastInstance.getJet().newJob(p, cfg);
        } catch (Exception ex) {
            notifyKafkaAlert("KAFKA_STREAM", jobCode,
                    "Kafka 流任务启动失败: " + jobCode,
                    String.format("流任务 %s (Topic=%s -> %s) 提交 Jet 失败：%s", jobCode, topic, targetTable, ex.getMessage()),
                    0L);
            throw ex;
        }

        String msg = String.format("Hazelcast Jet 流任务已提交（JobId=%d，写入=%s%s，拆列=%d，DLQ=%s，Topic=%s -> %s）",
                jetJob.getId(), writeMode, "UPSERT".equals(writeMode) ? "(" + primaryKeyCol + ")" : "",
                rules.size(), dlqEnabled ? "ON" : "OFF", topic, targetTable);
        metaJdbc.update("UPDATE dmp_kafka_stream_job SET status = 'RUNNING', jet_job_id = ?, last_message = ?, updated_at = CURRENT_TIMESTAMP WHERE job_code = ?",
                jetJob.getId(), msg, jobCode);
        log.info("Started Hazelcast Jet Kafka stream job {}: jetJobId={}", jobCode, jetJob.getId());
        return enrichJobRow(getJobRow(jobCode));
    }

    /**
     * 停止正在运行的 Hazelcast Jet 流任务。
     */
    public Map<String, Object> stopJob(String jobCode) {
        Map<String, Object> jobRow = getJobRow(jobCode);
        stopExistingJetJobIfRunning(jobRow);
        metaJdbc.update("UPDATE dmp_kafka_stream_job SET status = 'STOPPED', last_message = '已手动停止 Hazelcast Jet 流任务', updated_at = CURRENT_TIMESTAMP WHERE job_code = ?", jobCode);
        return enrichJobRow(getJobRow(jobCode));
    }

    /**
     * 兼容旧签名的模拟流演练（无脏消息）。
     */
    public Map<String, Object> simulateJetStream(String jobCode, int count) {
        return simulateJetStream(jobCode, count, 0);
    }

    /**
     * 无外部 Kafka Broker 时的端到端演练：用 Hazelcast Jet BatchSource 产生仿真 JSON 事件流，
     * 可选注入 dirtyCount 条畸形/缺必填字段/类型错误消息，完整走同一套 Jet Sink（拆列 + DLQ）写入 DuckDB ODS。
     */
    public Map<String, Object> simulateJetStream(String jobCode, int count, int dirtyCount) {
        Map<String, Object> jobRow = getJobRow(jobCode);
        int safeCount = Math.min(Math.max(count, 1), 5000);
        int safeDirty = Math.min(Math.max(dirtyCount, 0), 500);
        int totalEvents = safeCount + safeDirty;

        String topic = String.valueOf(jobRow.get("topic"));
        String targetTable = String.valueOf(jobRow.get("target_table"));
        int batchSize = toInt(jobRow.get("batch_size"), 50);
        List<FieldExtractionRule> rules = parseFieldRules(jobRow.get("field_mappings"));
        boolean keepRawPayload = jobRow.get("keep_raw_payload") == null || Boolean.TRUE.equals(jobRow.get("keep_raw_payload"));
        boolean dlqEnabled = jobRow.get("dlq_enabled") == null || Boolean.TRUE.equals(jobRow.get("dlq_enabled"));
        String writeMode = jobRow.get("write_mode") == null ? "APPEND" : String.valueOf(jobRow.get("write_mode")).toUpperCase(Locale.ROOT);
        String primaryKeyCol = jobRow.get("primary_key_col") == null ? "" : String.valueOf(jobRow.get("primary_key_col")).trim();
        String defaultJdbcUrl = duckDbConfig.getDefaultJdbcUrl();

        long baseRows = jobRow.get("ingested_rows") instanceof Number n ? n.longValue() : 0L;
        long baseDlq = jobRow.get("dlq_rows") instanceof Number n ? n.longValue() : 0L;
        IMap<String, Long> metricsMap = hazelcastInstance.getMap(STREAM_METRICS_MAP);
        IMap<String, Long> dlqMap = hazelcastInstance.getMap(STREAM_DLQ_MAP);
        metricsMap.put(jobCode, baseRows);
        dlqMap.put(jobCode, baseDlq);

        long t0 = System.currentTimeMillis();
        BatchSource<KafkaRecordEnvelope> simSource = SourceBuilder
                .batch("kafka-sim-source", ctx -> new SimState(topic, baseRows + baseDlq, safeCount, safeDirty))
                .<KafkaRecordEnvelope>fillBufferFn((state, buf) -> {
                    int emitted = 0;
                    while (state.idx < state.total && emitted < 128) {
                        long offset = state.startOffset + state.idx;
                        int i = state.idx + 1;
                        if (state.idx < state.goodCount) {
                            String store = "S00" + ((i % 4) + 1);
                            String ch = switch (i % 4) {
                                case 0 -> "IOS";
                                case 1 -> "ANDROID";
                                case 2 -> "WEB";
                                default -> "MINI_APP";
                            };
                            double amt = Math.round((50.0 + state.rand.nextDouble() * 950.0) * 100.0) / 100.0;
                            String orderId = "KAFKA-ORD-" + offset;
                            String payload = String.format(
                                    "{\"event_type\":\"ORDER_PAID\",\"order_id\":\"%s\",\"store_id\":\"%s\",\"channel\":\"%s\",\"pay_amt\":%.2f,\"pay_date\":\"%s\"}",
                                    orderId, store, ch, amt, LocalDate.now()
                            );
                            buf.add(new KafkaRecordEnvelope(state.topic, i % 3, offset, orderId, payload));
                        } else {
                            int dIdx = state.idx - state.goodCount;
                            String badPayload = switch (dIdx % 3) {
                                case 0 -> "{invalid_json_truncated: \"order_id\":";
                                case 1 -> String.format("{\"event_type\":\"ORDER_PAID\",\"order_id\":\"BAD-AMT-%d\",\"store_id\":\"S001\",\"channel\":\"IOS\",\"pay_amt\":\"NOT_A_NUMBER\",\"pay_date\":\"%s\"}", offset, LocalDate.now());
                                default -> String.format("{\"event_type\":\"ORDER_PAID\",\"store_id\":\"S002\",\"channel\":\"WEB\",\"pay_amt\":88.50,\"pay_date\":\"%s\"}", LocalDate.now());
                            };
                            buf.add(new KafkaRecordEnvelope(state.topic, i % 3, offset, "DLQ-KEY-" + offset, badPayload));
                        }
                        state.idx++;
                        emitted++;
                    }
                    if (state.idx >= state.total) {
                        buf.close();
                    }
                })
                .build();

        Pipeline p = Pipeline.create();
        p.readFrom(simSource)
                .writeTo(buildDuckDbOdsSink(jobCode, targetTable, defaultJdbcUrl, batchSize, rules, keepRawPayload, dlqEnabled, writeMode, primaryKeyCol));

        JobConfig cfg = new JobConfig().setName("kafka-jet-sim-" + jobCode + "-" + System.currentTimeMillis());
        Job jetJob = hazelcastInstance.getJet().newJob(p, cfg);
        jetJob.join();

        long durationMs = System.currentTimeMillis() - t0;
        long totalAfter = metricsMap.getOrDefault(jobCode, baseRows);
        long dlqAfter = dlqMap.getOrDefault(jobCode, baseDlq);
        long writtenThisRun = Math.max(0L, totalAfter - baseRows);
        long dlqThisRun = Math.max(0L, dlqAfter - baseDlq);

        String msg = String.format("Hazelcast Jet 模拟流演练完成：正常写入 %d 条%s至 %s（拆列 %d 字段，耗时 %d ms）",
                writtenThisRun,
                dlqThisRun > 0 ? "，死信拦截 " + dlqThisRun + " 条" : "",
                targetTable, rules.size(), durationMs);
        metaJdbc.update("UPDATE dmp_kafka_stream_job SET ingested_rows = ?, dlq_rows = ?, last_message = ?, updated_at = CURRENT_TIMESTAMP WHERE job_code = ?",
                totalAfter, dlqAfter, msg, jobCode);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jobCode", jobCode);
        out.put("jetJobId", jetJob.getId());
        out.put("totalEvents", totalEvents);
        out.put("writtenRows", writtenThisRun);
        out.put("dlqRows", dlqThisRun);
        out.put("totalIngestedRows", totalAfter);
        out.put("totalDlqRows", dlqAfter);
        out.put("extractedColumns", rules.stream().map(FieldExtractionRule::getTargetCol).toList());
        out.put("targetTable", targetTable);
        out.put("durationMs", durationMs);
        out.put("message", msg);
        return out;
    }

    public List<Map<String, Object>> previewTargetTable(String jobCode, int limit) {
        Map<String, Object> jobRow = getJobRow(jobCode);
        String targetTable = requireSafeIdent(String.valueOf(jobRow.get("target_table")), "targetTable");
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        try {
            return duckDbQueryEngine.executeQuery(
                    "SELECT * FROM " + targetTable + " ORDER BY ingested_at DESC, kafka_offset DESC LIMIT " + safeLimit);
        } catch (Exception e) {
            return List.of();
        }
    }

    public List<Map<String, Object>> listDlqRecords(String jobCode, String status, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 300);
        StringBuilder sql = new StringBuilder("SELECT * FROM dmp_kafka_dlq_record WHERE job_code = ? ");
        List<Object> args = new ArrayList<>();
        args.add(jobCode);
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            sql.append("AND status = ? ");
            args.add(status.trim().toUpperCase(Locale.ROOT));
        }
        sql.append("ORDER BY id DESC LIMIT ?");
        args.add(safeLimit);
        return metaJdbc.queryForList(sql.toString(), args.toArray());
    }

    /**
     * 重放死信队列记录：支持按勾选 ID 重放或重放全部 PENDING 记录，并支持单条修复 Payload 后直接重放落仓。
     */
    public Map<String, Object> replayDlqRecords(String jobCode, List<Long> dlqIds, String overridePayload) {
        Map<String, Object> jobRow = getJobRow(jobCode);
        String targetTable = String.valueOf(jobRow.get("target_table"));
        List<FieldExtractionRule> rules = parseFieldRules(jobRow.get("field_mappings"));
        boolean keepRawPayload = jobRow.get("keep_raw_payload") == null || Boolean.TRUE.equals(jobRow.get("keep_raw_payload"));
        String writeMode = jobRow.get("write_mode") == null ? "APPEND" : String.valueOf(jobRow.get("write_mode")).toUpperCase(Locale.ROOT);
        String primaryKeyCol = jobRow.get("primary_key_col") == null ? "" : String.valueOf(jobRow.get("primary_key_col")).trim();

        List<Map<String, Object>> candidates;
        if (dlqIds != null && !dlqIds.isEmpty()) {
            String placeholders = String.join(",", dlqIds.stream().map(id -> "?").toList());
            List<Object> args = new ArrayList<>();
            args.add(jobCode);
            args.addAll(dlqIds);
            candidates = metaJdbc.queryForList(
                    "SELECT * FROM dmp_kafka_dlq_record WHERE job_code = ? AND id IN (" + placeholders + ") ORDER BY id ASC",
                    args.toArray());
        } else {
            candidates = metaJdbc.queryForList(
                    "SELECT * FROM dmp_kafka_dlq_record WHERE job_code = ? AND status = 'PENDING' ORDER BY id ASC LIMIT 200",
                    jobCode);
        }

        if (candidates.isEmpty()) {
            return Map.of("jobCode", jobCode, "total", 0, "replayedCount", 0, "failedCount", 0, "errors", List.of());
        }

        int replayed = 0;
        int failed = 0;
        List<Map<String, Object>> errors = new ArrayList<>();

        try (Connection conn = openDuckDbConn(duckDbConfig.getDefaultJdbcUrl())) {
            ensureTargetTableSchema(conn, targetTable, rules, keepRawPayload, writeMode, primaryKeyCol);
            String writeSql = buildWriteSql(targetTable, rules, keepRawPayload, writeMode, primaryKeyCol);
            String insertSql = buildWriteSql(targetTable, rules, keepRawPayload, "APPEND", null);
            Timestamp now = Timestamp.from(Instant.now());

            for (Map<String, Object> rec : candidates) {
                long id = ((Number) rec.get("id")).longValue();
                String payload = (overridePayload != null && !overridePayload.isBlank() && candidates.size() == 1)
                        ? overridePayload.trim()
                        : String.valueOf(rec.getOrDefault("raw_payload", ""));
                KafkaRecordEnvelope env = new KafkaRecordEnvelope(
                        String.valueOf(rec.getOrDefault("kafka_topic", "")),
                        toInt(rec.get("kafka_partition"), 0),
                        rec.get("kafka_offset") instanceof Number n ? n.longValue() : 0L,
                        String.valueOf(rec.getOrDefault("kafka_key", "")),
                        payload
                );
                try {
                    List<Object> extracted = extractAndValidateRow(env.payload, rules);
                    executeSingleRowWrite(conn, targetTable, writeSql, insertSql, new ParsedRow(env, extracted),
                            rules, keepRawPayload, writeMode, primaryKeyCol, now);
                    metaJdbc.update(
                            "UPDATE dmp_kafka_dlq_record SET raw_payload = ?, status = 'REPLAYED', replayed_at = CURRENT_TIMESTAMP WHERE id = ?",
                            payload, id);
                    replayed++;
                } catch (Exception ex) {
                    failed++;
                    String reason = truncate(ex.getMessage(), 500);
                    metaJdbc.update("UPDATE dmp_kafka_dlq_record SET raw_payload = ?, error_reason = ? WHERE id = ?",
                            payload, reason, id);
                    errors.add(Map.of("id", id, "reason", reason));
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("DLQ 重放失败: " + e.getMessage(), e);
        }

        if (replayed > 0) {
            metaJdbc.update(
                    "UPDATE dmp_kafka_stream_job SET ingested_rows = ingested_rows + ?, updated_at = CURRENT_TIMESTAMP WHERE job_code = ?",
                    replayed, jobCode);
            if (hazelcastInstance != null) {
                IMap<String, Long> metricsMap = hazelcastInstance.getMap(STREAM_METRICS_MAP);
                int delta = replayed;
                metricsMap.compute(jobCode, (k, v) -> (v == null ? 0L : v) + delta);
            }
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("jobCode", jobCode);
        resp.put("total", candidates.size());
        resp.put("replayedCount", replayed);
        resp.put("failedCount", failed);
        resp.put("errors", errors);
        return resp;
    }

    /**
     * 直接对一批 KafkaRecordEnvelope 执行 JSON Path 拆列、DuckDB 落仓（支持 APPEND / 主键幂等 UPSERT）与 DLQ 死信隔离。
     */
    public Map<String, Object> processEnvelopeBatch(String jobCode, List<KafkaRecordEnvelope> records) {
        Map<String, Object> jobRow = getJobRow(jobCode);
        String targetTable = String.valueOf(jobRow.get("target_table"));
        List<FieldExtractionRule> rules = parseFieldRules(jobRow.get("field_mappings"));
        boolean keepRawPayload = jobRow.get("keep_raw_payload") == null || Boolean.TRUE.equals(jobRow.get("keep_raw_payload"));
        boolean dlqEnabled = jobRow.get("dlq_enabled") == null || Boolean.TRUE.equals(jobRow.get("dlq_enabled"));
        String writeMode = jobRow.get("write_mode") == null ? "APPEND" : String.valueOf(jobRow.get("write_mode")).toUpperCase(Locale.ROOT);
        String primaryKeyCol = jobRow.get("primary_key_col") == null ? "" : String.valueOf(jobRow.get("primary_key_col")).trim();

        int[] counts = writeBatchWithDlq(jobCode, targetTable, duckDbConfig.getDefaultJdbcUrl(),
                records, rules, keepRawPayload, dlqEnabled, writeMode, primaryKeyCol);
        int written = counts[0];
        int dlq = counts[1];

        if (written > 0 || dlq > 0) {
            metaJdbc.update(
                    "UPDATE dmp_kafka_stream_job SET ingested_rows = ingested_rows + ?, dlq_rows = dlq_rows + ?, updated_at = CURRENT_TIMESTAMP WHERE job_code = ?",
                    written, dlq, jobCode);
            if (hazelcastInstance != null) {
                if (written > 0) {
                    int w = written;
                    hazelcastInstance.<String, Long>getMap(STREAM_METRICS_MAP).compute(jobCode, (k, v) -> (v == null ? 0L : v) + w);
                }
                if (dlq > 0) {
                    int d = dlq;
                    hazelcastInstance.<String, Long>getMap(STREAM_DLQ_MAP).compute(jobCode, (k, v) -> (v == null ? 0L : v) + d);
                }
            }
        }
        return Map.of("jobCode", jobCode, "writtenRows", (long) written, "dlqRows", (long) dlq);
    }

    private static int[] writeBatchWithDlq(String jobCode,
                                           String targetTable,
                                           String fallbackJdbcUrl,
                                           List<KafkaRecordEnvelope> batch,
                                           List<FieldExtractionRule> rules,
                                           boolean keepRawPayload,
                                           boolean dlqEnabled,
                                           String writeMode,
                                           String primaryKeyCol) {
        List<ParsedRow> validRows = new ArrayList<>();
        int dlqCount = 0;
        String firstDlqReason = null;
        for (KafkaRecordEnvelope env : batch) {
            try {
                List<Object> extracted = extractAndValidateRow(env.payload, rules);
                validRows.add(new ParsedRow(env, extracted));
            } catch (Exception ex) {
                if (!dlqEnabled) {
                    throw new IllegalStateException("Kafka 消息解析失败且未启用 DLQ: " + ex.getMessage(), ex);
                }
                persistDlqRecord(jobCode, env, ex.getMessage());
                if (firstDlqReason == null) firstDlqReason = ex.getMessage();
                dlqCount++;
            }
        }

        boolean isUpsert = "UPSERT".equalsIgnoreCase(writeMode) && primaryKeyCol != null && !primaryKeyCol.isBlank();
        if (isUpsert && validRows.size() > 1) {
            validRows = deduplicateByPk(validRows, rules, primaryKeyCol);
        }

        int written = 0;
        if (!validRows.isEmpty()) {
            try (Connection conn = openDuckDbConn(fallbackJdbcUrl)) {
                ensureTargetTableSchema(conn, targetTable, rules, keepRawPayload, writeMode, primaryKeyCol);
                int[] res = writeValidRows(conn, jobCode, targetTable, validRows, rules, keepRawPayload, dlqEnabled, writeMode, primaryKeyCol);
                written = res[0];
                dlqCount += res[1];
            } catch (Exception e) {
                notifyKafkaAlert("KAFKA_STREAM", jobCode,
                        "Kafka 流写入 DuckDB 失败: " + jobCode,
                        String.format("流任务 %s 写入目标表 %s 失败：%s", jobCode, targetTable, e.getMessage()),
                        30_000L);
                throw new IllegalStateException("Hazelcast Jet DuckDB Sink 写入失败 (" + targetTable + "): " + e.getMessage(), e);
            }
        }
        if (dlqCount > 0) {
            notifyKafkaAlert("KAFKA_DLQ", jobCode,
                    "Kafka 实时流死信拦截告警: " + jobCode,
                    String.format("流任务 %s 写入 %s 时拦截 %d 条死信消息（首条原因：%s）",
                            jobCode, targetTable, dlqCount, firstDlqReason == null ? "DuckDB 写入异常" : truncate(firstDlqReason, 160)),
                    60_000L);
        }
        return new int[]{written, dlqCount};
    }

    public Map<String, Object> clearDlqRecords(String jobCode, String status) {
        int deleted;
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            deleted = metaJdbc.update("DELETE FROM dmp_kafka_dlq_record WHERE job_code = ? AND status = ?",
                    jobCode, status.trim().toUpperCase(Locale.ROOT));
        } else {
            deleted = metaJdbc.update("DELETE FROM dmp_kafka_dlq_record WHERE job_code = ?", jobCode);
        }
        return Map.of("jobCode", jobCode, "deletedCount", deleted);
    }

    public void deleteJob(String jobCode) {
        try {
            Map<String, Object> row = getJobRow(jobCode);
            stopExistingJetJobIfRunning(row);
        } catch (Exception ignored) {
        }
        hazelcastInstance.getMap(STREAM_METRICS_MAP).remove(jobCode);
        hazelcastInstance.getMap(STREAM_DLQ_MAP).remove(jobCode);
        metaJdbc.update("DELETE FROM dmp_kafka_dlq_record WHERE job_code = ?", jobCode);
        metaJdbc.update("DELETE FROM dmp_kafka_stream_job WHERE job_code = ?", jobCode);
    }

    private void stopExistingJetJobIfRunning(Map<String, Object> jobRow) {
        Object jetIdObj = jobRow.get("jet_job_id");
        if (jetIdObj instanceof Number n) {
            Job existing = hazelcastInstance.getJet().getJob(n.longValue());
            if (existing != null && !existing.getStatus().isTerminal()) {
                try {
                    existing.cancel();
                } catch (Exception e) {
                    log.warn("Failed to cancel existing Jet job {}: {}", n, e.getMessage());
                }
            }
        }
    }

    private static Sink<KafkaRecordEnvelope> buildDuckDbOdsSink(
            String jobCode,
            String targetTable,
            String fallbackJdbcUrl,
            int batchSize,
            List<FieldExtractionRule> rules,
            boolean keepRawPayload,
            boolean dlqEnabled,
            String writeMode,
            String primaryKeyCol) {
        ArrayList<FieldExtractionRule> serializableRules = new ArrayList<>(rules);
        return SinkBuilder.sinkBuilder("duckdb-ods-sink", ctx ->
                        new DuckDbSinkCtx(jobCode, targetTable, fallbackJdbcUrl, batchSize,
                                serializableRules, keepRawPayload, dlqEnabled, writeMode, primaryKeyCol, ctx.hazelcastInstance()))
                .<KafkaRecordEnvelope>receiveFn((sinkCtx, item) -> {
                    sinkCtx.buffer.add(item);
                    if (sinkCtx.buffer.size() >= sinkCtx.batchSize) {
                        sinkCtx.flush();
                    }
                })
                .flushFn(DuckDbSinkCtx::flush)
                .destroyFn(DuckDbSinkCtx::close)
                .build();
    }

    private Properties buildConsumerProps(DatasourceConfig ds, String groupId, String offsetReset) {
        String clean = ds.getJdbcUrl().trim().replaceFirst("(?i)^kafka://", "");
        int slashIdx = clean.indexOf('/');
        String brokers = slashIdx >= 0 ? clean.substring(0, slashIdx) : clean;

        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, brokers);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, offsetReset);
        if (ds.getUsername() != null && !ds.getUsername().isBlank()) {
            props.put("security.protocol", "SASL_PLAINTEXT");
            props.put("sasl.mechanism", "PLAIN");
            String pwd = ds.getPassword() == null ? "" : ds.getPassword();
            props.put("sasl.jaas.config",
                    "org.apache.kafka.common.security.plain.PlainLoginModule required username=\""
                            + ds.getUsername().replace("\"", "\\\"") + "\" password=\""
                            + pwd.replace("\"", "\\\"") + "\";");
        }
        return props;
    }

    private Map<String, Object> enrichJobRow(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>(row);
        out.put("fieldMappings", parseFieldRules(row.get("field_mappings")));
        return out;
    }

    private Map<String, Object> getJobRow(String jobCode) {
        List<Map<String, Object>> rows = metaJdbc.queryForList("SELECT * FROM dmp_kafka_stream_job WHERE job_code = ?", jobCode);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Kafka 流任务不存在: " + jobCode);
        }
        return rows.get(0);
    }

    private static List<FieldExtractionRule> defaultTradeFieldRules() {
        return List.of(
                new FieldExtractionRule("$.order_id", "order_id", "VARCHAR", true, null),
                new FieldExtractionRule("$.store_id", "store_id", "VARCHAR", false, null),
                new FieldExtractionRule("$.channel", "channel", "VARCHAR", false, "UNKNOWN"),
                new FieldExtractionRule("$.pay_amt", "pay_amt", "DOUBLE", true, null),
                new FieldExtractionRule("$.pay_date", "pay_date", "DATE", false, null)
        );
    }

    @SuppressWarnings("unchecked")
    private List<FieldExtractionRule> normalizeFieldRules(Object raw) {
        if (raw == null) return List.of();
        List<Map<String, Object>> rawList;
        if (raw instanceof List<?> list) {
            rawList = new ArrayList<>();
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    rawList.add((Map<String, Object>) m);
                }
            }
        } else if (raw instanceof String s && !s.isBlank()) {
            try {
                rawList = SHARED_MAPPER.readValue(s, new TypeReference<>() {});
            } catch (Exception e) {
                return List.of();
            }
        } else {
            return List.of();
        }

        List<FieldExtractionRule> out = new ArrayList<>();
        for (Map<String, Object> m : rawList) {
            String path = str(m.get("jsonPath"));
            String targetCol = str(m.get("targetCol"));
            if (path.isBlank() || targetCol.isBlank()) continue;
            if (!SAFE_COL.matcher(targetCol).matches()) {
                throw new IllegalArgumentException("拆列目标字段名非法: " + targetCol);
            }
            String dt = str(m.getOrDefault("dataType", "VARCHAR")).toUpperCase(Locale.ROOT);
            if (!ALLOWED_TYPES.contains(dt)) dt = "VARCHAR";
            boolean required = Boolean.parseBoolean(String.valueOf(m.getOrDefault("required", false)));
            String defVal = m.get("defaultValue") == null ? null : String.valueOf(m.get("defaultValue"));
            out.add(new FieldExtractionRule(path, targetCol, dt, required, defVal));
        }
        return out;
    }

    private List<FieldExtractionRule> parseFieldRules(Object raw) {
        if (raw == null) return List.of();
        String s = String.valueOf(raw).trim();
        if (s.isBlank() || "[]".equals(s)) return List.of();
        try {
            return SHARED_MAPPER.readValue(s, new TypeReference<>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String serializeRules(List<FieldExtractionRule> rules) {
        try {
            return SHARED_MAPPER.writeValueAsString(rules == null ? List.of() : rules);
        } catch (Exception e) {
            return "[]";
        }
    }

    /**
     * 按 JSON Path 提取并强类型校验单条消息；失败时抛出明确异常以触发 DLQ 隔离。
     */
    public static List<Object> extractAndValidateRow(String rawPayload, List<FieldExtractionRule> rules) {
        if (rules == null || rules.isEmpty()) {
            // 即使未配置拆列规则，若开启 JSON 校验则检查基础 JSON 合法性
            if (rawPayload != null && !rawPayload.isBlank()) {
                try {
                    SHARED_MAPPER.readTree(rawPayload);
                } catch (Exception e) {
                    throw new IllegalArgumentException("JSON 解析失败: " + e.getMessage());
                }
            }
            return List.of();
        }
        if (rawPayload == null || rawPayload.isBlank()) {
            throw new IllegalArgumentException("消息 Payload 为空，无法提取字段");
        }
        JsonNode root;
        try {
            root = SHARED_MAPPER.readTree(rawPayload);
        } catch (Exception e) {
            throw new IllegalArgumentException("JSON 解析失败: " + e.getMessage());
        }
        if (root == null || root.isNull() || (!root.isObject() && !root.isArray())) {
            throw new IllegalArgumentException("消息 Payload 不是合法的 JSON 对象或数组");
        }

        List<Object> values = new ArrayList<>(rules.size());
        for (FieldExtractionRule rule : rules) {
            JsonNode node = resolveJsonPath(root, rule.getJsonPath());
            boolean missing = (node == null || node.isMissingNode() || node.isNull()
                    || (node.isTextual() && node.asText().isBlank()));
            if (missing) {
                if (rule.isRequired()) {
                    throw new IllegalArgumentException("必填字段缺失: " + rule.getJsonPath() + " -> " + rule.getTargetCol());
                }
                if (rule.getDefaultValue() != null && !rule.getDefaultValue().isBlank()) {
                    values.add(coerceValue(rule.getDefaultValue(), rule.getDataType(), rule.getTargetCol()));
                } else {
                    values.add(null);
                }
            } else {
                String rawVal = node.isValueNode() ? node.asText() : node.toString();
                values.add(coerceValue(rawVal, rule.getDataType(), rule.getTargetCol()));
            }
        }
        return values;
    }

    public static JsonNode resolveJsonPath(JsonNode root, String path) {
        if (root == null || path == null || path.isBlank()) return null;
        String normalized = path.trim();
        if (normalized.startsWith("$.")) {
            normalized = normalized.substring(2);
        } else if (normalized.startsWith("$")) {
            normalized = normalized.substring(1);
        }
        if (normalized.isBlank()) return root;

        JsonNode curr = root;
        for (String seg : normalized.split("\\.")) {
            if (curr == null || curr.isMissingNode() || curr.isNull()) return null;
            Matcher m = ARRAY_SEGMENT.matcher(seg);
            if (m.matches()) {
                String field = m.group(1);
                int idx = Integer.parseInt(m.group(2));
                curr = curr.get(field);
                if (curr == null || !curr.isArray() || idx >= curr.size()) return null;
                curr = curr.get(idx);
            } else {
                curr = curr.get(seg);
            }
        }
        return curr;
    }

    private static Object coerceValue(String text, String dataType, String colName) {
        String dt = dataType == null ? "VARCHAR" : dataType.toUpperCase(Locale.ROOT);
        try {
            return switch (dt) {
                case "BIGINT" -> Long.parseLong(text.trim());
                case "DOUBLE" -> {
                    double d = Double.parseDouble(text.trim());
                    if (Double.isNaN(d) || Double.isInfinite(d)) {
                        throw new IllegalArgumentException("不允许非有限浮点数: " + text);
                    }
                    yield d;
                }
                case "BOOLEAN" -> {
                    String low = text.trim().toLowerCase(Locale.ROOT);
                    if ("true".equals(low) || "1".equals(low)) yield Boolean.TRUE;
                    if ("false".equals(low) || "0".equals(low)) yield Boolean.FALSE;
                    throw new IllegalArgumentException("无法解析布尔值: " + text);
                }
                case "DATE" -> Date.valueOf(LocalDate.parse(text.trim().length() >= 10 ? text.trim().substring(0, 10) : text.trim()));
                case "TIMESTAMP" -> {
                    String t = text.trim().replace('T', ' ');
                    if (t.endsWith("Z")) t = t.substring(0, t.length() - 1);
                    if (t.length() == 10) yield Timestamp.valueOf(LocalDate.parse(t).atStartOfDay());
                    yield Timestamp.valueOf(LocalDateTime.parse(t.replace(' ', 'T')));
                }
                default -> text;
            };
        } catch (Exception e) {
            throw new IllegalArgumentException("字段类型转换失败 [" + colName + ":" + dt + "]: " + text);
        }
    }

    private static Connection openDuckDbConn(String fallbackJdbcUrl) throws Exception {
        DuckDbConfig cfg = duckDbBridge;
        return cfg != null ? cfg.openConnection() : DriverManager.getConnection(fallbackJdbcUrl);
    }

    private static void ensureTargetTableSchema(Connection conn, String targetTable,
                                                List<FieldExtractionRule> rules, boolean keepRawPayload,
                                                String writeMode, String primaryKeyCol) throws Exception {
        boolean isUpsert = "UPSERT".equalsIgnoreCase(writeMode) && primaryKeyCol != null && !primaryKeyCol.isBlank();
        String schema = targetTable.contains(".") ? targetTable.substring(0, targetTable.indexOf('.')) : "ods";
        StringBuilder ddl = new StringBuilder("CREATE TABLE IF NOT EXISTS ").append(targetTable).append(" (")
                .append("kafka_topic VARCHAR, ")
                .append("kafka_partition INT, ")
                .append("kafka_offset BIGINT, ")
                .append("kafka_key VARCHAR").append(isUpsert && "kafka_key".equalsIgnoreCase(primaryKeyCol) ? " PRIMARY KEY" : "");
        if (keepRawPayload) {
            ddl.append(", payload_json VARCHAR");
        }
        for (FieldExtractionRule r : rules) {
            ddl.append(", ").append(r.getTargetCol()).append(" ").append(r.getDataType());
            if (isUpsert && primaryKeyCol.equalsIgnoreCase(r.getTargetCol())) {
                ddl.append(" PRIMARY KEY");
            }
        }
        ddl.append(", ingested_at TIMESTAMP)");

        try (Statement st = conn.createStatement()) {
            st.execute("CREATE SCHEMA IF NOT EXISTS " + schema);
            st.execute(ddl.toString());
            // 自动演进旧表结构：补充新增的拆列字段
            if (keepRawPayload) {
                st.execute("ALTER TABLE " + targetTable + " ADD COLUMN IF NOT EXISTS payload_json VARCHAR");
            }
            for (FieldExtractionRule r : rules) {
                st.execute("ALTER TABLE " + targetTable + " ADD COLUMN IF NOT EXISTS "
                        + r.getTargetCol() + " " + r.getDataType());
            }
        }
    }

    /**
     * 构建写入 SQL：APPEND 模式使用普通 INSERT；UPSERT 模式使用 DuckDB 原生 ON CONFLICT (pk) DO UPDATE 幂等写入。
     */
    public static String buildWriteSql(String targetTable, List<FieldExtractionRule> rules,
                                       boolean keepRawPayload, String writeMode, String primaryKeyCol) {
        List<String> cols = new ArrayList<>();
        cols.add("kafka_topic");
        cols.add("kafka_partition");
        cols.add("kafka_offset");
        cols.add("kafka_key");
        if (keepRawPayload) {
            cols.add("payload_json");
        }
        for (FieldExtractionRule r : rules) {
            cols.add(r.getTargetCol());
        }
        cols.add("ingested_at");
        String placeholders = String.join(", ", cols.stream().map(c -> "?").toList());
        String baseInsert = "INSERT INTO " + targetTable + " (" + String.join(", ", cols) + ") VALUES (" + placeholders + ")";
        if ("UPSERT".equalsIgnoreCase(writeMode) && primaryKeyCol != null && !primaryKeyCol.isBlank()) {
            List<String> updates = new ArrayList<>();
            for (String c : cols) {
                if (!c.equalsIgnoreCase(primaryKeyCol)) {
                    updates.add(c + " = EXCLUDED." + c);
                }
            }
            if (!updates.isEmpty()) {
                return baseInsert + " ON CONFLICT (" + primaryKeyCol + ") DO UPDATE SET " + String.join(", ", updates);
            }
        }
        return baseInsert;
    }

    private static List<ParsedRow> deduplicateByPk(List<ParsedRow> rows, List<FieldExtractionRule> rules, String primaryKeyCol) {
        LinkedHashMap<Object, ParsedRow> deduped = new LinkedHashMap<>();
        int nullSeq = 0;
        for (ParsedRow pr : rows) {
            Object pkVal = extractPkValue(pr, rules, primaryKeyCol);
            Object key = pkVal == null ? ("__NULL_PK__" + (nullSeq++)) : pkVal;
            deduped.put(key, pr);
        }
        return new ArrayList<>(deduped.values());
    }

    private static Object extractPkValue(ParsedRow pr, List<FieldExtractionRule> rules, String primaryKeyCol) {
        if ("kafka_key".equalsIgnoreCase(primaryKeyCol)) {
            return pr.env.key;
        }
        for (int i = 0; i < rules.size(); i++) {
            if (primaryKeyCol.equalsIgnoreCase(rules.get(i).getTargetCol())) {
                return i < pr.values.size() ? pr.values.get(i) : null;
            }
        }
        return null;
    }

    private static boolean isMissingConstraintError(Exception ex) {
        String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase(Locale.ROOT);
        return msg.contains("on conflict") || msg.contains("primary key") || msg.contains("unique") || msg.contains("constraint");
    }

    private static void executeSingleRowWrite(Connection conn, String targetTable, String writeSql, String insertSql,
                                              ParsedRow pr, List<FieldExtractionRule> rules, boolean keepRawPayload,
                                              String writeMode, String primaryKeyCol, Timestamp now) throws Exception {
        boolean isUpsert = "UPSERT".equalsIgnoreCase(writeMode) && primaryKeyCol != null && !primaryKeyCol.isBlank();
        try (PreparedStatement ps = conn.prepareStatement(writeSql)) {
            bindInsertParams(ps, pr.env, pr.values, rules, keepRawPayload, now);
            ps.executeUpdate();
        } catch (Exception ex) {
            if (isUpsert && isMissingConstraintError(ex)) {
                Object pkVal = extractPkValue(pr, rules, primaryKeyCol);
                if (pkVal != null) {
                    try (PreparedStatement del = conn.prepareStatement("DELETE FROM " + targetTable + " WHERE " + primaryKeyCol + " = ?")) {
                        del.setObject(1, pkVal);
                        del.executeUpdate();
                    }
                }
                try (PreparedStatement ins = conn.prepareStatement(insertSql)) {
                    bindInsertParams(ins, pr.env, pr.values, rules, keepRawPayload, now);
                    ins.executeUpdate();
                }
                return;
            }
            throw ex;
        }
    }

    private static int[] writeValidRows(Connection conn, String jobCode, String targetTable,
                                        List<ParsedRow> validRows, List<FieldExtractionRule> rules,
                                        boolean keepRawPayload, boolean dlqEnabled,
                                        String writeMode, String primaryKeyCol) throws Exception {
        String writeSql = buildWriteSql(targetTable, rules, keepRawPayload, writeMode, primaryKeyCol);
        String insertSql = buildWriteSql(targetTable, rules, keepRawPayload, "APPEND", null);
        boolean isUpsert = "UPSERT".equalsIgnoreCase(writeMode) && primaryKeyCol != null && !primaryKeyCol.isBlank();
        Timestamp now = Timestamp.from(Instant.now());
        int written = 0;
        int dlqCount = 0;
        try (PreparedStatement ps = conn.prepareStatement(writeSql)) {
            for (ParsedRow pr : validRows) {
                bindInsertParams(ps, pr.env, pr.values, rules, keepRawPayload, now);
                ps.addBatch();
            }
            ps.executeBatch();
            written = validRows.size();
        } catch (Exception batchEx) {
            if (isUpsert && isMissingConstraintError(batchEx)) {
                for (ParsedRow pr : validRows) {
                    try {
                        executeSingleRowWrite(conn, targetTable, writeSql, insertSql, pr, rules, keepRawPayload, writeMode, primaryKeyCol, now);
                        written++;
                    } catch (Exception rowEx) {
                        if (!dlqEnabled) throw rowEx;
                        persistDlqRecord(jobCode, pr.env, "DuckDB 幂等写入失败: " + rowEx.getMessage());
                        dlqCount++;
                    }
                }
            } else {
                if (!dlqEnabled) throw batchEx;
                for (ParsedRow pr : validRows) {
                    try {
                        executeSingleRowWrite(conn, targetTable, writeSql, insertSql, pr, rules, keepRawPayload, writeMode, primaryKeyCol, now);
                        written++;
                    } catch (Exception rowEx) {
                        persistDlqRecord(jobCode, pr.env, "DuckDB 写入失败: " + rowEx.getMessage());
                        dlqCount++;
                    }
                }
            }
        }
        return new int[]{written, dlqCount};
    }

    private static void notifyKafkaAlert(String sourceType, String jobCode, String title, String content, long cooldownMs) {
        AlertNotificationService svc = alertBridge;
        if (svc == null) return;
        if (cooldownMs > 0) {
            long now = System.currentTimeMillis();
            String throttleKey = sourceType + ":" + jobCode;
            Long prev = LAST_ALERT_MS.get(throttleKey);
            if (prev != null && (now - prev) < cooldownMs) {
                return;
            }
            LAST_ALERT_MS.put(throttleKey, now);
        }
        try {
            svc.notifyFailure(sourceType, jobCode, title, content);
        } catch (Exception e) {
            log.warn("Failed to push Kafka stream alert for {}: {}", jobCode, e.getMessage());
        }
    }

    private static void bindInsertParams(PreparedStatement ps, KafkaRecordEnvelope env, List<Object> extracted,
                                         List<FieldExtractionRule> rules, boolean keepRawPayload, Timestamp now) throws Exception {
        int idx = 1;
        ps.setString(idx++, env.topic);
        ps.setInt(idx++, env.partition);
        ps.setLong(idx++, env.offset);
        ps.setString(idx++, env.key);
        if (keepRawPayload) {
            ps.setString(idx++, env.payload);
        }
        for (int i = 0; i < rules.size(); i++) {
            Object val = i < extracted.size() ? extracted.get(i) : null;
            if (val == null) {
                ps.setNull(idx++, Types.VARCHAR);
            } else if (val instanceof Long l) {
                ps.setLong(idx++, l);
            } else if (val instanceof Double d) {
                ps.setDouble(idx++, d);
            } else if (val instanceof Boolean b) {
                ps.setBoolean(idx++, b);
            } else if (val instanceof Date dt) {
                ps.setDate(idx++, dt);
            } else if (val instanceof Timestamp ts) {
                ps.setTimestamp(idx++, ts);
            } else {
                ps.setString(idx++, String.valueOf(val));
            }
        }
        ps.setTimestamp(idx, now);
    }

    private static void persistDlqRecord(String jobCode, KafkaRecordEnvelope env, String reason) {
        JdbcTemplate jdbc = metaJdbcBridge;
        if (jdbc == null) return;
        try {
            jdbc.update("""
                INSERT INTO dmp_kafka_dlq_record
                (job_code, kafka_topic, kafka_partition, kafka_offset, kafka_key, raw_payload, error_reason, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING')
                """,
                    jobCode, env.topic, env.partition, env.offset, env.key,
                    env.payload, truncate(reason, 500));
        } catch (Exception e) {
            log.warn("Failed to persist Kafka DLQ record for {}: {}", jobCode, e.getMessage());
        }
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() > maxLen ? s.substring(0, maxLen) : s;
    }

    private String requireSafeIdent(String val, String field) {
        if (val == null || val.isBlank() || !SAFE_IDENT.matcher(val).matches()) {
            throw new IllegalArgumentException(field + " 仅允许字母、数字、下划线和点号");
        }
        return val;
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private int toInt(Object o, int fallback) {
        if (o instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(o));
        } catch (Exception e) {
            return fallback;
        }
    }

    public static final class FieldExtractionRule implements Serializable {
        private static final long serialVersionUID = 1L;
        private String jsonPath;
        private String targetCol;
        private String dataType = "VARCHAR";
        private boolean required = false;
        private String defaultValue;

        public FieldExtractionRule() {
        }

        public FieldExtractionRule(String jsonPath, String targetCol, String dataType, boolean required, String defaultValue) {
            this.jsonPath = jsonPath;
            this.targetCol = targetCol;
            this.dataType = dataType;
            this.required = required;
            this.defaultValue = defaultValue;
        }

        public String getJsonPath() { return jsonPath; }
        public void setJsonPath(String jsonPath) { this.jsonPath = jsonPath; }

        public String getTargetCol() { return targetCol; }
        public void setTargetCol(String targetCol) { this.targetCol = targetCol; }

        public String getDataType() { return dataType; }
        public void setDataType(String dataType) { this.dataType = dataType; }

        public boolean isRequired() { return required; }
        public void setRequired(boolean required) { this.required = required; }

        public String getDefaultValue() { return defaultValue; }
        public void setDefaultValue(String defaultValue) { this.defaultValue = defaultValue; }
    }

    public static final class KafkaRecordEnvelope implements Serializable {
        private static final long serialVersionUID = 1L;
        public final String topic;
        public final int partition;
        public final long offset;
        public final String key;
        public final String payload;

        public KafkaRecordEnvelope(String topic, int partition, long offset, String key, String payload) {
            this.topic = topic;
            this.partition = partition;
            this.offset = offset;
            this.key = key;
            this.payload = payload;
        }
    }

    private static final class SimState {
        final String topic;
        final long startOffset;
        final int goodCount;
        final int total;
        int idx = 0;
        final Random rand = new Random();

        SimState(String topic, long startOffset, int goodCount, int dirtyCount) {
            this.topic = topic;
            this.startOffset = startOffset;
            this.goodCount = goodCount;
            this.total = goodCount + dirtyCount;
        }
    }

    private static final class ParsedRow {
        final KafkaRecordEnvelope env;
        final List<Object> values;

        ParsedRow(KafkaRecordEnvelope env, List<Object> values) {
            this.env = env;
            this.values = values;
        }
    }

    private static final class DuckDbSinkCtx {
        final String jobCode;
        final String targetTable;
        final String fallbackJdbcUrl;
        final int batchSize;
        final List<FieldExtractionRule> rules;
        final boolean keepRawPayload;
        final boolean dlqEnabled;
        final String writeMode;
        final String primaryKeyCol;
        final HazelcastInstance hz;
        final List<KafkaRecordEnvelope> buffer = new ArrayList<>();
        boolean tableReady = false;

        DuckDbSinkCtx(String jobCode, String targetTable, String fallbackJdbcUrl, int batchSize,
                      List<FieldExtractionRule> rules, boolean keepRawPayload, boolean dlqEnabled,
                      String writeMode, String primaryKeyCol, HazelcastInstance hz) {
            this.jobCode = jobCode;
            this.targetTable = targetTable;
            this.fallbackJdbcUrl = fallbackJdbcUrl;
            this.batchSize = batchSize;
            this.rules = rules;
            this.keepRawPayload = keepRawPayload;
            this.dlqEnabled = dlqEnabled;
            this.writeMode = writeMode;
            this.primaryKeyCol = primaryKeyCol;
            this.hz = hz;
        }

        void flush() {
            if (buffer.isEmpty()) return;

            List<ParsedRow> validRows = new ArrayList<>();
            int dlqCount = 0;
            String firstDlqReason = null;
            for (KafkaRecordEnvelope env : buffer) {
                try {
                    List<Object> extracted = extractAndValidateRow(env.payload, rules);
                    validRows.add(new ParsedRow(env, extracted));
                } catch (Exception ex) {
                    if (!dlqEnabled) {
                        buffer.clear();
                        throw new IllegalStateException("Kafka 消息解析失败且未启用 DLQ: " + ex.getMessage(), ex);
                    }
                    persistDlqRecord(jobCode, env, ex.getMessage());
                    if (firstDlqReason == null) firstDlqReason = ex.getMessage();
                    dlqCount++;
                }
            }

            boolean isUpsert = "UPSERT".equalsIgnoreCase(writeMode) && primaryKeyCol != null && !primaryKeyCol.isBlank();
            if (isUpsert && validRows.size() > 1) {
                validRows = deduplicateByPk(validRows, rules, primaryKeyCol);
            }

            int written = 0;
            if (!validRows.isEmpty()) {
                try (Connection conn = openDuckDbConn(fallbackJdbcUrl)) {
                    if (!tableReady) {
                        ensureTargetTableSchema(conn, targetTable, rules, keepRawPayload, writeMode, primaryKeyCol);
                        tableReady = true;
                    }
                    int[] res = writeValidRows(conn, jobCode, targetTable, validRows, rules, keepRawPayload, dlqEnabled, writeMode, primaryKeyCol);
                    written = res[0];
                    dlqCount += res[1];
                } catch (Exception e) {
                    buffer.clear();
                    notifyKafkaAlert("KAFKA_STREAM", jobCode,
                            "Kafka 实时流写入异常: " + jobCode,
                            String.format("流任务 %s 写入 %s 失败：%s", jobCode, targetTable, e.getMessage()),
                            30_000L);
                    throw new IllegalStateException("Hazelcast Jet DuckDB Sink 写入失败 (" + targetTable + "): " + e.getMessage(), e);
                }
            }

            buffer.clear();
            if (written > 0) {
                int w = written;
                IMap<String, Long> metricsMap = hz.getMap(STREAM_METRICS_MAP);
                metricsMap.compute(jobCode, (k, v) -> (v == null ? 0L : v) + w);
            }
            if (dlqCount > 0) {
                int d = dlqCount;
                IMap<String, Long> dlqMap = hz.getMap(STREAM_DLQ_MAP);
                dlqMap.compute(jobCode, (k, v) -> (v == null ? 0L : v) + d);
                notifyKafkaAlert("KAFKA_DLQ", jobCode,
                        "Kafka 实时流死信拦截告警: " + jobCode,
                        String.format("流任务 %s 写入 %s 时拦截 %d 条死信消息（首条原因：%s）",
                                jobCode, targetTable, dlqCount, firstDlqReason == null ? "DuckDB 写入异常" : truncate(firstDlqReason, 160)),
                        60_000L);
            }
        }

        void close() {
            flush();
        }
    }
}
