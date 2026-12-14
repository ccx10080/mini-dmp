package com.minidmp.etl;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.minidmp.config.DuckDbConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 流批一体引擎 Phase 1 集成测试：
 * 1. 验证统一数据帧（DataBatch + RowKind）与 CDC_INPUT -> FILTER_ROWS -> FORMULA -> TABLE_OUTPUT 全链路
 *    含同主键因果序 INSERT -> UPDATE_AFTER -> DELETE 与墓碑记录安全透传
 * 2. 验证 BoundedChannel 有界背压队列在慢消费者场景下的队列深度上限约束与零丢数
 * 3. 验证 CDC_INPUT 复用 CdcEngineService（ORACLE_SIMULATOR）与字段推导、步骤预览闭环
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:dmp_unified_etl_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "mini-dmp.duckdb.db-path=/tmp/dmp_unified_etl_dw.duckdb",
        "mini-dmp.hazelcast.cluster-name=mini-dmp-unified-etl",
        "spring.main.allow-bean-definition-overriding=true"
})
@Import(UnifiedStreamBatchEngineTest.NoSocketHazelcastConfig.class)
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class})
class UnifiedStreamBatchEngineTest {

    @TestConfiguration
    static class NoSocketHazelcastConfig {
        @Bean(name = "hazelcastInstance")
        HazelcastInstance hazelcastInstance() {
            Map<String, IMap<?, ?>> maps = new ConcurrentHashMap<>();
            return (HazelcastInstance) Proxy.newProxyInstance(
                    HazelcastInstance.class.getClassLoader(),
                    new Class<?>[]{HazelcastInstance.class},
                    (proxy, method, args) -> {
                        if ("getName".equals(method.getName())) return "test-no-socket";
                        if ("toString".equals(method.getName())) return "StubHazelcastInstance";
                        if ("getMap".equals(method.getName()) && args != null && args.length == 1) {
                            return maps.computeIfAbsent(String.valueOf(args[0]), k -> createStubIMap());
                        }
                        if (method.getReturnType() == boolean.class) return false;
                        if (method.getReturnType() == int.class) return 0;
                        if (method.getReturnType() == long.class) return 0L;
                        return null;
                    }
            );
        }

        private static IMap<?, ?> createStubIMap() {
            Map<Object, Object> backing = new ConcurrentHashMap<>();
            return (IMap<?, ?>) Proxy.newProxyInstance(
                    IMap.class.getClassLoader(),
                    new Class<?>[]{IMap.class},
                    (proxy, method, args) -> {
                        String name = method.getName();
                        if ("clear".equals(name)) { backing.clear(); return null; }
                        if ("get".equals(name) && args != null && args.length == 1) return backing.get(args[0]);
                        if ("put".equals(name) && args != null && args.length >= 2) return backing.put(args[0], args[1]);
                        if ("remove".equals(name) && args != null && args.length == 1) return backing.remove(args[0]);
                        if ("size".equals(name)) return backing.size();
                        if ("isEmpty".equals(name)) return backing.isEmpty();
                        if ("containsKey".equals(name) && args != null && args.length == 1) return backing.containsKey(args[0]);
                        if (method.getReturnType() == boolean.class) return false;
                        if (method.getReturnType() == int.class) return 0;
                        if (method.getReturnType() == long.class) return 0L;
                        return null;
                    }
            );
        }
    }

    @Autowired
    private EtlStreamEngine etlStreamEngine;

    @Autowired
    private EtlFieldPropagator etlFieldPropagator;

    @Autowired
    private EtlTransformService etlTransformService;

    @Autowired
    private EtlCheckpointService etlCheckpointService;

    @Autowired
    private DuckDbConfig duckDbConfig;

    @Test
    @SuppressWarnings("unchecked")
    void testCdcInputChangelogPipelineWithCausalUpsertAndDelete() throws Exception {
        String targetTable = "ods.test_unified_cdc_orders";
        try (Connection conn = duckDbConfig.openConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE SCHEMA IF NOT EXISTS ods");
            st.execute("DROP TABLE IF EXISTS " + targetTable);
        }

        // 构造混合 INSERT / UPDATE_AFTER / DELETE 的 CDC 事件流（含同主键因果序与不满足过滤条件的记录）
        List<Map<String, Object>> mockEvents = List.of(
                Map.of("opType", "INSERT", "offsetPos", "binlog.000001:101",
                        "row", Map.of("order_id", "ORD-1", "channel_code", "APP", "pay_amt", 100.0)),
                Map.of("opType", "INSERT", "offsetPos", "binlog.000001:102",
                        "row", Map.of("order_id", "ORD-2", "channel_code", "WEB", "pay_amt", 200.0)),
                Map.of("opType", "INSERT", "offsetPos", "binlog.000001:103",
                        "row", Map.of("order_id", "ORD-LOW", "channel_code", "APP", "pay_amt", 0.0)),
                // 更新 ORD-1 金额：100 -> 250
                Map.of("opType", "UPDATE", "offsetPos", "binlog.000001:104",
                        "row", Map.of("order_id", "ORD-1", "channel_code", "APP", "pay_amt", 250.0)),
                // 删除 ORD-2（最小行镜像，仅携带主键 order_id，不含 pay_amt）
                Map.of("opType", "DELETE", "offsetPos", "binlog.000001:105",
                        "row", Map.of("order_id", "ORD-2"))
        );

        Map<String, Object> graph = new LinkedHashMap<>();
        graph.put("channelCapacity", 4);
        graph.put("nodes", List.of(
                Map.of("id", "src", "type", "CDC_INPUT", "title", "订单 CDC 流",
                        "cfg", Map.of("primaryKeyCol", "order_id", "mockEvents", mockEvents)),
                Map.of("id", "flt", "type", "FILTER_ROWS", "title", "过滤有效金额",
                        "cfg", Map.of("logic", "AND", "conditions", List.of(
                                Map.of("field", "pay_amt", "op", ">", "value", "0")
                        ))),
                Map.of("id", "fm", "type", "FORMULA", "title", "计算税后净额",
                        "cfg", Map.of("formulas", List.of(
                                Map.of("targetField", "net_amt", "op", "MUL", "fieldA", "pay_amt", "param", "0.9")
                        ))),
                Map.of("id", "sink", "type", "TABLE_OUTPUT", "title", "写目标镜像表",
                        "cfg", Map.of(
                                "datasourceCode", "ds_local_duckdb",
                                "targetTable", targetTable,
                                "writeMode", "UPSERT",
                                "primaryKeyCol", "order_id"
                        ))
        ));
        graph.put("edges", List.of(
                Map.of("from", "src", "to", "flt", "hopType", "MAIN"),
                Map.of("from", "flt", "to", "fm", "hopType", "TRUE"),
                Map.of("from", "fm", "to", "sink", "hopType", "MAIN")
        ));

        EtlStreamEngine.ExecutionOutcome out = etlStreamEngine.execute(graph, 2, 0, 0, 100, 100.0);
        assertEquals("SUCCESS", out.status(), "执行失败: " + out.message());
        assertEquals(5L, out.totalReadRows());
        assertEquals("UNIFIED_STREAM_BATCH", out.runtimeStats().get("engineMode"));
        assertEquals("binlog.000001:105", out.runtimeStats().get("lastCheckpointOffset"));

        Map<String, Object> changelog = (Map<String, Object>) out.runtimeStats().get("changelogCounts");
        assertEquals(3L, ((Number) changelog.get("insert")).longValue());
        assertEquals(1L, ((Number) changelog.get("update")).longValue());
        assertEquals(1L, ((Number) changelog.get("delete")).longValue());

        // 核验 DuckDB 目标表最终结果：仅剩 ORD-1（pay_amt=250.0, net_amt=225.0），ORD-2 已被 DELETE，ORD-LOW 已被过滤
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection conn = duckDbConfig.openConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT order_id, pay_amt, net_amt FROM " + targetTable + " ORDER BY order_id")) {
            while (rs.next()) {
                rows.add(Map.of(
                        "order_id", rs.getString("order_id"),
                        "pay_amt", rs.getDouble("pay_amt"),
                        "net_amt", rs.getDouble("net_amt")
                ));
            }
        }
        assertEquals(1, rows.size(), "最终应仅剩 ORD-1，实际: " + rows);
        assertEquals("ORD-1", rows.get(0).get("order_id"));
        assertEquals(250.0, (Double) rows.get(0).get("pay_amt"), 0.01);
        assertEquals(225.0, (Double) rows.get(0).get("net_amt"), 0.01);
    }

    @Test
    @SuppressWarnings("unchecked")
    void testBoundedChannelBackpressureAndZeroDataLoss() throws Exception {
        String srcTable = "ods.test_bp_source";
        String dstTable = "ods.test_bp_target";
        try (Connection conn = duckDbConfig.openConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE SCHEMA IF NOT EXISTS ods");
            st.execute("CREATE OR REPLACE TABLE " + srcTable + " (id BIGINT, val VARCHAR)");
            for (int i = 1; i <= 30; i++) {
                st.execute("INSERT INTO " + srcTable + " VALUES (" + i + ", 'row_" + i + "')");
            }
            st.execute("DROP TABLE IF EXISTS " + dstTable);
        }

        // 30 行数据，batchSize=5 共 6 批；channelCapacity=2 且消费侧每批延迟 25ms，必然触发背压且峰值深度 <= 2
        Map<String, Object> graph = new LinkedHashMap<>();
        graph.put("channelCapacity", 2);
        graph.put("consumerDelayMs", 25);
        graph.put("nodes", List.of(
                Map.of("id", "in1", "type", "TABLE_INPUT", "title", "批量读表",
                        "cfg", Map.of("datasourceCode", "ds_local_duckdb", "tableName", srcTable)),
                Map.of("id", "out1", "type", "TABLE_OUTPUT", "title", "批量写表",
                        "cfg", Map.of("datasourceCode", "ds_local_duckdb", "targetTable", dstTable, "writeMode", "FULL"))
        ));
        graph.put("edges", List.of(
                Map.of("from", "in1", "to", "out1", "hopType", "MAIN")
        ));

        EtlStreamEngine.ExecutionOutcome out = etlStreamEngine.execute(graph, 5, 0, 0, 100, 100.0);
        assertEquals("SUCCESS", out.status(), "执行失败: " + out.message());
        assertEquals(30L, out.totalReadRows());
        assertEquals(30L, out.totalWrittenRows());

        List<Map<String, Object>> channels = (List<Map<String, Object>>) out.runtimeStats().get("channels");
        assertNotNull(channels);
        assertEquals(1, channels.size());
        Map<String, Object> ch = channels.get(0);
        assertEquals(2, ((Number) ch.get("capacity")).intValue());
        assertTrue(((Number) ch.get("peakDepth")).intValue() <= 2, "有界队列峰值深度不应超过容量 2");
        assertEquals(6L, ((Number) ch.get("enqueuedBatches")).longValue());
        assertEquals(6L, ((Number) ch.get("dequeuedBatches")).longValue());
        assertTrue(((Number) ch.get("backpressureEvents")).longValue() > 0, "慢消费者场景应触发背压阻塞事件");

        try (Connection conn = duckDbConfig.openConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + dstTable)) {
            assertTrue(rs.next());
            assertEquals(30L, rs.getLong(1));
        }
    }

    @Test
    void testCdcInputReusesCdcEngineSimulatorAndFieldPropagation() {
        Map<String, Object> graph = Map.of(
                "nodes", List.of(
                        Map.of("id", "cdc1", "type", "CDC_INPUT", "title", "Oracle 模拟流",
                                "cfg", Map.of(
                                        "sourceType", "ORACLE_SIMULATOR",
                                        "primaryKeyCol", "order_id",
                                        "maxPollBatches", 2
                                )),
                        Map.of("id", "out1", "type", "TABLE_OUTPUT", "title", "目标表",
                                "cfg", Map.of(
                                        "datasourceCode", "ds_local_duckdb",
                                        "targetTable", "ods.test_cdc_sim_etl_out",
                                        "writeMode", "UPSERT",
                                        "primaryKeyCol", "order_id"
                                ))
                ),
                "edges", List.of(Map.of("from", "cdc1", "to", "out1", "hopType", "MAIN"))
        );

        // 1. 字段推导能识别 CDC_INPUT 输出列
        Map<String, EtlModels.NodeSchema> schemas = etlFieldPropagator.inferGraphSchema(graph);
        assertTrue(schemas.get("cdc1").outputFields().stream().anyMatch(f -> "order_id".equals(f.name())));

        // 2. 步骤预览能看到 _row_kind 标识
        EtlModels.PreviewResult preview = etlStreamEngine.previewStep(graph, "cdc1", 10);
        assertTrue(preview.totalPreviewed() > 0);
        assertTrue(preview.columns().contains("_row_kind"));

        // 3. 执行流式拉取 + 写入
        EtlStreamEngine.ExecutionOutcome outcome = etlStreamEngine.execute(graph, 50, 0, 0, 100, 100.0);
        assertEquals("SUCCESS", outcome.status(), "执行失败: " + outcome.message());
        assertTrue(outcome.totalReadRows() >= 4, "2 轮模拟器应至少产生 4 条事件");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testKafkaInputTimedMicroBatchFlushAndCheckpointResume() throws Exception {
        String targetTable = "ods.test_kafka_microbatch_out";
        String transformCode = "etl_test_kafka_cp";
        etlCheckpointService.resetCheckpoint(transformCode);
        try (Connection conn = duckDbConfig.openConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE SCHEMA IF NOT EXISTS ods");
            st.execute("DROP TABLE IF EXISTS " + targetTable);
        }

        List<String> mockMessages = List.of(
                "{\"_op\":\"INSERT\",\"order_id\":\"K-1\",\"pay_amt\":100.0}",
                "{\"_op\":\"INSERT\",\"order_id\":\"K-2\",\"pay_amt\":200.0}",
                "{\"_op\":\"UPDATE\",\"order_id\":\"K-1\",\"pay_amt\":320.0}",
                "{\"_op\":\"DELETE\",\"order_id\":\"K-2\"}"
        );

        // batchSize=100 远大于消息数 4，但 producerDelayMs=60ms 且 flushIntervalMs=80ms，应由时间窗口触发多次定时攒批刷盘
        Map<String, Object> graph = new LinkedHashMap<>();
        graph.put("channelCapacity", 8);
        graph.put("flushIntervalMs", 80);
        graph.put("nodes", List.of(
                Map.of("id", "kfk1", "type", "KAFKA_INPUT", "title", "Kafka 订单流",
                        "cfg", Map.of(
                                "topic", "ods_orders_topic",
                                "sourceMode", "SIMULATOR",
                                "emitChunkSize", 1,
                                "producerDelayMs", 60,
                                "mockMessages", mockMessages
                        )),
                Map.of("id", "sink1", "type", "TABLE_OUTPUT", "title", "目标镜像表",
                        "cfg", Map.of(
                                "datasourceCode", "ds_local_duckdb",
                                "targetTable", targetTable,
                                "writeMode", "UPSERT",
                                "primaryKeyCol", "order_id"
                        ))
        ));
        graph.put("edges", List.of(Map.of("from", "kfk1", "to", "sink1", "hopType", "MAIN")));

        // 1. 字段推导支持 KAFKA_INPUT
        Map<String, EtlModels.NodeSchema> schemas = etlFieldPropagator.inferGraphSchema(graph);
        assertTrue(schemas.get("kfk1").outputFields().stream().anyMatch(f -> "order_id".equals(f.name())));

        // 2. 带 Checkpoint 执行 + 定时攒批验证
        EtlStreamEngine.ExecutionOutcome out = etlStreamEngine.executeWithCheckpoint(transformCode, graph, 100, 0, 0, 100, 100.0);
        assertEquals("SUCCESS", out.status(), "执行失败: " + out.message());
        assertEquals(4L, out.totalReadRows());
        assertEquals(Boolean.TRUE, out.runtimeStats().get("checkpointPersisted"));
        assertTrue(((Number) out.runtimeStats().get("timeTriggeredFlushes")).longValue() >= 1,
                "应至少触发 1 次时间窗口攒批刷盘，实际 runtimeStats=" + out.runtimeStats());
        assertEquals("ods_orders_topic:0:4", etlCheckpointService.getCheckpointOffset(transformCode, "kfk1"));

        // 3. 验证最终目标表状态：K-1 已更新为 320.0，K-2 已被删除
        try (Connection conn = duckDbConfig.openConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT order_id, pay_amt FROM " + targetTable)) {
            assertTrue(rs.next());
            assertEquals("K-1", rs.getString("order_id"));
            assertEquals(320.0, rs.getDouble("pay_amt"), 0.01);
            assertFalse(rs.next());
        }

        // 4. 第二次执行（SIMULATOR 模式无 mockMessages）：应从 Checkpoint 位点 4 续传到 9
        Map<String, Object> resumeGraph = new LinkedHashMap<>();
        resumeGraph.put("flushIntervalMs", 100);
        resumeGraph.put("nodes", List.of(
                Map.of("id", "kfk1", "type", "KAFKA_INPUT", "title", "Kafka 断点续传",
                        "cfg", Map.of("topic", "ods_orders_topic", "sourceMode", "SIMULATOR", "simBatchSize", 5)),
                Map.of("id", "sink1", "type", "TABLE_OUTPUT", "title", "目标镜像表",
                        "cfg", Map.of("datasourceCode", "ds_local_duckdb", "targetTable", targetTable, "writeMode", "UPSERT", "primaryKeyCol", "order_id"))
        ));
        resumeGraph.put("edges", List.of(Map.of("from", "kfk1", "to", "sink1", "hopType", "MAIN")));
        EtlStreamEngine.ExecutionOutcome out2 = etlStreamEngine.executeWithCheckpoint(transformCode, resumeGraph, 50, 0, 0, 100, 100.0);
        assertEquals("SUCCESS", out2.status(), "续传执行失败: " + out2.message());
        assertEquals("ods_orders_topic:0:9", etlCheckpointService.getCheckpointOffset(transformCode, "kfk1"));

        // 5. 重置 Checkpoint 后位点清空
        etlCheckpointService.resetCheckpoint(transformCode);
        assertEquals("", etlCheckpointService.getCheckpointOffset(transformCode, "kfk1"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void testLongRunningStreamingTransformLifecycle() throws Exception {
        String transformCode = "etl_long_stream_demo";
        etlCheckpointService.resetCheckpoint(transformCode);

        Map<String, Object> graph = Map.of(
                "nodes", List.of(
                        Map.of("id", "k1", "type", "KAFKA_INPUT", "title", "实时 Kafka 流",
                                "cfg", Map.of("topic", "live_orders", "sourceMode", "SIMULATOR", "simBatchSize", 3)),
                        Map.of("id", "o1", "type", "TABLE_OUTPUT", "title", "实时写入 DuckDB",
                                "cfg", Map.of("datasourceCode", "ds_local_duckdb", "targetTable", "ods.test_live_stream_out", "writeMode", "UPSERT", "primaryKeyCol", "order_id"))
                ),
                "edges", List.of(Map.of("from", "k1", "to", "o1", "hopType", "MAIN"))
        );
        etlTransformService.saveTransform(Map.of(
                "transformCode", transformCode,
                "transformName", "长驻流式测试作业",
                "graph", graph,
                "batchSize", 100,
                "flushIntervalMs", 150,
                "channelCapacity", 8
        ));

        Map<String, Object> started = etlTransformService.startStreamingTransform(transformCode, Map.of(
                "flushIntervalMs", 150,
                "pollIntervalMs", 200,
                "channelCapacity", 8
        ));
        assertEquals("RUNNING", started.get("status"));

        // 等待至少完成 2 轮后台微批推进
        long deadline = System.currentTimeMillis() + 5000;
        Map<String, Object> status = started;
        while (System.currentTimeMillis() < deadline) {
            status = etlTransformService.getStreamingStatus(transformCode);
            if (((Number) status.get("ticks")).longValue() >= 2) {
                break;
            }
            Thread.sleep(100);
        }
        assertTrue(((Number) status.get("ticks")).longValue() >= 2, "后台长驻流作业应至少推进 2 轮，实际: " + status);
        assertTrue(((Number) status.get("totalReadRows")).longValue() >= 6, "累计读取行数应 >= 6");
        assertFalse(String.valueOf(status.get("lastCheckpointOffset")).isBlank(), "应持久化推进 Checkpoint 位点");

        Map<String, Object> stopped = etlTransformService.stopStreamingTransform(transformCode);
        assertEquals("STOPPED", stopped.get("status"));
        List<Map<String, Object>> cps = etlTransformService.listCheckpoints(transformCode);
        assertFalse(cps.isEmpty());
        assertEquals("PAUSED", cps.get(0).get("status"));
    }
}
