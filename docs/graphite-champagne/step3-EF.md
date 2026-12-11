# 石墨香槟 · 第 3 步 E+F

只读交付。未改用户电脑代码，未 commit / push / tag。

## 基线

- 仓库：`E:\esp32s3_car_fw_v1.6`，分支 `ci/prerelease-channel`
- HEAD：`7343d6e` = v2.3.2-rc7（「每灯效可调三色」）
- 工作区未提交改动已把版本号改成 **2.3.2-rc8 / 238**，并开始落地 T-003 的一部分 token / 选中态 / 锁定色 / 灯效 4 说明 / `renderStarTrail` 用 `pal`
- 本稿依据：`/workspace/cockpit-graphite/ef-snapshot/`（2026-12-11 拷贝）
- FHAZ（`a91548ab-24a7-44dc-9761-4192f7d0cf8a`）在线只读复核：`CockpitTheme.kt` / `CockpitScreen.kt` / `CockpitDrawer.kt` / `UnlockGate.kt` / `MainActivity.kt` / `lighting_engine.cpp` 的 SHA-256 与快照一致，**工作区自快照后没有再变**。因此基线 = 快照 = 当前工作区。

衔接：A+B（`step1-AB-full.md`）、C+D（`step2-CD.md`）、方向乙已由 rc7 落地（`step2-D-two-directions.md`）。本稿不推翻已确认结论；数值以 **T-003 与当前工作区** 为准（见下方「核对差异」）。

---

## 与「已知事实」核对后的差异

| 项 | 任务里的已知事实 | 核对结果 |
|---|---|---|
| Token 色值 | 工作区已是 T-003：`#0B0B0D` / `#141416` / `#1C1E22` / accent `#C6B89A` / `lockedState #6E8BA8` | 与 `CockpitTheme.kt:36-66` 一致。**注意**：A 表初稿曾写 `#1A1C1F`、`#C4A574` 等，已被 T-003 / 工作区覆盖；后续迁移用工作区值，不用 A 表旧 hex。 |
| `MainActivity` Material 行号 | 任务写约 352–366 | 快照为 **`MainActivity.kt:343-358`**：`darkColorScheme(primary=#00E1FF, secondary=#FFD400, …)`，仍写死，未跟 palette。 |
| 主题选择行号 | 任务写可能由 `isMecanum` 决定 | **`CockpitScreen.kt:164`**：`if (activeMode.isMecanum) MecanumTactileCyan else DriftArcadeWhiteYellow`。`VISIBLE_MODES` 只有三种漂移（`CarProtocolConfig.kt:121`），`isMecanum` 全为 false，**日常永远走 `DriftArcadeWhiteYellow`**；两套颜色现已相同，分支无视觉差，但名字和 `isArcade` 仍分叉。 |
| `isArcade` | 仍分别 false / true | 是。唯一消费点：`TouchControlStick` 外形（`CockpitScreen.kt:1373`）——arcade 用 `RoundedCornerShape(10.dp)`，否则 `CircleShape`。因可见模式全是漂移，摇杆实际一直是圆角方。 |
| 界面 `animate*` / `tween` / `AnimatedVisibility` | 没有 | **确认没有**（五份 UI kt + UnlockGate）。抽屉：`if (drawerOpen)` 直接挂 `RightControlDrawer`（`CockpitScreen.kt:456-543`），无滑入。 |
| 逐帧逻辑 | 车模有 `withFrameNanos` | **`Car3DViewport` `CockpitScreen.kt:1141-1168`**：遥测平滑 / 轮相 / 风扇角，**不是** HUD 动效，E 不改它的安全含义。 |
| 解锁时长 | `UNLOCK_LONG_PRESS_MS = 1500L` | `UnlockGate.kt:7`，未改。触屏计时 `TopHudBar` `:751-798`；手柄同源 `MainActivity` 使用同一常量。 |
| 解锁「环」视觉 | T-003 要求发光只留解锁环 | **当前没有圆环/弧进度绘制**。进度只体现在：文字「长按 NN%」、按钮底 alpha、以及 `onUnlockProgress` → 车灯 `lightProgress`。E 要**新增**解锁环绘制；C4 的底边 3dp 条可作非发光辅进度。 |
| `DrawerChip` 选中 | 工作区已改描边方案 | 与 C14「选中实心 accent + onAccent 字」**已分叉**。以工作区 / 上一轮确认为准：**深底 + 1dp 香槟描边 + 香槟字**（`CockpitDrawer.kt:1210-1224`）。 |
| T-003 待办状态 | `todo.md` 仍写「未开始」 | 与工作区不符：token、`lockedState`、DrawerChip 描边、灯效 4 说明、B-006 固件一处已动。状态文案过期，不代表没开工。 |
| 密度 / 抽屉宽 | 560 dpi，1dp=3.5px；手机抽屉 336dp | `CockpitScreen.kt:231-235` 仍是 336 / 384 / 356。段轴建议宽 **120dp**（横排完整短句），与上一轮一致。 |

---

## 硬约束（全文遵守）

1. 不改 36 字节 UDP 协议。
2. 不加第三方依赖、不加网络图片、离线可构建、不加字体文件。
3. `CockpitRootScreen` 的参数不删、不改类型。
4. 不改解锁 1.5s 长按、ESTOP、租约/回中提示的尺寸和位置逻辑。
5. 触控最小 48dp，关键控件 56dp。
6. 三种形态都要覆盖；`classifyFormFactor` 阈值 1.75 / 1.35 不改。
7. 解锁必须是用户显式长按；故障或 ESTOP 之后禁止单击直接恢复行驶。
8. 发光只保留 1 处（解锁环）。
9. 抽屉打开时不得挡住顶栏锁车/解锁与 ESTOP（保持 `padding(top = 72.dp)` + `BottomEnd`）。

---

## E. 动效

### E0. 现状（当前没有 Compose 过渡动画）

| 区域 | 现状 | 位置 |
|---|---|---|
| 解锁进度 | 协程每 50ms 更新 `holdingUnlockProgress`，文字百分比；无弧、无 glow | `CockpitScreen.kt:624-807` |
| 安全态 / 按钮色 | 状态一变，颜色与文案立刻切换 | `TopHudBar` `:582-605`、`:638-657` |
| 抽屉开闭 | `if (drawerOpen) { RightControlDrawer(...) }`，挂载/卸载瞬时 | `CockpitScreen.kt:456-543` |
| 车模 | `withFrameNanos` 遥测插值 | `Car3DViewport` `:1141-1168`（保留，不当事务性 HUD 动效改） |
| 系统动画缩放 | 上述协程 `delay(50)` / `delay(200)` **不受**「动画时长缩放」影响 | — |

原则：**安全时序用真实时间；装饰性过渡才跟系统动画缩放。**

---

### E1. 解锁环

**目标**：在锁车/解锁同一按钮上画进度环；这是全界面**唯一**允许发光的元素。进度与 `UNLOCK_LONG_PRESS_MS = 1500L` 严格一致。

| 项 | 规定 |
|---|---|
| 触发 | 触屏：`pointerInput` 进入「非行驶、非 WAIT_TELEMETRY」长按分支（现有 `:751`）。手柄：现有 B/Y 长按同源进度。 |
| 进度来源 | **不要**用 `animateFloatAsState` / `tween` 去「演」满格。进度 = `elapsed / 1500`，与现有 `holdJob`（`:757-786`）同一套 `elapsed`；续接起点仍是 `unlockedHoldingPct * 1500`（`:755-756`）。显示可继续与 `telemetry.lightProgress` 取 `max`（现有 `shownProgress` `:645-651`）。 |
| 起止属性 | `sweepAngle`：`retainedOrLivePct * 360f`；描边 2.5dp；圆心与按钮几何中心重合，半径略大于按钮外接圆 + 3dp。未按时：若有保留进度，只画静止弧（无发光）；按住时：弧色 `warn`，并叠加 1～2 圈低透明同色描边作「发光」（纯 Canvas 多层 stroke，**不用** blur 库）。满格：弧 360°，仍保持按住才续发 100（现有 `:782-784`）。 |
| 曲线 | 进度本身是线性时间 → 视觉上等价 **`LinearEasing`**。环的发光强度可在按下/松手时用 80ms `FastOutSlowInEasing` 做 alpha 显隐（仅装饰）。 |
| 时长 | 满环 = **恰好 1500ms** 真实按住（含续接）。不得提前画满；不得松手后自动走完剩余角度。 |
| 中断/取消 | 松手：`holdJob.cancel()`（已有）；未完成则 `unlockedHoldingPct = holdingUnlockProgress`，发 `onUnlockProgress(-1)`，提示「解锁需长按 1.5s：松手已取消」。环立刻回到「保留进度、无发光」；**禁止** exit 动画把弧补到 100%。 |
| 达成 | `elapsed >= 1500` → `onUnlock()`，`unlockedHoldingPct = 0`；松手后再清层。若 `requestUnlock` 失败，现有逻辑已发 -1，环应回到 0（无保留）。 |
| 安全 | `WAIT_TELEMETRY`：不进长按、不画环、不发 FLAG_UNLOCK_REQ。`isDriving`：单击锁车，无环。`FAULT_LATCHED` / ESTOP：仍走长按分支（`UnlockGate` 只有 `LONG_PRESS` / `WAIT_TELEMETRY`），**外观可按 C4 告警态，但绝不能变成单击解锁**。故障确认不能被任何动画替代。 |
| 与 C4 关系 | C4 底边 3dp 实心进度条可保留作辅读，**不发光**。发光只在环上。 |
| 尺寸/位置 | 按钮 `heightIn(min=56dp)`、右段布局、与 ESTOP 间距逻辑不改；环画在按钮 `Box` 内或紧贴外沿，不得加大点击外扩到 ESTOP。 |

实现建议（仍属规格，非改码）：在现有解锁 `Box` 内加 `Canvas` 或抽 `UnlockProgressRing(progress, glowing, color)`；`CockpitRootScreen` 签名不动。

---

### E2. 状态切换

指顶栏安全态胶囊、锁/解锁按钮配色文案、链路胶囊等 **非安全时序** 的视觉切换。

| 元素 | 触发 | 属性 | 时长 | 曲线 | 中断 | 安全 |
|---|---|---|---|---|---|---|
| 安全态胶囊描边/字/底 | `safetyText` / `safetyColor` / `safetyBg` 变化（`:582-605`） | `Color` 用 `animateColorAsState` | **180ms** | `FastOutSlowInEasing` | 新状态到来则改 target，向新色收敛 | 只变动画色；文案可瞬时替换，避免交叉淡出读成错误态 |
| 锁/解锁按钮 `toggleColor` 与底 alpha | 等遥测 / 行驶 / 长按中 / 默认（`:638-643`） | 颜色 120ms；长按中底 16%→30% 跟 `holdingUnlockProgress` **瞬时**（跟手，不另做 spring） | 颜色 **120ms** | `FastOutSlowInEasing` | 同左 | 长按分支判定不动画化 |
| 按钮文案 | 「等遥测」「锁车」「长按 NN%」「长按解锁」 | 文本瞬时切换 | 0 | — | — | 百分比跟真实进度，不插值延迟 |
| 链路 / 电池 / 故障 pill | 连接、租约、故障数变化 | 描边与字色 150ms | **150ms** | `FastOutSlowInEasing` | 改 target | 不改变点击行为 |
| ESTOP | 按下 / 已锁存外观（若做 C5 白描边） | 按下反馈可用 80ms 压暗；**不要**用动画延迟 `onEstop` | ≤80ms | `LinearEasing` | 松手恢复 | 点击立即执行，动画只在之后 |

**不做**：整页主题 crossfade、安全态 Lottie、故障闪烁动画加速到「看起来像可点恢复」。车模故障闪烁（若有 `faultBlinkOn`）保持现状，不算「解锁环发光」。

---

### E3. 抽屉滑入

| 项 | 规定 |
|---|---|
| 触发 | `drawerOpen` true/false；入口仍是顶栏「外设抽屉」、底栏等现有 `onToggleDrawer`；返回键先关预设再关抽屉（`:192-199`）。 |
| 现状 | 无动画，条件挂载。 |
| 进入 | `slideInHorizontally(initialOffsetX = { it }) + fadeIn`；时长 **220ms**；`FastOutSlowInEasing`。 |
| 退出 | `slideOutHorizontally(targetOffsetX = { it }) + fadeOut`；时长 **180ms**；`FastOutLinearInEasing`。 |
| 实现要点 | 用 `AnimatedVisibility(visible = drawerOpen, …)` **或** 始终测量宽度并对 `translationX` / `alpha` 做 `Animatable`；必须仍 `align(BottomEnd)`、`padding(top = 72.dp)`、`width(drawerWidth)`。滑入过程中顶栏右段（抽屉按钮、锁/解锁、ESTOP）必须可点——抽屉不得画进这 72dp。 |
| 中断 | 打开动画未完又关 / 返回键：转向 exit；`drawerOpen=false` 后 exit 结束可再移除内容。不要在动画中把 `drawerOpen` 和可见性搞成两个可漂移源——以 `drawerOpen` 为唯一源。 |
| 内容 | 抽屉内部 tab/段轴切换：内容 `fadeIn` **120ms** 即可，或瞬时；**不要**水平再滑一层以免与外壳滑入打架。`LaunchedEffect(activeTab) { contentScroll.scrollTo(0) }` 保留。 |
| 安全 | 滑入/滑出改变的是翻译与透明度，不改变 ESTOP 命中区。禁止为了「全高沉浸」取消 72dp 让位。 |

---

### E4. 系统「移除动画」/ 时长缩放为 0 时的退化

| 类 | 退化 |
|---|---|
| E2 颜色 `animate*AsState`、E3 `AnimatedVisibility` | Compose 会跟系统 `AnimatorDurationScale`；缩放为 0 时变为瞬时切换。应接受，不要手写绕过。 |
| E1 解锁 1500ms 与 50ms 步进 | **必须忽略时长缩放**，继续用真实 `delay`。缩放为 0 时：环可瞬时跳到当前 `elapsed` 比例，但满格仍要真实按满 1.5s；发光 alpha 过渡可关掉。 |
| 车模 `withFrameNanos` | 跟显示器帧，不跟动画缩放；保留。 |

检测（可选，不加依赖）：读 `Settings.Global.ANIMATOR_DURATION_SCALE`；为 0 时跳过 E2/E3 的 spec，直接设终值。

---

### E5. 明确不做的动效

- 摇杆回中弹性（保持现有跟手）。
- 底栏模式 chip 弹跳。
- 抽屉里 Slider 光晕若与「唯一发光=解锁环」冲突：**取消 C15「滑块外圈 accentSoft 光晕」**，改为无发光的按下放大 1～2dp 或仅变色。
- 任何把「长按」缩短、跳过、或松手续跑满的动画。

---

## F. 逐文件迁移清单

### F0. 结论：新界面是否取代青 / 黄两套主题？

**结论：取代。做成唯一皮肤「石墨香槟」，不再并存青、黄两套可切换主题。**

理由：

1. 用户要的是新界面；没有要求运行时在青/黄之间切换。
2. 工作区已把 `MecanumTactileCyan` 与 `DriftArcadeWhiteYellow` 的颜色改成同一组 T-003 token（`CockpitTheme.kt:35-67`），双主题名已名不副实。
3. `VISIBLE_MODES` 只有漂移三项，`isMecanum == false`，青色主题分支日常不可达；Material 却仍写死青/黄（`MainActivity.kt:343-358`），继续双主题只会扩大「HUD 一套色、M3 一套色」的分裂。
4. A+B 已建议唯一皮肤；驾驶模式用底栏选中 chip + 车模左上角模式文字区分即可（`Car3DViewport` 已有 `activeMode.displayName`）。
5. `isArcade` 只影响摇杆外形；合并主题后摇杆统一为一种形状（建议 `CircleShape`，与 A 表 `isArcade=false` 一致），几何随驾驶模式的差异仍由 `activeMode.isMecanum` 在车模绘制里处理（`:1240-1256`），不靠第二套色板。

落地形态：

- 新增（或改名）`CockpitThemes.GraphiteChampagne`（单例 palette，含已有 `lockedState`）。
- 删除或 `@Deprecated` 两个旧名；所有调用改为这一份。
- `CockpitScreen.kt:164` 改为始终使用 `GraphiteChampagne`，**不再** `if (activeMode.isMecanum)` 选色。
- 保留 `CockpitPalette.isArcade` 字段一版迁移期内可硬编码 `false`；或删字段并改 `TouchControlStick`——若删字段属于 data class 改动，需同步所有构造处，仍不碰 `CockpitRootScreen` 参数列表。

---

### F1. App 文件 × composable

#### `CockpitTheme.kt` — 重写为主

| 符号 | 处置 | 原因 / 规格 |
|---|---|---|
| `CockpitPalette` | **局部改**（已加 `lockedState`；按 A 表补齐仍缺 token） | 待补：`accentSoft`、`disabled`、`shadow`、`panelBgElevated`、`onAccent`、`chipIdleBg`、`previewWell`、`previewCellOff` 等（A）。色值以 T-003 / 工作区为准。 |
| `CockpitThemes.MecanumTactileCyan` / `DriftArcadeWhiteYellow` | **重写 → 合并为 `GraphiteChampagne`** | F0。 |
| `CockpitFormFactor` / `classifyFormFactor` | **保留** | 阈值不改。 |
| `MinTouchTarget` / `MinCriticalTouchTarget` / `fontScaleFor` | **保留** | 48 / 56 / 字号系数。 |
| 新增 `object CockpitTokens` | **新增** | hairline、strokeEmphasis、space*、type*（A）。 |
| 新增 `object LightingStateColors` | **新增** | 预览态色；锁定预览用 `#6E8BA8`（C+D）。 |

#### `CockpitScreen.kt`

| 符号 | 处置 | 原因 / 规格 |
|---|---|---|
| `CockpitRootScreen` | **局部改** | 参数列表**保留原样**。内部：palette 固定石墨香槟；`drawerOpen` 改为带动画的可见性（E3）；其余状态机保留。 |
| `TopHudBar` | **局部改** | 已用 `lockedState`（`:597/:604`）。补：解锁环（E1）；安全态/按钮色短过渡（E2）；C1–C5 外观。手势与 1500ms **保留**。 |
| 新增 `UnlockProgressRing` | **新增**（private） | E1；唯一发光。 |
| `CockpitStatusBanner` | **局部改** | C6：竖色条等；不改优先级与按钮行为。 |
| `BatteryHudPill` / `HudPill` | **局部改** | token；尺寸逻辑保留。 |
| `HandbrakeHoldButton` | **局部改** | C8 配色；行为保留。 |
| `Car3DViewport` | **局部改** | 硬编码色收编 token；`withFrameNanos` **保留**；`activeMode.isMecanum` 车轮几何保留。 |
| `TouchControlStick` | **局部改** | 外圈用 `panelBorderStrong`；外形随合并主题统一；映射与尺寸保留。 |
| `GamepadHintStrip` | **局部改** | token。 |
| `BottomQuickBar` / `QuickChip` | **局部改** | QuickChip 选中与 DrawerChip 对齐为描边方案（勿再实心亮黄/整块 accent）；`VISIBLE_MODES` 遍历保留。 |
| `MacroPresetOverlay` | **局部改** | token；`isMecanum` 过滤宏保留。 |

#### `CockpitDrawer.kt`

| 符号 | 处置 | 原因 / 规格 |
|---|---|---|
| `RightControlDrawer` | **重写布局外壳** | 三顶 tab → **左侧段轴 120dp + 右侧单卡片**（T-003④ + 上一轮：标签**横排完整短句**，当前项香槟短竖线，项高 ≥48dp）。参数列表可保持兼容（仍 `activeTab` 等），避免逼改 `CockpitRootScreen`。关闭键、72dp 外让位在 Screen 侧。B-007 说明文字随重排验收。 |
| 段轴标签文案 | **新增数据** | 例：「灯怎么亮更好看」「这台车怎么调」「给它检查一下」等对话式陈述；对应原 tab0/1/2，可再拆 T-003「6 分区」为段轴多项（灯光列表/灯语/外设/调校/诊断/OTA），右侧一次只显示一段。 |
| `LightingDrawerTab` | **重写结构** | 按 D 二级面板：列表 → 详情；灯效 4 继续走自定义色/图案/速度，**不**显示三色表（工作区 `:425-430` 已说明，保留）。其余灯效三色 / `onModePalette` 保留。 |
| `TriZoneLedPreview` | **局部改** | 硬编码 → `LightingStateColors` / `previewWell`；L5 锁定预览钢蓝。 |
| `PeripheralsDrawerTab` | **局部改** | 包进段轴卡片；B-007 换行；控件行为保留。 |
| `MaintenanceDrawerTab` | **局部改** | 危险确认态改 danger 描边（C16）；OTA/改密两段确认保留。 |
| `DrawerChip` | **局部改（已做选中描边）** | 继续收编 `chipIdleBg`；危险确认态从「active=accent」改为 danger 外观；**不要**退回 C14 实心 accent。 |
| `ThrottledSlider` | **局部改** | 颜色跟主题；**去掉**滑块发光（E5）。节流 60ms 保留。 |
| `parseHexColor` | **保留** | — |

#### `UnlockGate.kt`

| 符号 | 处置 | 原因 |
|---|---|---|
| `UNLOCK_LONG_PRESS_MS` | **保留** | 1500L。 |
| `UnlockGate` / `computeUnlockGate` | **保留** | 不改门闩语义。 |

#### `MainActivity.kt`

| 符号 | 处置 | 原因 / 规格 |
|---|---|---|
| `MaterialTheme` / `darkColorScheme` `:343-358` | **重写映射** | T-003⑤：跟随 palette——`primary=accent`，`secondary=warn`，`background=bgBottom`，`surface=panelBg`，`outline` 用边框色，`error=danger` 等（A）。消除霓虹青滑条。 |
| `CockpitRootScreen(...)` 调用 | **保留参数** | 只改 Theme 包裹与颜色来源。 |
| 手柄解锁计时 | **保留** | 继续用 `UNLOCK_LONG_PRESS_MS`；进度与环同一数据源。 |
| 灯光 / `sendLightPalette` / `syncLightFromCar` | **保留** | 方向乙已接好；B-006 验证期不改协议。 |

#### `CarNetworkClient.kt`

| 符号 | 处置 | 原因 |
|---|---|---|
| `sendLightPalette` 等 | **保留** | 已有 `set_light_pal`；不改 UDP；JSON cfg 命令保持。 |
| 其它发送 API | **保留** | F 不扩协议。 |

---

### F2. 建议新增（App）

| 新增 | 放哪 | 用途 |
|---|---|---|
| `UnlockProgressRing` | `CockpitScreen.kt` private | E1 |
| `DrawerSegmentRail` | `CockpitDrawer.kt` private | 左侧段轴 |
| `DrawerSection` | `CockpitDrawer.kt` private | 右侧单卡片容器（C13） |
| `CockpitTokens` / `LightingStateColors` | `CockpitTheme.kt` | A |
| （可选）`LightEffectDetailPanel` | `CockpitDrawer.kt` | D 二级页，避免 `LightingDrawerTab` 继续膨胀 |

不加新 Gradle 依赖，不加字体与网络图。

---

### F3. 固件侧（与 UI 相关；按 rc7 + 当前工作区现状）

**不改 36 字节 UDP。不建议新协议。**

#### 已完成

| 项 | 位置 / 说明 |
|---|---|
| 每灯效三色表 + 自定义标志 | `lighting_engine.cpp`：`gModePal` / `gModePalCustom` / `gActivePal` |
| 设置/重置 API | `lightingSetModePalette` `:1077-1081`（置 custom、清空 `gActivePal`）；`lightingResetModePalette(s)` |
| 渲染读自定义三色 | L0 前 `:997`；各 `render*` 经 `gActivePal` |
| `set_light_pal` / NVS `lm_col` / `get_cfg` 回读 | `net_ota.cpp`（快照含 `:572+`、`:200`、`:263`） |
| App 下发 / 回读 | `CarNetworkClient.sendLightPalette`；抽屉三色 UI |
| 灯效 4 不走三色表 | 固件 `:1003` `renderCustomEffect`；App 工作区改为说明文字 |
| B-006 一处修复（工作区未提交） | `renderStarTrail` 使用 `pal.*`，不再写死 `PAL_DRIFT`（diff / `:394` 附近注释） |

#### 仍待做（固件或联调，仍不改协议）

| 项 | 说明 |
|---|---|
| B-006 真机验收 | 已解锁、灯效 ≠4、点主色，车灯当场变；保留 `sendLightPalette` 日志。锁定/故障锁存时底灯不跑基础灯效（`:984+`）是预期。 |
| T-002 状态叠层统一 | 与 UI 预览 11 态对齐；属固件灯光语义，可并行，不挡今晚 HUD 换肤。 |
| 主机回归 | 工作区已改 `test_firmware_host.cpp`，合并前跑通。 |
| 刷写纪律 | 车端 OTA 仍须先锁车；App 主题可先装，旧固件无 `modePalettes` 时保持「仅预览/提示升级」兼容（方向乙已述）。 |

---

### F4. 今晚建议落地顺序（只排序，不动手）

1. **`CockpitTheme.kt`**：补 token；合并为 `GraphiteChampagne`；确认 `lockedState`。
2. **`MainActivity.kt`**：MaterialTheme 跟随 palette（立刻修滑条/输入框霓虹青）。
3. **`CockpitScreen.kt`**：palette 固定；TopHudBar 解锁环 + 短颜色过渡；QuickChip 描边化；硬编码色收编。
4. **`CockpitDrawer.kt`**：DrawerChip 危险确认态；硬编码 → token；段轴 + 单卡片外壳；Lighting 二级结构；B-007 换行验收。
5. **E3 抽屉滑入**：在外壳稳定后加 `AnimatedVisibility`，确认 72dp 让位与 ESTOP。
6. **固件**：仅提交/烧录已有 B-006 `renderStarTrail` 修复 + 主机测试；不做协议改动。
7. **真机**：560dpi 手机横屏；解锁环与 1.5s、续接、故障长按；抽屉不挡 ESTOP；灯效 ≠4 改色当场生效。

`UnlockGate.kt` / `CarNetworkClient.kt` 本夜可以不改。

---

### F5. 仍未决、会改变迁移的点

**没有必须今晚再拍板才能开写的阻塞项。** 下列为已倾向的默认，若你事后要改再回滚文案即可：

| 点 | 本稿默认 |
|---|---|
| 是否并存青/黄 | **不并存，取代**（F0） |
| DrawerChip 选中 | **描边方案**（覆盖 C14 实心） |
| 段轴宽度 / 标签 | **120dp**，横排完整短句，无悬停 |
| 解锁环 vs C4 底边条 | 环=唯一发光；底边条可选、不发光 |
| Slider 光晕 | **取消**，服从「只一处发光」 |
| 摇杆外形 | 合并主题后统一 `CircleShape` |
| Token hex | **T-003 / 工作区**，不以 A 表旧 hex 为准 |

---

## 验收清单（E+F）

- [ ] 长按解锁：环进度与 1500ms、与车灯 `lightProgress` 一致；松手不自动走完；续接正确。
- [ ] 故障 / ESTOP 后：只能长按恢复，单击无效；无动画绕过。
- [ ] 发光仅解锁环；Slider / chip / 抽屉无 glow。
- [ ] 抽屉开闭有滑入；全程 ESTOP 可点；top 72dp 保留。
- [ ] 系统关闭动画时：抽屉与颜色瞬时切换；解锁仍要按满 1.5s。
- [ ] 唯一 `GraphiteChampagne`；Material 滑条不再霓虹青。
- [ ] 三种形态：抽屉宽与摇杆尺寸仍按现表；阈值不改。
- [ ] 灯效 4 无三色假面板；其它灯效改色行为符合 B-006 验收。
