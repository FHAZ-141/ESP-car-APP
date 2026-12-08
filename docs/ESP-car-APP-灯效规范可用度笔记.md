# Gemini 灯效规范 vs 官方 v2.2.5（5d791bb）可用度核对

对照基线：`FHAZ-141/ESP-car-APP` tag **v2.2.5** / commit **5d791bb79056ca5b03f7660350704bba0138d662**。  
不以 Gemini 所引 v1.5 zip / Google Docs 覆盖源码事实。本轮只读 GitHub 源码，未实车测焊点/供电。

## 逐条结论

### 1. 硬件脚位 / 灯珠数 / 软限流 / 默认亮度 — 大部分与源码一致（可采用基线）

| Gemini 说法 | 官方源码 | 结论 |
| --- | --- | --- |
| ESP32-S3；灯带 GPIO 39 + 330Ω | `car_config.h`：`PIN_LED_DATA = 39` 注释 “WS2812B 120 LEDs via 330 Ohm resistor” | 一致 |
| 严禁 GPIO 26–37 | `car_config.h` 章节标题 “Avoids GPIO 26-37” | 一致 |
| 120 颗 | `LED_TOTAL_COUNT = 120` | 一致 |
| 软限流 5V/1500mA | `LED_MAX_MA = 1500`；`lightingInit()`：`FastLED.setMaxPowerInVoltsAndMilliamps(5, LED_MAX_MA)` | 一致 |
| 上电默认亮度 180 | `lightingInit()` `FastLED.setBrightness(180)`；`net_ota.cpp` `uiCfg`/`loadUiCfgFromNvs` 默认 `l_bright=180` | 一致 |
| B1 蜂鸣器 GPIO 40 | `PIN_BUZZER = 40` | 一致 |
| 二期舵机 GPIO 41 | `PIN_SERVO_P2 = 41` “Phase 2 … reserved” | 脚位预留一致；实现未做 |
| TB3 A/B 双支路、FU2 1.85A、144 LEDs/m IP65 | `LED_MAX_MA` 注释提到 “paired with 1.85A FU2 PPTC”；TB3/IP65/双支路无独立常量 | **Gemini/实车陈述，本轮未独立实测**；FU2 仅注释侧证 |

### 2. 120 灯坐标映射 — 与源码一致（可采用）

- `lighting_engine.cpp`：`idxFront(x)=15-x`，`idxUnderL(y)=16+y`，`idxUnderR(y)=47-y`
- `lighting_matrix.h`：`REAR_SERPENTINE` 默认 1；`rearMatrixIndex`：`invRow=(MATRIX_ROWS-1)-row`；奇数行 `offset=invRow*COLS+col`，否则 `+ (COLS-1-col)`；返回 `48+offset`  
与 Gemini `rearXY` 公式一致。

### 3. 双核任务绑定 — **与 Gemini 冲突，勿照搬**

- Gemini：灯效固定 **Core 0**，禁止抢 Core 1。
- 官方 `main.cpp`：`taskLightingCore1` 注释写明 “50 FPS Lighting Engine … away from Core 0 Wi-Fi ISRs”，且 `xTaskCreatePinnedToCore(..., 1)`；`taskControlCore1` 同样钉在 Core 1（100Hz）。
- 交接硬约束已写「不要在 Core0 上调用 `FastLED.show`」。  
**结论：以源码为准，默认不要把灯效改绑 Core 0。**

### 4. 驱动 / FPS / Gamma — 部分一致，换库勿明天做

- 现役：`platformio.ini` `fastled/FastLED@3.10.10`；`lightingInit` 用 `FastLED.addLeds<WS2812B, PIN_LED_DATA, GRB>` + `FastLED.show()`（ESP32-S3 上 FastLED 通常走 RMT，但**不是** NeoPixelBus 显式 GDMA API）。
- 刷新：`taskLightingCore1` `pdMS_TO_TICKS(20)` → **50 Hz**，与 Gemini 推荐 50–60 FPS 的下限一致。
- 亮度映射：已有 `mapPerceptualBrightness`（二次曲线近似感知），**不是** Gemini 说的全链路 Gamma 2.2 必选项。
- Gemini 要求改 NeoPixelBus RMT DMA / 二期 SPI DMA、亚像素、WLED Palette/火焰：与现役架构冲突面大；交接已禁止未证明兼容就升级 FastLED / 引入 WLED。  
**结论：换驱动与画质增强进后续；明天默认保持 FastLED 3.10.10。**

### 5. 协议 `set_light` — 字段已存在，但 Gemini 的 mode 范围过窄

- 官方 `net_ota.cpp` `set_light`：`mode` **0..7**，`bright` 0..255，`turn` 0..3，另有 `color`/`pattern`/`speed`；`turn` **不写 NVS**。
- App `CarNetworkClient.sendLight`：同样 `cmd=set_light`，`mode` coerce **0..7**，含 `turn`/`color`/`pattern`/`speed`。
- `NetRuntimeConfig`：`lightMode 0..7`，`turnSignal 0=off/1=left/2=right/3=hazard`。
- UDP 仍是 36 字节（`car_protocol.h` `UDP_PACKET_BYTES=36`），灯控走 WS。  
**结论：WS 解耦与 turn 字段已落地，可采用。把 mode 收成 0..3 或删掉 color/pattern/speed 会破坏现有 App/固件契约 → 不要照搬。**

### 6. 常驻预设 — Gemini 四套命名 ≠ 现役八套；不要当明天必做

官方 `lighting_engine.cpp` 头注释 + `lightingComputeFrame` switch：

| mode | 现役名称 | 与 Gemini |
| --- | --- | --- |
| 0 | 穹光呼吸 | 近似「待机呼吸」；按 `PROFILE_MECANUM` 冰蓝 / 漂移暖红配色（`renderDomeBreath`） |
| 1 | 星轨流光 | Gemini「赛博跑马」是另一套视觉叙事；现役另有 mode 5「赛博脉冲」 |
| 2 | 夜雨烈焰 | 近似「漂移烈焰」 |
| 3 | 警灯双闪 | 一致 |
| 4–7 | 自定义 / 赛博脉冲 / 极光波浪 / 赛道遥测 | Gemini 未覆盖 |

Gemini 称「待 v1.6 补全 mode 1–3」：**错误**——v2.2.5 已实现 0–7。  
**结论：可作后续视觉 polish 灵感；默认不要重写预设。**

### 7. 覆盖层 P1–P5 vs 现役 L0–L7 — 多处冲突，默认不要改灯语

| Gemini | 官方 | 结论 |
| --- | --- | --- |
| P1 FAULT：琥珀 (255,140,0) 320ms 双闪 + GPIO40 三连警示音 | `applyFaultStrobe`：2 Hz 全车红/暗红 (`255,0,0`/`18,0,0`)；未见 FAULT 自动联动三连蜂鸣（警示音走 WS `buzzer` warn=双响） | **冲突；改灯语/联动是产品决策，不进明天必做** |
| P2 刹车：brake>15% / HANDBRAKE / SOFT_BRAKE → 后阵全红 | `applyBrakeOverride` 仅在 `STATE_SOFT_BRAKE`；无 lighting 内直接读 brake% 或 FLAG_HANDBRAKE | 部分近似；扩展条件属后续 |
| P3 turn 1/2/3 琥珀外侧闪 320ms | `applyAmberTurns`：`turnBlink` 1.56 Hz，半周期亮；外侧 4 前灯 + 后外侧 4 列；turn=3 hazard | 大体一致（已实现） |
| P4 Forza + |yawRate|>25 红箭阵 | `applyDriftChevrons`：还要求 `PROFILE_DRIFT` + `MODE_DRIFT_FORZA`，且 `\|yawRateDps\|>25` **或** `|slipEstDeg|>8` | 近似；**slip 仅作灯效触发、不得进控制/故障**——硬约束已有。若改触发条件进后续 |
| P5 LOCKED：亮度降至设定 50% | `applyLockedAmbient`：0.25 Hz 冷蓝呼吸 + `LOCK_AMBIENT_MAX_BRIGHT=45` 硬顶；**不是** 50% of setting；且 LOCKED **不渲染用户 L0**，只叠 L3/L6 | **冲突；文档/批次 5 必须以 L5b≤45 为准** |

另：现役还有 L0.5 `set_matrix`、L2 倒车灯、L6 低电角落警示——Gemini 优先级表未完整覆盖。

### 8. 一期软件升级 + 物理柔光 / 二期硬件 — 全部后续

- 一期：Gamma 2.2、亚像素、WLED 特效、RMT DMA 换库、柔光条/熏黑片 → backlog / 硬件采购，非明天软件批次。
- 二期舵机 MCPWM：与批次 4「蜂鸣器 MCPWM **group0**」规划冲突面——文档已写「将来舵机用 group1」；Gemini 若默认往 group0 堆 **不要照搬**。须先规划 group/单元。
- 二期灯带 COB / HD108：HD108 拟用 GPIO 38 作 CLK 与现役 `PIN_DS18B20 = 38` **脚位冲突**；独立 UBEC、走线槽等属硬件 backlog。

### 9. 出处清单

Gemini 引 v1.5 zip / Docs：**不得覆盖** 官方 tag 源码。ESP-IDF RMT/MCPWM、NeoPixelBus #598、WLED 仅作后续调研参考。

## 明天批次影响

- **批次 5**：只对齐文档/测试/座舱 banner 到**现役** L7 红闪、L5b≤45、mode 0–7、`set_light` 现有字段；可引用本节「不要照搬」清单。  
- **不要**把一整套一期软件升级或 P1 琥珀灯语塞进明天必做。
