-- 初始化典型工业产线告警规则（可通过 REST API 动态增删改查）

INSERT INTO alert_rule (rule_name, scope_type, line_code, device_id, metric_name, operator, threshold, consecutive_count, cooldown_seconds, severity, enabled)
VALUES
('A线设备连续高温预警', 'LINE', 'LINE-A', NULL, 'temperature', '>', 85.0000, 3, 60, 'CRITICAL', 1),
('B线设备连续高温预警', 'LINE', 'LINE-B', NULL, 'temperature', '>', 85.0000, 3, 60, 'CRITICAL', 1),
('C线设备连续高温预警', 'LINE', 'LINE-C', NULL, 'temperature', '>', 88.0000, 3, 60, 'CRITICAL', 1),
('A线主轴异常剧烈振动', 'LINE', 'LINE-A', NULL, 'vibration', '>', 4.0000, 3, 60, 'WARNING', 1);
