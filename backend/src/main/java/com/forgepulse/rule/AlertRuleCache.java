package com.forgepulse.rule;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.forgepulse.entity.AlertRule;
import com.forgepulse.mapper.AlertRuleMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 告警规则本地无锁只读快照缓存。
 * <p>
 * 规则 CRUD 变更时调用 {@link #refresh()} 原子替换快照，遥测消费热路径零 MySQL 查询。
 */
@Component
public class AlertRuleCache {

    private static final Logger log = LoggerFactory.getLogger(AlertRuleCache.class);

    private final AlertRuleMapper alertRuleMapper;
    private volatile RuleSnapshot snapshot = RuleSnapshot.EMPTY;

    public AlertRuleCache(AlertRuleMapper alertRuleMapper) {
        this.alertRuleMapper = alertRuleMapper;
    }

    @PostConstruct
    public void refresh() {
        List<AlertRule> enabledRules = alertRuleMapper.selectList(
                new LambdaQueryWrapper<AlertRule>()
                        .eq(AlertRule::getEnabled, true)
                        .orderByAsc(AlertRule::getId));

        Map<String, List<AlertRule>> byDevice = new HashMap<>();
        Map<String, List<AlertRule>> byLine = new HashMap<>();

        for (AlertRule rule : enabledRules) {
            if ("DEVICE".equalsIgnoreCase(rule.getScopeType()) && StringUtils.hasText(rule.getDeviceId())) {
                byDevice.computeIfAbsent(rule.getDeviceId(), k -> new ArrayList<>()).add(rule);
            } else if ("LINE".equalsIgnoreCase(rule.getScopeType()) && StringUtils.hasText(rule.getLineCode())) {
                byLine.computeIfAbsent(rule.getLineCode(), k -> new ArrayList<>()).add(rule);
            }
        }

        // 冻结为不可变视图，确保并发读绝对安全
        Map<String, List<AlertRule>> frozenDevice = new HashMap<>(byDevice.size());
        byDevice.forEach((k, v) -> frozenDevice.put(k, List.copyOf(v)));
        Map<String, List<AlertRule>> frozenLine = new HashMap<>(byLine.size());
        byLine.forEach((k, v) -> frozenLine.put(k, List.copyOf(v)));

        this.snapshot = new RuleSnapshot(
                Collections.unmodifiableMap(frozenDevice),
                Collections.unmodifiableMap(frozenLine),
                enabledRules.size());

        log.info("告警规则本地缓存已刷新: 启用规则总数={} (设备级索引={}, 产线级索引={})",
                enabledRules.size(), frozenDevice.size(), frozenLine.size());
    }

    public List<AlertRule> matchRules(String deviceId, String lineCode) {
        RuleSnapshot current = this.snapshot;
        List<AlertRule> deviceRules = current.byDevice.getOrDefault(deviceId, List.of());
        List<AlertRule> lineRules = current.byLine.getOrDefault(lineCode, List.of());
        if (deviceRules.isEmpty()) {
            return lineRules;
        }
        if (lineRules.isEmpty()) {
            return deviceRules;
        }
        List<AlertRule> combined = new ArrayList<>(deviceRules.size() + lineRules.size());
        combined.addAll(deviceRules);
        combined.addAll(lineRules);
        return combined;
    }

    public int getActiveRuleCount() {
        return this.snapshot.totalEnabled;
    }

    private record RuleSnapshot(
            Map<String, List<AlertRule>> byDevice,
            Map<String, List<AlertRule>> byLine,
            int totalEnabled
    ) {
        static final RuleSnapshot EMPTY = new RuleSnapshot(Map.of(), Map.of(), 0);
    }
}
