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
import com.esp32s3.car.audio.BuzzerNote
import com.esp32s3.car.protocol.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    estopActive: Boolean,
    unlockGate: UnlockGate,
    unlockFeedback: String?,
    onUnlockHint: (String) -> Unit,
    onReconnect: () -> Unit,
    onForceTakeover: () -> Unit,
    onSelectMode: (DriveModePreset) -> Unit,
    onApplyRecommendedLighting: () -> Unit,
    onSaveLightingAsDefault: () -> Unit,
    modeLightBinds: List<Int>,
    onBindModeLight: (driveMode: Int, lightMode: Int) -> Unit,
    // 批次 6：车热点无外网时的两条可执行出路（网络设置 / 已缓存固件），
    // 由 MainActivity 的 openNetworkSettingsForUpdate / useCachedFirmwareFromDrawer 提供
    onOpenNetworkSettings: () -> Unit,
    onUseCachedFirmware: () -> Unit,
    onSelectGear: (Int) -> Unit,
    onSelectPivot: (Int) -> Unit,
    onSelectTurn: (Int) -> Unit,
    onUnlock: () -> Unit,
    onUserLock: () -> Unit,
    onUnlockProgress: (Int) -> Unit,
    onEstop: () -> Unit,
    onHornShort: () -> Unit,
    onHornLong: () -> Unit,
    onHornWarn: () -> Unit,
    onPlaySong: () -> Unit,
    onPlayBuzzerSeq: (List<Pair<Int, Int>>) -> Unit,
    /** v2.3.1 歌曲导入（透传给抽屉的导入面板） */
    buzzerImport: BuzzerImportState = BuzzerImportState(),
    buzzerStream: BuzzerStreamState = BuzzerStreamState(),
    onImportMidi: () -> Unit = {},
    onPickMidiTrack: (Int) -> Unit = {},
    onPreviewBuzzer: (List<BuzzerNote>) -> Unit = {},
    onStopBuzzerPreview: () -> Unit = {},
    onSendBuzzerStream: (List<BuzzerNote>) -> Unit = {},
    onSendBuzzerAbort: () -> Unit = {},
    /** v2.3.1 车端 NVS 歌单 */
    songList: SongListState = SongListState(),
    onSongSave: (Int, String, List<BuzzerNote>) -> Unit = { _, _, _ -> },
    onSongPlay: (Int) -> Unit = {},
    onSongDelete: (Int) -> Unit = {},
    onSongRefresh: () -> Unit = {},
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
    latestManifest: UpdateManifest?,
    cachedFirmware: CachedFirmwareMeta?,
    useUpdateMirror: Boolean,
    manifestUrl: String,
    onManifestUrlChange: (String) -> Unit,
    onToggleUpdateMirror: (Boolean) -> Unit,
    onGyroCal: () -> Unit,
    onUpdateCredentials: (newPin: String, newApPass: String) -> Unit,
    onSelectFirmwareBin: () -> Unit,
    onSelectFirmwareMeta: () -> Unit,
    onStartFirmwareOta: () -> Unit,
    onCheckAppUpdate: () -> Unit,
    onInstallAppUpdate: () -> Unit,
    onCacheFirmware: () -> Unit,
    onStartCachedFirmwareOta: () -> Unit,
    onTouchAxes: (throttle: Int, brake: Int, steer: Int, strafe: Int, handbrake: Boolean) -> Unit
) {
    val palette = if (activeMode.isMecanum) CockpitThemes.MecanumTactileCyan else CockpitThemes.DriftArcadeWhiteYellow
    var drawerOpen by remember { mutableStateOf(false) }
    var drawerTab by remember { mutableIntStateOf(0) }
    var simLayer by remember { mutableIntStateOf(0) }
    var statusDetailsExpanded by remember { mutableStateOf(false) }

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
            // 1. 顶部三段常驻栏（左=纯状态安全态显示，中=电量+连接+租约，右=抽屉+锁车/解锁切换+ESTOP）
            TopHudBar(
                palette = palette,
                telemetry = telemetry,
                hasControlLease = hasControlLease,
                leasePauseWarning = leasePauseWarning,
                estopActive = estopActive,
                unlockGate = unlockGate,
                statusDetailsExpanded = statusDetailsExpanded,
                onToggleStatusDetails = { statusDetailsExpanded = !statusDetailsExpanded },
                onOpenFaults = {
                    drawerTab = 2
                    drawerOpen = true
                    onMacroOpenChange(false)
                },
                onUnlock = {
                    clearLocalTouch()
                    onUnlock()
                },
                onUserLock = {
                    clearLocalTouch()
                    onUserLock()
                },
                onUnlockHint = onUnlockHint,
                onUnlockProgress = onUnlockProgress,
                onToggleDrawer = {
                    drawerOpen = !drawerOpen
                    if (drawerOpen) onMacroOpenChange(false)
                },
                onEstop = onEstop
            )

            // 1.5 单告警优先级全宽条（EdgeTX 优先级：断连 > 故障 > 租约 > 解锁反馈 > 输入未回中）+ 按需次要详情
            CockpitStatusBanner(
                palette = palette,
                telemetry = telemetry,
                gamepadConnected = gamepadConnected,
                hasControlLease = hasControlLease,
                leasePauseWarning = leasePauseWarning,
                inputsCentered = inputsCentered,
                estopActive = estopActive,
                unlockFeedback = unlockFeedback,
                statusDetailsExpanded = statusDetailsExpanded,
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
                        TouchControlStick(stickSize, palette, if (activeMode.isMecanum) "左右平移" else "左右转向") { x, _ ->
                            if (activeMode.isMecanum) {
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
                        TouchControlStick(
                            stickSize,
                            palette,
                            when {
                                activeMode.isMecanum -> "油门/原地转向"
                                activeMode == DriveModePreset.DRIFT_FORZA -> "油门/刹车"
                                else -> "油门/倒车"
                            }
                        ) { x, y ->
                            if (activeMode.isMecanum) {
                                touchThrottle = (y * 1000).toInt()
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
                        TouchControlStick(stickSize, palette, if (activeMode.isMecanum) "左右平移" else "左右转向") { x, _ ->
                            if (activeMode.isMecanum) {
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
                                when {
                                    activeMode.isMecanum -> "油门/原地转向"
                                    activeMode == DriveModePreset.DRIFT_FORZA -> "油门/刹车"
                                    else -> "油门/倒车"
                                }
                            ) { x, y ->
                                if (activeMode.isMecanum) {
                                    touchThrottle = (y * 1000).toInt()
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

            // 4. 底部高频快捷条（普通/漂移正常/Forza + 1-4挡 + 转向/双闪 + 喇叭 + 动作预设）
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
                onApplyRecommendedLighting = onApplyRecommendedLighting,
                onSaveLightingAsDefault = onSaveLightingAsDefault,
                modeLightBinds = modeLightBinds,
                onBindModeLight = onBindModeLight,
                onOpenNetworkSettings = onOpenNetworkSettings,
                onUseCachedFirmware = onUseCachedFirmware,
                onMatrixPreset = onMatrixPreset,
                onMatrixToggleCell = onMatrixToggleCell,
                onMatrixApplyCustom = onMatrixApplyCustom,
                onSelectPivot = onSelectPivot,
                onHornShort = onHornShort,
                onHornLong = onHornLong,
                onHornWarn = onHornWarn,
                onPlaySong = onPlaySong,
                onPlayBuzzerSeq = onPlayBuzzerSeq,
                buzzerImport = buzzerImport,
                buzzerStream = buzzerStream,
                onImportMidi = onImportMidi,
                onPickMidiTrack = onPickMidiTrack,
                onPreviewBuzzer = onPreviewBuzzer,
                onStopBuzzerPreview = onStopBuzzerPreview,
                onSendBuzzerStream = onSendBuzzerStream,
                onSendBuzzerAbort = onSendBuzzerAbort,
                songList = songList,
                onSongSave = onSongSave,
                onSongPlay = onSongPlay,
                onSongDelete = onSongDelete,
                onSongRefresh = onSongRefresh,
                onFanChange = onFanChange,
                onTsmChange = onTsmChange,
                onTorqueChange = onTorqueChange,
                onHeadlessZero = onHeadlessZero,
                otaStatusText = otaStatusText,
                otaProgressPct = otaProgressPct,
                appUpdateStatusText = appUpdateStatusText,
                appUpdateProgressPct = appUpdateProgressPct,
                latestManifest = latestManifest,
                cachedFirmware = cachedFirmware,
                useUpdateMirror = useUpdateMirror,
                manifestUrl = manifestUrl,
                onManifestUrlChange = onManifestUrlChange,
                onToggleUpdateMirror = onToggleUpdateMirror,
                onGyroCal = onGyroCal,
                onUpdateCredentials = onUpdateCredentials,
                onSelectFirmwareBin = onSelectFirmwareBin,
                onSelectFirmwareMeta = onSelectFirmwareMeta,
                onStartFirmwareOta = onStartFirmwareOta,
                onCheckAppUpdate = onCheckAppUpdate,
                onInstallAppUpdate = onInstallAppUpdate,
                onCacheFirmware = onCacheFirmware,
                onStartCachedFirmwareOta = onStartCachedFirmwareOta,
                onClose = { drawerOpen = false }
            )
        }
    }
}

@Composable
private fun TopHudBar(
    palette: CockpitPalette,
    telemetry: TelemetryState,
    hasControlLease: Boolean,
    leasePauseWarning: Boolean,
    estopActive: Boolean,
    unlockGate: UnlockGate,
    statusDetailsExpanded: Boolean,
    onToggleStatusDetails: () -> Unit,
    onOpenFaults: () -> Unit,
    onUnlock: () -> Unit,
    onUserLock: () -> Unit,
    onUnlockHint: (String) -> Unit,
    onUnlockProgress: (Int) -> Unit,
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
    val activeFaultCount = if (telFresh) CarProtocolConfig.decodeFaults(telemetry.faultMask).size else 0
    // 门闩结论由 MainActivity 统一计算后传入，这里只消费，不再本地复制一份判断
    val waitTelemetryForUnlock = unlockGate == UnlockGate.WAIT_TELEMETRY
    val isDriving = telFresh && !estopActive &&
        (telemetry.safetyState == SafetyState.ARMED || telemetry.safetyState == SafetyState.SOFT_BRAKE)

    // 左段：纯状态显示（去掉 clickable 解锁，避免与右侧切换按钮重复入口）
    val safetyText = when {
        !telFresh -> "遥测过期"
        estopActive || telemetry.safetyState == SafetyState.FAULT_LATCHED -> "故障锁存"
        telemetry.safetyState == SafetyState.LOCKED -> "已锁定"
        telemetry.safetyState == SafetyState.ARMED -> "已解锁行驶"
        telemetry.safetyState == SafetyState.SOFT_BRAKE -> "软刹"
        else -> telemetry.safetyState.label
    }
    val safetyColor = when {
        !telFresh -> palette.warn
        estopActive || telemetry.safetyState == SafetyState.FAULT_LATCHED -> palette.danger
        telemetry.safetyState == SafetyState.ARMED -> palette.ok
        telemetry.safetyState == SafetyState.SOFT_BRAKE -> palette.warn
        else -> palette.accent
    }
    val safetyBg = when {
        !telFresh -> palette.warn.copy(alpha = 0.16f)
        estopActive || telemetry.safetyState == SafetyState.FAULT_LATCHED -> palette.danger.copy(alpha = 0.22f)
        telemetry.safetyState == SafetyState.ARMED -> palette.ok.copy(alpha = 0.16f)
        telemetry.safetyState == SafetyState.SOFT_BRAKE -> palette.warn.copy(alpha = 0.18f)
        else -> palette.accent.copy(alpha = 0.16f)
    }

    val connText = when {
        telFresh -> "已连"
        telemetry.connected && telemetry.telemetryStale -> "等遥测"
        telemetry.reconnecting -> "重连#${telemetry.reconnectAttempt}"
        else -> "断连"
    }
    val leaseText = when {
        leasePauseWarning -> "将失权"
        hasControlLease -> "有租约"
        else -> "无租约"
    }
    val linkSummaryColor = when {
        !telFresh || !hasControlLease -> palette.danger
        leasePauseWarning -> palette.warn
        else -> palette.ok
    }

    // 右侧统一切换按钮的长按 1.5s 计时状态（纯 UI 计时，满 1.5s 才触发 onUnlock）
    val scope = rememberCoroutineScope()
    var holdingUnlockProgress by remember { mutableFloatStateOf(0f) }
    // v2.3.1：松手后保留已积累的解锁进度，下次长按从这里续上（复位：解锁成功）
    var unlockedHoldingPct by remember { mutableFloatStateOf(0f) }
    // 车端回显的灯效/解锁进度（-1 = 无进度层）：HUD 与灯效用同一个数
    val carLightProgress = telemetry.lightProgress
    val latestIsDriving by rememberUpdatedState(isDriving)
    val latestWaitTelemetry by rememberUpdatedState(waitTelemetryForUnlock)
    val latestOnUnlock by rememberUpdatedState(onUnlock)
    val latestOnUserLock by rememberUpdatedState(onUserLock)
    val latestOnUnlockHint by rememberUpdatedState(onUnlockHint)
    val latestOnUnlockProgress by rememberUpdatedState(onUnlockProgress)

    val toggleColor = when {
        waitTelemetryForUnlock -> palette.textMuted
        isDriving -> palette.accent
        holdingUnlockProgress > 0f -> palette.warn
        else -> palette.ok
    }
    // 进度以车端回显（lp）为准，本地计时只负责「按下瞬间」的即时反馈
    val shownProgress = when {
        holdingUnlockProgress > 0f && carLightProgress >= 0 ->
            maxOf(holdingUnlockProgress * 100f, carLightProgress.toFloat())
        holdingUnlockProgress > 0f -> holdingUnlockProgress * 100f
        carLightProgress > 0 -> carLightProgress.toFloat()
        else -> unlockedHoldingPct * 100f
    }
    val toggleLabel = when {
        waitTelemetryForUnlock -> "等遥测"
        isDriving -> "锁车"
        shownProgress > 1f -> "长按 ${shownProgress.toInt().coerceIn(1, 100)}%"
        else -> "长按解锁"
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 1) 左段：纯中文安全态显示（不可点击解锁）
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(palette.cornerRadius))
                .background(safetyBg)
                .border(1.5.dp, safetyColor, RoundedCornerShape(palette.cornerRadius))
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Text(
                text = safetyText,
                color = safetyColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }

        // 2) 中段：电量 + 连接 + 租约紧凑显示（点击展开/收起次要详情）
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            BatteryHudPill(
                percent = telemetry.batteryPercent,
                vbat = telemetry.vbat,
                inaOk = telemetry.inaOk,
                color = batColor,
                palette = palette
            )
            Spacer(Modifier.width(6.dp))
            HudPill(
                text = "$connText · $leaseText ${if (statusDetailsExpanded) "▲" else "▾"}",
                borderColor = linkSummaryColor,
                textColor = linkSummaryColor,
                palette = palette,
                onClick = onToggleStatusDetails
            )
            if (activeFaultCount > 0) {
                Spacer(Modifier.width(6.dp))
                HudPill(
                    text = "故障×$activeFaultCount",
                    borderColor = palette.danger,
                    textColor = palette.danger,
                    palette = palette,
                    onClick = onOpenFaults
                )
            }
        }

        // 3) 右段：外设抽屉 + 同一位置「锁车 / 解锁 / 长按解锁」切换按钮 + 独立红底「ESTOP」
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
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
                    .background(toggleColor.copy(alpha = if (holdingUnlockProgress > 0f) 0.30f else 0.16f))
                    .border(1.5.dp, toggleColor, RoundedCornerShape(palette.cornerRadius))
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            when {
                                // 遥测过期且本地无 ESTOP 锁存：只提示等待，绝不发 FLAG_UNLOCK_REQ
                                latestWaitTelemetry -> {
                                    waitForUpOrCancellation()
                                    latestOnUnlockHint("等待实时遥测：暂不解锁，请确认车端在线后重试")
                                }

                                // 行驶中：点一下即安静锁车（锁车不是解锁，保持短按）
                                latestIsDriving -> {
                                    val up = waitForUpOrCancellation()
                                    if (up != null) latestOnUserLock()
                                }

                                // v2.3.1：所有解锁统一 1.5s 长按，并把进度实时下发给车灯
                                else -> {
                                    var completed = false
                                    // 续接：上次松手时已积累的比例作为起点
                                    val resumeMs =
                                        (unlockedHoldingPct * UNLOCK_LONG_PRESS_MS.toFloat()).toLong()
                                    val holdJob = scope.launch {
                                        val totalMs = UNLOCK_LONG_PRESS_MS
                                        val stepMs = 50L
                                        var elapsed = resumeMs
                                        while (elapsed < totalMs) {
                                            holdingUnlockProgress =
                                                (elapsed.toFloat() / totalMs).coerceIn(0.02f, 1f)
                                            latestOnUnlockProgress(
                                                (holdingUnlockProgress * 100).toInt().coerceIn(1, 99)
                                            )
                                            delay(stepMs)
                                            elapsed += stepMs
                                        }
                                        holdingUnlockProgress = 1f
                                        latestOnUnlockProgress(100)
                                        completed = true
                                        unlockedHoldingPct = 0f
                                        latestOnUnlock()
                                    }
                                    waitForUpOrCancellation()
                                    holdJob.cancel()
                                    // 未完成则保留进度供下次续接（已完成就清零）
                                    if (!completed) unlockedHoldingPct = holdingUnlockProgress
                                    holdingUnlockProgress = 0f
                                    // 松手一律清层：达成后若 requestUnlock 失败（未回中/无租约/车端拒绝），
                                    // 进度层也不该停满格等 2s 超时。固件的 -1 只关灯效层，不影响解锁脉冲。
                                    latestOnUnlockProgress(-1)
                                    if (!completed) {
                                        latestOnUnlockHint("解锁需长按 1.5s：松手已取消")
                                    }
                                }
                            }
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(toggleLabel, color = toggleColor, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
            }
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
    gamepadConnected: Boolean,
    hasControlLease: Boolean,
    leasePauseWarning: Boolean,
    inputsCentered: Boolean,
    estopActive: Boolean,
    unlockFeedback: String?,
    statusDetailsExpanded: Boolean,
    onOpenFaults: () -> Unit,
    onReconnect: () -> Unit,
    onForceTakeover: () -> Unit
) {
    val telFresh = telemetry.connected && !telemetry.telemetryStale
    val activeFaults = if (telFresh) CarProtocolConfig.decodeFaults(telemetry.faultMask) else emptyList()
    val hasCarFault = estopActive || (telFresh && (telemetry.safetyState == SafetyState.FAULT_LATCHED || activeFaults.isNotEmpty()))
    val hasLeaseIssue = leasePauseWarning || (
        !hasControlLease && (
            telemetry.safetyState == SafetyState.ARMED ||
                telemetry.safetyState == SafetyState.SOFT_BRAKE ||
                (telFresh && (telemetry.faultMask and 0x0100) != 0)
            )
        )
    val hasUnlockMsg = !unlockFeedback.isNullOrBlank()
    val showNotCenteredAlert = !inputsCentered && (
        !telFresh ||
            telemetry.safetyState == SafetyState.LOCKED ||
            telemetry.safetyState == SafetyState.FAULT_LATCHED ||
            hasUnlockMsg
        )

    // 1) 单告警优先级全宽条（EdgeTX 单告警：遥测丢失/断连 > 车端故障 > 租约异常 > 解锁反馈 > 输入未回中）
    val bannerColor: Color?
    val bannerText: String?
    val showReconnectActions: Boolean
    val showFaultDetailAction: Boolean

    when {
        !telFresh -> {
            val errDetail = telemetry.lastAuthError?.let { " ($it)" } ?: ""
            bannerColor = palette.danger
            bannerText = when {
                telemetry.connected && telemetry.telemetryStale -> "已认证，等待首帧实时遥测..."
                telemetry.reconnecting -> "连接已断开，正在第 ${telemetry.reconnectAttempt} 次自动重连$errDetail"
                else -> "连接已断开，遥测已过期（已停发 UDP）$errDetail"
            }
            showReconnectActions = !telemetry.connected
            showFaultDetailAction = false
        }
        hasCarFault -> {
            bannerColor = palette.danger
            bannerText = if (activeFaults.isNotEmpty()) {
                "车端故障：${activeFaults.joinToString(" · ")}（请长按右侧「长按解锁」1.5s）"
            } else {
                "故障/ESTOP 锁存，请检查后长按右侧「长按解锁」1.5s"
            }
            showReconnectActions = false
            showFaultDetailAction = true
        }
        hasLeaseIssue -> {
            bannerColor = if (leasePauseWarning) palette.warn else palette.danger
            bannerText = if (leasePauseWarning) {
                "即将释放控制权（失焦/弹窗，退后台后撤销租约）"
            } else {
                "控制租约已撤销，请回中后使用右侧按钮解锁"
            }
            showReconnectActions = false
            showFaultDetailAction = false
        }
        hasUnlockMsg -> {
            bannerColor = palette.warn
            bannerText = unlockFeedback!!
            showReconnectActions = false
            showFaultDetailAction = false
        }
        showNotCenteredAlert -> {
            bannerColor = palette.warn
            bannerText = "输入未回中：请松开摇杆/扳机后再按右侧按钮解锁"
            showReconnectActions = false
            showFaultDetailAction = false
        }
        else -> {
            bannerColor = null
            bannerText = null
            showReconnectActions = false
            showFaultDetailAction = false
        }
    }

    // 2) 次要信息（电流/功率/延迟、输入回中、手柄状态）仅在未解锁、故障、解锁失败或展开状态详情时显示
    val showSecondaryDetails = statusDetailsExpanded || !telFresh || telemetry.safetyState != SafetyState.ARMED || hasCarFault || hasUnlockMsg

    if (bannerText == null && !showSecondaryDetails) return

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (bannerText != null && bannerColor != null) {
            val shape = RoundedCornerShape(palette.cornerRadius)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(bannerColor.copy(alpha = 0.16f))
                    .border(1.dp, bannerColor, shape)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(bannerColor)
                )
                Text(
                    text = bannerText,
                    color = bannerColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                if (showReconnectActions) {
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
                if (showFaultDetailAction) {
                    HudPill(
                        text = "故障明细",
                        borderColor = palette.danger,
                        textColor = palette.danger,
                        palette = palette,
                        onClick = onOpenFaults
                    )
                }
            }
        }

        if (showSecondaryDetails) {
            val metrics = if (telFresh) {
                "${"%.1f".format(telemetry.curr)}A · ${"%.1f".format(telemetry.pwr)}W · ${telemetry.latUs}µs"
            } else {
                "--A · --W · 过期"
            }
            val inputLabel = if (inputsCentered) "输入回中" else "输入未回中"
            val gpLabel = if (gamepadConnected) "手柄在线(400ms)" else "触控模式 · 锁车=安静断电 / ESTOP=故障红闪"
            Text(
                text = "$metrics  |  $inputLabel  |  $gpLabel",
                color = if (telFresh && telemetry.currSat) palette.danger else palette.textMuted,
                fontSize = 10.sp,
                modifier = Modifier.padding(horizontal = 4.dp)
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
    var prevConnected by remember { mutableStateOf(false) }
    var prevSafetyState by remember { mutableStateOf(SafetyState.LOCKED) }
    var yawOriginDeg by remember { mutableFloatStateOf(0f) }
    var smoothDeltaYawDeg by remember { mutableFloatStateOf(0f) }
    var fanAngleDeg by remember { mutableFloatStateOf(0f) }
    var animTick by remember { mutableIntStateOf(0) }
    var pulseTimeSec by remember { mutableFloatStateOf(0f) }
    val latestTel by rememberUpdatedState(telemetry)

    LaunchedEffect(telemetry.connected, telemetry.safetyState) {
        if (!prevConnected && telemetry.connected) {
            yawOriginDeg = telemetry.yawEstDeg
            smoothDeltaYawDeg = 0f
        } else if (prevSafetyState != SafetyState.ARMED && telemetry.safetyState == SafetyState.ARMED) {
            yawOriginDeg = telemetry.yawEstDeg
            smoothDeltaYawDeg = 0f
        } else if (!telemetry.connected) {
            smoothDeltaYawDeg = 0f
        }
        prevConnected = telemetry.connected
        prevSafetyState = telemetry.safetyState
    }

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
                    val targetDeltaYaw = if (t.connected) (t.yawEstDeg - yawOriginDeg) else 0f
                    smoothDeltaYawDeg += (targetDeltaYaw - smoothDeltaYawDeg) * alpha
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
                "YAW ${"%.1f".format(telemetry.yawRateDps)}°/s · 偏航误差 ${"%.1f".format(telemetry.slipEstDeg)}° · TILT ${"%.1f".format(telemetry.tiltDeg)}°",
                color = if (tiltWarn) palette.danger else palette.textMuted,
                fontSize = 10.sp
            )
        }

        // 等比缩放 195×128mm 双层亚克力车模（标准俯视：车头向上，四轮独立 RPM + 风扇 PWM + 真实偏航角）
        Canvas(modifier = Modifier.fillMaxSize().padding(vertical = 18.dp)) {
            @Suppress("UNUSED_EXPRESSION")
            animTick
            val s = min(size.width / 170f, size.height / 195f)
            val cx = size.width / 2f
            val cy = size.height / 2f
            val bodyW = 72f * s
            val bodyH = 152f * s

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

            // Compose rotate 顺时针为正，固件 yawEstDeg 左转(CCW)为正 -> 取 -smoothDeltaYawDeg
            rotate(degrees = -smoothDeltaYawDeg, pivot = Offset(cx, cy)) {
                val wheelCenters = listOf(
                    Offset(cx - bodyW * 0.68f, cy - bodyH * 0.34f), // FL (左上)
                    Offset(cx + bodyW * 0.68f, cy - bodyH * 0.34f), // FR (右上)
                    Offset(cx - bodyW * 0.68f, cy + bodyH * 0.34f), // RL (左下)
                    Offset(cx + bodyW * 0.68f, cy + bodyH * 0.34f)  // RR (右下)
                )
                val rollerDirs = floatArrayOf(-1f, 1f, 1f, -1f)
                val wheelW = 22f * s
                val wheelH = 44f * s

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
                    // 正转速 wheelPhases 递增 -> ty 递减（纹路向上=车头前进方向滚动）
                    val shift = (wheelPhases[idx] / 10f) * (9f * s)
                    var ty = wheelH * 0.42f - shift
                    while (ty > -wheelH * 0.44f) {
                        val y1 = wc.y + ty
                        val y2 = if (activeMode.isMecanum) y1 - rollerDirs[idx] * 5f * s else y1
                        drawLine(
                            color = if (activeMode.isMecanum) palette.accent.copy(alpha = 0.78f) else Color(0xAAFFD600),
                            start = Offset(left + 3f * s, y1.coerceIn(top + 2f * s, top + wheelH - 2f * s)),
                            end = Offset(left + wheelW - 3f * s, y2.coerceIn(top + 2f * s, top + wheelH - 2f * s)),
                            strokeWidth = if (activeMode.isMecanum) 1.6f * s else 2.0f * s
                        )
                        ty -= 9f * s
                    }
                }

                // 下层黑亚克力底板
                drawRoundRect(
                    color = Color(0xFF0C1018),
                    topLeft = Offset(cx - bodyW / 2f, cy - bodyH / 2f),
                    size = Size(bodyW, bodyH),
                    cornerRadius = CornerRadius(12f * s, 12f * s)
                )
                drawRoundRect(
                    color = frontLedColor,
                    topLeft = Offset(cx - bodyW / 2f, cy - bodyH / 2f),
                    size = Size(bodyW, bodyH),
                    cornerRadius = CornerRadius(12f * s, 12f * s),
                    style = Stroke(width = 2f * s)
                )

                // 上层烟熏亚克力顶板
                drawRoundRect(
                    color = Color(0x33FFFFFF),
                    topLeft = Offset(cx - bodyW * 0.44f, cy - bodyH * 0.46f),
                    size = Size(bodyW * 0.88f, bodyH * 0.92f),
                    cornerRadius = CornerRadius(10f * s, 10f * s),
                    style = Stroke(width = 1.4f * s)
                )

                // 4 颗铜柱
                listOf(-0.32f to -0.38f, 0.32f to -0.38f, -0.32f to 0.38f, 0.32f to 0.38f).forEach { (fx, fy) ->
                    drawCircle(Color(0xFFD4A13E), radius = 3.2f * s, center = Offset(cx + bodyW * fx, cy + bodyH * fy))
                }

                // 偏后部 3010 散热风扇
                val fanCenter = Offset(cx, cy + bodyH * 0.16f)
                val fanR = 15.5f * s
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

                // 偏前部 ESP32-S3 核心板 + 状态灯
                val mcuW = 26f * s
                val mcuH = 34f * s
                val mcuLeft = cx - mcuW / 2f
                val mcuTop = cy - bodyH * 0.28f
                drawRoundRect(
                    color = Color(0xFF142030),
                    topLeft = Offset(mcuLeft, mcuTop),
                    size = Size(mcuW, mcuH),
                    cornerRadius = CornerRadius(3f * s, 3f * s)
                )
                drawRoundRect(
                    color = palette.accent,
                    topLeft = Offset(mcuLeft, mcuTop),
                    size = Size(mcuW, mcuH),
                    cornerRadius = CornerRadius(3f * s, 3f * s),
                    style = Stroke(width = 1.1f * s)
                )
                drawCircle(
                    color = if (telemetry.safetyState == SafetyState.ARMED) palette.ok else palette.danger,
                    radius = 2.6f * s,
                    center = Offset(mcuLeft + mcuW / 2f, mcuTop + 7f * s)
                )

                // 前灯 1×16（车头上方）与 尾灯 4×18（车尾下方）
                drawRoundRect(
                    color = frontLedColor,
                    topLeft = Offset(cx - bodyW * 0.34f, cy - bodyH * 0.50f),
                    size = Size(bodyW * 0.68f, 5.5f * s),
                    cornerRadius = CornerRadius(2.5f * s, 2.5f * s)
                )
                drawRoundRect(
                    color = rearLedColor,
                    topLeft = Offset(cx - bodyW * 0.35f, cy + bodyH * 0.50f - 7f * s),
                    size = Size(bodyW * 0.70f, 7f * s),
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
            "[LS←→ 平移]  [RS←→ 转向]  [LT/RT 倒车/前进]  [SELECT 旋转中心]  [A 手刹]  [B 锁车/解锁]  [Y 解锁]  (故障后长按1.5s)"
        DriveModePreset.DRIFT_FORZA ->
            "[LS←→ 转向]  [LT 刹车 / RT 油门]  [A 按住手刹]  [LB/RB 挡位]  [B 锁车/解锁]  [Y 解锁]  (故障/ESTOP后长按1.5s)"
        DriveModePreset.DRIFT_STREET, DriveModePreset.DRIFT_NORMAL ->
            "[LS←→ 转向]  [LT/RT 倒车/前进]  [A 按住手刹]  [LB/RB 挡位]  [B 锁车/解锁]  [Y 解锁]  (故障/ESTOP后长按1.5s)"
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
            DriveModePreset.VISIBLE_MODES.forEach { preset ->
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
