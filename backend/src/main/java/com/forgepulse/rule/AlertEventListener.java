package com.forgepulse.rule;

import com.forgepulse.entity.AlertEvent;

/**
 * 告警触发事件监听器（供 SSE 实时流等下游组件订阅）。
 */
@FunctionalInterface
public interface AlertEventListener {
    void onAlertTriggered(AlertEvent event);
}
