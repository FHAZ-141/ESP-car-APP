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
    val accent: Color,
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
        bgTop = Color(0xFF222730),
        bgBottom = Color(0xFF0F1218),
        panelBg = Color(0xFF1D222B),
        panelBorder = Color(0x5700E1FF),
        accent = Color(0xFF00E1FF),
        textPrimary = Color(0xFFEEF9FF),
        textMuted = Color(0xFF8FA9BC),
        ok = Color(0xFF2EE59D),
        warn = Color(0xFFFFC247),
        danger = Color(0xFFFF3355),
        cornerRadius = 12.dp,
        isArcade = false
    )

    val DriftArcadeWhiteYellow = CockpitPalette(
        bgTop = Color(0xFF0C0D10),
        bgBottom = Color(0xFF14161C),
        panelBg = Color(0xFF15171C),
        panelBorder = Color(0xFFFFFFFF),
        accent = Color(0xFFFFD600),
        textPrimary = Color(0xFFFFFFFF),
        textMuted = Color(0xFFCBD5E1),
        ok = Color(0xFF2EE59D),
        warn = Color(0xFFFFD600),
        danger = Color(0xFFFF2A4B),
        cornerRadius = 4.dp,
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
