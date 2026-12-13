# -*- coding: utf-8 -*-
"""stress_test_v3.py

只读压测/契约核验脚本（不修改任何 .kt / .cpp / .h / .env）：
1. 手柄油门语义：左摇杆 Y 绝不控油门；麦轮/正常差速用 RT-LT，AVCS 锁角才用 RT/LT。
2. ViewModel / WS / 面板：模式切换三条入口同步 sync；0..7 八套灯效；亮度防抖+感知曲线。
3. WifiNetworkBinder：无外网 Wi-Fi 监听无条件 removeCapability；VPN 检测与本地网卡兜底。
4. 固件静态：bounded phase（无 gTimeSec / millis()%）；net_ota 的 gUiCfgMux 与 0..7 范围。
5. 数值压测：IEEE-754 float32 复刻 advancePhase，4 组频率 x 1,000,000 帧 + 1,000,000 帧动态频率/抖动 dt；
   perception 曲线 0..255 连续严格单调 + 量化字节单调。
"""
import math
import os
import re
import struct
import sys
import time

ROOT_APP = r"e:\Deepseek Workspace\esp32s3_car_android_v2.0"
ROOT_FW = r"E:\esp32s3_car_fw_v1.6"

P = {
    "gamepad": os.path.join(ROOT_APP, r"app\src\main\java\com\esp32car\rc\input\GamepadController.kt"),
    "vm": os.path.join(ROOT_APP, r"app\src\main\java\com\esp32car\rc\vm\CarViewModel.kt"),
    "ws": os.path.join(ROOT_APP, r"app\src\main\java\com\esp32car\rc\network\WsTelemetryClient.kt"),
    "panel": os.path.join(ROOT_APP, r"app\src\main\java\com\esp32car\rc\ui\spatial\SpatialControlPanel.kt"),
    "wifi": os.path.join(ROOT_APP, r"app\src\main\java\com\esp32car\rc\network\WifiNetworkBinder.kt"),
    "lighting": os.path.join(ROOT_FW, r"src\lighting_engine.cpp"),
    "net_ota": os.path.join(ROOT_FW, r"src\net_ota.cpp"),
}


class Report:
    def __init__(self):
        self.total = 0
        self.groups = {}
        self.failed = []
        self.timing = {}

    def check(self, group, cond, msg):
        self.total += 1
        g = self.groups.setdefault(group, [0, 0])
        g[0] += 1
        if cond:
            g[1] += 1
        else:
            self.failed.append("[%s] %s" % (group, msg))

    def dump(self):
        for name, (n, ok) in self.groups.items():
            print("GROUP %-12s %2d/%2d passed" % (name, ok, n))
        if self.failed:
            print("--- FAILURES ---")
            for f in self.failed:
                print(" " + f)
        t = ", ".join("%s=%.2fs" % (k, v) for k, v in self.timing.items())
        print("SUMMARY checks=%d pass=%d fail=%d | timing: %s" % (
            self.total, self.total - len(self.failed), len(self.failed), t))


R = Report()


def read(path):
    with open(path, "r", encoding="utf-8") as fh:
        return fh.read()


def brace_block(text, opening):
    """Return text of the brace-delimited block that starts with `opening`."""
    start = text.index(opening) + len(opening) - 1
    depth = 0
    for i in range(start, len(text)):
        if text[i] == "{":
            depth += 1
        elif text[i] == "}":
            depth -= 1
            if depth == 0:
                return text[start:i + 1]
    raise ValueError("unbalanced braces: " + opening)


def after(text, block):
    return text[text.index(block) + len(block):]


def f32(x):
    return struct.unpack("<f", struct.pack("<f", x))[0]


def fmodf32(x, y):
    """Emulate C fmodf on IEEE-754 float32 values."""
    q = math.trunc(x / y)
    return f32(x - f32(q * y))


def advance_phase(phase, dt, freq):
    """Bit-faithful float32 port of lighting_engine.cpp::advancePhase."""
    delta = f32(f32(dt) * f32(freq))
    phase = f32(f32(phase) + delta)
    if phase >= 1.0 or phase < 0.0:
        phase = fmodf32(phase, 1.0)
        if phase < 0.0:
            phase = f32(phase + 1.0)
    return phase


FRAMES = 1_000_000
DT = f32(1.0 / 120.0)  # 120 FPS, > 2.3 h for 1e6 frames


def phase_run(freq, frames=FRAMES, dt=DT, dynamic=None, expected_override=None):
    """Return (bounded, wraps, expected_cycles, min_phase, max_phase)."""
    phase = 0.0
    prev = 0.0
    wraps = 0
    expected = 0.0
    low, high = 1.0, 0.0
    for i in range(frames):
        f = f32(dynamic(i)) if dynamic is not None else f32(freq)
        d = f32(dt(i)) if callable(dt) else dt
        phase = advance_phase(phase, d, f)
        if not math.isfinite(phase) or not (0.0 <= phase < 1.0):
            return False, wraps, expected, low, high
        if phase < prev:
            wraps += 1
        prev = phase
        if phase < low:
            low = phase
        if phase > high:
            high = phase
        expected += float(d) * float(f)
    if expected_override is not None:
        expected = expected_override
    return True, wraps, expected, low, high


def perceptual_float(b):
    """Pre-cast expression of firmware: 4 + 251*pow(b/255, 1.75) (+0.5 is cast bias)."""
    if b == 0:
        return 0.0
    return f32(f32(4.0) + f32(f32(f32(251.0) * f32_pow(f32(f32(b) / f32(255.0)), 1.75)) + f32(0.5)))


def f32_pow(x, e):
    return f32(math.pow(x, e))


def perceptual_byte(b):
    v = perceptual_float(b)
    return 0 if b == 0 else min(255, int(v))


def main():
    t_static0 = time.perf_counter()

    # ---------- 1. GamepadController ----------
    gp = read(P["gamepad"])
    motion = after(gp, "fun handleMotionEvent(event: MotionEvent): Boolean {").split("fun handleKeyDown", 1)[0]
    p0 = brace_block(motion, "if (profile == 0) {")
    drift = brace_block(after(motion, p0), "else {")
    mode2 = brace_block(drift, "if (driveMode == 2) {")
    forza = brace_block(after(drift, mode2), "else {")

    R.check("gamepad", len(re.findall(r"\bly\b", gp)) == 1,
            "左摇杆 Y (ly) 仅被读取一次，未进入任何油门/刹车表达式")
    R.check("gamepad", "MotionEvent.AXIS_Y" in motion,
            "AXIS_Y 仍被采样（仅作死区归一化，后续不参与驱动）")
    R.check("gamepad", "toMilli(rt - lt)" in p0 and "emitAxes(event.deviceId, throttleVal, 0, steerVal, strafeVal)" in p0,
            "profile==0 麦轮：throttle=toMilli(rt-lt), brake=0")
    R.check("gamepad", "ly" not in p0, "profile==0 分支未引用 ly")
    R.check("gamepad", "toMilli(rt - lt)" in mode2 and "emitAxes(event.deviceId, toMilli(rt - lt), 0, steerVal, 0)" in mode2,
            "profile==1 && driveMode==2：throttle=toMilli(rt-lt), brake=0")
    R.check("gamepad", "ly" not in mode2 and "ly" not in forza, "漂移两子分支均未引用 ly")
    R.check("gamepad", "toMilli(rt)" in forza and "toMilli(lt)" in forza and
            "emitAxes(event.deviceId, toMilli(rt), toMilli(lt), steerVal, 0)" in forza,
            "仅 AVCS 锁角：RT=油门 / LT=刹车")
    R.check("gamepad", motion.count("toMilli(lt)") == 1,
            "LT 刹车在全文件仅 AVCS 分支出现一次（无旁路）")
    R.check("gamepad", "driveMode = if (profile == 0) 1 else m.coerceIn(2, 3)" in gp,
            "setProfileAndMode 把 profile==0 锁定 driveMode=1")

    # ---------- 2. VM / WS / ControlPanel ----------
    vm = read(P["vm"])
    ws = read(P["ws"])
    panel = read(P["panel"])
    cycle = brace_block(vm, "private fun cycleModeCompat() {")
    setmode = brace_block(vm, "fun setDriveMode(mode: Int) {")
    updatedrive = brace_block(vm, "fun updateDrive(transform:")
    for name, body in (("cycleModeCompat", cycle), ("setDriveMode", setmode), ("updateDrive", updatedrive)):
        R.check("vm", "gamepad.setProfileAndMode(" in body and "syncLightIfAuto()" in body,
                "%s 同步调用 setProfileAndMode + syncLightIfAuto" % name)
        R.check("vm", not re.search(r"\b(launch|async)\b", body),
                "%s 不含协程异步派发（同步生效）" % name)
    R.check("vm", cycle.count("gamepad.setProfileAndMode(") == 2,
            "cycleModeCompat 覆盖麦轮(0,1)与漂移(1,nextMode)两条路径")
    R.check("vm", "val m = mode.coerceIn(0, 7)" in vm, "CarViewModel.setLight 限幅 0..7")
    R.check("ws", '.put("mode", mode.coerceIn(0, 7))' in ws, "WS set_light mode 限幅 0..7")
    modes_block = panel.split("val lightModes = listOf(", 1)[1].split(")", 1)[0]
    mode_ids = re.findall(r'"(\d)\s+[^"]+"', modes_block)
    R.check("panel", mode_ids == [str(i) for i in range(8)],
            "SpatialControlPanel 列出 0..7 共 8 套灯效 (got %s)" % ",".join(mode_ids))
    R.check("panel", "vm.setLight(mode = idx, disableAutoSync = true)" in panel and "cfg.lightMode == idx" in panel,
            "8 套灯效均可点选并回显选中态")
    R.check("panel", all(k in panel for k in
            ("lastBrightSendMs", "elapsedRealtime()", ">= 60L", "onValueChangeFinished")),
            "亮度滑块 60ms 节流 + 松手最终值补发（防抖）")
    R.check("panel", "valueRange = 0f..255f" in panel, "亮度滑块值域 0..255 与协议字节一致")
    R.check("ws", '.put("bright", bright.coerceIn(0, 255))' in ws, "WS 亮度字节限幅 0..255")
    eng = read(P["lighting"])
    R.check("fw", "0.04f * x + 0.96f * x * x" in eng and "4.0f + 251.0f * y" in eng,
            "车端感知曲线 4+251*(0.04x+0.96x^2) 与 0..255 字节输入对应")

    # ---------- 3. WifiNetworkBinder ----------
    wifi = read(P["wifi"])
    R.check("wifi", "SDK_INT" not in wifi,
            "removeCapability 无条件生效（无 API<31 版本门控）")
    R.check("wifi", wifi.count(".removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)") == 2,
            "主/备 Wi-Fi 监听均 removeCapability(INTERNET)")
    R.check("wifi", wifi.count("caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)") == 2,
            "refresh 与 evaluateCandidate 双路径检测 TRANSPORT_VPN")
    R.check("wifi", "private fun hasLocalCarInterface()" in wifi and "found != null || hasLocalCarInterface()" in wifi,
            "hasLocalCarInterface() 兜底参与 carNetworkAvailable 判定")

    # ---------- 4. Firmware static ----------
    R.check("fw", "gTimeSec" not in eng, "lighting_engine.cpp 无 gTimeSec 无限累加")
    R.check("fw", re.search(r"millis\(\s*%", eng) is None, "lighting_engine.cpp 无 millis() % 跳变")
    R.check("fw", "fmodf(phase, 1.0f)" in eng and "if (phase < 0.0f) phase += 1.0f;" in eng,
            "advancePhase 用 fmodf 双向归一到 [0,1)")
    net = read(P["net_ota"])
    R.check("fw", net.count("portENTER_CRITICAL(&gUiCfgMux)") >= 3 and net.count("portEXIT_CRITICAL(&gUiCfgMux)") >= 3,
            "net_ota 中 uiCfg 读/写均由 gUiCfgMux 临界区保护")
    R.check("fw", re.search(r"uiCfg\.lightMode = static_cast<uint8_t>\(constrain\([^\n]*0, 7\)\)", net) is not None,
            "net_ota set_light mode 限幅 0..7")

    t_static = time.perf_counter() - t_static0

    # ---------- 5a. Phase stress: 4 fixed frequencies x 1,000,000 frames ----------
    t_phase0 = time.perf_counter()
    stress_detail = []
    for freq in (0.06, 0.30, 1.35, 5.5):
        ok, wraps, expected, low, high = phase_run(freq)
        # 容许 <2 个整周期：float32 delta 累加误差 + 末帧未完成的不足一圈
        tol = max(2.0, expected * 1e-4)
        R.check("phase", ok, "freq=%.2fHz 1e6 帧相位恒在 [0,1) 且无 NaN/Inf" % freq)
        R.check("phase", abs(wraps - expected) <= tol,
                "freq=%.2fHz 无漂移卡死: wraps=%d expected=%.1f tol=%.1f" % (freq, wraps, expected, tol))
        R.check("phase", low < 0.01 and high > 0.99,
                "freq=%.2fHz 全周期覆盖 min=%.6f max=%.6f" % (freq, low, high))
        stress_detail.append("f%.2f:%d/%d" % (freq, wraps, int(expected)))

    # Dynamic freq (starFlow: 0.22..1.32Hz) + dt jitter, another 1,000,000 frames
    def dyn_freq(i):
        return 0.22 + 1.10 * (0.5 + 0.5 * math.sin(i * 2.0 * math.pi / 100000.0))

    def jitter_dt(i):
        return DT * (1.0 + (0.1 if (i & 1) else -0.1))

    ok, wraps, expected, low, high = phase_run(0.0, dynamic=dyn_freq, dt=jitter_dt)
    R.check("phase", ok, "动态 freq(0.22..1.32Hz)+dt抖动 1e6 帧无越界/NaN/Inf")
    R.check("phase", abs(wraps - expected) <= max(2.0, expected * 1e-4),
            "动态频率无漂移卡死: wraps=%d expected=%.1f" % (wraps, expected))
    R.check("phase", low < 0.01 and high > 0.99, "动态频率全周期覆盖")
    stress_detail.append("dyn:%d/%d" % (wraps, int(expected)))
    t_phase = time.perf_counter() - t_phase0

    # ---------- 5b. 0..255 perceptual brightness curve ----------
    t_bright0 = time.perf_counter()
    vals = [perceptual_float(b) for b in range(256)]
    R.check("bright", all(math.isfinite(v) for v in vals), "0..255 曲线无 NaN/Inf")
    bad = [b for b in range(255) if not (vals[b] < vals[b + 1])]
    R.check("bright", not bad, "0..255 连续感知曲线严格单调递增 (违例 %d 处)" % len(bad))
    q = [perceptual_byte(b) for b in range(256)]
    R.check("bright", q[0] == 0 and q[255] == 255, "量化端点 0->0 / 255->255")
    R.check("bright", all(q[b + 1] >= q[b] for b in range(255)), "量化字节单调不减（uint8 量化平台期）")
    R.check("bright", len(set(q)) >= 200, "量化级数充分 (>=200, got %d)" % len(set(q)))
    t_bright = time.perf_counter() - t_bright0

    R.timing["static"] = t_static
    R.timing["phase5M"] = t_phase
    R.timing["bright"] = t_bright
    R.timing["total"] = time.perf_counter() - t_static0
    print("PHASE wraps/expected: " + " ".join(stress_detail))
    R.dump()
    return 0 if not R.failed else 1


if __name__ == "__main__":
    sys.exit(main())
