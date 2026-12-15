package com.esp32s3.car.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.esp32s3.car.audio.BuzzerNote
import com.esp32s3.car.protocol.BuzzerImportState
import com.esp32s3.car.protocol.BuzzerStreamState
import com.esp32s3.car.protocol.CachedFirmwareMeta
import com.esp32s3.car.protocol.CarProtocolConfig
import com.esp32s3.car.protocol.CarProtocolConfig.TELEMETRY_SMOOTH_RATE
import com.esp32s3.car.protocol.DriveModePreset
import com.esp32s3.car.protocol.MacroPreset
import com.esp32s3.car.protocol.SafetyState
import com.esp32s3.car.protocol.SongListState
import com.esp32s3.car.protocol.TelemetryState
import com.esp32s3.car.protocol.UpdateManifest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt

private class SmoothTelemetryHolder {
    var animTimeSec: Float = 0f
    val wheelRpm = FloatArray(4)
    var yawRateDps: Float = 0f
    var yawEstDeg: Float = 0f
    var slipEstDeg: Float = 0f
    var tiltDeg: Float = 0f
    var unlockCharge: Float = 0f
    var armedFlash: Float = 0f
    var estopFlash: Float = 0f
    var shockwave: Float = 0f
}

private data class MechaToastBanner(
    val id: Long,
    val tag: String,
    val message: String,
    val rightTag: String,
    val accent: Color,
)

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
    modePalettes: Map<Int, List<String>> = emptyMap(),
    onModePalette: (
        mode: Int?,
        bg: String?,
        primary: String?,
        secondary: String?,
        reset: Boolean,
        persist: Boolean
    ) -> Unit = { _, _, _, _, _, _ -> },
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
    buzzerImport: BuzzerImportState = BuzzerImportState(),
    buzzerStream: BuzzerStreamState = BuzzerStreamState(),
    onImportMidi: () -> Unit = {},
    onPickMidiTrack: (Int) -> Unit = {},
    onPreviewBuzzer: (List<BuzzerNote>) -> Unit = {},
    onStopBuzzerPreview: () -> Unit = {},
    onSendBuzzerStream: (List<BuzzerNote>) -> Unit = {},
    onSendBuzzerAbort: () -> Unit = {},
    songList: SongListState = SongListState(),
    onSongSave: (Int, String, List<BuzzerNote>) -> Unit = { _, _, _ -> },
    onSongPlay: (Int) -> Unit = {},
    onSongDelete: (Int) -> Unit = {},
    onSongRefresh: () -> Unit = {},
    onMacroTrigger: (MacroPreset) -> Unit,
    onLightChange: (mode: Int?, bright: Int, colorHex: String, pattern: Int, speed: Int) -> Unit,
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
    onTouchAxes: (throttle: Int, brake: Int, steer: Int, strafe: Int, handbrake: Boolean) -> Unit,
    mechaThemeId: String = "acid",
    onSelectMechaTheme: (String) -> Unit = {},
    fxLite: Boolean = false,
    onToggleFxLite: (Boolean) -> Unit = {},
    safetyEvents: List<SafetyEventEntry> = emptyList(),
    haptics: MechaHaptics? = null,
) {
    val activeSlotHexes = modePalettes[lightMode]
    val carBgColor = MechaPalettes.parseHexColorOr(activeSlotHexes?.getOrNull(0), Color(0xFF102030))
    val carPrimaryColor = MechaPalettes.parseHexColorOr(
        if (lightMode == 4) customColorHex else activeSlotHexes?.getOrNull(1),
        MechaPalettes.Acid.accent,
    )
    val carSecondaryColor = MechaPalettes.parseHexColorOr(
        activeSlotHexes?.getOrNull(2),
        MechaPalettes.Acid.accent2,
    )
    val matrixColor = MechaPalettes.parseHexColorOr(matrixColorHex, Color(0xFFFFD600))

    val mechaAccent = remember(mechaThemeId, carPrimaryColor, carSecondaryColor) {
        MechaPalettes.resolve(mechaThemeId, carPrimaryColor, carSecondaryColor)
    }
    val palette = remember(mechaAccent, activeMode.isMecanum) {
        CockpitThemes.fromMecha(mechaAccent, isArcade = !activeMode.isMecanum)
    }

    var drawerOpen by remember { mutableStateOf(false) }
    var drawerTab by remember { mutableIntStateOf(0) }
    var simLayer by remember { mutableIntStateOf(0) }
    var authDialogOpen by remember { mutableStateOf(false) }

    var touchThrottle by remember { mutableIntStateOf(0) }
    var touchBrake by remember { mutableIntStateOf(0) }
    var touchSteer by remember { mutableIntStateOf(0) }
    var touchHandbrake by remember { mutableStateOf(false) }

    var unlockChargingActive by remember { mutableStateOf(false) }
    var showArmedStamp by remember { mutableStateOf(false) }
    var unlockBeaconActive by remember { mutableStateOf(false) }
    var transientBanner by remember { mutableStateOf<MechaToastBanner?>(null) }

    val scope = rememberCoroutineScope()
    val bannerProgress = remember { Animatable(0f) }

    val smoothHolder = remember { SmoothTelemetryHolder() }
    val frameTickState = remember { mutableIntStateOf(0) }
    val latestTelemetry = remember { mutableStateOf(telemetry) }
    latestTelemetry.value = telemetry

    // 保留为 State<Float> 对象，绝不在根 Composable 读取 .value，只在子 Canvas draw 阶段读取（0 顶层重组）
    val infinite = rememberInfiniteTransition(label = "mechaInf")
    val rimFlowState = infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(4500, easing = LinearEasing), RepeatMode.Restart),
        label = "rimFlow",
    )
    val ringSpinState = infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(24000, easing = LinearEasing), RepeatMode.Restart),
        label = "ringSpin",
    )
    val hazardState = infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart),
        label = "hazard",
    )
    val sheenState = infinite.animateFloat(
        initialValue = -0.5f,
        targetValue = 1.6f,
        animationSpec = infiniteRepeatable(tween(3600, easing = LinearEasing), RepeatMode.Restart),
        label = "sheen",
    )

    fun pushBanner(tag: String, msg: String, rightTag: String = "50Hz UDP", accent: Color = palette.accent) {
        transientBanner = MechaToastBanner(System.currentTimeMillis(), tag, msg, rightTag, accent)
    }

    LaunchedEffect(transientBanner?.id) {
        val current = transientBanner ?: return@LaunchedEffect
        bannerProgress.snapTo(1f)
        bannerProgress.animateTo(
            targetValue = 0f,
            animationSpec = tween(durationMillis = MechaMotion.NOTIFICATION_AUTO_HIDE_MS.toInt(), easing = LinearEasing),
        )
        if (transientBanner?.id == current.id) {
            transientBanner = null
        }
    }

    var prevSafety by remember { mutableStateOf(telemetry.safetyState) }
    LaunchedEffect(telemetry.safetyState) {
        if (prevSafety != SafetyState.ARMED && telemetry.safetyState == SafetyState.ARMED) {
            haptics?.unlockArmed()
            pushBanner("UNIT-01 // ONLINE", "SYSTEM ARMED · 50Hz UDP 租约锁定 · 四驱差速动力就绪", "Q1 ON", MechaSafetyColors.Ok)
            smoothHolder.armedFlash = 0.01f
            smoothHolder.shockwave = 0.01f
            showArmedStamp = true
            delay(680)
            showArmedStamp = false
        }
        prevSafety = telemetry.safetyState
    }

    LaunchedEffect(estopActive) {
        if (estopActive) {
            unlockChargingActive = false
            smoothHolder.unlockCharge = 0f
            smoothHolder.armedFlash = 0f
            smoothHolder.shockwave = 0f
            showArmedStamp = false
            smoothHolder.estopFlash = 1f
        }
    }

    LaunchedEffect(activeMode) {
        if (activeMode == DriveModePreset.DRIFT_STREET && touchHandbrake) {
            touchHandbrake = false
            onTouchAxes(touchThrottle, touchBrake, touchSteer, 0, false)
        }
    }

    val sessionBusy = remember(telemetry.lastAuthError) {
        telemetry.lastAuthError?.contains("SESSION_BUSY", ignoreCase = true) == true
    }
    LaunchedEffect(sessionBusy) {
        if (sessionBusy) authDialogOpen = true
    }

    val yawHistory = remember { mutableStateListOf<Float>() }
    val slipHistory = remember { mutableStateListOf<Float>() }
    LaunchedEffect(telemetry.yawRateDps, telemetry.slipEstDeg, gamepadConnected) {
        if (gamepadConnected) {
            yawHistory.add((telemetry.yawRateDps / 180f).coerceIn(-1f, 1f))
            if (yawHistory.size > 36) yawHistory.removeAt(0)
            slipHistory.add((telemetry.slipEstDeg / 45f).coerceIn(-1f, 1f))
            if (slipHistory.size > 36) slipHistory.removeAt(0)
        }
    }

    // 120fps VSYNC 指数平滑与零重组特效推进循环
    LaunchedEffect(Unit) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                val dt = if (lastNanos == 0L) 1f / 60f else ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = frameNanos
                smoothHolder.animTimeSec += dt
                val alpha = 1f - exp(-TELEMETRY_SMOOTH_RATE * dt)
                val src = latestTelemetry.value
                for (i in 0..3) {
                    val target = src.wheelRpm.getOrElse(i) { 0 }.toFloat()
                    smoothHolder.wheelRpm[i] += (target - smoothHolder.wheelRpm[i]) * alpha
                }
                smoothHolder.yawRateDps += (src.yawRateDps - smoothHolder.yawRateDps) * alpha
                smoothHolder.yawEstDeg += (src.yawEstDeg - smoothHolder.yawEstDeg) * alpha
                smoothHolder.slipEstDeg += (src.slipEstDeg - smoothHolder.slipEstDeg) * alpha
                smoothHolder.tiltDeg += (src.tiltDeg - smoothHolder.tiltDeg) * alpha
                if (smoothHolder.armedFlash > 0f) {
                    smoothHolder.armedFlash += dt * 1.45f
                    if (smoothHolder.armedFlash >= 1f) smoothHolder.armedFlash = 0f
                }
                if (smoothHolder.shockwave > 0f) {
                    smoothHolder.shockwave += dt * 2.1f
                    if (smoothHolder.shockwave >= 1.2f) smoothHolder.shockwave = 0f
                }
                if (smoothHolder.estopFlash > 0f) {
                    smoothHolder.estopFlash = (smoothHolder.estopFlash - dt * 2.2f).coerceAtLeast(0f)
                }
                frameTickState.intValue++
            }
        }
    }

    BackHandler(enabled = drawerOpen || macroOpen || authDialogOpen) {
        when {
            authDialogOpen -> authDialogOpen = false
            drawerOpen -> drawerOpen = false
            macroOpen -> onMacroOpenChange(false)
        }
    }

    // 全局 5 态安全外框色（1:1 `.screen[data-safety=...]`）
    val screenFrameColor = when {
        estopActive || telemetry.safetyState == SafetyState.FAULT_LATCHED -> MechaSafetyColors.Danger
        !telemetry.connected -> Color(0xFF475569)
        telemetry.safetyState == SafetyState.SOFT_BRAKE -> MechaSafetyColors.Warn.copy(alpha = 0.85f)
        telemetry.safetyState == SafetyState.LOCKED -> MechaSafetyColors.Locked.copy(alpha = 0.60f)
        else -> palette.accent.copy(alpha = 0.40f)
    }

    CompositionLocalProvider(
        LocalMechaAccent provides mechaAccent,
        LocalFxLite provides fxLite,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(MechaSurfaces.BgBase)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .border(
                    width = if (estopActive || telemetry.safetyState == SafetyState.FAULT_LATCHED) 2.dp else 1.5.dp,
                    color = screenFrameColor,
                ),
        ) {
            val rootMaxWidth = maxWidth
            val wDp = rootMaxWidth.value
            val hDp = maxHeight.value
            var formFactor by remember { mutableStateOf(classifyFormFactor(wDp, hDp)) }
            formFactor = classifyFormFactorStable(wDp, hDp, formFactor)

            val isPhone = formFactor == CockpitFormFactor.ULTRA_WIDE_PHONE
            val isTablet = formFactor == CockpitFormFactor.WIDE_TABLET
            val baseDensity = LocalDensity.current
            val cappedFontScale = (baseDensity.fontScale * fontScaleFor(formFactor)).coerceAtMost(1.42f)

            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, cappedFontScale)
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    // ===== 0. 全局 28dp 战术网格 + 3 处全息舞台环境光（1:1 `.screen::before`） =====
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val step = 28f * density
                        val gridCol = palette.accent.copy(alpha = 0.042f)
                        var x = 0f
                        while (x < size.width) {
                            drawLine(gridCol, Offset(x, 0f), Offset(x, size.height), 1f)
                            x += step
                        }
                        var y = 0f
                        while (y < size.height) {
                            drawLine(gridCol, Offset(0f, y), Offset(size.width, y), 1f)
                            y += step
                        }
                        if (!fxLite) {
                            // 中心舞台泛光
                            drawRect(
                                brush = Brush.radialGradient(
                                    colors = listOf(palette.accent.copy(alpha = 0.11f), Color.Transparent),
                                    center = Offset(size.width * 0.5f, size.height * 0.48f),
                                    radius = size.minDimension * 0.65f,
                                )
                            )
                            // 左上角泛光
                            drawRect(
                                brush = Brush.radialGradient(
                                    colors = listOf(palette.accent.copy(alpha = 0.08f), Color.Transparent),
                                    center = Offset(size.width * 0.12f, size.height * 0.15f),
                                    radius = size.minDimension * 0.42f,
                                )
                            )
                            // 右下角 accent2 橙光
                            drawRect(
                                brush = Brush.radialGradient(
                                    colors = listOf(palette.accent2.copy(alpha = 0.09f), Color.Transparent),
                                    center = Offset(size.width * 0.88f, size.height * 0.85f),
                                    radius = size.minDimension * 0.46f,
                                )
                            )
                        }
                    }

                    // ===== 1. 主界面纵向骨架（顶栏 + 中控区 + 底栏） =====
                    Column(modifier = Modifier.fillMaxSize()) {
                        TopHudBar(
                            palette = palette,
                            telemetry = telemetry,
                            isPhone = isPhone,
                            hasControlLease = hasControlLease,
                            estopActive = estopActive,
                            unlockGate = unlockGate,
                            unlockBeaconActive = unlockBeaconActive,
                            rimFlowProvider = { if (fxLite) 0f else rimFlowState.value },
                            sheenProvider = { if (fxLite) -1f else sheenState.value },
                            onFaultClick = {
                                haptics?.click()
                                drawerTab = 3
                                drawerOpen = true
                            },
                            onConnectionClick = {
                                haptics?.click()
                                authDialogOpen = true
                            },
                            onDrawerToggle = {
                                haptics?.click()
                                drawerOpen = !drawerOpen
                            },
                            onUnlockHint = { hint ->
                                haptics?.reject()
                                onUnlockHint(hint)
                                pushBanner("UNLOCK GATE", hint, "HOLD 1.5s", MechaSafetyColors.Warn)
                            },
                            onUnlockVisualCharge = { frac ->
                                smoothHolder.unlockCharge = frac
                                val activeNow = frac > 0.01f
                                if (unlockChargingActive != activeNow) unlockChargingActive = activeNow
                            },
                            onUnlockProgressFraction = { frac ->
                                val pct = if (frac <= 0f) -1 else (frac * 100f).roundToInt().coerceIn(0, 100)
                                onUnlockProgress(pct)
                                if (frac > 0.05f) haptics?.unlockPulse(frac)
                            },
                            onUnlockComplete = {
                                unlockChargingActive = false
                                smoothHolder.unlockCharge = 0f
                                onUnlock()
                            },
                            onUserLock = {
                                haptics?.click()
                                onUserLock()
                                pushBanner("STANDBY // LOCKED", "已切换至锁车安全态 (Q1 断开)", "Q1 OFF", MechaSafetyColors.Locked)
                            },
                            onEstop = {
                                unlockChargingActive = false
                                smoothHolder.unlockCharge = 0f
                                smoothHolder.armedFlash = 0f
                                smoothHolder.shockwave = 0f
                                showArmedStamp = false
                                smoothHolder.estopFlash = 1f
                                haptics?.estopAlert()
                                pushBanner("EMERGENCY // ESTOP", "ESTOP 急停锁存 · Q1 供电总线已切断", "FAULT LATCHED", MechaSafetyColors.Danger)
                                onEstop()
                            },
                        )

                        val middleMod = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = if (isPhone) 10.dp else 16.dp, vertical = if (isPhone) 4.dp else 10.dp)

                        val renderStateProvider = {
                            val _tick = frameTickState.intValue
                            MechaViewportRenderState(
                                animTimeSec = smoothHolder.animTimeSec + (_tick * 0f),
                                wheelRpm = smoothHolder.wheelRpm,
                                yawRateDps = smoothHolder.yawRateDps,
                                yawEstDeg = smoothHolder.yawEstDeg,
                                slipEstDeg = smoothHolder.slipEstDeg,
                                tiltDeg = smoothHolder.tiltDeg,
                                fanDutyPct = telemetry.fanDutyPct,
                                safetyState = telemetry.safetyState,
                                lightMode = lightMode,
                                lightBright = lightBright,
                                carBgColor = carBgColor,
                                carPrimaryColor = carPrimaryColor,
                                carSecondaryColor = carSecondaryColor,
                                turnMode = turnMode,
                                brakeActive = touchBrake > 20,
                                handbrakeActive = touchHandbrake,
                                matrixEnabled = matrixEnabled,
                                matrixRows = matrixRows,
                                matrixColor = matrixColor,
                                unlockChargeFraction = smoothHolder.unlockCharge,
                                shockwaveProgress = smoothHolder.shockwave,
                            )
                        }

                        val lockedTouchFeedback: () -> Unit = {
                            haptics?.reject()
                            pushBanner("LOCKED // 控车已锁定", "请按住右上角「长按 1.5s 解锁」上线 Q1 动力后再操作摇杆", "HOLD UNLOCK", MechaSafetyColors.Locked)
                            scope.launch {
                                unlockBeaconActive = true
                                delay(1100)
                                unlockBeaconActive = false
                            }
                        }

                        val isDrivable = telemetry.connected && telemetry.safetyState == SafetyState.ARMED && !estopActive
                        val ringSpinProvider: () -> Float = { if (fxLite) 0f else ringSpinState.value }

                        if (formFactor == CockpitFormFactor.SQUARE_FOLDABLE) {
                            Column(
                                modifier = middleMod,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                MechaChassisViewport(
                                    palette = palette,
                                    telemetry = telemetry,
                                    driveMode = activeMode,
                                    gear = gear,
                                    compactOsd = true,
                                    fxLite = fxLite,
                                    renderStateProvider = renderStateProvider,
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth().height(152.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    LeftControlZone(
                                        palette = palette,
                                        gamepadConnected = gamepadConnected,
                                        isPhone = false,
                                        stickSize = 132.dp,
                                        drivable = isDrivable,
                                        throttleValue = touchThrottle,
                                        brakeValue = touchBrake,
                                        ringSpinProvider = ringSpinProvider,
                                        yawHistory = yawHistory,
                                        slipHistory = slipHistory,
                                        onLockedTouch = lockedTouchFeedback,
                                        onThrottleBrake = { thr, brk ->
                                            touchThrottle = thr; touchBrake = brk
                                            onTouchAxes(thr, brk, touchSteer, 0, touchHandbrake)
                                        },
                                    )
                                    HandbrakeHoldButton(
                                        palette = palette,
                                        active = touchHandbrake,
                                        enabled = isDrivable,
                                        streetBlocked = activeMode == DriveModePreset.DRIFT_STREET,
                                        size = 60.dp,
                                        onStreetBlockedTap = {
                                            haptics?.reject()
                                            pushBanner("STREET // 手刹互斥", "街道模式已禁用手刹，请切至「常规」或「AVCS」使用", "MODE MUTEX", MechaSafetyColors.Warn)
                                        },
                                        onLockedTap = lockedTouchFeedback,
                                        onHoldChange = { held ->
                                            touchHandbrake = held
                                            if (held) haptics?.click()
                                            onTouchAxes(touchThrottle, touchBrake, touchSteer, 0, held)
                                        },
                                    )
                                    RightControlZone(
                                        palette = palette,
                                        telemetry = telemetry,
                                        gamepadConnected = gamepadConnected,
                                        isPhone = false,
                                        stickSize = 132.dp,
                                        drivable = isDrivable,
                                        steerValue = touchSteer,
                                        handbrakeActive = touchHandbrake,
                                        streetMode = activeMode == DriveModePreset.DRIFT_STREET,
                                        showInlineHandbrake = false,
                                        ringSpinProvider = ringSpinProvider,
                                        onLockedTouch = lockedTouchFeedback,
                                        onStreetHandbrakeBlocked = {},
                                        onHandbrakeChange = {},
                                        onSteerChange = { st ->
                                            touchSteer = st
                                            onTouchAxes(touchThrottle, touchBrake, st, 0, touchHandbrake)
                                        },
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = middleMod,
                                horizontalArrangement = Arrangement.spacedBy(if (isPhone) 8.dp else 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LeftControlZone(
                                    palette = palette,
                                    gamepadConnected = gamepadConnected,
                                    isPhone = isPhone,
                                    stickSize = if (isPhone) 114.dp else 142.dp,
                                    drivable = isDrivable,
                                    throttleValue = touchThrottle,
                                    brakeValue = touchBrake,
                                    ringSpinProvider = ringSpinProvider,
                                    yawHistory = yawHistory,
                                    slipHistory = slipHistory,
                                    onLockedTouch = lockedTouchFeedback,
                                    onThrottleBrake = { thr, brk ->
                                        touchThrottle = thr; touchBrake = brk
                                        onTouchAxes(thr, brk, touchSteer, 0, touchHandbrake)
                                    },
                                )

                                MechaChassisViewport(
                                    palette = palette,
                                    telemetry = telemetry,
                                    driveMode = activeMode,
                                    gear = gear,
                                    compactOsd = isPhone,
                                    fxLite = fxLite,
                                    renderStateProvider = renderStateProvider,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )

                                RightControlZone(
                                    palette = palette,
                                    telemetry = telemetry,
                                    gamepadConnected = gamepadConnected,
                                    isPhone = isPhone,
                                    stickSize = if (isPhone) 114.dp else 142.dp,
                                    drivable = isDrivable,
                                    steerValue = touchSteer,
                                    handbrakeActive = touchHandbrake,
                                    streetMode = activeMode == DriveModePreset.DRIFT_STREET,
                                    showInlineHandbrake = true,
                                    ringSpinProvider = ringSpinProvider,
                                    onLockedTouch = lockedTouchFeedback,
                                    onStreetHandbrakeBlocked = {
                                        haptics?.reject()
                                        pushBanner("STREET // 手刹互斥", "街道模式默认防抱死已禁用手刹，请切至「常规」或「AVCS」使用", "MODE MUTEX", MechaSafetyColors.Warn)
                                    },
                                    onHandbrakeChange = { held ->
                                        touchHandbrake = held
                                        if (held) haptics?.click()
                                        onTouchAxes(touchThrottle, touchBrake, touchSteer, 0, held)
                                    },
                                    onSteerChange = { st ->
                                        touchSteer = st
                                        onTouchAxes(touchThrottle, touchBrake, st, 0, touchHandbrake)
                                    },
                                )

                                if (isTablet) {
                                    TabletTelemetryRail(
                                        palette = palette,
                                        telemetry = telemetry,
                                        activeMode = activeMode,
                                        gear = gear,
                                        fanDuty = fanDuty,
                                        torqueFrontPct = torqueFrontPct,
                                        modifier = Modifier.width(236.dp).fillMaxHeight(),
                                    )
                                }
                            }
                        }

                        BottomQuickBar(
                            palette = palette,
                            activeMode = activeMode,
                            gear = gear,
                            turnMode = turnMode,
                            macroOpen = macroOpen,
                            isPhone = isPhone,
                            onSelectMode = { m ->
                                haptics?.click()
                                onSelectMode(m)
                                pushBanner("MODE // ${m.mechaShortLabel()}", "驾驶模式已切换 · 车端自动同步绑定灯效", "G$gear", palette.accent)
                            },
                            onSelectGear = { g ->
                                haptics?.click()
                                onSelectGear(g)
                                val sc = CarProtocolConfig.GEAR_SPEED_RATIOS.getOrElse(g - 1) { 1f }
                                pushBanner("GEAR // G$g", "动力上限切换至 ${(sc * 100).toInt()}% (${String.format("%.2f×", sc)})", activeMode.mechaShortLabel(), palette.accent)
                            },
                            onSelectTurn = { t ->
                                haptics?.click()
                                onSelectTurn(t)
                            },
                            onHornShort = {
                                haptics?.click()
                                onHornShort()
                            },
                            onToggleMacro = {
                                haptics?.click()
                                onMacroOpenChange(!macroOpen)
                            },
                        )
                    }

                    // ===== 2. 动作预设居中上浮弹层 =====
                    AnimatedVisibility(
                        visible = macroOpen,
                        enter = fadeIn(tween(200)) + scaleIn(initialScale = 0.94f) + slideInVertically { it / 3 },
                        exit = fadeOut(tween(160)) + scaleOut(targetScale = 0.94f) + slideOutVertically { it / 3 },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = if (isPhone) 54.dp else 66.dp),
                    ) {
                        MacroPopoverPanel(
                            palette = palette,
                            onTrigger = { preset ->
                                haptics?.click()
                                onMacroTrigger(preset)
                                onMacroOpenChange(false)
                                pushBanner("MACRO EXEC", "已触发动作预设：${preset.title}", "50Hz UDP", palette.accent)
                            },
                            onClose = { onMacroOpenChange(false) },
                        )
                    }

                    // ===== 3. 标志性斜纹机甲悬浮通知横幅（三段入场 + 2.4s 霓虹倒计时条） =====
                    val persistentSafetyBanner = resolvePersistentBanner(
                        telemetry = telemetry,
                        hasControlLease = hasControlLease,
                        leasePauseWarning = leasePauseWarning,
                        inputsCentered = inputsCentered,
                        unlockFeedback = unlockFeedback,
                        unlockChargingActive = unlockChargingActive,
                    )
                    val activeBanner = transientBanner ?: persistentSafetyBanner
                    val isPersistent = transientBanner == null && persistentSafetyBanner != null
                    AnimatedVisibility(
                        visible = activeBanner != null && !drawerOpen,
                        enter = fadeIn(tween(240)) + scaleIn(initialScale = 0.92f) + slideInVertically { -it / 2 },
                        exit = fadeOut(tween(220)) + scaleOut(targetScale = 0.92f) + slideOutVertically { -it / 2 },
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = if (isPhone) 54.dp else 72.dp),
                    ) {
                        activeBanner?.let { b ->
                            FloatingMechaBanner(
                                tag = b.tag,
                                message = b.message,
                                rightTag = b.rightTag,
                                accent = b.accent,
                                hazardProvider = { if (fxLite) 0f else hazardState.value },
                                progressProvider = if (isPersistent) null else ({ bannerProgress.value }),
                                isPhone = isPhone,
                                onActionClick = if (telemetry.faultMask != 0 || estopActive) {
                                    { drawerTab = 3; drawerOpen = true }
                                } else null,
                            )
                        }
                    }

                    // ===== 4. 右侧 4-Tab 工作台抽屉（使用 lambda offset，滑入滑出 0 根重组） =====
                    val drawerWidth = if (isPhone) (rootMaxWidth * 0.95f) else minOf(608.dp, rootMaxWidth * 0.86f)
                    val drawerOffsetState = animateDpAsState(
                        targetValue = if (drawerOpen) 0.dp else drawerWidth + 24.dp,
                        animationSpec = MechaMotion.panelSpring(),
                        label = "drawerSlide",
                    )

                    if (drawerOpen) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color(0x94030508))
                                .clickable { drawerOpen = false }
                        )
                    }

                    if (drawerOpen) {
                        RightControlDrawer(
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .width(drawerWidth)
                                .fillMaxHeight()
                                .offset { IntOffset(drawerOffsetState.value.roundToPx(), 0) },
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
                            onTabSelect = { t -> haptics?.click(); drawerTab = t },
                            onSimLayerSelect = { simLayer = it },
                            onLightChange = onLightChange,
                            onApplyRecommendedLighting = onApplyRecommendedLighting,
                            onSaveLightingAsDefault = onSaveLightingAsDefault,
                            modeLightBinds = modeLightBinds,
                            onBindModeLight = onBindModeLight,
                            modePalettes = modePalettes,
                            onModePalette = onModePalette,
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
                            onOpenNetworkSettings = onOpenNetworkSettings,
                            onUseCachedFirmware = onUseCachedFirmware,
                            onClose = { drawerOpen = false },
                            turnMode = turnMode,
                            touchBrake = touchBrake > 20,
                            touchHandbrake = touchHandbrake,
                            estopActive = estopActive,
                            isPhone = isPhone,
                            mechaThemeId = mechaThemeId,
                            onSelectMechaTheme = onSelectMechaTheme,
                            fxLite = fxLite,
                            onToggleFxLite = onToggleFxLite,
                            safetyEvents = safetyEvents,
                            haptics = haptics,
                        )
                    }

                    // ===== 5. SoftAP / PIN 鉴权 / SESSION_BUSY 强制接管弹窗 =====
                    if (authDialogOpen) {
                        MechaConnectionAuthModal(
                            palette = palette,
                            telemetry = telemetry,
                            sessionBusy = sessionBusy,
                            onOpenNetworkSettings = onOpenNetworkSettings,
                            onReconnect = {
                                haptics?.click()
                                onReconnect()
                                authDialogOpen = false
                            },
                            onForceTakeover = {
                                haptics?.click()
                                onForceTakeover()
                                authDialogOpen = false
                            },
                            onDismiss = { authDialogOpen = false },
                        )
                    }

                    // ===== 6. 全屏非拦截视觉层（仅 Canvas 帧读，0 顶层重组，稳锁 60-120fps） =====
                    FullScreenMechaFxOverlay(
                        accent = palette.accent,
                        showArmedStamp = showArmedStamp,
                        fxLite = fxLite,
                        fxTickProvider = { frameTickState.intValue },
                        unlockChargeProvider = { smoothHolder.unlockCharge },
                        armedFlashProvider = { smoothHolder.armedFlash },
                        estopFlashProvider = { smoothHolder.estopFlash },
                    )
                }
            }
        }
    }
}

@Composable
private fun TopHudBar(
    palette: CockpitPalette,
    telemetry: TelemetryState,
    isPhone: Boolean,
    hasControlLease: Boolean,
    estopActive: Boolean,
    unlockGate: UnlockGate,
    unlockBeaconActive: Boolean,
    rimFlowProvider: () -> Float,
    sheenProvider: () -> Float,
    onFaultClick: () -> Unit,
    onConnectionClick: () -> Unit,
    onDrawerToggle: () -> Unit,
    onUnlockHint: (String) -> Unit,
    onUnlockVisualCharge: (Float) -> Unit,
    onUnlockProgressFraction: (Float) -> Unit,
    onUnlockComplete: () -> Unit,
    onUserLock: () -> Unit,
    onEstop: () -> Unit,
) {
    val barHeight = if (isPhone) 50.dp else 64.dp
    val faultCount = Integer.bitCount(telemetry.faultMask)
    val isArmed = telemetry.safetyState == SafetyState.ARMED && !estopActive
    val safetyColor = when {
        estopActive || telemetry.safetyState == SafetyState.FAULT_LATCHED -> MechaSafetyColors.Danger
        telemetry.safetyState == SafetyState.SOFT_BRAKE -> MechaSafetyColors.Warn
        !telemetry.connected -> Color(0xFF94A3B8)
        isArmed -> palette.accent
        else -> MechaSafetyColors.Locked
    }
    val safetyLabel = when {
        estopActive || telemetry.safetyState == SafetyState.FAULT_LATCHED -> if (isPhone) "故障" else "FAULT 故障"
        !telemetry.connected -> if (isPhone) "断连" else "OFFLINE 断连"
        telemetry.safetyState == SafetyState.SOFT_BRAKE -> if (isPhone) "软刹" else "SOFT_BRAKE 软刹"
        isArmed -> if (isPhone) "布防" else "ARMED 布防"
        else -> if (isPhone) "锁车" else "LOCKED 锁车"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(barHeight)
            .background(Color(0xFF0A0D12))
    ) {
        // 3dp 流光霓虹顶边（1:1 `.top-hud::before` + `rimFlow`）
        Canvas(modifier = Modifier.fillMaxWidth().height(3.dp)) {
            when {
                estopActive || telemetry.safetyState == SafetyState.FAULT_LATCHED ->
                    drawRect(MechaSafetyColors.Danger)
                telemetry.safetyState == SafetyState.SOFT_BRAKE ->
                    drawRect(MechaSafetyColors.Warn)
                telemetry.safetyState == SafetyState.LOCKED ->
                    drawRect(MechaSafetyColors.Locked)
                else -> {
                    val shift = rimFlowProvider() * size.width
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                palette.accent,
                                palette.accent2,
                                palette.accent.copy(alpha = 0.25f),
                                palette.accent,
                                palette.accent2,
                            ),
                            startX = -size.width + shift,
                            endX = size.width + shift,
                        )
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = if (isPhone) 10.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // 左侧常驻：安全态 + 故障 ×n（永远可见，绝不进滚动区）
            Row(horizontalArrangement = Arrangement.spacedBy(if (isPhone) 5.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
                HudMechaPill(
                    text = safetyLabel,
                    borderColor = safetyColor,
                    bgColor = if (isArmed) palette.accent else safetyColor.copy(alpha = 0.22f),
                    textColor = if (isArmed) palette.onAccent else safetyColor,
                    compact = isPhone,
                )
                HudMechaPill(
                    text = "故障 ×$faultCount",
                    borderColor = if (faultCount > 0) MechaSafetyColors.Danger else MechaSurfaces.BorderDim,
                    bgColor = if (faultCount > 0) MechaSafetyColors.Danger.copy(alpha = 0.20f) else MechaSurfaces.Well,
                    textColor = if (faultCount > 0) Color(0xFFFF6B81) else MechaSurfaces.TextMuted,
                    compact = isPhone,
                    onClick = onFaultClick,
                )
            }

            // 中段居中：电量 + AP 连接与延迟/租约
            Row(horizontalArrangement = Arrangement.spacedBy(if (isPhone) 5.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
                BatteryHudPill(
                    vbat = telemetry.vbat,
                    percent = telemetry.batteryPercent,
                    showVoltage = !isPhone,
                    compact = isPhone,
                )

                val connColor = when {
                    !telemetry.connected -> Color(0xFF94A3B8)
                    telemetry.telemetryStale -> MechaSafetyColors.Warn
                    else -> MechaSafetyColors.Ok
                }
                val connText = when {
                    !telemetry.connected && telemetry.reconnecting -> "● 重连#${telemetry.reconnectAttempt}"
                    !telemetry.connected -> "● 未连AP"
                    telemetry.telemetryStale -> "● 链路抖动"
                    isPhone -> "● AP已连"
                    else -> "● AP已连  ${telemetry.latUs / 1000}ms // ${if (hasControlLease) "有租约" else "无租约"}"
                }
                HudMechaPill(
                    text = connText,
                    borderColor = if (!telemetry.connected) Color(0xFF475569) else MechaSurfaces.BorderMid,
                    bgColor = MechaSurfaces.Panel,
                    textColor = connColor,
                    compact = isPhone,
                    onClick = onConnectionClick,
                )
            }

            // 右侧常驻：工作台 + 1.5s 长按解锁 + ESTOP 急停
            Row(horizontalArrangement = Arrangement.spacedBy(if (isPhone) 5.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
                HudMechaPill(
                    text = if (isPhone) "▦" else "▦ 工作台",
                    borderColor = palette.accent.copy(alpha = 0.75f),
                    bgColor = MechaSurfaces.Elevated,
                    textColor = palette.accent,
                    compact = isPhone,
                    onClick = onDrawerToggle,
                )

                UnlockHoldButton(
                    palette = palette,
                    isPhone = isPhone,
                    armed = isArmed,
                    unlockGate = unlockGate,
                    beaconActive = unlockBeaconActive,
                    sheenProvider = sheenProvider,
                    onHint = onUnlockHint,
                    onVisualCharge = onUnlockVisualCharge,
                    onProgress = onUnlockProgressFraction,
                    onComplete = onUnlockComplete,
                    onUserLock = onUserLock,
                )

                val estopShape = MechaChamferShape(9.dp)
                Box(
                    modifier = Modifier
                        .widthIn(min = if (isPhone) 96.dp else 104.dp)
                        .height(if (isPhone) 42.dp else 50.dp)
                        .clip(estopShape)
                        .background(MechaSafetyColors.Estop)
                        .border(1.5.dp, Color(0xFFFF7082), estopShape)
                        .clickable(onClick = onEstop),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "ESTOP",
                        color = Color.White,
                        fontSize = if (isPhone) 13.sp else 14.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.2.sp,
                    )
                }
            }
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(MechaSurfaces.BorderDim))
    }
}

@Composable
fun BatteryHudPill(
    vbat: Float,
    percent: Int,
    showVoltage: Boolean = true,
    compact: Boolean = false,
) {
    val color = when {
        vbat <= CarProtocolConfig.VBAT_WARN_TRIGGER -> MechaSafetyColors.Danger
        vbat <= 10.8f -> MechaSafetyColors.Warn
        else -> MechaSafetyColors.Ok
    }
    val bars = when {
        percent >= 78 -> 4
        percent >= 52 -> 3
        percent >= 26 -> 2
        percent >= 8 -> 1
        else -> 0
    }
    val shape = MechaChamferShape(6.dp)
    Row(
        modifier = Modifier
            .heightIn(min = if (compact) 32.dp else 36.dp)
            .clip(shape)
            .background(MechaSurfaces.Panel)
            .border(1.dp, MechaSurfaces.BorderMid, shape)
            .padding(horizontal = if (compact) 7.dp else 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(1.5.dp), verticalAlignment = Alignment.CenterVertically) {
            for (i in 1..4) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .height(10.dp)
                        .background(if (i <= bars) color else MechaSurfaces.BorderDim)
                )
            }
        }
        Text(
            text = "BAT $percent%",
            color = color,
            fontSize = if (compact) 11.sp else 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
        )
        if (showVoltage) {
            Text(
                text = String.format("%.2fV", vbat),
                color = MechaSurfaces.TextSub,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HudMechaPill(
    text: String,
    borderColor: Color,
    bgColor: Color,
    textColor: Color,
    compact: Boolean,
    onClick: (() -> Unit)? = null,
) {
    val shape = MechaChamferShape(6.dp)
    Box(
        modifier = Modifier
            .heightIn(min = if (compact) 32.dp else 36.dp)
            .clip(shape)
            .background(bgColor)
            .border(1.dp, borderColor, shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = if (compact) 8.dp else 11.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = if (compact) 11.sp else 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun UnlockHoldButton(
    palette: CockpitPalette,
    isPhone: Boolean,
    armed: Boolean,
    unlockGate: UnlockGate,
    beaconActive: Boolean,
    sheenProvider: () -> Float,
    onHint: (String) -> Unit,
    onVisualCharge: (Float) -> Unit,
    onProgress: (Float) -> Unit,
    onComplete: () -> Unit,
    onUserLock: () -> Unit,
) {
    var holdProgress by remember { mutableFloatStateOf(0f) }
    val unlockScope = rememberCoroutineScope()
    val shape = MechaChamferShape(6.dp)
    val borderCol = when {
        beaconActive -> MechaSafetyColors.Warn
        armed -> MechaSafetyColors.Ok
        unlockGate == UnlockGate.WAIT_TELEMETRY -> MechaSurfaces.BorderDim
        else -> palette.accent
    }

    Box(
        modifier = Modifier
            .width(if (isPhone) 112.dp else 134.dp)
            .height(if (isPhone) 40.dp else 48.dp)
            .clip(shape)
            .background(if (armed) MechaSafetyColors.Ok.copy(alpha = 0.12f) else MechaSurfaces.Elevated)
            .border(if (beaconActive) 2.dp else 1.5.dp, borderCol, shape)
            .pointerInput(unlockGate, armed) {
                detectTapGestures(
                    onPress = {
                        if (armed) {
                            onUserLock()
                            return@detectTapGestures
                        }
                        if (unlockGate == UnlockGate.WAIT_TELEMETRY) {
                            onHint("未收到车端遥测，暂不可解锁")
                            return@detectTapGestures
                        }
                        val start = System.currentTimeMillis()
                        var completed = false
                        var released = false
                        val job = unlockScope.launch {
                            var lastPulseAt = -200L
                            while (!released) {
                                withFrameNanos { }
                                if (released) break
                                val elapsed = System.currentTimeMillis() - start
                                val frac = (elapsed.toFloat() / UNLOCK_LONG_PRESS_MS.toFloat()).coerceIn(0f, 1f)
                                holdProgress = frac
                                // 60-120fps 每帧直推视觉扫描弧（0 网络 / 0 根重组）
                                onVisualCharge(frac)
                                // 150ms 节流推送 WS unlock_progress 与渐强微震
                                if (elapsed - lastPulseAt >= 150L) {
                                    lastPulseAt = elapsed
                                    onProgress(frac)
                                }
                                if (elapsed >= UNLOCK_LONG_PRESS_MS) {
                                    completed = true
                                    holdProgress = 0f
                                    onVisualCharge(0f)
                                    onProgress(0f)
                                    onComplete()
                                    break
                                }
                            }
                        }
                        tryAwaitRelease()
                        released = true
                        job.cancel()
                        if (!completed) {
                            holdProgress = 0f
                            onVisualCharge(0f)
                            onProgress(0f)
                            onHint("需长按 1.5s 完成解锁")
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        // 使用 matchParentSize() 纯视觉绘制蓄能进度条与斜扫光，绝不影响按钮测量尺寸
        Canvas(modifier = Modifier.matchParentSize()) {
            if (holdProgress > 0f) {
                drawRect(
                    color = palette.accent.copy(alpha = 0.42f),
                    size = Size(size.width * holdProgress.coerceIn(0f, 1f), size.height),
                )
            }
            val sheen = sheenProvider()
            if (!armed && unlockGate != UnlockGate.WAIT_TELEMETRY && sheen in 0f..1.2f) {
                val sx = sheen * size.width
                val sw = size.width * 0.42f
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, Color(0x36FFFFFF), Color.Transparent),
                        startX = sx - sw,
                        endX = sx,
                    )
                )
            }
        }
        Text(
            text = when {
                holdProgress > 0f -> "蓄能 ${String.format("%.1fs", holdProgress * 1.5f)}"
                armed -> if (isPhone) "已布防" else "已布防 · 锁车"
                unlockGate == UnlockGate.WAIT_TELEMETRY -> "等遥测"
                else -> if (isPhone) "长按解锁" else "长按 1.5s 解锁"
            },
            color = if (armed) MechaSafetyColors.Ok else if (unlockGate == UnlockGate.WAIT_TELEMETRY) MechaSurfaces.TextMuted else palette.accent,
            fontSize = if (isPhone) 11.sp else 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
        )
    }
}

@Composable
fun HandbrakeHoldButton(
    palette: CockpitPalette,
    active: Boolean,
    enabled: Boolean,
    streetBlocked: Boolean = false,
    size: Dp = 64.dp,
    onStreetBlockedTap: () -> Unit = {},
    onLockedTap: () -> Unit = {},
    onHoldChange: (Boolean) -> Unit,
) {
    val shake = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val shape = MechaChamferShape(6.dp)
    val effectiveSize = size.coerceAtLeast(MinTouchTarget)
    val mutexWeak = streetBlocked || !enabled

    Box(
        modifier = Modifier
            .size(effectiveSize)
            .offset { IntOffset(shake.value.roundToInt(), 0) }
            .clip(shape)
            .background(
                when {
                    active -> palette.accent2
                    mutexWeak -> palette.accent2.copy(alpha = 0.06f)
                    else -> palette.accent2.copy(alpha = 0.15f)
                }
            )
            .border(
                width = if (active) 2.dp else 1.5.dp,
                color = if (mutexWeak) palette.accent2.copy(alpha = 0.36f) else palette.accent2,
                shape = shape,
            )
            .pointerInput(enabled, streetBlocked) {
                detectTapGestures(
                    onPress = {
                        if (streetBlocked) {
                            scope.launch {
                                listOf(-8f, 8f, -5f, 5f, 0f).forEach { shake.animateTo(it, tween(34)) }
                            }
                            onStreetBlockedTap()
                            return@detectTapGestures
                        }
                        if (!enabled) {
                            scope.launch {
                                listOf(-8f, 8f, -5f, 5f, 0f).forEach { shake.animateTo(it, tween(34)) }
                            }
                            onLockedTap()
                            return@detectTapGestures
                        }
                        onHoldChange(true)
                        tryAwaitRelease()
                        onHoldChange(false)
                    }
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "[P]",
                color = if (active) Color(0xFF060709) else palette.accent2.copy(alpha = if (mutexWeak) 0.45f else 1f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                text = "手刹",
                color = if (active) Color(0xFF060709) else palette.accent2.copy(alpha = if (mutexWeak) 0.45f else 1f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun LeftControlZone(
    palette: CockpitPalette,
    gamepadConnected: Boolean,
    isPhone: Boolean,
    stickSize: Dp,
    drivable: Boolean,
    throttleValue: Int,
    brakeValue: Int,
    ringSpinProvider: () -> Float,
    yawHistory: List<Float>,
    slipHistory: List<Float>,
    onLockedTouch: () -> Unit,
    onThrottleBrake: (Int, Int) -> Unit,
) {
    if (gamepadConnected) {
        Column(
            modifier = Modifier.width(if (isPhone) 168.dp else 210.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MechaTelemetryCard(title = "GAMEPAD INPUT", rightText = "LS-Y 禁用", primaryHeader = true, palette = palette) {
                MiniEnergyBar("RT 油门 ${(throttleValue / 10)}%", (throttleValue / 1000f).coerceIn(0f, 1f), palette.accent)
                MiniEnergyBar("LT 刹车 ${(brakeValue / 10)}%", (brakeValue / 1000f).coerceIn(0f, 1f), MechaSafetyColors.Danger)
            }
            MechaTelemetryCard(title = "YAW / SLIP 示波器", rightText = "LIVE", primaryHeader = false, palette = palette) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (isPhone) 48.dp else 68.dp)
                        .background(Color(0xFF07090D))
                        .border(1.dp, MechaSurfaces.BorderDim)
                ) {
                    val midY = size.height * 0.5f
                    drawLine(Color(0x18FFFFFF), Offset(0f, midY), Offset(size.width, midY), 1f)
                    drawOscTrace(yawHistory, palette.accent)
                    drawOscTrace(slipHistory, palette.accent2)
                }
            }
        }
    } else {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxHeight().width(if (isPhone) 144.dp else 188.dp),
        ) {
            if (!isPhone) {
                val pct = if (throttleValue > 0) "+${throttleValue / 10}%" else if (brakeValue > 0) "-${brakeValue / 10}%" else "0%"
                Text(
                    text = "THROTTLE // $pct",
                    color = palette.accent,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 0.8.sp,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            MechaTouchJoystick(
                palette = palette,
                size = stickSize,
                verticalAxis = true,
                drivable = drivable,
                arcColor = palette.accent,
                arcFraction = maxOf(throttleValue, brakeValue) / 1000f,
                ringSpinProvider = ringSpinProvider,
                onLockedTouch = onLockedTouch,
                onAxisNorm = { norm ->
                    val thr = if (norm > 0f) (norm * 1000f).roundToInt() else 0
                    val brk = if (norm < 0f) (-norm * 1000f).roundToInt() else 0
                    onThrottleBrake(thr, brk)
                },
            )
        }
    }
}

@Composable
private fun RightControlZone(
    palette: CockpitPalette,
    telemetry: TelemetryState,
    gamepadConnected: Boolean,
    isPhone: Boolean,
    stickSize: Dp,
    drivable: Boolean,
    steerValue: Int,
    handbrakeActive: Boolean,
    streetMode: Boolean,
    showInlineHandbrake: Boolean,
    ringSpinProvider: () -> Float,
    onLockedTouch: () -> Unit,
    onStreetHandbrakeBlocked: () -> Unit,
    onHandbrakeChange: (Boolean) -> Unit,
    onSteerChange: (Int) -> Unit,
) {
    if (gamepadConnected) {
        Column(
            modifier = Modifier.width(if (isPhone) 168.dp else 210.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MechaTelemetryCard(title = "RS 差速转向", rightText = "${steerValue / 10}%", primaryHeader = false, palette = palette) {
                MiniEnergyBar("差速舵", (abs(steerValue) / 1000f).coerceIn(0f, 1f), palette.accent2)
                Text(
                    text = if (handbrakeActive) "B 键手刹：拉起 LOCK" else "B 键手刹：松开",
                    color = if (handbrakeActive) palette.accent2 else MechaSurfaces.TextMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                )
            }
            if (isPhone) {
                MechaTelemetryCard(title = "4WD RPM 四轮", rightText = "LIVE", primaryHeader = true, palette = palette) {
                    listOf("FL", "FR", "RL", "RR").forEachIndexed { idx, lbl ->
                        val rpm = telemetry.wheelRpm.getOrElse(idx) { 0 }
                        SegmentedRpmRow(lbl, rpm, 360f, if (rpm < -15) Color(0xFF00E5FF) else palette.accent)
                    }
                }
            } else {
                MechaTelemetryCard(title = "手柄键位速查", rightText = "HID 400ms", primaryHeader = false, palette = palette) {
                    Text(
                        text = "LB/RB 换挡 · B 手刹\nA 鸣笛 · X/Y 切模式\nSTART 锁/解锁 · BACK 双闪",
                        color = MechaSurfaces.TextSub,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    } else if (isPhone && showInlineHandbrake) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxHeight(),
        ) {
            Box(modifier = Modifier.padding(top = 26.dp)) {
                HandbrakeHoldButton(
                    palette = palette,
                    active = handbrakeActive,
                    enabled = drivable,
                    streetBlocked = streetMode,
                    size = 56.dp,
                    onStreetBlockedTap = onStreetHandbrakeBlocked,
                    onLockedTap = onLockedTouch,
                    onHoldChange = onHandbrakeChange,
                )
            }
            MechaTouchJoystick(
                palette = palette,
                size = stickSize,
                verticalAxis = false,
                drivable = drivable,
                arcColor = palette.accent2,
                arcFraction = abs(steerValue) / 1000f,
                ringSpinProvider = ringSpinProvider,
                onLockedTouch = onLockedTouch,
                onAxisNorm = { norm -> onSteerChange((norm * 1000f).roundToInt()) },
            )
        }
    } else {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxHeight().width(188.dp),
        ) {
            if (showInlineHandbrake) {
                HandbrakeHoldButton(
                    palette = palette,
                    active = handbrakeActive,
                    enabled = drivable,
                    streetBlocked = streetMode,
                    size = 64.dp,
                    onStreetBlockedTap = onStreetHandbrakeBlocked,
                    onLockedTap = onLockedTouch,
                    onHoldChange = onHandbrakeChange,
                )
                Spacer(modifier = Modifier.height(10.dp))
            }
            Text(
                text = "DIFF YAW // ${steerValue / 10}%",
                color = palette.accent,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Black,
                letterSpacing = 0.8.sp,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            MechaTouchJoystick(
                palette = palette,
                size = stickSize,
                verticalAxis = false,
                drivable = drivable,
                arcColor = palette.accent2,
                arcFraction = abs(steerValue) / 1000f,
                ringSpinProvider = ringSpinProvider,
                onLockedTouch = onLockedTouch,
                onAxisNorm = { norm -> onSteerChange((norm * 1000f).roundToInt()) },
            )
        }
    }
}

/**
 * 1:1 视觉还原 HTML `.joy-ring-wrap` + `.joy-pad` + `.joy-knob`：
 * - 外圈 24s 慢速旋转虚线环 + 实时进度弧（左 accent / 右 accent2）
 * - 内盘径向发光芯 + 十字准星 + 机加工金属渐变摇杆球 + 45° 旋转橙色菱形芯
 */
@Composable
private fun MechaTouchJoystick(
    palette: CockpitPalette,
    size: Dp,
    verticalAxis: Boolean,
    drivable: Boolean,
    arcColor: Color,
    arcFraction: Float,
    ringSpinProvider: () -> Float,
    onLockedTouch: () -> Unit,
    onAxisNorm: (Float) -> Unit,
) {
    val thumbX = remember { Animatable(0f) }
    val thumbY = remember { Animatable(0f) }
    val shake = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var active by remember { mutableStateOf(false) }
    var rejectFlash by remember { mutableStateOf(false) }
    val outerWrapSize = size + 26.dp

    Box(
        modifier = Modifier
            .size(outerWrapSize)
            .offset { IntOffset(shake.value.roundToInt(), 0) }
            .pointerInput(drivable, verticalAxis) {
                val radiusPx = this.size.width * 0.30f
                detectDragGestures(
                    onDragStart = {
                        if (!drivable) {
                            onLockedTouch()
                            scope.launch {
                                rejectFlash = true
                                listOf(-8f, 8f, -5f, 5f, 0f).forEach { shake.animateTo(it, tween(34)) }
                                rejectFlash = false
                            }
                            return@detectDragGestures
                        }
                        active = true
                    },
                    onDragEnd = {
                        active = false
                        onAxisNorm(0f)
                        scope.launch { thumbX.animateTo(0f, MechaMotion.tactileOvershoot()) }
                        scope.launch { thumbY.animateTo(0f, MechaMotion.tactileOvershoot()) }
                    },
                    onDragCancel = {
                        active = false
                        onAxisNorm(0f)
                        scope.launch { thumbX.animateTo(0f, MechaMotion.tactileOvershoot()) }
                        scope.launch { thumbY.animateTo(0f, MechaMotion.tactileOvershoot()) }
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        if (!drivable) return@detectDragGestures
                        val nx = if (verticalAxis) 0f else (thumbX.value + dragAmount.x).coerceIn(-radiusPx, radiusPx)
                        val ny = if (verticalAxis) (thumbY.value + dragAmount.y).coerceIn(-radiusPx, radiusPx) else 0f
                        val dist = hypot(nx, ny)
                        val scale = if (dist > radiusPx && dist > 0f) radiusPx / dist else 1f
                        val fx = nx * scale
                        val fy = ny * scale
                        scope.launch { thumbX.snapTo(fx); thumbY.snapTo(fy) }
                        val raw = if (verticalAxis) (-fy / radiusPx) else (fx / radiusPx)
                        val dead = if (abs(raw) < CarProtocolConfig.STICK_DEADZONE) 0f else raw.coerceIn(-1f, 1f)
                        onAxisNorm(dead)
                    }
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = Offset(this.size.width * 0.5f, this.size.height * 0.5f)
            val outerR = this.size.minDimension * 0.47f
            val padR = this.size.minDimension * 0.39f

            // 外圈旋转虚线 SVG 环（在 draw 阶段读值，0 重组）
            rotate(degrees = ringSpinProvider(), pivot = c) {
                drawCircle(
                    color = Color(0x22FFFFFF),
                    radius = outerR,
                    center = c,
                    style = Stroke(width = 3.2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))),
                )
            }
            // 外圈实时推力进度弧
            if (arcFraction > 0.01f) {
                drawArc(
                    color = arcColor,
                    startAngle = -90f,
                    sweepAngle = 180f * arcFraction.coerceIn(0f, 1f),
                    useCenter = false,
                    topLeft = Offset(c.x - outerR, c.y - outerR),
                    size = Size(outerR * 2f, outerR * 2f),
                    style = Stroke(width = 4f, cap = StrokeCap.Round),
                )
            }

            // 摇杆底盘径向发光芯
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to palette.accent.copy(alpha = 0.12f),
                    0.50f to Color(0xEB101620),
                    0.88f to Color(0xFF07090D),
                    center = c,
                    radius = padR,
                ),
                radius = padR,
                center = c,
            )
            // 摇杆底盘发光边框
            drawCircle(
                color = when {
                    rejectFlash -> MechaSafetyColors.Danger
                    active -> palette.accent
                    else -> palette.accent.copy(alpha = 0.48f)
                },
                radius = padR,
                center = c,
                style = Stroke(width = if (active || rejectFlash) 2.6f else 1.8f),
            )
            // 十字准星线
            val crossCol = palette.accent.copy(alpha = 0.22f)
            drawLine(crossCol, Offset(c.x, c.y - padR * 0.72f), Offset(c.x, c.y + padR * 0.72f), 1.4f)
            drawLine(crossCol, Offset(c.x - padR * 0.72f, c.y), Offset(c.x + padR * 0.72f, c.y), 1.4f)

            // 机加工金属渐变摇杆球 + 45° 旋转 accent2 菱形芯
            val puckCenter = Offset(c.x + thumbX.value, c.y + thumbY.value)
            val puckR = padR * 0.36f
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to Color(0xFF2B364A),
                    0.65f to Color(0xFF10151E),
                    1.0f to Color(0xFF070A0E),
                    center = Offset(puckCenter.x - puckR * 0.25f, puckCenter.y - puckR * 0.25f),
                    radius = puckR * 1.4f,
                ),
                radius = puckR,
                center = puckCenter,
            )
            drawCircle(
                color = palette.accent,
                radius = puckR,
                center = puckCenter,
                style = Stroke(width = 2.4f),
            )
            // 45° 橙色菱形芯
            val d = puckR * 0.28f
            val diamond = Path().apply {
                moveTo(puckCenter.x, puckCenter.y - d)
                lineTo(puckCenter.x + d, puckCenter.y)
                lineTo(puckCenter.x, puckCenter.y + d)
                lineTo(puckCenter.x - d, puckCenter.y)
                close()
            }
            drawPath(diamond, color = palette.accent2)
        }
    }
}

/**
 * 1:1 视觉还原 HTML `.tel-rail` 4 张独立机甲遥测卡：
 * - 01 // 4WD RPM（实心酸柠斜纹顶栏 + 分段虚线转速柱）
 * - 02 // INA226 POWER（3 格嵌入式数值槽）
 * - 03 // IMU ATTITUDE（3 格嵌入式数值槽）
 * - 04 // SYS STATUS（3 行状态读数）
 */
@Composable
private fun TabletTelemetryRail(
    palette: CockpitPalette,
    telemetry: TelemetryState,
    activeMode: DriveModePreset,
    gear: Int,
    fanDuty: Int,
    torqueFrontPct: Int,
    modifier: Modifier = Modifier,
) {
    val gearScale = CarProtocolConfig.GEAR_SPEED_RATIOS.getOrElse(gear - 1) { 1f }
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        // Card 01: 实心酸柠斜纹顶栏
        MechaTelemetryCard(
            title = "01 // 4WD RPM",
            rightText = "G$gear · ${String.format("%.2f×", gearScale)}",
            primaryHeader = true,
            palette = palette,
        ) {
            listOf("FL", "FR", "RL", "RR").forEachIndexed { idx, name ->
                val rpm = telemetry.wheelRpm.getOrElse(idx) { 0 }
                SegmentedRpmRow(
                    label = name,
                    rpm = rpm,
                    maxRpm = (440f * gearScale).coerceAtLeast(120f),
                    color = if (rpm < -15) Color(0xFF00E5FF) else palette.accent,
                )
            }
        }

        // Card 02: INA226 POWER
        MechaTelemetryCard(
            title = "02 // INA226 POWER",
            rightText = if (telemetry.inaOk) "OK" else "ERR",
            rightColor = if (telemetry.inaOk) MechaSafetyColors.Ok else MechaSafetyColors.Danger,
            primaryHeader = false,
            palette = palette,
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                MetricCell("VBAT", String.format("%.2fV", telemetry.vbat), MechaSurfaces.TextMain, Modifier.weight(1f))
                MetricCell("CURR", String.format("%.2fA", telemetry.curr), if (telemetry.currSat) MechaSafetyColors.Danger else MechaSurfaces.TextMain, Modifier.weight(1f))
                MetricCell("PWR", String.format("%.1fW", telemetry.pwr), MechaSurfaces.TextMain, Modifier.weight(1f))
            }
        }

        // Card 03: IMU ATTITUDE
        MechaTelemetryCard(
            title = "03 // IMU ATTITUDE",
            rightText = "100Hz",
            primaryHeader = false,
            palette = palette,
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                MetricCell("YAW", "${telemetry.yawRateDps.toInt()}°/s", MechaSurfaces.TextMain, Modifier.weight(1f))
                MetricCell("SLIP", String.format("%.1f°", telemetry.slipEstDeg), palette.accent2, Modifier.weight(1f))
                MetricCell("TILT", String.format("%.1f°", telemetry.tiltDeg), if (telemetry.tiltDeg > 35f) MechaSafetyColors.Warn else MechaSurfaces.TextMain, Modifier.weight(1f))
            }
        }

        // Card 04: SYS STATUS
        MechaTelemetryCard(
            title = "04 // SYS STATUS",
            rightText = "50Hz",
            primaryHeader = false,
            palette = palette,
        ) {
            StatusKvRow("散热风扇 PWM", "$fanDuty%", MechaSurfaces.TextMain)
            StatusKvRow("前后扭矩分配", "$torqueFrontPct : ${100 - torqueFrontPct}", MechaSurfaces.TextMain)
            StatusKvRow("模式 / 档位", "${activeMode.mechaShortLabel()} · G$gear", palette.accent)
        }
    }
}

@Composable
private fun MechaTelemetryCard(
    title: String,
    rightText: String,
    primaryHeader: Boolean,
    palette: CockpitPalette,
    rightColor: Color? = null,
    content: @Composable () -> Unit,
) {
    val shape = MechaChamferShape(8.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xF0141922), Color(0xF50B0E14))
                )
            )
            .border(1.dp, Color(0x16FFFFFF), shape)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (primaryHeader) palette.accent else MechaSurfaces.Elevated)
        ) {
            if (primaryHeader) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val startX = size.width - 42f * density
                    var x = startX
                    while (x < size.width + size.height) {
                        drawLine(Color(0x2E000000), Offset(x, 0f), Offset(x - size.height, size.height), 4f)
                        x += 10f
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    color = if (primaryHeader) palette.onAccent else palette.accent,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 0.6.sp,
                )
                Text(
                    text = rightText,
                    color = rightColor ?: if (primaryHeader) palette.onAccent else MechaSurfaces.TextSub,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun SegmentedRpmRow(label: String, rpm: Int, maxRpm: Float, color: Color) {
    val frac = (abs(rpm) / maxRpm).coerceIn(0f, 1f)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, color = MechaSurfaces.TextSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, modifier = Modifier.width(20.dp))
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(8.dp)
                .background(MechaSurfaces.Well)
                .border(1.dp, MechaSurfaces.BorderDim)
        ) {
            val fillW = size.width * frac
            if (fillW > 1f) {
                drawRect(color, Offset.Zero, Size(fillW, size.height))
            }
            // 分段刻度切槽（1:1 `.rpm-track` repeating-linear-gradient）
            var gx = 10f * density
            while (gx < size.width) {
                drawLine(Color(0xFF060709), Offset(gx, 0f), Offset(gx, size.height), 2f)
                gx += 10f * density
            }
        }
        Text(
            text = "$rpm",
            color = MechaSurfaces.TextMain,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(32.dp),
        )
    }
}

@Composable
private fun MetricCell(k: String, v: String, vColor: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .background(MechaSurfaces.Well)
            .border(1.dp, MechaSurfaces.BorderDim)
            .padding(horizontal = 6.dp, vertical = 5.dp),
    ) {
        Text(k, color = MechaSurfaces.TextMuted, fontSize = 8.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
        Text(v, color = vColor, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.ExtraBold, maxLines = 1)
    }
}

@Composable
private fun StatusKvRow(k: String, v: String, vColor: Color) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(k, color = MechaSurfaces.TextSub, fontSize = 10.5.sp)
        Text(v, color = vColor, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.ExtraBold)
    }
}

@Composable
private fun BottomQuickBar(
    palette: CockpitPalette,
    activeMode: DriveModePreset,
    gear: Int,
    turnMode: Int,
    macroOpen: Boolean,
    isPhone: Boolean,
    onSelectMode: (DriveModePreset) -> Unit,
    onSelectGear: (Int) -> Unit,
    onSelectTurn: (Int) -> Unit,
    onHornShort: () -> Unit,
    onToggleMacro: () -> Unit,
) {
    val shape = MechaChamferShape(9.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = if (isPhone) 10.dp else 16.dp, vertical = if (isPhone) 4.dp else 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .clip(shape)
                .background(Brush.verticalGradient(listOf(Color(0xEB12161E), Color(0xF50A0C11))))
                .border(1.5.dp, palette.accent.copy(alpha = 0.38f), shape)
                .padding(horizontal = if (isPhone) 6.dp else 10.dp, vertical = if (isPhone) 3.dp else 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isPhone) 4.dp else 6.dp),
        ) {
            DriveModePreset.VISIBLE_MODES.forEach { preset ->
                DockChip(preset.mechaShortLabel(), preset == activeMode, palette, compact = isPhone) { onSelectMode(preset) }
            }
            DockDivider()
            (1..4).forEach { g ->
                DockChip("G$g", g == gear, palette, compact = isPhone) { onSelectGear(g) }
            }
            DockDivider()
            DockChip("◀", turnMode == 1 || turnMode == 3, palette, LightingStateColors.turn, isPhone) { onSelectTurn(if (turnMode == 1) 0 else 1) }
            DockChip("▶", turnMode == 2 || turnMode == 3, palette, LightingStateColors.turn, isPhone) { onSelectTurn(if (turnMode == 2) 0 else 2) }
            DockChip("⚠", turnMode == 3, palette, LightingStateColors.turn, isPhone) { onSelectTurn(if (turnMode == 3) 0 else 3) }
            DockChip("🔊", false, palette, compact = isPhone, onClick = onHornShort)
            DockChip(if (isPhone) "⚡" else "⚡ 预设", macroOpen, palette, palette.accent2, isPhone, onClick = onToggleMacro)
        }
    }
}

@Composable
private fun DockChip(
    label: String,
    selected: Boolean,
    palette: CockpitPalette,
    accentOverride: Color? = null,
    compact: Boolean,
    onClick: () -> Unit,
) {
    val activeCol = accentOverride ?: palette.accent
    val shape = MechaChamferShape(5.dp)
    Box(
        modifier = Modifier
            .heightIn(min = if (compact) 36.dp else 38.dp)
            .clip(shape)
            .background(if (selected) activeCol else MechaSurfaces.Panel)
            .border(1.dp, if (selected) activeCol else MechaSurfaces.BorderDim, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = if (compact) 8.dp else 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) palette.onAccent else MechaSurfaces.TextSub,
            fontSize = if (compact) 11.sp else 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun DockDivider() {
    Box(modifier = Modifier.width(1.dp).height(22.dp).background(MechaSurfaces.BorderMid))
}

@Composable
private fun MacroPopoverPanel(
    palette: CockpitPalette,
    onTrigger: (MacroPreset) -> Unit,
    onClose: () -> Unit,
) {
    val presets = remember { MacroPreset.entries.filter { !it.isMecanum } }
    val shape = MechaChamferShape(9.dp)
    Column(
        modifier = Modifier
            .widthIn(min = 320.dp, max = 420.dp)
            .clip(shape)
            .background(Color(0xF50B0E14))
            .border(1.5.dp, palette.accent, shape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("⚡ MACRO PRESETS // 动作预设", color = palette.accent, fontSize = 11.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black)
            Text("收起", color = MechaSurfaces.TextSub, fontSize = 11.sp, modifier = Modifier.clickable(onClick = onClose).padding(horizontal = 4.dp))
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            presets.forEach { preset ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(MechaChamferShape(5.dp))
                        .background(MechaSurfaces.Panel)
                        .border(1.dp, MechaSurfaces.BorderMid, MechaChamferShape(5.dp))
                        .clickable { onTrigger(preset) }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(preset.title, color = palette.textPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 2)
                }
            }
        }
    }
}

/**
 * 1:1 视觉还原 HTML `.mecha-banner`：斜纹滚动警示背景 + 实心机甲标签 + 2px 霓虹倒计时条
 */
@Composable
private fun FloatingMechaBanner(
    tag: String,
    message: String,
    rightTag: String,
    accent: Color,
    hazardProvider: () -> Float,
    progressProvider: (() -> Float)?,
    isPhone: Boolean,
    onActionClick: (() -> Unit)? = null,
) {
    val shape = MechaChamferShape(6.dp)
    Box(
        modifier = Modifier
            .widthIn(min = if (isPhone) 260.dp else 440.dp, max = if (isPhone) 440.dp else 640.dp)
            .clip(shape)
            .background(Color(0xEB090C12))
            .border(1.5.dp, accent, shape)
            .then(if (onActionClick != null) Modifier.clickable(onClick = onActionClick) else Modifier),
    ) {
        // 滚动斜纹背景（仅 Canvas draw 阶段读值，0 重组）
        Canvas(modifier = Modifier.matchParentSize()) {
            val stripeStep = 24f * density
            val off = hazardProvider() * stripeStep
            var x = -size.height + off
            while (x < size.width + size.height) {
                drawLine(accent.copy(alpha = 0.16f), Offset(x, 0f), Offset(x - size.height, size.height), 8f)
                x += stripeStep
            }
        }
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = if (isPhone) 4.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .background(accent)
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = tag,
                            color = Color(0xFF060709),
                            fontSize = if (isPhone) 8.5.sp else 9.5.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Black,
                        )
                    }
                    Text(
                        text = message,
                        color = MechaSurfaces.TextMain,
                        fontSize = if (isPhone) 10.sp else 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (onActionClick != null) {
                    Text(
                        text = "直达诊断 ›",
                        color = accent,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                } else if (!isPhone && rightTag.isNotBlank()) {
                    Text(
                        text = rightTag,
                        color = MechaSurfaces.TextSub,
                        fontSize = 9.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            if (progressProvider != null) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                ) {
                    val frac = progressProvider().coerceIn(0f, 1f)
                    if (frac > 0f) {
                        drawRect(accent, size = Size(size.width * frac, size.height))
                    }
                }
            }
        }
    }
}

/**
 * 全屏非拦截视觉特效层（仅 Canvas draw 阶段帧读，0 重组，去掉 800 条逐行扫描线，稳锁 60-120fps）
 */
@Composable
private fun FullScreenMechaFxOverlay(
    accent: Color,
    showArmedStamp: Boolean,
    fxLite: Boolean,
    fxTickProvider: () -> Int,
    unlockChargeProvider: () -> Float,
    armedFlashProvider: () -> Float,
    estopFlashProvider: () -> Float,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val _t = fxTickProvider()
            val unlockCharge = unlockChargeProvider() + (_t * 0f)
            val armedFlash = armedFlashProvider()
            val estopFlash = estopFlashProvider()

            if (unlockCharge > 0.01f) {
                val stroke = (4f + unlockCharge * 10f) * density
                drawRect(color = accent.copy(alpha = 0.25f + 0.65f * unlockCharge), style = Stroke(width = stroke))
            }
            if (armedFlash > 0.01f && armedFlash < 0.99f) {
                val alpha = (1f - armedFlash).coerceIn(0f, 1f)
                val doubleBlink = if (((armedFlash * 5f).toInt() % 2) == 0) 1f else 0.35f
                drawRect(color = accent.copy(alpha = alpha * doubleBlink * 0.9f), style = Stroke(width = 6f * density))
                if (!fxLite) {
                    val scanH = 110f * density
                    val scanTop = (size.height + scanH) * armedFlash - scanH
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.55f to accent.copy(alpha = 0.35f * alpha),
                            0.95f to accent.copy(alpha = 0.95f * alpha),
                            1.0f to Color.Transparent,
                            startY = scanTop,
                            endY = scanTop + scanH,
                        ),
                        topLeft = Offset(0f, scanTop),
                        size = Size(size.width, scanH),
                    )
                }
            }
            if (estopFlash > 0.01f) {
                val blink = if (((estopFlash * 4f).toInt() % 2) == 0) 1f else 0.35f
                drawRect(color = MechaSafetyColors.Danger.copy(alpha = estopFlash * blink), style = Stroke(width = 8f * density))
            }
        }
        AnimatedVisibility(
            visible = showArmedStamp,
            enter = fadeIn(tween(140)) + scaleIn(initialScale = 0.88f),
            exit = fadeOut(tween(220)) + scaleOut(targetScale = 1.05f),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Column(
                modifier = Modifier
                    .clip(MechaChamferShape(10.dp))
                    .background(Color(0xE0060709))
                    .border(2.dp, accent, MechaChamferShape(10.dp))
                    .padding(horizontal = 26.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "SYSTEM ARMED // Q1 ONLINE",
                    color = accent,
                    fontSize = 18.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 2.sp,
                )
                Text(
                    text = "50Hz UDP LEASE LOCKED · MOTOR POWER READY",
                    color = MechaSurfaces.TextSub,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun MechaConnectionAuthModal(
    palette: CockpitPalette,
    telemetry: TelemetryState,
    sessionBusy: Boolean,
    onOpenNetworkSettings: () -> Unit,
    onReconnect: () -> Unit,
    onForceTakeover: () -> Unit,
    onDismiss: () -> Unit,
) {
    val canTakeover = telemetry.safetyState == SafetyState.LOCKED || telemetry.safetyState == SafetyState.FAULT_LATCHED
    val shape = MechaChamferShape(10.dp)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xC804060A))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 340.dp, max = 440.dp)
                .clip(shape)
                .background(Brush.verticalGradient(listOf(Color(0xFA10151E), Color(0xFC080B10))))
                .border(1.5.dp, palette.accent, shape)
                .clickable(enabled = false) {},
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().background(palette.accent).padding(horizontal = 14.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = when {
                        sessionBusy -> "SESSION_BUSY // 控制权占用"
                        telemetry.authLockSec > 0 -> "LOCKED_OUT // PIN 冷却"
                        else -> "LINK & AUTH // ESP32-S3 SOFT-AP"
                    },
                    color = palette.onAccent,
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Black,
                )
                Text("✕ 关闭", color = palette.onAccent, fontSize = 11.sp, fontWeight = FontWeight.Black, modifier = Modifier.clickable(onClick = onDismiss))
            }
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = when {
                        telemetry.authLockSec > 0 -> "PIN 连错触发防爆破冷却，剩余 ${telemetry.authLockSec} 秒。"
                        sessionBusy -> "另一设备正在持有控制权。协议规定仅在 LOCKED 或 FAULT_LATCHED 态允许 force:true 强制接管。"
                        !telemetry.connected -> "请连接车端 WiFi SoftAP (192.168.4.1/24)，仅支持 WiFi AP 直连（无蓝牙 / 无 STA）。"
                        else -> "已连车端 AP · 固件 ${telemetry.fw} (code ${telemetry.fwCode}) · 延迟 ${telemetry.latUs / 1000}ms"
                    },
                    color = MechaSurfaces.TextSub,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
                telemetry.lastAuthError?.takeIf { it.isNotBlank() }?.let { err ->
                    Text("鉴权状态：$err", color = MechaSafetyColors.Warn, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModalActionBtn("系统 WiFi", MechaSurfaces.Elevated, palette.textPrimary, Modifier.weight(1f), onOpenNetworkSettings)
                    ModalActionBtn("立即重连", palette.accent, palette.onAccent, Modifier.weight(1f), onReconnect)
                    if (sessionBusy) {
                        ModalActionBtn(
                            label = if (canTakeover) "强制接管" else "行驶中禁抢",
                            bg = if (canTakeover) palette.accent2 else MechaSurfaces.Well,
                            fg = if (canTakeover) Color(0xFF060709) else MechaSurfaces.TextMuted,
                            modifier = Modifier.weight(1f),
                            onClick = { if (canTakeover) onForceTakeover() },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModalActionBtn(label: String, bg: Color, fg: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = MechaChamferShape(6.dp)
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, MechaSurfaces.BorderMid, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = fg, fontSize = 11.5.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun MiniEnergyBar(label: String, fraction: Float, color: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, color = MechaSurfaces.TextSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, maxLines = 1)
        Box(modifier = Modifier.fillMaxWidth().height(8.dp).background(MechaSurfaces.Well).border(1.dp, MechaSurfaces.BorderMid)) {
            Box(modifier = Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(color))
        }
    }
}

private fun DrawScope.drawOscTrace(samples: List<Float>, color: Color) {
    if (samples.size < 2) return
    val path = Path()
    val stepX = size.width / (samples.size - 1).coerceAtLeast(1)
    val midY = size.height * 0.5f
    samples.forEachIndexed { idx, v ->
        val x = idx * stepX
        val y = midY - v * (size.height * 0.42f)
        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, color = color, style = Stroke(width = 1.8f))
}

private fun resolvePersistentBanner(
    telemetry: TelemetryState,
    hasControlLease: Boolean,
    leasePauseWarning: Boolean,
    inputsCentered: Boolean,
    unlockFeedback: String?,
    unlockChargingActive: Boolean,
): MechaToastBanner? = when {
    unlockChargingActive ->
        MechaToastBanner(1L, "IGNITION // CHARGING", "长按蓄能解锁中 · Q1 供电总线自检 · 保持按住 1.5s", "HOLD 1.5s", MechaSafetyColors.Ok)
    !telemetry.connected ->
        MechaToastBanner(2L, "LINK LOST // OFFLINE", "未连接车端 WiFi AP (192.168.4.1) · 点击顶栏 AP 胶囊引导重连", "NO LEASE", MechaSafetyColors.Danger)
    telemetry.faultMask != 0 || telemetry.safetyState == SafetyState.FAULT_LATCHED ->
        MechaToastBanner(3L, "EMERGENCY // FAULT", "存在 ${Integer.bitCount(telemetry.faultMask)} 项车端故障 · 动力受限或已锁存", "FAULT LATCHED", MechaSafetyColors.Danger)
    !hasControlLease || leasePauseWarning ->
        MechaToastBanner(4L, "CAUTION // LEASE", "控制租约告警 · 请确认前台连接或手柄在线", "UDP JITTER", MechaSafetyColors.Warn)
    !unlockFeedback.isNullOrBlank() ->
        MechaToastBanner(5L, "UNLOCK GATE", unlockFeedback, "HOLD 1.5s", MechaSafetyColors.Warn)
    !inputsCentered && telemetry.safetyState != SafetyState.ARMED ->
        MechaToastBanner(6L, "CENTERING", "请将油门/转向摇杆回中后再解锁", "CHECK STICK", MechaSafetyColors.Warn)
    else -> null
}
