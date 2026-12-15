#!/usr/bin/env python3
"""
ForgePulse 准生产级高频并发性能压测脚本

目标：模拟 100 台工业设备高频并发上报（目标 1000+ msg/s），通过真实 MQTT (EMQX 5) ->
Spring Boot 有界队列 -> TDengine 3 批量落盘 + Redis 心跳 + 规则评估完整链路，
实时观测并输出端到端吞吐量（msg/s）、TDengine 批量落盘平均耗时、P95/P99/Max 延迟、
队列峰值、丢弃计数及 JVM 内存占用。
"""

from __future__ import annotations

import argparse
import json
import os
import random
import sys
import threading
import time
import urllib.request

import paho.mqtt.client as mqtt


def load_dotenv_defaults() -> dict[str, str]:
    env_path = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".env"))
    values: dict[str, str] = {}
    if not os.path.isfile(env_path):
        return values
    with open(env_path, "r", encoding="utf-8") as fh:
        for raw_line in fh:
            line = raw_line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            values[k.strip()] = v.strip()
    return values


def http_get_json(url: str) -> dict:
    with urllib.request.urlopen(url, timeout=10) as resp:
        return json.loads(resp.read().decode("utf-8"))


def get_jvm_memory_mb(api_base: str) -> float:
    try:
        data = http_get_json(f"{api_base}/actuator/metrics/jvm.memory.used?tag=area:heap")
        measurements = data.get("measurements", [])
        if measurements:
            return round(measurements[0]["value"] / (1024 * 1024), 2)
    except Exception:
        pass
    return -1.0


def main() -> int:
    dotenv = load_dotenv_defaults()
    parser = argparse.ArgumentParser(description="ForgePulse 1000+ msg/s 高频端到端性能压测脚本")
    parser.add_argument("--broker", default=os.getenv("EMQX_HOST") or dotenv.get("EMQX_HOST", "127.0.0.1"))
    parser.add_argument("--port", type=int, default=int(os.getenv("EMQX_MQTT_PORT") or dotenv.get("EMQX_MQTT_PORT", "11883")))
    parser.add_argument("--api", default=f"http://127.0.0.1:{os.getenv('SERVER_PORT') or dotenv.get('SERVER_PORT', '8080')}")
    parser.add_argument("--devices", type=int, default=100, help="并发模拟设备数（默认 100）")
    parser.add_argument("--clients", type=int, default=10, help="并发 MQTT TCP 连接数（避免单连接网络瓶颈）")
    parser.add_argument("--target-rate", type=int, default=1200, help="目标发送速率 msg/s（默认 1200）")
    parser.add_argument("--duration", type=int, default=20, help="压测持续时间（秒，默认 20）")
    parser.add_argument("--qos", type=int, choices=[0, 1], default=0, help="压测 MQTT QoS（默认 0 以测试采集管道极限吞吐）")
    args = parser.parse_args()

    print(f"=== ForgePulse 端到端性能压测开始 ===")
    print(
        f"参数: devices={args.devices}, mqttClients={args.clients}, "
        f"targetRate={args.target_rate} msg/s, duration={args.duration}s, qos={args.qos}"
    )

    before = http_get_json(f"{args.api}/api/monitor/pipeline")
    heap_before_mb = get_jvm_memory_mb(args.api)

    # 建立多个 MQTT 客户端连接分摊发送压力
    clients: list[mqtt.Client] = []
    ready_events: list[threading.Event] = []
    for c_idx in range(args.clients):
        ev = threading.Event()
        cli = mqtt.Client(
            callback_api_version=mqtt.CallbackAPIVersion.VERSION2,
            client_id=f"fp-load-{os.getpid()}-{c_idx}-{int(time.time()) % 10000}",
        )

        def make_on_connect(event: threading.Event):
            def _on_connect(_client, _userdata, _flags, reason_code, _props):
                if reason_code == 0:
                    event.set()
            return _on_connect

        cli.on_connect = make_on_connect(ev)
        cli.max_inflight_messages_set(10000)
        cli.connect(args.broker, args.port, keepalive=30)
        cli.loop_start()
        clients.append(cli)
        ready_events.append(ev)

    for idx, ev in enumerate(ready_events):
        if not ev.wait(timeout=10.0):
            print(f"[ERROR] MQTT 客户端 #{idx} 连接超时", file=sys.stderr)
            return 1

    lines = ("LINE-A", "LINE-B", "LINE-C")
    device_metas = [(f"DEV-{i:03d}", lines[(i - 1) % 3]) for i in range(1, args.devices + 1)]

    # 按客户端分片并行发送
    sent_counts = [0] * args.clients
    err_counts = [0] * args.clients
    rate_per_client = args.target_rate / args.clients
    stop_event = threading.Event()

    def sender_worker(worker_idx: int) -> None:
        cli = clients[worker_idx]
        my_devices = [device_metas[i] for i in range(worker_idx, len(device_metas), args.clients)]
        if not my_devices:
            return
        # 每次循环发一小批，利用单调时钟精准控速
        batch_chunk = max(1, int(rate_per_client / 25))
        chunk_interval = batch_chunk / rate_per_client
        next_deadline = time.monotonic()
        dev_cursor = 0
        seq_offset = 0

        while not stop_event.is_set():
            base_ms = int(time.time() * 1000)
            for _ in range(batch_chunk):
                dev_id, line_code = my_devices[dev_cursor]
                dev_cursor = (dev_cursor + 1) % len(my_devices)
                seq_offset = (seq_offset + 1) % 1000
                # 为同毫秒同设备微调递增时间戳，避免 TDengine 主键 ts 覆盖
                ts_val = base_ms + (seq_offset % 5)
                payload = (
                    f'{{"deviceId":"{dev_id}","lineCode":"{line_code}","ts":{ts_val},'
                    f'"temperature":{62.0 + (seq_offset % 15):.2f},'
                    f'"vibration":{1.4 + (seq_offset % 10) * 0.1:.3f},'
                    f'"rpm":{1480.0 + (seq_offset % 40):.1f},'
                    f'"status":"RUNNING","goodCount":1,"badCount":0}}'
                )
                info = cli.publish(f"factory/{dev_id}/telemetry", payload, qos=args.qos)
                if info.rc == mqtt.MQTT_ERR_SUCCESS:
                    sent_counts[worker_idx] += 1
                else:
                    err_counts[worker_idx] += 1

            next_deadline += chunk_interval
            sleep_s = next_deadline - time.monotonic()
            if sleep_s > 0:
                time.sleep(sleep_s)
            else:
                next_deadline = time.monotonic()

    # 后台采样队列峰值与 JVM 内存峰值
    peak_queue = 0
    peak_heap_mb = heap_before_mb
    sample_stop = threading.Event()

    def monitor_worker() -> None:
        nonlocal peak_queue, peak_heap_mb
        while not sample_stop.is_set():
            try:
                m = http_get_json(f"{args.api}/api/monitor/pipeline")
                peak_queue = max(peak_queue, int(m.get("queueSize", 0)))
                hp = get_jvm_memory_mb(args.api)
                if hp > peak_heap_mb:
                    peak_heap_mb = hp
            except Exception:
                pass
            sample_stop.wait(0.5)

    mon_thread = threading.Thread(target=monitor_worker, daemon=True)
    mon_thread.start()

    threads = [threading.Thread(target=sender_worker, args=(i,), daemon=True) for i in range(args.clients)]
    start_ts = time.monotonic()
    for t in threads:
        t.start()

    time.sleep(args.duration)
    stop_event.set()
    for t in threads:
        t.join(timeout=3.0)
    send_elapsed = time.monotonic() - start_ts

    # 等待采集管道把队列排空落盘
    drain_start = time.monotonic()
    while time.monotonic() - drain_start < 15.0:
        cur = http_get_json(f"{args.api}/api/monitor/pipeline")
        if int(cur.get("queueSize", 0)) == 0:
            time.sleep(0.7)
            cur2 = http_get_json(f"{args.api}/api/monitor/pipeline")
            if int(cur2.get("queueSize", 0)) == 0 and cur2["persistedRowsTotal"] == cur["persistedRowsTotal"]:
                break
        time.sleep(0.3)
    total_e2e_elapsed = time.monotonic() - start_ts

    sample_stop.set()
    mon_thread.join(timeout=2.0)

    for cli in clients:
        cli.loop_stop()
        cli.disconnect()

    after = http_get_json(f"{args.api}/api/monitor/pipeline")
    heap_after_mb = get_jvm_memory_mb(args.api)

    total_sent = sum(sent_counts)
    total_send_err = sum(err_counts)
    delta_received = after["receivedTotal"] - before["receivedTotal"]
    delta_persisted = after["persistedRowsTotal"] - before["persistedRowsTotal"]
    delta_dropped = after["droppedTotal"] - before["droppedTotal"]
    delta_batches = after["flushBatchTotal"] - before["flushBatchTotal"]
    delta_failed_batches = after["flushFailedBatchTotal"] - before["flushFailedBatchTotal"]
    delta_td_rows = after["tdengineTotalRows"] - before["tdengineTotalRows"]

    send_throughput = total_sent / send_elapsed
    e2e_throughput = delta_persisted / total_e2e_elapsed

    report = {
        "devices": args.devices,
        "durationSec": round(send_elapsed, 2),
        "e2eDrainDurationSec": round(total_e2e_elapsed, 2),
        "totalSent": total_sent,
        "sendErrors": total_send_err,
        "sendThroughputMsgPerSec": round(send_throughput, 1),
        "backendReceivedDelta": delta_received,
        "backendPersistedDelta": delta_persisted,
        "tdengineRowDelta": delta_td_rows,
        "droppedDelta": delta_dropped,
        "flushBatchesDelta": delta_batches,
        "flushFailedBatchesDelta": delta_failed_batches,
        "e2ePersistedThroughputMsgPerSec": round(e2e_throughput, 1),
        "avgFlushDurationMs": after["avgFlushDurationMs"],
        "p95FlushDurationMs": after["p95FlushDurationMs"],
        "p99FlushDurationMs": after["p99FlushDurationMs"],
        "maxFlushDurationMs": after["maxFlushDurationMs"],
        "peakQueueSize": peak_queue,
        "jvmHeapBeforeMb": heap_before_mb,
        "jvmHeapPeakMb": peak_heap_mb,
        "jvmHeapAfterMb": heap_after_mb,
    }

    print("\n=== 真实压测性能报告 (JSON) ===")
    print(json.dumps(report, indent=2, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
