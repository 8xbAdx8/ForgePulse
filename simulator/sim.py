#!/usr/bin/env python3
"""
ForgePulse 并发工业设备遥测与设备影子模拟器（支持反向控制与回执）

功能特性：
1. 多线程并发模拟 N 台工业设备向 EMQX 上报温振转速、运行状态与良/不良品增量；
2. 随机注入持续性异常高温（>92°C）或停机故障（FAULT）；
3. 订阅 factory/{deviceId}/command，实时执行 STOP / START / SET_RPM 指令改变模拟状态；
4. 指令执行后立即向 factory/{deviceId}/shadow/reported 回执最新实际态与 reportedVersion；
5. 支持 --device-ids 与 --force-overheat-devices 便于精准自动化验收。
"""

from __future__ import annotations

import argparse
import json
import os
import random
import signal
import sys
import threading
import time
from dataclasses import dataclass

import paho.mqtt.client as mqtt


@dataclass
class DeviceProfile:
    device_id: str
    line_code: str
    base_temp: float
    base_vibration: float
    base_rpm: float
    ideal_cycle_sec: float


def build_device_profile_by_id(device_id: str) -> DeviceProfile:
    try:
        idx = int(device_id.split("-")[-1])
    except (ValueError, IndexError):
        idx = abs(hash(device_id)) % 50 + 1
    return build_device_profile(idx, override_id=device_id)


def build_device_profile(index: int, override_id: str | None = None) -> DeviceProfile:
    device_id = override_id or f"DEV-{index:03d}"
    if index <= 17:
        line_code = "LINE-A"
        base_temp = random.uniform(55.0, 68.0)
        base_vib = random.uniform(1.2, 2.5)
        base_rpm = random.choice([1400.0, 1500.0, 1600.0, 1800.0])
        ideal_cycle = 0.5
    elif index <= 34:
        line_code = "LINE-B"
        base_temp = random.uniform(58.0, 72.0)
        base_vib = random.uniform(1.0, 2.2)
        base_rpm = random.choice([1200.0, 1350.0, 1450.0])
        ideal_cycle = 0.5
    elif index <= 50:
        line_code = "LINE-C"
        base_temp = random.uniform(60.0, 75.0)
        base_vib = random.uniform(1.3, 2.8)
        base_rpm = random.choice([900.0, 1100.0, 1700.0, 2200.0])
        ideal_cycle = 0.45
    else:
        lines = ("LINE-A", "LINE-B", "LINE-C")
        line_code = lines[(index - 1) % 3]
        base_temp = random.uniform(55.0, 72.0)
        base_vib = random.uniform(1.1, 2.6)
        base_rpm = random.uniform(1100.0, 1900.0)
        ideal_cycle = 0.5

    return DeviceProfile(
        device_id=device_id,
        line_code=line_code,
        base_temp=base_temp,
        base_vibration=base_vib,
        base_rpm=base_rpm,
        ideal_cycle_sec=ideal_cycle,
    )


class StatsCounter:
    def __init__(self) -> None:
        self._lock = threading.Lock()
        self.published = 0
        self.failed = 0
        self.overheat_events = 0
        self.fault_events = 0
        self.commands_handled = 0

    def inc_published(self) -> None:
        with self._lock:
            self.published += 1

    def inc_failed(self) -> None:
        with self._lock:
            self.failed += 1

    def inc_overheat(self) -> None:
        with self._lock:
            self.overheat_events += 1

    def inc_fault(self) -> None:
        with self._lock:
            self.fault_events += 1

    def inc_command(self) -> None:
        with self._lock:
            self.commands_handled += 1

    def snapshot(self) -> tuple[int, int, int, int, int]:
        with self._lock:
            return (
                self.published,
                self.failed,
                self.overheat_events,
                self.fault_events,
                self.commands_handled,
            )


class SimulatedDeviceWorker(threading.Thread):
    def __init__(
        self,
        profile: DeviceProfile,
        client: mqtt.Client,
        interval: float,
        anomaly_rate: float,
        qos: int,
        force_overheat: bool,
        stop_event: threading.Event,
        stats: StatsCounter,
    ) -> None:
        super().__init__(name=f"sim-{profile.device_id}", daemon=True)
        self.profile = profile
        self.client = client
        self.interval = interval
        self.anomaly_rate = anomaly_rate
        self.qos = qos
        self.force_overheat = force_overheat
        self.stop_event = stop_event
        self.stats = stats

        # 设备实时影子控制态（线程安全）
        self._state_lock = threading.Lock()
        self._mode = "RUNNING"
        self._target_rpm = profile.base_rpm
        self._reported_version = 0
        self._last_command_id: str | None = None

        self._anomaly_mode: str | None = None
        self._anomaly_ticks_left = 0

    def apply_command(self, cmd: dict) -> None:
        action = str(cmd.get("action", "")).upper()
        command_id = str(cmd.get("commandId", ""))
        desired_version = int(cmd.get("desiredVersion", 0))

        with self._state_lock:
            if desired_version > 0 and desired_version <= self._reported_version:
                # 已执行过相同或更高版本，直接再回执一次保证幂等
                self._publish_shadow_reported_locked()
                return

            if action == "STOP":
                self._mode = "STOPPED"
                self._target_rpm = 0.0
            elif action == "START":
                self._mode = "RUNNING"
                req_rpm = float(cmd.get("targetRpm") or 0.0)
                self._target_rpm = req_rpm if req_rpm > 0 else self.profile.base_rpm
            elif action == "SET_RPM":
                req_rpm = float(cmd.get("targetRpm") or self.profile.base_rpm)
                self._mode = "RUNNING"
                self._target_rpm = max(100.0, req_rpm)
            else:
                print(f"[Shadow] 设备 {self.profile.device_id} 忽略未知指令: {action}", flush=True)
                return

            self._reported_version = max(self._reported_version, desired_version)
            self._last_command_id = command_id
            self._anomaly_mode = None
            self._anomaly_ticks_left = 0
            self.stats.inc_command()
            print(
                f"[Shadow] {self.profile.device_id} 执行指令 {action} (ver={self._reported_version}) -> "
                f"mode={self._mode}, targetRpm={self._target_rpm}",
                flush=True,
            )
            self._publish_shadow_reported_locked()

    def _publish_shadow_reported_locked(self) -> None:
        reported_topic = f"factory/{self.profile.device_id}/shadow/reported"
        reported_payload = {
            "deviceId": self.profile.device_id,
            "mode": self._mode,
            "rpm": round(self._target_rpm if self._mode == "RUNNING" else 0.0, 1),
            "targetRpm": round(self._target_rpm, 1),
            "reportedVersion": self._reported_version,
            "lastCommandId": self._last_command_id,
            "ts": int(time.time() * 1000),
        }
        self.client.publish(
            reported_topic,
            json.dumps(reported_payload, separators=(",", ":")),
            qos=1,
        )

    def run(self) -> None:
        jitter = random.uniform(0.0, min(self.interval, 0.3))
        if self.stop_event.wait(jitter):
            return

        topic = f"factory/{self.profile.device_id}/telemetry"
        next_tick = time.monotonic()

        while not self.stop_event.is_set():
            payload = self._generate_payload()
            info = self.client.publish(topic, json.dumps(payload, separators=(",", ":")), qos=self.qos)
            if info.rc == mqtt.MQTT_ERR_SUCCESS:
                self.stats.inc_published()
            else:
                self.stats.inc_failed()

            next_tick += self.interval
            sleep_sec = next_tick - time.monotonic()
            if sleep_sec > 0:
                if self.stop_event.wait(sleep_sec):
                    break
            else:
                next_tick = time.monotonic()

    def _generate_payload(self) -> dict:
        with self._state_lock:
            mode = self._mode
            target_rpm = self._target_rpm

        if mode == "STOPPED":
            return {
                "deviceId": self.profile.device_id,
                "lineCode": self.profile.line_code,
                "ts": int(time.time() * 1000),
                "temperature": round(max(26.0, self.profile.base_temp - 22.0 + random.uniform(-1.0, 1.0)), 2),
                "vibration": round(random.uniform(0.02, 0.08), 3),
                "rpm": 0.0,
                "status": "STOPPED",
                "goodCount": 0,
                "badCount": 0,
            }

        if self.force_overheat:
            temp = random.uniform(96.0, 105.0)
            vib = self.profile.base_vibration + random.uniform(3.0, 4.5)
            rpm = max(0.0, target_rpm + random.uniform(-25.0, 25.0))
            return {
                "deviceId": self.profile.device_id,
                "lineCode": self.profile.line_code,
                "ts": int(time.time() * 1000),
                "temperature": round(temp, 2),
                "vibration": round(vib, 3),
                "rpm": round(rpm, 1),
                "status": "RUNNING",
                "goodCount": 1,
                "badCount": 1,
            }

        if self._anomaly_ticks_left <= 0:
            self._anomaly_mode = None
            if self.anomaly_rate > 0 and random.random() < self.anomaly_rate:
                self._anomaly_mode = random.choice(["OVERHEAT", "FAULT_STOP"])
                self._anomaly_ticks_left = random.randint(3, 6)
                if self._anomaly_mode == "OVERHEAT":
                    self.stats.inc_overheat()
                else:
                    self.stats.inc_fault()

        if self._anomaly_mode == "OVERHEAT":
            self._anomaly_ticks_left -= 1
            temp = random.uniform(92.0, 112.0)
            vib = self.profile.base_vibration + random.uniform(2.5, 5.0)
            rpm = max(0.0, target_rpm + random.uniform(-60.0, 80.0))
            status = "RUNNING"
            expected_parts = max(1, int(round(self.interval / self.profile.ideal_cycle_sec)))
            bad_count = random.randint(1, max(1, expected_parts // 2 + 1))
            good_count = max(0, expected_parts - bad_count)
        elif self._anomaly_mode == "FAULT_STOP":
            self._anomaly_ticks_left -= 1
            temp = max(28.0, self.profile.base_temp - random.uniform(5.0, 15.0))
            vib = random.uniform(0.05, 0.25)
            rpm = 0.0
            status = "FAULT"
            good_count = 0
            bad_count = 0
        else:
            temp = self.profile.base_temp + random.uniform(-3.0, 4.0)
            vib = max(0.1, self.profile.base_vibration + random.uniform(-0.35, 0.45))
            rpm = max(0.0, target_rpm + random.uniform(-30.0, 30.0))
            status = "RUNNING"
            expected_parts = max(1, int(round(self.interval / self.profile.ideal_cycle_sec)))
            actual_parts = max(1, expected_parts + random.choice([-1, 0, 0, 0]))
            bad_count = 1 if random.random() < 0.03 else 0
            good_count = max(0, actual_parts - bad_count)

        return {
            "deviceId": self.profile.device_id,
            "lineCode": self.profile.line_code,
            "ts": int(time.time() * 1000),
            "temperature": round(temp, 2),
            "vibration": round(vib, 3),
            "rpm": round(rpm, 1),
            "status": status,
            "goodCount": good_count,
            "badCount": bad_count,
        }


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


def parse_args() -> argparse.Namespace:
    dotenv = load_dotenv_defaults()
    default_host = os.getenv("EMQX_HOST") or dotenv.get("EMQX_HOST", "127.0.0.1")
    default_port = int(os.getenv("EMQX_MQTT_PORT") or dotenv.get("EMQX_MQTT_PORT", "1883"))
    default_user = os.getenv("MQTT_USERNAME") or dotenv.get("MQTT_USERNAME", "")
    default_pass = os.getenv("MQTT_PASSWORD") or dotenv.get("MQTT_PASSWORD", "")

    parser = argparse.ArgumentParser(description="ForgePulse 并发工业设备遥测与设备影子模拟器")
    parser.add_argument("--broker", default=default_host, help="EMQX Broker 地址")
    parser.add_argument("--port", type=int, default=default_port, help="MQTT 端口")
    parser.add_argument("--username", default=default_user, help="MQTT 用户名（可选）")
    parser.add_argument("--password", default=default_pass, help="MQTT 密码（可选）")
    parser.add_argument("--devices", type=int, default=50, help="模拟设备并发数量")
    parser.add_argument("--device-ids", default="", help="指定逗号分隔的设备 ID（覆盖 --devices，如 DEV-001,DEV-002）")
    parser.add_argument("--force-overheat-devices", default="", help="强制持续超温的设备 ID（逗号分隔）")
    parser.add_argument("--interval", type=float, default=1.0, help="单台设备上报周期（秒）")
    parser.add_argument("--anomaly-rate", type=float, default=0.02, help="每次上报触发异常高温/故障停机的概率")
    parser.add_argument("--qos", type=int, choices=[0, 1], default=1, help="MQTT QoS 等级")
    parser.add_argument("--duration", type=float, default=0.0, help="运行时长（秒），0 表示持续运行直至 Ctrl+C")
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    stop_event = threading.Event()

    def handle_signal(_signum, _frame) -> None:
        print("\n[Simulator] 收到停止信号，正在优雅退出...", flush=True)
        stop_event.set()

    signal.signal(signal.SIGINT, handle_signal)
    signal.signal(signal.SIGTERM, handle_signal)

    if args.device_ids.strip():
        profiles = [
            build_device_profile_by_id(d.strip())
            for d in args.device_ids.split(",")
            if d.strip()
        ]
    else:
        profiles = [build_device_profile(i) for i in range(1, args.devices + 1)]

    force_overheat_set = {
        d.strip() for d in args.force_overheat_devices.split(",") if d.strip()
    }

    connected_event = threading.Event()
    client_id = f"forgepulse-sim-{os.getpid()}-{int(time.time() * 1000) % 100000}"
    client = mqtt.Client(callback_api_version=mqtt.CallbackAPIVersion.VERSION2, client_id=client_id)
    if args.username:
        client.username_pw_set(args.username, args.password)

    stats = StatsCounter()
    workers_by_id: dict[str, SimulatedDeviceWorker] = {}
    for profile in profiles:
        workers_by_id[profile.device_id] = SimulatedDeviceWorker(
            profile=profile,
            client=client,
            interval=args.interval,
            anomaly_rate=args.anomaly_rate,
            qos=args.qos,
            force_overheat=profile.device_id in force_overheat_set,
            stop_event=stop_event,
            stats=stats,
        )

    def on_connect(cli, _userdata, _flags, reason_code, _properties) -> None:
        if reason_code == 0:
            connected_event.set()
            # 仅为本模拟器托管的设备订阅控制主题，避免多模拟器实例互相抢指令
            if len(workers_by_id) <= 10:
                for dev_id in workers_by_id:
                    cli.subscribe(f"factory/{dev_id}/command", qos=1)
            else:
                cli.subscribe("factory/+/command", qos=1)
            print(
                f"[Simulator] 已连接 EMQX: {args.broker}:{args.port} (clientId={client_id})，已订阅设备控制指令",
                flush=True,
            )
        else:
            print(f"[Simulator] 连接 EMQX 失败，reason_code={reason_code}", file=sys.stderr, flush=True)

    def on_message(_cli, _userdata, msg) -> None:
        try:
            parts = msg.topic.split("/")
            if len(parts) < 3 or parts[2] != "command":
                return
            device_id = parts[1]
            worker = workers_by_id.get(device_id)
            if worker is None:
                return
            cmd = json.loads(msg.payload.decode("utf-8"))
            worker.apply_command(cmd)
        except Exception as exc:
            print(f"[Shadow] 解析控制指令失败 (topic={msg.topic}): {exc}", file=sys.stderr, flush=True)

    client.on_connect = on_connect
    client.on_message = on_message
    client.max_inflight_messages_set(4000)
    client.connect(args.broker, args.port, keepalive=30)
    client.loop_start()

    if not connected_event.wait(timeout=10.0):
        print("[Simulator] 连接 EMQX 超时，请检查 Broker 是否已启动", file=sys.stderr, flush=True)
        client.loop_stop()
        return 1

    print(
        f"[Simulator] 启动 {len(workers_by_id)} 台模拟设备 | 上报间隔={args.interval}s | "
        f"异常概率={args.anomaly_rate} | QoS={args.qos} | 目标速率≈{len(workers_by_id) / args.interval:.1f} msg/s",
        flush=True,
    )

    for w in workers_by_id.values():
        w.start()

    start_time = time.monotonic()
    last_published = 0

    try:
        while not stop_event.is_set():
            if args.duration > 0 and (time.monotonic() - start_time) >= args.duration:
                stop_event.set()
                break
            time.sleep(2.0)
            published, failed, overheat, fault, cmds = stats.snapshot()
            delta = published - last_published
            last_published = published
            elapsed = time.monotonic() - start_time
            print(
                f"[Simulator] t={elapsed:5.1f}s | 累计发布={published} | 瞬时速率≈{delta / 2.0:6.1f} msg/s | "
                f"失败={failed} | 高温={overheat} | 停机={fault} | 指令执行={cmds}",
                flush=True,
            )
    finally:
        stop_event.set()
        for w in workers_by_id.values():
            w.join(timeout=2.0)
        client.loop_stop()
        client.disconnect()
        published, failed, overheat, fault, cmds = stats.snapshot()
        print(
            f"[Simulator] 已停止。总计发布={published}, 失败={failed}, 高温={overheat}, 停机={fault}, 指令执行={cmds}",
            flush=True,
        )

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
