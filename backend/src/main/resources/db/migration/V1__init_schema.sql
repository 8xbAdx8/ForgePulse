-- ForgePulse 核心元数据库 Schema（MySQL 8.4）

CREATE TABLE IF NOT EXISTS factory_device (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    device_id VARCHAR(64) NOT NULL COMMENT '设备唯一编码（如 DEV-L1-001）',
    device_name VARCHAR(128) NOT NULL COMMENT '设备名称',
    line_code VARCHAR(32) NOT NULL COMMENT '所属产线编码（如 LINE-A）',
    device_type VARCHAR(64) NOT NULL DEFAULT 'CNC_LATHE' COMMENT '设备类型',
    ideal_cycle_time_sec DECIMAL(10, 3) NOT NULL COMMENT '理论节拍（秒/件）',
    desired_state JSON NULL COMMENT '设备影子期望态 JSON',
    reported_state JSON NULL COMMENT '设备影子实际回执态 JSON',
    desired_version BIGINT NOT NULL DEFAULT 0 COMMENT '期望态版本号',
    reported_version BIGINT NOT NULL DEFAULT 0 COMMENT '实际态版本号',
    last_seen_at DATETIME(3) NULL COMMENT '最近心跳时间',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_device_id (device_id),
    KEY idx_line_code (line_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='工业设备台账与设备影子表';

CREATE TABLE IF NOT EXISTS alert_rule (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    rule_name VARCHAR(128) NOT NULL COMMENT '规则名称',
    scope_type VARCHAR(16) NOT NULL COMMENT '作用范围：LINE / DEVICE',
    line_code VARCHAR(32) NULL COMMENT '产线编码（scope_type=LINE 时必填）',
    device_id VARCHAR(64) NULL COMMENT '设备编码（scope_type=DEVICE 时必填）',
    metric_name VARCHAR(32) NOT NULL COMMENT '监控指标：temperature / vibration / rpm',
    operator VARCHAR(8) NOT NULL COMMENT '比较符：> / < / >= / <=',
    threshold DECIMAL(12, 4) NOT NULL COMMENT '告警阈值',
    consecutive_count INT NOT NULL DEFAULT 3 COMMENT '连续超限触发次数',
    cooldown_seconds INT NOT NULL DEFAULT 60 COMMENT '告警静默期（秒）',
    severity VARCHAR(16) NOT NULL DEFAULT 'WARNING' COMMENT '告警级别：INFO / WARNING / CRITICAL',
    enabled TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否启用：1启用 0停用',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_rule_enabled_scope (enabled, scope_type, line_code, device_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='动态告警规则表';

CREATE TABLE IF NOT EXISTS alert_event (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    rule_id BIGINT NOT NULL COMMENT '命中的规则ID',
    rule_name VARCHAR(128) NOT NULL COMMENT '规则名称快照',
    device_id VARCHAR(64) NOT NULL COMMENT '触发设备编码',
    line_code VARCHAR(32) NOT NULL COMMENT '所属产线编码',
    metric_name VARCHAR(32) NOT NULL COMMENT '触发指标',
    metric_value DECIMAL(12, 4) NOT NULL COMMENT '触发时采集值',
    threshold DECIMAL(12, 4) NOT NULL COMMENT '规则阈值快照',
    severity VARCHAR(16) NOT NULL DEFAULT 'WARNING' COMMENT '告警级别',
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN' COMMENT '事件状态：OPEN / ACKED',
    message VARCHAR(512) NOT NULL COMMENT '告警详情描述',
    triggered_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '触发时间',
    acked_at DATETIME(3) NULL COMMENT '人工确认时间',
    acked_by VARCHAR(64) NULL COMMENT '确认人',
    ack_note VARCHAR(255) NULL COMMENT '确认备注',
    PRIMARY KEY (id),
    KEY idx_event_device_time (device_id, triggered_at),
    KEY idx_event_status_time (status, triggered_at),
    KEY idx_event_rule (rule_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='告警事件历史表';
