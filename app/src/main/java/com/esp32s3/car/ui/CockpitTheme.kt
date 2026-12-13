package com.esp32s3.car.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 定稿双主题视觉系统：
 * - 麦轮模式：实体金属机械 + 青色 (#00E1FF)
 * - 漂移模式：街机硬核潮玩 + 白黄 (#FFFFFF / #FFD600)
 */
data class CockpitPalette(
    val bgTop: Color,
    val bgBottom: Color,
    val panelBg: Color,
    val panelBorder: Color,
    // 强调边框：只给需要"视觉锚点"的少量元素（摇杆环、视口外框）。
    // 与 panelBorder 分开的原因：漂移主题曾用纯白 panelBorder，导致每一处普通边框
    // 都是 21:1 对比度，边框抢主体；现在 panelBorder 降到约 40% 白，强调元素才用本字段。
    val panelBorderStrong: Color,
    val accent: Color,
    // T-003：用户主动锁车后的「已锁定」安全态色（钢蓝）。与 accent 分开，
    // 因为它既不是按键强调色、也不该和故障红/警告琥珀抢注意力。
    val lockedState: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val ok: Color,
    val warn: Color,
    val danger: Color,
    // ---- T-003 第 2 批（石墨香槟定稿）新增 token ----
    // 取值与设计稿 demo 的 CSS 变量一一对应（--accentSoft / --chipIdle / --disabled /
    // --previewWell / --previewCellOff / 面板 elevated 底 / 投影 / 强调底上的字）。
    // [D-006] ESTOP 白字红底：原 #FF2A4B 上白字仅 3.69:1，填充改用 #C43439
    //（白字 5.03:1）。danger 仍用于文字/描边和故障色，不参与大块填充。
    val dangerSolid: Color = Color(0xFFC43439),
    val accentSoft: Color = Color(0x24C6B89A),
    val disabled: Color = Color(0xFF5C5852),
    // [B-021] 暗底上纯黑投影不可见（#000000@40% 叠在 #0B0B0D 上差 0.1:1）。
    // 浮层高度改用「比 panelBorder 更亮一圈的中性描边 + 极淡外发光」表达，
    // shadow 保留给将来的浅色主题，不再作为暗色主题的层次手段。
    val shadow: Color = Color(0x66000000),
    // 浮层（抽屉 / 动作预设 / 菜单）专用描边：比 panelBorder(12% 白) 亮，弱于 accent 米金，
    // 让"悬浮"在近黑底上有可辨认的边界。
    // 评审实测 0x40 白对页面底仅 2.16:1，达不到非文本边界 3:1；改成 62% 香槟描边后
    // 对页面底 4.38:1、对浮层填充 3.77:1，同时和红色告警条拉开语义（香槟=可交互浮层）。
    val panelEdgeFloating: Color = Color(0x9EC6B89A),
    // [B-019] 原 #202227 与 panelBg #1C1E22 只差 1.05:1，抽屉/告警条/底栏浮在主面板上
    // 几乎看不出层次（评审实测值）。抬到 #262A31 后 1.16:1，仍保持"近黑分层"不跳。
    val panelBgElevated: Color = Color(0xFF262A31),
    val onAccent: Color = Color(0xFF14120E),
    // [B-020] 0x14 白叠在 elevated 底上只有 4.48:1（差 0.02 不达标），降到 0x10：
    // chip 叠 elevated 后 textMuted 4.74:1、textPrimary 9.56:1。
    val chipIdleBg: Color = Color(0x10FFFFFF),
    val previewWell: Color = Color(0xFF101114),
    val previewCellOff: Color = Color(0xFF2A2C30),
    val cornerRadius: Dp,
    val isArcade: Boolean
)

/**
 * 间距 / 线宽 / 字阶。只收「跨组件反复出现的同一数字」，
 * 各组件内部的一次性数值仍就近写，避免为了统一把布局改薄。
 */
object CockpitTokens {
    val hairline = 1.dp
    val strokeEmphasis = 1.5.dp
    val spaceXs = 4.dp
    val spaceSm = 8.dp
    val spaceMd = 12.dp
    val typeCaption = 10.sp
    val typeBody = 12.sp
    val typeHud = 14.sp
    val typeCritical = 15.sp
}

/**
 * T-001「每灯效独立配色面板」的尺寸 token。
 *
 * 为什么单列一组：这套面板有三层嵌套（槽行 → 色板网格 → 饱和/明度双滑条），
 * 全部挤在抽屉卡片 168dp 内容宽里，任何一处手写 dp 都会在别的形态下把行撑破。
 * 集中在这里，调一处就能整体收放；色值仍走 [CockpitPalette]，不在此处新增颜色。
 *
 * - rowMinHeight：一个颜色槽行的最小高（含可点区域，≥ [MinTouchTarget]）
 * - swatchCell：色板单个点击格；点 34dp、可见圆点 17dp，两者分开是为了
 *   「触摸目标够大、视觉不臃肿」（与灯效行三色点的做法一致）
 * - swatchDot：色板可见圆点直径
 * - slotChip：槽行右侧当前颜色方块边长
 * - sliderHeight：饱和/明度滑条的拇指轨道高度，车载颠簸下要明显大于 4dp
 * - labelWidth：槽行左侧文字列宽（「背景」「主色」「副色」三个词等宽对齐）
 * - expandIndent：展开区相对槽行文字列的左缩进
 */
object LightPaletteTokens {
    val rowMinHeight = MinTouchTarget
    val swatchCell = 34.dp
    val swatchDot = 17.dp
    val slotChip = 20.dp
    val sliderHeight = 24.dp
    val labelWidth = 40.dp
    val expandIndent = 4.dp
    val badgeWidth = 18.dp
    val swatchRing = 2.dp
}

/**
 * 灯光语义色：与灯的「含义」绑定，不跟主题变。
 * 故障红/刹车红即使换成香槟皮肤也必须保持红，否则安全语义丢失。
 */
object LightingStateColors {
    val brake = Color(0xFFFF1E2D)
    val handbrake = Color(0xFFD4893A)
    val turn = Color(0xFFFF8A00)
    val reverse = Color(0xFFD2F0FF)
    val slip = Color(0xFFFF6E24)
    val fault = Color(0xFFFF2A4B)
    val locked = Color(0xFF6E8BA8)
    val lowBattery = Color(0xFFFF4D5E)
}

/**
 * 灯光自定义色板的 10 个预设色点（设计决定：每排 5 个，排两排）。
 * 顺序即视觉顺序，改顺序等于改用户肌肉记忆，不要随意重排。
 *
 * T-001 起面板改用 [PaletteSwatchHexes]（16 色，多 6 个暗底/香槟系），
 * 本表保留给旧调用点与「每排 5 个」的既有布局，不再扩展。
 */
val LightSwatchHexes = listOf(
    "#00D4FF", "#0066FF", "#22C8FF", "#00DC78", "#FF4600",
    "#FF0008", "#EC00B2", "#9A5CFF", "#FFD600", "#FFFFFF"
)

/** 同一份色板的 Color 形式（真源是 [LightSwatchHexes]，协议下发用 Hex） */
val LightSwatches = LightSwatchHexes.map { Color(android.graphics.Color.parseColor(it)) }

object CockpitThemes {
    val MecanumTactileCyan = CockpitPalette(
        bgTop = Color(0xFF0B0B0D),
        bgBottom = Color(0xFF141416),
        panelBg = Color(0xFF1C1E22),
        panelBorder = Color(0x1FFFFFFF),
        panelBorderStrong = Color(0x8CC6B89A),
        accent = Color(0xFFC6B89A),
        lockedState = Color(0xFF6E8BA8),
        textPrimary = Color(0xFFE9E6DF),
        // [B-020] #8C8A85 在 elevated 底上只有 4.18:1，低于 AA 4.5:1；提亮到 #A7A39A
    textMuted = Color(0xFFA7A39A),
        ok = Color(0xFF2EE59D),
        warn = Color(0xFFE0A256),
        danger = Color(0xFFFF2A4B),
        cornerRadius = 8.dp,
        isArcade = false
    )

    val DriftArcadeWhiteYellow = CockpitPalette(
        bgTop = Color(0xFF0B0B0D),
        bgBottom = Color(0xFF141416),
        panelBg = Color(0xFF1C1E22),
        panelBorder = Color(0x1FFFFFFF),
        panelBorderStrong = Color(0x8CC6B89A),
        accent = Color(0xFFC6B89A),
        lockedState = Color(0xFF6E8BA8),
        textPrimary = Color(0xFFE9E6DF),
        // [B-020] #8C8A85 在 elevated 底上只有 4.18:1，低于 AA 4.5:1；提亮到 #A7A39A
    textMuted = Color(0xFFA7A39A),
        ok = Color(0xFF2EE59D),
        warn = Color(0xFFE0A256),
        danger = Color(0xFFFF2A4B),
        cornerRadius = 8.dp,
        isArcade = true
    )
}

enum class CockpitFormFactor {
    ULTRA_WIDE_PHONE, // w/h >= 1.75 (20:9 / 19.5:9)
    WIDE_TABLET,      // 1.35 <= w/h < 1.75 (16:10 / 4:3)
    SQUARE_FOLDABLE   // w/h < 1.35 (1:1 / 竖屏分屏)
}

fun classifyFormFactor(widthDp: Float, heightDp: Float): CockpitFormFactor {
    val ratio = if (heightDp > 0f) widthDp / heightDp else 2f
    return when {
        ratio >= 1.75f -> CockpitFormFactor.ULTRA_WIDE_PHONE
        ratio >= 1.35f -> CockpitFormFactor.WIDE_TABLET
        else -> CockpitFormFactor.SQUARE_FOLDABLE
    }
}

/**
 * [T-008] 带迟滞的形态判定。
 *
 * 分屏拖动、折叠屏换姿态时宽高比会贴着 1.35 / 1.75 来回抖，直接用 [classifyFormFactor]
 * 会让整棵界面在两种形态间闪跳（字号系数、摇杆尺寸、抽屉宽度一起变）。
 * 这里每个阈值给 ±0.03 回落带：只有明确越界才换形态，落在带内维持上一次结果。
 */
fun classifyFormFactorStable(
    widthDp: Float,
    heightDp: Float,
    previous: CockpitFormFactor,
): CockpitFormFactor {
    val ratio = if (heightDp > 0f) widthDp / heightDp else 2f
    val band = 0.03f
    val wideEdge = 1.75f
    val tabletEdge = 1.35f
    return when (previous) {
        CockpitFormFactor.ULTRA_WIDE_PHONE -> when {
            ratio >= wideEdge - band -> CockpitFormFactor.ULTRA_WIDE_PHONE
            ratio >= tabletEdge - band -> CockpitFormFactor.WIDE_TABLET
            else -> CockpitFormFactor.SQUARE_FOLDABLE
        }
        CockpitFormFactor.WIDE_TABLET -> when {
            ratio >= wideEdge + band -> CockpitFormFactor.ULTRA_WIDE_PHONE
            ratio >= tabletEdge - band -> CockpitFormFactor.WIDE_TABLET
            else -> CockpitFormFactor.SQUARE_FOLDABLE
        }
        CockpitFormFactor.SQUARE_FOLDABLE -> when {
            ratio >= wideEdge + band -> CockpitFormFactor.ULTRA_WIDE_PHONE
            ratio >= tabletEdge + band -> CockpitFormFactor.WIDE_TABLET
            else -> CockpitFormFactor.SQUARE_FOLDABLE
        }
    }
}

/**
 * 最小可点触尺寸（Android 无障碍基线 48dp）。
 * 座舱里大量元素是自绘 Box 而不是 Button，Compose 不会替它们兜底触摸区，
 * 所以统一收口到这里，避免各处再写 40/44/48 三种数字。
 */
val MinTouchTarget = 48.dp

/**
 * 车载场景下的"关键操作"最小尺寸：解锁 / ESTOP / 重连这类按下就会改变车辆状态的按钮，
 * 需要明显大于 48dp，才能在颠簸、戴手套、余光操作时按准。
 */
val MinCriticalTouchTarget = 56.dp

/**
 * 顶栏（TopHudBar）的实际占高预留。
 *
 * 抽屉与抽屉遮罩都从这条线以下开始，保证「遥测 / 等遥测 / 外设抽屉 / ESTOP」在任何
 * 屏幕形态、任何抽屉状态下都可见可点。56dp 的 ESTOP + 上下 6dp 内距 + 系统状态栏
 * 实测约 64~68dp，取 72dp 留 4dp 余量，不随屏幕高度变化（旧实现按 12% 屏高让位，
 * 小屏/分屏时不够）。
 */
val TopHudBarReserve = 72.dp

/**
 * 按形态给出字号放大系数。
 *
 * 原来全站字号是绝对 sp（9–14sp），在 1456dp 宽的平板上与手机一模一样小。
 * 这里不改各处的 sp 字面量（改动面太大且容易漏），而是在根布局约束 LocalDensity 的 fontScale，
 * 一次性把整棵树放大；用户系统字号也会叠加，但用 minOf 封顶 1.6 防止撑破布局。
 */
fun fontScaleFor(form: CockpitFormFactor): Float = when (form) {
    CockpitFormFactor.ULTRA_WIDE_PHONE -> 1f
    CockpitFormFactor.WIDE_TABLET -> 1.25f
    CockpitFormFactor.SQUARE_FOLDABLE -> 1.1f
}

