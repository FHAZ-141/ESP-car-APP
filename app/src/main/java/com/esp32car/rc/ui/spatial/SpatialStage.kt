package com.esp32car.rc.ui.spatial

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.esp32car.rc.model.CarTelemetry
import com.esp32car.rc.ui.theme.LocalSpatialPalette
import com.esp32car.rc.ui.theme.SpatialTypography
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 空间座舱中央主舞台：
 * - 穹光全向（isDrift = false）：3D 透视双轨道旋转光环 + 麦轮四向推力矢量 + 倾角地平线。
 * - 夜雨漂移（isDrift = true）：72 刻度环形滑移角雷达（实时 SLIP XX°）+ 偏航角速度弧 + 车身侧滑投影。
 */
@Composable
fun SpatialCenterStage(
    isDrift: Boolean,
    telemetry: CarTelemetry,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpatialPalette.current
    val orbitTransition = rememberInfiniteTransition(label = "stageOrbit")
    val orbitDeg by orbitTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbitDeg"
    )

    val tiltDanger = abs(telemetry.tiltDeg) >= 55f

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val minDim = size.minDimension
            val outerR = minDim * 0.43f

            if (!isDrift) {
                // ==========================================================
                // 方案 E · 穹光全向：3D 透视双轨道光环 + 俯视超跑底盘与四轮转速光条
                // ==========================================================
                // 中心柔光底盘投影
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            palette.primaryAccent.copy(alpha = 0.22f),
                            palette.secondaryAccent.copy(alpha = 0.08f),
                            Color.Transparent
                        ),
                        center = Offset(cx, cy),
                        radius = outerR * 1.15f
                    ),
                    radius = outerR * 1.15f,
                    center = Offset(cx, cy)
                )

                // 外轨道 1（透视椭圆）
                rotate(degrees = 14f, pivot = Offset(cx, cy)) {
                    drawOval(
                        brush = Brush.sweepGradient(
                            colors = listOf(
                                palette.primaryAccent.copy(alpha = 0.15f),
                                palette.primaryAccent.copy(alpha = 0.85f),
                                palette.secondaryAccent.copy(alpha = 0.70f),
                                palette.primaryAccent.copy(alpha = 0.15f)
                            ),
                            center = Offset(cx, cy)
                        ),
                        topLeft = Offset(cx - outerR, cy - outerR * 0.56f),
                        size = Size(outerR * 2f, outerR * 1.12f),
                        style = Stroke(width = 2.2.dp.toPx())
                    )
                    val rad = (orbitDeg * PI / 180.0)
                    val px = cx + (cos(rad) * outerR).toFloat()
                    val py = cy + (sin(rad) * outerR * 0.56f).toFloat()
                    drawCircle(color = palette.primaryAccent, radius = 4.5.dp.toPx(), center = Offset(px, py))
                }

                // 内轨道 2（反向透视椭圆）
                rotate(degrees = -18f, pivot = Offset(cx, cy)) {
                    val innerR = outerR * 0.80f
                    drawOval(
                        brush = Brush.sweepGradient(
                            colors = listOf(
                                palette.secondaryAccent.copy(alpha = 0.12f),
                                palette.secondaryAccent.copy(alpha = 0.75f),
                                palette.primaryAccent.copy(alpha = 0.45f),
                                palette.secondaryAccent.copy(alpha = 0.12f)
                            ),
                            center = Offset(cx, cy)
                        ),
                        topLeft = Offset(cx - innerR, cy - innerR * 0.50f),
                        size = Size(innerR * 2f, innerR * 1.00f),
                        style = Stroke(width = 1.6.dp.toPx())
                    )
                    val rad2 = (-orbitDeg * 1.35 * PI / 180.0)
                    val px2 = cx + (cos(rad2) * innerR).toFloat()
                    val py2 = cy + (sin(rad2) * innerR * 0.50f).toFloat()
                    drawCircle(color = palette.secondaryAccent, radius = 3.5.dp.toPx(), center = Offset(px2, py2))
                }
            } else {
                // ==========================================================
                // 方案 H · 夜雨漂移：72 刻度环形滑移角雷达 + 偏航角速度扫弧
                // ==========================================================
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            palette.primaryAccent.copy(alpha = 0.24f),
                            palette.secondaryAccent.copy(alpha = 0.10f),
                            Color.Transparent
                        ),
                        center = Offset(cx, cy),
                        radius = outerR * 1.18f
                    ),
                    radius = outerR * 1.18f,
                    center = Offset(cx, cy)
                )

                // 72 刻度外环（每 5° 一刻度）
                for (i in 0 until 72) {
                    val angleDeg = i * 5f - 90f
                    val rad = angleDeg * PI / 180.0
                    val isMajor = i % 6 == 0
                    val tickInner = outerR * if (isMajor) 0.88f else 0.93f
                    val start = Offset(
                        cx + (cos(rad) * tickInner).toFloat(),
                        cy + (sin(rad) * tickInner).toFloat()
                    )
                    val end = Offset(
                        cx + (cos(rad) * outerR).toFloat(),
                        cy + (sin(rad) * outerR).toFloat()
                    )
                    drawLine(
                        color = if (isMajor) palette.primaryAccent.copy(alpha = 0.72f)
                        else Color.White.copy(alpha = 0.20f),
                        start = start,
                        end = end,
                        strokeWidth = if (isMajor) 2.dp.toPx() else 1.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }

                // 滑移角动态扇形弧（以正上方 -90° 为中心向左右展开）
                val slipSweep = telemetry.slipEstDeg.coerceIn(-90f, 90f)
                if (abs(slipSweep) > 1f) {
                    val arcR = outerR * 0.82f
                    drawArc(
                        brush = Brush.sweepGradient(
                            colors = listOf(palette.secondaryAccent, palette.primaryAccent, palette.secondaryAccent),
                            center = Offset(cx, cy)
                        ),
                        startAngle = -90f,
                        sweepAngle = slipSweep,
                        useCenter = false,
                        topLeft = Offset(cx - arcR, cy - arcR),
                        size = Size(arcR * 2f, arcR * 2f),
                        style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
            }

            // ==============================================================
            // 中央车身俯视投影 + 4 轮实测 RPM 荧光条（双模式共享，漂移时随滑移角微偏）
            // ==============================================================
            val bodyW = minDim * 0.20f
            val bodyH = minDim * 0.36f
            val visualAngle = if (isDrift) (telemetry.slipEstDeg * 0.45f).coerceIn(-35f, 35f) else 0f

            rotate(degrees = visualAngle, pivot = Offset(cx, cy)) {
                // 车身流线玻璃轮廓
                val chassisPath = Path().apply {
                    moveTo(cx, cy - bodyH * 0.56f)
                    lineTo(cx + bodyW * 0.46f, cy - bodyH * 0.34f)
                    lineTo(cx + bodyW * 0.52f, cy + bodyH * 0.38f)
                    lineTo(cx + bodyW * 0.36f, cy + bodyH * 0.52f)
                    lineTo(cx - bodyW * 0.36f, cy + bodyH * 0.52f)
                    lineTo(cx - bodyW * 0.52f, cy + bodyH * 0.38f)
                    lineTo(cx - bodyW * 0.46f, cy - bodyH * 0.34f)
                    close()
                }
                drawPath(
                    path = chassisPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            palette.primaryAccent.copy(alpha = 0.28f),
                            palette.glassSurfaceElevated.copy(alpha = 0.85f),
                            palette.secondaryAccent.copy(alpha = 0.20f)
                        ),
                        startY = cy - bodyH * 0.56f,
                        endY = cy + bodyH * 0.52f
                    )
                )
                drawPath(
                    path = chassisPath,
                    color = palette.primaryAccent.copy(alpha = 0.85f),
                    style = Stroke(width = 1.6.dp.toPx())
                )

                // 车头灯带
                drawLine(
                    color = palette.secondaryAccent,
                    start = Offset(cx - bodyW * 0.32f, cy - bodyH * 0.42f),
                    end = Offset(cx + bodyW * 0.32f, cy - bodyH * 0.42f),
                    strokeWidth = 2.4.dp.toPx(),
                    cap = StrokeCap.Round
                )

                // 四轮 PCNT 实测转速可视化（FL, FR, RL, RR）
                val wheelW = bodyW * 0.24f
                val wheelH = bodyH * 0.26f
                val wheelOffsets = listOf(
                    Triple(cx - bodyW * 0.68f, cy - bodyH * 0.28f, telemetry.rpmFl),
                    Triple(cx + bodyW * 0.68f, cy - bodyH * 0.28f, telemetry.rpmFr),
                    Triple(cx - bodyW * 0.68f, cy + bodyH * 0.28f, telemetry.rpmRl),
                    Triple(cx + bodyW * 0.68f, cy + bodyH * 0.28f, telemetry.rpmRr)
                )
                wheelOffsets.forEach { (wx, wy, rpm) ->
                    val ratio = (abs(rpm) / 407f).coerceIn(0f, 1f)
                    val wheelColor = when {
                        rpm > 12 -> palette.primaryAccent
                        rpm < -12 -> palette.secondaryAccent
                        else -> Color.White.copy(alpha = 0.22f)
                    }
                    drawRoundRect(
                        color = wheelColor.copy(alpha = 0.25f + 0.70f * ratio),
                        topLeft = Offset(wx - wheelW / 2f, wy - wheelH / 2f),
                        size = Size(wheelW, wheelH),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                    drawRoundRect(
                        color = wheelColor,
                        topLeft = Offset(wx - wheelW / 2f, wy - wheelH / 2f),
                        size = Size(wheelW, wheelH),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
            }

            // 顶部极简倾角水平标尺（超过 55° 标红告警）
            val horizonY = cy + outerR * 0.72f
            val horizonHalfW = outerR * 0.42f
            rotate(degrees = telemetry.tiltDeg.coerceIn(-65f, 65f), pivot = Offset(cx, horizonY)) {
                drawLine(
                    color = if (tiltDanger) palette.dangerRed else Color.White.copy(alpha = 0.35f),
                    start = Offset(cx - horizonHalfW, horizonY),
                    end = Offset(cx + horizonHalfW, horizonY),
                    strokeWidth = if (tiltDanger) 2.5.dp.toPx() else 1.4.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }

        // 顶部中心模式/滑移角读数浮标
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = if (compact) 4.dp else 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = if (isDrift) "SLIP %+.0f°".format(telemetry.slipEstDeg) else "AURA OMNI 4WD",
                style = if (compact) SpatialTypography.telemetryValue else SpatialTypography.telemetryHero.copy(fontSize = 20.sp),
                color = if (isDrift) palette.primaryAccent else palette.textPrimary
            )
            Text(
                text = if (isDrift) {
                    "G${telemetry.gear} · 偏航 %+.0f°/s".format(telemetry.yawRateDps)
                } else {
                    val pivotName = when (telemetry.pivotCenter) {
                        1 -> "车头圆心"
                        2 -> "车尾圆心"
                        else -> "中心圆心"
                    }
                    "$pivotName · 倾角 %.1f°".format(telemetry.tiltDeg)
                },
                style = SpatialTypography.labelMicro.copy(
                    color = if (tiltDanger) palette.dangerRed else palette.textSecondary,
                    fontWeight = if (tiltDanger) FontWeight.Bold else FontWeight.Medium
                )
            )
        }

        // 底部四轮数字读数（平板或非紧凑模式下常显）
        if (!compact) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                WheelRpmTag("FL", telemetry.rpmFl)
                WheelRpmTag("FR", telemetry.rpmFr)
                WheelRpmTag("RL", telemetry.rpmRl)
                WheelRpmTag("RR", telemetry.rpmRr)
            }
        }
    }
}

@Composable
private fun WheelRpmTag(label: String, rpm: Int) {
    val palette = LocalSpatialPalette.current
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text = label, style = SpatialTypography.labelMicro, color = palette.textMuted)
        Text(
            text = "%+d".format(rpm),
            style = SpatialTypography.telemetryCompact,
            color = if (abs(rpm) > 10) palette.primaryAccent else palette.textSecondary
        )
    }
}
