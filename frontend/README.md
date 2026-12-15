# ForgePulse Frontend

Vue 3.5 + TypeScript + Vite + Element Plus + ECharts 工业监控工作台，包含：
- **产线实时大屏**（`/`）：实时在线率/告警/OEE KPI、ECharts OEE 仪表盘与趋势折线图、SSE 实时告警流。
- **设备监控与影子控制**（`/devices`）：设备台账列表、TDengine 实时温振曲线、`START`/`STOP`/`SET_RPM` 反向控制与期望态/实际态对比。
- **告警规则与事件中心**（`/alerts`）：动态规则 CRUD 与一键启停、历史告警查询与人工 ACK。

## 本地开发
```bash
npm install
npm run dev
```

## 生产构建
```bash
npm run build
```
