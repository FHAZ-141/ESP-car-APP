# App 界面与功能接口规范（活文档）

> **本规范以代码为准，设计稿只作背景。**（`E:\AgentLocal\tmp\grok-docs\*.md`、`docs\UI-T003-A-抽屉重排方案.md` 等只用于理解意图；与设计稿冲突时一律按当前工作树代码。）
> 基线：分支 `ci/d6-drawer-fix`，提交 `74b4d7d`（在其上另有一条「应用推荐/保存默认移出 showMatrix 守卫」的修正；`086dac2` 为 D6 主体提交），采样时间 2026-12-15。
> 所有 `文件:行号` 均相对仓库根 `E:\esp32s3_car_fw_v1.6`，行号以该提交为准；改码后由改动人同步刷新。

## 最近更新

| 日期 | 版本号 | 改了什么 | 提交 |
|---|---|---|---|
| 2026-12-15 | rc45 | 首版：按 086dac2 现状固化界面结构、状态模型、通信接口与调试约定 | 086dac2 |
| 2026-12-15 | rc45 | 修正：列表页 [应用推荐][保存默认] 原被 showMatrix 守卫包住（灯效页看不到），已移出放到亮度块之后；真机核对通过 | 74b4d7d |
| 2026-12-15 | 3.0.0 | 发布 v3.0.0（code 300）：新东京机甲 UI 双端重构、全栈 60–120fps 零重组动效、全高 4-Tab 工作台与纯 MPU6050 陀螺仪姿态追踪 | working-tree |

---

## 1. 文档定位与维护约定

| 项 | 约定 |
|---|---|
| 性质 | 长期活文档，供多 agent 并行开发/调试 App 时同步事实；不是设计提案，不描述尚未实现的功能。 |
| 真源 | 当前工作树源码；每个关键事实必须带 `文件:行号`。设计稿／历史审计（如 `docs\ESP-car-APP-灯效规范可用度笔记.md`）只作背景，冲突以代码为准。 |
| 强制同步 | 凡改动 **界面结构、状态字段（含 SharedPreferences key）、网络命令/字段、超时与阈值、构建/调试流程**，必须在**同一个提交／同一轮**里更新本文档，并在文首「最近更新」加一行（日期 / 版本号 rcXX / 改了什么 / 提交号）。 |
| 使用方式 | 其他 agent 动手前先读本文对应章节，再按 `文件:行号` 回读源码核对；改完先更新本文再提交。发现本文与代码不符，以代码为准并立即修本文。 |
| 门禁 | App 改动按 `开发规范.md:62-76`（本地 `build_app_local.ps1 -Task both` → 仓库规则检查 → 契约测试 → 只推 `ci/<topic>`）；协议/版本按 `开发规范.md:78-80`。 |
| 范围外 | 本文不替代 `待办与缺陷.md`（缺陷台账）、`docs\CAR_INTERFACE_AND_FEATURES.md`（车端协议全貌）、`docs\灯效开发规格-外部生成器版.md`（固件灯效权威规格）。 |

---

## 2. 工程与构建

### 2.1 仓库布局与源文件职责

| 路径 | 职责 | 依据 |
|---|---|---|
| `app/` | Android 控制器模块；包 `com.esp32s3.car`，入口 `.MainActivity`（exported / singleTop / sensorLandscape / resizeableActivity） | `app/build.gradle.kts:8,14`；`app/src/main/AndroidManifest.xml:13,17-28` |
| `esp32s3_car_fw/` | ESP32-S3 固件（PlatformIO）；版本常量在 `include/car_config.h` | `esp32s3_car_fw/include/car_config.h:1-30` |
| `scripts/` | 本地编译门禁、契约测试、仓库规则检查 | `scripts/build_app_local.ps1:8-11`；`scripts/test_app_fw_contract.py:14-15` |
| `docs/` | 方案 / 标定 / 交接文档（含本文） | `开发规范.md:15` |

`app/src/main/java/com/esp32s3/car/` 主要源文件：

| 文件 | 职责 | 依据 |
|---|---|---|
| `MainActivity.kt` | 状态宿主：收集遥测、装配 CockpitRootScreen、下发命令、持久化绑定、OTA/App 更新 | `MainActivity.kt:84-109,162-193,287-319,375-536` |
| `ui/CockpitScreen.kt` | 根屏、顶栏、告警条、三区布局、Car3DViewport、平板遥测栏、底部 QuickBar、抽屉壳 | `ui/CockpitScreen.kt:77-181,282-465,659-948,1630-1764,1819-1908` |
| `ui/CockpitDrawer.kt` | 右抽屉四段（灯效 / 尾灯灯语 / 外设调校 / 诊断 OTA）、11 状态预览与灯效详情编辑器 | `ui/CockpitDrawer.kt:68-159,161-188,819-1135,1319-1930` |
| `ui/CockpitTheme.kt` | 石墨香槟调色板、主题 token、形态判定、状态色 | `ui/CockpitTheme.kt:13-75,107-116,171-255` |
| `ui/LightPaletteEditor.kt` | 三色（背景/主/副）编辑组件，被灯效列表与详情页复用 | `ui/LightPaletteEditor.kt:1-303`；`ui/CockpitDrawer.kt:596-694` |
| `ui/UnlockGate.kt` | 解锁门禁（长按 1500ms / 等遥测） | `ui/UnlockGate.kt:7,22,31-36` |
| `protocol/CarProtocolConfig.kt` | 地址、端口、UDP 帧、遥测默认值、模式/预设/故障位 | `protocol/CarProtocolConfig.kt:11-140` |
| `protocol/CarNetworkClient.kt` | WS 控制 + UDP 驾驶下发 + 遥测解析 + OTA 上传 + 蜂鸣流控 | `protocol/CarNetworkClient.kt:29-89,208-961` |
| `protocol/UdpDriveCodec.kt` | 36B 小端帧 + 96-bit HMAC 签名封包 | `protocol/UdpDriveCodec.kt:8-63` |
| `protocol/MatrixPresets.kt` | 尾灯 4×18 手写预设（关闭/爱心/笑脸/双箭头/格子旗） | `protocol/MatrixPresets.kt:7-58` |
| `protocol/AppUpdateManager.kt` | App 外链更新（manifest 拉包、versionCode 比对、SHA-256、FileProvider 安装） | `protocol/AppUpdateManager.kt:58-59`；`开发规范.md:25` |
| `input/GamepadController.kt` | 手柄轮询与映射 | `input/GamepadController.kt:1-151` |
| `audio/BuzzerPreview.kt`、`BuzzerTextParser.kt`、`MidiParser.kt` | 蜂鸣器试听、文本音符解析、MIDI 解析（轨号/音符上限） | `audio/BuzzerPreview.kt:1-313`；`audio/BuzzerTextParser.kt:1-512`；`audio/MidiParser.kt:1-480` |
| `src/test/java/com/esp32s3/car/` | JVM 单测（解析器、灯效编辑器、映射逻辑） | `app/src/test/java/com/esp32s3/car/audio/BuzzerTextParserLimitTest.kt` 等 |

### 2.2 本地编译门禁

| 项 | 值 | 依据 |
|---|---|---|
| 命令 | `powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build_app_local.ps1 -Task both`（`-Task test` 只跑单测，`assemble` 只出 APK） | `开发规范.md:67-71`；`scripts/build_app_local.ps1:8-11` |
| 动作 | `both` = 先 `testDebugUnitTest` 再 `assembleDebug`，并打印 debug APK 路径 | `scripts/build_app_local.ps1:58-68` |
| 通过标志 | 末行 `=== ALL GREEN ===`；失败打印 `e:` / `error:` 行，日志在 `build-logs\*.log` | `scripts/build_app_local.ps1:71`；`开发规范.md:72` |
| 工具链 | `E:\AgentLocal\android\{jdk17,gradle-8.9,android-sdk}`（JDK 17.0.13 / Gradle 8.9 与 CI 同版 / platform-tools + android-35 + build-tools 35.0.0） | `scripts/build_app_local.ps1:3-7,24-38`；`开发规范.md:63-65` |
| 代理 | `127.0.0.1:7890`（首次拉依赖约 760MB，写入 GRADLE_OPTS） | `scripts/build_app_local.ps1:16,32-38`；`开发规范.md:73` |
| 日志 | `build-logs/` | `scripts/build_app_local.ps1:39-46` |

### 2.3 CI 与版本契约

| 项 | 值 | 依据 |
|---|---|---|
| 触发 | push `master` / `ui/**` / `ci/**`，以及 `workflow_dispatch`；日常只推 `ci/<topic>` | `.github/workflows/compile-check.yml:6-12`；`开发规范.md:75` |
| 步骤 | 仓库规则 + 契约测试 → 固件主机单测（g++）→ JDK17 → Gradle 8.9 → `gradle testDebugUnitTest` → `gradle assembleDebug` → 上传 APK / 单测日志 → `ui-preview` 滚动预览 tag | `.github/workflows/compile-check.yml:22-123` |
| 固件版本 | `FW_VERSION_STR "2.3.2-rc45"`、`FW_VERSION_CODE 268U` | `esp32s3_car_fw/include/car_config.h:10,13` |
| App 版本 | `versionCode` 兜底 `268`、`versionName` 兜底 `2.3.2-rc45`，必须与固件**完全一致** | `app/build.gradle.kts:14-19`；`开发规范.md:76,79` |
| 契约测试 | `python scripts/test_app_fw_contract.py` 校验 app fallback 跟随固件的 code/string，并查命令名/字段/上限（文本契约，不替代单测） | `scripts/test_app_fw_contract.py:225-241`；`开发规范.md:80` |

### 2.4 装机与联调

| 项 | 值 / 步骤 | 依据 |
|---|---|---|
| adb | `E:\AgentLocal\android\android-sdk\platform-tools\adb.exe`；平板序列号 `7006ccd8`（本轮联调约定） | 联调环境约定（非源码常量） |
| 安装 | 本地 debug APK 与 CI 签名不同：先 `adb uninstall com.esp32s3.car` 再 install；**卸载会清 App 本地数据**（`car_mode_light` 绑定会丢） | 联调环境约定；`MainActivity.kt:45,829-830` |
| 截图 | `adb shell screencap -p /sdcard/x.png` + `adb pull /sdcard/x.png <本地路径>`；**不要用 PowerShell `>` 重定向**（会破坏 PNG 二进制） | 联调环境约定；同类坑见 `开发规范.md:160` |
| 分辨率 | 平板物理 2400×3392 竖屏；横屏截图 3392×2400（`sensorLandscape`，`AndroidManifest.xml:22`）；点按坐标必须按截图换算 | 联调环境约定；`app/src/main/AndroidManifest.xml:22` |
| 安装器 | OPPO 安装器会弹确认页，需 tap「安装」 | 联调环境约定 |

---

## 3. 界面结构（当前实现）

### 3.1 根屏 `CockpitRootScreen`（`ui/CockpitScreen.kt:77-181`）

| 区块 | 内容 | 依据 |
|---|---|---|
| 顶栏 `TopHudBar` | 安全/锁定态 chip、电量、连接态、租约态、故障计数、外设抽屉、长按解锁（1500ms）、ESTOP 急停 | `ui/CockpitScreen.kt:659-948`（安全 694-794；电量/连接/租约 796-830；右侧 832-946） |
| ⚠ 顶栏实际按钮 | **没有「返回」按钮，也没有「档位」chip**；档位在 `BottomQuickBar`（`:1680`），返回用系统 BackHandler（`:207-218`） | `ui/CockpitScreen.kt:207-218,832-946,1680` |
| 告警条 | `CockpitStatusBanner`，优先级：断连 > 故障 > 租约告警 > 解锁反馈 > 输入未回中 | `ui/CockpitScreen.kt:316-334` |
| 三区布局 | 左摇杆 + 中 `Car3DViewport` + 右摇杆/手刹；方折叠形态改为车模在上、摇杆行在下 | `ui/CockpitScreen.kt:338-393,395-465` |
| 车模 | `Car3DViewport`，最小高度 140dp | `ui/CockpitScreen.kt:415-423,1243-1524` |
| 平板遥测栏 | `TabletTelemetryRail`，宽 208dp；四轮 RPM（比例 0.45/0.65/0.85/1.00）+ 电压/电流/功率/yaw/slip/倾角/风扇/舵机/模式/档位 | `ui/CockpitScreen.kt:425-433,1819-1908`；`protocol/CarProtocolConfig.kt:48` |
| 底部 `BottomQuickBar` | 胶囊：VISIBLE_MODES 模式 chips（漂移街道/常规/AVCS）→ 档位 1..4 → 左转/右转/双闪/喇叭/动作预设 | `ui/CockpitScreen.kt:1630-1701`（模式 1663-1667；档位 1680；操作 1694-1698） |
| 抽屉壳 | `RightControlDrawer`，四段左侧轨道 + 单卡片右侧内容，宽度按形态 | `ui/CockpitDrawer.kt:68-159,2079`；`ui/CockpitScreen.kt:267-271` |

顶栏逐项（行号）：

| 元素 | 内容 | 行号 |
|---|---|---|
| safety chip | 锁定/布防/软刹/故障（故障用 `palette.danger` + 计数） | `:694-794` |
| 电量 chip | 按 vbat 着色（warn/danger/ok），显示百分比 | `:680-686,796-810` |
| 连接 chip | 已连 / 等遥测 / 重连#n / 断连 | `:719-724,811-820` |
| 租约 chip | 有租约 / 将失权 / 无租约 | `:725-729,821-830` |
| 故障 chip | `故障 ×n`（activeFaultCount） | `:687,822-830` |
| 外设抽屉 | HudPill 打开右抽屉 | `:838-847` |
| 长按解锁 | 112×56dp，按住 1.5s，200ms 保活进度回调 | `:848-932` |
| ESTOP | `dangerSolid`，≥96dp，最小关键触控区 | `:934-945` |

### 3.2 抽屉四段（`ui/CockpitDrawer.kt:68-188`）

轨道四段（左 120dp 固定，`:2079`）：

| 段 | 主标题 / 副标题 | `activeTab` 映射 | 行号 |
|---|---|---|---|
| 0 | 灯怎么亮更好看 / 灯效 · 配色 | → tab 0（灯效列表 + 详情） | `:161-170,255-260,288-289` |
| 1 | 尾灯想说什么 / 4×18 灯语 | → tab 0（复用 `LightingDrawerTab` 的矩阵区块 `:1077-1134`） | `:161-188,255-260,288-289` |
| 2 | 这台车怎么调 / 外设 · 调校 | → tab 1（`PeripheralsDrawerTab`） | `:255-260,1319-1637` |
| 3 | 给它检查一下 / 诊断 · OTA | → tab 2（`MaintenanceDrawerTab`） | `:255-260,1639-1930` |

**灯效页列表**（`detailMode == null`，`ui/CockpitDrawer.kt:863-870,891-1075`）：

| 序 | 区块 | 行号 |
|---|---|---|
| 1 | 安全提示 `LightingSafetyOverrideNotice` | `:895` |
| 2 | 当前灯效（编号 + 名称 + 三色圆点 + 亮度） | `:897-922` |
| 3 | 只读说明（两行） | `:926-932` |
| 4 | 模式灯效绑定（三个 VISIBLE_MODES，循环 0..11 / -1） | `:934-953` |
| 5 | 状态预览：「当前」+ 11 状态 chips；3s 手动超时；低电 10.2 触发 / 10.6 恢复迟滞 | `:955-1003`（迟滞 `:960-969`） |
| 6 | 三区预览 `TriZoneLedPreview`（mode4 主色取本地草稿 `:1004-1016`） | `:1017-1025` |
| 7 | 灯效列表 12 行：单击应用，再点进详情 | `:1033-1063` |
| 8 | 全局亮度滑杆 | `:1065-1071` |
| 9 | `[应用推荐]` `[保存默认]`（D6 调整后位于亮度下方） | `:1077-1086` |
| 10 | 尾灯灯语：4×18 标题 + 5 预设 + 可点矩阵 + `[下发手绘灯语]` `[关闭灯语]` | `:1089-1131` |

**灯效详情页**（`detailMode != null`，`ui/CockpitDrawer.kt:555-816,872-887`）：

| 序 | 区块 | 行号 |
|---|---|---|
| 1 | 返回 + 灯效名称 + 安全提示 | `:581-593` |
| 2 | 此灯效配色（背景/主色/副色三槽：16 色板 4 行 + HSV 滑杆；仅本地草稿） | `:596-694` |
| 3 | 运动 / 状态映射（只读） | `:697-703` |
| 4 | `[预览]`（只写 RAM）/ `[保存]`（写 NVS）/ `[恢复]` | `:706-739` |
| 5 | mode4 自定义主色（立即下发，5 色） | `:746-764` |
| 6 | mode4 图案（0常亮/1呼吸/2流水/3彩虹）+ 速度（1..10） | `:767-784` |
| 7 | 亮度滑杆（全局） | `:789-796` |
| 8 | `[保存]` / `[恢复默认]`（该 mode 三色复位并写 NVS）+ 恢复自定义参数（#00D4FF / pattern1 / speed5，不写 NVS） | `:799-811` |

**尾灯灯语段**（段 1，仍走 tab 0 的 `LightingDrawerTab`）：4×18 矩阵、5 预设、手绘下发/关闭，即列表页矩阵区块 `:1077-1134`（段映射见 `:255-260`、分发见 `:288-289`）。

**外设调校段**（`PeripheralsDrawerTab`，`:1319-1637`）：

| 序 | 区块 | 行号 |
|---|---|---|
| 1 | 喇叭与音乐：《春日影》+ 自定义音符；短鸣/长鸣/双鸣/播放 | `:1417-1430` |
| 2 | MIDI 导入 / 试听 / 停止 / 轨道 / 预设 / 钢琴条 / 曲谱文本 | `:1432-1505` |
| 3 | 下发到车（自动分段流式）/ 中止 + 流进度 | `:1506-1526` |
| 4 | 车端歌单（NVS 1..6 槽位：保存/播放/删除/刷新） | `:1536-1603` |
| 5 | 散热风扇 PWM 滑杆 | `:1605-1610` |
| 6 | TSM 滑杆（无 IMU 时禁用） | `:1612-1622` |
| 7 | 前后扭矩分配滑杆 | `:1624-1629` |
| 8 |  pivot / 无头归零（漂移 UI 中隐藏，回调保留） | `:1630-1636` |

**诊断 OTA 段**（`MaintenanceDrawerTab`，`:1639-1930`）：

| 序 | 区块 | 行号 |
|---|---|---|
| 1 | 故障诊断：mask、IMU/INA/TEMP、faults、lastCmdError/lastAckCmd | `:1677-1693` |
| 2 | 锁车门禁 / IMU 水平零偏校准 `gyro_cal` / 修改 PIN 与 AP 密码 `set_cred`（两步确认，PIN≥6、AP≥8、3s 超时） | `:1695-1755` |
| 3 | 远程更新与固件缓存：App/FW 版本展示、检查更新/镜像加速/源地址、下载并安装 APK、缓存固件、网络设置、使用缓存固件 | `:1757-1827`（版本 `:1772`） |
| 4 | 已缓存固件刷写（5s 二次确认） | `:1829-1882` |
| 5 | 本地文件离线兜底 OTA（选 .bin/.json，5s 二次确认） | `:1884-1929` |

### 3.3 响应式形态（`ui/CockpitTheme.kt:171-255`）

| 形态 | 判定 | 摇杆 | 抽屉宽 | 字号系数 |
|---|---|---|---|---|
| `ULTRA_WIDE_PHONE` | 宽高比 ≥ 1.75 | 122dp（从 136 降到 122 让标签放下） | 336dp | 1.0 |
| `WIDE_TABLET` | 1.35–1.75 | 154dp | 384dp | 1.25 |
| `SQUARE_FOLDABLE` | < 1.35 | 142dp | 356dp | 1.1 |

判定入口 `classifyFormFactorStable` 带 ±0.03 迟滞（`ui/CockpitTheme.kt:193-219`；根屏调用 `ui/CockpitScreen.kt:238-241`）；最小触控 48dp、关键 56dp（`:226,232`）；顶栏预留 72dp（`:242`）。紧凑标签阈值 820dp×字号系数、±16dp 带（`ui/CockpitScreen.kt:247-251`）。

### 3.4 主题 token（石墨香槟，`ui/CockpitTheme.kt:13-75`）

| token | 值 | 说明 / 行号 |
|---|---|---|
| `bgTop` / `bgBottom` | `#0B0B0D` / `#141416` | 两套模式共用（`:134-168`） |
| `panelBg` / `panelBgElevated` / `previewWell` | `#1C1E22` / `#262A31` / `#101114` | 面板/抬升/预览井（`:30,50,55`） |
| `panelBorder` / `panelBorderStrong` / `panelEdgeFloating` | `0x1FFFFFFF` / `0x8CC6B89A` / `0x9EC6B89A` | 边框/强调/浮动边（`:31,32,47`） |
| `accent` / `accentSoft` / `onAccent` | `#C6B89A` / `0x24C6B89A` / `#14120E` | 香槟主色（`:22,37,51`） |
| `textPrimary` / `textMuted` / `disabled` | `#E9E6DF` / `#A7A39A` / `#5C5852` | 文字三级（`:24,25,38`） |
| `ok` / `warn` / `danger` / `dangerSolid` | `#2EE59D` / `#E0A256` / `#FF2A4B` / `#C43439` | 状态色（`:26-36`） |
| `lockedState` | `#6E8BA8` | 锁车态（`:33`；顶栏 `:702-710`） |
| `chipIdleBg` / `previewCellOff` / `shadow` | `0x10FFFFFF` / `#2A2C30` / `0x66000000` | 芯片/熄灭格/阴影（`:42,54,56`） |
| `cornerRadius` | 8.dp | `:34` |
| `CockpitTokens` | hairline 1dp、strokeEmphasis 1.5dp、spaceXs/Sm/Md 4/8/12dp、typeCaption/Body/Hud/Critical 10/12/14/15sp | `:65-75` |
| `LightingStateColors` | brake `#FF1E2D`、handbrake `#D4893A`、turn `#FF8A00`、reverse `#D2F0FF`、slip `#FF6E24`、fault `#FF2A4B`、locked `#6E8BA8`、lowBattery `#FF4D5E` | `:107-116` |

### 3.5 状态预览（`ui/CockpitDrawer.kt:1141-1282`）

`LightPreviewState` 11 项（`:1141-1152`）：FAULT（全车红静态亮相）、LOCKED、LOW_BATTERY、TURN、SOFT_BRAKE、BRAKE、HANDBRAKE、REVERSE、SLIP、FORWARD、STANDBY；另加「当前」chip（`:955-1003`）。

| 状态 | 预览色 | 当前判定条件（App 侧） | 行号 |
|---|---|---|---|
| FAULT | `#E23B4A` | `safetyState == FAULT_LATCHED || estopActive` | `:1142,1169` |
| LOCKED | `#6E8BA8` | `safetyState == LOCKED` | `:1143,1170` |
| LOW_BATTERY | `#FF4D5E` | 本地 vbat 迟滞：≤10.2 置位，≥10.6 清除 | `:960-969,1173` |
| BRAKE | `#FF1E2D` | `touchBrake`（本地 UI 输入） | `:1145,1176` |
| HANDBRAKE | `#D4893A` | `touchHandbrake`（本地 UI 输入） | `:1146,1177` |
| SOFT_BRAKE | `#E0A256` | `safetyState == SOFT_BRAKE` | `:1147,1178` |
| TURN | `#FF8A00` | `turnMode` 1/2/3 | `:1148,1179` |
| REVERSE | `#D2F0FF` | 四轮均值 rpm < −20 | `:1149,1180` |
| SLIP | `#FF6E24` | `|yawRate| > 25 || |slipEst| > 8` | `:1150,1181` |
| FORWARD | `#C4A574` | 四轮均值 rpm > 20 | `:1151,1182` |
| STANDBY | `#8A8378` | 以上均不满足 | `:1152,1183-1184` |

`resolveLightPreviewState` 优先级为**单选**（`:1156-1185`）：FAULT > LOCKED > LOW_BATTERY > BRAKE > HANDBRAKE > SOFT_BRAKE > TURN > REVERSE > SLIP > FORWARD > STANDBY。`TriZoneLedPreview` 按状态上色（`:1188-1282`），Canvas 高 74dp（`:1284-1290`）。

---

## 4. App 状态模型

### 4.1 `MainActivity.kt` 主要状态（`MainActivity.kt:84-126`）

| 变量 | 类型 / 初值 | 含义；谁写 → 谁读 | 行号 |
|---|---|---|---|
| `uiModeState` | `DriveModePreset`，默认 `DRIFT_STREET` | 驾驶模式；UI 模式 chip 写 → 根屏/车模/主题读 | `:85` |
| `uiGearState` | `Int`，默认 2 | 档位 1..4；QuickBar 写 → 根屏与 UDP `gearRatio` 读 | `:86,264` |
| `uiPivotState` / `uiTurnState` | `Int`，默认 0 |  pivot 偏移 / 转向（0..3）；抽屉/QuickBar 写 → `sendLight` 读 | `:87-88,494` |
| `uiLightModeState` | `Int`，默认 0 | 当前灯效 0..11；**车端 `cfg.lightMode` 写**（`:294`）；灯效列表经 `onLightChange` 写（`:485`）→ 抽屉/预览/发送读 | `:89,294,485` |
| `uiBright` | `Int`，默认 180 | 全局亮度 0..255；车端 cfg 写（`:295`）/滑杆写 → `sendLight` 读 | `:90,295,494` |
| `uiCustomColorState` / `Pattern` / `Speed` | `String "#00D4FF"` / `Int 1` / `Int 5` | mode4 自定义主色/图案/速度；车端 cfg 写（`:296-298`）→ 详情编辑与 `sendLight` 读 | `:91-93,296-298` |
| `uiFanState` / `uiTorqueState` | `Int 0` / `Int 50` | 风扇 PWM / 前轴扭矩%；车端 cfg 写（`:299-300`）→ 抽屉滑杆与 `sendFan`/`sendTorqueBias` 读 | `:94-95,515,517` |
| `uiMatrixRowsState` / `Color` / `Enabled` | `IntArray(4)` / `"#FFD600"` / `false` | 尾灯 4×18 字模；车端 cfg 写（`:301-303`）→ 矩阵页与 `sendMatrixSign` 读 | `:96-98,504,513` |
| `uiModeLightBindsState` | `List<Int>`，`List(8){-1}` | 模式灯效绑定；车端 cfg 有则用（`:304-313`），否则读本地 SharedPreferences 并下发（`:314`）→ 抽屉绑定页读 | `:100,304-315` |
| `uiModePalettesState` | `Map<Int, List<String>>`，空 | 车端每 mode 三色；`cfg.lightPalettes` 写（`:316-319`）→ 灯效列表/详情读 | `:102,316-319` |
| `uiMacroOpenState` / `uiGamepadConnectedState` | `Boolean` | 动作预设展开 / 手柄连接 → 根屏读 | `:103-104` |
| `uiHasControlLeaseState` | `Boolean true` | 有控制权租约；遥测写（`:287-320`）→ 顶栏/解锁门禁读 | `:105` |
| `uiLeasePauseWarningState` / `uiInputsCenteredState` | `Boolean false` / `true` | 将失权告警 / 输入回中 → 告警条读 | `:106-107` |
| `uiEstopLatchState` | `Boolean false` | ESTOP 锁存；按钮写（`:934-945`），仅新 ARMED 遥测清除（`:327-336`）→ 解锁门禁读 | `:108,327-336` |
| `uiUnlockFeedbackState` | `String?` | 解锁进度/提示；长按回调写（`:455`）→ 告警条读 | `:109,455` |
| OTA / App 更新状态 | 多组 `mutableStateOf` | 签名元数据 / 刷写进度 / 下载进度与错误 | `:112-126` |
| 蜂鸣器导入状态 | song/notes/slot 等 | MIDI/文本导入草稿与歌单 | `:139-142` |

车端 `cfg.syncSeq` 变化时统一把配置写回本地 UI 状态（`:292-320`）；状态装配进 `CockpitRootScreen`（`:375-399`）。

### 4.2 本地持久化（SharedPreferences）

| key | 存储名 | 内容 | 行号 |
|---|---|---|---|
| `mode_light_binds` | `car_mode_light` | 8 个逗号分隔 int（-1/0..11），模式灯效绑定；`loadModeLightBinds` 读、`persistModeLightBinds` 写、`updateModeLightBind` 同时下发 `set_mode_light` | `MainActivity.kt:45,829-856` |

> App 侧 `src/main` 仅此一个 SharedPreferences key；灯效/绑定等其它配置以车端 NVS（`car_ui`）为真源（`MainActivity.kt:419,492,884,900`）。卸载 App 会清掉这份绑定。

### 4.3 解锁门禁

`UNLOCK_LONG_PRESS_MS = 1500L`；`UnlockGate.LONG_PRESS / WAIT_TELEMETRY`；`computeUnlockGate` 仅在 `!telemetry.connected` 时要求等遥测，否则长按（`ui/UnlockGate.kt:7,22,31-36`；消费点 `MainActivity.kt:323-325,1153,1157,1171,1269`）。`slipEstDeg` 不参与解锁判定。

---

## 5. 通信接口（App 侧视角）

### 5.1 传输层

| 项 | 值 | 依据 |
|---|---|---|
| AP / 目标 | `CAR_HOST = 192.168.4.1`；`bindSoftApWifi()` 绑定车热点 Network | `protocol/CarProtocolConfig.kt:11`；`CarNetworkClient.kt:208` |
| WS 控制 | `ws://192.168.4.1:81`，`DEFAULT_PIN 202608`，断线重连/强制接管 | `protocol/CarProtocolConfig.kt:13,15,19`；`CarNetworkClient.kt:235,285,290` |
| UDP 驾驶 | `4210` 端口，50Hz（20ms），36B 签名帧；`sessionKey` + `sessionId` 就绪才发 | `protocol/CarProtocolConfig.kt:12,20-28`；`CarNetworkClient.kt:539-551`；`UdpDriveCodec.kt:38-63` |
| HTTP OTA | `http://192.168.4.1:80`，一次性 token + 签名固件上传 | `protocol/CarProtocolConfig.kt:14,16`；`CarNetworkClient.kt:882-945` |
| 遥测频率 | WS 20Hz 推送，App 以 24f 平滑到 120fps 渲染 | `protocol/CarProtocolConfig.kt:61-63`；`docs/CAR_INTERFACE_AND_FEATURES.md:13,49` |

### 5.2 下行命令清单（App → 车）

| 命令 | 关键字段 | App 触发入口 | 实现 |
|---|---|---|---|
| `get_cfg` | 无；返回 cfg（syncSeq） | 连接成功 / 抽屉 | `MainActivity.kt:867`；`CarNetworkClient.kt:553-555` |
| `set_light` | `mode`(0..11，可空=不改)、`bright`(0..255)、`turn`(0..3)、`color`、`pattern`(0..3)、`speed`(1..10)、`persist`(可空) | 摇杆/QuickBar/灯效列表/推荐/保存默认 | `MainActivity.kt:192,444,494,877,893`；`CarNetworkClient.kt:611-652` |
| `set_light_pal` | `mode`(可空=当前全部)、`reset`、`bg`/`primary`/`secondary`、`persist` | 配色三槽应用 / 恢复 / 保存默认 | `MainActivity.kt:414-436`；`CarNetworkClient.kt:659-681` |
| `set_matrix` | `enable`、`color`、`rows[4]` | 矩阵页下发 / 关闭 | `MainActivity.kt:504,513`；`CarNetworkClient.kt:683-691` |
| `set_fan` | `duty`(0..100) | 外设风扇滑杆 | `MainActivity.kt:515`；`CarNetworkClient.kt:693-695` |
| `buzzer` | `warn`/`song` 或 `freq`+`ms` | 短鸣/长鸣/双鸣/《春日影》 | `MainActivity.kt:464-467`；`CarNetworkClient.kt:697-708` |
| `buzzer_seq` | `notes[{f,ms}]`（取 512 项） | 自定义音符一次性下发 | `MainActivity.kt:468`；`CarNetworkClient.kt:711-718` |
| `buzzer_stream_{begin,append,status,end,abort,flush}` | `sid`、`total`、`off`、`notes`(≤64/段)、`ackSeq` | MIDI 分段流式播放 / 中止 / 进度 | `MainActivity.kt:633-749`；`CarNetworkClient.kt:727-796` |
| `buzzer_song_{save,play,delete,list}` | `id`(1..6)、`name`(≤31)、`notes` | 车端歌单槽位 | `MainActivity.kt:478-481`；`CarNetworkClient.kt:819-844` |
| `set_torque_bias` | `frontPct` | 前后扭矩滑杆 | `MainActivity.kt:517`；`CarNetworkClient.kt:846-848` |
| `set_mode_light` | `binds[8]`（0..11 / -1） | 灯效页模式绑定 | `MainActivity.kt:314,855`；`CarNetworkClient.kt:851-855` |
| `headless_zero` | 无 | 外设 IMU 归零 | `MainActivity.kt:518`；`CarNetworkClient.kt:857-859` |
| `unlock_progress` | `pct`(-1..100) | 长按解锁进度/中止 | `MainActivity.kt:455,1206-1233`；`CarNetworkClient.kt:865-872` |
| `gyro_cal` | 无 | 诊断页水平零偏校准 | `MainActivity.kt:529`；`CarNetworkClient.kt:874-876` |
| `set_cred` | `newPin`、`newApPass` | 诊断页配对信息修改（两步确认） | `MainActivity.kt:530`；`CarNetworkClient.kt:878-880` |
| `req_ota` | 无；返回 `ota_token` | 诊断页 OTA 启动 | `MainActivity.kt:968`；`CarNetworkClient.kt:882-894` |

`persist` 语义（`CarNetworkClient.kt:611-622`）：不传 = 固件按其默认（写 `car_ui`）；`false` = 仅本次会话 RAM；`true` = 显式写 NVS（仅「应用推荐」「保存默认」用，`MainActivity.kt:884,900`）。`mode=null` 表示只改颜色/亮度不改模式（B-003，`CarNetworkClient.kt:623-627`）。

### 5.3 上行遥测（车 → App，App 使用的字段）

`TelemetryState`（`CarNetworkClient.kt:29-69`），WS `tel` 解析在 `:503-535`：

| 字段 | 含义 / 用途 | 行号 |
|---|---|---|
| `connected` / `telemetryStale` / `reconnecting` / `reconnectAttempt` | 连接与新鲜度；影响告警条、解锁门禁与 ESTOP 清除 | `:30-33,694-794,327-336` |
| `fw` / `fwCode` / `minVer` / `otaKeyReady` | 固件版本、版本码、最小允许码、OTA 密钥态 | `:34-37,341-379,503-535` |
| `vbat` / `curr` / `currSat` / `pwr` | 电压/电流/饱和电流/功率；电量条与低电判定 | `:38-41,65-68` |
| `wheelRpm[4]` | 四轮转速；平板 RPM 条、倒车/前进判定 | `:49,1828-1830,1179` |
| `safetyState` | LOCKED / ARMED / SOFT_BRAKE / FAULT_LATCHED；状态预览与解锁门禁 | `:50,1160-1177` |
| `yawRateDps` / `yawEstDeg` / `slipEstDeg` / `tiltDeg` | yawRate、估计 yaw/侧滑/倾角；漂移箭头与 SLIP 预览 | `:52-55,1180` |
| `fanDutyPct` / `torqueBias` / `macroId` / `matrixEnabled` | 风扇、扭矩、动作、矩阵态 | `:42-47` |
| `lightProgress` | 解锁进度（lp） | `:48` |
| `faultMask` / `imuOk` / `inaOk` / `tempOk` | 故障位与传感器状态；诊断页 | `:56-60,1677-1693` |
| `latUs` / `lastAuthError` / `authLockSec` | 链路延迟、鉴权错误/锁定 | `:56,61-62` |
| `lastOtaError` / `lastCmdError` / `lastAckCmd` | OTA/命令错误与最后应答 | `:63-64`；`MainActivity.kt:977,1693` |
| `batteryPercent` | 派生：`(vbat-9.90)/(12.60-9.90)` → 0..100 | `:65-68`；`CarProtocolConfig.kt:39-42` |

### 5.4 版本门槛与兼容

- 固件当前 `2.3.2-rc45 / code 268`（`esp32s3_car_fw/include/car_config.h:10,13`）；App fallback 必须一致（`app/build.gradle.kts:18-19`；`scripts/test_app_fw_contract.py:225-241`）。
- 车端注释声明：App 在 `FW_VERSION_CODE >= 230` 才发 session-theme（`car_config.h:8`）。**注意：当前 Kotlin 源码中没有 `230` 字面比较**，实际做法是 `sendLight` 按需带 `persist` 字段（老固件忽略未知字段，`CarNetworkClient.kt:611-622`）——此项存疑，见文末。
- OTA 防回滚：`uploadSignedOtaResult` 校验 `fwVersionCode < tel.minVer` → `ROLLBACK_BLOCKED(...)`（`CarNetworkClient.kt:896-906`）；签名头 `X-FW-*`（`:935-945`）。
- 版本展示：抽屉诊断页显示 `App v… · 车端 FW … (code …, minVer …)`（`ui/CockpitDrawer.kt:1772`）。

### 5.5 固件权威状态→灯效映射（L0–L7，简述）

固件层序以 `docs\灯效开发规格-外部生成器版.md:97-125` 为准（源码 `lighting_engine.cpp:1702-1850`）：

| 序 | 层 | 触发 | 能否被新灯效改 |
|---|---|---|---|
| 0 | L8 解锁进度（提前返回） | `unlockPct>=0` 且 LOCKED/FAULT | 禁止 |
| 0 | L7 故障锁存（抢占 + 提前返回） | `FAULT_LATCHED` → 全红 2Hz | 禁止 |
| 0 | L5b 锁车呼吸（抢占 + 提前返回） | `LOCKED` | 禁止 |
| 1 | **L0 基灯**（switch `case 0..11`） | 非 LOCKED/FAULT | **唯一允许新增** |
| 2 | L0.5 尾部矩阵 | `matrix.enabled` | 禁止 |
| 3 | L2 倒车去抖 | `ARMED` 且四轮均值 rpm < −20（100ms） | 禁止 |
| 4 | L1 漂移箭头 | `PROFILE_DRIFT + FORZA + (\|yaw\|>25 或 \|slip\|>8)` | 禁止 |
| 5 | L2 倒车灯 | 去抖完成 | 禁止 |
| 6 | L4b 真刹车/手刹 | `brakeRaw>50` / `handbrakeOn` | 禁止 |
| 7 | L4 网络软刹 | `SOFT_BRAKE` | 禁止 |
| 8 | L3 转向/双闪 | `turnSignal!=0` / hazard，位于 L4/L4b 之后 | 禁止 |
| 9 | L6 低电四角 | 低电迟滞置位 | 禁止 |

硬顶：低电 `effBright<=100`、锁车 `LOCK_AMBIENT_MAX_BRIGHT=45`、解锁 `UNLOCK_PROGRESS_BRIGHT_CAP=96`（`docs\灯效开发规格-外部生成器版.md:120-125`）；运动字段映射见同文档 `:127-139`。

### 5.6 App 预览与固件真实渲染的已知差异

| # | 差异 | 依据 |
|---|---|---|
| 1 | App 预览是**单选优先级**（只画一个状态），固件是**多层叠加**（L0 基灯 + 多个安全层同时存在） | `ui/CockpitDrawer.kt:1156-1184` vs `docs\灯效开发规格-外部生成器版.md:97-118` |
| 2 | 故障：App 预览全车红**静态亮相**，固件是 **2Hz 爆闪** | `ui/CockpitDrawer.kt:1142,1212` |
| 3 | 锁车：App 预览 `alpha .5` 静态，固件是冷蓝**渐变呼吸**（0.25Hz）且亮度硬顶 45 | `ui/CockpitDrawer.kt:1143,1213`；`docs\ESP-car-APP-灯效规范可用度笔记.md:73` |
| 4 | 刹车/手刹/转向：App 用**本地触控输入**预览，固件按 `brakeRaw>50` / `FLAG_HANDBRAKE` / `turnSignal` 真实遥测判定；固件 L3 在 L4/L4b 之后绘制（真刹车让位） | `ui/CockpitDrawer.kt:1145-1148,1175-1178` vs `docs\灯效开发规格-外部生成器版.md:113-118,136-137` |
| 5 | 倒车：App 按四轮均值粗判，固件有 100ms 去抖 + L2 独立层 | `ui/CockpitDrawer.kt:1149` vs `docs\灯效开发规格-外部生成器版.md:110,138` |
| 6 | 低电：App 10.2/10.6 迟滞预览四角，固件先压 `effBright<=100` 再叠加 L6 | `ui/CockpitDrawer.kt:960-969,1214-1222` vs `docs\灯效开发规格-外部生成器版.md:124` |

> 历史审计 `docs\ESP-car-APP-灯效规范可用度笔记.md` 基于 v2.2.5，其中 mode 0..7 的结论已过期；只使用其通用差异结论，当前模式数 12（`car_config.h:62`）。

---

## 6. 调试方法与已知坑

| 项 | 做法 / 坑 | 依据 |
|---|---|---|
| 强制连车热点 | `adb shell cmd wifi connect-network "<车机热点SSID>" wpa2 "<密码占位符>"`（**禁止把真实密码写进文档或仓库**，`开发规范.md:184`） | 联调环境约定；`开发规范.md:184` |
| UI 层级抓取 | `uiautomator dump` 在 Compose 上不可靠，**优先截图肉眼核对**（`adb shell screencap` + `adb pull`） | 联调环境约定 |
| 截图重定向 | 不要用 PowerShell `>` 重定向 `adb shell screencap`（二进制被破坏）；必须 `adb shell screencap -p /sdcard/x.png` 后 `adb pull` | 联调环境约定 |
| 卸载清数据 | 本地 debug 与 CI 签名不同，装机必须先 `adb uninstall com.esp32s3.car`；卸载会清 SharedPreferences（`car_mode_light`） | 联调环境约定；`MainActivity.kt:45,829-830` |
| 中文乱码 | PowerShell 脚本必须 **UTF-8 BOM** 落盘，否则中文被按本地代码页解码；同类事故见 E-07（不要用 `Get-Content/Set-Content` 重写中文源码） | `开发规范.md:160` |
| 平板解锁 | 平板上滑解锁后才能进设置/安装；OPPO 安装器弹确认页需 tap「安装」 | 联调环境约定 |
| 坐标换算 | 物理 2400×3392 竖屏 / 截图 3392×2400 横屏（`sensorLandscape`），点按坐标按截图换算 | `app/src/main/AndroidManifest.xml:23`；联调环境约定 |
| 编译门禁 | 改完 App 先跑本地 `build_app_local.ps1 -Task both` 见 `=== ALL GREEN ===` 再推；不许「先推 CI 看」 | `scripts/build_app_local.ps1:58-71`；`开发规范.md:67-76` |
| 日志 | 本地 `build-logs/*.log`；CI 失败看 annotation 与上传的 `unit-test.log` | `开发规范.md:72,145` |
| 版本改动 | 改 fallback 必须同步 `car_config.h`；契约测试卡文本一致性 | `开发规范.md:76,79`；`scripts/test_app_fw_contract.py:225-241` |

---

## 7. 变更记录（活文档表）

| 日期 | App 版本 | 改动 | 提交 | 更新人 |
|---|---|---|---|---|
| 2026-12-15 | 2.3.2-rc45（code 268） | 首版：D6 抽屉收尾 + 本地 App 编译门禁；按 086dac2 固化界面/状态/接口/调试约定 | 086dac2 | app-spec-doc |
| 2026-12-15 | 3.0.0（code 300） | 发布 v3.0.0：新东京机甲双端 UI 重构 + 60–120fps 零重组特效 + 纯陀螺仪姿态追踪 + VIBRATE 震动 + 固件/App 同步升至 3.0.0(300) | working-tree | agy-lead |

> 每次更新：先在「最近更新」（文首）加一行，再在本表追加一行；两处版本号写 rcXX，提交号写短 hash。
