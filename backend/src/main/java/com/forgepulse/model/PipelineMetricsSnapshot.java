package com.forgepulse.model;

public record PipelineMetricsSnapshot(
        boolean mqttConnected,
        int queueSize,
        int queueCapacity,
        int batchSizeThreshold,
        long flushIntervalMs,
        long receivedTotal,
        long enqueuedTotal,
        long droppedTotal,
        long parseErrorTotal,
        long flushBatchTotal,
        long flushFailedBatchTotal,
        long persistedRowsTotal,
        long lastFlushDurationMs,
        double avgFlushDurationMs,
        long p95FlushDurationMs,
        long p99FlushDurationMs,
        long maxFlushDurationMs,
        long lastBatchSize,
        long heartbeatUpdatesTotal,
        long onlineDeviceCount,
        long tdengineTotalRows,
        int activeRuleCount,
        long alertsTriggeredTotal,
        long alertsSuppressedTotal,
        int pendingShadowSyncCount
) {
}
