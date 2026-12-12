# ESP32-S3 四驱全向/漂移智能小车 · 现行接口与功能规范（v2.1.4 / FW 1.6.1+）

> 本文档面向 App 端开发与联调，所有端口、协议字段、状态枚举、位掩码与灯效编号均直接核对自当前车端固件源码（`esp32s3_car_fw/`）。

---

## 1. 网络拓扑与端口总览

| 服务 | 协议 | 端口 | 默认地址 | 用途 |
|---|---|---:|---|---|
| **SoftAP 热点** | Wi-Fi DHCP | — | `192.168.4.1/24` | 车端自建无外网局域网（App 需 Socket 级绑定至该 Wi-Fi） |
| **实时驾驶控制** | UDP 二进制 | `4210` | `192.168.4.1:4210` | 50Hz 36 字节定长控制帧（含 96-bit HMAC-SHA256 鉴权） |
| **遥测与外设指令** | WebSocket | `81` | `ws://192.168.4.1:81` | 会话认证（PIN）、20Hz 遥测推送、灯效/风扇/蜂鸣器/标定/OTA 申请 |
| **无线 OTA & 极简控车页** | HTTP | `80` | `http://192.168.4.1/` | `GET /` 内置极简网页控制台；`POST /api/ota` 推送 ECDSA 签名固件 |

---

## 2. WebSocket 协议（端口 `81`）

### 2.1 会话认证（必选第一步）
连接 `ws://192.168.4.1:81` 后，客户端首帧必须发送：
```json
{
  "cmd": "auth",
  "pin": "202608",
  "force": false
}
```
- `force`: 当已有客户端占线且小车处于 `STATE_LOCKED (0)` 或 `STATE_FAULT_LATCHED (3)` 时，传 `true` 可强制接管并踢出旧会话（旧会话收到 `SESSION_TAKEN_OVER`）。
- 连续 5 次 PIN 错误触发 30 秒锁定（`LOCKED_OUT`）。

**认证成功响应 (`auth_ok`)**：
```json
{
  "type": "auth_ok",
  "sessionId": 123456789,
  "sessionKey": "32位十六进制(128-bit会话密钥)",
  "fw": "1.6.1",
  "fwCode": 161,
  "minVer": 161,
  "otaKeyReady": true
}
```
> 拿到 `sessionId`（`uint32`）与 `sessionKey`（16 字节 hex 解码）后，UDP `4210` 端口方可签名发帧。

**认证失败响应 (`auth_err`)**：`reason` 取值：
- `SESSION_BUSY` / `SESSION_TAKEN_OVER` / `BAD_PIN` / `LOCKED_OUT`

### 2.2 车端 20Hz 遥测推送（`type: "tel"`）
```json
{
  "type": "tel",
  "fw": "1.6.1",
  "fwCode": 161,
  "state": 0,
  "profile": 0,
  "mode": 1,
  "gear": 2,
  "pivot": 0,
  "q1Cmd": 0,
  "vbat": 11.82,
  "curr": 0.45,
  "currSat": false,
  "pwr": 5.3,
  "tempC": 0.0,
  "fanDutyPct": 0,
  "fanLevel": 0,
  "yawRateDps": 0.0,
  "yawEstDeg": 0.0,
  "slipEstDeg": 0.0,
  "tiltDeg": 0.0,
  "latUs": 420,
  "faultMask": 0,
  "imuOk": true,
  "inaOk": true,
  "tempOk": true,
  "wheelRpm": [0, 0, 0, 0]
}
```
- `state`（`SafetyState`）：`0=LOCKED`（锁定 Q1 断）、`1=ARMED`（已解锁可行驶）、`2=SOFT_BRAKE`（UDP 抖动 200ms~1500ms 软刹）、`3=FAULT_LATCHED`（急停/断控/超时/翻滚锁存，Q1 断）。
- `wheelRpm` 顺序：`[FL(左前), FR(右前), RL(左后), RR(右后)]`。
- `latUs`：车端实测「收到有效控制帧 → 写入电机 PWM」微秒级耗时。

### 2.3 WebSocket 控制指令（需已认证会话）

1. **灯光设置 (`set_light`)**
   ```json
   {
     "cmd": "set_light",
     "mode": 0,
     "bright": 180,
     "turn": 0,
     "color": "#00D4FF",
     "pattern": 1,
     "speed": 5,
     "persist": false
   }
   ```
   - `mode` (`0..11`): `0` 穹光呼吸、`1` 星轨流光、`2` 夜雨烈焰、`3` 警灯双闪、`4` 自定义、`5` 赛博脉冲、`6` 极光波浪、`7` 赛道遥测、`8` 参量像素、`9` 矩阵微雨、`10` 骑士扫描、`11` 离心光翼
   - `bright` (`0..255`): 经车端二次感知曲线映射后输出（兼顾 `LED_MAX_MA=1500mA` 安全限流）
   - `turn` (`0..3`): `0` 关闭、`1` 左转琥珀流水、`2` 右转琥珀流水、`3` 应急双闪
   - `color` (`#RRGGBB` 或整数)、`pattern` (`0..3`: 常亮/呼吸/跑马/彩虹)、`speed` (`1..10`): 仅 `mode=4` 生效
   - **持久化边界**：`mode` / `bright` / `color` / `pattern` / `speed` 写入 `car_ui` NVS，可通过 `get_cfg` 或认证成功后的 `auth_ok.cfg` 回读；`turn` 只在会话内生效、**不写 NVS**（重连后回到 `0`）。安全覆盖层（故障 / 锁车 / 刹车 / 手刹 / 转向 / 低电）只在当帧像素上生效，永不回写这些设定。
   - **`persist` 会话主题开关（v2.3.0 起）**：
     - **缺省**（老 App）：保持现役行为，`mode` / `bright` / `color` / `pattern` / `speed` 按用户设定持久化；
     - **`false`**：只改 RAM 里的会话主题，**不写 `car_ui`**、不触发去抖落盘；重启或重新 `loadUiCfgFromNvs()` 后回到已保存的设定。切驾驶模式下发的推荐灯效走这一档，因此「切模式不会持久覆盖用户灯效」；
     - **`true`**：显式持久化（App 的「应用推荐灯效 / 保存为默认灯效」），把当前值记为新的已保存设定并落盘。
     - 会话主题生效期间，其它命令（如只改风扇）触发落盘时，车端会用"上次真正持久化的灯效"覆盖 `light*` 再写 NVS，所以会话主题**不会**被顺手写进去；`get_cfg` / `auth_ok.cfg` 新增只读字段 `lightSession`（`true` = 当前显示的是未持久化的会话主题），旧 App 忽略即可。


2. **散热风扇 (`set_fan`)**
   ```json
   { "cmd": "set_fan", "duty": 60 }
   ```
   - `duty` (`0..100`)：手动 50Hz 软 PWM 占空比（无温控、无测速）。响应 `{"type":"ack","cmd":"set_fan"}`。

3. **蜂鸣器 (`buzzer`)**（优先级：`warn > song > freq/ms`）
   - 短鸣：`{ "cmd": "buzzer", "freq": 1400, "ms": 120 }`
   - 警示双鸣：`{ "cmd": "buzzer", "warn": true }`
   - 彩蛋旋律《春日影》：`{ "cmd": "buzzer", "song": true }`

4. **IMU 水平零偏校准 (`gyro_cal`)**（仅 `LOCKED / FAULT_LATCHED` 生效）
   - `{ "cmd": "gyro_cal" }` → 排队至 Core 1 安全校准，响应 `{"type":"ack","cmd":"gyro_cal_queued"}`。

5. **修改配对 PIN / AP 密码 (`set_cred`)**（仅 `LOCKED / FAULT_LATCHED` 生效）
   - `{ "cmd": "set_cred", "newPin": "6位及以上", "newApPass": "8位及以上" }` → 写入 NVS，响应 `{"type":"ack","cmd":"set_cred"}`。

6. **申请无线 OTA 一次性令牌 (`req_ota`)**（需 `otaKeyReady == true` 且处于 `LOCKED / FAULT_LATCHED`）
   - `{ "cmd": "req_ota" }`
   - 成功返回：`{"type":"ota_token","token":"32位hex","expiresSec":60}`
   - 拒绝返回：`{"type":"ota_err","reason":"MUST_LOCK_Q1_FIRST" | "OTA_PUBKEY_NOT_CONFIGURED"}`

7. **WS 备用驾驶帧 (`drive`)**（仅兼容网页极简控制台使用，App 主链路走 UDP 4210）

8. **解锁进度 (`unlock_progress`)**（v2.3.1 起；仅 `LOCKED / FAULT_LATCHED` 生效）
   ```json
   { "cmd": "unlock_progress", "pct": 42 }
   ```
   - `pct` (`-1..100`)：App 在长按解锁期间每 50~100 ms 下发一次进度；`-1` 表示松手/取消，立即关闭进度层。
   - 车端把进度画在两条底灯上（从车尾向车头逐段点亮，100% 整圈纯白），2 s 无更新自动熄灭。
   - **不回 ack**（高频命令，避免淹没 WS 发送队列）；不在 `LOCKED / FAULT_LATCHED` 时车端强制忽略并清层。

9. **模式灯效绑定 (`set_mode_light`)**（v2.3.1 起）
   ```json
   { "cmd": "set_mode_light", "binds": [-1, -1, 2, 3, 0, -1, -1, -1] }
   ```
   - `binds[i]`：驾驶模式 `i`（`0..7`，与 UDP 帧 `mode` 同值域）绑定的预设灯效 `0..11`，`-1` = 不绑定。
   - 车端存 `car_ui/md_light`（CSV），切换驾驶模式时由 Core 1 自动套用该模式的绑定灯效；套用走「会话主题」语义（只改 RAM，不覆盖用户保存的默认灯效，也不写 `light*`）。
   - 响应 `{"type":"ack","cmd":"set_mode_light"}`；`get_cfg` / `auth_ok.cfg` 回读 `modeLight`（int[8]，`-1` = 未绑定）。
   - App 侧另存一份 SharedPreferences 副本（`car_mode_light/mode_light_binds`），实现「App 与小车双端保存」。

---

## 3. 36 字节 UDP 二进制驾驶控制帧（端口 `4210`，Little-Endian）

| 偏移 | 长度 | 类型 | 字段 | 取值与说明 |
|---:|---:|---|---|---|
| `0..1` | 2 | `uint16` | `magic` | 固定 `0xAA55` |
| `2..3` | 2 | `uint16` | `seq` | 16 位单调递增序号（防重放，窗口 `+32767`） |
| `4..7` | 4 | `uint32` | `sessionId` | 来自 `auth_ok.sessionId` |
| `8` | 1 | `uint8` | `flags` | 位掩码见下表 |
| `9` | 1 | `uint8` | `profile` | `0=PROFILE_MECANUM` (68mm), `1=PROFILE_DRIFT` (65mm) |
| `10` | 1 | `uint8` | `mode` | `0=IDLE`, `1=MECANUM_STD`, `2=DRIFT_NORMAL`, `3=DRIFT_FORZA` |
| `11` | 1 | `uint8` | `gear` | `1..4` 挡位速度比例 `{0.35, 0.58, 0.80, 1.00}` |
| `12` | 1 | `uint8` | `pivotCenter` | 麦轮旋转中心：`0=中心`, `1=前轴`, `2=后轴` |
| `13..14` | 2 | `int16` | `throttle` | `-1000..+1000`（正=前进，负=倒车） |
| `15..16` | 2 | `uint16` | `brake` | `0..1000`（非零时覆盖油门与倒车） |
| `17..18` | 2 | `int16` | `steer` | `-1000..+1000`（正=左转/逆时针，负=右转/顺时针） |
| `19..20` | 2 | `int16` | `strafe` | `-1000..+1000`（漂移车型下车端强制清零） |
| `21` | 1 | `uint8` | `tsmGain` | `0..100`（陀螺仪稳向增益 %） |
| `22` | 1 | `uint8` | `macroCtrl` | 低 4 位 `macroId (0..15)`，高 4 位 `macroSeq (0..15)` |
| `23` | 1 | `uint8` | `rsv` | 保留 `0x00` |
| `24..35` | 12 | `uint8[12]` | `macTag` | `HMAC-SHA256(sessionKey, bytes[0..23])` 截断前 12 字节 |

### `flags` 位定义（`DriveFlags`）
- `bit 0 (0x01)` `FLAG_UNLOCK_REQ`：零位解锁上升沿脉冲（需四轴全 0 + `FLAG_CTRL_LEASE=1`）
- `bit 1 (0x02)` `FLAG_ESTOP`：最高优先级软急停（立即切断 Q1 并锁存）
- `bit 2 (0x04)` `FLAG_HANDBRAKE`：漂移后轮动态抱死手刹（Normal & Forza 均可用）
- `bit 3 (0x08)` `FLAG_HEADLESS`：麦轮无头坐标旋转（IMU 离线时自动降级关闭）
- `bit 4 (0x10)` `FLAG_CTRL_LEASE`：前台控制租约标志（退后台 `onStop` / 手柄断连必须置 `0`，否则触发 `FAULT_LEASE_LOST`；`onPause` 仅顶栏警告“即将释放控制权”以避免通知/系统弹窗误锁，半透明弹窗期间仍可能短暂持权，需实车验证 A/B）
- `bit 5 (0x20)` `FLAG_USER_LOCK`：用户主动**安静锁车** → `STATE_LOCKED`（不置 `FAULT_LATCHED`、不触发 L7 红闪），灯效进入 L5b 冷蓝呼吸

> 手刹语义：`FLAG_HANDBRAKE` 是「按住后轮动态制动」，`HANDBRAKE_MAX_HOLD_MS = 5000` 后进入热保护——超时后**四轮切断动力**，直到松开手刹才恢复（不会悄悄恢复动力）。`HANDBRAKE_LOCK_MS = 160` 是早期短脉冲常量，仅为兼容保留。

---

## 4. 驾驶模式与手柄映射规范（App v2.1.3+）

| 车型 / 模式 | `profile` | `mode` | 左摇杆 | 右摇杆 | `LT` / `RT` 扳机 | 默认联动灯效 |
|---|---:|---:|---|---|---|---|
| **麦轮·有头** | `0` | `1` | 仅 `lx` 左右平移 | `rx` 原地转向 | `LT` 倒退 / `RT` 前进 (`brake=0`) | `0` 穹光呼吸 |
| **麦轮·无头** | `0` | `1` (`headless=true`) | 仅 `lx` 左右平移 | `rx` 原地转向 | `LT` 倒退 / `RT` 前进 (`brake=0`) | `5` 赛博脉冲 |
| **漂移·正常差速** | `1` | `2` | 仅 `lx` 左右转向 | 不用 | `LT` 倒退 / `RT` 前进 (`brake=0`) | `1` 星轨流光 |
| **漂移·Forza** | `1` | `3` | 仅 `lx` 左右转向 | 不用 | `LT` 刹车 / `RT` 油门 | `2` 夜雨烈焰 |

- **红线约定**：所有模式下手柄左摇杆 Y 轴均**不参与**油门/刹车；物理手柄在线时每 `400ms` 校验设备连接状态保活，防止稳住油门超过 `2.5s` 误触发死手锁车。
- **推荐灯效是会话级建议**：上表右列只是对应可见驾驶模式的推荐灯效编号，默认**不**改写车上 NVS；持久化只发生在用户显式点「应用推荐灯效 / 保存为默认」时（批次 8/9）。另外「三个可见驾驶模式（普通 / 漂移正常 / Forza）」与「十二套灯效 `mode=0..11`」是两个独立入口——任何一个灯效都可以在任意驾驶模式下被选择。

---

## 5. 故障位掩码（`faultMask`）与安全状态机

| 位 | 掩码值 | 枚举名 | 说明 | 是否锁存 Q1 |
|---:|---:|---|---|---|
| `0` | `0x0001` | `FAULT_ESTOP` | 软件急停触发 | 是 |
| `1` | `0x0002` | `FAULT_UDP_TIMEOUT` | UDP 断连超过 `1500ms` | 是 |
| `2` | `0x0004` | `FAULT_ROLLOVER` | 车身倾角超过 `55°` | 是 |
| `3` | `0x0008` | `FAULT_LOW_VBAT` | 3S 电池低于 `9.90V` 告警 | 否 |
| `4` | `0x0010` | `FAULT_INA_SAT` | 电流采样饱和 (`>8.05A`) | 否 |
| `5` | `0x0020` | `FAULT_IMU_OFFLINE` | IMU 离线（限速 60%、关 TSM/无头） | 否 |
| `6` | `0x0040` | `FAULT_TEMP_OFFLINE` | 温度传感器离线（仅信息提示） | 否 |
| `7` | `0x0080` | `FAULT_INA_OFFLINE` | INA226 离线（限速 50%） | 否 |
| `8` | `0x0100` | `FAULT_LEASE_LOST` | 控制租约丢失（退后台/手柄断连） | 是 |
| `9` | `0x0200` | `FAULT_ENCODER_STALL` | 编码器失步：目标转速 ≥ `6 RPM`（静摩擦起转门槛）且 `550ms` 内测得 ≤ `2 RPM` 的单轮，切断该轮输出并清 PID 积分 | 否 |

---

## 6. 灯效架构与 L0–L7（含 L4b）防混乱合成优先级（Core 1 @ 50Hz）

> 本节对应 `esp32s3_car_fw/src/lighting_engine.cpp`（v2.3.0 / 批次 7 重构后）。
> 「三个可见驾驶模式」与「十二套灯效」是两个独立入口：前者决定推荐基灯与调色板，后者是 `set_light.mode` 的 `0..11`。不要再把驾驶模式收窄成 `0..3`。

- **时间基**：全部采用 `advancePhase(phase, dt, freqHz)` 有限累加至 `[0, 1)`，杜绝长时运行浮点漂移与 `millis()` 溢出跳变。
- **执行位置**：`taskLightingCore1`（优先级 2、绑 Core 1、`pdMS_TO_TICKS(20)` = 50 FPS）；控车任务 `taskControlCore1` 同在 Core 1（优先级 4）。**没有**把灯效搬到 Core 0，也不要未实测就改成 100 FPS。
- **亮度映射**：`bright` 先经 gamma 2.2 感知 LUT（256 项，首次调用生成）再交给 FastLED；低电时 `effBright` 先压到 `≤100`。

### 6.1 三套驾驶模式推荐基灯（「多色」只活在这三套里）

| 可见驾驶模式 | `activeMode` | 推荐灯效 | 调色板 | 说明 |
|---|---:|---:|---|---|
| 普通（街车 / 麦轮） | `1` / `4` | `0` Street Dome | `PAL_STREET` 冷白→浅青 | 0.22 Hz 浅呼吸、底盘同色弱洗、不做彩虹与追光；转速不参与 |
| 漂移·正常差速 | `2` | `1` Star-Trail Comet | `PAL_DRIFT` 青→品红 | 彗星拖尾，后部左右镜像对称；速度跟平均转速（静止 0.06 Hz → 满转约 1 Hz），停车退化为稀薄微星点 |
| 漂移·Forza | `3` | `2` Night-Rain Flame | `PAL_FORZA` 紫→橙 | 热浪外扩 + 中心热核，保留底盘左右轻微不对称 |

- 调色板集中在 `lighting_engine.cpp` 的 `ThemePalette`（`deep` / `mid` / `hot`），改色只改这一处，不要在渲染函数里散落写死 RGB。
- `mode = 3..7`（警灯双闪 / 自定义 / 赛博脉冲 / 极光波浪 / 赛道遥测）不区分驾驶模式，行为与本轮重构前一致。
- 推荐灯效只是**会话级**建议：切驾驶模式默认不改写车上 NVS；只有用户显式点「应用推荐灯效 / 保存为默认」才持久化（批次 8/9）。

### 6.2 叠层合成顺序（低 → 高，分区互斥）

  - **L0 基础灯效**（`0..11`）：驾驶模式下渲染（低电 `1.0V < Vbat < 10.2V` 时亮度上限降至 `100`）。
  - **L0.5 尾灯像素灯语**：`set_matrix` 开启时覆盖尾灯 4×18（蛇形索引 `rearMatrixIndex()` 与 `applyTailMatrixOverlay()`）。
  - **L1 Forza 漂移侧滑箭头**：`ARMED + DRIFT_FORZA + (|yaw|>25°/s 或 |slip|>8°)`，仅绘制尾灯内区 `col=3..14`。`slipEstDeg` **只做灯效**，不参与控制与故障判断。
  - **L2 倒车灯**：`ARMED + 平均 RPM < -20`（`100ms` 消抖），点亮尾灯对称内窗 `col=4..6, 11..13` 冰白色。
  - **L3 转向灯 / 双闪**：外侧 4 列尾灯 + 外侧 4 颗前灯琥珀流水（1.56 Hz 闪 + 0.70 Hz 流水，4 颗亚像素加权）；`turn=3` 为双闪，只在会话内生效、不写 NVS。
  - **L4 网络软刹**：`STATE_SOFT_BRAKE`（UDP 抖动 `200ms~1500ms`）时尾灯全红。**界面文案不要叫「脚刹」**——它不是踏板刹车。
  - **L4b 真踏板刹车 / 手刹**（v2.3.0 新增，只读遥测）：`ARMED` 时 UDP `brake > 50` 走整片大红；`FLAG_HANDBRAKE` 走后排中下 3×6 的琥珀脉动（1.6 Hz）。两者都比 L3 低优先级，自动避让外侧 4 列转向灯。
  - **L5 锁车护盾**：`STATE_LOCKED`（用户锁车，`FLAG_USER_LOCK`）**不再保留 L0 预览**，改由 L5b 渲染：`0.25 Hz` 冷蓝呼吸、返回亮度硬顶 `≤45`（`LOCK_AMBIENT_MAX_BRIGHT`，不是设定值的 50%），并屏蔽运动态 L1/L2/L4；L3 双闪与 L6 四角警示仍叠在上层。
  - **L6 欠压四角警示**：`10.2V` 触发 / `10.6V` 恢复，四角红灯 `1.2Hz` 闪烁。
  - **L7 故障锁存红闪**：`STATE_FAULT_LATCHED`（含急停/断控/超时/翻滚/租约丢失）全车 120 颗 `2.0Hz` 红光爆闪，绝对覆盖下层所有灯效并直接返回。
  - **L8 解锁进度**（v2.3.1 新增，最高优先级）：App 长按解锁期间经 `unlock_progress` 下发 `0..100`，车端在 L7 之前直接返回这一层——前灯环暗蓝底、两条底灯从车尾向车头逐段点亮、100% 整圈纯白；2 s 无更新自动熄灭。透明目的：让「灯跟着长按进度走」，避免解锁时看不到反馈。
  - **底灯方向**：左架 `idxUnderL(y)=16+y`、右架 `idxUnderR(y)=32+y`（`UNDERGLOW_FLIP_LEFT/RIGHT` 默认均为 0，v2.3.1 已按实车把右架改回同向）。正方向约定 **y=0 车头、y=15 车尾**。两架排线实际朝向不同，这一处是唯一的方向补偿点；改灯序时先核对两条底灯的物理朝向，不要靠交换整段索引解决。`loopLed` 里左回程的 `15-(p-104)` 是绕车几何方向，与左右镜像无关，不要为了修左右去翻左侧。

### 6.3 覆盖层不写设定

- 所有安全覆盖层（L7 故障、L5b 锁车、L4/L4b 刹车与手刹、L3 转向、L6 低电）只改当帧像素，**不写 `car_ui` NVS、不改用户已保存的 `mode` / `bright` / `turn`**；App 侧显示「安全覆盖中·设定保留」，解锁或解除故障后回到用户保存的灯效。
- 灯控指令走 WebSocket（`set_light` / `set_matrix`），**不进 36 字节 UDP 驾驶帧**。
- V2.2-Tail 的 4×18 像素灯语与 8 套基础灯效是两条并行能力：前者是覆盖层，后者是 L0。

### 6.4 已知调研说法，勿照搬

以下说法来自外部调研（Gemini 等），与本仓实测不符，实施前必须核对源码：

| 说法 | 本仓事实 |
|---|---|
| 「FAULT 用琥珀色」 | 现行 L7 是 `2.0 Hz` 全红爆闪（`applyFaultStrobe`），不要改颜色 |
| 「LOCKED 亮度 50%」 | 现行 L5b 返回亮度硬顶 `≤45`，且是冷蓝呼吸、不是警灯 |
| 「换 NeoPixelBus / 升级灯效库」 | 现行 FastLED + WS2812B GRB；不换驱动、不升级库 |
| 「灯效任务搬 Core 0」 | 现行灯效在 Core 1 50 FPS，控车同在 Core 1；迁移需单独实测评估 |
| 「100 FPS 更顺滑」 | 未实测；保持 `pdMS_TO_TICKS(20)` |
| 「mode 只有 0..3」 | `set_light.mode` 是 `0..11`，设定存 `car_ui` 并可 `get_cfg` / `auth_ok.cfg` 回读 |

---

## 7. HTTP 无线 OTA 接口（端口 `80`）

- **Endpoint**：`POST http://192.168.4.1/api/ota`（`multipart/form-data` 上传 `.bin` 固件）
- **必需请求头**：
  - `X-OTA-Token`: 来自 WS `ota_token` 的一次性 32 位 hex 令牌（60 秒有效）
  - `X-FW-VersionCode`: 新固件整数版本号（须 `>= minAllowedVersionCode`）
  - `X-FW-MinVersionCode`: 新固件要求的最低允许版本
  - `X-FW-Size`: 固件字节数
  - `X-FW-SHA256`: 64 位小写 hex SHA-256
  - `X-FW-SigHex`: ECDSA P-256 DER 签名（hex）
- **车端校验顺序**：验证令牌 → 校验处于 `LOCKED/FAULT_LATCHED` 并强制拉低 `Q1` → 写入备用 OTA 分区并流式计算 SHA-256 → 校验全包大小、SHA-256 与 ECDSA P-256 签名 → 通过后设置防回滚基线并自动重启。
