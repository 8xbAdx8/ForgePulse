package com.forgepulse.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.forgepulse.entity.AlertRule;
import com.forgepulse.mapper.AlertRuleMapper;
import com.forgepulse.rule.AlertRuleCache;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Set;

@Service
public class AlertRuleService {

    private static final Set<String> VALID_SCOPES = Set.of("LINE", "DEVICE");
    private static final Set<String> VALID_METRICS = Set.of("temperature", "vibration", "rpm");
    private static final Set<String> VALID_OPERATORS = Set.of(">", ">=", "<", "<=");
    private static final Set<String> VALID_SEVERITIES = Set.of("INFO", "WARNING", "CRITICAL");

    private final AlertRuleMapper alertRuleMapper;
    private final AlertRuleCache alertRuleCache;

    public AlertRuleService(AlertRuleMapper alertRuleMapper, AlertRuleCache alertRuleCache) {
        this.alertRuleMapper = alertRuleMapper;
        this.alertRuleCache = alertRuleCache;
    }

    public List<AlertRule> listRules(String lineCode, String deviceId, Boolean enabled) {
        LambdaQueryWrapper<AlertRule> query = new LambdaQueryWrapper<AlertRule>()
                .orderByDesc(AlertRule::getId);
        if (StringUtils.hasText(lineCode)) {
            query.eq(AlertRule::getLineCode, lineCode);
        }
        if (StringUtils.hasText(deviceId)) {
            query.eq(AlertRule::getDeviceId, deviceId);
        }
        if (enabled != null) {
            query.eq(AlertRule::getEnabled, enabled);
        }
        return alertRuleMapper.selectList(query);
    }

    public AlertRule getRule(Long id) {
        AlertRule rule = alertRuleMapper.selectById(id);
        if (rule == null) {
            throw new NoSuchElementException("告警规则不存在: id=" + id);
        }
        return rule;
    }

    public AlertRule createRule(AlertRuleRequest req) {
        AlertRule rule = new AlertRule();
        applyAndValidate(rule, req);
        alertRuleMapper.insert(rule);
        alertRuleCache.refresh();
        return alertRuleMapper.selectById(rule.getId());
    }

    public AlertRule updateRule(Long id, AlertRuleRequest req) {
        AlertRule existing = getRule(id);
        applyAndValidate(existing, req);
        alertRuleMapper.updateById(existing);
        alertRuleCache.refresh();
        return alertRuleMapper.selectById(id);
    }

    public AlertRule setEnabled(Long id, boolean enabled) {
        AlertRule existing = getRule(id);
        existing.setEnabled(enabled);
        alertRuleMapper.updateById(existing);
        alertRuleCache.refresh();
        return alertRuleMapper.selectById(id);
    }

    public void deleteRule(Long id) {
        getRule(id);
        alertRuleMapper.deleteById(id);
        alertRuleCache.refresh();
    }

    private void applyAndValidate(AlertRule target, AlertRuleRequest req) {
        if (!StringUtils.hasText(req.ruleName())) {
            throw new IllegalArgumentException("ruleName 不能为空");
        }
        String scope = req.scopeType() == null ? "" : req.scopeType().trim().toUpperCase(Locale.ROOT);
        if (!VALID_SCOPES.contains(scope)) {
            throw new IllegalArgumentException("scopeType 仅支持 LINE 或 DEVICE");
        }
        if ("LINE".equals(scope) && !StringUtils.hasText(req.lineCode())) {
            throw new IllegalArgumentException("scopeType=LINE 时必须提供 lineCode");
        }
        if ("DEVICE".equals(scope) && !StringUtils.hasText(req.deviceId())) {
            throw new IllegalArgumentException("scopeType=DEVICE 时必须提供 deviceId");
        }

        String metric = req.metricName() == null ? "" : req.metricName().trim().toLowerCase(Locale.ROOT);
        if (!VALID_METRICS.contains(metric)) {
            throw new IllegalArgumentException("metricName 仅支持 temperature / vibration / rpm");
        }

        String op = req.operator() == null ? "" : req.operator().trim();
        if (!VALID_OPERATORS.contains(op)) {
            throw new IllegalArgumentException("operator 仅支持 > / >= / < / <=");
        }
        if (req.threshold() == null) {
            throw new IllegalArgumentException("threshold 不能为空");
        }

        int consecutive = req.consecutiveCount() == null ? 3 : req.consecutiveCount();
        if (consecutive < 1 || consecutive > 100) {
            throw new IllegalArgumentException("consecutiveCount 必须在 1~100 之间");
        }
        int cooldown = req.cooldownSeconds() == null ? 60 : req.cooldownSeconds();
        if (cooldown < 0 || cooldown > 86400) {
            throw new IllegalArgumentException("cooldownSeconds 必须在 0~86400 之间");
        }

        String severity = StringUtils.hasText(req.severity())
                ? req.severity().trim().toUpperCase(Locale.ROOT)
                : "WARNING";
        if (!VALID_SEVERITIES.contains(severity)) {
            throw new IllegalArgumentException("severity 仅支持 INFO / WARNING / CRITICAL");
        }

        target.setRuleName(req.ruleName().trim());
        target.setScopeType(scope);
        target.setLineCode("LINE".equals(scope) ? req.lineCode().trim() : null);
        target.setDeviceId("DEVICE".equals(scope) ? req.deviceId().trim() : null);
        target.setMetricName(metric);
        target.setOperator(op);
        target.setThreshold(req.threshold());
        target.setConsecutiveCount(consecutive);
        target.setCooldownSeconds(cooldown);
        target.setSeverity(severity);
        target.setEnabled(req.enabled() == null ? Boolean.TRUE : req.enabled());
    }

    public record AlertRuleRequest(
            String ruleName,
            String scopeType,
            String lineCode,
            String deviceId,
            String metricName,
            String operator,
            BigDecimal threshold,
            Integer consecutiveCount,
            Integer cooldownSeconds,
            String severity,
            Boolean enabled
    ) {
    }
}
