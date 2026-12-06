package com.esp32car.rc.ui.spatial

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.esp32car.rc.model.CarTelemetry
import com.esp32car.rc.ui.theme.LocalSpatialPalette
import com.esp32car.rc.ui.theme.SpatialTypography
import kotlin.math.abs

/**
 * 空间玻璃弧形仪表（用于 4 轮平均 RPM 0..407、TSM 偏航增益 0..100%）。
 */
@Composable
fun SpatialArcGauge(
    valueText: String,
    unitLabel: String,
    progress: Float,
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
    accentStart: Color? = null,
    accentEnd: Color? = null,
    alert: Boolean = false
) {
    val palette = LocalSpatialPalette.current
    val clamped = progress.coerceIn(0f, 1f)
    val cStart = when {
        alert -> palette.dangerRed
        accentStart != null -> accentStart
        else -> palette.primaryAccent
    }
    val cEnd = when {
        alert -> palette.warningAmber
        accentEnd != null -> accentEnd
        else -> palette.secondaryAccent
    }

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = (this.size.minDimension * 0.095f).coerceIn(4f, 10f)
            val pad = strokePx / 2f + 2f
            val arcSize = Size(this.size.width - pad * 2f, this.size.height - pad * 2f)
            val topLeft = Offset(pad, pad)

            // 底轨
            drawArc(
                color = Color.White.copy(alpha = 0.10f),
                startAngle = 140f,
                sweepAngle = 260f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round)
            )
            // 发光前景弧
            if (clamped > 0.005f) {
                drawArc(
                    brush = Brush.sweepGradient(listOf(cStart, cEnd, cStart)),
                    startAngle = 140f,
                    sweepAngle = 260f * clamped,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = valueText,
                style = SpatialTypography.telemetryValue.copy(
                    fontSize = if (size >= 68.dp) 15.sp else 13.sp,
                    color = if (alert) palette.dangerRed else palette.textPrimary
                ),
                maxLines = 1
            )
            Text(
                text = unitLabel,
                style = SpatialTypography.labelMicro.copy(
                    fontSize = 9.sp,
                    color = palette.textMuted
                ),
                maxLines = 1
            )
        }
    }
}

/**
 * 状态微胶囊（用于传感器在线、饱和告警、手动风扇、本地延迟等）。
 */
@Composable
fun SpatialStatusChip(
    label: String,
    dotColor: Color,
    modifier: Modifier = Modifier,
    highlightBorder: Boolean = false
) {
    val palette = LocalSpatialPalette.current
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (highlightBorder) dotColor.copy(alpha = 0.16f)
                else Color.White.copy(alpha = 0.06f)
            )
            .border(
                width = 1.dp,
                color = if (highlightBorder) dotColor.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.10f),
                shape = RoundedCornerShape(999.dp)
            )
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = label,
            style = SpatialTypography.telemetryCompact.copy(
                fontSize = 11.sp,
                color = if (highlightBorder) dotColor else palette.textSecondary
            ),
            maxLines = 1
        )
    }
}

/**
 * 实时动力与传感器读数卡（严格遵循 v1.6.0：无 DS18B20 温度报警，风扇仅显示手动占空比与档位）。
 */
@Composable
fun SpatialPowerSensorCard(
    telemetry: CarTelemetry,
    currentHistory: List<Float>,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpatialPalette.current
    val lowVolt = telemetry.connected && telemetry.vbatV in 0.1f..9.90f
    val tiltDanger = abs(telemetry.tiltDeg) >= 55f
    val avgRpm = (abs(telemetry.rpmFl) + abs(telemetry.rpmFr) + abs(telemetry.rpmRl) + abs(telemetry.rpmRr)) / 4

    SpatialGlassSurface(
        modifier = modifier,
        cornerRadius = if (compact) 14.dp else 18.dp
    ) {
        Column(
            modifier = Modifier.padding(horizontal = if (compact) 10.dp else 12.dp, vertical = if (compact) 8.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SpatialArcGauge(
                    valueText = avgRpm.toString(),
                    unitLabel = "AVG RPM",
                    progress = (avgRpm / 407f).coerceIn(0f, 1f),
                    size = if (compact) 54.dp else 64.dp
                )
                Spacer(Modifier.width(8.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (telemetry.connected) "%.2f V".format(telemetry.vbatV) else "--.-- V",
                            style = SpatialTypography.telemetryValue.copy(
                                color = if (lowVolt) palette.dangerRed else palette.textPrimary
                            )
                        )
                        Text(
                            text = if (telemetry.connected) "%.2f A".format(telemetry.currA) else "-- A",
                            style = SpatialTypography.telemetryCompact.copy(
                                color = if (telemetry.currSat) palette.dangerRed else palette.primaryAccent,
                                fontWeight = FontWeight.SemiBold
                            )
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (telemetry.connected) "%.1f W".format(telemetry.pwrW) else "-- W",
                            style = SpatialTypography.telemetryCompact.copy(color = palette.textMuted)
                        )
                        Text(
                            text = "风扇 手动 ${telemetry.fanDutyPct}% (L${telemetry.fanLevel})",
                            style = SpatialTypography.telemetryCompact.copy(color = palette.secondaryAccent)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "偏航 %+.0f°/s".format(telemetry.yawRateDps),
                            style = SpatialTypography.telemetryCompact.copy(color = palette.textSecondary)
                        )
                        Text(
                            text = "倾角 %.1f°".format(telemetry.tiltDeg),
                            style = SpatialTypography.telemetryCompact.copy(
                                color = if (tiltDanger) palette.dangerRed else palette.textSecondary,
                                fontWeight = if (tiltDanger) FontWeight.Bold else FontWeight.Medium
                            )
                        )
                    }
                }
            }

            // 传感器在线与饱和告警条
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SpatialStatusChip(
                    label = if (telemetry.imuOk) "GY-521 在线" else "GY-521 离线",
                    dotColor = if (telemetry.imuOk) palette.armedGreen else palette.dangerRed,
                    highlightBorder = !telemetry.imuOk
                )
                SpatialStatusChip(
                    label = when {
                        !telemetry.inaOk -> "INA226 离线"
                        telemetry.currSat -> "电流饱和 ≥8A"
                        else -> "INA226 正常"
                    },
                    dotColor = when {
                        !telemetry.inaOk || telemetry.currSat -> palette.dangerRed
                        else -> palette.armedGreen
                    },
                    highlightBorder = !telemetry.inaOk || telemetry.currSat
                )
                if (!compact && telemetry.latUsValid) {
                    SpatialStatusChip(
                        label = "${telemetry.localLatencyUs}µs",
                        dotColor = palette.primaryAccent
                    )
                }
            }

            if (!compact && currentHistory.size >= 2) {
                SpatialCurrentWave(
                    samples = currentHistory,
                    saturated = telemetry.currSat,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(32.dp)
                )
            }
        }
    }
}

/**
 * INA226 实时电流流光波形（仅在平板或非紧凑模式下展开，保持手机端清爽）。
 */
@Composable
fun SpatialCurrentWave(
    samples: List<Float>,
    saturated: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpatialPalette.current
    val strokeColor = if (saturated) palette.dangerRed else palette.primaryAccent

    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color.Black.copy(alpha = 0.24f))
    ) {
        if (samples.size < 2) return@Canvas
        val maxVal = 8.2f
        val stepX = size.width / (samples.size - 1).coerceAtLeast(1)
        val linePath = Path()
        val fillPath = Path()

        samples.forEachIndexed { idx, raw ->
            val x = idx * stepX
            val norm = (abs(raw) / maxVal).coerceIn(0f, 1f)
            val y = size.height * (1f - norm * 0.84f) - 2f
            if (idx == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, size.height)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(size.width, size.height)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(strokeColor.copy(alpha = 0.30f), Color.Transparent)
            )
        )
        drawPath(
            path = linePath,
            color = strokeColor,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}
