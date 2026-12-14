package com.minidmp.workflow;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.topic.ITopic;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 工作流运行态句柄注册中心与跨节点中断广播器：
 * - 本地维护每个 RUNNING 实例的活跃 Future 集合与超时定时器
 * - 通过 Hazelcast ITopic 在集群内广播主动停止/超时信号，任意节点收到停止请求均可精准中断执行节点
 */
@Component
public class WorkflowExecutionRegistry {

    private static final Logger log = LoggerFactory.getLogger(WorkflowExecutionRegistry.class);
    public static final String CANCEL_TOPIC = "dmp-workflow-cancel-topic";

    public static class NodeTimeoutException extends RuntimeException {
        public NodeTimeoutException(String message) {
            super(message);
        }
    }

    public static class WorkflowInterruptedException extends RuntimeException {
        public WorkflowInterruptedException(String message) {
            super(message);
        }
    }

    public static class ExecutionHandle {
        public final long instanceId;
        public final AtomicBoolean cancelled = new AtomicBoolean(false);
        public final AtomicBoolean timedOut = new AtomicBoolean(false);
        public final Set<Future<?>> activeFutures = ConcurrentHashMap.newKeySet();
        public volatile ScheduledFuture<?> wfTimeoutTask;

        public ExecutionHandle(long instanceId) {
            this.instanceId = instanceId;
        }

        public boolean isStopped() {
            return cancelled.get() || timedOut.get();
        }

        public void trackFuture(Future<?> f) {
            if (f == null) return;
            activeFutures.add(f);
            if (isStopped()) {
                f.cancel(true);
            }
        }

        public void untrackFuture(Future<?> f) {
            if (f != null) {
                activeFutures.remove(f);
            }
        }
    }

    private final ConcurrentHashMap<Long, ExecutionHandle> localHandles = new ConcurrentHashMap<>();
    private final ITopic<String> cancelTopic;
    private final UUID listenerId;

    public WorkflowExecutionRegistry(HazelcastInstance hazelcastInstance) {
        this.cancelTopic = hazelcastInstance.getTopic(CANCEL_TOPIC);
        this.listenerId = this.cancelTopic.addMessageListener(msg -> {
            String payload = msg.getMessageObject();
            if (payload == null || payload.isBlank()) return;
            try {
                String[] parts = payload.split(":");
                long instanceId = Long.parseLong(parts[0]);
                boolean isTimeout = parts.length > 1 && "TIMEOUT".equalsIgnoreCase(parts[1]);
                abortLocally(instanceId, isTimeout);
            } catch (Exception e) {
                log.warn("Invalid cancel topic payload [{}]: {}", payload, e.getMessage());
            }
        });
    }

    public ExecutionHandle register(long instanceId) {
        ExecutionHandle handle = new ExecutionHandle(instanceId);
        localHandles.put(instanceId, handle);
        return handle;
    }

    public void unregister(long instanceId) {
        ExecutionHandle handle = localHandles.remove(instanceId);
        if (handle != null && handle.wfTimeoutTask != null) {
            handle.wfTimeoutTask.cancel(false);
        }
    }

    public boolean isRunningLocally(long instanceId) {
        return localHandles.containsKey(instanceId);
    }

    /**
     * 集群内任意节点调用：广播停止/超时信号，并在本机立即尝试中断（降低本地延迟）。
     */
    public void broadcastStop(long instanceId, boolean isTimeout) {
        abortLocally(instanceId, isTimeout);
        try {
            cancelTopic.publish(instanceId + ":" + (isTimeout ? "TIMEOUT" : "INTERRUPTED"));
        } catch (Exception e) {
            log.warn("Failed to publish workflow cancel broadcast for instance {}: {}", instanceId, e.getMessage());
        }
    }

    private void abortLocally(long instanceId, boolean isTimeout) {
        ExecutionHandle handle = localHandles.get(instanceId);
        if (handle == null) {
            return;
        }
        if (isTimeout) {
            handle.timedOut.set(true);
        } else {
            handle.cancelled.set(true);
        }
        for (Future<?> f : handle.activeFutures) {
            try {
                f.cancel(true);
            } catch (Exception ignored) {
            }
        }
    }

    @PreDestroy
    public void cleanup() {
        try {
            cancelTopic.removeMessageListener(listenerId);
        } catch (Exception ignored) {
        }
        for (ExecutionHandle h : localHandles.values()) {
            if (h.wfTimeoutTask != null) {
                h.wfTimeoutTask.cancel(false);
            }
            for (Future<?> f : h.activeFutures) {
                try {
                    f.cancel(true);
                } catch (Exception ignored) {
                }
            }
        }
        localHandles.clear();
    }
}
