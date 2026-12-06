package com.esp32car.rc.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Spatial Glass Cockpit v2.0 独立视觉设计系统。
 *
 * 双主题空间色板：
 * - [AuraOmni]：穹光全向（麦轮）—— 深海极夜基底 + 冰蓝 (#7CC4FF) & 香槟金 (#F2C98A) 流光玻璃
 * - [NeonRainDrift]：夜雨漂移（漂移胎）—— 午夜柏油基底 + 绯红 (#FF2A55) & 紫罗兰 (#A855F7) 湿面反射
 */
@Immutable
data class SpatialPalette(
    val isDrift: Boolean,
    val deepBackdrop: Color,
    val ambientTop: Color,
    val ambientBottom: Color,
    val glassSurface: Color,
    val glassSurfaceElevated: Color,
    val glassBorder: Color,
    val glassBorderAccent: Color,
    val primaryAccent: Color,
    val secondaryAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    // 语义状态色（全主题统一，确保 2 秒一瞥识别安全状态）
    val armedGreen: Color = Color(0xFF2EE59D),
    val warningAmber: Color = Color(0xFFFFB547),
    val dangerRed: Color = Color(0xFFFF3B5C),
    val estopFill: Color = Color(0xFFD91E43),
    val estopGlow: Color = Color(0xFFFF4D6D)
)

object SpatialPalettes {
    val AuraOmni = SpatialPalette(
        isDrift = false,
        deepBackdrop = Color(0xFF050912),
        ambientTop = Color(0xFF0B1A2E),
        ambientBottom = Color(0xFF080E1A),
        glassSurface = Color(0x99101A2C),
        glassSurfaceElevated = Color(0xCC16243D),
        glassBorder = Color(0x337CC4FF),
        glassBorderAccent = Color(0x88F2C98A),
        primaryAccent = Color(0xFF7CC4FF),
        secondaryAccent = Color(0xFFF2C98A),
        textPrimary = Color(0xFFF0F6FF),
        textSecondary = Color(0xFFB3C7E0),
        textMuted = Color(0xFF6B819E)
    )

    val NeonRainDrift = SpatialPalette(
        isDrift = true,
        deepBackdrop = Color(0xFF0A050F),
        ambientTop = Color(0xFF210B22),
        ambientBottom = Color(0xFF100818),
        glassSurface = Color(0x991D1024),
        glassSurfaceElevated = Color(0xCC2A1534),
        glassBorder = Color(0x38FF2A55),
        glassBorderAccent = Color(0x88A855F7),
        primaryAccent = Color(0xFFFF2A55),
        secondaryAccent = Color(0xFFA855F7),
        textPrimary = Color(0xFFFFF1F5),
        textSecondary = Color(0xFFD8B8CE),
        textMuted = Color(0xFF8C6B84)
    )
}

val LocalSpatialPalette = staticCompositionLocalOf { SpatialPalettes.AuraOmni }

/** 等宽数字样式（Tabular Figures），防止 10Hz 遥测跳动引起文本宽度抖动。 */
object SpatialTypography {
    val telemetryHero = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = "tnum"
    )
    val telemetryValue = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        fontFeatureSettings = "tnum"
    )
    val telemetryCompact = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        fontFeatureSettings = "tnum"
    )
    val labelMicro = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        letterSpacing = 0.8.sp
    )
    val pillTitle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        letterSpacing = 0.4.sp
    )
}

@Composable
fun SpatialGlassTheme(
    isDrift: Boolean,
    content: @Composable () -> Unit
) {
    val target = if (isDrift) SpatialPalettes.NeonRainDrift else SpatialPalettes.AuraOmni
    val animSpec = tween<Color>(durationMillis = 420)

    val deepBackdrop by animateColorAsState(target.deepBackdrop, animSpec, label = "deepBackdrop")
    val ambientTop by animateColorAsState(target.ambientTop, animSpec, label = "ambientTop")
    val ambientBottom by animateColorAsState(target.ambientBottom, animSpec, label = "ambientBottom")
    val glassSurface by animateColorAsState(target.glassSurface, animSpec, label = "glassSurface")
    val glassSurfaceElevated by animateColorAsState(target.glassSurfaceElevated, animSpec, label = "glassSurfaceElevated")
    val glassBorder by animateColorAsState(target.glassBorder, animSpec, label = "glassBorder")
    val glassBorderAccent by animateColorAsState(target.glassBorderAccent, animSpec, label = "glassBorderAccent")
    val primaryAccent by animateColorAsState(target.primaryAccent, animSpec, label = "primaryAccent")
    val secondaryAccent by animateColorAsState(target.secondaryAccent, animSpec, label = "secondaryAccent")
    val textPrimary by animateColorAsState(target.textPrimary, animSpec, label = "textPrimary")
    val textSecondary by animateColorAsState(target.textSecondary, animSpec, label = "textSecondary")
    val textMuted by animateColorAsState(target.textMuted, animSpec, label = "textMuted")

    val animatedPalette = SpatialPalette(
        isDrift = isDrift,
        deepBackdrop = deepBackdrop,
        ambientTop = ambientTop,
        ambientBottom = ambientBottom,
        glassSurface = glassSurface,
        glassSurfaceElevated = glassSurfaceElevated,
        glassBorder = glassBorder,
        glassBorderAccent = glassBorderAccent,
        primaryAccent = primaryAccent,
        secondaryAccent = secondaryAccent,
        textPrimary = textPrimary,
        textSecondary = textSecondary,
        textMuted = textMuted
    )

    val colorScheme = darkColorScheme(
        primary = animatedPalette.primaryAccent,
        secondary = animatedPalette.secondaryAccent,
        background = animatedPalette.deepBackdrop,
        surface = animatedPalette.glassSurfaceElevated,
        onPrimary = Color(0xFF06080F),
        onSecondary = Color(0xFF06080F),
        onBackground = animatedPalette.textPrimary,
        onSurface = animatedPalette.textPrimary,
        error = animatedPalette.dangerRed
    )

    CompositionLocalProvider(LocalSpatialPalette provides animatedPalette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography(),
            content = content
        )
    }
}
