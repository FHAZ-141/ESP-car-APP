package com.esp32car.rc.ui.spatial

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.esp32car.rc.model.FaultMask
import com.esp32car.rc.model.OtaState
import com.esp32car.rc.model.SafetyState
import com.esp32car.rc.ui.theme.LocalSpatialPalette
import com.esp32car.rc.ui.theme.SpatialTypography
import com.esp32car.rc.vm.CarViewModel
import kotlin.math.roundToInt

/**
 * 空间玻璃指挥舱面板（自适应容器：平板 7:5 横屏作为右侧 Split-Pane 常驻分栏；手机端作为居中玻璃悬浮抽屉）。
 *
 * [tab]：0 = 灯效·风扇·蜂鸣器，1 = 标定·诊断·连接，2 = 双源 OTA 更新中心。
 */
@Composable
fun SpatialControlPanel(
    vm: CarViewModel,
    tab: Int,
    onTabChange: (Int) -> Unit,
    onClose: () -> Unit,
    isSplitPane: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpatialPalette.current
    val titles = listOf("灯效 · 风扇", "标定 · 诊断", "OTA 更新")

    SpatialGlassSurface(
        modifier = modifier,
        elevated = true,
        accentHighlight = true,
        cornerRadius = if (isSplitPane) 20.dp else 22.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 顶部 Tab 切换与关闭按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    titles.forEachIndexed { idx, label ->
                        SpatialSelectablePill(
                            text = label,
                            selected = tab == idx,
                            onClick = { onTabChange(idx) }
                        )
                    }
                }
                SpatialSelectablePill(
                    text = if (isSplitPane) "收起" else "✕",
                    selected = false,
                    onClick = onClose
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (tab) {
                    0 -> LightFanBuzzerPane(vm)
                    1 -> CalibrationDiagPane(vm)
                    else -> OtaUpdatePane(vm)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LightFanBuzzerPane(vm: CarViewModel) {
    val palette = LocalSpatialPalette.current
    val cfg by vm.configOta.collectAsState()
    val drive by vm.driveConfig.collectAsState()
    val vpnActive by vm.vpnActive.collectAsState()

    val lightModes = listOf(
        "0 穹光呼吸",
        "1 星轨流光",
        "2 夜雨烈焰",
        "3 警灯双闪",
        "4 自定义",
        "5 赛博脉冲",
        "6 极光波浪",
        "7 赛道遥测"
    )
    val turnModes = listOf("关闭", "左转流水", "右转流水", "应急双闪")
    val brightPresets = listOf("15%" to 38, "45%" to 115, "75%" to 191, "100%" to 255)
    val fanPresets = listOf(0, 35, 60, 100)

    var sliderBright by remember(cfg.lightBrightness) { mutableIntStateOf(cfg.lightBrightness) }
    var lastBrightSendMs by remember { mutableLongStateOf(0L) }

    // 1) 模式联动与状态映射卡片
    SectionHeader("模式联动与状态叠层")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .border(
                1.dp,
                if (cfg.autoSyncLightWithMode) palette.armedGreen.copy(alpha = 0.45f)
                else Color.White.copy(alpha = 0.14f),
                RoundedCornerShape(14.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (cfg.autoSyncLightWithMode) "模式联动已开启（手柄 Y 键 / UI 切换同步）"
                    else "当前为手动灯效（切换驾驶模式不改灯）",
                    style = SpatialTypography.pillTitle,
                    color = if (cfg.autoSyncLightWithMode) palette.armedGreen else palette.textSecondary
                )
                val activeDesc = when {
                    drive.profile == 0 && drive.headless -> "当前：麦轮无头 → 5 赛博脉冲"
                    drive.profile == 0 -> "当前：麦轮有头 → 0 穹光呼吸"
                    drive.mode == 2 -> "当前：正常差速 → 1 星轨流光"
                    else -> "当前：Forza 甩尾 → 2 夜雨烈焰"
                }
                Text(
                    text = activeDesc,
                    style = SpatialTypography.telemetryCompact,
                    color = palette.primaryAccent
                )
            }
            SpatialSelectablePill(
                text = if (cfg.autoSyncLightWithMode) "联动:开" else "联动:关",
                selected = cfg.autoSyncLightWithMode,
                onClick = { vm.setAutoSyncLightWithMode(!cfg.autoSyncLightWithMode) }
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                "麦轮有头→穹光",
                "麦轮无头→赛博",
                "正常差速→星轨",
                "Forza→烈焰"
            ).forEach { tag ->
                Text(
                    text = tag,
                    style = SpatialTypography.telemetryCompact,
                    color = palette.textSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.06f))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
        Text(
            text = "叠层优先级：故障红闪 > 欠压四角 > 刹车红尾(避让转向) > 转向琥珀 > 倒车冰白 > 甩尾箭头",
            style = SpatialTypography.telemetryCompact,
            color = palette.textSecondary
        )
        if (vpnActive) {
            Text(
                text = "⚠ 检测到系统 VPN 运行中：控车已绑定小车 Wi-Fi；若无外网请开启系统双通道或临时关闭 VPN",
                style = SpatialTypography.telemetryCompact,
                color = palette.warningAmber
            )
        }
    }

    // 2) 基础灯效模式选择 (0..7)
    SectionHeader("WS2812B 120 颗空间灯效 (8 套)")
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        lightModes.forEachIndexed { idx, name ->
            SpatialSelectablePill(
                text = name,
                selected = cfg.lightMode == idx,
                onClick = { vm.setLight(mode = idx, disableAutoSync = true) }
            )
        }
    }

    if (cfg.lightMode == 4) {
        CustomLightEditorCard(
            colorHex = cfg.lightColorHex,
            pattern = cfg.lightPattern,
            speed = cfg.lightSpeed,
            onColorChange = { hex -> vm.setLight(mode = 4, color = hex, disableAutoSync = true) },
            onPatternChange = { pat -> vm.setLight(mode = 4, pattern = pat, disableAutoSync = true) },
            onSpeedChange = { spd -> vm.setLight(mode = 4, speed = spd, disableAutoSync = true) }
        )
    }

    // 3) 转向与亮度分组卡片
    SectionHeader("转向灯语与亮度控制")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            turnModes.forEachIndexed { idx, name ->
                SpatialSelectablePill(
                    text = name,
                    selected = cfg.turnSignal == idx,
                    onClick = { vm.setLight(mode = cfg.lightMode, brightness = sliderBright, turn = idx) }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("灯带亮度（感知曲线）", style = SpatialTypography.pillTitle, color = palette.textSecondary)
            Text(
                "$sliderBright / 255 (${(sliderBright * 100f / 255f).roundToInt()}%)",
                style = SpatialTypography.telemetryCompact,
                color = palette.primaryAccent
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            brightPresets.forEach { (label, valByte) ->
                SpatialSelectablePill(
                    text = label,
                    selected = kotlin.math.abs(sliderBright - valByte) <= 6,
                    onClick = {
                        sliderBright = valByte
                        vm.setLight(mode = cfg.lightMode, brightness = valByte, turn = cfg.turnSignal)
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Slider(
            value = sliderBright.toFloat(),
            onValueChange = { raw ->
                val v = raw.roundToInt().coerceIn(0, 255)
                sliderBright = v
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastBrightSendMs >= 60L) {
                    lastBrightSendMs = now
                    vm.setLight(mode = cfg.lightMode, brightness = v, turn = cfg.turnSignal)
                }
            },
            onValueChangeFinished = {
                vm.setLight(mode = cfg.lightMode, brightness = sliderBright, turn = cfg.turnSignal)
            },
            valueRange = 0f..255f,
            colors = SliderDefaults.colors(
                thumbColor = palette.primaryAccent,
                activeTrackColor = palette.primaryAccent,
                inactiveTrackColor = Color.White.copy(alpha = 0.14f)
            )
        )
    }

    // 4) 散热风扇与蜂鸣器
    SectionHeader("3010 散热风扇 · 手动 50Hz 软 PWM（无温控/无测速）")
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        fanPresets.forEach { pct ->
            SpatialSelectablePill(
                text = if (pct == 0) "停转 0%" else "$pct%",
                selected = cfg.fanDutyPct == pct,
                onClick = { vm.setFanDuty(pct) },
                modifier = Modifier.weight(1f)
            )
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text("手动占空比", style = SpatialTypography.pillTitle, color = palette.textSecondary)
        Text("${cfg.fanDutyPct}%", style = SpatialTypography.telemetryValue, color = palette.secondaryAccent)
    }
    Slider(
        value = cfg.fanDutyPct.toFloat(),
        onValueChange = { vm.setFanDuty(it.roundToInt()) },
        valueRange = 0f..100f,
        colors = SliderDefaults.colors(
            thumbColor = palette.secondaryAccent,
            activeTrackColor = palette.secondaryAccent,
            inactiveTrackColor = Color.White.copy(alpha = 0.14f)
        )
    )

    SectionHeader("B1 无源蜂鸣器（GPIO 40）")
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SpatialActionButton(text = "🔊 喇叭短鸣", accent = palette.primaryAccent, onClick = { vm.playHorn() })
        SpatialActionButton(text = "⚠️ 双短鸣警示", accent = palette.warningAmber, onClick = { vm.playWarnBeep() })
        SpatialActionButton(text = "🎵 演奏《春日影》", accent = palette.secondaryAccent, onClick = { vm.playHaruhikage() })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomLightEditorCard(
    colorHex: String,
    pattern: Int,
    speed: Int,
    onColorChange: (String) -> Unit,
    onPatternChange: (Int) -> Unit,
    onSpeedChange: (Int) -> Unit
) {
    val palette = LocalSpatialPalette.current
    val presets = listOf(
        "冰蓝" to "#00D4FF",
        "烈焰红" to "#FF2A4B",
        "极光绿" to "#00E676",
        "赛博紫" to "#B347FF",
        "琥珀金" to "#FFB300",
        "纯白" to "#FFFFFF"
    )
    val patterns = listOf("0 常亮", "1 呼吸", "2 跑马", "3 彩虹")

    val rgb = remember(colorHex) { parseHexRgb(colorHex) }
    val previewColor = Color(rgb.first, rgb.second, rgb.third)
    var hexInput by remember(colorHex) { mutableStateOf(colorHex) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .border(1.dp, previewColor.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(previewColor)
                        .border(1.dp, Color.White.copy(alpha = 0.7f), CircleShape)
                )
                Text("自定义灯效参数 (mode=4)", style = SpatialTypography.pillTitle, color = palette.textPrimary)
            }
            Text(colorHex.uppercase(), style = SpatialTypography.telemetryCompact, color = previewColor)
        }

        // 预设色块快捷选择
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            presets.forEach { (name, hex) ->
                val pRgb = parseHexRgb(hex)
                val swatchColor = Color(pRgb.first, pRgb.second, pRgb.third)
                val selected = colorHex.equals(hex, ignoreCase = true)
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            if (selected) swatchColor.copy(alpha = 0.24f)
                            else Color.White.copy(alpha = 0.05f)
                        )
                        .border(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) swatchColor else Color.White.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(999.dp)
                        )
                        .clickable {
                            hexInput = hex
                            onColorChange(hex)
                        }
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(swatchColor)
                            .border(1.dp, Color.White.copy(alpha = 0.65f), CircleShape)
                    )
                    Text(
                        text = name,
                        style = SpatialTypography.telemetryCompact,
                        color = if (selected) palette.textPrimary else palette.textSecondary
                    )
                }
            }
        }

        // RGB 三通道微调 + Hex 直输
        RgbChannelSlider(
            label = "R",
            value = rgb.first,
            accent = Color(0xFFFF4D6D),
            onChange = { r ->
                val next = formatHexRgb(r, rgb.second, rgb.third)
                hexInput = next
                onColorChange(next)
            }
        )
        RgbChannelSlider(
            label = "G",
            value = rgb.second,
            accent = Color(0xFF00E676),
            onChange = { g ->
                val next = formatHexRgb(rgb.first, g, rgb.third)
                hexInput = next
                onColorChange(next)
            }
        )
        RgbChannelSlider(
            label = "B",
            value = rgb.third,
            accent = Color(0xFF38BDF8),
            onChange = { b ->
                val next = formatHexRgb(rgb.first, rgb.second, b)
                hexInput = next
                onColorChange(next)
            }
        )

        OutlinedTextField(
            value = hexInput,
            onValueChange = { raw ->
                val filtered = raw.uppercase().filter { it == '#' || it in '0'..'9' || it in 'A'..'F' }.take(7)
                hexInput = filtered
                val body = filtered.removePrefix("#")
                if (body.length == 6) {
                    onColorChange("#$body")
                }
            },
            label = { Text("自定义 Hex (#RRGGBB)", fontSize = 11.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        // 样式胶囊选择
        Text("灯效样式", style = SpatialTypography.pillTitle, color = palette.textSecondary)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            patterns.forEachIndexed { idx, label ->
                SpatialSelectablePill(
                    text = label,
                    selected = pattern == idx,
                    onClick = { onPatternChange(idx) }
                )
            }
        }

        // 动画速度滑块 1..10
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("动画速度", style = SpatialTypography.pillTitle, color = palette.textSecondary)
            Text("$speed / 10", style = SpatialTypography.telemetryCompact, color = palette.primaryAccent)
        }
        Slider(
            value = speed.toFloat(),
            onValueChange = { onSpeedChange(it.roundToInt().coerceIn(1, 10)) },
            valueRange = 1f..10f,
            steps = 8,
            colors = SliderDefaults.colors(
                thumbColor = palette.primaryAccent,
                activeTrackColor = palette.primaryAccent,
                inactiveTrackColor = Color.White.copy(alpha = 0.14f)
            )
        )
    }
}

@Composable
private fun RgbChannelSlider(
    label: String,
    value: Int,
    accent: Color,
    onChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = label,
            style = SpatialTypography.telemetryCompact.copy(fontWeight = FontWeight.Bold),
            color = accent,
            modifier = Modifier.width(16.dp)
        )
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt().coerceIn(0, 255)) },
            valueRange = 0f..255f,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = Color.White.copy(alpha = 0.12f)
            )
        )
        Text(
            text = value.toString().padStart(3, ' '),
            style = SpatialTypography.telemetryCompact,
            color = accent,
            modifier = Modifier.width(30.dp)
        )
    }
}

private fun parseHexRgb(hex: String): Triple<Int, Int, Int> {
    val clean = hex.trim().removePrefix("#")
    if (clean.length != 6) return Triple(0, 212, 255)
    val r = clean.substring(0, 2).toIntOrNull(16) ?: return Triple(0, 212, 255)
    val g = clean.substring(2, 4).toIntOrNull(16) ?: return Triple(0, 212, 255)
    val b = clean.substring(4, 6).toIntOrNull(16) ?: return Triple(0, 212, 255)
    return Triple(r, g, b)
}

private fun formatHexRgb(r: Int, g: Int, b: Int): String =
    "#%02X%02X%02X".format(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))

@Composable
private fun CalibrationDiagPane(vm: CarViewModel) {
    val palette = LocalSpatialPalette.current
    val tel by vm.telemetry.collectAsState()
    val drive by vm.driveConfig.collectAsState()
    val cfg by vm.configOta.collectAsState()

    val locked = tel.state == SafetyState.LOCKED || tel.state == SafetyState.FAULT_LATCHED
    var ipInput by remember(cfg.activeProfile.carIp) { mutableStateOf(cfg.activeProfile.carIp) }
    var pinInput by remember(cfg.activeProfile.pin) { mutableStateOf(cfg.activeProfile.pin.ifBlank { "202608" }) }
    var newPin by remember { mutableStateOf("") }
    var newApPass by remember { mutableStateOf("") }

    SectionHeader("车端连接与方案 A 路由状态")
    Text(
        text = if (cfg.carNetworkBound) "已定向绑定车端 Wi-Fi Socket（5G 外网并发独立）"
        else "等待识别车端热点 192.168.4.x（连接后自动 Socket 级绑定）",
        style = SpatialTypography.telemetryCompact,
        color = if (cfg.carNetworkBound) palette.armedGreen else palette.warningAmber
    )
    if (cfg.statusBanner.isNotBlank()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White.copy(alpha = 0.06f))
                .border(1.dp, palette.glassBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = "状态：${cfg.statusBanner}",
                style = SpatialTypography.telemetryCompact,
                color = palette.textPrimary
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = ipInput,
            onValueChange = { ipInput = it },
            label = { Text("小车 IP", fontSize = 11.sp) },
            singleLine = true,
            modifier = Modifier.weight(1.2f)
        )
        OutlinedTextField(
            value = pinInput,
            onValueChange = { pinInput = it },
            label = { Text("配对 PIN", fontSize = 11.sp) },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = { vm.connectCar(ip = ipInput.trim(), pin = pinInput.trim()) },
            colors = ButtonDefaults.buttonColors(containerColor = palette.primaryAccent, contentColor = Color(0xFF060A12))
        ) { Text(if (tel.connected) "重新连接" else "连接小车") }
        OutlinedButton(onClick = { vm.disconnectCar() }) { Text("断开", color = palette.textPrimary) }
    }

    SectionHeader("TSM 偏航救车增益 & GY-521 零偏校准")
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text("TSM 增益", style = SpatialTypography.pillTitle, color = palette.textSecondary)
        Text("${drive.tsmGain}%", style = SpatialTypography.telemetryValue, color = palette.primaryAccent)
    }
    Slider(
        value = drive.tsmGain.toFloat(),
        onValueChange = { vm.setTsmGain(it.roundToInt()) },
        valueRange = 0f..100f,
        colors = SliderDefaults.colors(
            thumbColor = palette.primaryAccent,
            activeTrackColor = palette.primaryAccent
        )
    )
    Button(
        onClick = { vm.requestGyroCal() },
        enabled = tel.connected && locked,
        colors = ButtonDefaults.buttonColors(
            containerColor = palette.secondaryAccent,
            contentColor = Color(0xFF060A12)
        )
    ) {
        Text(if (locked) "执行 GY-521 静置零偏校准" else "需先锁车才可执行陀螺仪校准")
    }

    SectionHeader("实时故障诊断（v1.6.0 · 已屏蔽无硬件 DS18B20）")
    val activeFaults = remember(tel.faultMask) {
        // 车端已确认无 DS18B20，过滤 Bit6 避免无效干扰
        val filteredMask = tel.faultMask and FaultMask.BIT6.inv()
        FaultMask.decode(filteredMask)
    }
    Text(
        text = "固件: v${tel.fwVersion} (Code ${tel.fwCode}) · 本地时延: " +
            if (tel.latUsValid) "${tel.localLatencyUs} µs" else "--",
        style = SpatialTypography.telemetryCompact,
        color = palette.textSecondary
    )
    Text(
        text = "倾角: %.1f° · INA226: %s · GY-521: %s".format(
            tel.tiltDeg,
            if (tel.inaOk) "在线" else "离线(降速50%)",
            if (tel.imuOk) "在线" else "离线"
        ),
        style = SpatialTypography.telemetryCompact,
        color = if (!tel.inaOk || !tel.imuOk) palette.dangerRed else palette.textSecondary
    )
    if (activeFaults.isEmpty()) {
        SpatialStatusChip(label = "系统无锁存故障", dotColor = palette.armedGreen)
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            activeFaults.forEach { msg ->
                SpatialStatusChip(label = msg, dotColor = palette.dangerRed, highlightBorder = true)
            }
        }
    }

    SectionHeader("修改配对 PIN 与 AP 密码（仅锁车态生效）")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = newPin,
            onValueChange = { newPin = it },
            label = { Text("新 PIN (≥6位)", fontSize = 11.sp) },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
        OutlinedTextField(
            value = newApPass,
            onValueChange = { newApPass = it },
            label = { Text("新 AP 密码 (≥8位)", fontSize = 11.sp) },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
    }
    OutlinedButton(
        onClick = {
            vm.updateCarCredentials(newPin.trim(), newApPass.trim())
            newPin = ""
            newApPass = ""
        },
        enabled = tel.connected && locked && (newPin.length >= 6 || newApPass.length >= 8)
    ) {
        Text("写入车端 NVS", color = palette.textPrimary)
    }
}

@Composable
private fun OtaUpdatePane(vm: CarViewModel) {
    val palette = LocalSpatialPalette.current
    val tel by vm.telemetry.collectAsState()
    val cfg by vm.configOta.collectAsState()
    val progress by vm.transferProgress.collectAsState()
    val profile = cfg.activeProfile

    SectionHeader("双更新源（方案 A 支持连车 Wi-Fi 时走 5G 直连 GitHub）")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        SpatialSelectablePill(
            text = "GitHub Releases (5G)",
            selected = !profile.useLanSource,
            onClick = {
                vm.updateSourceConfig(
                    false,
                    profile.ghManifestUrl,
                    profile.useMirror,
                    profile.mirrorPrefix,
                    profile.lanManifestUrl
                )
            },
            modifier = Modifier.weight(1f)
        )
        SpatialSelectablePill(
            text = "天选 5 Pro 局域网",
            selected = profile.useLanSource,
            onClick = {
                vm.updateSourceConfig(
                    true,
                    profile.ghManifestUrl,
                    profile.useMirror,
                    profile.mirrorPrefix,
                    profile.lanManifestUrl
                )
            },
            modifier = Modifier.weight(1f)
        )
    }

    Text(
        text = cfg.updateStatus,
        style = SpatialTypography.telemetryCompact,
        color = palette.textSecondary
    )

    if (progress > 0f && progress < 1f || cfg.otaState == OtaState.UPLOADING) {
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(99.dp)),
            color = palette.primaryAccent,
            trackColor = Color.White.copy(alpha = 0.14f)
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Button(
            onClick = { vm.checkUpdates() },
            colors = ButtonDefaults.buttonColors(containerColor = palette.primaryAccent, contentColor = Color(0xFF060A12)),
            modifier = Modifier.weight(1f)
        ) { Text("检查更新", fontSize = 12.sp) }
        OutlinedButton(
            onClick = { vm.downloadAndInstallApk() },
            enabled = cfg.latestManifest != null,
            modifier = Modifier.weight(1f)
        ) { Text("更新 APK", fontSize = 12.sp, color = palette.textPrimary) }
    }

    SectionHeader("两步式车端无线 OTA")
    Text(
        text = cfg.cachedFirmware?.let { "已缓存固件 v${it.fwVersion} (${it.fwSize} B)" } ?: "尚未缓存车端固件 .bin",
        style = SpatialTypography.telemetryCompact,
        color = if (cfg.cachedFirmware != null) palette.armedGreen else palette.textMuted
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = { vm.downloadFirmwareToCache() },
            enabled = cfg.latestManifest != null,
            modifier = Modifier.weight(1f)
        ) { Text("1. 缓存固件", fontSize = 12.sp, color = palette.textPrimary) }
        Button(
            onClick = { vm.startCarWirelessOta() },
            enabled = cfg.cachedFirmware != null && tel.connected &&
                (tel.state == SafetyState.LOCKED || tel.state == SafetyState.FAULT_LATCHED),
            colors = ButtonDefaults.buttonColors(containerColor = palette.secondaryAccent, contentColor = Color(0xFF060A12)),
            modifier = Modifier.weight(1f)
        ) { Text("2. 无线刷写", fontSize = 12.sp) }
    }
}

@Composable
private fun SectionHeader(title: String) {
    val palette = LocalSpatialPalette.current
    Text(
        text = title,
        style = SpatialTypography.labelMicro.copy(
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.primaryAccent
        )
    )
}

@Composable
fun SpatialSelectablePill(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpatialPalette.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (selected) palette.primaryAccent.copy(alpha = 0.24f)
                else Color.White.copy(alpha = 0.06f)
            )
            .border(
                width = 1.dp,
                color = if (selected) palette.primaryAccent else Color.White.copy(alpha = 0.14f),
                shape = RoundedCornerShape(999.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = SpatialTypography.pillTitle.copy(
                color = if (selected) palette.textPrimary else palette.textSecondary
            ),
            maxLines = 1
        )
    }
}

@Composable
fun SpatialActionButton(
    text: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpatialPalette.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(accent.copy(alpha = 0.16f))
            .border(1.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = SpatialTypography.pillTitle.copy(color = palette.textPrimary),
            maxLines = 1
        )
    }
}

/** 会话被占用时的安全抢占弹窗。 */
@Composable
fun SpatialSessionBusyDialog(vm: CarViewModel) {
    val cfg by vm.configOta.collectAsState()
    val reason = cfg.sessionBusyReason ?: return
    val palette = LocalSpatialPalette.current

    AlertDialog(
        onDismissRequest = { vm.dismissSessionBusy() },
        containerColor = palette.glassSurfaceElevated,
        title = { Text("车端会话已被占用", color = palette.textPrimary) },
        text = {
            Text(
                text = "原因：$reason\n仅当小车处于锁车/故障锁存态时，可强制接管当前控制会话。",
                color = palette.textSecondary
            )
        },
        confirmButton = {
            Button(
                onClick = { vm.forceTakeoverSession() },
                colors = ButtonDefaults.buttonColors(containerColor = palette.primaryAccent, contentColor = Color(0xFF060A12))
            ) { Text("强制接管") }
        },
        dismissButton = {
            TextButton(onClick = { vm.dismissSessionBusy() }) {
                Text("取消", color = palette.textSecondary)
            }
        }
    )
}
