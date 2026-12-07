package com.minidmp.cluster;

import java.io.Serializable;

/**
 * 集群节点实时心跳与资源水位快照（存入 Hazelcast IMap，TTL 自动清理失联节点）。
 */
public class ClusterNodeMetrics implements Serializable {

    private static final long serialVersionUID = 1L;

    private String nodeId;
    private String host;
    private int port;
    private int httpPort;
    private long startedAt;
    private long lastHeartbeatAt;

    private double cpuUsagePct;
    private double systemLoadAvg;
    private long heapUsedMb;
    private long heapMaxMb;
    private double heapUsagePct;
    private int availableProcessors;

    private int activeSlots;
    private int maxSlots;
    private long currentRowsPerSec;
    private long currentBytesPerSec;
    private long totalExecutedTasks;

    /** HEALTHY / OVERLOADED / DRAINING */
    private String status;
    private String overloadReason;

    public double loadScore() {
        double slotPct = maxSlots <= 0 ? 100.0 : (activeSlots * 100.0 / maxSlots);
        return Math.round((cpuUsagePct * 0.4 + heapUsagePct * 0.4 + slotPct * 0.2) * 10.0) / 10.0;
    }

    public String getNodeId() { return nodeId; }
    public void setNodeId(String nodeId) { this.nodeId = nodeId; }

    public String getHost() { return host; }
    public void setHost(String host) { this.host = host; }

    public int getPort() { return port; }
    public void setPort(int port) { this.port = port; }

    public int getHttpPort() { return httpPort; }
    public void setHttpPort(int httpPort) { this.httpPort = httpPort; }

    public long getStartedAt() { return startedAt; }
    public void setStartedAt(long startedAt) { this.startedAt = startedAt; }

    public long getLastHeartbeatAt() { return lastHeartbeatAt; }
    public void setLastHeartbeatAt(long lastHeartbeatAt) { this.lastHeartbeatAt = lastHeartbeatAt; }

    public double getCpuUsagePct() { return cpuUsagePct; }
    public void setCpuUsagePct(double cpuUsagePct) { this.cpuUsagePct = cpuUsagePct; }

    public double getSystemLoadAvg() { return systemLoadAvg; }
    public void setSystemLoadAvg(double systemLoadAvg) { this.systemLoadAvg = systemLoadAvg; }

    public long getHeapUsedMb() { return heapUsedMb; }
    public void setHeapUsedMb(long heapUsedMb) { this.heapUsedMb = heapUsedMb; }

    public long getHeapMaxMb() { return heapMaxMb; }
    public void setHeapMaxMb(long heapMaxMb) { this.heapMaxMb = heapMaxMb; }

    public double getHeapUsagePct() { return heapUsagePct; }
    public void setHeapUsagePct(double heapUsagePct) { this.heapUsagePct = heapUsagePct; }

    public int getAvailableProcessors() { return availableProcessors; }
    public void setAvailableProcessors(int availableProcessors) { this.availableProcessors = availableProcessors; }

    public int getActiveSlots() { return activeSlots; }
    public void setActiveSlots(int activeSlots) { this.activeSlots = activeSlots; }

    public int getMaxSlots() { return maxSlots; }
    public void setMaxSlots(int maxSlots) { this.maxSlots = maxSlots; }

    public long getCurrentRowsPerSec() { return currentRowsPerSec; }
    public void setCurrentRowsPerSec(long currentRowsPerSec) { this.currentRowsPerSec = currentRowsPerSec; }

    public long getCurrentBytesPerSec() { return currentBytesPerSec; }
    public void setCurrentBytesPerSec(long currentBytesPerSec) { this.currentBytesPerSec = currentBytesPerSec; }

    public long getTotalExecutedTasks() { return totalExecutedTasks; }
    public void setTotalExecutedTasks(long totalExecutedTasks) { this.totalExecutedTasks = totalExecutedTasks; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public String getOverloadReason() { return overloadReason; }
    public void setOverloadReason(String overloadReason) { this.overloadReason = overloadReason; }
}
