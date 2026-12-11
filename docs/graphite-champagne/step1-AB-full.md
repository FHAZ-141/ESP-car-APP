# 石墨香槟 · 第 1 步 A+B 完整版

基线：`ci/prerelease-channel` @ `9279c66`。只读，未改代码。

核对结论（与你这次复核一致）：
- `CockpitPalette` 有 13 个字段，含 `panelBorderStrong`（`CockpitTheme.kt:20`）。
- 主题选择在 `CockpitScreen.kt:160`。
- `MainActivity.kt:337` 有 `MaterialTheme(colorScheme = darkColorScheme(...))`，`primary` 写死 `#00E1FF`，`secondary` 写死 `#FFD400`。
- 抽屉 13 处 `Color(0x…)` 确实存在，颜色和用途与你列的一致。行号按 `9279c66` 是 425、443、471–474、477、483、506、507、509、1158、1162。你列的 284、302、330–333、336、342、365、366、368、763、769 在这个提交里对不上同一行，下面按实际行号写。

## A. 设计 token 表

| 字段名 | 现值（麦轮 `MecanumTactileCyan`） | 现值（漂移 `DriftArcadeWhiteYellow`） | 新值（石墨香槟） | 用途 |
|---|---|---|---|---|
| `bgTop` | `#222730` | `#0C0D10` | `#1A1C1F` | 根背景渐变上沿 |
| `bgBottom` | `#0F1218` | `#14161C` | `#0D0E11` | 根背景渐变下沿 |
| `panelBg` | `#1D222B` | `#15171C` | `#16181C` | 面板、胶囊、底栏、抽屉底 |
| `panelBorder` | `0x5700E1FF` | `0x66FFFFFF` | `#33C4A574` | 普通容器细描边 |
| `panelBorderStrong` | `0xCC00E1FF` | `0xFFFFFFFF` | `#99C4A574` | 摇杆环、视口外框、选中态强调描边 |
| `accent` | `#00E1FF` | `#FFD600` | `#C4A574` | 选中 chip、摇杆钮、强调文字 |
| `textPrimary` | `#EEF9FF` | `#FFFFFF` | `#F2EEE6` | 主文字 |
| `textMuted` | `#8FA9BC` | `#CBD5E1` | `#9A9388` | 次要文字、详情行 |
| `ok` | `#2EE59D` | `#2EE59D` | `#3DCF8E` | 已解锁行驶、电量正常、已连 |
| `warn` | `#FFC247` | `#FFD600`（和 accent 同色） | `#E0A040` | 告警，要和香槟金分得开 |
| `danger` | `#FF3355` | `#FF2A4B` | `#E23B4A` | ESTOP 实心底、故障 |
| `cornerRadius` | `12.dp` | `4.dp` | `8.dp` | 统一圆角 |
| `isArcade` | `false` | `true` | `false` | 摇杆外形：false 为圆，true 为圆角方 |

同文件里不属于 palette 的常量保持不动：`MinTouchTarget = 48.dp`，`MinCriticalTouchTarget = 56.dp`。字号系数是 `fontScaleFor(form)`：手机 1.0、平板 1.25、折叠 1.1，再和系统字号相乘后封顶 1.6。

### 新增字段

颜色类加进 `CockpitPalette`，两套现有主题各给一个值。尺寸类放同文件的 `object CockpitTokens`，不跟主题换色。

| 新增 | 建议值 | 加在哪 | 说明 |
|---|---|---|---|
| 新增：`accentSoft` | `#24C4A574`，约 14% | `CockpitPalette` | 强调色淡底，选中胶囊和按下态 |
| 新增：`disabled` | `#5C5852` | `CockpitPalette` | 禁用文字和描边 |
| 新增：`shadow` | `#66000000` | `CockpitPalette` | 卡片投影 |
| 新增：`panelBgElevated` | `#1E2126` | `CockpitPalette` | 现在只有一层 `panelBg`，胶囊、抽屉、底栏权重相同 |
| 新增：`onAccent` | `#14120E` | `CockpitPalette` | 选中 chip 上的深色字 |
| 新增：`chipIdleBg` | `#14FFFFFF` | `CockpitPalette` | 未选中 chip 底 |
| 新增：`previewWell` | `#101114` | `CockpitPalette` | 点阵和三区预览的底板 |
| 新增：`previewCellOff` | `#2A2C30` | `CockpitPalette` | 预览里未点亮的格子 |
| 新增：`hairline` | `1.dp` | `CockpitTokens` | 普通描边宽度 |
| 新增：`strokeEmphasis` | `1.5.dp` | `CockpitTokens` | 强调描边宽度 |
| 新增：`spaceXs / spaceSm / spaceMd` | `4 / 8 / 12.dp` | `CockpitTokens` | 根布局现在写死 `padding(12, 8)` 和 `spacedBy(8)` |
| 新增：`typeCaption / typeBody / typeHud / typeCritical` | `10 / 12 / 14 / 15.sp` | `CockpitTokens` | 字号现在是 9 到 15sp 的字面量 |
| 新增：`LightingStateColors` | 见状态语义色表 | 同文件独立 object | 灯态预览色 |

`panelBorderStrong` 已经存在，按现有字段改值，不要再新增一个同名的。

### MaterialTheme

`MainActivity.kt:337-351` 写死了深色 scheme，不跟随 `palette`：`primary = #00E1FF`，`secondary = #FFD400`，`background = #0A0D12`，`surface = #11161F`，`outline = #36506B`，`error = #FF4D4D`。注释写明这是为了修抽屉里 `OutlinedTextField`、`Slider`、`LinearProgressIndicator` 走 M3 默认亮色、滑条变成默认紫 `#6750A4` 的问题。

底栏能选的 `VISIBLE_MODES` 只有普通、漂移正常、Forza，三者 `isMecanum` 都是 false，所以 HUD 实际一直是漂移黄，滑条和输入框却是青色。

新界面让它跟随同一套 palette：`primary = accent`，`onPrimary = onAccent`，`secondary = warn`，`background = bgBottom`，`surface = panelBg`，`surfaceVariant = panelBgElevated`，`onSurface = textPrimary`，`onSurfaceVariant = textMuted`，`outline = panelBorder`，`error = danger`。

### 把这 13 处硬编码收编成 token

`CockpitDrawer.kt` @ `9279c66`：

| 行号 | 现值 | 现在的用途 | 收编到 |
|---|---|---|---|
| 425 | `#090C12` | 4×18 手绘点阵底板 | 新增：`previewWell` `#101114` |
| 443 | `#1D2430` | 手绘点阵未点亮格 | 新增：`previewCellOff` `#2A2C30` |
| 471 | `#FF1E2D` | L4 软刹红 | `LightingStateColors.softBrake` `#FF1E2D` |
| 472 | `#FF8A00` | L3 转向琥珀 | `LightingStateColors.turn` `#FF8A00` |
| 473 | `#D2F0FF` | L2 倒车冷白 | `LightingStateColors.reverse` `#D2F0FF` |
| 474 | `#FF6E24` | L1 侧滑橙红 | `LightingStateColors.slip` `#FF6E24` |
| 477 | `#FFD600` | 点阵颜色解析失败时的默认色 | `palette.accent`。同文件 420 行已经是 `parseHexColor(matrixColorHex, palette.accent)`，这里对齐它 |
| 483 | `#0A0D14` | 三区预览底板 | 新增：`previewWell` |
| 506 | `#FF8A00` | 三区预览尾灯外侧，L3 转向 | `LightingStateColors.turn` |
| 507 | `#FF1E2D` | 三区预览尾灯，L4 软刹 | `LightingStateColors.softBrake` |
| 509 | `#1A202B` | 三区预览里点阵开启但该格未点亮 | 新增：`previewCellOff` |
| 1158 | `#14FFFFFF` | `DrawerChip` 未选中底 | 新增：`chipIdleBg` |
| 1162 | `#0A0D12` | `DrawerChip` 选中时的字色 | 新增：`onAccent` |

灯态色保留原来的语义色，不改成香槟金。预览要让人认出车上真实灯色：软刹红、转向琥珀、倒车冷白、侧滑橙红。换肤只换底板、未点亮格和 chip，不把这些灯色染成金色。

抽屉之外还有同类硬编码，换肤时一并收：
- `QuickChip`，`CockpitScreen.kt:1518` 未选中底 `0x14FFFFFF`，`:1526` 选中字 `0xFF0A0D12`。分别收到 `chipIdleBg` 和 `onAccent`。
- `BatteryHudPill`，`:1020` 空电格 `0x33FFFFFF`，收到 `disabled` 的半透明。
- 车模 `Car3DViewport`：轮 `#141820`（1226）、轮纹在非麦轮时 `0xAAFFD600`（1245）、底板 `#0C1018`（1256）、顶板边 `0x33FFFFFF`（1271）、铜柱 `#D4A13E`（1280）、风扇阴影 `0xAA000000`（1286）、风扇芯 `#1F2633`（1304）、主板 `#142030`（1312）、故障暗底 `#2A0C12`（1201、1205）。几何和动画不动，只换颜色。轮纹的黄收到 `accent`，铜柱 `#D4A13E` 本身接近香槟，可保留。

### 状态语义色

依据 `lighting_engine.cpp` 的 `lightingComputeFrame`（872–1011 行）和抽屉 `TriZoneLedPreview`。这些颜色只用于灯光和预览，不改 ESTOP、解锁长按和租约。

| 状态 | 建议色 | 预览表现 | App 能否判定 |
|---|---|---|---|
| 故障 | `#E23B4A` | 全车红 2Hz 闪，盖住其余所有层 | 能。`safetyState == FAULT_LATCHED`、`faultMask`、`estopActive` |
| 锁定 | `#6E8BA8` 冷蓝灰 | 0.25Hz 慢呼吸，亮度硬顶 45 | 能。`safetyState == LOCKED` |
| 低电 | `#FF4D5E` | 四角红闪 | 能。`vbat`，触发 10.20V，恢复 10.60V |
| 刹车 | `#FF1E2D` | ARMED 时后排整片大红 | 遥测里没有。`TelemetryState` 不回传 `brakeRaw`，只能用本地触控或手柄输入做预览 |
| 手刹 | `#D4893A` | 后排中下琥珀脉动 | 遥测里没有。本地有 `touchHandbrake`，没有回显 |
| 双闪 | `#FF8A00` | 左右同闪 | 能。根屏参数 `turnMode == 3` |
| 转向 | `#FF8A00` | 单侧流水 | 能。`turnMode == 1` 左，`== 2` 右 |
| 倒车 | `#D2F0FF` | 后排冷白块 | 能近似判定。`wheelRpm` 已在遥测里，固件条件是 ARMED 且四轮平均 RPM < -20 并持续 100ms |
| 打滑 | `#FF6E24` | 后排箭阵 | 能。`slipEstDeg`、`yawRateDps`。固件只在 Forza 且 \|yaw\| > 25 或 \|slip\| > 8 时触发 |
| 前进 | 基灯香槟 `#C4A574` 低透明 | 当前灯效的行驶态 | 没有专门字段，只能用正的 `wheelRpm` 近似 |
| 待机 | `#8A8378` | 近熄的弱基灯 | 没有 idle 字段，只能在 ARMED 且轮速接近 0 时近似 |

叠层顺序，从高到低：
1. 故障 L7，覆盖全部灯。
2. 锁定 L5b。锁定时仍叠转向 L3 和低电 L6。
3. 低电 L6，画在最上面的四角。
4. 转向和双闪 L3。刹车和手刹会把外侧 4 列让给它。
5. 网络软刹 L4，也就是 `SOFT_BRAKE`，不是脚刹。
6. 真刹车，然后是手刹，固件里叫 L4b。两者同时出现时只画刹车。
7. 倒车 L2。
8. 打滑 L1。
9. 尾灯点阵 L0.5。
10. 前进和待机所在的基灯 L0。

另外，LOCKED 时长按解锁的进度层会盖住锁车呼吸；故障时长按解锁的进度只画在底灯上，红闪保留。

## B. 三种形态分区

`classifyFormFactor` 按宽高比划分：≥ 1.75 是超宽手机，1.35 到 1.75 是宽平板，< 1.35 是方形折叠。实机约 1070×486dp，宽高比约 2.20，属于超宽手机。

摇杆尺寸：手机 136dp，平板 154dp，折叠 142dp。抽屉宽度：手机 336dp，平板 384dp，折叠 356dp。手机上 336/1070 约 31%，不是约 42%。

抽屉由顶栏「外设抽屉」切换，右下对齐，顶部留 72dp，所以不会盖住 ESTOP（`CockpitScreen.kt:457-465`）。

下面各区高度是按代码尺寸估的，不是从截图量的。安全控件的位置和尺寸全部保持现状。

**超宽手机，约 1070×486dp**

```text
┌─────────────────────────────────────────────────────────────┐
│ 顶栏 TopHudBar  ≥56，不可折叠                                 │
│ [安全态] [电池] [已连·有租约 ▾] [故障×N]   [外设抽屉][锁车/长按解锁 ≥56][ESTOP ≥56×96] │
├─────────────────────────────────────────────────────────────┤
│ 状态条 CockpitStatusBanner  0 或约 20–48，可不出               │
│ 次要行：电流·功率·延迟 | 输入回中 | 手柄，按条件显示，点链路胶囊可展开 │
├──────────┬──────────────────────────────┬───────────────────┤
│ 左摇杆    │ 中区 Car3DViewport            │ 手刹（非麦轮）      │
│ 136      │ 左上 模式·G·FAN，右上 YAW…     │ 右摇杆 136         │
│          │ 四角 FL FR RL RR              │                   │
│          │ 中间 weight(1)，约 250–310     │                   │
├──────────┴──────────────────────────────┴───────────────────┤
│ 手柄提示条  仅手柄连接时，约 24                               │
├─────────────────────────────────────────────────────────────┤
│ 底栏 BottomQuickBar  约 58，chip ≥48，不可折叠                 │
│ 模式×3 | 挡位×4 | 左转 右转 双闪 喇叭 动作预设                  │
└─────────────────────────────────────────────────────────────┘
                         ┌─ 抽屉 336 宽，从 top 72 起，右滑入 ─┐
                         │ 三个 tab + 关闭键 48dp，内容自己滚   │
                         └──────────────────────────────────┘
```

**宽平板：** 顺序相同。字号系数 1.25，摇杆 154，抽屉 384。顶栏、解锁、ESTOP 的尺寸逻辑不变。

**方形折叠：**

```text
┌──────────────────────────┐
│ 顶栏 ≥56，右段安全控件不动 │
│ 状态条（可不出）           │
│ 车模全宽 weight(1)        │
│ 摇杆行 142，左右并排       │
│ 手柄提示（仅手柄连接）     │
│ 底栏                      │
│ 抽屉 356，top 72          │
└──────────────────────────┘
```

**竖屏：** `AndroidManifest.xml` 里是 `android:screenOrientation="sensorLandscape"`，正常使用不会进入竖屏。如果分屏把宽高比压到 1 以下，会落到方形折叠，但布局仍按横屏写。若以后放开竖屏：顶栏右段的外设、解锁（≥56）和 ESTOP（≥56×96）固定在右上；车模占满剩余高度；双摇杆并排，不小于 136；底栏横向滚动，chip 仍 ≥48；抽屉宽取 356 和屏宽 90% 中的较小值，并且不遮挡顶栏右段。

**主题绑定：** 主题现在由 `CockpitScreen.kt:160` 的 `activeMode.isMecanum` 决定，不是用户可选项。底栏 `VISIBLE_MODES` 只有三种漂移模式，所以界面长期是漂移黄。分区本身不依赖配色，三种形态都只换 token，不改分区。第 1 步的建议是：石墨香槟作为唯一皮肤，不再按驾驶模式选 palette，驾驶模式改由底栏选中 chip 和车模左上角的模式文字区分。是否彻底取代青、黄两套，留到第 3 步 F。

## 和最初截图描述不一致的地方

- 截图里的「有合约」，代码文案是「有租约」（`CockpitScreen.kt:605-608`）。
- 顶栏第二行不是常驻。`showSecondaryDetails` 只在展开详情、遥测不新鲜、非 ARMED、有故障或有解锁反馈时显示（909 行）。
- 手柄提示条只在手柄连接时出现（417-418 行）。
- 中区宽度不是固定约 90%。没连手柄时左右是摇杆，连上手柄后摇杆隐藏，车模几乎占满宽度。
- 手机抽屉宽约 31%，不是约 42%。
- 「已解锁行驶」用的是 `palette.ok` 绿色描边，不是青色（587 行）。
- 注释写 ESTOP 前间距 16dp，实现是 `spacedBy(10)` 加一个 6dp 的 Spacer，锁车钮到 ESTOP 之间实际约 26dp。新界面不要借改间距去动这段。
- 刹车和手刹固件已经做了 L4b，但 App 遥测没有回传，预览只能用本地输入。

`CockpitRootScreen` 的参数我数到 87 个，含默认参数。后续新组件只能消费这些现有参数，不删、不改类型。
