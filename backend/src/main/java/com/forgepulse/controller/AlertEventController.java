package com.forgepulse.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.forgepulse.entity.AlertEvent;
import com.forgepulse.mapper.AlertEventMapper;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * 告警事件查询与人工确认（ACK）接口。
 */
@RestController
@RequestMapping("/api/alerts")
public class AlertEventController {

    private final AlertEventMapper alertEventMapper;

    public AlertEventController(AlertEventMapper alertEventMapper) {
        this.alertEventMapper = alertEventMapper;
    }

    @GetMapping
    public List<AlertEvent> listAlerts(@RequestParam(required = false) String status,
                                       @RequestParam(required = false) String deviceId,
                                       @RequestParam(required = false) String lineCode,
                                       @RequestParam(defaultValue = "100") int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        LambdaQueryWrapper<AlertEvent> query = new LambdaQueryWrapper<AlertEvent>()
                .orderByDesc(AlertEvent::getTriggeredAt)
                .orderByDesc(AlertEvent::getId)
                .last("LIMIT " + safeLimit);

        if (StringUtils.hasText(status)) {
            query.eq(AlertEvent::getStatus, status.trim().toUpperCase());
        }
        if (StringUtils.hasText(deviceId)) {
            query.eq(AlertEvent::getDeviceId, deviceId.trim());
        }
        if (StringUtils.hasText(lineCode)) {
            query.eq(AlertEvent::getLineCode, lineCode.trim());
        }
        return alertEventMapper.selectList(query);
    }

    @PostMapping("/{id}/ack")
    public AlertEvent acknowledge(@PathVariable Long id, @RequestBody(required = false) AckRequest request) {
        AlertEvent event = alertEventMapper.selectById(id);
        if (event == null) {
            throw new NoSuchElementException("告警事件不存在: id=" + id);
        }
        if (!"ACKED".equalsIgnoreCase(event.getStatus())) {
            event.setStatus("ACKED");
            event.setAckedAt(LocalDateTime.now());
            event.setAckedBy(request != null && StringUtils.hasText(request.ackedBy())
                    ? request.ackedBy().trim() : "operator");
            event.setAckNote(request != null && StringUtils.hasText(request.ackNote())
                    ? request.ackNote().trim() : "已人工确认");
            alertEventMapper.updateById(event);
        }
        return alertEventMapper.selectById(id);
    }

    public record AckRequest(String ackedBy, String ackNote) {
    }
}
