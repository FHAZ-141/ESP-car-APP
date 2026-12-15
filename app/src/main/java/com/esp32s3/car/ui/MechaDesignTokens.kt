package com.esp32s3.car.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils

/**
 * ESP32-S3 4WD RC Car App (v2.3.2-rc45) — Neo-Tokyo Mecha Design Tokens & Motion Specs.
 *
 * Permanently locked safety semantics + 5 swappable accent themes (acid / nerv / cyan / mono / sync)
 * + density-accurate CNC 45-degree chamfer shapes + Compose spring physics.
 */
object MechaSafetyColors {
    val Ok = Color(0xFF2EE59D)
    val Warn = Color(0xFFFF9900)
    val Danger = Color(0xFFFF2A4B)
    val Estop = Color(0xFFC43439)
    val Locked = Color(0xFF6E8BA8)
}

object MechaSurfaces {
    val BgBase = Color(0xFF060709)
    val Panel = Color(0xFF0E1116)
    val Elevated = Color(0xFF151A22)
    val Well = Color(0xFF090B0E)
    val BorderDim = Color(0xFF242B36)
    val BorderMid = Color(0xFF354050)
    val TextMain = Color(0xFFF3F6FA)
    val TextSub = Color(0xFF8E9BAE)
    val TextMuted = Color(0xFF586578)
}

@Immutable
data class MechaAccentPalette(
    val id: String,
    val displayName: String,
    val accent: Color,
    val accent2: Color,
    val onAccent: Color,
)

object MechaPalettes {
    val Acid = MechaAccentPalette("acid", "01 酸柠机甲", Color(0xFFC6FF00), Color(0xFFFF5500), Color(0xFF060709))
    val Nerv = MechaAccentPalette("nerv", "02 NERV 琥珀", Color(0xFFFF9500), Color(0xFFFF2A4B), Color(0xFF060709))
    val Cyan = MechaAccentPalette("cyan", "03 零号冰青", Color(0xFF00E5FF), Color(0xFFA855F7), Color(0xFF060709))
    val Mono = MechaAccentPalette("mono", "04 幽灵钛白", Color(0xFFF3F4F6), Color(0xFFFF5500), Color(0xFF060709))

    val presets = listOf(Acid, Nerv, Cyan, Mono)

    fun byId(id: String): MechaAccentPalette = presets.firstOrNull { it.id == id } ?: Acid

    /**
     * Build a live "05 车灯联动" palette from the active lighting mode's WYSIWYG primary & secondary slots,
     * clamping HSL lightness to >= 0.48f so dark custom colors remain legible on #060709.
     */
    fun fromCarLight(primary: Color, secondary: Color): MechaAccentPalette {
        val safePrimary = clampMinLightness(primary, minL = 0.48f)
        val safeSecondary = clampMinLightness(secondary, minL = 0.48f)
        val onAccent = if (safePrimary.luminance() > 0.36f) Color(0xFF060709) else Color(0xFFFFFFFF)
        return MechaAccentPalette(
            id = "sync",
            displayName = "05 车灯联动",
            accent = safePrimary,
            accent2 = safeSecondary,
            onAccent = onAccent,
        )
    }

    fun resolve(themeId: String, carPrimary: Color, carSecondary: Color): MechaAccentPalette {
        return if (themeId == "sync") {
            fromCarLight(carPrimary, carSecondary)
        } else {
            byId(themeId)
        }
    }

    fun parseHexColorOr(hex: String?, fallback: Color): Color {
        if (hex.isNullOrBlank()) return fallback
        return runCatching {
            val cleaned = if (hex.startsWith("#")) hex else "#$hex"
            Color(android.graphics.Color.parseColor(cleaned))
        }.getOrDefault(fallback)
    }

    private fun clampMinLightness(color: Color, minL: Float): Color {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color.toArgb(), hsl)
        if (hsl[2] < minL) hsl[2] = minL
        return Color(ColorUtils.HSLToColor(hsl))
    }
}

/**
 * Density-accurate CNC 45-degree chamfered corner shape (top-right & bottom-left cut).
 */
class MechaChamferShape(private val cut: Dp = 7.dp) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val c = with(density) { cut.toPx() }.coerceAtMost(minOf(size.width, size.height) * 0.35f)
        val path = Path().apply {
            moveTo(0f, 0f)
            lineTo(size.width - c, 0f)
            lineTo(size.width, c)
            lineTo(size.width, size.height)
            lineTo(c, size.height)
            lineTo(0f, size.height - c)
            close()
        }
        return Outline.Generic(path)
    }

    override fun equals(other: Any?): Boolean = other is MechaChamferShape && other.cut == cut
    override fun hashCode(): Int = cut.hashCode()
}

/**
 * Full-Stack Compose Motion Specs matching the Neo-Tokyo Mecha prototype spring curves.
 */
object MechaMotion {
    fun <T> panelSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )

    fun <T> tactileOvershoot() = spring<T>(
        dampingRatio = Spring.DampingRatioLowBouncy,
        stiffness = Spring.StiffnessMedium,
    )

    fun <T> snapSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessHigh,
    )

    const val UNLOCK_HOLD_MS = 1500L
    const val NOTIFICATION_AUTO_HIDE_MS = 2400L
    const val DRAWER_ACK_AUTO_HIDE_MS = 1700L
    const val CARD_STAGGER_STEP_MS = 40L
    const val MATRIX_WAVE_COL_STEP_MS = 18L
}

enum class SafetyEventSeverity { INFO, OK, WARN, DANGER }

@Immutable
data class SafetyEventEntry(
    val timestampLabel: String,
    val tag: String,
    val message: String,
    val severity: SafetyEventSeverity,
)

val LocalMechaAccent = compositionLocalOf { MechaPalettes.Acid }
val LocalFxLite = compositionLocalOf { false }
