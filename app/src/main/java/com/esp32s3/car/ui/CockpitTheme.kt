package com.esp32s3.car.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
    val cornerRadius: Dp,
    val isArcade: Boolean
)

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
        textMuted = Color(0xFF8C8A85),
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
        textMuted = Color(0xFF8C8A85),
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

