package com.forgepulse.controller;

import com.forgepulse.oee.OeeService;
import com.forgepulse.oee.OeeService.OeeSummaryResponse;
import com.forgepulse.oee.OeeService.OeeTrendResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 实时 OEE（设备综合效率）查询接口。
 */
@RestController
@RequestMapping("/api/oee")
public class OeeController {

    private final OeeService oeeService;

    public OeeController(OeeService oeeService) {
        this.oeeService = oeeService;
    }

    @GetMapping("/summary")
    public OeeSummaryResponse summary(@RequestParam(required = false) String lineCode,
                                      @RequestParam(defaultValue = "8") int hours) {
        return oeeService.getSummary(lineCode, hours);
    }

    @GetMapping("/trend")
    public OeeTrendResponse trend(@RequestParam String deviceId,
                                  @RequestParam(defaultValue = "2") int hours,
                                  @RequestParam(required = false) Integer bucketMinutes) {
        return oeeService.getDeviceTrend(deviceId, hours, bucketMinutes);
    }
}
