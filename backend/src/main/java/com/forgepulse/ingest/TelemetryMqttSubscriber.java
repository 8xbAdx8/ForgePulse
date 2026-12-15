package com.forgepulse.ingest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgepulse.config.ForgePulseProperties;
import com.forgepulse.model.TelemetryMessage;
import com.forgepulse.shadow.ShadowReportedHandler;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Eclipse Paho MQTT 双向网关：
 * 1. 订阅 factory/+/telemetry，反序列化遥测 JSON 并投递至有界队列；
 * 2. 订阅 factory/+/shadow/reported，回调设备影子服务更新实际态；
 * 3. 提供线程安全的 publish() 方法用于向 factory/{deviceId}/command 下发控制指令。
 */
@Component
public class TelemetryMqttSubscriber {

    private static final Logger log = LoggerFactory.getLogger(TelemetryMqttSubscriber.class);
    private static final String SHADOW_REPORTED_TOPIC = "factory/+/shadow/reported";

    private final ForgePulseProperties properties;
    private final TelemetryBatchConsumer batchConsumer;
    private final IngestPipelineMetrics metrics;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<ShadowReportedHandler> shadowReportedHandlerProvider;

    private MqttClient mqttClient;

    public TelemetryMqttSubscriber(ForgePulseProperties properties,
                                   TelemetryBatchConsumer batchConsumer,
                                   IngestPipelineMetrics metrics,
                                   ObjectMapper objectMapper,
                                   ObjectProvider<ShadowReportedHandler> shadowReportedHandlerProvider) {
        this.properties = properties;
        this.batchConsumer = batchConsumer;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
        this.shadowReportedHandlerProvider = shadowReportedHandlerProvider;
    }

    @PostConstruct
    public void connectAndSubscribe() {
        ForgePulseProperties.Mqtt cfg = properties.getMqtt();
        if (!cfg.isEnabled()) {
            log.info("MQTT 订阅已通过配置禁用 (forgepulse.mqtt.enabled=false)");
            return;
        }

        String clientId = cfg.getClientId() + "-" + UUID.randomUUID().toString().substring(0, 8);
        try {
            mqttClient = new MqttClient(cfg.getBrokerUrl(), clientId, new MemoryPersistence());
            mqttClient.setCallback(new MqttCallbackExtended() {
                @Override
                public void connectComplete(boolean reconnect, String serverURI) {
                    log.info("MQTT {}成功: {}，正在订阅遥测与影子回执主题",
                            reconnect ? "自动重连" : "连接", serverURI);
                    subscribeTopics(cfg);
                }

                @Override
                public void connectionLost(Throwable cause) {
                    log.warn("MQTT 连接中断，等待自动重连: {}", cause != null ? cause.getMessage() : "unknown");
                }

                @Override
                public void messageArrived(String topic, MqttMessage message) {
                    if (topic != null && topic.endsWith("/shadow/reported")) {
                        handleShadowReported(topic, message);
                    } else {
                        handleTelemetryMessage(topic, message);
                    }
                }

                @Override
                public void deliveryComplete(IMqttDeliveryToken token) {
                    // 发布完成回调
                }
            });

            MqttConnectOptions options = new MqttConnectOptions();
            options.setAutomaticReconnect(true);
            options.setCleanSession(true);
            options.setConnectionTimeout(cfg.getConnectionTimeoutSec());
            options.setKeepAliveInterval(cfg.getKeepAliveIntervalSec());
            options.setMaxInflight(2000);
            if (StringUtils.hasText(cfg.getUsername())) {
                options.setUserName(cfg.getUsername());
            }
            if (StringUtils.hasText(cfg.getPassword())) {
                options.setPassword(cfg.getPassword().toCharArray());
            }

            mqttClient.connect(options);
        } catch (MqttException ex) {
            throw new IllegalStateException("连接 EMQX Broker 失败: " + cfg.getBrokerUrl(), ex);
        }
    }

    public boolean publish(String topic, String payload, int qos) {
        if (mqttClient == null || !mqttClient.isConnected()) {
            log.warn("MQTT 未连接，无法发布消息: topic={}", topic);
            return false;
        }
        try {
            MqttMessage msg = new MqttMessage(payload.getBytes(StandardCharsets.UTF_8));
            msg.setQos(qos);
            msg.setRetained(false);
            mqttClient.publish(topic, msg);
            return true;
        } catch (MqttException ex) {
            log.error("发布 MQTT 消息失败 (topic={}): {}", topic, ex.getMessage());
            return false;
        }
    }

    private void subscribeTopics(ForgePulseProperties.Mqtt cfg) {
        try {
            mqttClient.subscribe(
                    new String[]{cfg.getTelemetryTopic(), SHADOW_REPORTED_TOPIC},
                    new int[]{cfg.getQos(), 1});
            log.info("已订阅 MQTT 主题: {} & {}", cfg.getTelemetryTopic(), SHADOW_REPORTED_TOPIC);
        } catch (MqttException ex) {
            log.error("订阅主题失败: {}", ex.getMessage(), ex);
        }
    }

    private void handleShadowReported(String topic, MqttMessage mqttMessage) {
        String deviceId = extractDeviceIdFromTopic(topic);
        if (!StringUtils.hasText(deviceId)) {
            return;
        }
        String payload = new String(mqttMessage.getPayload(), StandardCharsets.UTF_8);
        ShadowReportedHandler handler = shadowReportedHandlerProvider.getIfAvailable();
        if (handler != null) {
            // 虚拟线程异步处理回执，避免在 Paho 回调线程里阻塞写 MySQL
            Thread.startVirtualThread(() -> handler.onShadowReported(deviceId, payload));
        }
    }

    private void handleTelemetryMessage(String topic, MqttMessage mqttMessage) {
        metrics.recordReceived();
        try {
            String payload = new String(mqttMessage.getPayload(), StandardCharsets.UTF_8);
            TelemetryMessage msg = objectMapper.readValue(payload, TelemetryMessage.class);

            if (!StringUtils.hasText(msg.getDeviceId())) {
                msg.setDeviceId(extractDeviceIdFromTopic(topic));
            }
            if (!StringUtils.hasText(msg.getDeviceId())) {
                metrics.recordParseError();
                return;
            }
            if (!StringUtils.hasText(msg.getLineCode())) {
                msg.setLineCode("UNKNOWN");
            }
            if (!StringUtils.hasText(msg.getStatus())) {
                msg.setStatus("RUNNING");
            }
            if (msg.getTs() == null || msg.getTs() <= 0) {
                msg.setTs(System.currentTimeMillis());
            }

            batchConsumer.offer(msg);
        } catch (Exception ex) {
            metrics.recordParseError();
            log.warn("解析遥测消息失败 (topic={}): {}", topic, ex.getMessage());
        }
    }

    private String extractDeviceIdFromTopic(String topic) {
        if (!StringUtils.hasText(topic)) {
            return null;
        }
        String[] parts = topic.split("/");
        return parts.length >= 2 ? parts[1] : null;
    }

    public boolean isConnected() {
        return mqttClient != null && mqttClient.isConnected();
    }

    @PreDestroy
    public void disconnect() {
        if (mqttClient != null) {
            try {
                if (mqttClient.isConnected()) {
                    mqttClient.disconnect();
                }
                mqttClient.close();
                log.info("MQTT 客户端已断开并释放资源");
            } catch (MqttException ex) {
                log.warn("关闭 MQTT 客户端时发生异常: {}", ex.getMessage());
            }
        }
    }
}
