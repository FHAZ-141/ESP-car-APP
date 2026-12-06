package com.esp32car.rc.ui.spatial

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.esp32car.rc.ui.theme.LocalSpatialPalette
import com.esp32car.rc.ui.theme.SpatialTypography
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 空间玻璃双阻尼精密虚拟摇杆（零父树重组）：
 * - 触摸偏移仅驱动内部 Canvas 重绘，不引起外层布局重组。
 * - 支持多指并发（左右摇杆各自独立 pointerInput）。
 * - 松手/取消手势时立即归零并触发 [onMove](0f, 0f)。
 */
@Composable
fun SpatialPrecisionJoystick(
    title: String,
    subtitle: String,
    size: Dp,
    onMove: (x: Float, y: Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpatialPalette.current
    var normX by remember { mutableFloatStateOf(0f) }
    var normY by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .pointerInput(Unit) {
                    val radiusPx = (this.size.width.coerceAtMost(this.size.height) * 0.36f).coerceAtLeast(1f)
                    val centerX = this.size.width / 2f
                    val centerY = this.size.height / 2f

                    coroutineScope {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var curX = 0f
                            var curY = 0f

                            fun dispatch(pos: Offset) {
                                val dx = pos.x - centerX
                                val dy = pos.y - centerY
                                val dist = hypot(dx, dy)
                                val clamped = if (dist > radiusPx) radiusPx / dist else 1f
                                val nx = ((dx * clamped) / radiusPx).coerceIn(-1f, 1f)
                                val ny = (-(dy * clamped) / radiusPx).coerceIn(-1f, 1f) // 向上为正
                                curX = nx
                                curY = ny
                                normX = nx
                                normY = ny
                                onMove(nx, ny)
                            }
                            dispatch(down.position)
                            down.consume()

                            // 按住稳住不动时每 200ms 持续刷新触控心跳，防止超过 1.2s 被死手看门狗误切断。
                            val heartbeatJob = launch {
                                while (isActive) {
                                    delay(200L)
                                    onMove(curX, curY)
                                }
                            }
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id }
                                    if (change == null || !change.pressed) {
                                        break
                                    }
                                    dispatch(change.position)
                                    change.consume()
                                }
                            } finally {
                                heartbeatJob.cancel()
                                normX = 0f
                                normY = 0f
                                onMove(0f, 0f)
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = this.size.width / 2f
                val cy = this.size.height / 2f
                val outerR = this.size.minDimension * 0.46f
                val travelR = this.size.minDimension * 0.34f
                val thumbR = this.size.minDimension * 0.175f

                // 玻璃底座
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            palette.glassSurfaceElevated.copy(alpha = 0.72f),
                            palette.glassSurface.copy(alpha = 0.55f),
                            Color.Transparent
                        ),
                        center = Offset(cx, cy),
                        radius = outerR * 1.05f
                    ),
                    radius = outerR,
                    center = Offset(cx, cy)
                )

                // 外圈渐变高光环
                drawCircle(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            palette.primaryAccent.copy(alpha = 0.55f),
                            Color.White.copy(alpha = 0.16f),
                            palette.secondaryAccent.copy(alpha = 0.45f),
                            palette.primaryAccent.copy(alpha = 0.55f)
                        ),
                        center = Offset(cx, cy)
                    ),
                    radius = outerR,
                    center = Offset(cx, cy),
                    style = Stroke(width = 1.6.dp.toPx())
                )

                // 光学十字准星与 12 点位刻度
                for (i in 0 until 12) {
                    val rad = i * 30.0 * PI / 180.0
                    val r0 = outerR * if (i % 3 == 0) 0.80f else 0.88f
                    drawLine(
                        color = if (i % 3 == 0) palette.primaryAccent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.18f),
                        start = Offset(cx + (cos(rad) * r0).toFloat(), cy + (sin(rad) * r0).toFloat()),
                        end = Offset(cx + (cos(rad) * outerR * 0.96f).toFloat(), cy + (sin(rad) * outerR * 0.96f).toFloat()),
                        strokeWidth = if (i % 3 == 0) 1.8.dp.toPx() else 1.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }

                // 中心死区环
                drawCircle(
                    color = Color.White.copy(alpha = 0.12f),
                    radius = outerR * 0.24f,
                    center = Offset(cx, cy),
                    style = Stroke(width = 1.dp.toPx())
                )

                val thumbX = cx + normX * travelR
                val thumbY = cy - normY * travelR
                val mag = hypot(normX, normY).coerceIn(0f, 1f)

                // 推力光束连线
                if (mag > 0.04f) {
                    drawLine(
                        brush = Brush.linearGradient(
                            colors = listOf(palette.primaryAccent.copy(alpha = 0.15f), palette.primaryAccent),
                            start = Offset(cx, cy),
                            end = Offset(thumbX, thumbY)
                        ),
                        start = Offset(cx, cy),
                        end = Offset(thumbX, thumbY),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }

                // 摇杆球体光晕
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            palette.primaryAccent.copy(alpha = 0.35f + 0.35f * mag),
                            Color.Transparent
                        ),
                        center = Offset(thumbX, thumbY),
                        radius = thumbR * 1.65f
                    ),
                    radius = thumbR * 1.65f,
                    center = Offset(thumbX, thumbY)
                )

                // 金属玻璃质感摇杆帽
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.92f),
                            palette.primaryAccent.copy(alpha = 0.85f),
                            palette.glassSurfaceElevated
                        ),
                        center = Offset(thumbX - thumbR * 0.25f, thumbY - thumbR * 0.25f),
                        radius = thumbR * 1.25f
                    ),
                    radius = thumbR,
                    center = Offset(thumbX, thumbY)
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.72f),
                    radius = thumbR,
                    center = Offset(thumbX, thumbY),
                    style = Stroke(width = 1.4.dp.toPx())
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = title,
            style = SpatialTypography.pillTitle,
            color = palette.textPrimary,
            maxLines = 1
        )
        Text(
            text = subtitle,
            style = SpatialTypography.labelMicro,
            color = palette.textMuted,
            maxLines = 1
        )
    }
}
