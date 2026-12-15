package com.esp32s3.car.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.esp32s3.car.protocol.DriveModePreset
import com.esp32s3.car.protocol.SafetyState
import com.esp32s3.car.protocol.TelemetryState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class MechaViewportRenderState(
    val animTimeSec: Float,
    val wheelRpm: FloatArray,
    val yawRateDps: Float,
    val yawEstDeg: Float = 0f,
    val slipEstDeg: Float,
    val tiltDeg: Float,
    val fanDutyPct: Int,
    val safetyState: SafetyState,
    val lightMode: Int,
    val lightBright: Int,
    val carBgColor: Color,
    val carPrimaryColor: Color,
    val carSecondaryColor: Color,
    val turnMode: Int,
    val brakeActive: Boolean,
    val handbrakeActive: Boolean,
    val matrixEnabled: Boolean,
    val matrixRows: List<String>,
    val matrixColor: Color,
    val unlockChargeFraction: Float,
    val shockwaveProgress: Float = 0f,
)

/**
 * 1:1 视觉还原 HTML 原型 `drawTacticalChassis` + `.vp-frame`：
 * - 四角呼吸 L 型霓虹角标（漂移/侧倾热态切 accent2）
 * - 中心舞台径向聚光灯 + 随车速滚动的 36px 战术底格
 * - 360° 指南针刻度环 + 反向旋转 4 段 accent2 机甲弧 + 锥形雷达扫光 + 虚线人工地平线 + 气泡水平仪
 * - 2.5D 双层亚克力视差底盘（呼吸虚线护盾框 + 径向底盘泛光 + 前铲/尾翼 + 4 根透视铝柱 + ESP32-S3/IMU 标签 + 5 叶风扇+PWM弧 + 3S 电池读数）
 * - 无舵机 4WD 固定 0° 差速车轮（滚动胎纹 + 推力箭头 + 外侧 RPM 柱 + 数值与 FL/FR/RL/RR 标号）
 */
@Composable
fun MechaChassisViewport(
    palette: CockpitPalette,
    telemetry: TelemetryState,
    driveMode: DriveModePreset,
    gear: Int,
    compactOsd: Boolean,
    fxLite: Boolean,
    renderStateProvider: () -> MechaViewportRenderState,
    modifier: Modifier = Modifier,
) {
    val driftHot = telemetry.safetyState == SafetyState.ARMED &&
        (abs(telemetry.slipEstDeg) > 10f || telemetry.tiltDeg > 35f)
    val frameBorder = when {
        telemetry.tiltDeg > 42f -> MechaSafetyColors.Danger
        driftHot -> palette.accent2.copy(alpha = 0.68f)
        else -> MechaSurfaces.BorderDim
    }

    val paintBoldCenter = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }
    val paintBoldSide = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }

    Box(
        modifier = modifier
            .background(
                Brush.radialGradient(
                    0.0f to palette.accent.copy(alpha = if (fxLite) 0.04f else 0.14f),
                    0.42f to palette.accent2.copy(alpha = if (fxLite) 0.0f else 0.05f),
                    0.82f to Color(0xFF05070B),
                )
            )
            .border(1.dp, frameBorder)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val st = renderStateProvider()
            val w = size.width
            val h = size.height
            if (w < 10f || h < 10f) return@Canvas

            val cx = w * 0.5f
            val cy = h * 0.5f
            val t = st.animTimeSec
            val acc = palette.accent
            val acc2 = palette.accent2

            val avgSignedRpm = (st.wheelRpm[0] + st.wheelRpm[1] + st.wheelRpm[2] + st.wheelRpm[3]) * 0.25f
            val avgAbsRpm = (abs(st.wheelRpm[0]) + abs(st.wheelRpm[1]) + abs(st.wheelRpm[2]) + abs(st.wheelRpm[3])) * 0.25f
            // 100% 严格跟随纯 MPU6050 陀螺仪/IMU 数据（MPU6050 左转为正、Canvas.rotate 顺时针为正，故视觉旋转取反）
            val smoothYawDeg = -st.yawEstDeg
            val smoothRollDeg = (-st.yawRateDps * 0.14f).coerceIn(-35f, 35f)
            val smoothPitchDeg = (st.tiltDeg * 0.70f).coerceIn(-40f, 40f)
            val tiltWarn = st.tiltDeg > 35f
            val tiltCol = when {
                st.tiltDeg > 42f -> MechaSafetyColors.Danger
                tiltWarn -> MechaSafetyColors.Warn
                else -> acc
            }

            // 1. 随车速滚动的动态战术网格
            val gridStep = 36f * density
            val trackOffY = ((t * avgSignedRpm * 0.25f) % gridStep + gridStep) % gridStep
            val gridSpan = max(w, h) * 0.85f
            rotate(degrees = -smoothYawDeg * 0.28f, pivot = Offset(cx, cy)) {
                val gc = acc.copy(alpha = 0.065f)
                var gx = -gridSpan
                while (gx <= gridSpan) {
                    drawLine(gc, Offset(cx + gx, cy - gridSpan), Offset(cx + gx, cy + gridSpan), 1f)
                    gx += gridStep
                }
                var gy = -gridSpan + trackOffY
                while (gy <= gridSpan) {
                    drawLine(gc, Offset(cx - gridSpan, cy + gy), Offset(cx + gridSpan, cy + gy), 1f)
                    gy += gridStep
                }
            }

            // 2. 外圈 360° 战术指南针 + 人工地平线 + 锥形雷达扫光 + 反向分段弧 + 气泡水平仪
            val outerR = min(w, h) * (if (compactOsd) 0.44f else 0.42f)
            val innerR = outerR * (0.82f - st.unlockChargeFraction * 0.08f)

            // 人工地平线 + 俯仰刻度
            rotate(degrees = smoothRollDeg, pivot = Offset(cx, cy)) {
                val pitchShiftY = (smoothPitchDeg / 45f) * (outerR * 0.55f)
                drawLine(
                    color = tiltCol.copy(alpha = if (tiltWarn) 0.55f else 0.24f),
                    start = Offset(cx - outerR * 0.92f, cy + pitchShiftY),
                    end = Offset(cx + outerR * 0.92f, cy + pitchShiftY),
                    strokeWidth = if (tiltWarn) 2.2f else 1.4f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f)),
                )
                for (py in listOf(-26f * density, 26f * density)) {
                    drawLine(
                        color = Color(0x28FFFFFF),
                        start = Offset(cx - 22f * density, cy + pitchShiftY + py),
                        end = Offset(cx + 22f * density, cy + pitchShiftY + py),
                        strokeWidth = 1.2f,
                    )
                }
            }

            // 外圈虚线指南针环
            drawCircle(
                color = when {
                    st.unlockChargeFraction > 0.01f -> acc.copy(alpha = 0.78f)
                    tiltWarn -> tiltCol.copy(alpha = 0.55f)
                    else -> Color(0x22FFFFFF)
                },
                radius = outerR,
                center = Offset(cx, cy),
                style = Stroke(width = if (tiltWarn) 2f else 1.4f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 10f))),
            )

            // 360° 刻度线（每 15°，每 45° 加粗高亮）
            for (deg in 0 until 360 step 15) {
                val a = ((deg - 90) * PI / 180.0)
                val major = (deg % 45 == 0)
                val r1 = outerR - (if (major) 9f else 4.5f) * density
                val r2 = outerR + (if (major) 3f else 0f) * density
                drawLine(
                    color = if (major) acc.copy(alpha = 0.55f) else Color(0x26FFFFFF),
                    start = Offset(cx + (cos(a) * r1).toFloat(), cy + (sin(a) * r1).toFloat()),
                    end = Offset(cx + (cos(a) * r2).toFloat(), cy + (sin(a) * r2).toFloat()),
                    strokeWidth = if (major) 2f else 1.2f,
                )
            }

            // 锥形雷达扫光 + 反向旋转 4 段 accent2 机甲弧
            if (!fxLite) {
                val radarDeg = (t * 66f) % 360f
                drawArc(
                    brush = Brush.sweepGradient(
                        0.0f to acc.copy(alpha = 0.17f),
                        0.14f to acc.copy(alpha = 0.03f),
                        0.22f to Color.Transparent,
                        1.0f to Color.Transparent,
                        center = Offset(cx, cy),
                    ),
                    startAngle = radarDeg,
                    sweepAngle = 72f,
                    useCenter = true,
                    topLeft = Offset(cx - outerR, cy - outerR),
                    size = Size(outerR * 2f, outerR * 2f),
                )
                val segStart = (-t * 22f) % 360f
                for (s in 0..3) {
                    drawArc(
                        color = acc2.copy(alpha = 0.42f),
                        startAngle = segStart + s * 90f + 10f,
                        sweepAngle = 26f,
                        useCenter = false,
                        topLeft = Offset(cx - outerR * 0.91f, cy - outerR * 0.91f),
                        size = Size(outerR * 1.82f, outerR * 1.82f),
                        style = Stroke(width = 2.4f),
                    )
                }
            }

            // 高速两侧流光线
            if (!fxLite && st.safetyState == SafetyState.ARMED && avgAbsRpm > 80f) {
                val warpAlpha = ((avgAbsRpm - 80f) / 300f).coerceIn(0.15f, 0.65f)
                val streakCol = if (abs(st.slipEstDeg) > 10f) acc2 else acc
                for (i in 0 until 10) {
                    val side = if (i % 2 == 0) -1f else 1f
                    val xOff = w * (0.36f + (i % 4) * 0.035f)
                    val phase = ((t * (1.8f + (i % 3) * 0.5f) * (if (avgSignedRpm >= 0f) 1f else -1f) + i * 0.19f) % 1f + 1f) % 1f
                    val y0 = phase * h
                    drawLine(
                        color = streakCol.copy(alpha = warpAlpha),
                        start = Offset(cx + side * xOff, y0),
                        end = Offset(cx + side * xOff, y0 + (26f + (i % 3) * 14f) * density),
                        strokeWidth = 2f,
                        cap = StrokeCap.Round,
                    )
                }
            }

            // 内圈准星环 + 解锁 1.5s 蓄能扫描圆弧 + 解锁成功扩散冲击波
            drawCircle(
                color = if (st.unlockChargeFraction > 0.01f) acc else acc.copy(alpha = 0.20f),
                radius = innerR,
                center = Offset(cx, cy),
                style = Stroke(width = if (st.unlockChargeFraction > 0.01f) 2.6f else 1.2f),
            )
            if (st.unlockChargeFraction > 0.01f) {
                val scanSweep = 360f * st.unlockChargeFraction
                // 外圈发光蓄能主弧
                drawArc(
                    color = acc,
                    startAngle = -90f,
                    sweepAngle = scanSweep,
                    useCenter = false,
                    topLeft = Offset(cx - outerR - 6f, cy - outerR - 6f),
                    size = Size((outerR + 6f) * 2f, (outerR + 6f) * 2f),
                    style = Stroke(width = 5.5f, cap = StrokeCap.Round),
                )
                // 扫描扇区高亮（绕车一圈扫描效果）
                drawArc(
                    color = acc.copy(alpha = 0.16f),
                    startAngle = -90f,
                    sweepAngle = scanSweep,
                    useCenter = true,
                    topLeft = Offset(cx - outerR, cy - outerR),
                    size = Size(outerR * 2f, outerR * 2f),
                )
                // 扫描前沿亮射线
                val tipRad = Math.toRadians((-90f + scanSweep).toDouble())
                drawLine(
                    color = acc,
                    start = Offset(cx, cy),
                    end = Offset(cx + (cos(tipRad) * outerR).toFloat(), cy + (sin(tipRad) * outerR).toFloat()),
                    strokeWidth = 2.6f,
                )
            }
            if (st.shockwaveProgress > 0.01f && st.shockwaveProgress < 1.2f) {
                val sr = outerR * (0.25f + st.shockwaveProgress * 0.95f)
                val swAlpha = (1f - st.shockwaveProgress / 1.2f).coerceIn(0f, 1f)
                drawCircle(
                    color = acc.copy(alpha = swAlpha),
                    radius = sr,
                    center = Offset(cx, cy),
                    style = Stroke(width = (3.5f * swAlpha).coerceAtLeast(1f) * density),
                )
            }

            // IMU 角速度扇区高亮（纯陀螺仪 yawRateDps 驱动，取反以对齐左转向左）
            if (abs(st.yawRateDps) > 8f) {
                val sweep = (-st.yawRateDps * 0.32f).coerceIn(-55f, 55f)
                drawArc(
                    color = acc2.copy(alpha = 0.16f),
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = true,
                    topLeft = Offset(cx - outerR, cy - outerR),
                    size = Size(outerR * 2f, outerR * 2f),
                )
                drawArc(
                    color = acc2,
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(cx - outerR, cy - outerR),
                    size = Size(outerR * 2f, outerR * 2f),
                    style = Stroke(width = 4.5f),
                )
            }

            // 气泡水平仪
            val bubX = (smoothRollDeg / 45f) * (innerR * 0.45f)
            val bubY = (smoothPitchDeg / 45f) * (innerR * 0.45f)
            if (hypot(bubX, bubY) > 2f) {
                drawLine(tiltCol.copy(alpha = 0.65f), Offset(cx, cy), Offset(cx + bubX, cy + bubY), 1.6f)
                drawCircle(tiltCol, radius = 4.5f, center = Offset(cx + bubX, cy + bubY))
            }

            // 平板顶/底 IMU 姿态读数（居中在指南针环正上方/正下方，绝不与顶部通知重叠）
            if (!compactOsd) {
                drawCanvasText(
                    paint = paintBoldCenter,
                    text = String.format("IMU YAW %+.1f°  //  RATE %+.0f°/s  //  TILT %.1f°", smoothYawDeg, st.yawRateDps, st.tiltDeg),
                    x = cx,
                    y = cy - outerR - 10f * density,
                    color = if (tiltWarn) tiltCol else Color(0x88F3F6FA),
                    textSizePx = 10f * density,
                )
                if (tiltWarn) {
                    drawCanvasText(
                        paint = paintBoldCenter,
                        text = String.format("⚠ TILT %.1f° (ROLLOVER GUARD 55°)", st.tiltDeg),
                        x = cx,
                        y = cy + outerR + 18f * density,
                        color = tiltCol,
                        textSizePx = 10f * density,
                    )
                }
            }

            // 3. 2.5D 双层亚克力机甲线框底盘（1:1 坐标体系：宽 88×高 196 逻辑单位）
            val baseScale = min(w / (if (compactOsd) 245f else 335f), h / (if (compactOsd) 225f else 340f))
            val rollRad = Math.toRadians(smoothRollDeg.toDouble())
            val pitchRad = Math.toRadians(smoothPitchDeg.toDouble())
            val sx = baseScale * (0.82f + 0.18f * cos(rollRad * 1.2).toFloat())
            val sy = baseScale * (0.82f + 0.18f * cos(pitchRad * 1.2).toFloat())
            val carCx = cx + smoothRollDeg * 0.45f * density
            val carCy = cy + smoothPitchDeg * 0.45f * density
            val pxOff = smoothRollDeg * 0.42f
            val pyOff = smoothPitchDeg * 0.42f

            withTransform({
                translate(carCx, carCy)
                rotate(degrees = smoothYawDeg, pivot = Offset.Zero)
                scale(sx, sy, pivot = Offset.Zero)
            }) {
                // 呼吸虚线能量护盾框 (-74, -118, 148, 236)
                val shieldAlpha = (0.26f + 0.14f * sin(t * 3.2f)).coerceIn(0.12f, 0.65f)
                val shieldPath = buildChamferPath(-74f, -118f, 148f, 236f, 22f)
                drawPath(
                    path = shieldPath,
                    color = (if (tiltWarn) tiltCol else if (abs(st.slipEstDeg) > 12f) acc2 else acc).copy(alpha = shieldAlpha),
                    style = Stroke(width = 1.6f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))),
                )

                // 底盘径向发光泛光
                if (!fxLite) {
                    val glowBase = if (st.safetyState == SafetyState.FAULT_LATCHED) MechaSafetyColors.Danger else st.carPrimaryColor
                    drawOval(
                        brush = Brush.radialGradient(
                            0.0f to glowBase.copy(alpha = if (st.safetyState == SafetyState.LOCKED) 0.18f else 0.28f),
                            0.65f to st.carBgColor.copy(alpha = 0.14f),
                            1.0f to Color.Transparent,
                            center = Offset.Zero,
                            radius = 140f,
                        ),
                        topLeft = Offset(-118f, -148f),
                        size = Size(236f, 296f),
                    )
                }

                // 前后刚性车轴（无舵机）
                drawLine(Color(0x7394A3B8), Offset(-54f, -64f), Offset(54f, -64f), 3f)
                drawLine(Color(0x7394A3B8), Offset(-54f, 66f), Offset(54f, 66f), 3f)

                // 左右差速扭矩导轨
                val leftAvg = (st.wheelRpm[0] + st.wheelRpm[2]) * 0.5f
                val rightAvg = (st.wheelRpm[1] + st.wheelRpm[3]) * 0.5f
                drawLine(
                    color = if (abs(leftAvg) > 10f) (if (leftAvg >= 0f) acc else Color(0xFF00E5FF)) else Color(0x4794A3B8),
                    start = Offset(-36f, -64f),
                    end = Offset(-36f, 66f),
                    strokeWidth = 2.6f,
                )
                drawLine(
                    color = if (abs(rightAvg) > 10f) (if (rightAvg >= 0f) acc else Color(0xFF00E5FF)) else Color(0x4794A3B8),
                    start = Offset(36f, -64f),
                    end = Offset(36f, 66f),
                    strokeWidth = 2.6f,
                )

                // 下层主底盘 (-44, -98, 88, 196)
                val lowerPath = buildChamferPath(-44f, -98f, 88f, 196f, 12f)
                drawPath(lowerPath, color = Color(0xE00B0F16))
                drawPath(
                    lowerPath,
                    color = if (st.safetyState == SafetyState.FAULT_LATCHED) MechaSafetyColors.Danger else tiltCol.copy(alpha = 0.88f),
                    style = Stroke(width = 2.0f),
                )

                // 前铲 Splitter (-50, -108, 100, 14) + 后尾翼 Rear Wing (-54, 94, 108, 16)
                val splitter = buildChamferPath(-50f, -108f, 100f, 14f, 5f)
                drawPath(splitter, color = Color(0xEB121822))
                drawPath(splitter, color = acc.copy(alpha = 0.62f), style = Stroke(1.3f))

                val wing = buildChamferPath(-54f, 94f, 108f, 16f, 4f)
                drawPath(wing, color = Color(0xF2121822))
                drawPath(wing, color = acc2.copy(alpha = 0.78f), style = Stroke(1.5f))

                // 4 根 2.5D 透视铝柱连接下层→上层
                val standoffs = listOf(
                    Offset(-34f, -68f), Offset(34f, -68f),
                    Offset(-34f, 68f), Offset(34f, 68f),
                )
                standoffs.forEach { p ->
                    val top = Offset(p.x + pxOff, p.y + pyOff)
                    drawLine(Color(0xB394A3B8), p, top, 2f)
                    drawCircle(Color(0xFF94A3B8), 3.2f, top)
                    drawCircle(acc, 5.5f, top, style = Stroke(1f))
                }

                // 上层亚克力板（带 2.5D 视差偏移）
                withTransform({ translate(pxOff, pyOff) }) {
                    val upperPath = buildChamferPath(-35f, -82f, 70f, 164f, 8f)
                    drawPath(upperPath, color = Color(0x66141C2A))
                    drawPath(upperPath, color = acc.copy(alpha = 0.42f), style = Stroke(1.3f))

                    // ESP32-S3 + IMU 100Hz 芯片盒
                    val mcuPath = buildChamferPath(-25f, -56f, 50f, 32f, 3f)
                    drawPath(mcuPath, color = Color(0xE00C2622))
                    drawPath(mcuPath, color = acc.copy(alpha = 0.68f), style = Stroke(1.1f))
                    drawCanvasText(paintBoldCenter, "ESP32-S3", 0f, -41f, Color(0xD8F3F6FA), 7.5f)
                    drawCanvasText(
                        paintBoldCenter,
                        if (telemetry.imuOk) "IMU 100Hz" else "IMU ERR",
                        0f, -30f,
                        if (telemetry.imuOk) MechaSafetyColors.Ok else MechaSafetyColors.Danger,
                        7.2f,
                    )

                    // 3010 5 叶散热风扇 + 外圈 PWM 弧
                    val fanCenter = Offset(0f, 6f)
                    drawCircle(acc.copy(alpha = 0.48f), 21f, fanCenter, style = Stroke(1.2f))
                    drawArc(
                        color = acc,
                        startAngle = -90f,
                        sweepAngle = 360f * (st.fanDutyPct / 100f).coerceIn(0f, 1f),
                        useCenter = false,
                        topLeft = Offset(-24f, 6f - 24f),
                        size = Size(48f, 48f),
                        style = Stroke(2.4f),
                    )
                    val fanDeg = (t * (st.fanDutyPct * 14f + 26f)) % 360f
                    rotate(degrees = fanDeg, pivot = fanCenter) {
                        for (b in 0 until 5) {
                            rotate(degrees = b * 72f, pivot = fanCenter) {
                                val blade = Path().apply {
                                    moveTo(0f, 6f - 3f)
                                    lineTo(17f, 6f - 6f)
                                    lineTo(15f, 6f + 3f)
                                    lineTo(0f, 6f + 2f)
                                    close()
                                }
                                drawPath(blade, color = acc.copy(alpha = 0.65f))
                            }
                        }
                    }
                    drawCircle(Color(0xFF0A0D12), 5f, fanCenter)
                    drawCircle(acc, 5f, fanCenter, style = Stroke(1.2f))

                    // 3S LiPo 电池包读数
                    val batPath = buildChamferPath(-24f, 38f, 48f, 28f, 3f)
                    drawPath(batPath, color = Color(0xE00F172A))
                    drawPath(batPath, color = Color(0x7394A3B8), style = Stroke(1f))
                    val batRatio = ((telemetry.vbat - 9.9f) / (12.6f - 9.9f)).coerceIn(0f, 1f)
                    drawRect(
                        color = if (batRatio < 0.2f) MechaSafetyColors.Warn else MechaSafetyColors.Ok,
                        topLeft = Offset(-20f, 58f),
                        size = Size(40f * batRatio, 4f),
                    )
                    drawCanvasText(paintBoldCenter, String.format("%.1fV", telemetry.vbat), 0f, 51f, Color(0xFFE2E8F0), 8f)
                }

                // 三区 LED 实车同步（前 1×16、侧 2×16、尾 4×18 + 四角转向）
                val safetyCol = resolveChassisSafetyColor(st, t)
                val frontCol = safetyCol ?: st.carPrimaryColor
                val sideCol = safetyCol ?: if (st.carBgColor == Color(0xFF000000)) st.carPrimaryColor else st.carBgColor
                val rearCol = when {
                    safetyCol != null -> safetyCol
                    st.handbrakeActive -> MechaSafetyColors.Warn
                    st.brakeActive -> LightingStateColors.brake
                    avgSignedRpm < -20f -> LightingStateColors.reverse
                    else -> st.carSecondaryColor
                }

                // (a) 前灯 1×16
                val scanIdx = ((sin(t * 4.5f) * 0.5f + 0.5f) * 15f).toInt()
                for (i in 0 until 16) {
                    val px = -38f + i * 4.9f
                    val col = when {
                        safetyCol != null -> safetyCol
                        st.lightMode == 3 -> if ((i < 8) == (sin(t * 14f) > 0f)) MechaSafetyColors.Danger else Color(0xFF1D7CFF)
                        st.lightMode == 10 -> frontCol.copy(alpha = (1f - abs(i - scanIdx) * 0.25f).coerceIn(0.2f, 1f))
                        else -> frontCol
                    }
                    drawRect(col, Offset(px, -104f), Size(3.6f, 5f))
                }

                // (b) 两侧底盘 2×16
                for (sideX in listOf(-47f, 44f)) {
                    for (i in 0 until 16) {
                        val py = -58f + i * 7.4f
                        val wave = (0.55f + 0.45f * sin(t * 5f - i * 0.4f)).coerceIn(0.3f, 1f)
                        drawRect(sideCol.copy(alpha = wave), Offset(sideX, py), Size(3f, 5f))
                    }
                }

                // (c) 尾灯 4×18 缩略矩阵
                val matW = 72f; val matH = 11f; val matX = -36f; val matY = 96.5f
                drawRect(Color(0xFF060709), Offset(matX - 1f, matY - 1f), Size(matW + 2f, matH + 2f))
                val cW = matW / 18f; val cH = matH / 4f
                for (r in 0 until 4) {
                    val line = st.matrixRows.getOrElse(r) { "" }
                    for (c in 0 until 18) {
                        val lit = c < line.length && line[c] == '1'
                        val col = when {
                            safetyCol != null || st.handbrakeActive || st.brakeActive || avgSignedRpm < -20f -> rearCol
                            st.matrixEnabled -> if (lit) st.matrixColor else Color(0xFF161B24)
                            else -> rearCol.copy(alpha = 0.78f)
                        }
                        drawRect(col, Offset(matX + c * cW + 0.4f, matY + r * cH + 0.4f), Size(cW - 0.8f, cH - 0.8f))
                    }
                }

                // (d) 四角转向灯
                if (st.turnMode != 0 && ((t * 3f).toInt() % 2 == 0)) {
                    if (st.turnMode == 1 || st.turnMode == 3) {
                        drawRect(LightingStateColors.turn, Offset(-51f, -104f), Size(10f, 6f))
                        drawRect(LightingStateColors.turn, Offset(-52f, 97f), Size(12f, 8f))
                    }
                    if (st.turnMode == 2 || st.turnMode == 3) {
                        drawRect(LightingStateColors.turn, Offset(41f, -104f), Size(10f, 6f))
                        drawRect(LightingStateColors.turn, Offset(40f, 97f), Size(12f, 8f))
                    }
                }

                // 4WD 固定 0° 差速车轮 + 外侧 RPM 柱 + 推力箭头 + 标签
                data class WhDef(val k: String, val idx: Int, val x: Float, val y: Float, val side: Float)
                val wheels = listOf(
                    WhDef("FL", 0, -58f, -64f, -1f),
                    WhDef("FR", 1, 58f, -64f, 1f),
                    WhDef("RL", 2, -58f, 66f, -1f),
                    WhDef("RR", 3, 58f, 66f, 1f),
                )
                wheels.forEach { wh ->
                    val signedRpm = st.wheelRpm[wh.idx]
                    val absRpm = abs(signedRpm)
                    val rpmRatio = (absRpm / 440f).coerceIn(0f, 1f)
                    val isRearLock = st.handbrakeActive && wh.idx >= 2
                    val isRev = signedRpm < -5f
                    val whCol = when {
                        isRearLock -> MechaSafetyColors.Warn
                        isRev -> Color(0xFF00E5FF)
                        abs(st.slipEstDeg) > 14f && wh.idx >= 2 -> acc2
                        else -> acc
                    }

                    withTransform({ translate(wh.x, wh.y) }) {
                        val tire = buildChamferPath(-11f, -22f, 22f, 44f, 4f)
                        drawPath(tire, color = if (isRearLock) Color(0x40FF9900) else Color(0xFF0D1118))
                        drawPath(tire, color = if (absRpm > 5f || isRearLock) whCol else Color(0xFF4B5563), style = Stroke(1.8f))

                        // 滚动胎纹
                        clipRect(-9f, -19f, 9f, 19f) {
                            val ph = if (isRearLock) 0f else (((t * signedRpm * 0.14f) % 10f) + 10f) % 10f
                            var ty = -28f + ph
                            while (ty < 28f) {
                                drawLine(whCol.copy(alpha = 0.55f), Offset(-9f, ty), Offset(9f, ty), 1.6f)
                                ty += 10f
                            }
                        }

                        // 差速推力箭头
                        if (absRpm > 20f && !isRearLock) {
                            val dirY = if (signedRpm > 0f) -1f else 1f
                            val len = 10f + rpmRatio * 18f
                            drawLine(whCol, Offset(0f, dirY * 24f), Offset(0f, dirY * (24f + len)), 2f)
                            val arrow = Path().apply {
                                moveTo(0f, dirY * (27f + len))
                                lineTo(-4f, dirY * (21f + len))
                                lineTo(4f, dirY * (21f + len))
                                close()
                            }
                            drawPath(arrow, color = whCol)
                        }
                    }

                    // 轮旁竖直 RPM 柱
                    val bx = wh.x + wh.side * 20f
                    val by = wh.y - 20f
                    drawRect(Color(0xD80F141C), Offset(bx - 2.5f, by), Size(5f, 40f))
                    val fillH = if (isRearLock) 40f else 40f * rpmRatio
                    drawRect(whCol, Offset(bx - 2.5f, by + (40f - fillH)), Size(5f, fillH))

                    if (!compactOsd) {
                        val tx = wh.x + wh.side * 28f
                        val align = if (wh.side < 0f) Paint.Align.RIGHT else Paint.Align.LEFT
                        drawCanvasText(
                            paint = paintBoldSide,
                            text = if (isRearLock) "LOCK" else "${signedRpm.toInt()}",
                            x = tx,
                            y = wh.y + 3f,
                            color = if (isRearLock) MechaSafetyColors.Warn else if (isRev) Color(0xFF00E5FF) else Color(0xCCF3F6FA),
                            textSizePx = 9f,
                            align = align,
                        )
                        drawCanvasText(
                            paint = paintBoldSide,
                            text = wh.k,
                            x = tx,
                            y = wh.y - 8f,
                            color = Color(0xA68E9BAE),
                            textSizePx = 7.5f,
                            align = align,
                        )
                    }
                }
            }

            // 4. 视口四角呼吸 L 型霓虹角标（1:1 `.vp-corner`）
            val cornerLen = 18f * density
            val cornerCol = if (driftHot) acc2 else acc
            val cornerAlpha = if (fxLite) 0.85f else (0.72f + 0.28f * sin(t * 2.2f))
            val cStroke = 2.2f * density
            val cCol = cornerCol.copy(alpha = cornerAlpha)
            // TL
            drawLine(cCol, Offset(0f, cStroke * 0.5f), Offset(cornerLen, cStroke * 0.5f), cStroke)
            drawLine(cCol, Offset(cStroke * 0.5f, 0f), Offset(cStroke * 0.5f, cornerLen), cStroke)
            // TR
            drawLine(cCol, Offset(w - cornerLen, cStroke * 0.5f), Offset(w, cStroke * 0.5f), cStroke)
            drawLine(cCol, Offset(w - cStroke * 0.5f, 0f), Offset(w - cStroke * 0.5f, cornerLen), cStroke)
            // BL
            drawLine(cCol, Offset(0f, h - cStroke * 0.5f), Offset(cornerLen, h - cStroke * 0.5f), cStroke)
            drawLine(cCol, Offset(cStroke * 0.5f, h - cornerLen), Offset(cStroke * 0.5f, h), cStroke)
            // BR
            drawLine(cCol, Offset(w - cornerLen, h - cStroke * 0.5f), Offset(w, h - cStroke * 0.5f), cStroke)
            drawLine(cCol, Offset(w - cStroke * 0.5f, h - cornerLen), Offset(w - cStroke * 0.5f, h), cStroke)
        }

        // 手机四角毛玻璃 OSD / 平板左下战术角标
        val avgRpm = telemetry.wheelRpm.average().toInt()
        if (compactOsd) {
            OsdCornerBadge("PWR", String.format("%.2fV · %.1fA", telemetry.vbat, telemetry.curr), MechaSafetyColors.Ok, Modifier.align(Alignment.TopStart).padding(6.dp))
            OsdCornerBadge("4WD", "$avgRpm RPM", palette.accent, Modifier.align(Alignment.TopEnd).padding(6.dp))
            OsdCornerBadge("IMU", String.format("SLIP %+.1f° · YAW %+.0f°/s", telemetry.slipEstDeg, telemetry.yawRateDps), palette.accent2, Modifier.align(Alignment.BottomStart).padding(6.dp))
            OsdCornerBadge("SYS", "${driveMode.mechaShortLabel()} · G$gear · ${telemetry.latUs / 1000}ms", MechaSurfaces.TextSub, Modifier.align(Alignment.BottomEnd).padding(6.dp))
        } else {
            val paintBoldCenter = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }
    val paintBoldSide = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }

    Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
                    .background(Color(0xC8060709))
                    .border(1.dp, MechaSurfaces.BorderDim)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "IMU 陀螺仪姿态底盘 · 四驱差速无舵机",
                    color = MechaSurfaces.TextSub,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

private fun buildChamferPath(x: Float, y: Float, w: Float, h: Float, c: Float): Path = Path().apply {
    moveTo(x + c, y)
    lineTo(x + w - c, y)
    lineTo(x + w, y + c)
    lineTo(x + w, y + h - c)
    lineTo(x + w - c, y + h)
    lineTo(x + c, y + h)
    lineTo(x, y + h - c)
    lineTo(x, y + c)
    close()
}

private fun DrawScope.drawCanvasText(
    paint: Paint,
    text: String,
    x: Float,
    y: Float,
    color: Color,
    textSizePx: Float,
    align: Paint.Align = Paint.Align.CENTER,
) {
    drawIntoCanvas { canvas ->
        paint.color = color.toArgb()
        paint.textSize = textSizePx
        paint.textAlign = align
        canvas.nativeCanvas.drawText(text, x, y, paint)
    }
}

@Composable
private fun OsdCornerBadge(
    title: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(MechaChamferShape(4.dp))
            .background(Color(0xD6060709))
            .border(1.dp, MechaSurfaces.BorderMid, MechaChamferShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = "$title $value",
            color = accent,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

private fun resolveChassisSafetyColor(st: MechaViewportRenderState, t: Float): Color? = when (st.safetyState) {
    SafetyState.FAULT_LATCHED -> {
        val strobeOn = ((t * 4f).toInt() % 2 == 0)
        if (strobeOn) MechaSafetyColors.Danger else Color(0xFF440812)
    }
    SafetyState.LOCKED -> {
        val breath = (sin(t * 1.57f) * 0.5f + 0.5f) * 0.45f + 0.45f
        MechaSafetyColors.Locked.copy(alpha = breath)
    }
    else -> null
}

fun DriveModePreset.mechaShortLabel(): String = when (this) {
    DriveModePreset.DRIFT_STREET -> "街道"
    DriveModePreset.DRIFT_NORMAL -> "常规"
    DriveModePreset.DRIFT_AVCS -> "AVCS"
    else -> this.displayName.take(4)
}
