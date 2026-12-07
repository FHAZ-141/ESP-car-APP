package com.esp32s3.car.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.esp32s3.car.protocol.*
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

@Composable
fun CockpitRootScreen(
    telemetry: TelemetryState,
    activeMode: DriveModePreset,
    gear: Int,
    pivotCenter: Int,
    turnMode: Int,
    tsmGain: Int,
    torqueFrontPct: Int,
    fanDuty: Int,
    lightMode: Int,
    lightBright: Int,
    customColorHex: String,
    customPattern: Int,
    customSpeed: Int,
    matrixRows: List<String>,
    matrixColorHex: String,
    matrixEnabled: Boolean,
    macroOpen: Boolean,
    onMacroOpenChange: (Boolean) -> Unit,
    gamepadConnected: Boolean,
    hasControlLease: Boolean,
    leasePauseWarning: Boolean,
    inputsCentered: Boolean,
    unlockFeedback: String?,
    onReconnect: () -> Unit,
    onForceTakeover: () -> Unit,
    onSelectMode: (DriveModePreset) -> Unit,
    onSelectGear: (Int) -> Unit,
    onSelectPivot: (Int) -> Unit,
    onSelectTurn: (Int) -> Unit,
    onUnlock: () -> Unit,
    onEstop: () -> Unit,
    onHornShort: () -> Unit,
    onHornLong: () -> Unit,
    onHornWarn: () -> Unit,
    onPlaySong: () -> Unit,
    onPlayBuzzerSeq: (List<Pair<Int, Int>>) -> Unit,
    onMacroTrigger: (MacroPreset) -> Unit,
    onLightChange: (mode: Int, bright: Int, colorHex: String, pattern: Int, speed: Int) -> Unit,
    onMatrixPreset: (String) -> Unit,
    onMatrixToggleCell: (Int, Int) -> Unit,
    onMatrixApplyCustom: (enable: Boolean, colorHex: String, rows: List<String>) -> Unit,
    onFanChange: (Int) -> Unit,
    onTsmChange: (Int) -> Unit,
    onTorqueChange: (Int) -> Unit,
    onHeadlessZero: () -> Unit,
    otaStatusText: String,
    otaProgressPct: Int,
    appUpdateStatusText: String,
    appUpdateProgressPct: Int,
    hasAvailableAppUpdate: Boolean,
    onGyroCal: () -> Unit,
    onUpdateCredentials: (newPin: String, newApPass: String) -> Unit,
    onSelectFirmwareBin: () -> Unit,
    onSelectFirmwareMeta: () -> Unit,
    onStartFirmwareOta: () -> Unit,
    onCheckAppUpdate: () -> Unit,
    onInstallAppUpdate: () -> Unit,
    onTouchAxes: (throttle: Int, brake: Int, steer: Int, strafe: Int, handbrake: Boolean) -> Unit
) {
    val palette = if (activeMode.isMecanum) CockpitThemes.MecanumTactileCyan else CockpitThemes.DriftArcadeWhiteYellow
    var drawerOpen by remember { mutableStateOf(false) }
    var drawerTab by remember { mutableIntStateOf(0) }
    var simLayer by remember { mutableIntStateOf(0) }

    // 合并双摇杆与手刹触控状态，避免单侧松手覆盖另一侧输入
    var touchThrottle by remember { mutableIntStateOf(0) }
    var touchBrake by remember { mutableIntStateOf(0) }
    var touchSteer by remember { mutableIntStateOf(0) }
    var touchStrafe by remember { mutableIntStateOf(0) }
    var touchHandbrake by remember { mutableStateOf(false) }

    fun pushTouch() {
        onTouchAxes(touchThrottle, touchBrake, touchSteer, touchStrafe, touchHandbrake)
    }

    fun clearLocalTouch() {
        touchThrottle = 0
        touchBrake = 0
        touchSteer = 0
        touchStrafe = 0
        touchHandbrake = false
    }

    // 手柄从已连接变为断开时，同步清零本地触控缓存，防止切回脏触控轴
    var prevGpConnected by remember { mutableStateOf(gamepadConnected) }
    LaunchedEffect(gamepadConnected) {
        if (prevGpConnected && !gamepadConnected) {
            clearLocalTouch()
        }
        prevGpConnected = gamepadConnected
    }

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
            // 1. 顶部常驻栏（电量 + 连接/租约/回中 + 故障角标 + 解锁 + 抽屉 + ESTOP）
            TopHudBar(
                palette = palette,
                telemetry = telemetry,
                gamepadConnected = gamepadConnected,
                hasControlLease = hasControlLease,
                leasePauseWarning = leasePauseWarning,
                inputsCentered = inputsCentered,
                onOpenFaults = {
                    drawerTab = 2
                    drawerOpen = true
                    onMacroOpenChange(false)
                },
                onUnlock = {
                    clearLocalTouch()
                    onUnlock()
                },
                onReconnect = onReconnect,
                onToggleDrawer = {
                    drawerOpen = !drawerOpen
                    if (drawerOpen) onMacroOpenChange(false)
                },
                onEstop = onEstop
            )

            // 1.5 主 HUD 常显诊断条（故障中文原因 / 断连与强制接管 / 租约告警 / 解锁反馈）
            CockpitStatusBanner(
                palette = palette,
                telemetry = telemetry,
                hasControlLease = hasControlLease,
                leasePauseWarning = leasePauseWarning,
                inputsCentered = inputsCentered,
                unlockFeedback = unlockFeedback,
                onOpenFaults = {
                    drawerTab = 2
                    drawerOpen = true
                    onMacroOpenChange(false)
                },
                onReconnect = onReconnect,
                onForceTakeover = onForceTakeover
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
                        TouchControlStick(stickSize, palette, if (activeMode.isMecanum) "平移/油门" else "左右转向") { x, y ->
                            if (activeMode.isMecanum) {
                                touchThrottle = (y * 1000).toInt()
                                touchStrafe = (x * 1000).toInt()
                            } else {
                                touchSteer = (-x * 1000).toInt()
                            }
                            pushTouch()
                        }
                        if (!activeMode.isMecanum) {
                            HandbrakeHoldButton(palette = palette, active = touchHandbrake) { pressed ->
                                touchHandbrake = pressed
                                pushTouch()
                            }
                        }
                        TouchControlStick(stickSize, palette, if (activeMode.isMecanum) "原地转向" else "油门/刹车") { x, y ->
                            if (activeMode.isMecanum) {
                                touchSteer = (-x * 1000).toInt()
                            } else if (activeMode == DriveModePreset.DRIFT_FORZA && y < 0f) {
                                touchThrottle = 0
                                touchBrake = (-y * 1000).toInt()
                            } else {
                                touchThrottle = (y * 1000).toInt()
                                touchBrake = 0
                            }
                            pushTouch()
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
                            if (activeMode.isMecanum) {
                                touchThrottle = (y * 1000).toInt()
                                touchStrafe = (x * 1000).toInt()
                            } else {
                                touchSteer = (-x * 1000).toInt()
                            }
                            pushTouch()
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
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (!activeMode.isMecanum) {
                                HandbrakeHoldButton(palette = palette, active = touchHandbrake) { pressed ->
                                    touchHandbrake = pressed
                                    pushTouch()
                                }
                            }
                            TouchControlStick(
                                stickSize,
                                palette,
                                if (activeMode == DriveModePreset.DRIFT_FORZA) "油门/刹车" else if (activeMode.isMecanum) "原地转向" else "油门/倒车"
                            ) { x, y ->
                                if (activeMode.isMecanum) {
                                    touchSteer = (-x * 1000).toInt()
                                } else if (activeMode == DriveModePreset.DRIFT_FORZA && y < 0f) {
                                    touchThrottle = 0
                                    touchBrake = (-y * 1000).toInt()
                                } else {
                                    touchThrottle = (y * 1000).toInt()
                                    touchBrake = 0
                                }
                                pushTouch()
                            }
                        }
                    }
                }
            }

            // 3. 手柄接入态紧凑按键提示条
            if (gamepadConnected) {
                GamepadHintStrip(palette = palette, mode = activeMode)
            }

            // 4. 底部高频快捷条（4模式 + 1-4挡 + 麦轮旋转中心 + 转向/双闪 + 喇叭 + 动作预设）
            BottomQuickBar(
                palette = palette,
                activeMode = activeMode,
                gear = gear,
                pivotCenter = pivotCenter,
                turnMode = turnMode,
                macroOpen = macroOpen,
                onSelectMode = onSelectMode,
                onSelectGear = onSelectGear,
                onSelectPivot = onSelectPivot,
                onSelectTurn = onSelectTurn,
                onHornShort = onHornShort,
                onToggleMacro = {
                    val next = !macroOpen
                    onMacroOpenChange(next)
                    if (next) drawerOpen = false
                }
            )
        }

        // 动作预设浮层（UDP macroCtrl 1..8）
        if (macroOpen) {
            MacroPresetOverlay(
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 58.dp),
                palette = palette,
                isMecanum = activeMode.isMecanum,
                onTrigger = { onMacroTrigger(it); onMacroOpenChange(false) },
                onClose = { onMacroOpenChange(false) }
            )
        }

        // 全端可收起右侧三页抽屉（灯效/灯语 · 外设/调校 · 维护/OTA）
        if (drawerOpen) {
            RightControlDrawer(
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(336.dp),
                palette = palette,
                telemetry = telemetry,
                activeTab = drawerTab,
                simLayer = simLayer,
                lightMode = lightMode,
                lightBright = lightBright,
                customColorHex = customColorHex,
                customPattern = customPattern,
                customSpeed = customSpeed,
                matrixRows = matrixRows,
                matrixColorHex = matrixColorHex,
                matrixEnabled = matrixEnabled,
                pivotCenter = pivotCenter,
                fanDuty = fanDuty,
                tsmGain = tsmGain,
                torqueFrontPct = torqueFrontPct,
                onTabSelect = { drawerTab = it },
                onSimLayerSelect = { simLayer = it },
                onLightChange = onLightChange,
                onMatrixPreset = onMatrixPreset,
                onMatrixToggleCell = onMatrixToggleCell,
                onMatrixApplyCustom = onMatrixApplyCustom,
                onSelectPivot = onSelectPivot,
                onHornShort = onHornShort,
                onHornLong = onHornLong,
                onHornWarn = onHornWarn,
                onPlaySong = onPlaySong,
                onPlayBuzzerSeq = onPlayBuzzerSeq,
                onFanChange = onFanChange,
                onTsmChange = onTsmChange,
                onTorqueChange = onTorqueChange,
                onHeadlessZero = onHeadlessZero,
                otaStatusText = otaStatusText,
                otaProgressPct = otaProgressPct,
                appUpdateStatusText = appUpdateStatusText,
                appUpdateProgressPct = appUpdateProgressPct,
                hasAvailableAppUpdate = hasAvailableAppUpdate,
                onGyroCal = onGyroCal,
                onUpdateCredentials = onUpdateCredentials,
                onSelectFirmwareBin = onSelectFirmwareBin,
                onSelectFirmwareMeta = onSelectFirmwareMeta,
                onStartFirmwareOta = onStartFirmwareOta,
                onCheckAppUpdate = onCheckAppUpdate,
                onInstallAppUpdate = onInstallAppUpdate,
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
    hasControlLease: Boolean,
    leasePauseWarning: Boolean,
    inputsCentered: Boolean,
    onOpenFaults: () -> Unit,
    onUnlock: () -> Unit,
    onReconnect: () -> Unit,
    onToggleDrawer: () -> Unit,
    onEstop: () -> Unit
) {
    val telFresh = telemetry.connected && !telemetry.telemetryStale
    val batColor = when {
        !telFresh -> palette.textMuted
        !telemetry.inaOk -> palette.warn
        telemetry.vbat < CarProtocolConfig.VBAT_FAULT_LOW -> palette.danger
        telemetry.vbat < CarProtocolConfig.VBAT_WARN_TRIGGER -> palette.warn
        else -> palette.ok
    }
    // 断连或遥测过期时禁止展示旧故障数，防止误导
    val activeFaultCount = if (telFresh) CarProtocolConfig.decodeFaults(telemetry.faultMask).size else 0

    val connText = when {
        telFresh -> "已连接"
        telemetry.connected && telemetry.telemetryStale -> "等待遥测"
        telemetry.reconnecting -> "重连#${telemetry.reconnectAttempt}"
        else -> "未连接"
    }
    val connColor = when {
        telFresh -> palette.ok
        telemetry.reconnecting || telemetry.connected -> palette.warn
        else -> palette.danger
    }

    val leaseText = when {
        leasePauseWarning -> "即将释放控制权"
        hasControlLease -> "租约有效"
        else -> "无控制租约"
    }
    val leaseColor = when {
        leasePauseWarning -> palette.warn
        hasControlLease -> palette.ok
        else -> palette.danger
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 左上角 3S 电量胶囊（% + vbat + 4 格图标）
            BatteryHudPill(
                percent = telemetry.batteryPercent,
                vbat = telemetry.vbat,
                inaOk = telemetry.inaOk,
                color = batColor,
                palette = palette
            )
            // 连接状态胶囊（常显）
            HudPill(
                text = connText,
                borderColor = connColor,
                textColor = connColor,
                palette = palette,
                onClick = if (!telemetry.connected) onReconnect else null
            )
            // 控制租约胶囊（常显）
            HudPill(
                text = leaseText,
                borderColor = leaseColor,
                textColor = leaseColor,
                palette = palette
            )
            // 本地输入回中胶囊（常显）
            HudPill(
                text = if (inputsCentered) "输入回中" else "输入未回中",
                borderColor = if (inputsCentered) palette.panelBorder else palette.warn,
                textColor = if (inputsCentered) palette.textMuted else palette.warn,
                palette = palette
            )
            // 电流 / 功率 / 延迟胶囊
            HudPill(
                text = if (telFresh) "${"%.1f".format(telemetry.curr)}A · ${"%.1f".format(telemetry.pwr)}W · ${telemetry.latUs}µs" else "--A · --W · 过期",
                borderColor = if (telFresh && telemetry.currSat) palette.danger else palette.panelBorder,
                textColor = if (telFresh && telemetry.currSat) palette.danger else palette.textPrimary,
                palette = palette
            )
            if (gamepadConnected) {
                HudPill(text = "手柄 400ms", borderColor = palette.accent, textColor = palette.accent, palette = palette)
            }
            if (activeFaultCount > 0) {
                HudPill(
                    text = "故障×$activeFaultCount",
                    borderColor = palette.danger,
                    textColor = palette.danger,
                    palette = palette,
                    onClick = onOpenFaults
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val stateColor = when {
                !telFresh -> palette.warn
                telemetry.safetyState == SafetyState.ARMED -> palette.ok
                telemetry.safetyState == SafetyState.FAULT_LATCHED -> palette.danger
                else -> palette.accent
            }
            val stateLabel = if (telFresh) telemetry.safetyState.label else "遥测过期"
            HudPill(
                text = stateLabel,
                borderColor = stateColor,
                textColor = stateColor,
                palette = palette,
                onClick = onUnlock
            )
            HudPill(
                text = "外设抽屉",
                borderColor = palette.panelBorder,
                textColor = palette.textPrimary,
                palette = palette,
                onClick = onToggleDrawer
            )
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
private fun CockpitStatusBanner(
    palette: CockpitPalette,
    telemetry: TelemetryState,
    hasControlLease: Boolean,
    leasePauseWarning: Boolean,
    inputsCentered: Boolean,
    unlockFeedback: String?,
    onOpenFaults: () -> Unit,
    onReconnect: () -> Unit,
    onForceTakeover: () -> Unit
) {
    val telFresh = telemetry.connected && !telemetry.telemetryStale
    val activeFaults = if (telFresh) CarProtocolConfig.decodeFaults(telemetry.faultMask) else emptyList()
    // 已 ARMED 正常行驶时推摇杆属于正常驾驶，不弹出“输入未回中”横幅；仅在未解锁、故障锁存或解锁失败时提示
    val showNotCenteredBanner = !inputsCentered && (
        !telFresh ||
            telemetry.safetyState == SafetyState.LOCKED ||
            telemetry.safetyState == SafetyState.FAULT_LATCHED ||
            !unlockFeedback.isNullOrBlank()
        )
    val showBanner = !telFresh || activeFaults.isNotEmpty() || !hasControlLease || leasePauseWarning || showNotCenteredBanner || !unlockFeedback.isNullOrBlank()
    if (!showBanner) return

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!telFresh) {
            val errDetail = telemetry.lastAuthError?.let { " ($it)" } ?: ""
            val offlineMsg = when {
                telemetry.connected && telemetry.telemetryStale -> "已认证，等待首帧实时遥测..."
                telemetry.reconnecting -> "连接已断开，正在第 ${telemetry.reconnectAttempt} 次自动重连$errDetail"
                else -> "连接已断开，遥测已过期（已停发 UDP）$errDetail"
            }
            HudPill(
                text = offlineMsg,
                borderColor = palette.danger,
                textColor = palette.danger,
                palette = palette
            )
            if (!telemetry.connected) {
                HudPill(
                    text = "立即重连",
                    borderColor = palette.accent,
                    textColor = palette.accent,
                    palette = palette,
                    onClick = onReconnect
                )
                HudPill(
                    text = "强制接管",
                    borderColor = palette.warn,
                    textColor = palette.warn,
                    palette = palette,
                    onClick = onForceTakeover
                )
            }
        }
        if (leasePauseWarning) {
            HudPill(
                text = "即将释放控制权（当前失焦/弹窗，退后台将撤销租约）",
                borderColor = palette.warn,
                textColor = palette.warn,
                palette = palette
            )
        } else if (!hasControlLease) {
            HudPill(
                text = "控制租约已撤销，需回中后显式解锁",
                borderColor = palette.danger,
                textColor = palette.danger,
                palette = palette
            )
        }
        if (showNotCenteredBanner) {
            HudPill(
                text = "输入未回中：请松开摇杆/扳机后再解锁",
                borderColor = palette.warn,
                textColor = palette.warn,
                palette = palette
            )
        }
        if (activeFaults.isNotEmpty()) {
            HudPill(
                text = "车端故障：${activeFaults.joinToString(" · ")}",
                borderColor = palette.danger,
                textColor = palette.danger,
                palette = palette,
                onClick = onOpenFaults
            )
        }
        if (!unlockFeedback.isNullOrBlank()) {
            HudPill(
                text = unlockFeedback,
                borderColor = palette.warn,
                textColor = palette.warn,
                palette = palette
            )
        }
    }
}

@Composable
private fun BatteryHudPill(
    percent: Int,
    vbat: Float,
    inaOk: Boolean,
    color: Color,
    palette: CockpitPalette
) {
    val shape = RoundedCornerShape(palette.cornerRadius)
    val bars = if (!inaOk) 0 else ((percent + 24) / 25).coerceIn(0, 4)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(palette.panelBg)
            .border(1.5.dp, color, shape)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 4 格电池图标
        Row(horizontalArrangement = Arrangement.spacedBy(1.5.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .border(1.dp, color, RoundedCornerShape(2.dp))
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(1.5.dp)
            ) {
                for (i in 1..4) {
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .height(9.dp)
                            .background(if (i <= bars) color else Color(0x33FFFFFF))
                    )
                }
            }
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(5.dp)
                    .background(color)
            )
        }
        Text(
            text = if (!inaOk) "--% · INA离线" else "$percent% · ${"%.1f".format(vbat)}V",
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun HandbrakeHoldButton(
    palette: CockpitPalette,
    active: Boolean,
    onHoldChange: (Boolean) -> Unit
) {
    val shape = RoundedCornerShape(palette.cornerRadius)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (active) palette.danger else palette.panelBg)
            .border(1.5.dp, if (active) Color.White else palette.danger, shape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    onHoldChange(true)
                    waitForUpOrCancellation()
                    onHoldChange(false)
                }
            }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = if (active) "手刹抱死中" else "按住手刹",
            color = if (active) Color.White else palette.danger,
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold
        )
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
    // 120fps VSYNC 实车遥测驱动动画（含 20Hz -> 120fps 指数平滑插值，避免阶梯顿挫）
    val wheelPhases = remember { floatArrayOf(0f, 0f, 0f, 0f) }
    val smoothRpm = remember { floatArrayOf(0f, 0f, 0f, 0f) }
    var smoothFanDuty by remember { mutableFloatStateOf(0f) }
    var smoothSlipDeg by remember { mutableFloatStateOf(0f) }
    var fanAngleDeg by remember { mutableFloatStateOf(0f) }
    var animTick by remember { mutableIntStateOf(0) }
    var pulseTimeSec by remember { mutableFloatStateOf(0f) }
    val latestTel by rememberUpdatedState(telemetry)

    LaunchedEffect(Unit) {
        var lastNs = 0L
        while (true) {
            withFrameNanos { nowNs ->
                if (lastNs != 0L) {
                    val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.025f)
                    pulseTimeSec += dt
                    val t = latestTel
                    val alpha = 1f - exp(-CarProtocolConfig.TELEMETRY_SMOOTH_RATE * dt)

                    for (i in 0..3) {
                        val targetRpm = t.wheelRpm.getOrElse(i) { 0 }.toFloat()
                        smoothRpm[i] += (targetRpm - smoothRpm[i]) * alpha
                        wheelPhases[i] = (wheelPhases[i] + smoothRpm[i] * 0.06f * dt) % 10f
                        if (wheelPhases[i] < 0f) wheelPhases[i] += 10f
                    }
                    smoothFanDuty += (t.fanDutyPct.toFloat() - smoothFanDuty) * alpha
                    if (smoothFanDuty > 0.5f) {
                        fanAngleDeg = (fanAngleDeg + (smoothFanDuty / 100f) * 720f * dt) % 360f
                    }
                    smoothSlipDeg += (t.slipEstDeg - smoothSlipDeg) * alpha
                    animTick++
                }
                lastNs = nowNs
            }
        }
    }

    val shape = RoundedCornerShape(palette.cornerRadius)
    val tiltWarn = abs(telemetry.tiltDeg) >= 40f
    Box(
        modifier = modifier
            .clip(shape)
            .background(palette.panelBg)
            .border(1.5.dp, if (tiltWarn) palette.danger else palette.panelBorder, shape)
            .padding(10.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                "${activeMode.displayName} · G$gear · FAN ${telemetry.fanDutyPct}%",
                color = palette.textPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                "YAW ${"%.1f".format(telemetry.yawRateDps)}°/s · SLIP ${"%.1f".format(telemetry.slipEstDeg)}° · TILT ${"%.1f".format(telemetry.tiltDeg)}°",
                color = if (tiltWarn) palette.danger else palette.textMuted,
                fontSize = 10.sp
            )
        }

        // 等比缩放 195×128mm 双层亚克力车模（四轮独立 RPM + 风扇 PWM + 灯效/侧滑联动）
        Canvas(modifier = Modifier.fillMaxSize().padding(vertical = 18.dp)) {
            @Suppress("UNUSED_EXPRESSION")
            animTick
            val s = min(size.width / 280f, size.height / 165f)
            val cx = size.width / 2f
            val cy = size.height / 2f
            val w = 160f * s
            val h = 72f * s

            val telFresh = telemetry.connected && !telemetry.telemetryStale
            val isFault = telFresh && telemetry.safetyState == SafetyState.FAULT_LATCHED
            val isSoftBrake = telFresh && telemetry.safetyState == SafetyState.SOFT_BRAKE
            val faultBlinkOn = ((pulseTimeSec * 4f).toInt() % 2) == 0
            val frontLedColor = when {
                isFault -> if (faultBlinkOn) palette.danger else Color(0xFF2A0C12)
                else -> palette.accent
            }
            val rearLedColor = when {
                isFault -> if (faultBlinkOn) palette.danger else Color(0xFF2A0C12)
                isSoftBrake -> palette.danger
                else -> palette.accent
            }

            val slipRot = smoothSlipDeg.coerceIn(-18f, 18f) * 0.6f
            rotate(degrees = slipRot, pivot = Offset(cx, cy)) {
                val wheelCenters = listOf(
                    Offset(cx + w * 0.34f, cy - h * 0.68f), // FL
                    Offset(cx + w * 0.34f, cy + h * 0.68f), // FR
                    Offset(cx - w * 0.34f, cy - h * 0.68f), // RL
                    Offset(cx - w * 0.34f, cy + h * 0.68f)  // RR
                )
                val rollerDirs = floatArrayOf(-1f, 1f, 1f, -1f)
                val wheelW = 46f * s
                val wheelH = 22f * s

                wheelCenters.forEachIndexed { idx, wc ->
                    val left = wc.x - wheelW / 2f
                    val top = wc.y - wheelH / 2f
                    drawRoundRect(
                        color = Color(0xFF141820),
                        topLeft = Offset(left, top),
                        size = Size(wheelW, wheelH),
                        cornerRadius = CornerRadius(5f * s, 5f * s)
                    )
                    drawRoundRect(
                        color = if (activeMode.isMecanum) palette.accent.copy(alpha = 0.65f) else Color.White,
                        topLeft = Offset(left, top),
                        size = Size(wheelW, wheelH),
                        cornerRadius = CornerRadius(5f * s, 5f * s),
                        style = Stroke(width = 1.4f * s)
                    )
                    val shift = (wheelPhases[idx] / 10f) * (9f * s)
                    var tx = -wheelW * 0.42f + shift
                    while (tx < wheelW * 0.44f) {
                        val x1 = wc.x + tx
                        val x2 = if (activeMode.isMecanum) x1 + rollerDirs[idx] * 5f * s else x1
                        drawLine(
                            color = if (activeMode.isMecanum) palette.accent.copy(alpha = 0.78f) else Color(0xAAFFD600),
                            start = Offset(x1.coerceIn(left + 2f * s, left + wheelW - 2f * s), top + 3f * s),
                            end = Offset(x2.coerceIn(left + 2f * s, left + wheelW - 2f * s), top + wheelH - 3f * s),
                            strokeWidth = if (activeMode.isMecanum) 1.6f * s else 2.0f * s
                        )
                        tx += 9f * s
                    }
                }

                // 下层黑亚克力底板
                drawRoundRect(
                    color = Color(0xFF0C1018),
                    topLeft = Offset(cx - w / 2f, cy - h / 2f),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(12f * s, 12f * s)
                )
                drawRoundRect(
                    color = frontLedColor,
                    topLeft = Offset(cx - w / 2f, cy - h / 2f),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(12f * s, 12f * s),
                    style = Stroke(width = 2f * s)
                )

                // 上层烟熏亚克力顶板
                drawRoundRect(
                    color = Color(0x33FFFFFF),
                    topLeft = Offset(cx - w * 0.46f, cy - h * 0.56f),
                    size = Size(w * 0.92f, h * 0.88f),
                    cornerRadius = CornerRadius(10f * s, 10f * s),
                    style = Stroke(width = 1.4f * s)
                )

                // 4 颗铜柱
                listOf(-0.38f to -0.32f, 0.38f to -0.32f, -0.38f to 0.32f, 0.38f to 0.32f).forEach { (fx, fy) ->
                    drawCircle(Color(0xFFD4A13E), radius = 3.2f * s, center = Offset(cx + w * fx, cy + h * fy))
                }

                // 中央 3010 散热风扇
                val fanCenter = Offset(cx - w * 0.16f, cy - h * 0.08f)
                val fanR = 16.5f * s
                drawCircle(Color(0xAA000000), radius = fanR, center = fanCenter)
                drawCircle(
                    color = if (telemetry.fanDutyPct > 0) palette.accent else palette.textMuted.copy(alpha = 0.4f),
                    radius = fanR,
                    center = fanCenter,
                    style = Stroke(width = 1.5f * s)
                )
                for (b in 0 until 5) {
                    val rad = Math.toRadians((fanAngleDeg + b * 72f).toDouble())
                    val ex = fanCenter.x + (cos(rad) * fanR * 0.78f).toFloat()
                    val ey = fanCenter.y + (sin(rad) * fanR * 0.78f).toFloat()
                    drawLine(
                        color = if (telemetry.fanDutyPct > 0) palette.accent else palette.textMuted,
                        start = fanCenter,
                        end = Offset(ex, ey),
                        strokeWidth = 2.2f * s
                    )
                }
                drawCircle(Color(0xFF1F2633), radius = 4.2f * s, center = fanCenter)

                // ESP32-S3 核心板 + 状态灯
                val mcuLeft = cx + w * 0.08f
                val mcuTop = cy - h * 0.28f
                drawRoundRect(
                    color = Color(0xFF142030),
                    topLeft = Offset(mcuLeft, mcuTop),
                    size = Size(34f * s, 26f * s),
                    cornerRadius = CornerRadius(3f * s, 3f * s)
                )
                drawRoundRect(
                    color = palette.accent,
                    topLeft = Offset(mcuLeft, mcuTop),
                    size = Size(34f * s, 26f * s),
                    cornerRadius = CornerRadius(3f * s, 3f * s),
                    style = Stroke(width = 1.1f * s)
                )
                drawCircle(
                    color = if (telemetry.safetyState == SafetyState.ARMED) palette.ok else palette.danger,
                    radius = 2.6f * s,
                    center = Offset(mcuLeft + 27f * s, mcuTop + 13f * s)
                )

                // 前灯 1×16 与 尾灯 4×18 灯条
                drawRoundRect(
                    color = frontLedColor,
                    topLeft = Offset(cx + w * 0.46f, cy - h * 0.34f),
                    size = Size(5.5f * s, h * 0.68f),
                    cornerRadius = CornerRadius(2.5f * s, 2.5f * s)
                )
                drawRoundRect(
                    color = rearLedColor,
                    topLeft = Offset(cx - w * 0.50f, cy - h * 0.35f),
                    size = Size(7f * s, h * 0.70f),
                    cornerRadius = CornerRadius(2.5f * s, 2.5f * s)
                )
            }
        }

        Text("FL ${telemetry.wheelRpm[0]}", color = palette.accent, fontSize = 11.sp, modifier = Modifier.align(Alignment.TopStart).padding(top = 18.dp))
        Text("FR ${telemetry.wheelRpm[1]}", color = palette.accent, fontSize = 11.sp, modifier = Modifier.align(Alignment.TopEnd).padding(top = 18.dp))
        Text("RL ${telemetry.wheelRpm[2]}", color = palette.accent, fontSize = 11.sp, modifier = Modifier.align(Alignment.BottomStart))
        Text("RR ${telemetry.wheelRpm[3]}", color = palette.accent, fontSize = 11.sp, modifier = Modifier.align(Alignment.BottomEnd))
    }
}

@Composable
private fun TouchControlStick(
    size: Dp,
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
            "[LS←→ 平移]  [RS←→ 转向]  [LT/RT 倒车/前进]  [A 旋转中心]  [LB/RB 挡位]  [Y 解锁]  [B 急停]  [LS↑↓ 已禁用]"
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
    pivotCenter: Int,
    turnMode: Int,
    macroOpen: Boolean,
    onSelectMode: (DriveModePreset) -> Unit,
    onSelectGear: (Int) -> Unit,
    onSelectPivot: (Int) -> Unit,
    onSelectTurn: (Int) -> Unit,
    onHornShort: () -> Unit,
    onToggleMacro: () -> Unit
) {
    val pivotLabel = when (pivotCenter) {
        1 -> "前心"
        2 -> "后心"
        else -> "中心"
    }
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
            if (activeMode.isMecanum) {
                QuickChip(pivotLabel, pivotCenter != 0, palette) { onSelectPivot((pivotCenter + 1) % 3) }
            }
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
            Text(
                if (isMecanum) "麦轮动作预设" else "漂移动作预设",
                color = palette.accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
            Text("×", color = palette.textPrimary, fontSize = 14.sp, modifier = Modifier.clickable(onClick = onClose))
        }
        items.forEach { macro ->
            QuickChip("${macro.title} (macroId=${macro.macroId})", false, palette) { onTrigger(macro) }
        }
    }
}
