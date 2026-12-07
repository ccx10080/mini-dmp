package com.minidmp.cluster;

/**
 * 轻量零依赖双维度令牌桶限速器（同时支持按行/秒与按字节/秒平滑限流，防止源库与网卡被打满）。
 */
public class TokenBucketRateLimiter {

    private final long maxRowsPerSec;
    private final long maxBytesPerSec;

    private double rowTokens;
    private double byteTokens;
    private long lastRefillNanos;

    public TokenBucketRateLimiter(long maxRowsPerSec, long maxBytesPerSec) {
        this.maxRowsPerSec = Math.max(0L, maxRowsPerSec);
        this.maxBytesPerSec = Math.max(0L, maxBytesPerSec);
        this.rowTokens = this.maxRowsPerSec;
        this.byteTokens = this.maxBytesPerSec;
        this.lastRefillNanos = System.nanoTime();
    }

    public boolean isEnabled() {
        return maxRowsPerSec > 0 || maxBytesPerSec > 0;
    }

    public synchronized void acquire(long rows, long bytes) throws InterruptedException {
        if (!isEnabled()) {
            return;
        }
        while (true) {
            refill();
            boolean rowsOk = maxRowsPerSec <= 0 || rowTokens >= Math.min(rows, maxRowsPerSec);
            boolean bytesOk = maxBytesPerSec <= 0 || byteTokens >= Math.min(bytes, maxBytesPerSec);

            if (rowsOk && bytesOk) {
                if (maxRowsPerSec > 0) rowTokens -= rows;
                if (maxBytesPerSec > 0) byteTokens -= bytes;
                return;
            }

            long waitMs = 10L;
            if (!rowsOk && maxRowsPerSec > 0) {
                double deficit = Math.min(rows, maxRowsPerSec) - rowTokens;
                waitMs = Math.max(waitMs, (long) Math.ceil((deficit / maxRowsPerSec) * 1000.0));
            }
            if (!bytesOk && maxBytesPerSec > 0) {
                double deficit = Math.min(bytes, maxBytesPerSec) - byteTokens;
                waitMs = Math.max(waitMs, (long) Math.ceil((deficit / maxBytesPerSec) * 1000.0));
            }
            Thread.sleep(Math.min(waitMs, 500L));
        }
    }

    private void refill() {
        long now = System.nanoTime();
        double elapsedSec = (now - lastRefillNanos) / 1_000_000_000.0;
        if (elapsedSec <= 0) return;
        lastRefillNanos = now;
        if (maxRowsPerSec > 0) {
            rowTokens = Math.min(maxRowsPerSec, rowTokens + elapsedSec * maxRowsPerSec);
        }
        if (maxBytesPerSec > 0) {
            byteTokens = Math.min(maxBytesPerSec, byteTokens + elapsedSec * maxBytesPerSec);
        }
    }
}
