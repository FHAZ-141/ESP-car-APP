# UI T-003 第 2 批 · 抽屉重排方案（阶段 A）

> 日期：2026-12-12
> 基线：`ci/prerelease-channel @ 6fb3d50`（rc8 收尾）
> 依据：grok 分支 `docs/graphite-champagne-cockpit @ d598273` 的 step1-AB / step2-CD / step3-EF / step4-*
> 本阶段只改 App UI 代码，**不动固件、不改 36 字节 UDP、不改协议**。

## 0. 范围

本阶段（A）做四件事，做完截真机图再进 B：

1. token 补齐 + 石墨香槟定稿值（`CockpitTheme.kt`）
2. `MaterialTheme` 跟随调色板（`MainActivity.kt`），消除霓虹青滑条
3. 抽屉外壳重写：三顶 tab → **左侧 120dp 段轴 + 右侧单卡片**（`CockpitDrawer.kt`）
4. 硬编码颜色收编 + `QuickChip` 描边化 + 图标补位

不做：动效（B）、灯光 9 槽色板与映射（C）、车模（D）、确认态/进度/解锁环（E）。但 A 要为它们留好结构位（`DrawerSection`、`LightingStateColors`）。

## 1. token 定稿（`CockpitTheme.kt`）

**基底颜色不动**：现有 13 个字段的取值与设计稿 demo 的 CSS 变量完全一致（`--accent:#C6B89A`、`--panelBorder:#FFFFFF1F`、`--panelBorderStrong:#C6B89A8C`、bg `#0B0B0D`/`#141416`、panel `#1C1E22`），说明第 1 批已经落地。step1-AB 里那组 `#1A1C1F`/`#C4A574`/`#F2EEE6` 是更早的提案值，**以 demo 为准，不复刻**。

`CockpitPalette` 新增 8 个字段（全部取自 demo CSS）：

| 字段 | 值 | CSS 变量 | 用途 |
|---|---|---|---|
| `accentSoft` | `0x24C6B89A` | `--accentSoft` | 段轴选中底、强调底 |
| `disabled` | `0xFF5C5852` | `--disabled` | 禁用文字/描边 |
| `shadow` | `0x66000000` | `box-shadow #00000066` | 抽屉投影 |
| `panelBgElevated` | `0xFF202227` | 抽屉外壳底 | 抽屉外壳 |
| `onAccent` | `0xFF14120E` | `.hb.on` 字色 | 强调底上文字 |
| `chipIdleBg` | `0x14FFFFFF` | `--chipIdle` | chip 未选中底 |
| `previewWell` | `0xFF101114` | `--previewWell` | 预览底板 |
| `previewCellOff` | `0xFF2A2C30` | `--previewCellOff` | 点阵灭点 |

新增 `object CockpitTokens { hairline=1.dp, strokeEmphasis=1.5.dp, spaceXs/Sm/Md=4/8/12.dp, typeCaption/Body/Hud/Critical=10/12/14/15.sp }`

新增 `object LightingStateColors { brake #FF1E2D, handbrake #D4893A, turn #FF8A00, reverse #D2F0FF, slip #FF6E24, fault #FF2A4B, locked #6E8BA8, lowBattery #FF4D5E }`（**不随主题变**，安全语义色）

新增 `val LightSwatches: List<Color>` = demo 的 10 色（`#00D4FF #0066FF #22C8FF #00DC78 #FF4600 #FF0008 #EC00B2 #9A5CFF #FFD600 #FFFFFF`），供阶段 C 的「10 色点排两排」直接复用。

## 2. MaterialTheme 跟随（`MainActivity.kt:337-351`）

```kotlin
val pal = CockpitTheme.palette   // 实际取当前选中主题
MaterialTheme(
  colorScheme = darkColorScheme(
    primary = pal.accent, onPrimary = pal.onAccent,
    secondary = pal.warn, tertiary = pal.ok,
    background = pal.bgBottom, onBackground = pal.textPrimary,
    surface = pal.panelBg, onSurface = pal.textPrimary,
    surfaceVariant = pal.panelBgElevated, onSurfaceVariant = pal.textMuted,
    outline = pal.panelBorder, outlineVariant = pal.panelBorder,
    error = pal.danger, onError = pal.bgBottom,
  )
)
```

效果：`ThrottledSlider`、输入框、Switch、ProgressIndicator 全部去霓虹青。若主题切换在 `CockpitScreen.kt:160` 内部，则把 `MaterialTheme` 包到 `CockpitRootScreen` 外层或在 `CockpitScreen` 内部再包一层——**验算后再定**，不能出现两套 Theme 打架。

## 3. 抽屉外壳（`CockpitDrawer.kt` 重写 `RightControlDrawer`）

### 3.1 结构

```
Column(drawerWidth, panelBgElevated 底, strokeEmphasis panelBorder, R8, shadow)
 ├─ Row(标题「控制台」textMuted 11sp, Spacer, 关闭 × 48×48dp)
 └─ Row(Modifier.weight(1f))
      ├─ DrawerSegmentRail(120.dp)   ← 4 段竖排
      └─ Column(weight 1f, padding 8dp) { DrawerSection { 段内容 } }
```

- 抽屉总宽不变（手机 336 / 折叠 356 / 平板 384，`CockpitScreen.kt:231-234`）；外壳水平 padding 12 → **10dp**（多出 4dp 给卡片）。
- 外壳圆角 8dp、`panelBgElevated` 底、`panelBorder` 1.5dp 描边。

### 3.2 段轴（`DrawerSegmentRail`，新增 private）

| id | 标签 | 右侧内容 |
|---|---|---|
| `light` | 灯怎么亮更好看 | `LightingDrawerTab` 的灯效部分 |
| `matrix` | 尾灯想说什么 | `LightingDrawerTab` 的灯语部分 |
| `tune` | 这台车怎么调 | `PeripheralsDrawerTab` |
| `check` | 给它检查一下 | `MaintenanceDrawerTab` |

- 每项 `heightIn(min=48.dp)`、`fillMaxWidth`、`padding(horizontal=8, vertical=10)`，标签 `11.sp`，**横排不截断**（`maxLines=3`，`softWrap=true`）。
- 选中：`accent` 字 + 左侧 2dp×20dp 香槟短竖线 + `accentSoft` 底；未选中：`textMuted` 字、透明底。
- 段轴右缘 1dp `panelBorder` 分隔线。
- `activeTab` 语义保持：原 0/1/2 → 映射到 4 段（`light|matrix` 共用 0，`tune`=1，`check`=2），保持 `CockpitRootScreen` 参数不变。

### 3.3 卡片（`DrawerSection`，新增 private）

`panelBg` 底 + `hairline panelBorder` 描边 + R8 + `padding(10dp)`；标题 `12.sp` SemiBold `textPrimary`，说明 `10.sp` `textMuted`；段间距 8dp。内容区 `verticalScroll` + `LaunchedEffect(segment) { scrollTo(0) }` 保留。

### 3.4 空间核算（手机）

336 − 10×2 = 316；−120 段轴 −8 缝 = 188；−10×2 卡片内距 = **168dp** 可用。
→ 所有原 10–11sp 长文案按 168dp 重排；B-007 的「保存 / 恢复 / 确认」类按钮改成上下两行或缩短措辞，**不允许截断**。

## 4. DrawerChip（按 step4-decisions 定稿）

- 未选中：`chipIdleBg` 底、`textMuted` 字、`hairline panelBorder` 描边。
- 选中：`accent.copy(alpha=0.12f)` 底、`accent` 字、1dp `accent` 描边（**不**用实心 accent）。
- 禁用：`disabled` 18% 底、`disabled` 字、不可点。
- 危险确认态：`danger` 16% 底 + `danger` 描边 + `danger` 字（C16）。
- `heightIn(min=48.dp)`、圆角 6dp、`padding(10,6)` 不动。

## 5. QuickChip 对齐（`CockpitScreen.kt:1518-1530`）

实心 accent 底 → 与 DrawerChip 一致：`chipIdleBg`/`accent 12%` + 描边 + `textMuted`/`accent` 字。选中字不再用 `0xFF0A0D12`。

## 6. 硬编码颜色收编（本轮范围）

| 位置 | 现值 | 改成 |
|---|---|---|
| `CockpitDrawer.kt:425` 手绘底板 | `0x…` | `previewWell` |
| `:443` 灭点 | `0x…` | `previewCellOff` |
| `:471-474` 状态色 | 硬编码 | `LightingStateColors` |
| `:477` 转向叠色 | `palette.accent` | `LightingStateColors.turn` |
| `:483/506/509` 预览底/双闪/灭点 | 硬编码 | token |
| `:1158/1162` chip 底/字 | `0x14FFFFFF`/`0xFF0A0D12` | `chipIdleBg`/`onAccent` |
| `CockpitScreen.kt:1518/1526` QuickChip | 同上 | 同上 |
| `:1020` 空电格 | `0x33FFFFFF` | `chipIdleBg` |
| `:1226/1240/1245/1256/1271/1280` 车模 | 见 step6 | **留给阶段 D**，本轮不动 |

## 7. 图标补位

- 段轴每项加 16dp line 图标：`light`=灯（圆点+光线）、`matrix`=点阵格、`tune`=推子、`check`=对勾盾。用 `material-icons-extended`? **不新增依赖**——用 `Canvas` 手绘 4 个 16dp 极简图形（路径简单，10 行内）。
- 顶栏关闭 × 保持文字。

## 8. 验收清单

1. 抽屉打开：左侧 4 段竖排、标签完整、当前段香槟短竖线。
2. 点每段右侧内容正确切换、滚动回顶、无横向溢出。
3. 关闭键 48dp 命中、不挡 ESTOP（ESTOP 在最上层）。
4. 滑条/开关/进度条无霓虹青。
5. 抽屉内最长的三个按钮文案不截断（`保存为默认灯效` / `开始刷写本地固件` / `立即重连`）。
6. 真机截图 4 张（每段一张），像素比对配色。
7. `./gradlew assembleDebug` 通过；无新增依赖；`CockpitRootScreen` 参数未删改。

## 9. 风险

- **168dp 内容宽**是最大风险：chip 内文字可能折成 3 行把卡片撑高。缓解：段内主按钮用 `fillMaxWidth` + `heightIn(min=48)` 自然换行；过长的说明文字改成 `textMuted` 小字分段。
- 段轴 4 项 × 48dp = 192dp + 关闭行 48dp ≈ 240dp，低于屏幕高 486dp，安全。
- `activeTab` 与 4 段映射需双向：外部 `activeTab` 变化 → 段轴选中；段轴点击 → 调 `onTabSelect(0|1|2)` + 本地段状态（`light/matrix` 内部）。
- MaterialTheme 位置若与 `CockpitScreen` 内主题选择冲突，会出现「切主题后滑条颜色不变」，验收项 4 要覆盖切主题。

## 10. 审核后的实测修订（2026-12-12）

两路子智能体（实现可行性 / 回归风险）各自返回了 file:line 级结论，本节记录**推翻了原方案假设**的部分与对应改法。

### 10.1 「只改外壳、内容不动」不成立 —— chip 行必须换 `FlowRow`

按 336 − 10×2 − 120 − 8 − 10×2 = **168dp** 内容宽逐行核算，12 组 chip `Row` 超宽（最重 `检查更新(App+固件)/镜像加速/源地址` ≈259dp 超 91dp；最阴 `青/黄/红/绿/白` 5 个单字 chip ≈171dp 只超 3dp）。`Row` 对超宽子项不是换行而是**按剩余宽度压缩**，会压到 0–30dp、文字竖排/裁切、行高被撑到 60–70dp。

改法（已实施）：所有「纯 chip」行统一改 `FlowRow(horizontalArrangement = spacedBy(n.dp), verticalArrangement = spacedBy(n.dp))`，文件级 `@file:OptIn(ExperimentalLayoutApi::class)`（foundation 1.7.8，BOM 2025.02.00 已带，无需新依赖）。共改 14 处：L0–L7 状态、基础灯效、自定义 5 色、图案 4 项、应用推荐/保存默认、矩阵预设、蜂鸣音、曲谱槽位、OTA 三个入口、镜像/源地址、检查更新等。

### 10.2 三色板拆两排（198dp → 113dp）

原「标签 24dp + 10 色点」≈198dp。改为「标签 + `LightSwatches.chunked(5)` 两排」，单排 `24+3+(18+4×14+4×3)=113dp`。**顺手把内联的 10 色字面量换成 `LightSwatches`**，消除「token 与抽屉各一份真源」。

### 10.3 4×18 手绘板：等比缩放不可用，改定尺寸 + 横向滚动

168dp 下等比缩放每格 ≈6.8dp（≈1.8mm，48dp 触摸基线的 1/7），而这是全站唯一逐格点选控件。改为 `Modifier.size(14.dp)` + 整板 `horizontalScroll`：一次可见约 10 格，手感回到改动前的 15dp，交互语义不变，且与既有三处 `horizontalScroll` 同轴不冲突。

### 10.4 卡片必须「壳体 / 滚动层」分离

`Row` 的 `weight(1f)` 只分宽度，卡片高度仍由内容决定 → 内容短的段会出现**描边中途断掉**；而 `.background().verticalScroll()` 顺序会把底色当成滚动内容。最终结构：

```
Row(weight(1f)) {
  DrawerSegmentRail(120.dp)                     // 不滚动
  Box(weight(1f).fillMaxHeight().clip().background(panelBg).border(hairline))  // 壳体
    Column(fillMaxSize().verticalScroll(state).padding(10.dp))                 // 唯一滚动层
}
```

段轴与卡片是兄弟节点，滚动只挂在卡片内层，杜绝同轴嵌套（会抛 `infinity maximum height`）。

### 10.5 state 归属：本轮不提升，写下风险边界

抽屉里 `credConfirm` / `cachedOtaConfirm` / `localOtaConfirm` / `newPin` / `newApPass` / `customSeqText` / `songSlotText` / `showSourceEditor` 都还是 tab 内 `remember`，切段（或关抽屉重开）会丢。**这是改动前就有的行为**，本轮未恶化（`light↔matrix` 拆分只切 `if` 分支，不重建 `LightingDrawerTab`）。三条硬约束：

1. 三个二次确认的 `LaunchedEffect` key 只能是对应布尔态，定时器与确认态必须在**同一永久组合作用域**，否则 120Hz 遥测重组会不断重启协程、3s/5s 永不超时。
2. 确认态若提升，`LaunchedEffect` 必须一起搬，否则协程随 tab 销毁 → 确认态残留 → 再点一次直接刷写（危险操作变一击触发）。
3. `ThrottledSlider` 的 `local`/`dragging` **不能**提升（多滑条会互相串值）。

留下阶段 E 一起做（含 `imePadding()`，当前全模块 `grep imePadding` 零命中，键盘弹出会盖住 PIN/AP/URL 输入框）。

### 10.6 `activeTab` 只允许发 0/1/2

`light`/`matrix` 都映射外部 `activeTab=0`，段轴点击**绝不发 3**（否则 `when(activeTab)` 无分支→空卡片）。`CockpitScreen.kt` 两处「打开故障」直接写 `drawerTab=2`，对应段 `check`，靠 `LaunchedEffect(activeTab)` 同步段状态后再 `scrollTo(0)`。

### 10.7 `MaterialTheme` 必须 `remember`

`darkColorScheme(...)` 若内联，`MainActivity` 每帧遥测重组都会新建 `ColorScheme` → `CompositionLocal` 引用变 → 整棵 M3 子树每帧失效。已改为 `remember(uiModeState.value.isMecanum) { darkColorScheme(...) }`。

### 10.8 图标：先用字形，不手绘 Canvas

`● ▦ ≡ ✓` 与仓库既有字形语言（`▲▾ × ⚠ •`）一致、零依赖，且**跟随 `fontScale`**（平板 1.25× 时 Canvas 图标不会放大，比例会失衡）。真机截图时专门确认 `▦`(U+25A6)/`✓`(U+2713) 未缺字，缺哪个再单独改 Canvas。


## 附：D3.3 实施与审核记录（2026-12-12）

- 提交 86374b7（分支 ui/t003-a-drawer），compile-check 绿；tag 2.3.2-rc10 出包。
- 内容：抽屉灯效页 11 状态 chip（故障/锁定/低电/双闪·转向/软刹/刹车/手刹/倒车/打滑/前进/待机），
  按优先级自动判定，点 chip 手动查看，3 秒无操作或点「当前」回自动；TriZoneLedPreview 改为按状态渲染；
  	urnMode/touchBrake/touchHandbrake/estopActive 由根屏接入。
- 两个子代理审核（协议/回归 + Compose/布局）后修复 4 项：
  1. 手动查看「双闪·转向」而 	urnMode==0 时按双闪双侧画（原先整屏全灭）；
  2. 状态 chip 最小触控宽 48dp（原先约 42dp）；
  3. 低电阈值对齐 CarProtocolConfig.VBAT_WARN_TRIGGER 10.20（10.60 是恢复点）；
  4. mode 4 三色顺序与固件 palette 统一为 [底,主,辅]。
- 未做/待定：
  - 审核提出的「低电与转向是叠加层，不是互斥优先级」与 grok 规格表冲突，暂按规格表实现，待实车观感确认；
  - 手动态最多 3 秒会掩盖新出现的故障/急停（审核建议安全态优先于手动），已记录待用户判断；
  - 根屏 simLayer/onSimLayerSelect 已成死链（仅传给 @Suppress(unused) 形参），未清理。
