package com.forgepulse.controller;

import com.forgepulse.entity.AlertRule;
import com.forgepulse.service.AlertRuleService;
import com.forgepulse.service.AlertRuleService.AlertRuleRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/rules")
public class AlertRuleController {

    private final AlertRuleService alertRuleService;

    public AlertRuleController(AlertRuleService alertRuleService) {
        this.alertRuleService = alertRuleService;
    }

    @GetMapping
    public List<AlertRule> list(@RequestParam(required = false) String lineCode,
                                @RequestParam(required = false) String deviceId,
                                @RequestParam(required = false) Boolean enabled) {
        return alertRuleService.listRules(lineCode, deviceId, enabled);
    }

    @GetMapping("/{id}")
    public AlertRule get(@PathVariable Long id) {
        return alertRuleService.getRule(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AlertRule create(@RequestBody AlertRuleRequest request) {
        return alertRuleService.createRule(request);
    }

    @PutMapping("/{id}")
    public AlertRule update(@PathVariable Long id, @RequestBody AlertRuleRequest request) {
        return alertRuleService.updateRule(id, request);
    }

    @PatchMapping("/{id}/enabled")
    public AlertRule toggle(@PathVariable Long id, @RequestBody Map<String, Boolean> body) {
        Boolean enabled = body.get("enabled");
        if (enabled == null) {
            throw new IllegalArgumentException("必须提供 enabled 字段");
        }
        return alertRuleService.setEnabled(id, enabled);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        alertRuleService.deleteRule(id);
    }
}
