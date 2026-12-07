package com.minidmp.cluster;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hazelcast.cluster.Member;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.IExecutorService;
import com.minidmp.config.HazelcastConfig;
import com.minidmp.workflow.WorkflowDagEngine;
import org.springframework.stereotype.Component;

import java.io.Serializable;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;

@Component
public class DistributedTaskDispatcher {

    private final HazelcastInstance hazelcastInstance;
    private final ClusterMonitorService monitorService;
    private final ObjectMapper objectMapper;

    public DistributedTaskDispatcher(HazelcastInstance hazelcastInstance,
                                     ClusterMonitorService monitorService,
                                     ObjectMapper objectMapper) {
        this.hazelcastInstance = hazelcastInstance;
        this.monitorService = monitorService;
        this.objectMapper = objectMapper;
    }

    public record DispatchResult(String executedNodeId, String executedNode, String message) {}

    public DispatchResult dispatchDagNode(Map<String, Object> node, int depth) throws Exception {
        return dispatchDagNode(node, depth, null);
    }

    /**
     * 支持本地存储亲和调度：若传入 preferredNodeId 且该节点健康，则优先亲和派发至同一节点；否则按最低负载路由。
     */
    public DispatchResult dispatchDagNode(Map<String, Object> node, int depth, String preferredNodeId) throws Exception {
        Member target = monitorService.findHealthyMemberById(preferredNodeId)
                .orElseGet(monitorService::selectBestMember);
        String nodeId = target.getUuid().toString();
        String label = target.getAddress().getHost() + ":" + target.getAddress().getPort();

        if (target.localMember()) {
            monitorService.acquireLocalSlot();
            try {
                WorkflowDagEngine engine = SpringContextHolder.getBean(WorkflowDagEngine.class);
                return new DispatchResult(nodeId, label, engine.executeSingleNodeLocally(node, depth));
            } finally {
                monitorService.releaseLocalSlot();
            }
        }

        String payload = objectMapper.writeValueAsString(node);
        IExecutorService pool = hazelcastInstance.getExecutorService(HazelcastConfig.CLUSTER_WORKER_EXECUTOR);
        Future<String> future = pool.submitToMember(new RemoteDagCallable(payload, depth), target);
        return new DispatchResult(nodeId, label, future.get());
    }

    public static class RemoteDagCallable implements Callable<String>, Serializable {
        private static final long serialVersionUID = 1L;
        private final String payload;
        private final int depth;

        public RemoteDagCallable(String payload, int depth) {
            this.payload = payload;
            this.depth = depth;
        }

        @Override
        public String call() throws Exception {
            ClusterMonitorService monitor = SpringContextHolder.getBean(ClusterMonitorService.class);
            WorkflowDagEngine engine = SpringContextHolder.getBean(WorkflowDagEngine.class);
            ObjectMapper mapper = SpringContextHolder.getBean(ObjectMapper.class);
            monitor.acquireLocalSlot();
            try {
                Map<String, Object> node = mapper.readValue(payload, new TypeReference<>() {});
                return engine.executeSingleNodeLocally(node, depth);
            } finally {
                monitor.releaseLocalSlot();
            }
        }
    }
}
