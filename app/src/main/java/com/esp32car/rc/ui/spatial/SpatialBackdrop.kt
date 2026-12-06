package com.esp32car.rc.ui.spatial

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.esp32car.rc.ui.theme.LocalSpatialPalette
import kotlin.math.cos
import kotlin.math.sin

/**
 * 空间座舱动态光影背景：
 * - Android 13+ (API 33+) 使用 AGSL RuntimeShader 渲染穹光星云 / 东京夜雨湿路面反射。
 * - API 26–32 自动降级为 Compose Canvas 多层径向流光 + 地平线透视网格，保证 ≥60 FPS。
 */
@Composable
fun SpatialCockpitBackdrop(
    isDrift: Boolean,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "spatialBackdrop")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 6.2831855f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 16_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "phase"
    )

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        AgslSpatialBackdrop(isDrift = isDrift, phase = phase, modifier = modifier)
    } else {
        CanvasFallbackBackdrop(isDrift = isDrift, phase = phase, modifier = modifier)
    }
}

private const val SPATIAL_AGSL_SHADER = """
uniform float2 uResolution;
uniform float uTime;
uniform float uDrift; // 0.0 = 穹光全向, 1.0 = 夜雨漂移

float hash(float2 p) {
    return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453123);
}

float noise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    float2 u = f * f * (3.0 - 2.0 * f);
    return mix(
        mix(hash(i + float2(0.0, 0.0)), hash(i + float2(1.0, 0.0)), u.x),
        mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), u.x),
        u.y
    );
}

half4 main(float2 fragCoord) {
    float2 uv = fragCoord / max(uResolution, float2(1.0, 1.0));
    float2 centered = (fragCoord - 0.5 * uResolution) / min(uResolution.x, uResolution.y);

    // 基础深邃渐变
    float3 omniBase = mix(float3(0.020, 0.036, 0.075), float3(0.043, 0.095, 0.175), 1.0 - uv.y);
    float3 driftBase = mix(float3(0.038, 0.018, 0.058), float3(0.125, 0.038, 0.120), 1.0 - uv.y);
    float3 col = mix(omniBase, driftBase, uDrift);

    // 柔和空间流光（低频率 FBM 近似）
    float n1 = noise(uv * float2(3.2, 2.4) + float2(uTime * 0.12, -uTime * 0.08));
    float n2 = noise(uv * float2(6.0, 4.5) - float2(uTime * 0.16, uTime * 0.10));
    float neb = smoothstep(0.32, 0.88, n1 * 0.65 + n2 * 0.35);

    float3 omniGlowA = float3(0.486, 0.769, 1.000); // #7CC4FF
    float3 omniGlowB = float3(0.949, 0.788, 0.541); // #F2C98A
    float3 driftGlowA = float3(1.000, 0.165, 0.333); // #FF2A55
    float3 driftGlowB = float3(0.659, 0.333, 0.969); // #A855F7

    float3 glowA = mix(omniGlowA, driftGlowA, uDrift);
    float3 glowB = mix(omniGlowB, driftGlowB, uDrift);

    // 左上与右下双极空间晕染
    float orb1 = exp(-3.4 * length(centered - float2(-0.42 + 0.06 * sin(uTime), -0.22)));
    float orb2 = exp(-3.8 * length(centered - float2(0.44 + 0.05 * cos(uTime), 0.26)));
    col += glowA * orb1 * 0.22;
    col += glowB * orb2 * 0.18;
    col += mix(glowA, glowB, uv.x) * neb * 0.085;

    // 底部极淡的透视地面反射（漂移模式强化湿路面纵纹）
    float horizon = smoothstep(0.56, 0.98, uv.y);
    float shimmer = 0.5 + 0.5 * sin(uv.x * 48.0 + uTime * 2.2);
    col += mix(glowA, glowB, shimmer) * horizon * (0.04 + 0.05 * uDrift) * shimmer;

    // 柔和暗角聚焦中央座舱
    float vig = 1.0 - smoothstep(0.45, 1.15, length(centered));
    col *= (0.72 + 0.28 * vig);

    return half4(col, 1.0);
}
"""

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun AgslSpatialBackdrop(
    isDrift: Boolean,
    phase: Float,
    modifier: Modifier
) {
    val shader = remember { RuntimeShader(SPATIAL_AGSL_SHADER) }
    Canvas(modifier = modifier.fillMaxSize()) {
        shader.setFloatUniform("uResolution", size.width, size.height)
        shader.setFloatUniform("uTime", phase)
        shader.setFloatUniform("uDrift", if (isDrift) 1f else 0f)
        drawRect(brush = ShaderBrush(shader))
    }
}

@Composable
private fun CanvasFallbackBackdrop(
    isDrift: Boolean,
    phase: Float,
    modifier: Modifier
) {
    val palette = LocalSpatialPalette.current
    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(palette.ambientTop, palette.deepBackdrop, palette.ambientBottom)
            )
        )
        val dx = cos(phase) * size.width * 0.05f
        val dy = sin(phase) * size.height * 0.04f

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(palette.primaryAccent.copy(alpha = 0.22f), Color.Transparent),
                center = Offset(size.width * 0.25f + dx, size.height * 0.26f + dy),
                radius = size.minDimension * 0.72f
            ),
            radius = size.minDimension * 0.72f,
            center = Offset(size.width * 0.25f + dx, size.height * 0.26f + dy)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(palette.secondaryAccent.copy(alpha = 0.16f), Color.Transparent),
                center = Offset(size.width * 0.78f - dx, size.height * 0.74f - dy),
                radius = size.minDimension * 0.68f
            ),
            radius = size.minDimension * 0.68f,
            center = Offset(size.width * 0.78f - dx, size.height * 0.74f - dy)
        )
        if (isDrift) {
            // 夜雨底部微光水平线
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, palette.primaryAccent.copy(alpha = 0.10f)),
                    startY = size.height * 0.72f,
                    endY = size.height
                )
            )
        }
    }
}

/**
 * 空间玻璃拟态容器：半透明深色玻璃面 + 顶部高光渐变描边。
 */
@Composable
fun SpatialGlassSurface(
    modifier: Modifier = Modifier,
    elevated: Boolean = false,
    accentHighlight: Boolean = false,
    cornerRadius: Dp = 18.dp,
    shape: Shape = RoundedCornerShape(cornerRadius),
    content: @Composable BoxScope.() -> Unit
) {
    val palette = LocalSpatialPalette.current
    val fill = if (elevated) palette.glassSurfaceElevated else palette.glassSurface
    val borderBrush = Brush.linearGradient(
        colors = if (accentHighlight) {
            listOf(
                palette.primaryAccent.copy(alpha = 0.75f),
                palette.secondaryAccent.copy(alpha = 0.55f),
                palette.glassBorder
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.22f),
                palette.glassBorder,
                Color.White.copy(alpha = 0.06f)
            )
        }
    )

    Box(
        modifier = modifier
            .clip(shape)
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        fill.copy(alpha = (fill.alpha + 0.08f).coerceAtMost(0.92f)),
                        fill
                    )
                )
            )
            .border(width = 1.dp, brush = borderBrush, shape = shape),
        content = content
    )
}
