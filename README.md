# ESP32-S3 4WD RC Car — 智能四驱漂移小车全栈工程 (`v3.0.0`)

[![Release](https://img.shields.io/github/v/release/FHAZ-141/ESP-car-APP?color=a3e635&label=Release)](https://github.com/FHAZ-141/ESP-car-APP/releases/latest)
[![Platform](https://img.shields.io/badge/Hardware-ESP32--S3%20%7C%204WD%20Diff-0ea5e9)](esp32s3_car_fw/)
[![Android](https://img.shields.io/badge/Android-Kotlin%20%2B%20Jetpack%20Compose-3ddc84)](app/)
[![OTA](https://img.shields.io/badge/OTA-ECDSA%20P--256%20%2B%20Rollback-f59e0b)](.github/workflows/release.yml)

一套从 **ESP32-S3 车端嵌入式固件（C++ / ESP-IDF + Arduino）** 到 **Android 原生双端控车终端（Kotlin / Jetpack Compose）** 的端到端四驱差速漂移小车工程。  
`v3.0.0` 全新采用 **Neo-Tokyo Mecha（新东京机甲）** 双端适配界面（横屏平板 / 手机全屏响应式），集成 **50 Hz HMAC-SHA256 加密控车**、**MPU6050 姿态闭环与实时 2.5D 线框视口**、**三区 WS2812 灯光与 4×18 尾灯像素画板**、**MIDI/简谱蜂鸣器流式歌单** 以及 **ECDSA P-256 签名防降级双分区 OTA**。

---

## 实机界面展示（`v3.0.0`）

| 主驾驶座舱（2.5D IMU 姿态视口 + 四联遥测） | 全高机甲工作台（三区灯光所见即所得调色） |
| :---: | :---: |
| ![v3.0.0 主驾驶座舱](docs/assets/v3_cockpit_tablet.png) | ![v3.0.0 机甲工作台](docs/assets/v3_workbench_drawer.png) |

---

## 核心特性

### 1. 实时低延迟安全控车链路
- **50 Hz UDP 加密指令帧**：固定 **36 字节**小端二进制帧（24B 帧头 + 12B 截断 **HMAC-SHA256**），内置 `FLAG_CTRL_LEASE` 控制租约、单调序号防重放、Session 接管鉴权与 MAC 防洪。
- **20 Hz WebSocket 遥测与配置同步**：实时上行 4 轮转速（RPM）、INA226 电压/电流/功率、MPU6050 姿态与偏航角速度、安全状态机、风扇 PWM 及三区灯光/歌单 NVS 配置。
- **物理与软件双重安全护栏**：长按解锁（车底灯带同步渲染解锁进度）、常驻顶部 **ESTOP 急停**、蓝牙/USB 手柄热拔出监听、后台失焦自动归零及 **死手看门狗**。

### 2. 四驱差速运动控制与三种驾驶模式
- **无舵机 4WD PVC 差速底盘**：四轮独立编码器闭环 + 速度 PID + 偏航闭环。
- **三大驾驶模式**：
  - **街道 (`DRIFT_STREET`)**：日常稳定跟手，双端自动屏蔽手刹误触；
  - **常规 (`DRIFT_NORMAL`)**：开放手刹与漂移辅助；
  - **AVCS (`DRIFT_AVCS`)**：角速度闭环锁定姿态漂移。
- **纯陀螺仪驱动 2.5D 战术视口**：60–120 fps 零重组绘制管线，实时映射 MPU6050 偏航与倾角、四轮推进矢量、风扇动画与三区实时灯珠。

### 3. 三区灯效引擎 & 4×18 尾灯矩阵
- **三区独立 WS2812B 驱动**：前灯 `1×16`、底盘双侧 `2×16`、尾灯 `4×18`（共 120 颗 LED），支持安全状态接管（急停/故障/低电/刹车/转向/倒车自动覆盖）。
- **12 种内置灯效 + 每模式独立三槽调色**：支持按键即预览（不污染 NVS）与一键存盘，并可为 `街道 / 常规 / AVCS` 分别绑定默认灯效。
- **尾灯灯语画板**：手机/平板单指拖绘 `4×18` 像素矩阵，支持预设灯语与帧写入动效。

### 4. 蜂鸣器音乐系统（MIDI / 简谱 / 车端歌单）
- 支持导入标准 `.mid` 文件（自动选主旋律轨）、简谱文本、频率序列与 JSON，App 端内置 `AudioTrack` 方波本地试听。
- **流式环形缓冲播放**（支持 credit/played 流控、断点续传、ESTOP 毫秒级静音）+ **车端 6 槽 NVS 持久化歌单**（单首上限 240 音符，带 CRC16 校验）。

### 5. 双端签名发布与防降级 OTA
- **App + 固件同仓一体化 CI/CD**（`.github/workflows/release.yml`）：推送 `v*` Tag 自动构建 Release 签名 APK 与带 Bootloader 回滚保护的 ESP32-S3 固件，使用 **ECDSA P-256** 签名并生成 `manifest.json`（`ESP32_CAR_OTA_V2`）。
- 车端严格校验 `SHA-256`、`ECDSA P-256` 签名与单调递增固件版本号（防降级 `ROLLBACK_BLOCKED`），升级失败自动回滚上一可用分区。

---

## 系统架构

```mermaid
flowchart LR
    subgraph Android["Android 控车终端 (Kotlin + Jetpack Compose)"]
        UI["Neo-Tokyo Mecha 座舱<br/>平板 / 手机双端自适应"]
        Ctrl["触控摇杆 / 物理手柄<br/>安全状态机 & 死手保护"]
        Audio["MIDI/简谱解析<br/>AudioTrack 试听"]
        OTA_App["OTA 客户端<br/>SHA-256 校验"]
    end

    subgraph Car["ESP32-S3 车端固件 (ESP-IDF + Arduino)"]
        Net["WiFi SoftAP (192.168.4.1)<br/>UDP:4210 / WS:81 / HTTP:80"]
        Motion["4WD 差速运动控制<br/>编码器 PID + MPU6050 AVCS"]
        Light["三区 WS2812 引擎<br/>前灯 + 底盘 + 4×18 矩阵"]
        Buzzer["蜂鸣器流式环缓冲<br/>6 槽 NVS 歌单"]
        OTA_FW["双分区 OTA + 回滚<br/>ECDSA P-256 验签"]
    end

    Ctrl -- "50 Hz 36B UDP (HMAC-SHA256)" --> Net
    UI <-- "20 Hz WebSocket 遥测 & NVS 配置" --> Net
    Audio -- "流式音符 / 歌单存盘" --> Buzzer
    OTA_App -- "HTTP POST + 验签" --> OTA_FW
    Net --> Motion
    Net --> Light
```

---

## 硬件与通信协议速查

| 项目 | 规格说明 |
|---|---|
| 主控芯片 | ESP32-S3-DevKitC-1-N8（240 MHz 双核，8 MB Flash，双 OTA 分区） |
| 驱动与底盘 | 4 路独立直流减速电机 + 霍尔编码器（PVC 漂移胎，四轮差速无转向舵机） |
| 传感器 | MPU6050（6 轴 IMU，100 Hz 姿态/偏航）+ INA226（3S 电池电压/电流/功率） |
| 灯光与外设 | WS2812B 三区灯珠（`1×16` + `2×16` + `4×18`）+ 2 线 PWM 散热风扇 + 无源蜂鸣器 |
| 无线连接 | ESP32-S3 SoftAP (`192.168.4.1`)；UDP `4210`（50 Hz 控车）；WS `81`（20 Hz 遥测）；HTTP `80`（OTA & 标定页） |
| 适配终端 | Android 8.0+（API 26–35），针对横屏平板（`w >= 840dp`）与横屏手机（`h < 500dp`）深度双端适配 |

---

## 仓库目录结构

```text
ESP-car-APP/
├── app/                     # Android Jetpack Compose 控车 App 源码
├── esp32s3_car_fw/          # ESP32-S3 车端固件源码（PlatformIO / ESP-IDF + Arduino）与主机单测
├── docs/                    # 架构、接口规范、双端设计规范、实车标定与展示资源
│   └── assets/              # v3.0.0 实机界面截图
├── scripts/                 # 仓库规则门禁、App/固件契约测试、本地构建与 MIDI 夹具生成脚本
├── .github/workflows/       # CI 编译/单测校验与 Release 一体化签名发版流水线
├── archive/                 # 历史版本过程交付物、阶段断点与旧版刷机脚本归档
├── 开发规范.md              # 仓库开发红线与 CI 门禁说明
└── README.md                # 项目展示首页（本文件）
```

---

## 快速体验与构建

### 1. 直接下载正式安装包（推荐）
前往 [GitHub Releases (`v3.0.0`)](https://github.com/FHAZ-141/ESP-car-APP/releases/latest) 直接获取：
- `esp32s3_car_app.apk` — 正式签名版 Android 安装包
- `esp32s3_car_fw.bin` — ECDSA 签名版 ESP32-S3 固件
- `manifest.json` — OTA 更新清单（可在 App 工作台「诊断 OTA」中填入直链检查更新）

### 2. 本地构建与提交前门禁
```powershell
# 1) 仓库规则与 App/固件协议契约门禁
python scripts/check_repo_rules.py
python scripts/test_app_fw_contract.py

# 2) Android 本地单测 + Debug APK 编译
./scripts/build_app_local.ps1 -Task both

# 3) ESP32-S3 固件编译与串口烧录（PlatformIO）
pio run -d esp32s3_car_fw -e esp32s3_car_rollback -t upload
```

---

## 核心文档索引

- [App 界面与功能接口规范](docs/App界面与功能接口规范.md) — 车端/App 全量通信协议、指令集与状态机权威活文档
- [App 界面重设计规范（双端适配版）](docs/App界面重设计规范-双端适配版.md) — `v3.0.0` 新东京机甲 UI 视觉、动效与平板/手机双端布局规范
- [动力系统技术文档](docs/动力系统技术文档.md) — 4WD 差速底盘动力模型、PID 参数与编码器标定说明
- [开发规范](开发规范.md) — 仓库规则门禁（R1–R9）、测试夹具生成与防回归约束
