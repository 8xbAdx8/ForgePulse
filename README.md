# ForgePulse

准生产级工业物联网（IIoT）平台：**工业设备高频采集、实时 OEE 计算、动态规则防抖告警与设备影子控制平台**。

## 技术栈
- **后端**：JDK 21（开启虚拟线程 `spring.threads.virtual.enabled=true`）+ Spring Boot 3.5.3 + MyBatis-Plus 3.5 + Flyway + Eclipse Paho (MQTT) + TDengine 3 WebSocket JDBC
- **中间件**：MySQL 8.4 LTS、Redis 7、EMQX 5、TDengine 3（根目录 `docker-compose.yml` 全栈编排 + 健康检查）
- **前端**：Vue 3.5 + TypeScript + Vite + Element Plus + ECharts + Nginx SSE 零缓冲反代
- **配套**：Python 并发设备与影子模拟器（`simulator/sim.py`）+ 1000+ msg/s 端到端压测脚本（`simulator/load_test.py`）

## 全栈一键启动

1. 复制环境变量模板并按需修改凭据：
   ```bash
   cp .env.example .env
   ```
2. 一键构建并启动全栈 6 个容器（MySQL / Redis / EMQX / TDengine / Backend / Frontend）：
   ```bash
   docker compose up -d --build --wait
   ```
3. 访问工业监控工作台：
   - **前端监控大屏**：http://127.0.0.1:3000
   - **后端 API / 管道监控**：http://127.0.0.1:8080/api/monitor/pipeline
   - **EMQX Dashboard**：http://127.0.0.1:18083
4. 启动并发设备模拟器（持续上报温振转速与良/不良品增量，并响应影子反向控制指令）：
   ```bash
   cd simulator
   pip install -r requirements.txt
   python sim.py --devices 50 --interval 1
   ```
5. 执行 100 台设备 1000+ msg/s 高频端到端性能压测：
   ```bash
   python simulator/load_test.py --devices 100 --clients 10 --target-rate 1200 --duration 20
   ```

