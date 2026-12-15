package com.forgepulse.stream;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.forgepulse.entity.AlertEvent;
import com.forgepulse.ingest.IngestPipelineMetrics;
import com.forgepulse.ingest.TelemetryBatchConsumer;
import com.forgepulse.ingest.TelemetryBatchListener;
import com.forgepulse.mapper.AlertEventMapper;
import com.forgepulse.mapper.FactoryDeviceMapper;
import com.forgepulse.model.TelemetryMessage;
import com.forgepulse.rule.AlertEventListener;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 实时大屏 SSE（Server-Sent Events）推送服务：
 * 1. 新建连接时立即推送初始快照（在线设备数、未确认告警数、最近告警与管道吞吐）；
 * 2. 新告警通过 {@link AlertEventListener} 零延迟实时广播；
 * 3. 遥测更新通过节流窗口（1000ms）合并推送，避免高频流量压垮浏览器；
 * 4. 严格绑定 onCompletion / onTimeout / onError 及周期心跳探活，及时清理死连接防内存泄漏。
 */
@Service
public class DashboardSseService implements AlertEventListener, TelemetryBatchListener {

    private static final Logger log = LoggerFactory.getLogger(DashboardSseService.class);
    private static final long EMITTER_TIMEOUT_MS = 30 * 60 * 1000L;
    private static final long TELEMETRY_PUSH_THROTTLE_MS = 1000L;

    private final ConcurrentHashMap<String, SseEmitter> emitters = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, TelemetryMessage> latestTelemetryCache = new ConcurrentHashMap<>();
    private final AtomicLong lastTelemetryPushMs = new AtomicLong(0L);

    private final TelemetryBatchConsumer batchConsumer;
    private final IngestPipelineMetrics pipelineMetrics;
    private final FactoryDeviceMapper deviceMapper;
    private final AlertEventMapper alertEventMapper;

    private ScheduledExecutorService heartbeatScheduler;

    public DashboardSseService(TelemetryBatchConsumer batchConsumer,
                               IngestPipelineMetrics pipelineMetrics,
                               FactoryDeviceMapper deviceMapper,
                               AlertEventMapper alertEventMapper) {
        this.batchConsumer = batchConsumer;
        this.pipelineMetrics = pipelineMetrics;
        this.deviceMapper = deviceMapper;
        this.alertEventMapper = alertEventMapper;
    }

    @PostConstruct
    public void startHeartbeat() {
        this.heartbeatScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "forgepulse-sse-heartbeat");
            t.setDaemon(true);
            return t;
        });
        this.heartbeatScheduler.scheduleAtFixedRate(this::sendHeartbeatAndCleanup, 15, 15, TimeUnit.SECONDS);
    }

    @PreDestroy
    public void shutdown() {
        if (heartbeatScheduler != null) {
            heartbeatScheduler.shutdownNow();
        }
        emitters.forEach((id, emitter) -> {
            try {
                emitter.complete();
            } catch (Exception ignored) {
                // ignore during shutdown
            }
        });
        emitters.clear();
    }

    public SseEmitter subscribe() {
        String clientId = UUID.randomUUID().toString().substring(0, 8);
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);

        emitters.put(clientId, emitter);
        emitter.onCompletion(() -> removeClient(clientId, "completed"));
        emitter.onTimeout(() -> {
            removeClient(clientId, "timeout");
            try {
                emitter.complete();
            } catch (Exception ignored) {
            }
        });
        emitter.onError(ex -> removeClient(clientId, "error: " + (ex != null ? ex.getMessage() : "unknown")));

        log.info("SSE 客户端已连接: clientId={}, 当前活跃连接数={}", clientId, emitters.size());

        // 推送初始状态快照
        try {
            emitter.send(SseEmitter.event()
                    .name("snapshot")
                    .id(String.valueOf(System.currentTimeMillis()))
                    .data(buildSnapshotPayload()));
        } catch (IOException ex) {
            removeClient(clientId, "initial-send-failed");
            emitter.completeWithError(ex);
        }
        return emitter;
    }

    @Override
    public void onAlertTriggered(AlertEvent event) {
        if (emitters.isEmpty()) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ts", System.currentTimeMillis());
        payload.put("alert", event);
        payload.put("openAlertCount", countOpenAlerts());
        broadcast("alert", payload);
    }

    @Override
    public void onBatchProcessed(List<TelemetryMessage> batch) {
        for (TelemetryMessage msg : batch) {
            latestTelemetryCache.put(msg.getDeviceId(), msg);
        }
        if (emitters.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        long prev = lastTelemetryPushMs.get();
        if (now - prev < TELEMETRY_PUSH_THROTTLE_MS) {
            return;
        }
        if (!lastTelemetryPushMs.compareAndSet(prev, now)) {
            return;
        }

        // 抽取本批次去重后的最新关键遥测变更（最多 15 条避免单帧过大）
        Map<String, TelemetryMessage> batchLatest = new LinkedHashMap<>();
        for (TelemetryMessage msg : batch) {
            batchLatest.put(msg.getDeviceId(), msg);
        }
        List<TelemetryMessage> highlights = new ArrayList<>();
        int count = 0;
        for (TelemetryMessage msg : batchLatest.values()) {
            if (count++ >= 15) {
                break;
            }
            highlights.add(msg);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ts", now);
        payload.put("onlineDeviceCount", batchConsumer.countOnlineDevices());
        payload.put("totalDeviceCount", deviceMapper.selectCount(null));
        payload.put("openAlertCount", countOpenAlerts());
        payload.put("queueSize", batchConsumer.getQueueSize());
        payload.put("avgFlushDurationMs", pipelineMetrics.getAvgFlushDurationMs());
        payload.put("persistedRowsTotal", pipelineMetrics.getPersistedRowsTotal());
        payload.put("telemetryHighlights", highlights);

        broadcast("telemetry", payload);
    }

    public int getActiveClientCount() {
        return emitters.size();
    }

    private Map<String, Object> buildSnapshotPayload() {
        List<AlertEvent> recentAlerts = alertEventMapper.selectList(
                new LambdaQueryWrapper<AlertEvent>()
                        .orderByDesc(AlertEvent::getTriggeredAt)
                        .orderByDesc(AlertEvent::getId)
                        .last("LIMIT 10"));

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("ts", System.currentTimeMillis());
        snapshot.put("onlineDeviceCount", batchConsumer.countOnlineDevices());
        snapshot.put("totalDeviceCount", deviceMapper.selectCount(null));
        snapshot.put("openAlertCount", countOpenAlerts());
        snapshot.put("queueSize", batchConsumer.getQueueSize());
        snapshot.put("avgFlushDurationMs", pipelineMetrics.getAvgFlushDurationMs());
        snapshot.put("persistedRowsTotal", pipelineMetrics.getPersistedRowsTotal());
        snapshot.put("recentAlerts", recentAlerts);
        snapshot.put("telemetryHighlights", latestTelemetryCache.values().stream().limit(15).toList());
        return snapshot;
    }

    private long countOpenAlerts() {
        Long cnt = alertEventMapper.selectCount(
                new LambdaQueryWrapper<AlertEvent>().eq(AlertEvent::getStatus, "OPEN"));
        return cnt == null ? 0L : cnt;
    }

    private void sendHeartbeatAndCleanup() {
        if (emitters.isEmpty()) {
            return;
        }
        Map<String, Object> ping = Map.of(
                "ts", System.currentTimeMillis(),
                "onlineDeviceCount", batchConsumer.countOnlineDevices(),
                "activeSseClients", emitters.size()
        );
        broadcast("ping", ping);
    }

    private void broadcast(String eventName, Object data) {
        String eventId = String.valueOf(System.currentTimeMillis());
        List<String> deadClients = new ArrayList<>();

        emitters.forEach((clientId, emitter) -> {
            try {
                emitter.send(SseEmitter.event()
                        .name(eventName)
                        .id(eventId)
                        .data(data));
            } catch (Exception ex) {
                deadClients.add(clientId);
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                }
            }
        });

        for (String deadId : deadClients) {
            removeClient(deadId, "send-failed");
        }
    }

    private void removeClient(String clientId, String reason) {
        SseEmitter removed = emitters.remove(clientId);
        if (removed != null) {
            log.info("SSE 客户端已清理: clientId={}, reason={}, 剩余连接数={}", clientId, reason, emitters.size());
        }
    }
}
