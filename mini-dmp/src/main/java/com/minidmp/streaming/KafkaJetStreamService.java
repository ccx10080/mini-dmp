package com.minidmp.streaming;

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
import jakarta.annotation.PostConstruct;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.Serializable;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.regex.Pattern;

/**
 * 基于 Hazelcast Jet 的 Kafka 实时流式入仓引擎：
 * - 真实模式：通过 Hazelcast Jet KafkaSources.kafka(...) 提交分布式流处理 DAG，微批写入 DuckDB ODS 表。
 * - 演练模式：通过 Hazelcast Jet BatchSource 模拟实时事件流，端到端走同一套 Jet Sink 写入 DuckDB ODS。
 */
@Service
public class KafkaJetStreamService {

    private static final Logger log = LoggerFactory.getLogger(KafkaJetStreamService.class);
    private static final String STREAM_METRICS_MAP = "dmp-kafka-jet-metrics";
    private static final Pattern SAFE_IDENT = Pattern.compile("^[a-zA-Z0-9_\\.]+$");

    // 静态桥接供 Hazelcast Jet 序列化 Sink 安全获取当前节点复用的 DuckDB 连接
    private static volatile DuckDbConfig duckDbBridge;

    private final JdbcTemplate metaJdbc;
    private final HazelcastInstance hazelcastInstance;
    private final DuckDbConfig duckDbConfig;
    private final DuckDbQueryEngine duckDbQueryEngine;
    private final DatasourceService datasourceService;

    public KafkaJetStreamService(JdbcTemplate metaJdbc,
                                 HazelcastInstance hazelcastInstance,
                                 DuckDbConfig duckDbConfig,
                                 DuckDbQueryEngine duckDbQueryEngine,
                                 DatasourceService datasourceService) {
        this.metaJdbc = metaJdbc;
        this.hazelcastInstance = hazelcastInstance;
        this.duckDbConfig = duckDbConfig;
        this.duckDbQueryEngine = duckDbQueryEngine;
        this.datasourceService = datasourceService;
        duckDbBridge = duckDbConfig;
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
                status            VARCHAR(32) NOT NULL DEFAULT 'STOPPED',
                jet_job_id        BIGINT,
                ingested_rows     BIGINT NOT NULL DEFAULT 0,
                last_message      VARCHAR(512),
                updated_at        TIMESTAMP DEFAULT CURRENT_TIMESTAMP
            )
            """);

        Integer cnt = metaJdbc.queryForObject("SELECT COUNT(*) FROM dmp_kafka_stream_job", Integer.class);
        if (cnt == null || cnt == 0) {
            metaJdbc.update("""
                INSERT INTO dmp_kafka_stream_job
                (job_code, job_name, kafka_ds_code, topic, consumer_group, target_table, auto_offset_reset, batch_size, status, ingested_rows, last_message)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                    "kafka_trade_events_to_ods",
                    "交易实时埋点流入仓 (Hazelcast Jet)",
                    "ds_kafka_demo",
                    "ods_trade_events",
                    "mini-dmp-jet-trade-cg",
                    "ods.ods_kafka_trade_events",
                    "latest",
                    50,
                    "STOPPED",
                    0L,
                    "就绪：可绑定真实 Kafka 数据源启动，或点击「Jet 模拟流演练」直接体验"
            );
        }
    }

    public List<Map<String, Object>> listJobs() {
        List<Map<String, Object>> rows = metaJdbc.queryForList(
                "SELECT * FROM dmp_kafka_stream_job ORDER BY updated_at DESC, job_code ASC");
        IMap<String, Long> metricsMap = hazelcastInstance.getMap(STREAM_METRICS_MAP);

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
            if (mergedCount > dbCount) {
                metaJdbc.update("UPDATE dmp_kafka_stream_job SET ingested_rows = ?, status = ?, updated_at = CURRENT_TIMESTAMP WHERE job_code = ?",
                        mergedCount, status, jobCode);
            }
            item.put("status", status);
            item.put("ingested_rows", mergedCount);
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

        if (kafkaDsCode.isBlank() || topic.isBlank()) {
            throw new IllegalArgumentException("kafkaDsCode 和 topic 不能为空");
        }
        if (!targetTable.contains(".")) {
            targetTable = "ods." + targetTable;
        }

        Integer exists = metaJdbc.queryForObject("SELECT COUNT(*) FROM dmp_kafka_stream_job WHERE job_code = ?", Integer.class, jobCode);
        if (exists != null && exists > 0) {
            metaJdbc.update("""
                UPDATE dmp_kafka_stream_job
                SET job_name = ?, kafka_ds_code = ?, topic = ?, consumer_group = ?, target_table = ?,
                    auto_offset_reset = ?, batch_size = ?, updated_at = CURRENT_TIMESTAMP
                WHERE job_code = ?
                """, jobName, kafkaDsCode, topic, consumerGroup, targetTable, offsetReset, batchSize, jobCode);
        } else {
            metaJdbc.update("""
                INSERT INTO dmp_kafka_stream_job
                (job_code, job_name, kafka_ds_code, topic, consumer_group, target_table, auto_offset_reset, batch_size, status, ingested_rows, last_message)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'STOPPED', 0, '已创建，等待启动')
                """, jobCode, jobName, kafkaDsCode, topic, consumerGroup, targetTable, offsetReset, batchSize);
        }
        return getJobRow(jobCode);
    }

    /**
     * 启动真实的 Hazelcast Jet Kafka 流式作业（KafkaSources.kafka -> DuckDB ODS Sink）。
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
        hazelcastInstance.getMap(STREAM_METRICS_MAP).putIfAbsent(jobCode, baseRows);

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
                .writeTo(buildDuckDbOdsSink(jobCode, targetTable, defaultJdbcUrl, batchSize));

        JobConfig cfg = new JobConfig().setName("kafka-jet-" + jobCode + "-" + System.currentTimeMillis());
        Job jetJob = hazelcastInstance.getJet().newJob(p, cfg);

        String msg = "Hazelcast Jet 流任务已提交（JobId=" + jetJob.getId() + "，Topic=" + topic + " -> " + targetTable + "）";
        metaJdbc.update("UPDATE dmp_kafka_stream_job SET status = 'RUNNING', jet_job_id = ?, last_message = ?, updated_at = CURRENT_TIMESTAMP WHERE job_code = ?",
                jetJob.getId(), msg, jobCode);
        log.info("Started Hazelcast Jet Kafka stream job {}: jetJobId={}", jobCode, jetJob.getId());
        return getJobRow(jobCode);
    }

    /**
     * 停止正在运行的 Hazelcast Jet 流任务。
     */
    public Map<String, Object> stopJob(String jobCode) {
        Map<String, Object> jobRow = getJobRow(jobCode);
        stopExistingJetJobIfRunning(jobRow);
        metaJdbc.update("UPDATE dmp_kafka_stream_job SET status = 'STOPPED', last_message = '已手动停止 Hazelcast Jet 流任务', updated_at = CURRENT_TIMESTAMP WHERE job_code = ?", jobCode);
        return getJobRow(jobCode);
    }

    /**
     * 无外部 Kafka Broker 时的端到端演练：用 Hazelcast Jet BatchSource 产生仿真 JSON 事件流，
     * 完整走同一套 Jet Sink 写入 DuckDB ODS 表并实时推进统计计数。
     */
    public Map<String, Object> simulateJetStream(String jobCode, int count) {
        Map<String, Object> jobRow = getJobRow(jobCode);
        int safeCount = Math.min(Math.max(count, 1), 5000);
        String topic = String.valueOf(jobRow.get("topic"));
        String targetTable = String.valueOf(jobRow.get("target_table"));
        int batchSize = toInt(jobRow.get("batch_size"), 50);
        String defaultJdbcUrl = duckDbConfig.getDefaultJdbcUrl();

        long baseRows = jobRow.get("ingested_rows") instanceof Number n ? n.longValue() : 0L;
        IMap<String, Long> metricsMap = hazelcastInstance.getMap(STREAM_METRICS_MAP);
        metricsMap.put(jobCode, baseRows);

        long t0 = System.currentTimeMillis();
        BatchSource<KafkaRecordEnvelope> simSource = SourceBuilder
                .batch("kafka-sim-source", ctx -> new SimState(topic, baseRows, safeCount))
                .<KafkaRecordEnvelope>fillBufferFn((state, buf) -> {
                    int emitted = 0;
                    while (state.idx < state.total && emitted < 128) {
                        long offset = state.startOffset + state.idx;
                        int i = state.idx + 1;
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
                .writeTo(buildDuckDbOdsSink(jobCode, targetTable, defaultJdbcUrl, batchSize));

        JobConfig cfg = new JobConfig().setName("kafka-jet-sim-" + jobCode + "-" + System.currentTimeMillis());
        Job jetJob = hazelcastInstance.getJet().newJob(p, cfg);
        jetJob.join();

        long durationMs = System.currentTimeMillis() - t0;
        long totalAfter = metricsMap.getOrDefault(jobCode, baseRows + safeCount);
        String msg = String.format("Hazelcast Jet 模拟流演练完成：写入 %d 条 JSON 事件至 %s（耗时 %d ms，JetJobId=%d）",
                safeCount, targetTable, durationMs, jetJob.getId());
        metaJdbc.update("UPDATE dmp_kafka_stream_job SET ingested_rows = ?, last_message = ?, updated_at = CURRENT_TIMESTAMP WHERE job_code = ?",
                totalAfter, msg, jobCode);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jobCode", jobCode);
        out.put("jetJobId", jetJob.getId());
        out.put("writtenRows", safeCount);
        out.put("totalIngestedRows", totalAfter);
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
                    "SELECT kafka_topic, kafka_partition, kafka_offset, kafka_key, payload_json, ingested_at FROM "
                            + targetTable + " ORDER BY ingested_at DESC, kafka_offset DESC LIMIT " + safeLimit);
        } catch (Exception e) {
            return List.of();
        }
    }

    public void deleteJob(String jobCode) {
        try {
            Map<String, Object> row = getJobRow(jobCode);
            stopExistingJetJobIfRunning(row);
        } catch (Exception ignored) {
        }
        hazelcastInstance.getMap(STREAM_METRICS_MAP).remove(jobCode);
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
            String jobCode, String targetTable, String fallbackJdbcUrl, int batchSize) {
        return SinkBuilder.sinkBuilder("duckdb-ods-sink", ctx ->
                        new DuckDbSinkCtx(jobCode, targetTable, fallbackJdbcUrl, batchSize, ctx.hazelcastInstance()))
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

    private Map<String, Object> getJobRow(String jobCode) {
        List<Map<String, Object>> rows = metaJdbc.queryForList("SELECT * FROM dmp_kafka_stream_job WHERE job_code = ?", jobCode);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Kafka 流任务不存在: " + jobCode);
        }
        return rows.get(0);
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
        final int total;
        int idx = 0;
        final Random rand = new Random();

        SimState(String topic, long startOffset, int total) {
            this.topic = topic;
            this.startOffset = startOffset;
            this.total = total;
        }
    }

    private static final class DuckDbSinkCtx {
        final String jobCode;
        final String targetTable;
        final String fallbackJdbcUrl;
        final int batchSize;
        final HazelcastInstance hz;
        final List<KafkaRecordEnvelope> buffer = new ArrayList<>();
        boolean tableReady = false;

        DuckDbSinkCtx(String jobCode, String targetTable, String fallbackJdbcUrl, int batchSize, HazelcastInstance hz) {
            this.jobCode = jobCode;
            this.targetTable = targetTable;
            this.fallbackJdbcUrl = fallbackJdbcUrl;
            this.batchSize = batchSize;
            this.hz = hz;
        }

        private Connection openConn() throws Exception {
            DuckDbConfig cfg = duckDbBridge;
            return cfg != null ? cfg.openConnection() : DriverManager.getConnection(fallbackJdbcUrl);
        }

        void flush() {
            if (buffer.isEmpty()) return;
            try (Connection conn = openConn()) {
                if (!tableReady) {
                    String schema = targetTable.contains(".") ? targetTable.substring(0, targetTable.indexOf('.')) : "ods";
                    try (Statement st = conn.createStatement()) {
                        st.execute("CREATE SCHEMA IF NOT EXISTS " + schema);
                        st.execute("CREATE TABLE IF NOT EXISTS " + targetTable + " (" +
                                "kafka_topic VARCHAR, " +
                                "kafka_partition INT, " +
                                "kafka_offset BIGINT, " +
                                "kafka_key VARCHAR, " +
                                "payload_json VARCHAR, " +
                                "ingested_at TIMESTAMP)");
                    }
                    tableReady = true;
                }
                String sql = "INSERT INTO " + targetTable + " (kafka_topic, kafka_partition, kafka_offset, kafka_key, payload_json, ingested_at) VALUES (?, ?, ?, ?, ?, ?)";
                Timestamp now = Timestamp.from(Instant.now());
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    for (KafkaRecordEnvelope env : buffer) {
                        ps.setString(1, env.topic);
                        ps.setInt(2, env.partition);
                        ps.setLong(3, env.offset);
                        ps.setString(4, env.key);
                        ps.setString(5, env.payload);
                        ps.setTimestamp(6, now);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                int written = buffer.size();
                buffer.clear();
                IMap<String, Long> metricsMap = hz.getMap(STREAM_METRICS_MAP);
                metricsMap.compute(jobCode, (k, v) -> (v == null ? 0L : v) + written);
            } catch (Exception e) {
                throw new IllegalStateException("Hazelcast Jet DuckDB Sink 写入失败 (" + targetTable + "): " + e.getMessage(), e);
            }
        }

        void close() {
            flush();
        }
    }
}
