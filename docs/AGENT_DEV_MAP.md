# ESP32-S3 4WD RC Car — Agent 模块化开发地图（v2.2）

> 本文件专为后续 AI Agent 二次优化设计：标明每个功能的唯一归属文件、可复用底层资产、修改边界与验证命令，避免跨文件误伤。

## 1. 固件模块地图（唯一工作树即本仓 `esp32s3_car_fw/`）

| 职责 | 文件 | 修改频率 | 说明 |
|---|---|---|---|
| **硬件引脚与安全阈值** | `include/car_config.h` | 低（已验证复用） | v2.9/v3.4 零冲突 GPIO、INA226/MPU6050/120-LED 常量、版本号 |
| **36B UDP 协议定义** | `include/car_protocol.h` | 低（契约锁定） | `UdpDrivePacket`（36B 小端）、`DriveFlags`、`macroCtrl` |
| **96-bit HMAC-SHA256** | `include/udp_crypto.h`, `src/udp_crypto.cpp` | 极低（已解耦） | 目标端 mbedTLS / 主机端 RFC 2104 自包含实现 |
| **8 项宏动作状态机** | `include/macro_controller.h`, `src/macro_controller.cpp` | **高（Agent 友好）** | 纯函数 `evaluateMacroStep()`，调参/新增宏只改本文件，零触碰安全锁 |
| **核心安全与运动混控** | `include/car_state.h`, `src/motion_control.cpp` | 中 | `MotionSafetyEngine` 跨核锁、两级断连看门狗、PID/TSM、扭矩分配 |
| **4×18 尾灯像素灯语** | `include/lighting_matrix.h`, `src/lighting_matrix.cpp` | **高（Agent 友好）** | 蛇形索引 `rearMatrixIndex()` 与 L0.5 像素层 `applyTailMatrixOverlay()` |
| **8 套基础灯效与 L0–L8（含 L4b）合成** | `include/lighting_engine.h`, `src/lighting_engine.cpp` | 中 | 三套驾驶推荐基灯（`ThemePalette`）+ 8 套灯效 + gamma 2.2 亮度映射 + L0–L7/L4b/L8 优先级合成，100% 支持主机端 `g++` 单测；**灯控不进 36B UDP 帧**，只走 WS `set_light` / `set_matrix`；底灯方向补偿在 `UNDERGLOW_FLIP_LEFT/RIGHT`（默认均 0；v2.3.1 按实车把右架从 `47-y` 改回 `32+y`，两架同向） |
| **底层驱动与蜂鸣器** | `include/hw_drivers.h`, `src/hw_drivers.cpp` | 低（已验证复用） | AT8236、PCNT 4x 编码器、MPU6050/INA226、3010 风扇、`buzzer_seq` & 《春日影》 |
| **网络、WS 81、HTTP OTA** | `include/net_ota.h`, `src/net_ota.cpp` | 中 | SoftAP、PIN 鉴权/抢占、20Hz 遥测、13 条 WS 指令（含 v2.3.1 的 `unlock_progress` / `set_mode_light`）、模式→灯效绑定存 `car_ui/md_light`、ECDSA P-256 OTA |
| **双核任务入口** | `src/main.cpp` | 极低 | Core 1 (100Hz 控车 + 50Hz 灯效) / Core 0 (网络与遥测) |

## 2. Android App 模块地图（`app/src/main/java/com/esp32s3/car/`）

| 职责 | 文件 | 说明 |
|---|---|---|
| **唯一协议参数入口** | `protocol/CarProtocolConfig.kt` | 端口、PIN、挡位比例、电压阈值、120fps 参数、App 更新清单 URL |
| **UDP 36B 签名编解码** | `protocol/UdpDriveCodec.kt` | 小端序封包 + 96-bit HMAC-SHA256 |
| **网络通信与遥测状态** | `protocol/CarNetworkClient.kt` | SoftAP Socket 级绑定（不劫持 5G）、WS 81 完整指令与错误/ACK 消费、HTTP OTA |
| **4×18 像素灯语预设库** | `protocol/MatrixPresets.kt` | 内置预设（关闭/爱心/笑脸/双箭头/格子旗）及 4×18 网格编解码 |
| **App 自身更新管理器** | `protocol/AppUpdateManager.kt` | 外网拉取 `manifest.json`、比对 `versionCode`、SHA-256 校验、`FileProvider` 唤起安装 |
| **物理手柄映射与保活** | `input/GamepadController.kt` | 400ms 连接保活、左摇杆 Y 轴永久禁用红线、四模式键位映射 |
| **120fps 主题与形态分类** | `ui/CockpitTheme.kt` | 麦轮机械青 / 漂移街机白黄双主题、手机/平板/折叠屏自适应 |
| **驾驶舱主 UI 与抽屉** | `ui/CockpitScreen.kt` | 120fps `withFrameNanos` 3D 车模、顶栏、底栏、三页抽屉（灯效/外设/维护） |
| **入口与生命周期绑定** | `MainActivity.kt` | 120Hz 刷新率锁定、50Hz UDP 协程、手柄断连清轴并撤销租约、`onPause` 顶栏告警 / `onStop` 置 `FLAG_CTRL_LEASE=0`（安全敏感项，需实车验证 A/B）、OTA 文件选择 |

## 3. 快速验证命令
- **本地 PlatformIO 编译固件**：在仓库 `esp32s3_car_fw/` 目录内执行 `& "$env:USERPROFILE\.platformio\penv\Scripts\pio.exe" run -e esp32s3_car_rollback`（本地验证用 rollback 环境，与发版一致；`esp32s3_car` 只是普通 env）
- **ibx 原生 C++17 + 双环境真实 Socket 联调**：`/data/home/workspace/dual_env_test_v22/run_all.sh`
- **APK 正式构建**：推送至 `FHAZ-141/ESP-car-APP` 触发 GitHub Actions (`build-debug-apk.yml` / `release.yml`)
