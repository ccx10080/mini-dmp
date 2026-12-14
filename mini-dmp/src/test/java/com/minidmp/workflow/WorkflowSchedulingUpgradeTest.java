package com.minidmp.workflow;

import com.hazelcast.cluster.Address;
import com.hazelcast.cluster.Cluster;
import com.hazelcast.cluster.Member;
import com.hazelcast.collection.ISet;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleService;
import com.hazelcast.map.IMap;
import com.hazelcast.topic.ITopic;
import com.hazelcast.topic.Message;
import com.hazelcast.topic.MessageListener;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:dmp_wf_sched_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "mini-dmp.duckdb.db-path=/tmp/dmp_wf_sched_dw.duckdb",
        "mini-dmp.hazelcast.cluster-name=mini-dmp-wf-sched",
        "spring.main.allow-bean-definition-overriding=true"
})
@Import(WorkflowSchedulingUpgradeTest.NoSocketHazelcastConfig.class)
@TestExecutionListeners(listeners = {DependencyInjectionTestExecutionListener.class})
class WorkflowSchedulingUpgradeTest {

    @TestConfiguration
    static class NoSocketHazelcastConfig {
        @Bean(name = "hazelcastInstance")
        HazelcastInstance hazelcastInstance() {
            Map<String, IMap<?, ?>> maps = new ConcurrentHashMap<>();
            Map<String, ISet<?>> sets = new ConcurrentHashMap<>();
            Map<String, ITopic<?>> topics = new ConcurrentHashMap<>();
            UUID localUuid = UUID.randomUUID();
            Address localAddr;
            try {
                localAddr = new Address("127.0.0.1", 5701);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }

            Member localMember = (Member) Proxy.newProxyInstance(
                    Member.class.getClassLoader(),
                    new Class<?>[]{Member.class},
                    (p, m, a) -> switch (m.getName()) {
                        case "getUuid" -> localUuid;
                        case "getAddress" -> localAddr;
                        case "localMember" -> true;
                        case "toString" -> "LocalStubMember[127.0.0.1:5701]";
                        default -> null;
                    });

            Cluster cluster = (Cluster) Proxy.newProxyInstance(
                    Cluster.class.getClassLoader(),
                    new Class<?>[]{Cluster.class},
                    (p, m, a) -> switch (m.getName()) {
                        case "getLocalMember" -> localMember;
                        case "getMembers" -> Set.of(localMember);
                        default -> null;
                    });

            LifecycleService lifecycle = (LifecycleService) Proxy.newProxyInstance(
                    LifecycleService.class.getClassLoader(),
                    new Class<?>[]{LifecycleService.class},
                    (p, m, a) -> "isRunning".equals(m.getName()) ? true : null);

            return (HazelcastInstance) Proxy.newProxyInstance(
                    HazelcastInstance.class.getClassLoader(),
                    new Class<?>[]{HazelcastInstance.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getName" -> "test-wf-no-socket";
                        case "toString" -> "StubHazelcastInstance";
                        case "getCluster" -> cluster;
                        case "getLifecycleService" -> lifecycle;
                        case "getMap" -> maps.computeIfAbsent(String.valueOf(args[0]), k -> createStubIMap());
                        case "getSet" -> sets.computeIfAbsent(String.valueOf(args[0]), k -> createStubISet());
                        case "getTopic" -> topics.computeIfAbsent(String.valueOf(args[0]), k -> createStubITopic());
                        default -> {
                            if (method.getReturnType() == boolean.class) yield false;
                            if (method.getReturnType() == int.class) yield 0;
                            if (method.getReturnType() == long.class) yield 0L;
                            yield null;
                        }
                    });
        }

        private static IMap<?, ?> createStubIMap() {
            Map<Object, Object> backing = new ConcurrentHashMap<>();
            Set<Object> locks = ConcurrentHashMap.newKeySet();
            return (IMap<?, ?>) Proxy.newProxyInstance(
                    IMap.class.getClassLoader(),
                    new Class<?>[]{IMap.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "clear" -> { backing.clear(); yield null; }
                        case "get" -> backing.get(args[0]);
                        case "getOrDefault" -> backing.getOrDefault(args[0], args[1]);
                        case "put" -> backing.put(args[0], args[1]);
                        case "remove" -> backing.remove(args[0]);
                        case "size" -> backing.size();
                        case "isEmpty" -> backing.isEmpty();
                        case "containsKey" -> backing.containsKey(args[0]);
                        case "tryLock" -> locks.add(args[0]);
                        case "lock" -> { locks.add(args[0]); yield null; }
                        case "unlock" -> { locks.remove(args[0]); yield null; }
                        default -> {
                            if (method.getReturnType() == boolean.class) yield false;
                            if (method.getReturnType() == int.class) yield 0;
                            if (method.getReturnType() == long.class) yield 0L;
                            yield null;
                        }
                    });
        }

        private static ISet<?> createStubISet() {
            Set<Object> backing = ConcurrentHashMap.newKeySet();
            return (ISet<?>) Proxy.newProxyInstance(
                    ISet.class.getClassLoader(),
                    new Class<?>[]{ISet.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "add" -> backing.add(args[0]);
                        case "remove" -> backing.remove(args[0]);
                        case "contains" -> backing.contains(args[0]);
                        case "clear" -> { backing.clear(); yield null; }
                        case "size" -> backing.size();
                        case "isEmpty" -> backing.isEmpty();
                        default -> method.getReturnType() == boolean.class ? false : null;
                    });
        }

        @SuppressWarnings({"rawtypes", "unchecked"})
        private static ITopic<?> createStubITopic() {
            Map<UUID, MessageListener> listeners = new ConcurrentHashMap<>();
            return (ITopic<?>) Proxy.newProxyInstance(
                    ITopic.class.getClassLoader(),
                    new Class<?>[]{ITopic.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "addMessageListener" -> {
                            UUID id = UUID.randomUUID();
                            listeners.put(id, (MessageListener) args[0]);
                            yield id;
                        }
                        case "removeMessageListener" -> listeners.remove(args[0]) != null;
                        case "publish" -> {
                            Object payload = args[0];
                            Message msg = new Message("stub-topic", payload, System.currentTimeMillis(), null);
                            listeners.values().forEach(l -> l.onMessage(msg));
                            yield null;
                        }
                        default -> null;
                    });
        }
    }

    @Autowired
    private WorkflowDagEngine dagEngine;

    @Autowired
    private WorkflowDependencyService dependencyService;

    @Autowired
    private WaitingWorkflowRecoveryScheduler recoveryScheduler;

    @Autowired
    private JdbcTemplate metaJdbc;

    @Test
    void testAsyncRunRealtimeStateAndActiveStop() throws Exception {
        String code = "wf_test_stop_" + System.currentTimeMillis();
        dagEngine.saveWorkflow(Map.of(
                "workflowCode", code,
                "workflowName", "中断测试流水线",
                "maxRetries", 0,
                "dag", Map.of(
                        "nodes", List.of(
                                Map.of("id", "n1", "type", "DELAY", "title", "耗时节点1", "cfg", Map.of("delayMs", 6000)),
                                Map.of("id", "n2", "type", "DELAY", "title", "下游节点2", "cfg", Map.of("delayMs", 100))
                        ),
                        "edges", List.of(Map.of("from", "n1", "to", "n2"))
                )
        ));

        try {
            Map<String, Object> submitted = dagEngine.submitWorkflowAsync(code, "MANUAL", true);
            long instanceId = ((Number) submitted.get("instanceId")).longValue();
            assertEquals("RUNNING", submitted.get("status"));

            // 等待节点进入 RUNNING 状态并实时落库
            Thread.sleep(300);
            Map<String, Object> runningSnap = dagEngine.getInstance(instanceId);
            assertEquals("RUNNING", runningSnap.get("status"));

            // 发送主动停止信号（验证全集群 ITopic 广播与 Future 中断）
            dagEngine.stopInstance(instanceId);

            // 轮询等待状态收敛至 INTERRUPTED
            String finalStatus = waitUntilTerminal(instanceId, 5000);
            assertEquals("INTERRUPTED", finalStatus);

            Map<String, Object> finalInst = dagEngine.getInstance(instanceId);
            @SuppressWarnings("unchecked")
            Map<String, Map<String, Object>> nodeStates = (Map<String, Map<String, Object>>) finalInst.get("nodeStates");
            assertEquals("INTERRUPTED", nodeStates.get("n1").get("status"));
            assertEquals("INTERRUPTED", nodeStates.get("n2").get("status"));
        } finally {
            dagEngine.deleteWorkflow(code);
        }
    }

    @Test
    void testNodeLevelTimeout() {
        String code = "wf_test_timeout_" + System.currentTimeMillis();
        dagEngine.saveWorkflow(Map.of(
                "workflowCode", code,
                "workflowName", "节点超时测试流水线",
                "maxRetries", 0,
                "nodeTimeoutSec", 1,
                "dag", Map.of(
                        "nodes", List.of(
                                Map.of("id", "n1", "type", "DELAY", "title", "超时节点", "cfg", Map.of("delayMs", 4000))
                        ),
                        "edges", List.of()
                )
        ));

        try {
            Map<String, Object> res = dagEngine.executeWorkflow(code, "MANUAL", true);
            assertEquals("TIMEOUT", res.get("status"));
            @SuppressWarnings("unchecked")
            Map<String, Map<String, Object>> nodeStates = (Map<String, Map<String, Object>>) res.get("nodeStates");
            assertEquals("TIMEOUT", nodeStates.get("n1").get("status"));
        } finally {
            dagEngine.deleteWorkflow(code);
        }
    }

    @Test
    void testCrossWorkflowDependencyWaitingAndCompensationRecovery() throws Exception {
        long ts = System.currentTimeMillis();
        String upCode = "wf_dep_up_" + ts;
        String downCode = "wf_dep_down_" + ts;

        dagEngine.saveWorkflow(Map.of(
                "workflowCode", upCode,
                "workflowName", "上游工作流",
                "maxRetries", 0,
                "dag", Map.of(
                        "nodes", List.of(Map.of("id", "u1", "type", "DELAY", "title", "上游快节点", "cfg", Map.of("delayMs", 50))),
                        "edges", List.of()
                )
        ));
        dagEngine.saveWorkflow(Map.of(
                "workflowCode", downCode,
                "workflowName", "下游工作流",
                "maxRetries", 0,
                "dag", Map.of(
                        "nodes", List.of(Map.of("id", "d1", "type", "DELAY", "title", "下游快节点", "cfg", Map.of("delayMs", 50))),
                        "edges", List.of()
                )
        ));

        try {
            // 配置下游依赖上游（有效窗口 60 分钟）
            dependencyService.saveDependencies(downCode, List.of(
                    Map.of("upstreamType", "WORKFLOW", "upstreamCode", upCode, "windowMinutes", 60, "enabled", true)
            ));

            // 校验跨工作流循环依赖应被拒绝
            assertThrows(IllegalArgumentException.class, () ->
                    dependencyService.saveDependencies(upCode, List.of(
                            Map.of("upstreamType", "WORKFLOW", "upstreamCode", downCode, "windowMinutes", 60, "enabled", true)
                    )));

            // 1. 上游尚未运行，触发下游应进入 WAITING
            Map<String, Object> waitRes = dagEngine.executeWorkflow(downCode, "CRON");
            assertEquals("WAITING", waitRes.get("status"));
            long waitInstId = ((Number) waitRes.get("instanceId")).longValue();
            assertNotNull(waitRes.get("waitingReason"));

            // 扫描一次仍应保持 WAITING
            assertEquals(0, recoveryScheduler.scanOnce());
            assertEquals("WAITING", dagEngine.getInstance(waitInstId).get("status"));

            // 2. 运行上游工作流并成功
            Map<String, Object> upRes = dagEngine.executeWorkflow(upCode, "CRON");
            assertEquals("SUCCESS", upRes.get("status"));

            // 3. 触发补偿扫描，自动将 WAITING 实例拉起并执行成功
            int resumed = recoveryScheduler.scanOnce();
            assertTrue(resumed >= 1, "WAITING 实例应被补偿器唤醒");
            String finalStatus = waitUntilTerminal(waitInstId, 5000);
            assertEquals("SUCCESS", finalStatus);

            // 4. 清理上游成功记录后，测试人工取消 WAITING 与强制拉起
            metaJdbc.update("DELETE FROM dmp_workflow_instance WHERE workflow_code = ?", upCode);

            Map<String, Object> waitToStop = dagEngine.submitWorkflowAsync(downCode, "MANUAL", false);
            assertEquals("WAITING", waitToStop.get("status"));
            long stopId = ((Number) waitToStop.get("instanceId")).longValue();
            Map<String, Object> stopped = dagEngine.stopInstance(stopId);
            assertEquals("INTERRUPTED", stopped.get("status"));

            Map<String, Object> waitToForce = dagEngine.submitWorkflowAsync(downCode, "MANUAL", false);
            assertEquals("WAITING", waitToForce.get("status"));
            long forceId = ((Number) waitToForce.get("instanceId")).longValue();
            dagEngine.forceRunWaitingInstance(forceId);
            assertEquals("SUCCESS", waitUntilTerminal(forceId, 5000));
        } finally {
            dagEngine.deleteWorkflow(downCode);
            dagEngine.deleteWorkflow(upCode);
            metaJdbc.update("DELETE FROM dmp_workflow_instance WHERE workflow_code IN (?, ?)", upCode, downCode);
        }
    }

    private String waitUntilTerminal(long instanceId, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String st = String.valueOf(dagEngine.getInstance(instanceId).get("status"));
            if (!"RUNNING".equals(st) && !"WAITING".equals(st)) {
                return st;
            }
            Thread.sleep(100);
        }
        return String.valueOf(dagEngine.getInstance(instanceId).get("status"));
    }
}
