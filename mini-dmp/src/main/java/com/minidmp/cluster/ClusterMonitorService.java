package com.minidmp.cluster;

import com.hazelcast.cluster.Member;
import com.hazelcast.collection.ISet;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.minidmp.common.DmpExecutorPools;
import com.minidmp.config.HazelcastConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 集群节点监控与负载保护核心服务：
 * 1. 每 5 秒采集本机 CPU / JVM 堆内存 / 并发槽位 / 实时采集吞吐，写入 Hazelcast IMap（20s TTL 自动剔除失联节点）
 * 2. 提供资源水位过载保护（CPU/Heap/Slot 阈值与手动排空维护 DRAINING）
 * 3. 提供最低负载健康节点路由（selectBestMember）与源库全局并发控制（acquireSourceSlot）
 */
@Service
public class ClusterMonitorService {

    private static final Logger log = LoggerFactory.getLogger(ClusterMonitorService.class);

    private final HazelcastInstance hazelcastInstance;
    private final long startedAt = System.currentTimeMillis();

    @Value("${server.port:8090}")
    private int httpPort;

    private volatile double cpuThresholdPct;
    private volatile double heapThresholdPct;
    private volatile int maxSlots;

    private final AtomicInteger activeSlots = new AtomicInteger(0);
    private final AtomicLong totalExecutedTasks = new AtomicLong(0);
    private final AtomicLong windowRows = new AtomicLong(0);
    private final AtomicLong windowBytes = new AtomicLong(0);
    private volatile long lastWindowTs = System.currentTimeMillis();
    private volatile long lastRowsPerSec = 0;
    private volatile long lastBytesPerSec = 0;

    public ClusterMonitorService(
            HazelcastInstance hazelcastInstance,
            @Value("${mini-dmp.cluster.cpu-threshold-pct:85.0}") double cpuThresholdPct,
            @Value("${mini-dmp.cluster.heap-threshold-pct:80.0}") double heapThresholdPct,
            @Value("${mini-dmp.cluster.max-slots:8}") int maxSlots) {
        this.hazelcastInstance = hazelcastInstance;
        this.cpuThresholdPct = cpuThresholdPct;
        this.heapThresholdPct = heapThresholdPct;
        this.maxSlots = Math.max(1, maxSlots);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        reportHeartbeat();
    }

    @Scheduled(fixedRate = 5000)
    public void reportHeartbeat() {
        try {
            if (!hazelcastInstance.getLifecycleService().isRunning()) {
                return;
            }
            ClusterNodeMetrics m = collectLocalMetrics();
            metricsMap().put(m.getNodeId(), m);
        } catch (Exception e) {
            log.debug("Heartbeat report skipped: {}", e.getMessage());
        }
    }

    public String localNodeId() {
        return hazelcastInstance.getCluster().getLocalMember().getUuid().toString();
    }

    public String localNodeLabel() {
        Member local = hazelcastInstance.getCluster().getLocalMember();
        return local.getAddress().getHost() + ":" + local.getAddress().getPort();
    }

    public int clusterSize() {
        return hazelcastInstance.getCluster().getMembers().size();
    }

    public void acquireLocalSlot() {
        activeSlots.incrementAndGet();
        totalExecutedTasks.incrementAndGet();
        reportHeartbeat();
    }

    public void releaseLocalSlot() {
        activeSlots.updateAndGet(v -> Math.max(0, v - 1));
        reportHeartbeat();
    }

    public void recordThroughput(long rows, long bytes) {
        if (rows > 0) windowRows.addAndGet(rows);
        if (bytes > 0) windowBytes.addAndGet(bytes);
    }

    /**
     * 源库全局并发控制：跨集群限制同一数据源同时执行的分片数，防止打垮上游业务库连接池。
     */
    public boolean tryAcquireSourceSlot(String sourceDsCode, int maxConcurrent) {
        if (sourceDsCode == null || sourceDsCode.isBlank() || maxConcurrent <= 0) {
            return true;
        }
        IMap<String, Integer> map = hazelcastInstance.getMap(HazelcastConfig.CLUSTER_SOURCE_CONCURRENCY);
        map.lock(sourceDsCode);
        try {
            int curr = map.getOrDefault(sourceDsCode, 0);
            if (curr >= maxConcurrent) {
                return false;
            }
            map.put(sourceDsCode, curr + 1);
            return true;
        } finally {
            map.unlock(sourceDsCode);
        }
    }

    public void releaseSourceSlot(String sourceDsCode) {
        if (sourceDsCode == null || sourceDsCode.isBlank()) {
            return;
        }
        IMap<String, Integer> map = hazelcastInstance.getMap(HazelcastConfig.CLUSTER_SOURCE_CONCURRENCY);
        map.lock(sourceDsCode);
        try {
            int curr = map.getOrDefault(sourceDsCode, 0);
            if (curr <= 1) {
                map.remove(sourceDsCode);
            } else {
                map.put(sourceDsCode, curr - 1);
            }
        } finally {
            map.unlock(sourceDsCode);
        }
    }

    public java.util.Optional<Member> findHealthyMemberById(String nodeId) {
        if (nodeId == null || nodeId.isBlank() || isDraining(nodeId)) {
            return java.util.Optional.empty();
        }
        IMap<String, ClusterNodeMetrics> map = metricsMap();
        for (Member member : hazelcastInstance.getCluster().getMembers()) {
            if (member.getUuid().toString().equals(nodeId)) {
                ClusterNodeMetrics m = map.get(nodeId);
                if (m == null || "HEALTHY".equals(m.getStatus())) {
                    return java.util.Optional.of(member);
                }
            }
        }
        return java.util.Optional.empty();
    }

    /**
     * 负载感知节点选择：过滤 DRAINING 与 OVERLOADED 节点，返回综合负载分最低的健康节点。
     */
    public Member selectBestMember() {
        Set<Member> members = hazelcastInstance.getCluster().getMembers();
        if (members.size() <= 1) {
            Member local = hazelcastInstance.getCluster().getLocalMember();
            if (isDraining(local.getUuid().toString())) {
                throw new IllegalStateException("当前唯一节点处于排空维护状态（DRAINING），暂停接收新任务");
            }
            return local;
        }

        IMap<String, ClusterNodeMetrics> map = metricsMap();
        List<Member> healthy = new ArrayList<>();
        for (Member member : members) {
            String id = member.getUuid().toString();
            if (isDraining(id)) continue;
            ClusterNodeMetrics m = map.get(id);
            if (m == null || "HEALTHY".equals(m.getStatus())) {
                healthy.add(member);
            }
        }

        if (healthy.isEmpty()) {
            throw new IllegalStateException("集群所有节点均处于过载保护或排空维护状态，已触发保护拒绝派发");
        }

        healthy.sort(Comparator.comparingDouble(mem -> {
            ClusterNodeMetrics m = map.get(mem.getUuid().toString());
            return m == null ? 50.0 : m.loadScore();
        }));
        return healthy.get(0);
    }

    public void setNodeDraining(String nodeId, boolean draining) {
        ISet<String> drainingSet = hazelcastInstance.getSet(HazelcastConfig.CLUSTER_DRAINING_NODES);
        if (draining) {
            drainingSet.add(nodeId);
        } else {
            drainingSet.remove(nodeId);
        }
        if (localNodeId().equals(nodeId)) {
            reportHeartbeat();
        } else {
            ClusterNodeMetrics remote = metricsMap().get(nodeId);
            if (remote != null) {
                remote.setStatus(draining ? "DRAINING" : "HEALTHY");
                remote.setOverloadReason(draining ? "手动排空维护" : "");
                metricsMap().put(nodeId, remote);
            }
        }
    }

    public boolean isDraining(String nodeId) {
        return hazelcastInstance.getSet(HazelcastConfig.CLUSTER_DRAINING_NODES).contains(nodeId);
    }

    public Map<String, Object> updateThresholds(Double cpuPct, Double heapPct, Integer slots) {
        if (cpuPct != null && cpuPct >= 20 && cpuPct <= 99) {
            this.cpuThresholdPct = cpuPct;
        }
        if (heapPct != null && heapPct >= 20 && heapPct <= 99) {
            this.heapThresholdPct = heapPct;
        }
        if (slots != null && slots >= 1 && slots <= 128) {
            this.maxSlots = slots;
        }
        reportHeartbeat();
        return currentThresholds();
    }

    public Map<String, Object> currentThresholds() {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("cpuThresholdPct", cpuThresholdPct);
        t.put("heapThresholdPct", heapThresholdPct);
        t.put("maxSlots", maxSlots);
        return t;
    }

    public Map<String, Object> getClusterOverview() {
        reportHeartbeat();
        Set<Member> members = hazelcastInstance.getCluster().getMembers();
        IMap<String, ClusterNodeMetrics> map = metricsMap();

        List<Map<String, Object>> nodeList = new ArrayList<>();
        int healthy = 0;
        int overloaded = 0;
        int draining = 0;
        int totalSlots = 0;
        int usedSlots = 0;
        long totalRowsPerSec = 0;
        long totalBytesPerSec = 0;
        String localId = localNodeId();

        for (Member mem : members) {
            String id = mem.getUuid().toString();
            ClusterNodeMetrics m = map.get(id);
            if (m == null) {
                m = new ClusterNodeMetrics();
                m.setNodeId(id);
                m.setHost(mem.getAddress().getHost());
                m.setPort(mem.getAddress().getPort());
                m.setStatus(isDraining(id) ? "DRAINING" : "HEALTHY");
                m.setMaxSlots(maxSlots);
            }
            switch (m.getStatus()) {
                case "OVERLOADED" -> overloaded++;
                case "DRAINING" -> draining++;
                default -> healthy++;
            }
            totalSlots += m.getMaxSlots();
            usedSlots += m.getActiveSlots();
            totalRowsPerSec += m.getCurrentRowsPerSec();
            totalBytesPerSec += m.getCurrentBytesPerSec();

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("nodeId", m.getNodeId());
            row.put("shortId", m.getNodeId().substring(0, Math.min(8, m.getNodeId().length())));
            row.put("host", m.getHost());
            row.put("port", m.getPort());
            row.put("httpPort", m.getHttpPort());
            row.put("isLocal", localId.equals(id));
            row.put("cpuUsagePct", m.getCpuUsagePct());
            row.put("systemLoadAvg", m.getSystemLoadAvg());
            row.put("heapUsedMb", m.getHeapUsedMb());
            row.put("heapMaxMb", m.getHeapMaxMb());
            row.put("heapUsagePct", m.getHeapUsagePct());
            row.put("availableProcessors", m.getAvailableProcessors());
            row.put("activeSlots", m.getActiveSlots());
            row.put("maxSlots", m.getMaxSlots());
            row.put("currentRowsPerSec", m.getCurrentRowsPerSec());
            row.put("currentBytesPerSec", m.getCurrentBytesPerSec());
            row.put("currentMbPerSec", Math.round((m.getCurrentBytesPerSec() / (1024.0 * 1024.0)) * 100.0) / 100.0);
            row.put("totalExecutedTasks", m.getTotalExecutedTasks());
            row.put("loadScore", m.loadScore());
            row.put("status", m.getStatus());
            row.put("overloadReason", m.getOverloadReason());
            row.put("lastHeartbeatAt", m.getLastHeartbeatAt());
            nodeList.add(row);
        }

        Map<String, Object> overview = new LinkedHashMap<>();
        overview.put("clusterName", hazelcastInstance.getConfig().getClusterName());
        overview.put("totalNodes", members.size());
        overview.put("healthyNodes", healthy);
        overview.put("overloadedNodes", overloaded);
        overview.put("drainingNodes", draining);
        overview.put("totalSlots", totalSlots);
        overview.put("usedSlots", usedSlots);
        overview.put("totalRowsPerSec", totalRowsPerSec);
        overview.put("totalMbPerSec", Math.round((totalBytesPerSec / (1024.0 * 1024.0)) * 100.0) / 100.0);
        overview.put("thresholds", currentThresholds());
        overview.put("executorPools", DmpExecutorPools.getPoolStats());
        overview.put("nodes", nodeList);
        return overview;
    }

    private ClusterNodeMetrics collectLocalMetrics() {
        Member local = hazelcastInstance.getCluster().getLocalMember();
        String id = local.getUuid().toString();

        Runtime rt = Runtime.getRuntime();
        long maxBytes = rt.maxMemory();
        long usedBytes = rt.totalMemory() - rt.freeMemory();
        long heapMaxMb = Math.max(1L, maxBytes / (1024 * 1024));
        long heapUsedMb = Math.max(0L, usedBytes / (1024 * 1024));
        double heapPct = Math.round((usedBytes * 1000.0 / Math.max(1L, maxBytes))) / 10.0;

        double cpuPct = readCpuUsagePct();
        OperatingSystemMXBean osBean = ManagementFactory.getOperatingSystemMXBean();
        double loadAvg = Math.max(0.0, Math.round(osBean.getSystemLoadAverage() * 100.0) / 100.0);

        long now = System.currentTimeMillis();
        long elapsedMs = now - lastWindowTs;
        if (elapsedMs >= 1000) {
            long r = windowRows.getAndSet(0);
            long b = windowBytes.getAndSet(0);
            lastRowsPerSec = (r * 1000L) / elapsedMs;
            lastBytesPerSec = (b * 1000L) / elapsedMs;
            lastWindowTs = now;
        }

        int slots = activeSlots.get();
        String status = "HEALTHY";
        String reason = "";
        if (isDraining(id)) {
            status = "DRAINING";
            reason = "手动排空维护";
        } else if (cpuPct >= cpuThresholdPct) {
            status = "OVERLOADED";
            reason = String.format("CPU 水位超限 (%.1f%% >= %.1f%%)", cpuPct, cpuThresholdPct);
        } else if (heapPct >= heapThresholdPct) {
            status = "OVERLOADED";
            reason = String.format("JVM 堆内存超限 (%.1f%% >= %.1f%%)", heapPct, heapThresholdPct);
        } else if (slots >= maxSlots) {
            status = "OVERLOADED";
            reason = String.format("并发槽位已满 (%d/%d)", slots, maxSlots);
        }

        ClusterNodeMetrics m = new ClusterNodeMetrics();
        m.setNodeId(id);
        m.setHost(local.getAddress().getHost());
        m.setPort(local.getAddress().getPort());
        m.setHttpPort(httpPort);
        m.setStartedAt(startedAt);
        m.setLastHeartbeatAt(now);
        m.setCpuUsagePct(cpuPct);
        m.setSystemLoadAvg(loadAvg);
        m.setHeapUsedMb(heapUsedMb);
        m.setHeapMaxMb(heapMaxMb);
        m.setHeapUsagePct(heapPct);
        m.setAvailableProcessors(osBean.getAvailableProcessors());
        m.setActiveSlots(slots);
        m.setMaxSlots(maxSlots);
        m.setCurrentRowsPerSec(lastRowsPerSec);
        m.setCurrentBytesPerSec(lastBytesPerSec);
        m.setTotalExecutedTasks(totalExecutedTasks.get());
        m.setStatus(status);
        m.setOverloadReason(reason);
        return m;
    }

    private double readCpuUsagePct() {
        try {
            OperatingSystemMXBean bean = ManagementFactory.getOperatingSystemMXBean();
            if (bean instanceof com.sun.management.OperatingSystemMXBean sunBean) {
                double load = sunBean.getCpuLoad();
                if (load >= 0) {
                    return Math.round(load * 1000.0) / 10.0;
                }
            }
            double avg = bean.getSystemLoadAverage();
            if (avg >= 0) {
                return Math.min(100.0, Math.round((avg / Math.max(1, bean.getAvailableProcessors())) * 1000.0) / 10.0);
            }
        } catch (Exception ignored) {
        }
        return 0.0;
    }

    private IMap<String, ClusterNodeMetrics> metricsMap() {
        return hazelcastInstance.getMap(HazelcastConfig.CLUSTER_NODE_METRICS);
    }
}
