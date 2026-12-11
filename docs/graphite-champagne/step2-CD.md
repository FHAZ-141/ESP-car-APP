# 石墨香槟 · 第 2 步 C+D

基线：GitHub `FHAZ-141/ESP-car-APP`，分支 `ci/prerelease-channel`，提交 `9279c66`。只读，没有改代码，没有 commit / push / tag。

源码依据：box 上保存的四份完整副本。我又从 GitHub `9279c66` 重新下载了一份，逐字节比对过，`CockpitScreen.kt`、`CockpitDrawer.kt`、`MainActivity.kt`、`lighting_engine.cpp` 四份都一致。`CockpitTheme.kt`、`UnlockGate.kt`、`CarNetworkClient.kt`、`CarProtocolConfig.kt`、`net_ota.cpp`、`light_persist.h` 直接从 `9279c66` 下载。没有用旧副本 `E:\Deepseek Workspace\active\esp32s3_car_android_v2.0`。

token 名称沿用第 1 步：现有 13 个 palette 字段，新增 `accentSoft`、`disabled`、`shadow`、`panelBgElevated`、`onAccent`、`chipIdleBg`、`previewWell`、`previewCellOff`、`hairline`、`strokeEmphasis`、`spaceXs/Sm/Md`、`typeCaption/Body/Hud/Critical`，以及 `LightingStateColors`。

四态的含义在全文统一：
- **默认**：可用、未选中、未按下。
- **激活**：选中、按下、正在长按，或该项正在车上生效。
- **禁用**：控件不可点，或者依赖的数据不可用（例如遥测过期、INA 离线）。
- **告警**：故障、断连、低电、未回中这一类需要用户注意的状态。

硬约束：不加第三方依赖，不用网络图片，离线可构建，不引入字体文件，`CockpitRootScreen` 的参数不删、不改类型，三种形态都要覆盖。

---

## C. 组件规格

### C0. 总原则（安全相关，全文适用）

1. **解锁仍然是 1.5s 长按**，时长常量是 `UNLOCK_LONG_PRESS_MS = 1500L`（`UnlockGate.kt:7`）。触屏入口在右侧同一个按钮上（`CockpitScreen.kt:721-799`），手柄 B / Y 也走同一个时长（`MainActivity.kt:1118`、`:1128`、`:1153`）。
2. **锁车和解锁共用这一个按钮**，位置、尺寸和间距逻辑都不改。按钮只有 `heightIn(min = MinCriticalTouchTarget)`，宽度随文字自适应（`CockpitScreen.kt:721-726`）。
3. **松手后保留进度**，下次长按从上次的进度接着算（`CockpitScreen.kt:619-620`、`:746-748`、`:782-783`）。
4. **故障或 ESTOP 之后，单击任何地方都不能恢复行驶。** 故障状态条里的「故障明细」（`:958-966`）、顶栏「故障×N」（`:696-705`）只会打开维护页，不会解锁。锁车/解锁按钮在非行驶态一律走长按分支（`:743-791`）。状态条和按钮文案也都写明「请长按右侧『长按解锁』1.5s」（`:871`、`:873`）。新界面不得新增任何能直接解锁的单击入口。
5. **不改**解锁按钮、ESTOP、租约提示、回中提示的尺寸和位置逻辑。抽屉顶部 72dp 内距保留（`CockpitScreen.kt:457-465`），确保抽屉打开时 ESTOP 仍可见、可点。
6. 触摸下限：普通控件 ≥ 48dp（`MinTouchTarget`，`CockpitTheme.kt:85`），关键控件 ≥ 56dp（`MinCriticalTouchTarget`，`CockpitTheme.kt:91`）。
7. 这一步只换颜色、描边、底色和圆角，不改任何手势判定、计时、回调和发送逻辑。

---

### C1. 顶栏安全态胶囊

**现状**（`CockpitScreen.kt:657-670`）
- 结构：一个 `Box`，纯显示，不能点击（`:575` 注释说明去掉了 clickable，避免和解锁按钮重复）。
- 尺寸：`padding(horizontal = 12, vertical = 6)`，13sp ExtraBold，没有最小高度。
- 文案与配色（`:576-597`）：

| 条件 | 文案 | 描边/文字 | 底 |
|---|---|---|---|
| `!telFresh` | 遥测过期 | `warn` | `warn` 16% |
| `estopActive` 或 `FAULT_LATCHED` | 故障锁存 | `danger` | `danger` 22% |
| `LOCKED` | 已锁定 | `accent` | `accent` 16% |
| `ARMED` | 已解锁行驶 | `ok` | `ok` 16% |
| `SOFT_BRAKE` | 软刹 | `warn` | `warn` 18% |

**新结构**
- 形状不变，前面加一个 8dp 状态圆点，圆点颜色和描边相同。圆点只是装饰，不增加可点区域。
- 描边宽度 `strokeEmphasis`（1.5dp），圆角 `cornerRadius` 8dp。

**四态**

| 态 | 对应 | 描边/文字/圆点 | 底 |
|---|---|---|---|
| 默认 | 已锁定 | `accent`（香槟，表示待命） | `accentSoft` |
| 激活 | 已解锁行驶 | `ok` | `ok` 16% |
| 禁用 | 遥测过期 | `warn` | `warn` 16% |
| 告警 | 故障锁存 / 软刹 | 故障 `danger`，软刹 `warn` | 故障 `danger` 22%，软刹 `warn` 18% |

- token：`cornerRadius`、`strokeEmphasis`、`accent`、`accentSoft`、`ok`、`warn`、`danger`、`typeHud`（现为 13sp，可保留 13sp 不动，或归到 `typeHud` 14sp，二选一，建议保留 13sp 以免顶栏变高）。
- 不做改动：胶囊不获得点击能力，不改文案。

---

### C2. 电池胶囊、链路胶囊、故障×N

**现状**
- 中段是一个 `weight(1f)` 的横向滚动 `Row`，三者居中排列（`CockpitScreen.kt:673-706`）。
- `BatteryHudPill`（`:989-1038`）：`panelBg` 底，1.5dp 描边，`padding(9, 5)`，4 格电池图标，每格 4×9dp，文字 11sp Bold。没有最小高度，也没有点击。
  - 颜色（`:562-568`）：遥测不新鲜用 `textMuted`，`!inaOk` 用 `warn`，`vbat < 9.90V` 用 `danger`，`vbat < 10.20V` 用 `warn`，其余用 `ok`。
  - 空电格硬编码 `0x33FFFFFF`（`:1020`）。
- 链路胶囊用 `HudPill`（`:689-695`），文案为「已连 · 有租约 ▾」这类组合（`:599-609`），点击展开或收起次要详情。
  - 颜色（`:610-614`）：`!telFresh` 或无租约用 `danger`，`leasePauseWarning` 用 `warn`，其余用 `ok`。
- 故障×N 用 `HudPill`（`:696-705`），只在 `activeFaultCount > 0` 时出现，点击打开维护页（`onOpenFaults`，`:250-254`）。
- `HudPill`（`:1073-1095`）：`heightIn(min = MinTouchTarget)`，`panelBg` 底，1.5dp 描边，`padding(10, 6)`，11sp Bold。

**新结构**
- 电池胶囊：外形不变，空电格从 `0x33FFFFFF` 改为 `disabled` 40%。
- 链路胶囊和故障胶囊：`panelBg` 底，描边 `hairline` 到 `strokeEmphasis`。激活（详情已展开）时底色换 `accentSoft`。
- 故障×N：底色加 `danger` 16%，比现在更醒目。

**四态**

| 组件 | 默认 | 激活 | 禁用 | 告警 |
|---|---|---|---|---|
| 电池 | 电量正常：`ok` 描边和文字 | 不适用（不可点） | 遥测过期：`textMuted` | INA 离线或 <10.20V：`warn`；<9.90V：`danger` |
| 链路 | 已连 · 有租约：`ok` | 详情展开：底 `accentSoft`，保留状态色描边 | 不适用 | 「将失权」：`warn`；断连、等遥测、无租约：`danger` |
| 故障×N | 不出现 | 按下：底 `danger` 28% | 遥测过期时本来就不计数（`:569`），保持 | 出现即为 `danger` 描边 + `danger` 16% 底 |

- token：`panelBg`、`accentSoft`、`ok`、`warn`、`danger`、`textMuted`、`disabled`、`cornerRadius`、`typeBody`。
- 不做改动：中段滚动、排列、点击行为，以及租约文案「有租约 / 无租约 / 将失权」。

---

### C3. 外设抽屉按钮

**现状**（`CockpitScreen.kt:713-720`）
- `HudPill("外设抽屉")`，`panelBorder` 描边，`textPrimary` 文字，`heightIn(min = 48dp)`。
- 点击切换 `drawerOpen`，打开时关闭动作预设浮层（`:265-268`）。
- 位于右段 `Row` 的第一个，和后面的按钮间距 10dp（`:713`）。

**新结构**
- 位置和尺寸不变，高度仍 ≥48dp。
- 关闭态：`panelBgElevated` 底，`panelBorder` 描边，`textPrimary` 文字。
- 打开态：底 `accentSoft`，描边 `panelBorderStrong`，文字 `accent`。现在打开和关闭看起来一样，新界面要能区分。

**四态**

| 默认（抽屉关） | 激活（抽屉开） | 禁用 | 告警 |
|---|---|---|---|
| `panelBgElevated` 底，`panelBorder` 描边 | `accentSoft` 底，`panelBorderStrong` 描边，`accent` 文字 | 不设禁用：任何安全态下都允许打开抽屉 | 不单独变色：故障由安全态胶囊和状态条表达 |

- 注意：`drawerOpen` 是 `CockpitRootScreen` 内部状态（`:161`），按钮想显示打开态只需要把它往下传给 `TopHudBar`。这是内部传参，不改 `CockpitRootScreen` 的对外参数。

---

### C4. 锁车 / 解锁同一位置的按钮

**现状**（`CockpitScreen.kt:721-799`）
- 结构：一个 `Box`，`heightIn(min = MinCriticalTouchTarget)`（56dp），圆角 `cornerRadius`，底色 `toggleColor` 16%（长按时 30%），1.5dp `toggleColor` 描边，`padding(14, 10)`，文字 13sp ExtraBold。
- 手势（`:727-794`）：
  - `WAIT_TELEMETRY`：只提示「等待实时遥测」，不发解锁（`:731-735`）。
  - 行驶中（`isDriving`）：松手时触发 `onUserLock`，单击锁车（`:737-741`）。
  - 其余情况，包括 LOCKED、FAULT_LATCHED、ESTOP：1.5s 长按，每 50ms 更新进度并下发给车灯；满 1.5s 调用 `onUnlock`，之后每 200ms 续发 100（`:743-779`）。
  - 松手：未完成就保留进度，并发送进度 -1；未完成时提示「解锁需长按 1.5s：松手已取消」（`:780-790`）。
- 颜色（`:630-635`）：等遥测 `textMuted`，行驶中 `accent`，长按中 `warn`，其余 `ok`。
- 文案（`:644-649`）：「等遥测」「锁车」「长按 NN%」「长按解锁」。
- 进度显示（`:637-643`）：以车端回显 `lightProgress` 为准，本地计时只做即时反馈。

**新结构**
- **位置、尺寸、手势、计时、进度保留逻辑全部不变。**
- 只换颜色：
  - 在按钮内部底边加一条 3dp 进度条，宽度等于 `shownProgress%`。这是纯绘制，不改变布局尺寸。现在进度只体现在文字「长按 NN%」和底色加深上，加进度条是为了让长按过程更直观。
  - 圆角 8dp。

**四态**

| 态 | 对应 | 描边/文字 | 底 | 进度条 |
|---|---|---|---|---|
| 默认 | 已锁定，等待长按解锁（「长按解锁」） | `ok` | `ok` 16% | 有保留进度时显示 `ok` |
| 激活 | 行驶中（「锁车」） | `accent` | `accentSoft` | 无 |
| 激活 | 长按进行中（「长按 NN%」） | `warn` | `warn` 30% | `warn` |
| 禁用 | 等遥测（「等遥测」） | `textMuted` | `panelBg` | 无 |
| 告警 | 故障锁存 / ESTOP 后（仍显示「长按解锁」，仍需长按 1.5s） | `danger` 描边，文字 `textPrimary` | `danger` 14% | `warn` |

- 告警态只改外观。手势分支仍按 `latestIsDriving` 判断（`:738`），故障下不会落入单击锁车分支，更不会单击解锁。
- token：`ok`、`accent`、`accentSoft`、`warn`、`danger`、`textMuted`、`textPrimary`、`panelBg`、`cornerRadius`、`MinCriticalTouchTarget`。

**明确声明**
- 解锁保持 1.5s 长按。
- 按钮位置和尺寸不变。
- 松手保留进度。
- 故障或 ESTOP 之后，单击绝不能恢复行驶。

---

### C5. ESTOP

**现状**（`CockpitScreen.kt:800-812`）
- 前面有一个 6dp Spacer（`:800`），加上右段 `spacedBy(10)`，锁车/解锁按钮到 ESTOP 之间实际约 26dp。
- `heightIn(min = 56dp)`，`widthIn(min = 96dp)`，`background(palette.danger)`，`padding(18, 10)`，文字「ESTOP」`Color.White` 15sp ExtraBold，`clickable(onClick = onEstop)`。
- 点击后本地立即锁存，并提示「已发送紧急停止：需长按解锁 1.5s 才能恢复行驶」（`MainActivity.kt:412-417`）。

**新结构**
- 位置、尺寸、间距、点击行为全部不变。
- 底色换 `danger`（`#E23B4A`），文字保持白色。白色压在 `#E23B4A` 上对比度约 4.3:1，15sp ExtraBold 属于大号粗体，达到 3:1 的要求。
- 可选：加一圈 1.5dp 白色 40% 内描边，让它在石墨底上更像实体急停按钮。描边画在内部，不改变外框尺寸。

**四态**

| 默认 | 激活（按下） | 禁用 | 告警（ESTOP 已锁存） |
|---|---|---|---|
| `danger` 实心底，白字 | 底色加深约 15%（按下反馈），仍可点 | **永不禁用**，任何状态都能按 | 底色保持 `danger`，外描边改白色 60%，表示已触发 |

- token：`danger`、`cornerRadius`、`typeCritical`（15sp）。
- 不做改动：尺寸逻辑、位置、6dp Spacer、`spacedBy(10)`。

---

### C6. 状态条 CockpitStatusBanner

**现状**（`CockpitScreen.kt:818-986`）
- 全宽单条告警，优先级为：遥测丢失/断连 > 车端故障 > 租约异常 > 解锁反馈 > 输入未回中（`:850-906`）。
- 外观：`bannerColor` 16% 底，1dp 描边，`padding(10, 5)`，左侧 7dp 圆点，文字 11sp Bold 占 `weight(1f)`，按钮间距 10dp（`:916-926`）。
- 右侧按钮：
  - 断连时显示「立即重连」（`:940-947`）和「强制接管」（`:950-956`）。
  - 故障时显示「故障明细」（`:958-966`）。
- 次要详情行（`:909`、`:970-984`）：电流 · 功率 · 延迟 | 输入回中 | 手柄，10sp。`currSat` 时文字变 `danger`。
- 没有告警也不需要详情时整条不渲染（`:911`）。

**新结构**
- 左侧圆点改为 3dp 宽的竖色条，高度与文字行一致，告警级别更容易分辨。
- 底色 `panelBgElevated` 叠加告警色 12%，描边用告警色 60%。
- 故障文案里的「请长按右侧『长按解锁』1.5s」原样保留。
- 次要详情行：`textMuted`，字号 `typeCaption` 10sp。

**四态**

| 默认 | 激活 | 禁用 | 告警 |
|---|---|---|---|
| 不渲染，或只显示次要详情行（`textMuted`） | 详情展开：次要详情行显示 | 遥测过期：按断连告警处理，指标显示「--A · --W · 过期」 | 断连、故障、租约丢失：`danger`；将失权、解锁反馈、未回中：`warn` |

- token：`panelBgElevated`、`danger`、`warn`、`textMuted`、`textPrimary`、`cornerRadius`。
- 不做改动：优先级、文案、出现条件、按钮出现条件，以及租约和回中提示的位置。

---

### C7. 摇杆 TouchControlStick

**现状**（`CockpitScreen.kt:1357-1430`）
- 外框 `size(size)`：手机 136dp，平板 154dp，折叠 142dp（`:214-218`）。
- 外形由 `palette.isArcade` 决定：true 为 10dp 圆角方，false 为圆（`:1365`）。
- 底 `panelBg`，2dp `panelBorderStrong` 描边（`:1375-1376`）。`panelBorderStrong` 在整个 App 里只在这里使用（全仓搜索只有 `CockpitScreen.kt:1376` 一处）。
- 旋钮直径为 `size * 0.36`（`KnobDiameterRatio`，`:61`），底色 `accent`。行程为 `0.32R`（`StickTravelRatio`，`:60`）。
- 下方标签 11sp `textMuted`（`:1428`）。
- 连上手柄后摇杆隐藏（`:306`、`:356`、`:378`）。

**新结构**
- 几何、行程、旋钮比例、手势全部不变。
- 石墨香槟 `isArcade = false`，所以是圆形。
- 外框：`panelBg` 底，2dp `panelBorderStrong`（`#99C4A574`）。
- 内部加一圈 `hairline` 十字准线和一个回中圈（半径 8%），颜色 `panelBorder`，帮助判断回中。这是纯绘制。
- 旋钮：`accent` 底，外圈 1.5dp `onAccent` 20%，增加立体感。

**四态**

| 默认（回中） | 激活（拖动中） | 禁用 | 告警（未回中提示） |
|---|---|---|---|
| 外框 `panelBorderStrong`，旋钮 `accent` | 外框保持，旋钮加 `accentSoft` 外晕（绘制，不改尺寸） | 连上手柄时隐藏，不存在禁用态 | 摇杆本身不变色；「输入未回中」由状态条用 `warn` 提示（`:894-898`），避免和安全色混淆 |

- token：`panelBg`、`panelBorder`、`panelBorderStrong`、`accent`、`accentSoft`、`onAccent`、`textMuted`、`hairline`。

---

### C8. 手刹按钮 HandbrakeHoldButton

**现状**（`CockpitScreen.kt:1041-1070`）
- 按住生效，松手释放（`:1052-1059`）。
- 底色：按下 `danger`，未按 `panelBg`。描边 1.5dp：按下 `Color.White`，未按 `danger`。`padding(16, 8)`，文字 11sp ExtraBold。
- **没有最小高度**，按 padding 估算约 31–34dp，低于 48dp 触摸下限。
- 只在非麦轮模式、未连手柄时显示（`:320`、`:383`）。

**新结构**
- 加 `heightIn(min = MinTouchTarget)`，也就是 ≥48dp。它位于右摇杆上方（手机/平板）或两摇杆之间（折叠），加高只影响本按钮，不影响解锁和 ESTOP。这是为了满足 48dp 触摸下限，属于尺寸变化，实施前需要你确认。
- 按下态改为 `LightingStateColors.handbrake`（`#D4893A`）实心底加深色字 `onAccent`，和车上「手刹 = 后排中下琥珀脉动」一致（`lighting_engine.cpp:771-784`）。这样不会和 ESTOP 的红色混淆。如果希望保留红色语义，也可以继续用 `danger`，二选一，建议用琥珀色。

**四态**

| 默认（「按住手刹」） | 激活（「手刹抱死中」） | 禁用 | 告警 |
|---|---|---|---|
| `panelBg` 底，`warn`/琥珀描边，琥珀文字 | 琥珀实心底，`onAccent` 文字 | 不单独禁用；未解锁时按下不会产生效果，但按钮照常显示 | 不适用 |

- token：`panelBg`、`LightingStateColors.handbrake`、`onAccent`、`cornerRadius`、`strokeEmphasis`、`MinTouchTarget`。

---

### C9. 车模视口边框与标签（不改几何）

**现状**（`CockpitScreen.kt:1098-1354`）
- 外框：`panelBg` 底，1.5dp 描边，`padding(10)`。倾角 ≥40° 时描边变 `danger`，否则用 `panelBorder`（`:1163-1170`）。
- 左上标签：「模式 · G挡 · FAN%」，11sp Bold `textPrimary`（`:1172-1178`）。
- 右上标签：「YAW °/s · 偏航误差 ° · TILT °」，10sp，倾角告警时变 `danger`（`:1179-1183`）。
- 四角轮速 FL / FR / RL / RR，13sp `accent`（`:1349-1352`）。
- 车模几何：等比缩放 `min(w/170, h/195)`，车身 72×152（`:1187-1194`），旋转 `-smoothDeltaYawDeg`（`:1211`）。
- 车模内部硬编码颜色见第 1 步 A 的收编表（`:1201`、`:1205`、`:1226`、`:1245`、`:1256`、`:1271`、`:1280`、`:1286`、`:1304`、`:1312`）。

**新结构**
- **几何、缩放、旋转、动画、标签位置全部不动。**
- 外框：描边改为 `panelBorderStrong` 40%，即比普通面板略强一点的香槟描边；倾角告警时仍为 `danger`。
- 标签：左上 `textPrimary`；右上 `textMuted`；四角轮速 `accent`。可以给标签加 `panelBgElevated` 60% 的小底衬，避免和车模重叠时看不清，位置不变。
- 车模内部只换颜色：轮纹黄 `0xAAFFD600` 改为 `accent` 67%，铜柱 `#D4A13E` 保留，故障暗底 `#2A0C12` 保留或换成 `danger` 15%。

**四态**

| 默认 | 激活 | 禁用 | 告警 |
|---|---|---|---|
| 已锁定或待机：`panelBorderStrong` 40% 描边 | 已解锁行驶：描边提到 `panelBorderStrong` 70% | 遥测过期：标签数值照常显示最后值，描边降为 `panelBorder` | 倾角 ≥40°：`danger` 描边和右上文字；故障锁存：前后灯 2Hz 红闪（`:1199-1207`） |

- token：`panelBg`、`panelBgElevated`、`panelBorder`、`panelBorderStrong`、`accent`、`textPrimary`、`textMuted`、`danger`、`cornerRadius`。

---

### C10. 手柄提示条 GamepadHintStrip

**现状**（`CockpitScreen.kt:1433-1453`）
- 只在手柄连接时显示（`:417-418`）。
- 全宽，`panelBg` 底，1dp `accent` 描边，`padding(10, 4)`，文字 10sp SemiBold `textPrimary`。
- 文案按模式区分，都包含「(故障/ESTOP后长按1.5s)」或「(故障后长按1.5s)」（`:1434-1441`）。

**新结构**
- 底 `panelBg`，描边 `panelBorder`，文字 `textMuted`，按键名用 `accent` 高亮。现在整条都是 `accent` 描边，容易和选中态抢注意力。
- 「长按1.5s」这几个字保持 `warn`，强调故障后不能单击恢复。
- 文案内容不改。

**四态**

| 默认（手柄在线） | 激活 | 禁用 | 告警 |
|---|---|---|---|
| `panelBorder` 描边，`textMuted` 文字 | 不适用 | 手柄断开时整条隐藏 | 故障锁存时描边改 `warn`，提醒长按 1.5s |

---

### C11. 底部快捷条与 QuickChip

**现状**
- `BottomQuickBar`（`CockpitScreen.kt:1456-1509`）：全宽，`panelBg` 底，1.5dp `panelBorder` 描边，`padding(8, 5)`，三组权重 1 : 1 : 1.6，组内间距 6dp。
  - 模式×3（`:1486-1488`）、挡位×4（`:1495`）、左转/右转/双闪/喇叭/动作预设（`:1502-1506`）。
- `QuickChip`（`:1512-1531`）：`heightIn(min = 48dp)`，选中底 `accent`，未选中底 `0x14FFFFFF`（`:1518`）；选中字 `0xFF0A0D12`，未选中字 `textMuted`（`:1526`）；11sp Bold，`padding(8, 5)`。
- `MacroPresetOverlay`（`:1534-1577`）：宽 260dp，`panelBg` 底，1.5dp `accent` 描边，关闭键 48dp，条目复用 `QuickChip`。

**新结构**
- 底栏：`panelBgElevated` 底，`hairline` `panelBorder` 描边。
- `QuickChip`：未选中底 `chipIdleBg`，选中底 `accent`，选中字 `onAccent`，未选中字 `textMuted`。可加选中态 1dp `panelBorderStrong` 描边。
- 转向和双闪选中时，用 `LightingStateColors.turn`（`#FF8A00`）底加深色字，和车上琥珀色转向灯一致，也和普通选中的香槟金区分开。
- 动作预设浮层：`panelBgElevated` 底，`panelBorderStrong` 描边，`shadow` 投影。

**四态（QuickChip）**

| 默认 | 激活 | 禁用 | 告警 |
|---|---|---|---|
| `chipIdleBg` 底，`textMuted` 字 | 普通项：`accent` 底，`onAccent` 字；转向/双闪：`#FF8A00` 底，`onAccent` 字 | `QuickChip` 现在没有 enabled 参数，保持现状，不新增禁用逻辑 | 不适用 |

- token：`panelBgElevated`、`panelBorder`、`panelBorderStrong`、`accent`、`onAccent`、`chipIdleBg`、`textMuted`、`shadow`、`LightingStateColors.turn`、`cornerRadius`。

---

### C12. 抽屉外壳与三个 tab

**现状**
- 位置（`CockpitScreen.kt:452-465`）：右下对齐，`fillMaxHeight`，`padding(top = 72.dp)`，宽度手机 336dp、平板 384dp、折叠 356dp（`:227-231`）。
- 外壳（`CockpitDrawer.kt:133-139`）：`panelBg` 底，1.5dp `panelBorder` 描边，圆角 `cornerRadius`，`padding(12)`。
- 表头（`:140-161`）：三个 tab「灯效/灯语」「外设/调校」「维护/OTA」，用 `DrawerChip`；关闭键 48×48dp，「×」20sp。表头固定不滚（`:130-132`）。
- 内容区（`:167-175`）：`weight(1f)` 自己滚动，切 tab 时回到顶部，子项间距 10dp。

**新结构**
- 外壳：`panelBgElevated` 底，`strokeEmphasis` `panelBorder` 描边，左侧加 `shadow` 投影，圆角 8dp。
- tab：做成一行分段控件。外层 `panelBg` 底、`hairline` 描边；选中项 `accent` 底、`onAccent` 字。每个 tab 高度仍 ≥48dp。
- 关闭键：`textMuted` 的 ×，按下时底色 `chipIdleBg`。
- 尺寸、位置、72dp 内距全部不变。

**四态（tab）**

| 默认 | 激活 | 禁用 | 告警 |
|---|---|---|---|
| `panelBg` 底，`textMuted` 字 | `accent` 底，`onAccent` 字 | 不禁用 | 「维护/OTA」tab 在有故障时可以在文字后加一个 `danger` 小圆点，只做提示 |

---

### C13. 抽屉卡片 / 分段

**现状**
- 抽屉内容现在**没有卡片容器**。各段只靠一行 10–11sp 的 `textMuted` 标题和 10dp 间距分隔，例如灯效页的「车端状态模拟 (L0–L7) · 三区点阵预览」（`CockpitDrawer.kt:341`）、「基础灯效 (0..7)」（`:366`）、「尾灯 4×18 像素灯语」（`:414`）。
- 例外是两个预览底板：手绘点阵（`:421-427`）和三区预览（`:478-485`），它们有底色和描边，但底色是硬编码。

**新结构**
- 新增统一卡片样式 `DrawerSection`：`panelBg` 底，`hairline` `panelBorder` 描边，圆角 8dp，内距 `spaceMd` 12dp，卡片间距 `spaceSm` 8dp。
- 卡片标题：`typeBody` 12sp，`textPrimary`，SemiBold。说明文字：`typeCaption` 10sp，`textMuted`。
- 纯布局包装，不改任何回调和发送逻辑。

**四态（卡片）**

| 默认 | 激活 | 禁用 | 告警 |
|---|---|---|---|
| `panelBg` 底，`panelBorder` 描边 | 卡片内有选中项时，卡片本身不变 | 卡片内控件禁用时，卡片描边降为 `disabled` 40% | 安全覆盖提示卡（`CockpitDrawer.kt:287-302`）：`warn` 描边，`warn` 10% 底 |

---

### C14. DrawerChip

**现状**（`CockpitDrawer.kt:1146-1189`）
- `heightIn(min = 48dp)`，`padding(10, 6)`，11sp Bold。
- 底色：禁用 `panelBorder` 18%，选中 `accent`，未选中 `0x14FFFFFF`（`:1155-1159`）。
- 字色：禁用 `textMuted` 55%，选中 `0xFF0A0D12`，未选中 `textMuted`（`:1160-1164`）。
- 有独立的 `enabled`，禁用时不可点，并给出无障碍禁用语义（`:1170-1178`）。
- 使用处 44 个。

**新结构**
- 未选中底 `chipIdleBg`，选中底 `accent`，选中字 `onAccent`，禁用底 `disabled` 18%，禁用字 `disabled`。
- 可选：未选中态加 `hairline` `panelBorder` 描边，让 chip 边界在石墨底上更清楚。

**四态**

| 默认 | 激活 | 禁用 | 告警 |
|---|---|---|---|
| `chipIdleBg` 底，`textMuted` 字 | `accent` 底，`onAccent` 字 | `disabled` 18% 底，`disabled` 字，不可点 | 二次确认态（改密 `:927-929`、OTA `:1062`、`:1107`）：现在用 `active = true` 显示成 `accent`，建议改成 `danger` 描边 + `danger` 16% 底 + `danger` 文字，表示危险操作待确认 |

---

### C15. ThrottledSlider

**现状**（`CockpitDrawer.kt:1200-1237`）
- M3 `Slider`，有 `enabled` 和 `steps`。
- 拖动时只更新本地值；下发按 60ms 节流；松手补发终值（`:1223-1235`）。拖动期间忽略外部回流，避免回弹（`:1210-1216`）。
- 颜色来自 `MainActivity.kt:337-351` 的 `MaterialTheme`，`primary = #00E1FF`。
- 使用处：亮度 `:382`，自定义速度 `:405`，风扇 `:809`，TSM `:820`（`enabled = telemetry.imuOk`），扭矩 `:828`。

**新结构**
- 行为、节流、回弹处理全部不变。
- 颜色跟随第 1 步的 MaterialTheme 映射：已选轨道和滑块 `accent`，未选轨道 `chipIdleBg`，刻度点 `onAccent` 40%。
- 可以加 `SliderDefaults.colors(...)` 显式指定，避免依赖全局 scheme；不加依赖。

**四态**

| 默认 | 激活（拖动中） | 禁用 | 告警 |
|---|---|---|---|
| 轨道 `accent` / `chipIdleBg`，滑块 `accent` | 滑块外圈加 `accentSoft` 光晕 | 轨道和滑块 `disabled`，例如 IMU 离线时的 TSM | 不适用；告警由旁边的标题文字表达，例如「TSM 陀螺仪稳向: IMU 离线已自动禁用」用 `warn`（`:815-818`） |

---

### C16. 危险按钮（强制接管等）

**现状**

| 按钮 | 位置 | 现状外观 | 确认机制 |
|---|---|---|---|
| 强制接管 | 状态条，断连时出现，`CockpitScreen.kt:950-956` | `HudPill`，`danger` 描边和文字，`panelBg` 底，≥48dp | 单击直接执行 `onForceTakeover` |
| 立即重连 | `:941-947` | `accent` 描边和文字 | 单击 |
| 故障明细 | `:959-965` | `danger` 描边和文字 | 单击，只打开维护页 |
| 提交新凭据 | `CockpitDrawer.kt:927-941` | `DrawerChip`，确认态 `active` 显示 `accent` | 两段式，3 秒超时 |
| 刷写缓存固件 | `:1056-1076` | 同上 | 两段式，5 秒超时（`:1077-1082`），有 `enabled` |
| 开始刷写本地固件 | `:1102-1121` | 同上 | 两段式，5 秒超时（`:1123-1128`），有 `enabled` |

**新结构**
- 强制接管：`danger` 16% 底，`strokeEmphasis` `danger` 描边，`danger` 文字。高度保持现有 `HudPill` 的 ≥48dp，不提到 56dp，避免把状态条撑高，也避免改到租约和回中提示所在这一行的高度。位置仍在状态条右侧，与「立即重连」保持现有间距。它现在是单击直接执行，本步不加二次确认，也不改回调。
- 抽屉里的二次确认按钮：第一次点击后进入确认态，显示 `danger` 描边 + `danger` 16% 底 + `danger` 文字，并保留「⚠ 再点一次确认…」文案。
- 立即重连：`accent` 描边，`accentSoft` 底。

**四态**

| 按钮 | 默认 | 激活（确认态/按下） | 禁用 | 告警 |
|---|---|---|---|---|
| 强制接管 | `danger` 描边，`danger` 16% 底 | 按下时底色加深到 28% | 不出现即不可用 | 本身就处在断连告警条里 |
| 二次确认类 | 普通 `DrawerChip` 默认态 | 确认态：`danger` 配色 | `disabled` 配色，不可点（OTA 的三个不可刷分支） | 确认态即为告警外观 |

- 不做改动：确认超时、`enabled` 判定、回调。强制接管是否也要二次确认，本步不改，只提出来供第 3 步讨论。

---

### C17. 组件与 token 对照汇总

| 组件 | 主要 token |
|---|---|
| 安全态胶囊 | `accent`/`accentSoft`、`ok`、`warn`、`danger`、`strokeEmphasis` |
| 电池 / 链路 / 故障×N | `panelBg`、`ok`、`warn`、`danger`、`textMuted`、`disabled`、`accentSoft` |
| 外设抽屉按钮 | `panelBgElevated`、`panelBorder`、`panelBorderStrong`、`accentSoft`、`accent` |
| 锁车/解锁 | `ok`、`accent`、`accentSoft`、`warn`、`danger`、`textMuted` |
| ESTOP | `danger`、白色文字 |
| 状态条 | `panelBgElevated`、`danger`、`warn`、`textMuted` |
| 摇杆 | `panelBg`、`panelBorder`、`panelBorderStrong`、`accent` |
| 手刹 | `panelBg`、`LightingStateColors.handbrake`、`onAccent` |
| 车模视口 | `panelBg`、`panelBorderStrong`、`accent`、`danger`、`textPrimary`、`textMuted` |
| 手柄提示条 | `panelBg`、`panelBorder`、`textMuted`、`accent`、`warn` |
| 底栏 / QuickChip | `panelBgElevated`、`chipIdleBg`、`accent`、`onAccent`、`LightingStateColors.turn` |
| 抽屉外壳 / tab | `panelBgElevated`、`panelBg`、`panelBorder`、`accent`、`onAccent`、`shadow` |
| 抽屉卡片 | `panelBg`、`panelBorder`、`hairline`、`disabled`、`warn` |
| DrawerChip | `chipIdleBg`、`accent`、`onAccent`、`disabled`、`danger`（确认态） |
| ThrottledSlider | `accent`、`chipIdleBg`、`disabled` |
| 危险按钮 | `danger`、`accent`、`accentSoft`、`disabled` |

---

## D. 灯光二级面板

### D1. 现状：灯效页结构（`CockpitDrawer.kt:262-458`）

从上到下依次是：

| 顺序 | 内容 | 行号 |
|---|---|---|
| 1 | 安全覆盖提示（LOCKED / FAULT_LATCHED 时显示，`warn` 描边） | 287–302 |
| 2 | 只读说明文字（驾驶模式与 8 套灯效是两个入口等） | 305–312 |
| 3 | 「应用推荐灯效」「保存为默认灯效」 | 313–316 |
| 4 | 模式灯效绑定：三个驾驶模式各一个 chip | 318–338 |
| 5 | 状态模拟 L0–L7：8 个 chip，两行 | 341–355 |
| 6 | 三区点阵预览 `TriZoneLedPreview`，高 74dp | 357–363，定义在 461–520 |
| 7 | 「基础灯效 (0..7)」：8 个 `DrawerChip`，两列四行，点击 `onLightChange(modeId, …)` | 366–378 |
| 8 | 亮度滑条 0..255 | 380–386 |
| 9 | 仅 `lightMode == 4` 时显示：5 个颜色 chip、4 个图案 chip、速度滑条 1..10 | 388–411 |
| 10 | 尾灯 4×18 像素灯语：预设、手绘画板、「下发手绘灯语」「关闭灯语」 | 413–457 |

回调签名：`onLightChange: (mode: Int?, bright: Int, colorHex: String, pattern: Int, speed: Int) -> Unit`（`:73`、`:275`）。`MainActivity.kt:438-451` 收到后更新本地状态，并调用 `sendLight(..., persist = false)`。

### D2. 固件事实：哪些灯效真正使用 color / pattern / speed

| 灯效 | 渲染函数 | 是否用 `color` | 是否用 `pattern` | 是否用 `speed` | 固件内置颜色（主 / 辅 / 底） |
|---|---|---|---|---|---|
| 0 穹光呼吸 | `renderDomeBreath`（`lighting_engine.cpp:253-333`） | 否 | 否 | 否 | 普通/街车：`PAL_STREET` 主 `#1E84BE`、辅 `#BAECFF`、底 `#000E26`（`:219`）。漂移正常/Forza：`PAL_DOME_WARM` 主 `#E8122A`、辅 `#FF5842`、底 `#6E001A`（`:220`），按 `tel.activeMode` 选择（`:254-256`） |
| 1 星轨流光 | `renderStarTrail`（`:339-399`） | 否 | 否 | 否（速度跟轮速） | `PAL_DRIFT`：主 `#00D0E2`、辅 `#EC00B2`、底 `#00182C`（`:221`、`:370-381`） |
| 2 夜雨烈焰 | `renderNightFlame`（`:404-445`） | 否 | 否 | 否 | `PAL_FORZA`：主 `#FF9618`、辅 `#A81200`、底 `#38004A`（`:222`、`:408-410`），热核 `#FFD678`（`:411`） |
| 3 警灯双闪 | `renderPoliceStrobe`（`:448-473`） | 否 | 否 | 否 | 主 红 `#FF0008`、辅 蓝 `#001CFF`，暗部为 10%（`:456-457`） |
| 4 自定义 | `renderCustomEffect`（`:476-513`） | **是** | **是**（0 常亮、1 呼吸、2 流水、3 彩虹；彩虹图案忽略颜色，`:504-509`） | **是**（`:478-479`） | 默认 `#00D4FF`（`lighting_engine.h:26`） |
| 5 赛博脉冲 | `renderCyberPulse`（`:598-635`） | 否 | 否 | 否 | 主 青 `#00E4FF`、辅 品红 `#EB00AF`、底 `#080E22`（`:607`） |
| 6 极光波浪 | `renderAuroraWave`（`:638-650`） | 否 | 否 | 否 | HSV 色相 106–198（`:646-648`），约从绿 `#00E0xx` 到蓝紫 |
| 7 赛道遥测 | `renderTrackTelemetry`（`:653-687`） | 否 | 否 | 否（跟轮速） | 前灯 绿 `#00DC78` → 橙 `#FF4600`（`:661`），底盘 青 `#00D2FF`（`:669-670`），侧滑 暗红 → 品红（`:673`） |

- 分发在 `lightingComputeFrame` 的 `switch (lightMode)`（`:944-953`），只有 `case 4` 传入 `customRgb, customPattern, customSpeed`（`:949`）。
- **亮度对所有灯效都生效**：`brightness` 是返回给 FastLED 的全局亮度（`:940-941`、`:1011`）。
- `set_light` 处理（`net_ota.cpp:467-521`）：字段为 `mode` 0..7、`bright` 0..255、`turn` 0..3、`color`、`pattern` 0..3、`speed` 1..10、`persist`。只有一个全局 `uiCfg.lightColor / lightPattern / lightSpeed`。
- 持久化：`persist=false` 只改 RAM；`persist=true` 写入 NVS `car_ui`（`light_persist.h:11-16`，`net_ota.cpp:512-520`）。NVS 里也只有一组 `l_color / l_spd`（`net_ota.cpp:172-174`、`:220`）。
- `get_cfg` 会回读 `lightColor`（`net_ota.cpp:250-255`），App 用它同步 `uiCustomColorState`（`MainActivity.kt:289-295`）。

**结论：不改协议、不改固件的前提下，每个灯效各自的主色 / 辅色 / 底色只能存在 App 本地，并只用于 App 内预览。车上只有「4 自定义」会按 `color` 变色。** 其他 7 个灯效的颜色在固件里写死。

另外两点：
- 安全覆盖层（故障、锁车、转向、刹车、低电等）颜色固定，不受任何用户颜色影响（`lighting_engine.cpp:691-847`；`light_persist.h:18-20`）。
- 灯语颜色走 `set_matrix`，是独立的一份（`CarNetworkClient.kt:631-638`），不在本面板的三色之内。

### D3. 新流程

```text
灯效列表页（tab 0 首页）
  ├─ 当前灯效卡：名称 + 三色小预览 + 亮度 + 「调整 ›」
  ├─ 灯效列表：8 项，每项三色小预览，点一项 = 立即切换到该灯效，并进入它的二级页
  ├─ 全局亮度
  ├─ 驾驶模式灯效绑定
  └─ 尾灯 4×18 像素灯语（原样保留）

二级页：某个灯效的详情
  ├─ ‹ 返回   灯效名   [车上使用中]
  ├─ 安全覆盖提示（LOCKED / FAULT 时）
  ├─ 主色 / 辅色 / 底色
  ├─ 速度
  ├─ 亮度
  ├─ 图案（仅 4 自定义）
  ├─ 状态映射预览（11 个状态，按叠层优先级）
  └─ 一键恢复默认 · 保存为默认灯效
```

导航状态：在 `LightingDrawerTab` 内部加一个 `remember { mutableStateOf<Int?>(null) }`，记录当前打开的灯效编号，`null` 表示列表页。不需要改 `CockpitRootScreen` 或 `RightControlDrawer` 的参数。切换 tab 或关闭抽屉后再打开，回到列表页。

返回键：现在 `BackHandler` 只处理动作预设浮层和抽屉（`CockpitScreen.kt:188-196`）。二级页打开时按返回，应当先回到列表页，再按一次才关抽屉。实现上可以在 `LightingDrawerTab` 内部放一个 `BackHandler(enabled = detailMode != null)`，Compose 会优先交给后注册的处理。这不改根屏参数。

#### D3.1 灯效列表项

- 每项高度 ≥56dp，整行可点。
- 左侧：灯效编号和名称，例如「2 夜雨烈焰」。
- 中间：三个 14dp 色块，依次是主色、辅色、底色，下面用 9–10sp 小字标「主 辅 底」。
- 右侧：车上当前使用的灯效显示「使用中」标记（`accent`）；本地改过颜色的显示「本地配色」小点；右侧再放「›」。
- 点击行为：
  1. 如果点的不是当前灯效，调用现有 `onLightChange(modeId, lightBright, colorToSend, patternToSend, speedToSend)`，立即切换车上灯效。
  2. 进入该灯效的二级页。
- 颜色取值：
  - 0–3、5–7：显示固件内置颜色（D2 表）。如果用户在 App 本地改过，就显示本地值，并标注「本地配色·仅预览」。
  - 4 自定义：显示当前 `customColorHex` 作为主色；辅色取主色 60%；底色取主色 8%，与固件流水图案的暗底 `mul1(base, 0.08f)` 一致（`lighting_engine.cpp:492`）。
  - 0 穹光呼吸有两套内置色，按当前驾驶模式显示对应的一套，并在名称后标「街车色」或「漂移色」。

#### D3.2 二级页各项

| 项 | 0–3、5–7 | 4 自定义 |
|---|---|---|
| 主色 | 可改，**仅本地预览**，旁边注明「车端此灯效颜色固定，修改只影响本机预览」 | 可改，立即下发 |
| 辅色 | 同上，仅本地预览 | 由主色推导，只读显示 |
| 底色 | 同上，仅本地预览 | 由主色推导，只读显示 |
| 速度 | 显示为禁用，注明「此灯效速度由固件决定」 | 滑条 1..10，立即下发 |
| 亮度 | 全局亮度 0..255，立即下发 | 同左 |
| 图案 | 不显示 | 常亮 / 呼吸 / 流水 / 彩虹，立即下发；选「彩虹」时颜色区变灰并注明「彩虹图案不使用颜色」 |
| 状态映射预览 | 显示 | 显示 |
| 一键恢复默认 | 本地三色恢复为固件内置值；亮度恢复 180 | 颜色 `#00D4FF`、图案 1、速度 5、亮度 180，并立即下发（`persist=false`） |

**为什么 4 自定义只有一个颜色**：协议里只有一个 `color` 字段，固件 `renderCustomEffect` 也只用一个 `base`（`:477`）。所以辅色和底色只能由主色推导出来，用来让列表里的三色预览保持统一格式。

**取色方式**：不加第三方取色器。
- 预设色块分两行排：沿用现有 5 色「青 `#00D4FF`、黄 `#FFD600`、红 `#FF3366`、绿 `#00FF88`、白 `#FFFFFF`」（`CockpitDrawer.kt:391`），再加香槟 `#C4A574`、琥珀 `#FF8A00`。每个色块点击区 ≥48dp。
- 加一个十六进制输入框 `OutlinedTextField`，格式 `#RRGGBB`，校验失败时用 `danger` 提示，不下发。
- 可选：R / G / B 三条 `ThrottledSlider`，0..255。

#### D3.3 状态映射预览（11 个状态）

- 替代现在的 8 个「L0行驶 … L7故障」模拟 chip（`:341-355`），改为 11 个状态 chip，按叠层优先级从高到低排列。
- 预览画布沿用 `TriZoneLedPreview` 的三区结构（1×16 前灯、2×16 底盘、4×18 尾灯），高 74dp，可在平板上加到 88dp。
- 底板 `previewWell`，未点亮格 `previewCellOff`（收编第 1 步列出的 483、509 行硬编码）。
- 基灯部分使用当前灯效的主 / 辅 / 底色：0–3、5–7 用固件色或本地预览色，4 用 `customColorHex`。

| 顺序（高→低） | 状态 | 预览色 | 预览表现 | 数据来源 |
|---|---|---|---|---|
| 1 | 故障 | `#E23B4A` | 全车红，静态显示亮相 | `safetyState == FAULT_LATCHED`、`estopActive` |
| 2 | 锁定 | `#6E8BA8` | 冷蓝灰暗呼吸，静态取中间亮度 | `safetyState == LOCKED` |
| 3 | 低电 | `#FF4D5E` | 四角红 | `vbat`，10.20V / 10.60V |
| 4 | 双闪 | `#FF8A00` | 左右外侧同亮 | `turnMode == 3` |
| 4 | 转向 | `#FF8A00` | 单侧外侧 | `turnMode == 1 / 2` |
| 5 | 软刹 | `#FF1E2D` | 后排大红，外侧让位给转向 | `safetyState == SOFT_BRAKE` |
| 6 | 刹车 | `#FF1E2D` | 后排大红 | 本地触控刹车；遥测不回传 |
| 6 | 手刹 | `#D4893A` | 后排中下琥珀 | 本地 `touchHandbrake`；遥测不回传 |
| 7 | 倒车 | `#D2F0FF` | 后排两块冷白 | `wheelRpm` 平均 < -20 近似 |
| 8 | 打滑 | `#FF6E24` | 后排箭阵 | Forza 且 \|yaw\| > 25 或 \|slip\| > 8 |
| 9 | 前进 | 当前灯效主色，低透明香槟 `#C4A574` 作为基调 | 当前灯效行驶态 | 正的 `wheelRpm` 近似 |
| 10 | 待机 | `#8A8378` | 弱基灯 | ARMED 且轮速接近 0 |

- 双闪和转向同属 L3，表里合成一层，所以 11 个状态对应 10 个优先级。
- 现状里 L5 锁车的预览色用的是 `palette.accent` 55%（`CockpitDrawer.kt:470`），新预览改为 `LightingStateColors` 的锁定色 `#6E8BA8`，与第 1 步一致。
- 「当前状态」自动选中：按上面的优先级，取当前能判定的最高层。用户点其他状态 chip 时进入手动查看，3 秒无操作或再点一次「当前」回到自动。
- 预览下方一行小字，写出当前显示的是哪一层、是否为近似判定，例如「刹车：按本机输入预览，车端未回传」。
- 现在的 `simLayer` 是 `CockpitRootScreen` 内部状态（`:163`），只传给抽屉（`:469`、`:483`）。扩展成 11 个状态可以只改抽屉内部，不动根屏参数；如果沿用 `simLayer`，需要把 0..7 映射到新的 11 个状态，建议直接在抽屉内部新建状态。

#### D3.4 一键恢复默认

- 位置：二级页底部，`DrawerChip` 样式，≥48dp。
- 0–3、5–7：只清除该灯效的本地预览色，恢复固件内置三色，不下发任何命令。亮度如需恢复，单独下发 `bright=180`，`mode=null`。
- 4 自定义：下发 `color=#00D4FF`、`pattern=1`、`speed=5`，`mode=null`，`persist=false`。亮度是否一起恢复为 180，由用户决定，建议不改亮度，只恢复颜色、图案、速度，因为亮度是全局的。
- 恢复默认不会写入车端 NVS。要写入默认，仍用「保存为默认灯效」。

### D4. 持久化与下发

**App 本地存储**
- 新增一个 `SharedPreferences`，名称建议 `car_light_mode_colors`，与现有 `car_mode_light`（`MainActivity.kt:784`）分开，避免互相覆盖。
- 键：`mode_<n>_primary`、`mode_<n>_secondary`、`mode_<n>_base`，值为 `#RRGGBB`，n 取 0..7。没有键时使用 D2 表里的固件内置色。
- 4 自定义的主色以车端回读的 `lightColor` 为准（`MainActivity.kt:293`），本地只做缓存。

**下发（沿用现有 `set_light` 字段，不改 36 字节 UDP，不改 JSON 字段）**

| 操作 | 发送内容 | persist |
|---|---|---|
| 列表点选灯效 | `mode=n`，`bright` 当前值，`turn` 当前值，`color` = 4 自定义的主色，`pattern`、`speed` 当前值 | `false` |
| 二级页改亮度 | `mode=null`（不动模式，B-003），其余同上 | `false` |
| 4 自定义改颜色 / 图案 / 速度 | `mode=null`，`color` = 新主色 | `false` |
| 0–3、5–7 改三色 | **不下发**，只写本地并刷新预览 | — |
| 保存为默认灯效 | 现有逻辑（`MainActivity.kt:846-853`） | `true` |
| 应用推荐灯效 | 现有逻辑（`MainActivity.kt:830-841`） | `true` |

**关键注意：`sendLight` 每次都会带上 `color`、`pattern`、`speed`**（`CarNetworkClient.kt:619-621`）。所以在任何灯效下调整亮度或转向时，发出去的 `color` 必须是「4 自定义」的主色，不能是当前灯效的本地预览色。否则会把车端保存的自定义颜色覆盖掉，`get_cfg` 回读后 App 里的自定义颜色也会被改掉。

**限制**
- 车端只有一个全局颜色，而且只有灯效 4 使用它。
- 每个灯效各自的颜色无法下发到车端，也无法在车端按灯效保存。
- 如果以后要让车上也按灯效显示不同颜色，需要改固件：给每个灯效增加颜色参数，并扩展 `set_light` 或新增命令。这超出本次范围，本规格不做。

**立即生效**
- 所有修改在点击或松手时立即生效：能下发的立即下发，只在本地的立即刷新预览。没有「应用」按钮。
- 滑条继续使用 `ThrottledSlider` 的 60ms 节流和松手补发。

**LOCKED / FAULT 期间**
- 保留现有安全覆盖提示（`:287-302`）。
- 控件不禁用：此时修改只保存设定，解锁或解除故障后才在车上生效，与现有语义一致。

### D5. 三种形态

| 形态 | 抽屉宽 | 顶部内距 | 内容宽（减去 12dp×2 内距） | 字号系数 |
|---|---|---|---|---|
| 超宽手机 | 336dp | 72dp | 312dp | 1.0 |
| 宽平板 | 384dp | 72dp | 360dp | 1.25 |
| 方形折叠 | 356dp | 72dp | 332dp | 1.1 |

- 列表项：三种形态都用单列，每项 ≥56dp。平板字号放大后也不改成双列，保证三色预览和名称在一行内。
- 二级页的预设色块：内容宽约 312dp，一行放不下 7 个 48dp 宽的色块。改成两行，每个点击区宽和高都不小于 48dp。平板和折叠同样按 ≥48dp 排，能放下再排一行。
- 状态 chip：手机每行 4 个，共 3 行；平板和折叠每行 4 个或 6 个。
- 抽屉宽度、位置和 72dp 内距都不改，ESTOP 始终可见。

### D6. 手机抽屉 ASCII 布局（336dp 宽）

**列表页**

```text
┌──────── 336dp ────────┐
│ [灯效/灯语][外设/调校][维护/OTA]  × │  表头固定，tab ≥48
├───────────────────────┤
│ ⚠ 安全覆盖提示（仅锁车/故障时）     │
│ ┌ 当前灯效 ─────────────┐ │
│ │ 4 自定义  ■ ■ ■  亮度180 │ │
│ └───────────────────────┘ │
│ 灯效列表                          │
│ ┌───────────────────────┐ │
│ │0 穹光呼吸  ■ ■ ■ 使用中 ›│ │  ≥56
│ │1 星轨流光  ■ ■ ■       ›│ │
│ │2 夜雨烈焰  ■ ■ ■       ›│ │
│ │3 警灯双闪  ■ ■ ■       ›│ │
│ │4 自定义    ■ ■ ■       ›│ │
│ │5 赛博脉冲  ■ ■ ■       ›│ │
│ │6 极光波浪  ■ ■ ■       ›│ │
│ │7 赛道遥测  ■ ■ ■       ›│ │
│ └───────────────────────┘ │
│ ┌ 全局亮度 180/255 ─────┐ │
│ │ ─────●─────────────── │ │
│ └───────────────────────┘ │
│ [应用推荐灯效][保存为默认灯效]      │
│ ┌ 模式灯效绑定 ─────────┐ │
│ │ 普通 → 未绑定 …        │ │
│ └───────────────────────┘ │
│ ┌ 尾灯 4×18 像素灯语 ───┐ │
│ │ 预设 / 手绘 / 下发     │ │
│ └───────────────────────┘ │
└───────────────────────┘
```

**二级页（以 4 自定义为例）**

```text
┌──────── 336dp ────────┐
│ [灯效/灯语][外设/调校][维护/OTA]  × │
├───────────────────────┤
│ [‹ 返回]  4 自定义   使用中       │  返回 ≥48
│ ⚠ 安全覆盖提示（仅锁车/故障时）   │
│ ┌ 颜色 ─────────────────┐ │
│ │ 主色 ■ #00D4FF          │ │
│ │ 辅色 ■（由主色推导）    │ │
│ │ 底色 ■（由主色推导）    │ │
│ │ [青][黄][红][绿][白][香槟][琥珀] │
│ │ [#______] 十六进制      │ │
│ └───────────────────────┘ │
│ ┌ 图案 ─────────────────┐ │
│ │ [常亮][呼吸][流水][彩虹] │ │
│ └───────────────────────┘ │
│ ┌ 速度 5/10 ────────────┐ │
│ │ ────●──────────────── │ │
│ └───────────────────────┘ │
│ ┌ 亮度 180/255（全局）──┐ │
│ │ ─────●─────────────── │ │
│ └───────────────────────┘ │
│ ┌ 状态映射预览 ─────────┐ │
│ │[故障][锁定][低电][双闪] │ │
│ │[转向][软刹][刹车][手刹] │ │
│ │[倒车][打滑][前进][待机] │ │
│ │ ┌───────────────────┐ │ │
│ │ │ 三区预览 74dp      │ │ │
│ │ └───────────────────┘ │ │
│ │ 当前：前进（近似）     │ │
│ └───────────────────────┘ │
│ [一键恢复默认][保存为默认灯效]    │
└───────────────────────┘
```

0–3、5–7 的二级页：没有「图案」卡；「速度」卡显示为禁用；「颜色」卡顶部多一行「车端此灯效颜色固定，修改只影响本机预览」。

---

## 与任务前提不一致或需要注意的代码事实

1. **0 穹光呼吸有两套固件颜色**：普通/街车用 `PAL_STREET`，漂移正常/Forza 用 `PAL_DOME_WARM`（`lighting_engine.cpp:254-256`）。列表里的三色预览要按当前驾驶模式选一套。
2. **4 自定义只有一个颜色**，没有辅色和底色；而且图案选「彩虹」时连这个颜色也不用（`:504-509`）。
3. **速度只对灯效 4 生效**：其他灯效的速度由固件固定或跟轮速（全文件只有 `renderCustomEffect` 读取 `speed`）。
4. **模式灯效绑定只能绑 0..5**：`CockpitDrawer.kt:318-333` 的循环到 5 就回到未绑定，车端也把大于 5 的值当作未绑定（`net_ota.cpp:127`、`:533`）。`:318` 注释写「0..7」与实现不符。
5. **`panelBorderStrong` 实际只用于摇杆外框**（`CockpitScreen.kt:1376`）。车模视口外框用的是 `panelBorder`（`:1169`）。第 1 步 A 里「视口外框」使用 `panelBorderStrong` 的说法与代码不符。
6. **手刹按钮没有最小高度**，估算约 31–34dp，低于 48dp（`CockpitScreen.kt:1047-1060`）。
7. **L5 锁车预览色现在是 `palette.accent` 55%**（`CockpitDrawer.kt:470`），不是冷蓝色。
8. 抽屉里的二次确认态（改密、OTA）现在用 `active = true`，显示成选中色 `accent`，不是危险色。
9. `CockpitScreen.kt` 副本共 1577 行（任务描述写 1578），末尾是一个空行，不影响行号。
10. 抽屉 13 处硬编码的行号与第 1 步一致：425、443、471–474、477、483、506、507、509、1158、1162。
