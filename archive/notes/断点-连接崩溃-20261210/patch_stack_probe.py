# -*- coding: utf-8 -*-
"""为定位 loopTask 栈溢出，插入最小化探针（不改逻辑）。

探针点：
1. netOtaLoop() 入口 —— 每秒打印 loopTask 剩余栈（words）
2. handleWsEvent() 入口 —— 打印事件类型 + 当前剩余栈
3. http "/" 处理器入口 —— 打印剩余栈

幂等：已存在 [STACK] / [WSPROBE] / [HTTPPROBE] 标记则跳过。
"""
import io, sys, os

P = r"E:\esp32s3_car_fw_v1.6\esp32s3_car_fw\src\net_ota.cpp"

with io.open(P, "r", encoding="utf-8", newline="") as f:
    src = f.read()

orig = src
applied = []

def sub_once(text, old, new, tag):
    n = text.count(old)
    if n != 1:
        print("ANCHOR FAIL %s: count=%d" % (tag, n))
        sys.exit(2)
    return text.replace(old, new, 1)

# ---- 1. netOtaLoop 入口每秒打印 ----
if "[STACK] loopTask free" not in src:
    old1 = "void netOtaLoop() {\n  ws.loop();"
    new1 = (
        "void netOtaLoop() {\n"
        "  {\n"
        "    static uint32_t lastStackProbeMs = 0;\n"
        "    const uint32_t probeNow = millis();\n"
        "    if (probeNow - lastStackProbeMs >= 1000u) {\n"
        "      lastStackProbeMs = probeNow;\n"
        "      Serial.printf(\"[STACK] loopTask free=%u words\\n\",\n"
        "                    (unsigned)uxTaskGetStackHighWaterMark(nullptr));\n"
        "    }\n"
        "  }\n"
        "  ws.loop();"
    )
    src = sub_once(src, old1, new1, "netOtaLoop")
    applied.append("netOtaLoop stack probe")

# ---- 2. handleWsEvent 入口 ----
if "[WSPROBE]" not in src:
    old2 = "  if (type == WStype_DISCONNECTED) {"
    idx = src.find("void handleWsEvent(")
    if idx < 0:
        print("ANCHOR FAIL: handleWsEvent not found"); sys.exit(2)
    # 在函数体第一行插入
    body_start = src.find("{", idx)
    insert = (
        "{\n"
        "  Serial.printf(\"[WSPROBE] type=%d num=%u free=%u words\\n\", (int)type, (unsigned)num,\n"
        "                (unsigned)uxTaskGetStackHighWaterMark(nullptr));"
    )
    src = src[:body_start] + insert + src[body_start + 1:]
    applied.append("handleWsEvent probe")

# ---- 3. HTTP "/" 处理器入口 ----
if "[HTTPPROBE]" not in src:
    old3 = '  http.on("/", HTTP_GET, []() {\n    http.send_P(200, "text/html; charset=utf-8", DRIVE_INDEX_HTML);'
    new3 = ('  http.on("/", HTTP_GET, []() {\n'
            '    Serial.printf("[HTTPPROBE] free=%u words\\n", (unsigned)uxTaskGetStackHighWaterMark(nullptr));\n'
            '    http.send_P(200, "text/html; charset=utf-8", DRIVE_INDEX_HTML);')
    src = sub_once(src, old3, new3, "http /")
    applied.append("http index probe")

if src == orig:
    print("NO CHANGE (already patched)")
    sys.exit(0)

with io.open(P, "w", encoding="utf-8", newline="") as f:
    f.write(src)

print("OK applied:", ", ".join(applied))
print("file bytes:", len(src.encode("utf-8")))
