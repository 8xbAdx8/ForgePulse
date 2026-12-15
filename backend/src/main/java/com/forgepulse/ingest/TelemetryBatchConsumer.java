package com.forgepulse.ingest;

import com.forgepulse.config.ForgePulseProperties;
import com.forgepulse.model.TelemetryMessage;
import com.forgepulse.rule.RuleEvaluatorService;
import com.forgepulse.shadow.DeviceShadowService;
import com.forgepulse.storage.TdengineTelemetryRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.StringRedisConnection;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 高并发有界队列与独立批量消费线程：
 * 1. MQTT 回调线程非阻塞 offer 写入有界 ArrayBlockingQueue，队列满时快速丢弃并计数防 OOM；
 * 2. 独立消费线程按“满 200 条或每 500ms”批量落盘 TDengine；
 * 3. 通过 Redis Pipeline 批量刷新设备在线心跳（TTL 15s）；
 * 4. 触发实时规则评估（Redis 连续计数 + SET NX EX 防抖）；
 * 5. 检查并自动同步离线重连设备的未执行期望态影子；
 * 6. 通知下游批量监听器（如 SSE 实时大屏推送）。
 */
@Component
public class TelemetryBatchConsumer {

    private static final Logger log = LoggerFactory.getLogger(TelemetryBatchConsumer.class);

    private final ArrayBlockingQueue<TelemetryMessage> queue;
    private final int queueCapacity;
    private final int batchSize;
    private final long flushIntervalMs;
    private final long heartbeatTtlSeconds;
    private final String heartbeatKeyPrefix;

    private final TdengineTelemetryRepository tdengineRepository;
    private final StringRedisTemplate redisTemplate;
    private final IngestPipelineMetrics metrics;
    private final RuleEvaluatorService ruleEvaluatorService;
    private final ObjectProvider<DeviceShadowService> shadowServiceProvider;
    private final ObjectProvider<TelemetryBatchListener> batchListeners;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread consumerThread;

    public TelemetryBatchConsumer(ForgePulseProperties properties,
                                  TdengineTelemetryRepository tdengineRepository,
                                  StringRedisTemplate redisTemplate,
                                  IngestPipelineMetrics metrics,
                                  RuleEvaluatorService ruleEvaluatorService,
                                  ObjectProvider<DeviceShadowService> shadowServiceProvider,
                                  ObjectProvider<TelemetryBatchListener> batchListeners) {
        ForgePulseProperties.Ingest cfg = properties.getIngest();
        this.queueCapacity = cfg.getQueueCapacity();
        this.batchSize = cfg.getBatchSize();
        this.flushIntervalMs = cfg.getFlushIntervalMs();
        this.heartbeatTtlSeconds = cfg.getHeartbeatTtlSeconds();
        this.heartbeatKeyPrefix = cfg.getHeartbeatKeyPrefix();
        this.queue = new ArrayBlockingQueue<>(this.queueCapacity);
        this.tdengineRepository = tdengineRepository;
        this.redisTemplate = redisTemplate;
        this.metrics = metrics;
        this.ruleEvaluatorService = ruleEvaluatorService;
        this.shadowServiceProvider = shadowServiceProvider;
        this.batchListeners = batchListeners;
    }

    @PostConstruct
    public void start() {
        if (running.compareAndSet(false, true)) {
            this.consumerThread = Thread.ofPlatform()
                    .name("forgepulse-telemetry-batch-consumer")
                    .daemon(false)
                    .start(this::consumeLoop);
            log.info("遥测批量消费线程已启动: queueCapacity={}, batchSize={}, flushIntervalMs={}ms, heartbeatTtl={}s",
                    queueCapacity, batchSize, flushIntervalMs, heartbeatTtlSeconds);
        }
    }

    @PreDestroy
    public void stop() {
        if (running.compareAndSet(true, false) && consumerThread != null) {
            log.info("正在优雅停止遥测批量消费线程，当前队列剩余 {} 条...", queue.size());
            try {
                consumerThread.join(5000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public boolean offer(TelemetryMessage message) {
        boolean accepted = queue.offer(message);
        if (accepted) {
            metrics.recordEnqueued();
        } else {
            metrics.recordDropped();
        }
        return accepted;
    }

    public int getQueueSize() {
        return queue.size();
    }

    public int getQueueCapacity() {
        return queueCapacity;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public long getFlushIntervalMs() {
        return flushIntervalMs;
    }

    public long countOnlineDevices() {
        Long count = redisTemplate.execute((RedisCallback<Long>) connection -> {
            long total = 0;
            ScanOptions options = ScanOptions.scanOptions()
                    .match(heartbeatKeyPrefix + "*")
                    .count(200)
                    .build();
            try (Cursor<byte[]> cursor = connection.keyCommands().scan(options)) {
                while (cursor.hasNext()) {
                    cursor.next();
                    total++;
                }
            }
            return total;
        });
        return count == null ? 0L : count;
    }

    public boolean isDeviceOnline(String deviceId) {
        Boolean exists = redisTemplate.hasKey(heartbeatKeyPrefix + deviceId);
        return Boolean.TRUE.equals(exists);
    }

    private void consumeLoop() {
        List<TelemetryMessage> batch = new ArrayList<>(batchSize);
        long flushIntervalNanos = TimeUnit.MILLISECONDS.toNanos(flushIntervalMs);
        long lastFlushNanos = System.nanoTime();

        while (running.get() || !queue.isEmpty()) {
            try {
                long elapsedNanos = System.nanoTime() - lastFlushNanos;
                long remainMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(flushIntervalNanos - elapsedNanos));
                long pollTimeoutMs = Math.min(remainMs, 100L);

                TelemetryMessage first = queue.poll(pollTimeoutMs, TimeUnit.MILLISECONDS);
                if (first != null) {
                    batch.add(first);
                    if (batch.size() < batchSize) {
                        queue.drainTo(batch, batchSize - batch.size());
                    }
                }

                boolean reachedBatch = batch.size() >= batchSize;
                boolean reachedTimeout = !batch.isEmpty() && (System.nanoTime() - lastFlushNanos) >= flushIntervalNanos;
                boolean draining = !running.get() && !batch.isEmpty();

                if (reachedBatch || reachedTimeout || draining) {
                    flushBatch(batch);
                    batch.clear();
                    lastFlushNanos = System.nanoTime();
                } else if (batch.isEmpty()) {
                    lastFlushNanos = System.nanoTime();
                }
            } catch (InterruptedException ie) {
                if (!running.get()) {
                    break;
                }
                Thread.currentThread().interrupt();
            } catch (Exception ex) {
                log.error("遥测消费循环发生未预期异常: {}", ex.getMessage(), ex);
            }
        }

        if (!batch.isEmpty()) {
            flushBatch(batch);
            batch.clear();
        }
        log.info("遥测批量消费线程已安全退出");
    }

    private void flushBatch(List<TelemetryMessage> batch) {
        long startNanos = System.nanoTime();
        try {
            int inserted = tdengineRepository.batchInsert(batch);
            long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            metrics.recordFlushSuccess(inserted, durationMs);
            Map<String, TelemetryMessage> latestByDevice = refreshHeartbeats(batch);
            evaluateRulesSafe(batch);
            syncShadowsSafe(latestByDevice);
            notifyListenersSafe(batch);
        } catch (Exception ex) {
            metrics.recordFlushFailure();
            log.error("TDengine 批量落盘失败 (batchSize={}): {}", batch.size(), ex.getMessage(), ex);
        }
    }

    private Map<String, TelemetryMessage> refreshHeartbeats(List<TelemetryMessage> batch) {
        Map<String, TelemetryMessage> latestByDevice = new LinkedHashMap<>();
        for (TelemetryMessage msg : batch) {
            latestByDevice.put(msg.getDeviceId(), msg);
        }
        if (latestByDevice.isEmpty()) {
            return latestByDevice;
        }
        try {
            redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
                StringRedisConnection strConn = (StringRedisConnection) connection;
                for (Map.Entry<String, TelemetryMessage> entry : latestByDevice.entrySet()) {
                    TelemetryMessage msg = entry.getValue();
                    String key = heartbeatKeyPrefix + entry.getKey();
                    String val = msg.getTs() + "|" + msg.getStatus() + "|" + msg.getLineCode();
                    strConn.setEx(key, heartbeatTtlSeconds, val);
                }
                return null;
            });
            metrics.recordHeartbeatUpdates(latestByDevice.size());
        } catch (Exception ex) {
            log.warn("Redis 批量刷新设备心跳失败 (devices={}): {}", latestByDevice.size(), ex.getMessage());
        }
        return latestByDevice;
    }

    private void evaluateRulesSafe(List<TelemetryMessage> batch) {
        try {
            ruleEvaluatorService.evaluateBatch(batch);
        } catch (Exception ex) {
            log.error("实时规则评估异常: {}", ex.getMessage(), ex);
        }
    }

    private void syncShadowsSafe(Map<String, TelemetryMessage> latestByDevice) {
        DeviceShadowService shadowService = shadowServiceProvider.getIfAvailable();
        if (shadowService == null || latestByDevice.isEmpty()) {
            return;
        }
        for (String deviceId : latestByDevice.keySet()) {
            try {
                shadowService.syncPendingShadowIfNeeded(deviceId);
            } catch (Exception ex) {
                log.debug("自动同步设备影子异常 (deviceId={}): {}", deviceId, ex.getMessage());
            }
        }
    }

    private void notifyListenersSafe(List<TelemetryMessage> batch) {
        List<TelemetryMessage> snapshot = List.copyOf(batch);
        batchListeners.forEach(listener -> {
            try {
                listener.onBatchProcessed(snapshot);
            } catch (Exception ex) {
                log.debug("批量监听器处理异常: {}", ex.getMessage());
            }
        });
    }
}
