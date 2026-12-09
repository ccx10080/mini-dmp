package com.minidmp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.config.DuckDbConfig;
import com.minidmp.engine.DuckDbQueryEngine;
import com.minidmp.scheduler.AlertNotificationService;
import com.minidmp.streaming.KafkaJetStreamService;
import com.minidmp.streaming.KafkaJetStreamService.FieldExtractionRule;
import com.minidmp.streaming.KafkaJetStreamService.KafkaRecordEnvelope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Kafka Jet 实时流引擎专项单元测试（纯内存 H2 + 临时 DuckDB，离线无端口绑定）：
 * 1. JSON Path 嵌套路径、数组下标提取、强类型转换与必填校验
 * 2. 端到端拆列写入 DuckDB ODS 表 + 脏消息自动隔离进 DLQ
 * 3. DLQ 死信单条修复重放（overridePayload）与状态流转（PENDING -> REPLAYED）
 */
class KafkaJetStreamExtractDlqTest {

    private Path tmpDuckDb;
    private DuckDbConfig duckDbConfig;
    private AlertNotificationService alertService;
    private KafkaJetStreamService service;

    @BeforeEach
    void setUp() throws Exception {
        String dbName = "dmp_kafka_ut_" + UUID.randomUUID().toString().replace("-", "");
        JdbcTemplate metaJdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", ""));

        tmpDuckDb = Files.createTempFile("dmp-kafka-jet-", ".duckdb");
        Files.deleteIfExists(tmpDuckDb);

        duckDbConfig = new DuckDbConfig();
        ReflectionTestUtils.setField(duckDbConfig, "dbPath", tmpDuckDb.toAbsolutePath().toString());
        ReflectionTestUtils.setField(duckDbConfig, "autoInitSample", false);
        DuckDbQueryEngine duckDbQueryEngine = new DuckDbQueryEngine(duckDbConfig);

        alertService = new AlertNotificationService(metaJdbc, new ObjectMapper());
        alertService.initTablesAndSeed();
        KafkaJetStreamService.resetAlertThrottle();

        service = new KafkaJetStreamService(metaJdbc, null, duckDbConfig, duckDbQueryEngine, null, alertService);
        service.initSchemaAndSeed();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (duckDbConfig != null) {
            duckDbConfig.closeRootConnection();
        }
        if (tmpDuckDb != null) {
            Files.deleteIfExists(tmpDuckDb);
            Files.deleteIfExists(Path.of(tmpDuckDb + ".wal"));
        }
    }

    @Test
    void testJsonPathExtractionAndValidation() {
        List<FieldExtractionRule> rules = List.of(
                new FieldExtractionRule("$.order_id", "order_id", "VARCHAR", true, null),
                new FieldExtractionRule("$.user.city", "user_city", "VARCHAR", false, "UNKNOWN"),
                new FieldExtractionRule("$.items[0].sku", "first_sku", "VARCHAR", false, null),
                new FieldExtractionRule("$.pay_amt", "pay_amt", "DOUBLE", true, null),
                new FieldExtractionRule("$.qty", "qty", "BIGINT", false, "1"),
                new FieldExtractionRule("$.is_vip", "is_vip", "BOOLEAN", false, "false"),
                new FieldExtractionRule("$.pay_date", "pay_date", "DATE", false, null)
        );

        String validJson = """
                {
                  "order_id": "ORD-1001",
                  "user": { "city": "Tokyo" },
                  "items": [ { "sku": "SKU-99" }, { "sku": "SKU-88" } ],
                  "pay_amt": 199.5,
                  "is_vip": true,
                  "pay_date": "2026-12-10"
                }
                """;
        List<Object> vals = KafkaJetStreamService.extractAndValidateRow(validJson, rules);
        assertEquals("ORD-1001", vals.get(0));
        assertEquals("Tokyo", vals.get(1));
        assertEquals("SKU-99", vals.get(2));
        assertEquals(199.5, (Double) vals.get(3), 0.001);
        assertEquals(1L, vals.get(4));
        assertEquals(Boolean.TRUE, vals.get(5));
        assertEquals(Date.valueOf("2026-12-10"), vals.get(6));

        // 畸形 JSON 应报错
        assertThrows(IllegalArgumentException.class,
                () -> KafkaJetStreamService.extractAndValidateRow("{broken_json", rules));

        // 必填字段缺失应报错
        IllegalArgumentException missingEx = assertThrows(IllegalArgumentException.class,
                () -> KafkaJetStreamService.extractAndValidateRow("{\"pay_amt\": 50.0}", rules));
        assertTrue(missingEx.getMessage().contains("必填字段缺失"));

        // 数值类型转换失败应报错
        IllegalArgumentException typeEx = assertThrows(IllegalArgumentException.class,
                () -> KafkaJetStreamService.extractAndValidateRow("{\"order_id\":\"O1\",\"pay_amt\":\"NaN_TEXT\"}", rules));
        assertTrue(typeEx.getMessage().contains("字段类型转换失败"));
    }

    @Test
    void testEndToEndExtractedColumnsAndDlqReplay() {
        // 构造 10 条正常交易 JSON + 3 条异常消息（畸形 JSON、非法数值、缺必填 order_id）
        List<KafkaRecordEnvelope> batch = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            String payload = String.format(
                    "{\"event_type\":\"ORDER_PAID\",\"order_id\":\"ORD-%d\",\"store_id\":\"S00%d\",\"channel\":\"IOS\",\"pay_amt\":%.2f,\"pay_date\":\"2026-12-10\"}",
                    i, (i % 3) + 1, 100.0 + i);
            batch.add(new KafkaRecordEnvelope("ods_trade_events", i % 3, i, "ORD-" + i, payload));
        }
        batch.add(new KafkaRecordEnvelope("ods_trade_events", 0, 11, "BAD-1", "{invalid_json_truncated"));
        batch.add(new KafkaRecordEnvelope("ods_trade_events", 1, 12, "BAD-2", "{\"order_id\":\"BAD-AMT\",\"pay_amt\":\"NOT_A_NUM\"}"));
        batch.add(new KafkaRecordEnvelope("ods_trade_events", 2, 13, "BAD-3", "{\"store_id\":\"S001\",\"pay_amt\":66.6}"));

        Map<String, Object> res = service.processEnvelopeBatch("kafka_trade_events_to_ods", batch);
        assertEquals(10L, ((Number) res.get("writtenRows")).longValue());
        assertEquals(3L, ((Number) res.get("dlqRows")).longValue());

        // 预览 DuckDB ODS 表：应包含拆出的强类型业务列
        List<Map<String, Object>> preview = service.previewTargetTable("kafka_trade_events_to_ods", 20);
        assertEquals(10, preview.size());
        Map<String, Object> sampleRow = preview.get(0);
        assertNotNull(sampleRow.get("order_id"));
        assertNotNull(sampleRow.get("store_id"));
        assertNotNull(sampleRow.get("pay_amt"));
        assertTrue(sampleRow.get("pay_amt") instanceof Number);

        // 查询 DLQ 死信队列：应隔离了 3 条 PENDING 记录
        List<Map<String, Object>> dlqPending = service.listDlqRecords("kafka_trade_events_to_ods", "PENDING", 50);
        assertEquals(3, dlqPending.size());

        // 修复其中 1 条死信消息并重放落仓
        Long firstDlqId = ((Number) dlqPending.get(0).get("id")).longValue();
        String fixedPayload = "{\"event_type\":\"ORDER_PAID\",\"order_id\":\"FIXED-ORD-999\",\"store_id\":\"S009\",\"channel\":\"IOS\",\"pay_amt\":520.0,\"pay_date\":\"2026-12-10\"}";
        Map<String, Object> replayRes = service.replayDlqRecords("kafka_trade_events_to_ods", List.of(firstDlqId), fixedPayload);
        assertEquals(1, ((Number) replayRes.get("replayedCount")).intValue());
        assertEquals(0, ((Number) replayRes.get("failedCount")).intValue());

        // 验证重放后 DuckDB ODS 已有 11 条且包含 FIXED-ORD-999
        List<Map<String, Object>> afterReplay = service.previewTargetTable("kafka_trade_events_to_ods", 30);
        assertEquals(11, afterReplay.size());
        assertTrue(afterReplay.stream().anyMatch(r -> "FIXED-ORD-999".equals(r.get("order_id"))));

        // 验证 DLQ 状态已更新（2 PENDING + 1 REPLAYED）
        assertEquals(2, service.listDlqRecords("kafka_trade_events_to_ods", "PENDING", 50).size());
        assertEquals(1, service.listDlqRecords("kafka_trade_events_to_ods", "REPLAYED", 50).size());

        // 清理已重放记录
        Map<String, Object> clearRes = service.clearDlqRecords("kafka_trade_events_to_ods", "REPLAYED");
        assertEquals(1, ((Number) clearRes.get("deletedCount")).intValue());
        assertEquals(0, service.listDlqRecords("kafka_trade_events_to_ods", "REPLAYED", 50).size());
    }

    @Test
    void testPrimaryKeyIdempotentUpsertAndDlqAlertPush() {
        List<Map<String, Object>> mappings = List.of(
                Map.of("jsonPath", "$.order_id", "targetCol", "order_id", "dataType", "VARCHAR", "required", true),
                Map.of("jsonPath", "$.pay_amt", "targetCol", "pay_amt", "dataType", "DOUBLE", "required", true),
                Map.of("jsonPath", "$.status", "targetCol", "status", "dataType", "VARCHAR", "required", false, "defaultValue", "PAID")
        );
        service.saveJob(Map.of(
                "jobCode", "kafka_upsert_orders",
                "jobName", "订单主键幂等流",
                "kafkaDsCode", "ds_kafka_demo",
                "topic", "ods_trade_upsert",
                "targetTable", "ods.ods_kafka_upsert_orders",
                "writeMode", "UPSERT",
                "primaryKeyCol", "order_id",
                "fieldMappings", mappings,
                "keepRawPayload", true,
                "dlqEnabled", true
        ));

        String upsertSql = KafkaJetStreamService.buildWriteSql("ods.ods_kafka_upsert_orders",
                List.of(new FieldExtractionRule("$.order_id", "order_id", "VARCHAR", true, null),
                        new FieldExtractionRule("$.pay_amt", "pay_amt", "DOUBLE", true, null)),
                true, "UPSERT", "order_id");
        assertTrue(upsertSql.contains("ON CONFLICT (order_id) DO UPDATE SET"));

        List<KafkaRecordEnvelope> batch1 = List.of(
                new KafkaRecordEnvelope("ods_trade_upsert", 0, 1, "ORD-1", "{\"order_id\":\"ORD-1\",\"pay_amt\":100.0,\"status\":\"INIT\"}"),
                new KafkaRecordEnvelope("ods_trade_upsert", 0, 2, "ORD-2", "{\"order_id\":\"ORD-2\",\"pay_amt\":200.0,\"status\":\"PAID\"}"),
                new KafkaRecordEnvelope("ods_trade_upsert", 0, 3, "ORD-1", "{\"order_id\":\"ORD-1\",\"pay_amt\":150.0,\"status\":\"PAID\"}"),
                new KafkaRecordEnvelope("ods_trade_upsert", 0, 4, "BAD-1", "{\"order_id\":\"ORD-BAD\",\"pay_amt\":\"NaN\"}")
        );
        Map<String, Object> r1 = service.processEnvelopeBatch("kafka_upsert_orders", batch1);
        assertEquals(2L, ((Number) r1.get("writtenRows")).longValue());
        assertEquals(1L, ((Number) r1.get("dlqRows")).longValue());

        List<Map<String, Object>> alerts = alertService.listAlertLogs(20);
        assertTrue(alerts.stream().anyMatch(a -> "KAFKA_DLQ".equals(a.get("source_type"))
                && "kafka_upsert_orders".equals(a.get("source_code"))));

        List<KafkaRecordEnvelope> batch2 = List.of(
                new KafkaRecordEnvelope("ods_trade_upsert", 0, 5, "ORD-2", "{\"order_id\":\"ORD-2\",\"pay_amt\":280.0,\"status\":\"REFUNDED\"}"),
                new KafkaRecordEnvelope("ods_trade_upsert", 0, 6, "ORD-3", "{\"order_id\":\"ORD-3\",\"pay_amt\":300.0,\"status\":\"PAID\"}")
        );
        service.processEnvelopeBatch("kafka_upsert_orders", batch2);

        List<Map<String, Object>> rows = service.previewTargetTable("kafka_upsert_orders", 20);
        assertEquals(3, rows.size());
        Map<String, Object> ord1 = rows.stream().filter(r -> "ORD-1".equals(r.get("order_id"))).findFirst().orElseThrow();
        Map<String, Object> ord2 = rows.stream().filter(r -> "ORD-2".equals(r.get("order_id"))).findFirst().orElseThrow();
        assertEquals(150.0, ((Number) ord1.get("pay_amt")).doubleValue(), 0.001);
        assertEquals(280.0, ((Number) ord2.get("pay_amt")).doubleValue(), 0.001);
        assertEquals("REFUNDED", ord2.get("status"));

        Long dlqId = ((Number) service.listDlqRecords("kafka_upsert_orders", "PENDING", 10).get(0).get("id")).longValue();
        Map<String, Object> replay = service.replayDlqRecords("kafka_upsert_orders", List.of(dlqId),
                "{\"order_id\":\"ORD-1\",\"pay_amt\":999.0,\"status\":\"FIXED\"}");
        assertEquals(1, ((Number) replay.get("replayedCount")).intValue());

        List<Map<String, Object>> rowsAfterReplay = service.previewTargetTable("kafka_upsert_orders", 20);
        assertEquals(3, rowsAfterReplay.size());
        Map<String, Object> ord1After = rowsAfterReplay.stream().filter(r -> "ORD-1".equals(r.get("order_id"))).findFirst().orElseThrow();
        assertEquals(999.0, ((Number) ord1After.get("pay_amt")).doubleValue(), 0.001);
        assertEquals("FIXED", ord1After.get("status"));
    }
}
