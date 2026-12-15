package com.forgepulse.ingest;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 采集管道运行时指标计数器（无锁原子统计）。
 */
@Component
public class IngestPipelineMetrics {

    private final AtomicLong receivedTotal = new AtomicLong(0);
    private final AtomicLong enqueuedTotal = new AtomicLong(0);
    private final AtomicLong droppedTotal = new AtomicLong(0);
    private final AtomicLong parseErrorTotal = new AtomicLong(0);
    private final AtomicLong flushBatchTotal = new AtomicLong(0);
    private final AtomicLong flushFailedBatchTotal = new AtomicLong(0);
    private final AtomicLong persistedRowsTotal = new AtomicLong(0);
    private final AtomicLong totalFlushDurationMs = new AtomicLong(0);
    private final AtomicLong lastFlushDurationMs = new AtomicLong(0);
    private final AtomicLong maxFlushDurationMs = new AtomicLong(0);
    private final AtomicLong lastBatchSize = new AtomicLong(0);
    private final AtomicLong heartbeatUpdatesTotal = new AtomicLong(0);

    // 环形缓冲区记录最近 2048 次刷盘耗时（毫秒），用于实时计算 P95/P99
    private static final int LATENCY_RING_SIZE = 2048;
    private final long[] latencyRing = new long[LATENCY_RING_SIZE];
    private final AtomicLong latencyWriteIndex = new AtomicLong(0);

    public void recordReceived() {
        receivedTotal.incrementAndGet();
    }

    public void recordEnqueued() {
        enqueuedTotal.incrementAndGet();
    }

    public void recordDropped() {
        droppedTotal.incrementAndGet();
    }

    public void recordParseError() {
        parseErrorTotal.incrementAndGet();
    }

    public void recordFlushSuccess(int batchSize, long durationMs) {
        flushBatchTotal.incrementAndGet();
        persistedRowsTotal.addAndGet(batchSize);
        totalFlushDurationMs.addAndGet(durationMs);
        lastFlushDurationMs.set(durationMs);
        lastBatchSize.set(batchSize);
        maxFlushDurationMs.accumulateAndGet(durationMs, Math::max);
        long idx = latencyWriteIndex.getAndIncrement();
        latencyRing[(int) (idx % LATENCY_RING_SIZE)] = durationMs;
    }

    public void recordFlushFailure() {
        flushFailedBatchTotal.incrementAndGet();
    }

    public void recordHeartbeatUpdates(int deviceCount) {
        heartbeatUpdatesTotal.addAndGet(deviceCount);
    }

    public long getReceivedTotal() {
        return receivedTotal.get();
    }

    public long getEnqueuedTotal() {
        return enqueuedTotal.get();
    }

    public long getDroppedTotal() {
        return droppedTotal.get();
    }

    public long getParseErrorTotal() {
        return parseErrorTotal.get();
    }

    public long getFlushBatchTotal() {
        return flushBatchTotal.get();
    }

    public long getFlushFailedBatchTotal() {
        return flushFailedBatchTotal.get();
    }

    public long getPersistedRowsTotal() {
        return persistedRowsTotal.get();
    }

    public long getLastFlushDurationMs() {
        return lastFlushDurationMs.get();
    }

    public double getAvgFlushDurationMs() {
        long batches = flushBatchTotal.get();
        if (batches == 0) {
            return 0.0;
        }
        return Math.round((totalFlushDurationMs.get() * 100.0) / batches) / 100.0;
    }

    public long getMaxFlushDurationMs() {
        return maxFlushDurationMs.get();
    }

    public long getPercentileFlushDurationMs(double percentile) {
        long written = latencyWriteIndex.get();
        int count = (int) Math.min(written, LATENCY_RING_SIZE);
        if (count == 0) {
            return 0L;
        }
        long[] copy = new long[count];
        System.arraycopy(latencyRing, 0, copy, 0, count);
        java.util.Arrays.sort(copy);
        int rank = (int) Math.ceil(percentile * count) - 1;
        rank = Math.max(0, Math.min(rank, count - 1));
        return copy[rank];
    }

    public long getLastBatchSize() {
        return lastBatchSize.get();
    }

    public long getHeartbeatUpdatesTotal() {
        return heartbeatUpdatesTotal.get();
    }
}
