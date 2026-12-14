package com.minidmp.etl;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 有界背压通道（借鉴 Apache NiFi Connection / DataY 连线队列）：
 * - 基于 ArrayBlockingQueue 解耦 Source 生产线程与 Transform/Sink 消费线程
 * - 队列满时生产者自动阻塞形成天然背压，并实时统计背压次数、等待耗时与队列峰值深度
 */
public class BoundedChannel {

    private final String name;
    private final int capacity;
    private final ArrayBlockingQueue<DataBatch> queue;

    private final AtomicLong enqueuedBatches = new AtomicLong(0);
    private final AtomicLong enqueuedRows = new AtomicLong(0);
    private final AtomicLong dequeuedBatches = new AtomicLong(0);
    private final AtomicLong dequeuedRows = new AtomicLong(0);
    private final AtomicLong backpressureEvents = new AtomicLong(0);
    private final AtomicLong backpressureWaitMs = new AtomicLong(0);
    private final AtomicInteger peakDepth = new AtomicInteger(0);

    public BoundedChannel(String name, int capacity) {
        this.name = name == null ? "default" : name;
        this.capacity = Math.max(1, Math.min(capacity <= 0 ? 16 : capacity, 256));
        this.queue = new ArrayBlockingQueue<>(this.capacity);
    }

    /**
     * 推入微批数据帧；若队列已满则阻塞等待消费者腾出空间（记录背压指标）。
     */
    public void put(DataBatch batch) throws InterruptedException {
        if (batch == null) return;
        if (!queue.offer(batch)) {
            backpressureEvents.incrementAndGet();
            long t0 = System.nanoTime();
            queue.put(batch);
            long waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            backpressureWaitMs.addAndGet(Math.max(1L, waitedMs));
        }
        int cur = queue.size();
        peakDepth.accumulateAndGet(cur, Math::max);
        if (!batch.endOfStream()) {
            enqueuedBatches.incrementAndGet();
            enqueuedRows.addAndGet(batch.size());
        }
    }

    /**
     * 阻塞拉取微批数据帧。
     */
    public DataBatch take() throws InterruptedException {
        DataBatch batch = queue.take();
        if (!batch.endOfStream()) {
            dequeuedBatches.incrementAndGet();
            dequeuedRows.addAndGet(batch.size());
        }
        return batch;
    }

    /**
     * 带超时拉取微批数据帧（便于流式定时刷盘与中断检查）。
     */
    public DataBatch poll(long timeoutMs) throws InterruptedException {
        DataBatch batch = queue.poll(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS);
        if (batch != null && !batch.endOfStream()) {
            dequeuedBatches.incrementAndGet();
            dequeuedRows.addAndGet(batch.size());
        }
        return batch;
    }

    public int size() {
        return queue.size();
    }

    public int capacity() {
        return capacity;
    }

    public Map<String, Object> statsMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("channel", name);
        m.put("capacity", capacity);
        m.put("currentDepth", queue.size());
        m.put("peakDepth", peakDepth.get());
        m.put("enqueuedBatches", enqueuedBatches.get());
        m.put("enqueuedRows", enqueuedRows.get());
        m.put("dequeuedBatches", dequeuedBatches.get());
        m.put("dequeuedRows", dequeuedRows.get());
        m.put("backpressureEvents", backpressureEvents.get());
        m.put("backpressureWaitMs", backpressureWaitMs.get());
        return m;
    }
}
