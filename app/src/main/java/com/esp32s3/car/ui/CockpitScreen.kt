package com.esp32s3.car.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.esp32s3.car.protocol.*
import kotlin.math.hypot
import kotlin.math.min

@Composable
fun CockpitRootScreen(
    telemetry: TelemetryState,
    activeMode: DriveModePreset,
    gear: Int,
    turnMode: Int,
    tsmGain: Int,
    torqueFrontPct: Int,
    fanDuty: Int,
    lightMode: Int,
    lightBright: Int,
    gamepadConnected: Boolean,
    onSelectMode: (DriveModePreset) -> Unit,
    onSelectGear: (Int) -> Unit,
    onSelectTurn: (Int) -> Unit,
    onUnlock: () -> Unit,
    onEstop: () -> Unit,
    onHornShort: () -> Unit,
    onHornLong: () -> Unit,
    onHornWarn: () -> Unit,
    onPlaySong: () -> Unit,
    onMacroTrigger: (MacroPreset) -> Unit,
    onLightChange: (Int, Int) -> Unit,
    onMatrixPreset: (String) -> Unit,
    onFanChange: (Int) -> Unit,
    onTsmChange: (Int) -> Unit,
    onTorqueChange: (Int) -> Unit,
    onHeadlessZero: () -> Unit,
    onGyroCal: () -> Unit,
    onRequestOta: () -> Unit,
    onTouchAxes: (throttle: Int, brake: Int, steer: Int, strafe: Int, handbrake: Boolean) -> Unit
) {
    val palette = if (activeMode.isMecanum) CockpitThemes.MecanumTactileCyan else CockpitThemes.DriftArcadeWhiteYellow
    var drawerOpen by remember { mutableStateOf(false) }
    var macroOpen by remember { mutableStateOf(false) }
    var drawerTab by remember { mutableIntStateOf(0) }
    var simLayer by remember { mutableIntStateOf(0) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(palette.bgTop, palette.bgBottom)))
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        val form = classifyFormFactor(maxWidth.value, maxHeight.value)
        val stickSize = when (form) {
            CockpitFormFactor.ULTRA_WIDE_PHONE -> 136.dp
            CockpitFormFactor.WIDE_TABLET -> 154.dp
            CockpitFormFactor.SQUARE_FOLDABLE -> 142.dp
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. 顶部常驻栏（左上角 3S 电量胶囊 + 遥测 + 安全状态 + 抽屉 + 急停）
            TopHudBar(
                palette = palette,
                telemetry = telemetry,
                gamepadConnected = gamepadConnected,
                onUnlock = onUnlock,
                onToggleDrawer = { drawerOpen = !drawerOpen; if (drawerOpen) macroOpen = false },
                onEstop = onEstop
            )

            // 2. 中间核心区（折叠屏上下分层，手机/平板三栏自适应）
            if (form == CockpitFormFactor.SQUARE_FOLDABLE) {
                Car3DViewport(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    palette = palette,
                    telemetry = telemetry,
                    activeMode = activeMode,
                    gear = gear
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!gamepadConnected) {
                        TouchControlStick(stickSize, palette, "左摇杆") { x, y ->
                            if (activeMode.isMecanum) onTouchAxes((y * 1000).toInt(), 0, 0, (x * 1000).toInt(), false)
                            else onTouchAxes(0, 0, (-x * 1000).toInt(), 0, false)
                        }
                        TouchControlStick(stickSize, palette, if (activeMode.isMecanum) "右转向" else "油门/刹车") { x, y ->
                            if (activeMode.isMecanum) onTouchAxes(0, 0, (-x * 1000).toInt(), 0, false)
                            else onTouchAxes((y * 1000).toInt(), 0, 0, 0, false)
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!gamepadConnected) {
                        TouchControlStick(stickSize, palette, if (activeMode.isMecanum) "平移/油门" else "左右转向") { x, y ->
                            if (activeMode.isMecanum) onTouchAxes((y * 1000).toInt(), 0, 0, (x * 1000).toInt(), false)
                            else onTouchAxes(0, 0, (-x * 1000).toInt(), 0, false)
                        }
                    }
                    Car3DViewport(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        palette = palette,
                        telemetry = telemetry,
                        activeMode = activeMode,
                        gear = gear
                    )
                    if (!gamepadConnected) {
                        TouchControlStick(stickSize, palette, if (activeMode == DriveModePreset.DRIFT_FORZA) "油门/手刹" else "原地转向") { x, y ->
                            if (activeMode.isMecanum) onTouchAxes(0, 0, (-x * 1000).toInt(), 0, false)
                            else onTouchAxes((y * 1000).toInt(), 0, 0, 0, false)
                        }
                    }
                }
            }

            // 3. 手柄接入态紧凑按键提示条
            if (gamepadConnected) {
                GamepadHintStrip(palette = palette, mode = activeMode)
            }

            // 4. 底部高频快捷条（4模式 + 1-4挡 + 转向/双闪 + 喇叭 + 动作预设）
            BottomQuickBar(
                palette = palette,
                activeMode = activeMode,
                gear = gear,
                turnMode = turnMode,
                macroOpen = macroOpen,
                onSelectMode = onSelectMode,
                onSelectGear = onSelectGear,
                onSelectTurn = onSelectTurn,
                onHornShort = onHornShort,
                onToggleMacro = { macroOpen = !macroOpen; if (macroOpen) drawerOpen = false }
            )
        }

        // 动作预设浮层（UDP macroCtrl）
        if (macroOpen) {
            MacroPresetOverlay(
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 58.dp),
                palette = palette,
                isMecanum = activeMode.isMecanum,
                onTrigger = { onMacroTrigger(it); macroOpen = false },
                onClose = { macroOpen = false }
            )
        }

        // 全端可收起右侧三页抽屉（灯效/灯语 · 外设/调校 · 维护/OTA）
        if (drawerOpen) {
            RightControlDrawer(
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(320.dp),
                palette = palette,
                telemetry = telemetry,
                activeTab = drawerTab,
                simLayer = simLayer,
                lightMode = lightMode,
                lightBright = lightBright,
                fanDuty = fanDuty,
                tsmGain = tsmGain,
                torqueFrontPct = torqueFrontPct,
                onTabSelect = { drawerTab = it },
                onSimLayerSelect = { simLayer = it },
                onLightChange = onLightChange,
                onMatrixPreset = onMatrixPreset,
                onHornShort = onHornShort,
                onHornLong = onHornLong,
                onHornWarn = onHornWarn,
                onPlaySong = onPlaySong,
                onFanChange = onFanChange,
                onTsmChange = onTsmChange,
                onTorqueChange = onTorqueChange,
                onHeadlessZero = onHeadlessZero,
                onGyroCal = onGyroCal,
                onRequestOta = onRequestOta,
                onClose = { drawerOpen = false }
            )
        }
    }
}

@Composable
private fun TopHudBar(
    palette: CockpitPalette,
    telemetry: TelemetryState,
    gamepadConnected: Boolean,
    onUnlock: () -> Unit,
    onToggleDrawer: () -> Unit,
    onEstop: () -> Unit
) {
    val batColor = when {
        !telemetry.inaOk -> palette.warn
        telemetry.vbat < CarProtocolConfig.VBAT_FAULT_LOW -> palette.danger
        telemetry.vbat < CarProtocolConfig.VBAT_WARN_TRIGGER -> palette.warn
        else -> palette.ok
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            // 左上角 3S 电量胶囊
            HudPill(
                text = if (!telemetry.inaOk) "--% · INA离线" else "${telemetry.batteryPercent}% · ${"%.1f".format(telemetry.vbat)}V",
                borderColor = batColor,
                textColor = batColor,
                palette = palette
            )
            HudPill(
                text = "${"%.1f".format(telemetry.curr)}A · ${telemetry.latUs}µs",
                borderColor = if (telemetry.currSat) palette.danger else palette.panelBorder,
                textColor = palette.textPrimary,
                palette = palette
            )
            if (gamepadConnected) {
                HudPill(text = "手柄 400ms", borderColor = palette.accent, textColor = palette.accent, palette = palette)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val stateColor = when (telemetry.safetyState) {
                SafetyState.ARMED -> palette.ok
                SafetyState.FAULT_LATCHED -> palette.danger
                else -> palette.accent
            }
            HudPill(text = telemetry.safetyState.label, borderColor = stateColor, textColor = stateColor, palette = palette, onClick = onUnlock)
            HudPill(text = "外设抽屉", borderColor = palette.panelBorder, textColor = palette.textPrimary, palette = palette, onClick = onToggleDrawer)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(palette.cornerRadius))
                    .background(palette.danger)
                    .clickable(onClick = onEstop)
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Text("ESTOP", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
    }
}

@Composable
private fun HudPill(
    text: String,
    borderColor: Color,
    textColor: Color,
    palette: CockpitPalette,
    onClick: (() -> Unit)? = null
) {
    val shape = RoundedCornerShape(palette.cornerRadius)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(palette.panelBg)
            .border(1.5.dp, borderColor, shape)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(text, color = textColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Car3DViewport(
    modifier: Modifier,
    palette: CockpitPalette,
    telemetry: TelemetryState,
    activeMode: DriveModePreset,
    gear: Int
) {
    val shape = RoundedCornerShape(palette.cornerRadius)
    Box(
        modifier = modifier
            .clip(shape)
            .background(palette.panelBg)
            .border(1.5.dp, palette.panelBorder, shape)
            .padding(10.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${activeMode.displayName} · G$gear", color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text("YAW ${"%.1f".format(telemetry.yawRateDps)}°/s · TILT ${"%.1f".format(telemetry.tiltDeg)}°", color = palette.textMuted, fontSize = 11.sp)
        }
        // 等比缩放 195×128mm 双层亚克力车模 Canvas
        Canvas(modifier = Modifier.fillMaxSize().padding(vertical = 18.dp)) {
            val s = min(size.width / 260f, size.height / 150f)
            val cx = size.width / 2f
            val cy = size.height / 2f
            val w = 156f * s
            val h = 72f * s
            // 下层黑亚克力底板
            drawRoundRect(
                color = Color(0xFF0C1018),
                topLeft = Offset(cx - w / 2f, cy - h / 2f),
                size = Size(w, h),
                cornerRadius = CornerRadius(12f * s, 12f * s)
            )
            drawRoundRect(
                color = palette.accent,
                topLeft = Offset(cx - w / 2f, cy - h / 2f),
                size = Size(w, h),
                cornerRadius = CornerRadius(12f * s, 12f * s),
                style = Stroke(width = 2f * s)
            )
            // 上层烟熏亚克力顶板（透视偏移）
            drawRoundRect(
                color = Color(0x44FFFFFF),
                topLeft = Offset(cx - w * 0.46f, cy - h * 0.56f),
                size = Size(w * 0.92f, h * 0.88f),
                cornerRadius = CornerRadius(10f * s, 10f * s),
                style = Stroke(width = 1.4f * s)
            )
            // 4 个铜柱
            listOf(-0.38f to -0.3f, 0.38f to -0.3f, -0.38f to 0.3f, 0.38f to 0.3f).forEach { (fx, fy) ->
                drawCircle(Color(0xFFD4A13E), radius = 3.2f * s, center = Offset(cx + w * fx, cy + h * fy))
            }
        }
        // 四轮 RPM 读数
        Text("FL ${telemetry.wheelRpm[0]}", color = palette.accent, fontSize = 11.sp, modifier = Modifier.align(Alignment.TopStart).padding(top = 18.dp))
        Text("FR ${telemetry.wheelRpm[1]}", color = palette.accent, fontSize = 11.sp, modifier = Modifier.align(Alignment.TopEnd).padding(top = 18.dp))
        Text("RL ${telemetry.wheelRpm[2]}", color = palette.accent, fontSize = 11.sp, modifier = Modifier.align(Alignment.BottomStart))
        Text("RR ${telemetry.wheelRpm[3]}", color = palette.accent, fontSize = 11.sp, modifier = Modifier.align(Alignment.BottomEnd))
    }
}

@Composable
private fun TouchControlStick(
    size: androidx.compose.ui.unit.Dp,
    palette: CockpitPalette,
    label: String,
    onMove: (Float, Float) -> Unit
) {
    var knob by remember { mutableStateOf(Offset.Zero) }
    val shape = if (palette.isArcade) RoundedCornerShape(10.dp) else CircleShape
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(shape)
                .background(palette.panelBg)
                .border(2.dp, palette.panelBorder, shape)
                .pointerInput(Unit) {
                    val maxR = size.toPx() * 0.34f
                    detectDragGestures(
                        onDragEnd = { knob = Offset.Zero; onMove(0f, 0f) },
                        onDragCancel = { knob = Offset.Zero; onMove(0f, 0f) }
                    ) { change, dragAmount ->
                        change.consume()
                        val nx = knob.x + dragAmount.x
                        val ny = knob.y + dragAmount.y
                        val dist = hypot(nx, ny)
                        knob = if (dist > maxR) Offset(nx / dist * maxR, ny / dist * maxR) else Offset(nx, ny)
                        onMove((knob.x / maxR).coerceIn(-1f, 1f), (-knob.y / maxR).coerceIn(-1f, 1f))
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .offset(x = (knob.x / 2.5f).dp, y = (knob.y / 2.5f).dp)
                    .size(size * 0.36f)
                    .clip(shape)
                    .background(palette.accent)
            )
        }
        Text(label, color = palette.textMuted, fontSize = 11.sp)
    }
}

@Composable
private fun GamepadHintStrip(palette: CockpitPalette, mode: DriveModePreset) {
    val hintText = when (mode) {
        DriveModePreset.MECANUM_HEADED, DriveModePreset.MECANUM_HEADLESS ->
            "[LS←→ 平移]  [RS←→ 转向]  [LT/RT 倒车/前进]  [LB/RB 挡位]  [Y 解锁]  [B 急停]  [LS↑↓ 已禁用]"
        DriveModePreset.DRIFT_FORZA ->
            "[LS←→ 转向]  [LT 刹车 / RT 油门]  [A 手刹]  [LB/RB 挡位]  [Y 解锁]  [B 急停]  [LS↑↓ 已禁用]"
        DriveModePreset.DRIFT_NORMAL ->
            "[LS←→ 转向]  [LT/RT 倒车/前进]  [A 手刹]  [LB/RB 挡位]  [Y 解锁]  [B 急停]  [LS↑↓ 已禁用]"
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(palette.cornerRadius))
            .background(palette.panelBg)
            .border(1.dp, palette.accent, RoundedCornerShape(palette.cornerRadius))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(hintText, color = palette.textPrimary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun BottomQuickBar(
    palette: CockpitPalette,
    activeMode: DriveModePreset,
    gear: Int,
    turnMode: Int,
    macroOpen: Boolean,
    onSelectMode: (DriveModePreset) -> Unit,
    onSelectGear: (Int) -> Unit,
    onSelectTurn: (Int) -> Unit,
    onHornShort: () -> Unit,
    onToggleMacro: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(palette.cornerRadius))
            .background(palette.panelBg)
            .border(1.5.dp, palette.panelBorder, RoundedCornerShape(palette.cornerRadius))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            DriveModePreset.entries.forEach { preset ->
                QuickChip(preset.displayName, activeMode == preset, palette) { onSelectMode(preset) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            (1..4).forEach { g -> QuickChip("${g}挡", gear == g, palette) { onSelectGear(g) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            QuickChip("左转", turnMode == 1, palette) { onSelectTurn(if (turnMode == 1) 0 else 1) }
            QuickChip("右转", turnMode == 2, palette) { onSelectTurn(if (turnMode == 2) 0 else 2) }
            QuickChip("双闪", turnMode == 3, palette) { onSelectTurn(if (turnMode == 3) 0 else 3) }
            QuickChip("喇叭", false, palette, onHornShort)
            QuickChip("动作预设", macroOpen, palette, onToggleMacro)
        }
    }
}

@Composable
private fun QuickChip(text: String, active: Boolean, palette: CockpitPalette, onClick: () -> Unit) {
    val shape = RoundedCornerShape(palette.cornerRadius)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (active) palette.accent else Color(0x14FFFFFF))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Text(
            text = text,
            color = if (active) Color(0xFF0A0D12) else palette.textMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun MacroPresetOverlay(
    modifier: Modifier,
    palette: CockpitPalette,
    isMecanum: Boolean,
    onTrigger: (MacroPreset) -> Unit,
    onClose: () -> Unit
) {
    val items = MacroPreset.entries.filter { it.isMecanum == isMecanum }
    Column(
        modifier = modifier
            .width(260.dp)
            .clip(RoundedCornerShape(palette.cornerRadius))
            .background(palette.panelBg)
            .border(1.5.dp, palette.accent, RoundedCornerShape(palette.cornerRadius))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (isMecanum) "麦轮动作预设" else "漂移动作预设", color = palette.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text("×", color = palette.textPrimary, fontSize = 14.sp, modifier = Modifier.clickable(onClick = onClose))
        }
        items.forEach { macro ->
            QuickChip("${macro.title} (macroId=${macro.macroId})", false, palette) { onTrigger(macro) }
        }
    }
}

@Composable
private fun RightControlDrawer(
    modifier: Modifier,
    palette: CockpitPalette,
    telemetry: TelemetryState,
    activeTab: Int,
    simLayer: Int,
    lightMode: Int,
    lightBright: Int,
    fanDuty: Int,
    tsmGain: Int,
    torqueFrontPct: Int,
    onTabSelect: (Int) -> Unit,
    onSimLayerSelect: (Int) -> Unit,
    onLightChange: (Int, Int) -> Unit,
    onMatrixPreset: (String) -> Unit,
    onHornShort: () -> Unit,
    onHornLong: () -> Unit,
    onHornWarn: () -> Unit,
    onPlaySong: () -> Unit,
    onFanChange: (Int) -> Unit,
    onTsmChange: (Int) -> Unit,
    onTorqueChange: (Int) -> Unit,
    onHeadlessZero: () -> Unit,
    onGyroCal: () -> Unit,
    onRequestOta: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = modifier
            .background(palette.panelBg)
            .border(1.5.dp, palette.panelBorder)
            .padding(12.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("灯效/灯语", "外设/调校", "维护/OTA").forEachIndexed { i, title ->
                    QuickChip(title, activeTab == i, palette) { onTabSelect(i) }
                }
            }
            Text("×", color = palette.textPrimary, fontSize = 18.sp, modifier = Modifier.clickable(onClick = onClose).padding(4.dp))
        }

        when (activeTab) {
            0 -> {
                Text("状态预览 (L0–L7)", color = palette.textMuted, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("L0行驶", "L1侧滑", "L2倒车", "L4软刹", "L7故障").forEachIndexed { i, lbl ->
                        QuickChip(lbl, simLayer == i, palette) { onSimLayerSelect(i) }
                    }
                }
                Text("尾灯 4×18 像素灯语", color = palette.textMuted, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("关闭", "爱心", "笑脸", "双箭头", "格子旗").forEach { sign ->
                        QuickChip(sign, false, palette) { onMatrixPreset(sign) }
                    }
                }
                Text("基础灯效 (0..7) · 亮度 $lightBright", color = palette.textMuted, fontSize = 11.sp)
                Slider(value = lightBright.toFloat(), onValueChange = { onLightChange(lightMode, it.toInt()) }, valueRange = 0f..255f)
            }
            1 -> {
                Text("喇叭与自定义音乐（示例：《春日影》）", color = palette.textMuted, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    QuickChip("短鸣", false, palette, onHornShort)
                    QuickChip("长鸣", false, palette, onHornLong)
                    QuickChip("双鸣", false, palette, onHornWarn)
                    QuickChip("《春日影》", true, palette, onPlaySong)
                }
                Text("散热风扇 PWM: $fanDuty%", color = palette.textPrimary, fontSize = 11.sp)
                Slider(value = fanDuty.toFloat(), onValueChange = { onFanChange(it.toInt()) }, valueRange = 0f..100f)

                Text("TSM 陀螺仪稳向: $tsmGain%", color = palette.textPrimary, fontSize = 11.sp)
                Slider(value = tsmGain.toFloat(), onValueChange = { onTsmChange(it.toInt()) }, valueRange = 0f..100f)

                Text("前后扭矩分配: 前 $torqueFrontPct% : 后 ${100 - torqueFrontPct}%", color = palette.textPrimary, fontSize = 11.sp)
                Slider(value = torqueFrontPct.toFloat(), onValueChange = { onTorqueChange(it.toInt()) }, valueRange = 0f..100f)

                QuickChip("无头航向一键回正 0°", true, palette, onHeadlessZero)
            }
            2 -> {
                val unlocked = telemetry.safetyState == SafetyState.LOCKED || telemetry.safetyState == SafetyState.FAULT_LATCHED
                Text(
                    if (unlocked) "当前已锁车（Q1 断），维护项已放行" else "当前 ARMED 行驶态，请先锁车",
                    color = if (unlocked) palette.ok else palette.danger,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                if (unlocked) {
                    QuickChip("IMU 水平零偏校准 (gyro_cal)", false, palette, onGyroCal)
                    QuickChip("申请无线 OTA 令牌 (req_ota)", false, palette, onRequestOta)
                }
            }
        }
    }
}
