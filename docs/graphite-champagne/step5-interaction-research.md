# 石墨香槟 · 第 5 步：座舱交互反馈调研（只读）

调研时间：2026-12-12 00:36 起（北京时间）
起因：用户原话「另外还有一点你先下去查查我们目前的小车有没有什么成熟可用的交互方式，现在就是单纯点击按钮然后按钮变个字就结束了完全没有什么动画」
性质：只读调研 + 建议。**没有改 App 或固件代码，没有 commit / push / tag。**本稿由上游负责推到 `docs/graphite-champagne-cockpit`。

---

## 0. 基线与远端核对

| 项 | 结果 |
|---|---|
| 本机副本 | `/workspace/esp32s3_car_fw_v1.6`，分支 `ci/prerelease-channel`，HEAD `714b204`（v2.3.2-rc8），工作区无已跟踪文件改动 |
| `git fetch` 后远端 | `origin/ci/prerelease-channel` = `334efdb`（「docs: 更正 grok 分支最新提交为 deed221」），中间还有 `cd2efb3`（「chore: 收尾——B-006 真机确认关闭、交付目录不入库、写入明日续接点」）。两个提交时间均为 2026-12-11 22:47–22:48（北京时间） |
| 差异 | `git diff --stat 714b204 334efdb` 只有 `.gitignore`（+4，交付目录不入库）和 `待办与缺陷.md`（+13/−1）。**`app/` 下没有任何文件变化**，UI 源文件与 `714b204` 完全一致 |
| 结论 | 本地副本的提交号落后远端 2 个提交，但都是文档/忽略规则，**UI 不落后**。本稿行号以 `714b204` = `334efdb` 的 UI 为准 |
| 设计稿 | `/workspace/cockpit-graphite/` 下的 `step3-EF.md`、`step4-app-function-supplement.md`、`step4-decisions.md` 与远端 `docs/graphite-champagne-cockpit`（`4320b95`）逐字节一致 |
| 未使用 | 没有读取 `E:\Deepseek Workspace` 的旧副本 |

---

## 1. 结论先说

1. **用户的感受基本成立。** 全 App 没有任何一处 Compose 动画 API：`animate*AsState`、`AnimatedVisibility`、`AnimatedContent`、`Crossfade`、`animateContentSize`、`tween`、`Animatable` 在 UI 与 `MainActivity.kt` 中出现次数都是 0。所有状态变化都是「下一帧直接换成新样子」。
2. **技术上并非零反馈，但几乎看不见。** 用 `Modifier.clickable` 的按钮会带 Material3 默认涟漪，可这个涟漪的默认颜色取 `LocalContentColor`，而 `LocalContentColor` 默认是**黑色**（`ContentColor.kt`：`compositionLocalOf { Color.Black }`），按下层透明度只有 **10%**（M3 `StateTokens.PressedStateLayerOpacity = 0.1f`）。App 用 `MaterialTheme(...)` 包住了界面（`MainActivity.kt:343-359`），但没有用 `Surface`，所以没有人把 `LocalContentColor` 改成浅色。结果是：在 `#1C1E22` 面板、`#0B0B0D` 底上叠 10% 黑色，肉眼几乎看不出。本机没有 Android 环境，这一点是按库源码推断的，**建议装好环境后在真机上确认一次**。
3. **用 `pointerInput` 自己处理手势的控件连涟漪都没有**：锁车/解锁同一按钮（`CockpitScreen.kt:735`）、手刹（`:1060`）、摇杆（`:1391`）。
4. **已有的「动态」只有三类，都不是点击反馈**：
   - 解锁长按时文字变成「长按 NN%」，每 50ms 跳一次，底色从 16% 加深到 30%（`CockpitScreen.kt:626-657`、`:733`）；
   - 车模视口里按遥测做的逐帧插值、车轮转动、风扇转动、故障红闪（`Car3DViewport` `:1141-1168`、`:1207`）；
   - M3 滑条、进度条自带的内部动画（滑条按下时滑块/轨道的小变化、进度条数值变化时的过渡）。
5. **点击后的结果反馈几乎全靠文字**：按钮换字、状态条换一句话、小字状态换一行。颜色也会跟着换，但都是瞬间切换。

---

## 2. 现状逐类核对

说明：「涟漪」一栏写「默认、近乎不可见」是指第 1 节第 2 条的推断；「无」表示该控件不是 `clickable`，没有任何按下指示。

### 2.1 顶栏

| 控件 | 实现位置 | 按压反馈 | 点击后的状态变化 | 动画 |
|---|---|---|---|---|
| 安全态胶囊（已锁定 / 已解锁行驶 / 故障锁存…） | `CockpitScreen.kt:665-678`，颜色 `:582-605` | 不可点（`:581` 注释：去掉 clickable 解锁） | 状态变化时文字、描边、底色**瞬间**换色 | 无 |
| 连接·租约胶囊（点开展开详情） | `:697-703`，`HudPill` `:1080-1103` | `clickable` `:1097`，默认涟漪、近乎不可见 | 文字尾部 `▾`/`▲` 瞬间互换（`:698`）；次要详情行瞬间出现/消失（`:917`、`:978`） | 无 |
| 故障×N 胶囊 | `:704-713` | 同上 | 打开抽屉并切到维护页（`:254-257`），抽屉瞬间出现 | 无 |
| 外设抽屉 | `:722-728` | `HudPill`，默认涟漪、近乎不可见 | `if (drawerOpen)` 直接挂载/卸载 `RightControlDrawer`（`:456-457`） | 无滑入滑出 |
| **锁车 / 解锁同一按钮** | `:729-807` | `pointerInput` `:735`，**无涟漪** | 行驶中单击锁车（`:745-749`）；其余情况 1.5s 长按（`:751-798`）：文字「长按解锁」→「长按 NN%」（`:652-657`），描边/文字色变 `warn`（`:638-643`），底色 16%→30%（`:733`）。松手未满提示「解锁需长按 1.5s：松手已取消」（`:797`） | 百分比每 50ms 跳一次（`:759`、`:773`），是步进，不是补间动画；没有进度环 |
| ESTOP | `:809-820` | `clickable` `:815`，默认涟漪、近乎不可见 | 本地立即锁存，状态条出现「已发送紧急停止：需长按解锁 1.5s 才能恢复行驶」（`MainActivity.kt:436-442`） | 无按下压暗（`step2-CD.md` C5 提过「按下底色加深约 15%」，**代码里没有实现**） |

### 2.2 状态条

| 控件 | 位置 | 反馈 |
|---|---|---|
| 告警条本体 | `CockpitScreen.kt:922-975` | 按优先级换文字和颜色（`:864-914`），瞬间切换，无进出动画 |
| 立即重连 / 强制接管 / 故障明细 | `:948-974`，`HudPill` | 默认涟漪、近乎不可见；点击后只有后续状态文字变化 |
| 解锁反馈文字 | `MainActivity.kt:1290`、`:1303`、`:1319` | 「正在发送解锁脉冲...」→ 成功清空 / 「解锁未生效：原因」，瞬间换字 |

### 2.3 底栏快捷条与动作预设

| 控件 | 位置 | 按压反馈 | 选中变化 | 动画 |
|---|---|---|---|---|
| 驾驶模式 chip（普通 / 漂移正常 / Forza） | `:1494-1496`，`QuickChip` `:1519-1539` | `clickable` `:1527`，默认涟漪、近乎不可见 | 选中 = **实心 accent 底 + 深色字**（`:1526`、`:1534`）；未选中 = 8% 白底 + 灰字 | 瞬间切换 |
| 1–4 挡 | `:1503` | 同上 | 同上 | 无 |
| 左转 / 右转 / 双闪 | `:1510-1512` | 同上 | 同上 | 无 |
| 喇叭 | `:1513` | 同上 | 不保持选中（`active = false`），点完外观不变，靠车鸣笛反馈 | 无 |
| 动作预设 | `:1514` | 同上 | 打开时变实心 accent | 无 |
| 动作预设浮层 | `:445-453`、`:1541-1585` | 浮层内 `QuickChip` 与关闭「×」（`:1572`）默认涟漪 | `if (macroOpen)` 瞬间出现/消失（`:445`）；点一个动作后浮层瞬间关闭（`:450`） | 无 |
| 注意 | — | — | `QuickChip` 选中是**实心 accent**，`DrawerChip` 选中是 **accent 12% 透底 + 描边**（见 2.5），两套选中样式不一致。本步不动它，只记录 | — |

### 2.4 手刹、摇杆

| 控件 | 位置 | 反馈 |
|---|---|---|
| 按住手刹 | `CockpitScreen.kt:1048-1078` | `pointerInput` `:1060`，无涟漪。按下期间底色变 `danger`、文字变「手刹抱死中」（`:1058-1073`），松手恢复。这是按住态的即时变色，没有过渡 |
| 左右摇杆 | `:1370-1438` | 旋钮跟手移动（`:1430`），松手直接回中（`:1411-1412`），无回弹动画。`step3-EF.md` E5 已规定**不做**摇杆回中弹性 |

### 2.5 抽屉

| 控件 | 位置 | 按压反馈 | 状态变化 | 动画 |
|---|---|---|---|---|
| 抽屉三个 tab（灯效/灯语、外设/调校、维护/OTA） | `CockpitDrawer.kt:150-154` | `DrawerChip` 默认涟漪、近乎不可见 | 选中换底色/描边/字色，瞬间；切 tab 时内容瞬间替换，滚动直接跳回顶部（`:173` `scrollTo(0)`） | 无 |
| 关闭「×」 | `:156-165` | `clickable` `:160`，默认涟漪 | 抽屉瞬间消失 | 无 |
| `DrawerChip` 通用 | `:1201-1253` | `clickable` `:1236`，默认涟漪、近乎不可见 | 选中 = `accent.copy(alpha = 0.12f)` 底 + 1dp 香槟描边 + 香槟字（`:1215`、`:1220`、`:1223-1224`）；禁用 = 灰底灰字且不可点（`:1214`、`:1238-1240`） | 无颜色过渡 |
| 灯效 0..7、模拟层 L0–L7、图案、自定义颜色 | `:351-363`、`:376-386`、`:399-412` | 同上 | 选中瞬间切换 | 无 |
| 模式灯效绑定「普通 → 灯效 N」 | `:328-347` | 同上 | 点一下循环，**只换按钮上的字**（`:332-334`） | 无。这是用户说的「点一下变个字」的典型例子 |
| 应用推荐灯效 / 保存为默认灯效 | `:323-324` | 同上 | 按钮外观不变；「保存为默认灯效」后状态条出现一句提示（`MainActivity.kt:881`） | 无 |
| 10 个配色色点 × 3 行 | `:440-463` | `clickable` `:455`，默认涟漪 | 选中的色点从 14dp 变 18dp、描边加粗（`:447`、`:450-453`），**瞬间跳变** | 无 |
| 尾灯 4×18 手绘格 | `:491-501` | `clickable` `:499` | 格子亮/灭瞬间切换 | 无 |
| 灯语预设、下发手绘灯语 / 关闭灯语 | `:470-474`、`:505-512` | 同上 | 选中瞬间切换 | 无 |
| 喇叭四键、导入 .mid、试听、停止、预设、钢琴条、下发、中止 | `:683-703`、`:729-734`、`:741-751`、`:764-772` | 同上 | 「导入 .mid」忙时文字变「解析中…」（`:690`）；结果写到 `seqFeedback` 小字，成功绿/失败红（`:785-791`） | 无 |
| 歌单：存到槽位 / 播放 / 删除 / 刷新列表 | `:814-844` | 同上 | 「已提交…等待车端确认」→ 车端 ack 后覆盖为「已保存到槽位…」（`:618-631`、`:827-831`）；状态小字 `:854-860` | 无 |
| 滑条：亮度、自定义速度、风扇、TSM、扭矩 | `:391-395`、`:414-419`、`:864-887`，`ThrottledSlider` `:1264-1301` | M3 `Slider` 自带按下反馈 | 标题数字随值变（如「亮度: N / 255」`:389`） | 只有 M3 自带的滑块反馈，没有自定义 |

### 2.6 维护段：二次确认与进度

| 控件 | 位置 | 现状 |
|---|---|---|
| 提交新凭据（两段式，3 秒超时） | `CockpitDrawer.kt:982-1011` | 第一次点后文字变成「⚠ 再点一次确认写入（PIN/AP 将立即变更）」，并用 `active = true` 显示成**选中样式**（accent 12% 底 + 香槟描边），不是危险色；`credHint` 换一句说明（`:993`）；3 秒不确认自动退回（`:1003-1011`）。全部瞬间切换，没有倒计时显示 |
| 刷写已缓存固件（两段式，5 秒超时） | `:1111-1137` | 同上，确认态文字「⚠ 再点一次确认刷写（写入后不可回退）」，同样用选中样式；不可刷的分支禁用并换文字（`:1112-1118`） |
| 开始刷写本地固件（两段式，5 秒超时） | `:1157-1183` | 同上 |
| 检查更新 / 下载并安装 APK / 缓存固件 | `:1038`、`:1074-1075` | 点击后按钮外观不变；`appUpdateStatusText` 换字（如「正在检查双源更新清单…」`MainActivity.kt:993`），APK 最后拉起系统安装界面（`AppUpdateManager.kt:656`） |
| App 更新进度条 | `:1082-1084` | `appUpdateProgressPct > 0` 时**瞬间出现** `LinearProgressIndicator`；数值变化由 M3 自带过渡 |
| OTA 进度条 | `:1184-1186` | 同上；OTA 进度是 10 → 45 → 100 三档跳（`MainActivity.kt:944`、`:964`、`:977`），失败归 0（`:958`、`:980`） |
| 状态小字 | `:1085`、`:1187` | 固定 `textMuted` 灰色，成功和失败同色，只靠文字区分 |

### 2.7 对「点击按钮然后按钮变个字就结束」的核对

- 成立的部分：模式灯效绑定、镜像开关、源地址、导入 .mid、二次确认按钮，点击后确实主要是按钮文字变化；其他按钮点击后多半是选中色瞬间切换，或旁边的小字/状态条换一句话。
- 需要补充的部分：`clickable` 按钮理论上有默认涟漪，但颜色是黑色、透明度 10%，在石墨深底上看不见；长按解锁有百分比步进；车模有遥测动画。**没有任何过渡动画、按压缩放或可见的按下高亮。**

---

## 3. `step3-EF.md` 已规定的动效，以及没覆盖的部分

| step3 条目 | 已规定 | 是否覆盖普通按钮点击反馈 |
|---|---|---|
| E1 解锁环（`:65-82`） | 长按 1.5s 进度环，唯一发光；进度按真实时间线性；松手不补满；故障/ESTOP 后仍长按 | 只覆盖解锁长按。行驶中单击锁车不画环 |
| E2 状态切换（`:86-98`） | 安全态胶囊颜色 180ms；锁/解锁按钮颜色 120ms；链路/电池/故障 pill 150ms；ESTOP 按下可用 80ms 压暗 | 只覆盖顶栏这几处的**状态颜色**过渡，没有规定按下瞬间的反馈 |
| E3 抽屉滑入（`:102-113`） | 进入 220ms 右滑 + 淡入，退出 180ms；内部切段淡入 120ms | 覆盖抽屉开闭，不覆盖抽屉里的按钮 |
| E4 移除动画退化（`:117-125`） | 装饰动画跟随系统动画缩放；解锁 1500ms 用真实时间 | — |
| E5 明确不做（`:129-134`） | 不做摇杆回中弹性、不做底栏 chip 弹跳、取消滑条光晕（改为无发光的按下放大 1–2dp 或仅变色） | 「不做弹跳」不等于「不做按下反馈」，但本稿建议遵守：底栏 chip 不加缩放弹跳 |
| step2-CD C5 ESTOP 四态 | 按下时底色加深约 15% | 规格有，代码未实现 |
| step2-CD C14/C16 二次确认 | 确认态改为 `danger` 描边 + 16% 底 + `danger` 字 | 规格有，代码仍显示为选中样式 |

**没覆盖的**：普通按钮/chip/pill 的按下反馈、选中态颜色过渡、二次确认进入/退出确认态的过渡与超时提示、进行中/成功/失败的过渡、状态条与详情行的进出、动作预设浮层的进出、色点选中的尺寸过渡。

---

## 4. 成熟做法对照

### 4.1 Jetpack Compose 官方能力（全部是 Compose 自带，不需要第三方库）

| 能力 | 用途 | 来源 |
|---|---|---|
| `Modifier.clickable` 默认指示 + `ripple(color = …)` | 按下涟漪。默认颜色取 `LocalContentColor`，按下层 10%。可显式传浅色/香槟色涟漪 | https://developer.android.com/reference/kotlin/androidx/compose/foundation/clickable.modifier ；https://kotlinlang.org/api/compose-multiplatform/material3/androidx.compose.material3/ripple.html |
| `MutableInteractionSource` + `collectIsPressedAsState()` | 读取「正在按下」，自己画按下态（压暗、缩放、描边加亮） | https://developer.android.com/develop/ui/compose/touch-input/user-interactions/handling-interactions |
| `animateColorAsState` | 选中/状态颜色过渡 | https://developer.android.com/reference/kotlin/androidx/compose/animation/animateColorAsState.composable |
| `animateFloatAsState` / `animateDpAsState` | 按压缩放、色点尺寸、进度条数值过渡 | https://developer.android.com/reference/kotlin/androidx/compose/animation/core/animateFloatAsState.composable ；https://developer.android.com/develop/ui/compose/animation/value-based |
| `AnimatedVisibility` | 抽屉、浮层、详情行、进度条、确认提示的进出 | https://developer.android.com/develop/ui/compose/animation/composables-modifiers |
| `AnimatedContent` | 按钮文字在几种状态之间切换（如「提交」→「⚠ 再点一次确认…」） | 同上 |
| `animateContentSize` | 确认文案换成两行后高度平滑变化 | 同上 |
| Material 3 状态层 | 按下 = 内容色 10% 的半透明覆盖层 | https://m3.material.io/foundations/interaction/states/state-layers |

依赖说明：`app/build.gradle.kts` 目前没有显式写 `androidx.compose.animation`。查了 BOM `2025.02.00` 对应的 material3 `1.3.1` 发布元数据：`animation-core` 只在 **runtime** 变体里，**不在 api/compile 变体里**；`AnimatedVisibility` / `AnimatedContent` / `animateContentSize` 属于 `animation` 模块。因此编译期能否直接 import 这些 API **不确定**。若不能，需要在 `app/build.gradle.kts` 加一行 `implementation("androidx.compose.animation:animation")`（版本由现有 BOM 管）。这是 AndroidX 官方 Compose 组件，不是第三方库，但仍是一次构建脚本改动，**需用户同意后再做**。不需要字体、图片或网络资源。

### 4.2 GitHub 上的座舱 / 地面站 / 遥控做法

| 项目 | 做法 | 可借鉴 | 不照搬的地方 | 来源 |
|---|---|---|---|---|
| QGroundControl `QGCDelayButton`（PR #13420，2025-09 合并） | 「按住确认」按钮：按住时按钮里有一个随 `progress` 横向移动的指示；**提前松手**后按钮文字临时变成「Hold to Confirm」提示 3 秒；按下时描边变强调色 | 提前松手给明确提示（本车已有「松手已取消」文字，可加视觉）；按下描边高亮 | 它用于切飞行模式，500ms；本车解锁固定 1.5s，不改时长 | https://github.com/mavlink/qgroundcontrol/blob/master/src/QmlControls/QGCDelayButton.qml ；https://github.com/mavlink/qgroundcontrol/pull/13420 |
| QGroundControl `SliderSwitch` | 滑动确认，或按住空格 1500ms 让滑块走完；中途松开复位 | 「确认需要持续动作 + 可见进度」的思路 | 本车解锁已定为长按，不改成滑动；滑动在颠簸时更容易误触 | https://github.com/mavlink/qgroundcontrol/blob/master/src/QmlControls/SliderSwitch.qml |
| QGroundControl 飞行状态指示 | 用绿 / 黄 / 红底色区分 Ready / 警告 / Not Ready，点开看原因 | 状态用颜色分层、原因可查 | — | https://docs.qgroundcontrol.com/master/en/qgc-user-guide/fly_view/fly_view_toolbar.html |
| ADOS Android GCS（Compose 无人机地面站）`AlertCard.pressScale` | `collectIsPressedAsState()` + `animateFloatAsState(按下 0.97f, tween(120))`，按下轻微缩小 | 通用按压缩放做法，120ms | 底栏 chip 按 E5 不弹跳，可不缩放只做颜色 | https://github.com/altnautica/ADOSAndroidGCS/blob/main/feature/cockpit/src/main/kotlin/com/altnautica/gcs/feature/cockpit/chrome/AlertCard.kt |
| ADOS `GuardedButton` | 危险命令两步：第一下进入红色「警戒」态（边框用 `animateColorAsState` 过渡到错误色，3 秒窗口），警戒期间**按住 1500ms** 才执行 | 二次确认态用危险色过渡，和 step2-CD 的 danger 确认态一致 | 本车改密/OTA 现在是「再点一次」，保持两段式点击即可，不必改成长按；**解锁本身已经是长按** | https://github.com/altnautica/ADOSAndroidGCS/blob/main/core/designsystem/src/main/kotlin/com/altnautica/gcs/core/designsystem/component/GuardedButton.kt |
| ADOS `HoldToConfirmButton` | 按钮内一个圆形进度圈随按住时间线性增长 | 与 step3 E1 解锁环同一思路 | 它提前松手会把进度清零；本车规定松手保留进度，**不能照搬清零** | https://github.com/altnautica/ADOSAndroidGCS/blob/main/core/designsystem/src/main/kotlin/com/altnautica/gcs/core/designsystem/component/ConfirmControls.kt |
| juar4m（Compose 遥控车） | 按键带振动反馈；README 写明 | 触觉反馈可作为可选项 | 需要在关键动作上谨慎使用，避免和安全提示混淆 | https://github.com/1rens1/juar4m |

---

## 5. 适合这台车的建议（建议 ≠ 现状）

通用原则：
- 只用低饱和香槟金、石墨灰和已有状态色，**不加霓虹，不加新的发光**；发光仍只留给解锁环。
- 装饰性过渡 80–220ms，跟随系统「移除动画」设置；解锁 1.5s、确认超时 3s/5s 用真实时间。
- 动画只改变外观，**不延迟任何指令发送**，尤其是 ESTOP。
- 不改触控尺寸：普通 ≥48dp，关键 ≥56dp；确认按钮允许换两行增高。
- 摇杆保持 `RoundedCornerShape(10.dp)`，不加回中弹性。
- `DrawerChip` 选中底色保持 `accent` 12% 透底 + 香槟描边 + 香槟字。
- 维护段不拆；10 个色点两排、每排 5 个、热区 ≥48dp。

### 5.1 建议清单

| # | 建议 | 适用控件 | 现状 | 建议做法 | 优先级 |
|---|---|---|---|---|---|
| S1 | **可见的按下反馈** | `HudPill`、`QuickChip`、`DrawerChip`、关闭「×」、抽屉 tab、状态条按钮、动作预设项 | 默认黑色 10% 涟漪，深底上几乎看不见；锁车/解锁按钮、手刹无涟漪 | 在 `MaterialTheme` 内用 `CompositionLocalProvider(LocalContentColor provides palette.textPrimary)`，或给 `clickable` 显式传 `ripple(color = palette.textPrimary)` / `ripple(color = palette.accent)`，让按下出现一层可见的浅色/香槟色覆盖。ESTOP 可按 step2-CD C5 在按下时底色加深约 15%。底栏 chip 不加缩放（E5）；其他按钮如需缩放，最多 0.97、120ms，可不做 | **高** |
| S2 | **选中态颜色过渡** | `QuickChip`、`DrawerChip`、tab、灯效、挡位、转向/双闪、模拟层 | 选中瞬间换色 | 底色、描边、字色用 `animateColorAsState` 120–150ms `FastOutSlowInEasing`。只改过渡，不改选中样式本身 | **高** |
| S3 | **二次确认的状态变化** | 提交新凭据、刷写已缓存固件、开始刷写本地固件 | 确认态用 `active = true` 显示为选中样式，瞬间换字；超时退回也是瞬间 | 确认态改为 step2-CD 已定的 `danger` 描边 + 16% 底 + `danger` 字，进入/退出用 `animateColorAsState` 150ms；文字用 `AnimatedContent` 淡入淡出约 120ms；换成两行时用 `animateContentSize`。可在按钮底边加一条**不发光**的细线，在 3s/5s 内从满到空，表示剩余确认时间（细线用真实时间，不受动画缩放影响）。保持「再点一次」两段式和现有超时，两条 OTA 确认态继续分开 | **高** |
| S4 | **进行中 / 成功 / 失败反馈** | 检查更新、下载并安装 APK、缓存固件、两条 OTA、导入 .mid、存到槽位 | 按钮外观基本不变；进度条瞬间出现；状态小字固定灰色；「解析中…」只换字 | 进行中：触发按钮文字前加一个小的 M3 `CircularProgressIndicator`（12–14dp，香槟或灰色描边，不发光），或按钮描边变为 `warn`；进度条用 `AnimatedVisibility` 展开/收起约 150ms，OTA 10→45→100 的跳档用 `animateFloatAsState` 平滑。成功：状态小字变 `ok` 并用颜色过渡；失败：变 `danger`。OTA/更新状态小字目前固定 `textMuted`，可按成功/失败上色。按钮在进行中可临时禁用，防止重复点击（需确认不会影响取消流程） | 中高 |
| S5 | **解锁环 + 锁车/解锁按钮的按下反馈** | 锁车/解锁同一按钮 | 长按时文字百分比步进、底色加深；无环；无按下反馈 | 按 step3 E1 新增解锁环（唯一发光），进度仍取真实 `elapsed / 1500`，保留松手续接，不补满。按下开始长按时可加一层很轻的描边加亮（不发光）。**行驶中单击锁车**保持单击。**故障 / ESTOP 后仍必须长按 1.5s**，任何反馈都不能让它变成单击恢复 | 中高 |
| S6 | **面板与提示的进出** | 抽屉、动作预设浮层、状态条、次要详情行 | 瞬间出现/消失 | 抽屉按 step3 E3 滑入 220ms / 滑出 180ms；动作预设浮层淡入 + 轻微上移约 150ms；状态条与详情行用 `AnimatedVisibility(expandVertically + fadeIn)` 约 150–200ms。保持抽屉顶部 72dp 让位，ESTOP 始终可点 | 中 |
| S7 | **色点选中过渡** | 10 个配色色点 × 3 行 | 选中从 14dp 跳到 18dp | 尺寸用 `animateDpAsState` 120ms；按已定决定改成两排每排 5 个、热区 ≥48dp 时一起做。视觉尺寸可变，热区不随动画缩小 | 低 |
| S8 | **模式灯效绑定的循环反馈** | 「普通 → 灯效 N」等 | 只换字 | 文字变化用 `AnimatedContent` 上下轻推约 120ms，或描边短暂加亮一次，让用户知道点到了 | 低 |
| S9 | **触觉反馈（可选）** | ESTOP、解锁满 1.5s、二次确认执行 | 无 | 可用 Compose `LocalHapticFeedback`，不需要新依赖、不需要权限。默认建议不做，除非用户想要 | 低 |

### 5.2 明确不做

- 不做单击解锁；不做故障或 ESTOP 后单击恢复行驶；不用任何动画缩短、跳过或代替 1.5s 长按。
- 不给解锁环以外的元素加发光；不用霓虹色。
- 不做底栏 chip 弹跳、不做摇杆回中弹性（step3 E5）。
- 不把解锁改成滑动确认。
- 强制接管不加二次确认（`step4-decisions.md` 记录为维持现状）。
- 不改 36 字节 UDP，不加第三方依赖、网络图片、字体文件。

### 5.3 建议落地顺序（只排序，不动手）

1. S1 可见按下反馈（改动小，直接回应用户「点了没反应」的感受）。
2. S2 选中过渡。
3. S3 二次确认状态变化 + danger 确认态。
4. S5 解锁环（step3 E1 已有规格）。
5. S4 进行中/成功/失败反馈。
6. S6 面板进出（step3 E3），之后再做 S7、S8。

---

## 6. 需要用户决定的点

1. 按下反馈用「浅色涟漪」还是「按下整体提亮/压暗」？建议先用浅色涟漪，最省改动。
2. 是否允许在 `app/build.gradle.kts` 显式加入 `androidx.compose.animation:animation`（若编译期拿不到这些 API）？
3. 二次确认是否加「剩余确认时间」细线？
4. 是否需要触觉反馈？
5. `QuickChip` 选中是实心 accent，`DrawerChip` 选中是 12% 透底，两者是否统一？（本步只记录，不建议擅自改）

---

## 7. 本稿边界

- 只读调研。没有修改 `/workspace/esp32s3_car_fw_v1.6` 中任何文件，没有 commit / push / tag。
- 「黑色涟漪几乎看不见」是根据 Material3 1.3.1 与 material 库源码推断，未在真机或模拟器上截图确认（本机没有 Java / Android SDK）。
- 外部项目的做法只作参考，本车的安全规则（显式长按 1.5s 解锁、故障后不单击恢复）优先。
