package com.esp32s3.car.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 驾驶舱调色板（Neo-Tokyo Mecha 暗钛金属 + 可换强调色 + 永久锁定安全语义色）。
 * 保留既有字段名以保证所有子组件与单测零破坏兼容。
 */
data class CockpitPalette(
    val bgTop: Color,
    val bgBottom: Color,
    val panelBg: Color,
    val panelBorder: Color,
    val panelBorderStrong: Color,
    val accent: Color,
    val lockedState: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val ok: Color,
    val warn: Color,
    val danger: Color,
    val dangerSolid: Color = MechaSafetyColors.Estop,
    val accentSoft: Color = Color(0x24C6FF00),
    val accent2: Color = MechaPalettes.Acid.accent2,
    val disabled: Color = MechaSurfaces.TextMuted,
    val shadow: Color = Color(0x7A000000),
    val panelEdgeFloating: Color = Color(0xA6C6FF00),
    val panelBgElevated: Color = MechaSurfaces.Elevated,
    val onAccent: Color = MechaPalettes.Acid.onAccent,
    val chipIdleBg: Color = Color(0x12FFFFFF),
    val previewWell: Color = MechaSurfaces.Well,
    val previewCellOff: Color = Color(0xFF1D232D),
    val cornerRadius: Dp,
    val isArcade: Boolean,
)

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
 * T-001「每灯效独立配色面板」尺寸 token（保持与 LightPaletteEditor / 单测兼容）。
 */
object LightPaletteTokens {
    val rowMinHeight = MinTouchTarget
    val swatchCell = 36.dp
    val swatchDot = 18.dp
    val slotChip = 20.dp
    val labelWidth = 40.dp
    val expandIndent = 4.dp
    val badgeWidth = 18.dp
    val swatchRing = 2.dp
}

/**
 * 灯光语义色：永久锁定，严禁被换肤或车灯联动覆盖。
 */
object LightingStateColors {
    val brake = Color(0xFFFF1E2D)
    val handbrake = Color(0xFFD4893A)
    val turn = Color(0xFFFF8A00)
    val reverse = Color(0xFFD2F0FF)
    val slip = Color(0xFFFF6E24)
    val fault = MechaSafetyColors.Danger
    val locked = MechaSafetyColors.Locked
    val lowBattery = Color(0xFFFF4D5E)
}

val LightSwatchHexes = listOf(
    "#00D4FF", "#0066FF", "#22C8FF", "#00DC78", "#FF4600",
    "#FF0008", "#EC00B2", "#9A5CFF", "#FFD600", "#FFFFFF"
)

val LightSwatches = LightSwatchHexes.map { Color(android.graphics.Color.parseColor(it)) }

object CockpitThemes {
    fun fromMecha(accentPalette: MechaAccentPalette, isArcade: Boolean = true): CockpitPalette {
        val acc = accentPalette.accent
        return CockpitPalette(
            bgTop = MechaSurfaces.BgBase,
            bgBottom = Color(0xFF0A0D12),
            panelBg = MechaSurfaces.Panel,
            panelBorder = MechaSurfaces.BorderDim,
            panelBorderStrong = acc.copy(alpha = 0.62f),
            accent = acc,
            accent2 = accentPalette.accent2,
            lockedState = MechaSafetyColors.Locked,
            textPrimary = MechaSurfaces.TextMain,
            textMuted = MechaSurfaces.TextSub,
            ok = MechaSafetyColors.Ok,
            warn = MechaSafetyColors.Warn,
            danger = MechaSafetyColors.Danger,
            dangerSolid = MechaSafetyColors.Estop,
            accentSoft = acc.copy(alpha = 0.16f),
            disabled = MechaSurfaces.TextMuted,
            shadow = Color(0x7A000000),
            panelEdgeFloating = acc.copy(alpha = 0.65f),
            panelBgElevated = MechaSurfaces.Elevated,
            onAccent = accentPalette.onAccent,
            chipIdleBg = Color(0x14FFFFFF),
            previewWell = MechaSurfaces.Well,
            previewCellOff = Color(0xFF1D232D),
            cornerRadius = 6.dp,
            isArcade = isArcade,
        )
    }

    val MecanumTactileCyan = fromMecha(MechaPalettes.Acid, isArcade = false)
    val DriftArcadeWhiteYellow = fromMecha(MechaPalettes.Acid, isArcade = true)
}

/**
 * 双端 + 折叠屏三形态（按真实 dp 宽高分级，消除纯宽高比误判 4:3 平板的问题）。
 * - ULTRA_WIDE_PHONE : 横屏手机（heightDp < 500dp，含超宽 20:9 手机）
 * - WIDE_TABLET      : 横屏平板（widthDp >= 840dp && heightDp >= 500dp，含 4:3 与 16:10 平板）
 * - SQUARE_FOLDABLE  : 折叠屏/分屏兜底（其余所有高屏窗口，无任何空白区间）
 */
enum class CockpitFormFactor {
    ULTRA_WIDE_PHONE,
    WIDE_TABLET,
    SQUARE_FOLDABLE,
}

private const val PHONE_HEIGHT_CUTOFF_DP = 500f
private const val TABLET_WIDTH_CUTOFF_DP = 840f
private const val HYSTERESIS_DP = 16f

fun classifyFormFactor(widthDp: Float, heightDp: Float): CockpitFormFactor = when {
    heightDp < PHONE_HEIGHT_CUTOFF_DP -> CockpitFormFactor.ULTRA_WIDE_PHONE
    widthDp >= TABLET_WIDTH_CUTOFF_DP -> CockpitFormFactor.WIDE_TABLET
    else -> CockpitFormFactor.SQUARE_FOLDABLE
}

/**
 * 带 ±16dp 迟滞的全覆盖三形态判定（任意 (widthDp, heightDp) 均有确定归属，零空白区间）。
 */
fun classifyFormFactorStable(
    widthDp: Float,
    heightDp: Float,
    previous: CockpitFormFactor,
): CockpitFormFactor = when (previous) {
    CockpitFormFactor.ULTRA_WIDE_PHONE -> when {
        heightDp < PHONE_HEIGHT_CUTOFF_DP + HYSTERESIS_DP -> CockpitFormFactor.ULTRA_WIDE_PHONE
        widthDp >= TABLET_WIDTH_CUTOFF_DP -> CockpitFormFactor.WIDE_TABLET
        else -> CockpitFormFactor.SQUARE_FOLDABLE
    }
    CockpitFormFactor.WIDE_TABLET -> when {
        heightDp < PHONE_HEIGHT_CUTOFF_DP - HYSTERESIS_DP -> CockpitFormFactor.ULTRA_WIDE_PHONE
        widthDp >= TABLET_WIDTH_CUTOFF_DP - HYSTERESIS_DP -> CockpitFormFactor.WIDE_TABLET
        else -> CockpitFormFactor.SQUARE_FOLDABLE
    }
    CockpitFormFactor.SQUARE_FOLDABLE -> when {
        heightDp < PHONE_HEIGHT_CUTOFF_DP - HYSTERESIS_DP -> CockpitFormFactor.ULTRA_WIDE_PHONE
        widthDp >= TABLET_WIDTH_CUTOFF_DP + HYSTERESIS_DP -> CockpitFormFactor.WIDE_TABLET
        else -> CockpitFormFactor.SQUARE_FOLDABLE
    }
}

val MinTouchTarget = 48.dp
val MinCriticalTouchTarget = 56.dp

/** 顶栏保留高度：平板 64dp（+8dp 余量），手机 50dp（+4dp 余量）。 */
val TopHudBarReserve = 72.dp

fun topHudBarHeightFor(form: CockpitFormFactor): Dp = when (form) {
    CockpitFormFactor.ULTRA_WIDE_PHONE -> 50.dp
    CockpitFormFactor.WIDE_TABLET -> 64.dp
    CockpitFormFactor.SQUARE_FOLDABLE -> 58.dp
}

fun fontScaleFor(form: CockpitFormFactor): Float = when (form) {
    CockpitFormFactor.ULTRA_WIDE_PHONE -> 1f
    CockpitFormFactor.WIDE_TABLET -> 1.15f
    CockpitFormFactor.SQUARE_FOLDABLE -> 1.05f
}
