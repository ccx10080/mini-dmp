package com.minidmp.cluster;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hazelcast.cluster.Member;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.IExecutorService;
import com.minidmp.common.DmpExecutorPools;
import com.minidmp.config.HazelcastConfig;
import com.minidmp.workflow.WorkflowDagEngine;
import com.minidmp.workflow.WorkflowExecutionRegistry;
import org.springframework.stereotype.Component;

import java.io.Serializable;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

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
        return dispatchDagNode(node, depth, null, 0, null, null);
    }

    /**
     * 支持本地存储亲和调度：若传入 preferredNodeId 且该节点健康，则优先亲和派发至同一节点；否则按最低负载路由。
     */
    public DispatchResult dispatchDagNode(Map<String, Object> node, int depth, String preferredNodeId) throws Exception {
        return dispatchDagNode(node, depth, preferredNodeId, 0, null, null);
    }

    /**
     * 支持本地存储亲和调度、单节点超时强杀与运行中 Future 注册（供跨节点主动停止取消）。
     */
    public DispatchResult dispatchDagNode(Map<String, Object> node,
                                          int depth,
                                          String preferredNodeId,
                                          int timeoutSec,
                                          Consumer<Future<?>> onFutureCreated,
                                          Consumer<Future<?>> onFutureCompleted) throws Exception {
        Member target = monitorService.findHealthyMemberById(preferredNodeId)
                .orElseGet(monitorService::selectBestMember);
        String nodeId = target.getUuid().toString();
        String label = target.getAddress().getHost() + ":" + target.getAddress().getPort();

        Future<String> future;
        if (target.localMember()) {
            future = DmpExecutorPools.workflowNodePool().submit(() -> {
                monitorService.acquireLocalSlot();
                try {
                    WorkflowDagEngine engine = SpringContextHolder.getBean(WorkflowDagEngine.class);
                    return engine.executeSingleNodeLocally(node, depth);
                } finally {
                    monitorService.releaseLocalSlot();
                }
            });
        } else {
            String payload = objectMapper.writeValueAsString(node);
            IExecutorService pool = hazelcastInstance.getExecutorService(HazelcastConfig.CLUSTER_WORKER_EXECUTOR);
            future = pool.submitToMember(new RemoteDagCallable(payload, depth), target);
        }

        if (onFutureCreated != null) {
            onFutureCreated.accept(future);
        }
        try {
            String msg = timeoutSec > 0
                    ? future.get(timeoutSec, TimeUnit.SECONDS)
                    : future.get();
            return new DispatchResult(nodeId, label, msg);
        } catch (TimeoutException te) {
            future.cancel(true);
            throw new WorkflowExecutionRegistry.NodeTimeoutException("节点执行超时 (" + timeoutSec + "s)");
        } catch (CancellationException ce) {
            future.cancel(true);
            throw new WorkflowExecutionRegistry.WorkflowInterruptedException("节点任务已被主动中断");
        } catch (InterruptedException ie) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new WorkflowExecutionRegistry.WorkflowInterruptedException("节点任务执行被中断");
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause();
            if (cause instanceof Exception ex) {
                throw ex;
            }
            throw new RuntimeException(cause == null ? "节点执行异常" : cause.getMessage(), cause);
        } finally {
            if (onFutureCompleted != null) {
                onFutureCompleted.accept(future);
            }
        }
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
