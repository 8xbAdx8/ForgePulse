package com.forgepulse.rule;

import com.forgepulse.entity.AlertEvent;
import com.forgepulse.entity.AlertRule;
import com.forgepulse.mapper.AlertEventMapper;
import com.forgepulse.model.TelemetryMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 实时规则评估与 Redis 防抖告警收敛引擎：
 * 1. 基于内存快照 {@link AlertRuleCache} 零 DB 匹配规则；
 * 2. 使用 Redis 计数记录每台设备每条规则的连续超限次数（未超限立即归零）；
 * 3. 达到 consecutive_count 时，通过 Redis 原子 SET NX EX 抢占静默期锁，防止告警风暴；
 * 4. 仅在抢锁成功时生成 AlertEvent 落库 MySQL 并通知下游监听器（如 SSE）。
 */
@Service
public class RuleEvaluatorService {

    private static final Logger log = LoggerFactory.getLogger(RuleEvaluatorService.class);
    private static final String STREAK_KEY_PREFIX = "forgepulse:alert:streak:";
    private static final String COOLDOWN_KEY_PREFIX = "forgepulse:alert:cooldown:";
    private static final Duration STREAK_TTL = Duration.ofHours(1);

    private final AlertRuleCache ruleCache;
    private final StringRedisTemplate redisTemplate;
    private final AlertEventMapper alertEventMapper;
    private final ObjectProvider<AlertEventListener> listeners;

    private final AtomicLong alertsTriggeredTotal = new AtomicLong(0);
    private final AtomicLong alertsSuppressedTotal = new AtomicLong(0);

    public RuleEvaluatorService(AlertRuleCache ruleCache,
                                StringRedisTemplate redisTemplate,
                                AlertEventMapper alertEventMapper,
                                ObjectProvider<AlertEventListener> listeners) {
        this.ruleCache = ruleCache;
        this.redisTemplate = redisTemplate;
        this.alertEventMapper = alertEventMapper;
        this.listeners = listeners;
    }

    public void evaluateBatch(List<TelemetryMessage> batch) {
        if (batch == null || batch.isEmpty() || ruleCache.getActiveRuleCount() == 0) {
            return;
        }
        for (TelemetryMessage msg : batch) {
            evaluateSingle(msg);
        }
    }

    public void evaluateSingle(TelemetryMessage msg) {
        List<AlertRule> matchedRules = ruleCache.matchRules(msg.getDeviceId(), msg.getLineCode());
        if (matchedRules.isEmpty()) {
            return;
        }

        for (AlertRule rule : matchedRules) {
            Double metricVal = extractMetric(msg, rule.getMetricName());
            if (metricVal == null) {
                continue;
            }
            double threshold = rule.getThreshold().doubleValue();
            boolean violated = compare(metricVal, rule.getOperator(), threshold);
            String streakKey = STREAK_KEY_PREFIX + rule.getId() + ":" + msg.getDeviceId();

            if (!violated) {
                // 未超限则立即归零连续计数
                redisTemplate.delete(streakKey);
                continue;
            }

            Long streak = redisTemplate.opsForValue().increment(streakKey);
            redisTemplate.expire(streakKey, STREAK_TTL);

            int required = Math.max(1, rule.getConsecutiveCount() == null ? 1 : rule.getConsecutiveCount());
            if (streak != null && streak >= required) {
                tryTriggerAlert(rule, msg, metricVal, streakKey);
            }
        }
    }

    private void tryTriggerAlert(AlertRule rule, TelemetryMessage msg, double metricVal, String streakKey) {
        int cooldownSeconds = rule.getCooldownSeconds() == null ? 0 : rule.getCooldownSeconds();
        if (cooldownSeconds > 0) {
            String cooldownKey = COOLDOWN_KEY_PREFIX + rule.getId() + ":" + msg.getDeviceId();
            Boolean acquired = redisTemplate.opsForValue()
                    .setIfAbsent(cooldownKey, String.valueOf(msg.getTs()), Duration.ofSeconds(cooldownSeconds));
            if (!Boolean.TRUE.equals(acquired)) {
                alertsSuppressedTotal.incrementAndGet();
                return;
            }
        }

        // 触发告警后清零连续计数，待静默期结束后需重新连续超限才会再次告警
        redisTemplate.delete(streakKey);

        AlertEvent event = new AlertEvent();
        event.setRuleId(rule.getId());
        event.setRuleName(rule.getRuleName());
        event.setDeviceId(msg.getDeviceId());
        event.setLineCode(msg.getLineCode());
        event.setMetricName(rule.getMetricName());
        event.setMetricValue(BigDecimal.valueOf(metricVal).setScale(4, RoundingMode.HALF_UP));
        event.setThreshold(rule.getThreshold());
        event.setSeverity(rule.getSeverity());
        event.setStatus("OPEN");
        event.setMessage(String.format(Locale.ROOT,
                "[%s] 设备 %s (%s) 指标 %s=%.2f 连续 %d 次满足 %s %.2f",
                rule.getSeverity(), msg.getDeviceId(), msg.getLineCode(),
                rule.getMetricName(), metricVal, rule.getConsecutiveCount(),
                rule.getOperator(), rule.getThreshold().doubleValue()));
        event.setTriggeredAt(LocalDateTime.ofInstant(
                Instant.ofEpochMilli(msg.getTs()), ZoneId.systemDefault()));

        alertEventMapper.insert(event);
        alertsTriggeredTotal.incrementAndGet();
        log.warn("触发告警落库: id={}, rule={}, device={}, metric={}={}, cooldown={}s",
                event.getId(), rule.getRuleName(), msg.getDeviceId(),
                rule.getMetricName(), metricVal, cooldownSeconds);

        listeners.forEach(listener -> {
            try {
                listener.onAlertTriggered(event);
            } catch (Exception ex) {
                log.debug("告警监听器处理异常: {}", ex.getMessage());
            }
        });
    }

    public static Double extractMetric(TelemetryMessage msg, String metricName) {
        if (metricName == null) {
            return null;
        }
        return switch (metricName.toLowerCase(Locale.ROOT)) {
            case "temperature" -> msg.getTemperature();
            case "vibration" -> msg.getVibration();
            case "rpm" -> msg.getRpm();
            default -> null;
        };
    }

    public static boolean compare(double value, String operator, double threshold) {
        if (operator == null) {
            return false;
        }
        return switch (operator.trim()) {
            case ">" -> value > threshold;
            case ">=" -> value >= threshold;
            case "<" -> value < threshold;
            case "<=" -> value <= threshold;
            default -> false;
        };
    }

    public long getAlertsTriggeredTotal() {
        return alertsTriggeredTotal.get();
    }

    public long getAlertsSuppressedTotal() {
        return alertsSuppressedTotal.get();
    }
}
