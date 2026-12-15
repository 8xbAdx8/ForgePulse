package com.forgepulse.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.forgepulse.entity.FactoryDevice;
import com.forgepulse.ingest.TelemetryBatchConsumer;
import com.forgepulse.mapper.FactoryDeviceMapper;
import com.forgepulse.shadow.DeviceShadowService;
import com.forgepulse.shadow.DeviceShadowService.CommandResult;
import com.forgepulse.shadow.DeviceShadowService.DeviceCommandRequest;
import com.forgepulse.storage.TdengineTelemetryRepository;
import com.forgepulse.storage.TdengineTelemetryRepository.TelemetryPoint;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 设备台账、在线状态、TDengine 实时遥测查询与设备影子控制接口。
 */
@RestController
@RequestMapping("/api/devices")
public class DeviceController {

    private final FactoryDeviceMapper deviceMapper;
    private final TelemetryBatchConsumer batchConsumer;
    private final DeviceShadowService deviceShadowService;
    private final TdengineTelemetryRepository telemetryRepository;

    public DeviceController(FactoryDeviceMapper deviceMapper,
                            TelemetryBatchConsumer batchConsumer,
                            DeviceShadowService deviceShadowService,
                            TdengineTelemetryRepository telemetryRepository) {
        this.deviceMapper = deviceMapper;
        this.batchConsumer = batchConsumer;
        this.deviceShadowService = deviceShadowService;
        this.telemetryRepository = telemetryRepository;
    }

    @GetMapping
    public List<DeviceSummary> listDevices(@RequestParam(required = false) String lineCode) {
        LambdaQueryWrapper<FactoryDevice> query = new LambdaQueryWrapper<FactoryDevice>()
                .orderByAsc(FactoryDevice::getDeviceId);
        if (StringUtils.hasText(lineCode)) {
            query.eq(FactoryDevice::getLineCode, lineCode);
        }
        return deviceMapper.selectList(query).stream()
                .map(this::toSummary)
                .toList();
    }

    @GetMapping("/{deviceId}")
    public DeviceSummary getDevice(@PathVariable String deviceId) {
        FactoryDevice device = deviceShadowService.findDeviceOrThrow(deviceId);
        return toSummary(device);
    }

    @PostMapping("/{deviceId}/command")
    public CommandResult sendCommand(@PathVariable String deviceId,
                                     @RequestBody DeviceCommandRequest request) {
        return deviceShadowService.sendCommand(deviceId, request);
    }

    @GetMapping("/{deviceId}/telemetry")
    public List<TelemetryPoint> getRecentTelemetry(@PathVariable String deviceId,
                                                   @RequestParam(defaultValue = "30") int minutes,
                                                   @RequestParam(defaultValue = "120") int limit) {
        deviceShadowService.findDeviceOrThrow(deviceId);
        return telemetryRepository.queryRecentTelemetry(deviceId, minutes, limit);
    }

    private DeviceSummary toSummary(FactoryDevice d) {
        long desiredVer = d.getDesiredVersion() == null ? 0L : d.getDesiredVersion();
        long reportedVer = d.getReportedVersion() == null ? 0L : d.getReportedVersion();
        return new DeviceSummary(
                d.getDeviceId(),
                d.getDeviceName(),
                d.getLineCode(),
                d.getDeviceType(),
                d.getIdealCycleTimeSec(),
                batchConsumer.isDeviceOnline(d.getDeviceId()),
                d.getDesiredState(),
                d.getReportedState(),
                desiredVer,
                reportedVer,
                desiredVer <= reportedVer,
                d.getLastSeenAt()
        );
    }

    public record DeviceSummary(
            String deviceId,
            String deviceName,
            String lineCode,
            String deviceType,
            BigDecimal idealCycleTimeSec,
            boolean online,
            String desiredState,
            String reportedState,
            long desiredVersion,
            long reportedVersion,
            boolean shadowSynced,
            LocalDateTime lastSeenAt
    ) {
    }
}
