package com.forgepulse.controller;

import com.forgepulse.ingest.IngestPipelineMetrics;
import com.forgepulse.ingest.TelemetryBatchConsumer;
import com.forgepulse.ingest.TelemetryMqttSubscriber;
import com.forgepulse.model.PipelineMetricsSnapshot;
import com.forgepulse.rule.AlertRuleCache;
import com.forgepulse.rule.RuleEvaluatorService;
import com.forgepulse.shadow.DeviceShadowService;
import com.forgepulse.storage.TdengineTelemetryRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 采集管道与规则/影子运行时监控接口。
 */
@RestController
@RequestMapping("/api/monitor")
public class MonitorController {

    private final TelemetryMqttSubscriber mqttSubscriber;
    private final TelemetryBatchConsumer batchConsumer;
    private final IngestPipelineMetrics metrics;
    private final TdengineTelemetryRepository tdengineRepository;
    private final AlertRuleCache alertRuleCache;
    private final RuleEvaluatorService ruleEvaluatorService;
    private final DeviceShadowService deviceShadowService;

    public MonitorController(TelemetryMqttSubscriber mqttSubscriber,
                             TelemetryBatchConsumer batchConsumer,
                             IngestPipelineMetrics metrics,
                             TdengineTelemetryRepository tdengineRepository,
                             AlertRuleCache alertRuleCache,
                             RuleEvaluatorService ruleEvaluatorService,
                             DeviceShadowService deviceShadowService) {
        this.mqttSubscriber = mqttSubscriber;
        this.batchConsumer = batchConsumer;
        this.metrics = metrics;
        this.tdengineRepository = tdengineRepository;
        this.alertRuleCache = alertRuleCache;
        this.ruleEvaluatorService = ruleEvaluatorService;
        this.deviceShadowService = deviceShadowService;
    }

    @GetMapping("/pipeline")
    public PipelineMetricsSnapshot getPipelineMetrics() {
        return new PipelineMetricsSnapshot(
                mqttSubscriber.isConnected(),
                batchConsumer.getQueueSize(),
                batchConsumer.getQueueCapacity(),
                batchConsumer.getBatchSize(),
                batchConsumer.getFlushIntervalMs(),
                metrics.getReceivedTotal(),
                metrics.getEnqueuedTotal(),
                metrics.getDroppedTotal(),
                metrics.getParseErrorTotal(),
                metrics.getFlushBatchTotal(),
                metrics.getFlushFailedBatchTotal(),
                metrics.getPersistedRowsTotal(),
                metrics.getLastFlushDurationMs(),
                metrics.getAvgFlushDurationMs(),
                metrics.getPercentileFlushDurationMs(0.95),
                metrics.getPercentileFlushDurationMs(0.99),
                metrics.getMaxFlushDurationMs(),
                metrics.getLastBatchSize(),
                metrics.getHeartbeatUpdatesTotal(),
                batchConsumer.countOnlineDevices(),
                tdengineRepository.countTotalRows(),
                alertRuleCache.getActiveRuleCount(),
                ruleEvaluatorService.getAlertsTriggeredTotal(),
                ruleEvaluatorService.getAlertsSuppressedTotal(),
                deviceShadowService.getPendingSyncCount()
        );
    }
}
