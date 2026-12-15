package com.forgepulse.shadow;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgepulse.entity.FactoryDevice;
import com.forgepulse.ingest.TelemetryMqttSubscriber;
import com.forgepulse.mapper.FactoryDeviceMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 设备影子与反向控制服务：
 * 1. 下发 STOP / START / SET_RPM 指令：更新 MySQL desired_state 与 desired_version 并发布至 EMQX；
 * 2. 订阅 factory/+/shadow/reported：接收设备回执更新 reported_state 与 reported_version；
 * 3. 离线重连自动同步：通过内存 pendingDesiredShadows 追踪 desired_version > reported_version 的设备，
 *    当设备上线恢复上报遥测或回执旧版本时自动补发未执行的期望态指令。
 */
@Service
public class DeviceShadowService implements ShadowReportedHandler {

    private static final Logger log = LoggerFactory.getLogger(DeviceShadowService.class);
    private static final Set<String> VALID_ACTIONS = Set.of("STOP", "START", "SET_RPM");
    private static final long RESEND_THROTTLE_MS = 2000L;

    private final FactoryDeviceMapper deviceMapper;
    private final TelemetryMqttSubscriber mqttGateway;
    private final ObjectMapper objectMapper;

    private final ConcurrentHashMap<String, PendingShadow> pendingDesiredShadows = new ConcurrentHashMap<>();

    public DeviceShadowService(FactoryDeviceMapper deviceMapper,
                               TelemetryMqttSubscriber mqttGateway,
                               ObjectMapper objectMapper) {
        this.deviceMapper = deviceMapper;
        this.mqttGateway = mqttGateway;
        this.objectMapper = objectMapper;
    }

    @PostConstruct
    public void loadPendingShadowsFromDb() {
        List<FactoryDevice> all = deviceMapper.selectList(null);
        int loaded = 0;
        for (FactoryDevice device : all) {
            long desiredVer = device.getDesiredVersion() == null ? 0L : device.getDesiredVersion();
            long reportedVer = device.getReportedVersion() == null ? 0L : device.getReportedVersion();
            if (desiredVer > reportedVer && StringUtils.hasText(device.getDesiredState())) {
                String payload = buildCommandPayloadFromDesired(device.getDeviceId(), desiredVer, device.getDesiredState());
                if (payload != null) {
                    pendingDesiredShadows.put(device.getDeviceId(), new PendingShadow(desiredVer, payload, 0L));
                    loaded++;
                }
            }
        }
        log.info("设备影子启动初始化完成: 待同步未执行期望态设备数={}", loaded);
    }

    public CommandResult sendCommand(String deviceId, DeviceCommandRequest request) {
        if (request == null || !StringUtils.hasText(request.action())) {
            throw new IllegalArgumentException("action 不能为空，仅支持 STOP / START / SET_RPM");
        }
        String action = request.action().trim().toUpperCase(Locale.ROOT);
        if (!VALID_ACTIONS.contains(action)) {
            throw new IllegalArgumentException("不支持的指令 action=" + action + "，仅支持 STOP / START / SET_RPM");
        }

        FactoryDevice device = findDeviceOrThrow(deviceId);
        Map<String, Object> desired = parseJsonMap(device.getDesiredState());
        double currentTargetRpm = extractDouble(desired.get("targetRpm"), 1500.0);

        String commandId = "CMD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        long nextVersion = (device.getDesiredVersion() == null ? 0L : device.getDesiredVersion()) + 1L;
        long nowMs = System.currentTimeMillis();

        switch (action) {
            case "STOP" -> {
                desired.put("mode", "STOPPED");
                desired.put("targetRpm", 0);
            }
            case "START" -> {
                desired.put("mode", "RUNNING");
                double resumeRpm = request.targetRpm() != null && request.targetRpm() > 0
                        ? request.targetRpm()
                        : (currentTargetRpm > 0 ? currentTargetRpm : 1500.0);
                desired.put("targetRpm", resumeRpm);
            }
            case "SET_RPM" -> {
                if (request.targetRpm() == null || request.targetRpm() <= 0 || request.targetRpm() > 10000) {
                    throw new IllegalArgumentException("SET_RPM 指令要求 targetRpm 在 (0, 10000] 范围内");
                }
                desired.put("mode", "RUNNING");
                desired.put("targetRpm", request.targetRpm());
            }
            default -> throw new IllegalArgumentException("不支持的指令: " + action);
        }
        desired.put("lastAction", action);
        desired.put("commandId", commandId);
        desired.put("updatedAt", nowMs);

        String desiredJson = writeJson(desired);
        device.setDesiredState(desiredJson);
        device.setDesiredVersion(nextVersion);
        deviceMapper.updateById(device);

        Map<String, Object> commandMsg = new LinkedHashMap<>();
        commandMsg.put("commandId", commandId);
        commandMsg.put("deviceId", deviceId);
        commandMsg.put("action", action);
        commandMsg.put("targetRpm", desired.get("targetRpm"));
        commandMsg.put("mode", desired.get("mode"));
        commandMsg.put("desiredVersion", nextVersion);
        commandMsg.put("desiredState", desired);
        commandMsg.put("ts", nowMs);
        String commandPayload = writeJson(commandMsg);

        // 先登记待同步状态，再尝试即时下发；即使设备当前离线，重连后也会自动同步
        pendingDesiredShadows.put(deviceId, new PendingShadow(nextVersion, commandPayload, nowMs));
        boolean published = publishCommand(deviceId, commandPayload);

        log.info("设备影子指令已落库并下发: deviceId={}, action={}, desiredVersion={}, published={}",
                deviceId, action, nextVersion, published);

        return new CommandResult(
                commandId,
                deviceId,
                action,
                nextVersion,
                device.getReportedVersion() == null ? 0L : device.getReportedVersion(),
                published,
                desiredJson,
                device.getReportedState()
        );
    }

    @Override
    public void onShadowReported(String deviceId, String payload) {
        try {
            FactoryDevice device = deviceMapper.selectOne(
                    new LambdaQueryWrapper<FactoryDevice>().eq(FactoryDevice::getDeviceId, deviceId));
            if (device == null) {
                log.warn("收到未知设备的影子回执: deviceId={}", deviceId);
                return;
            }

            JsonNode root = objectMapper.readTree(payload);
            long reportedVersion = root.path("reportedVersion").asLong(
                    device.getReportedVersion() == null ? 0L : device.getReportedVersion());

            device.setReportedState(payload);
            device.setReportedVersion(reportedVersion);
            device.setLastSeenAt(LocalDateTime.now());
            deviceMapper.updateById(device);

            long desiredVersion = device.getDesiredVersion() == null ? 0L : device.getDesiredVersion();
            if (reportedVersion >= desiredVersion) {
                pendingDesiredShadows.remove(deviceId);
                log.info("设备影子已同步一致: deviceId={}, version={}", deviceId, reportedVersion);
            } else {
                // 设备回执版本落后于期望版本，主动补发一次最新期望态
                syncPendingShadowIfNeeded(deviceId);
            }
        } catch (Exception ex) {
            log.error("处理设备影子回执失败 (deviceId={}): {}", deviceId, ex.getMessage());
        }
    }

    /**
     * 设备遥测到达或重连时 O(1) 检查是否存在未执行的期望态，若是则按节流策略自动下发。
     */
    public void syncPendingShadowIfNeeded(String deviceId) {
        PendingShadow pending = pendingDesiredShadows.get(deviceId);
        if (pending == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - pending.lastSentAtMs < RESEND_THROTTLE_MS) {
            return;
        }
        // CAS 更新时间戳避免并发重复重发
        PendingShadow updated = new PendingShadow(pending.desiredVersion, pending.commandPayload, now);
        if (pendingDesiredShadows.replace(deviceId, pending, updated)) {
            boolean published = publishCommand(deviceId, pending.commandPayload);
            if (published) {
                log.info("检测到设备上线/遥测，自动同步未执行期望态: deviceId={}, desiredVersion={}",
                        deviceId, pending.desiredVersion);
            }
        }
    }

    public int getPendingSyncCount() {
        return pendingDesiredShadows.size();
    }

    public FactoryDevice findDeviceOrThrow(String deviceId) {
        FactoryDevice device = deviceMapper.selectOne(
                new LambdaQueryWrapper<FactoryDevice>().eq(FactoryDevice::getDeviceId, deviceId));
        if (device == null) {
            throw new NoSuchElementException("设备不存在: deviceId=" + deviceId);
        }
        return device;
    }

    private boolean publishCommand(String deviceId, String commandPayload) {
        String topic = "factory/" + deviceId + "/command";
        return mqttGateway.publish(topic, commandPayload, 1);
    }

    private String buildCommandPayloadFromDesired(String deviceId, long desiredVersion, String desiredJson) {
        try {
            Map<String, Object> desired = parseJsonMap(desiredJson);
            String mode = String.valueOf(desired.getOrDefault("mode", "RUNNING"));
            String action = String.valueOf(desired.getOrDefault("lastAction",
                    "STOPPED".equalsIgnoreCase(mode) ? "STOP" : "SET_RPM"));
            Map<String, Object> commandMsg = new LinkedHashMap<>();
            commandMsg.put("commandId", desired.getOrDefault("commandId", "SYNC-" + desiredVersion));
            commandMsg.put("deviceId", deviceId);
            commandMsg.put("action", action);
            commandMsg.put("targetRpm", desired.getOrDefault("targetRpm", 1500));
            commandMsg.put("mode", mode);
            commandMsg.put("desiredVersion", desiredVersion);
            commandMsg.put("desiredState", desired);
            commandMsg.put("ts", System.currentTimeMillis());
            return writeJson(commandMsg);
        } catch (Exception ex) {
            return null;
        }
    }

    private Map<String, Object> parseJsonMap(String json) {
        if (!StringUtils.hasText(json)) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            return new LinkedHashMap<>();
        }
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            throw new IllegalStateException("JSON 序列化失败", ex);
        }
    }

    private static double extractDouble(Object raw, double fallback) {
        if (raw instanceof Number n) {
            return n.doubleValue();
        }
        if (raw instanceof String s) {
            try {
                return Double.parseDouble(s);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private record PendingShadow(long desiredVersion, String commandPayload, long lastSentAtMs) {
    }

    public record DeviceCommandRequest(String action, Double targetRpm) {
    }

    public record CommandResult(
            String commandId,
            String deviceId,
            String action,
            long desiredVersion,
            long reportedVersion,
            boolean published,
            String desiredState,
            String reportedState
    ) {
    }
}
