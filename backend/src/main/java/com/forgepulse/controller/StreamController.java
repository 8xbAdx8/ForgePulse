package com.forgepulse.controller;

import com.forgepulse.stream.DashboardSseService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 实时监控数据流接口（SSE）。
 */
@RestController
@RequestMapping("/api/stream")
public class StreamController {

    private final DashboardSseService sseService;

    public StreamController(DashboardSseService sseService) {
        this.sseService = sseService;
    }

    @GetMapping(value = "/dashboard", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter dashboardStream() {
        return sseService.subscribe();
    }
}
