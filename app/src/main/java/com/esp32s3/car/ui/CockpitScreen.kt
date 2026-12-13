package com.esp32s3.car.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.esp32s3.car.audio.BuzzerNote
import com.esp32s3.car.protocol.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 虚拟摇杆的几何常量（单位：摇杆外框直径 D）。
 * 行程 0.32D + 旋钮半径 0.18D = 0.50D = 外框半径，恰好贴到内沿，不会越界。
 * 原来的 0.34D 行程 + 0.36D 直径旋钮 = 0.52D > 0.50D，几何上必然溢出被裁。
 */
private const val StickTravelRatio = 0.32f
private const val KnobDiameterRatio = 0.36f


/** 顶栏（HudPill/MinCriticalTouchTarget + 8dp 内外距）保留高度：遮罩与抽屉都从这条线往下开始 */
// [评审B] 这里原来有一个零引用的 `TopHudReservedHeight = 72.dp` 副本，已删除：
// 顶栏让位高度的单一来源是 CockpitTheme.kt 的 TopHudBarReserve。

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
    /** v2.3.2-rc7：每灯效三色（mode -> [bg, primary, secondary]） */
    modePalettes: Map<Int, List<String>> = emptyMap(),
    onModePalette: (
        mode: Int?,
        bg: String?,
        primary: String?,
        secondary: String?,
        reset: Boolean,
        persist: Boolean
    ) -> Unit = { _, _, _, _, _, _ -> },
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

    // [P0-6] 返回键：原来完全没有拦截。抽屉打开时按返回会直接退出 Activity
    // （onStop → 撤销控制租约），用户会以为"点一下就掉线了"。
    // 现在按优先级逐层收：先关动作预设浮层，再关抽屉，都没有才放行给系统。
    BackHandler(enabled = drawerOpen || macroOpen) {
        if (macroOpen) {
            onMacroOpenChange(false)
        } else {
            clearLocalTouch()
            pushTouch()
            drawerOpen = false
        }
    }

    // [B-016] 屏幕级解锁进度（0..1）：由顶部按钮的长按计时回传，画在屏幕左右两边
    var screenUnlockPct by remember { mutableFloatStateOf(0f) }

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
        // [T-008] 形态判定带迟滞：宽高比贴着 1.35 / 1.75 抖动时不再在两种形态间闪跳。
        var lastForm by remember { mutableStateOf(classifyFormFactor(maxWidth.value, maxHeight.value)) }
        val form = classifyFormFactorStable(maxWidth.value, maxHeight.value, lastForm)
        if (form != lastForm) lastForm = form
        // [D5 评审] 短标签按可用宽度而非形态判定：1.35–1.44 的窄 WIDE_TABLET 也受益。
        // 注意必须在 BoxWithConstraints 直接作用域里算好，底栏调用点在更深一层 lambda，
        // 那里 maxWidth 不在作用域（rc29 首版直接内联写导致编译失败）。
        // [D5 短标签] 判定随字号系数放大：决定长标签会不会被截的是「它实际占多宽」，不是物理宽。
        // 另加 ±16dp 回落带，避免分屏拖动时在阈值上反复切换标签集合。
        val hudFontScale = minOf(LocalDensity.current.fontScale * fontScaleFor(form), 1.6f)
        val compactLimit = 820.dp * hudFontScale
        var lastCompact by remember { mutableStateOf(maxWidth < compactLimit) }
        val compactLabels = if (lastCompact) maxWidth < compactLimit + 16.dp else maxWidth < compactLimit - 16.dp
        if (compactLabels != lastCompact) lastCompact = compactLabels
        val stickSize = when (form) {
            // [B-007] 横屏手机中区净高约 163dp：摇杆 136 + 间距 4 + 标签 16 = 156，
            // 再叠加底栏外边距就把「左右打方向」裁掉一半。收到 122 留出标签行。
            CockpitFormFactor.ULTRA_WIDE_PHONE -> 122.dp
            CockpitFormFactor.WIDE_TABLET -> 154.dp
            CockpitFormFactor.SQUARE_FOLDABLE -> 142.dp
        }
        // [P1-1] 全站字号原本是绝对 sp，平板上与手机一样小。这里按形态抬高 fontScale，
        // 一次性放大整棵树（各处 sp 字面量不动），并用 minOf 与系统字号封顶，避免撑破布局。
        val baseDensity = LocalDensity.current
        val scaledDensity = Density(
            density = baseDensity.density,
            fontScale = minOf(baseDensity.fontScale * fontScaleFor(form), 1.6f)
        )
        // 抽屉宽度：平板给更宽，避免 fontScale 抬高后三颗 tab chip 换行
        val drawerWidth = when (form) {
            CockpitFormFactor.WIDE_TABLET -> 384.dp
            CockpitFormFactor.SQUARE_FOLDABLE -> 356.dp
            CockpitFormFactor.ULTRA_WIDE_PHONE -> 336.dp
        }

        CompositionLocalProvider(LocalDensity provides scaledDensity) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                // 抽屉打开时主页整列退出语义树：遮罩只挡触摸，TalkBack 仍会读到被遮住的摇杆/档位。
                .semantics { if (drawerOpen) invisibleToUser() },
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
                onEstop = onEstop,
                drawerOpen = drawerOpen,
                onLocalUnlockProgress = { screenUnlockPct = it }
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
                        TouchControlStick(
                            stickSize,
                            palette,
                            if (activeMode.isMecanum) "左右平移" else "左右打方向",
                            if (activeMode.isMecanum) "左摇杆：控制左右平移" else "左摇杆：控制车轮左右打方向",
                                enabled = !gamepadConnected
                        ) { x, _ ->
                            if (activeMode.isMecanum) {
                                touchStrafe = (x * 1000).toInt()
                            } else {
                                touchSteer = (-x * 1000).toInt()
                            }
                            pushTouch()
                        }
                        if (!activeMode.isMecanum) {
                            HandbrakeHoldButton(palette = palette, active = touchHandbrake, enabled = !gamepadConnected) { pressed ->
                                touchHandbrake = pressed
                                pushTouch()
                            }
                        }
                        TouchControlStick(
                            stickSize,
                            palette,
                            when {
                                activeMode.isMecanum -> "油门/原地转向"
                                activeMode == DriveModePreset.DRIFT_AVCS -> "油门/刹车（AVCS）"
                                else -> "油门/倒车"
                            },
                            "右摇杆：控制油门、刹车与倒车",
                                enabled = !gamepadConnected
                        ) { x, y ->
                            if (activeMode.isMecanum) {
                                touchThrottle = (y * 1000).toInt()
                                touchSteer = (-x * 1000).toInt()
                            } else if (activeMode == DriveModePreset.DRIFT_AVCS && y < 0f) {
                                touchThrottle = 0
                                touchBrake = (-y * 1000).toInt()
                            } else {
                                touchThrottle = (y * 1000).toInt()
                                touchBrake = 0
                            }
                            pushTouch()
                        }
                }
            } else {
                Row(
                    // [B-008] 右列贴屏缘太紧，两侧各留 8dp，摇杆与「按住手刹」不再顶到边
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                        TouchControlStick(
                            stickSize,
                            palette,
                            if (activeMode.isMecanum) "左右平移" else "左右打方向",
                            if (activeMode.isMecanum) "左摇杆：控制左右平移" else "左摇杆：控制车轮左右打方向",
                                enabled = !gamepadConnected
                        ) { x, _ ->
                            if (activeMode.isMecanum) {
                                touchStrafe = (x * 1000).toInt()
                            } else {
                                touchSteer = (-x * 1000).toInt()
                            }
                            pushTouch()
                        }
                    Car3DViewport(
                        // [D5 评审] 视口原来只有 weight，矮屏下会被压到 0 且无守卫；
                        // 加最小高度保证车模始终可见（超出时宁可轻微溢出）。
                        modifier = Modifier.weight(1f).fillMaxHeight().requiredHeightIn(min = 140.dp),
                        palette = palette,
                        telemetry = telemetry,
                        activeMode = activeMode,
                        gear = gear
                    )
                    // [T-008] 平板宽屏余量改成右栏遥测，避免车模两侧空出 300dp
                    if (form == CockpitFormFactor.WIDE_TABLET) {
                        TabletTelemetryRail(
                            modifier = Modifier.width(208.dp),
                            palette = palette,
                            telemetry = telemetry,
                            activeMode = activeMode,
                            gear = gear
                        )
                    }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (!activeMode.isMecanum) {
                                HandbrakeHoldButton(palette = palette, active = touchHandbrake, enabled = !gamepadConnected) { pressed ->
                                    touchHandbrake = pressed
                                    pushTouch()
                                }
                            }
                            TouchControlStick(
                                stickSize,
                                palette,
                                when {
                                    activeMode.isMecanum -> "油门/原地转向"
                                    activeMode == DriveModePreset.DRIFT_AVCS -> "油门/刹车（AVCS）"
                                    else -> "油门/倒车"
                                },
                                "右摇杆：控制油门、刹车与倒车",
                                enabled = !gamepadConnected
                            ) { x, y ->
                                if (activeMode.isMecanum) {
                                    touchThrottle = (y * 1000).toInt()
                                    touchSteer = (-x * 1000).toInt()
                                } else if (activeMode == DriveModePreset.DRIFT_AVCS && y < 0f) {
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

            // 3. 手柄接入态紧凑按键提示条
            if (gamepadConnected) {
                GamepadHintStrip(palette = palette, mode = activeMode)
            }

            // 4. 底部高频快捷条（普通/漂移正常/AVCS 锁角 + 1-4挡 + 转向/双闪 + 喇叭 + 动作预设）
            BottomQuickBar(
                palette = palette,
                // [D5] 方形内屏底栏最窄，三组标签要换短版（见 BottomQuickBar 注释）
                // [D5 评审] 原来按形态判，1.35–1.44 的窄 WIDE_TABLET 仍会截断；
                // 改成按可用宽度：820dp 以下一律换短标签（与形态无关）。
                compact = compactLabels,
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
            // 抽屉打开时铺一层可点击遮罩：挡住主页摇杆/模式键/顶栏误触。
            // 2026-12-12 用户要求抽屉盖住顶栏后，遮罩的 124dp 让位已无意义（会让故障横幅上的
            // 「故障明细 / 重连 / 强制接管」仍可点），改为整屏覆盖。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // [D0-1] 遮罩不再盖住顶栏：ESTOP 必须在抽屉打开时也能按到。
                    // 2026-12-12 曾按用户要求整屏覆盖，2026-12-13 用户实测反馈「抽屉盖住
                    // 遥测/等遥测/ESTOP」，恢复为顶栏以下才拦截。
                    .padding(top = TopHudBarReserve)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { drawerOpen = false }
                    .semantics { contentDescription = "关闭外设抽屉" }
            )
            RightControlDrawer(
                // [P0-1] 原来用 CenterEnd + fillMaxHeight，抽屉整列覆盖到屏幕最上方，
                // 把顶栏右段的「外设抽屉 / 锁车解锁 / ESTOP」整块压住——抽屉开着就按不到急停。
                // 现在改为 BottomEnd + 顶部让出 TopHudBar 的高度，保证急停始终可见可点。
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    // 先让位再 fillMaxHeight：反过来写会按「满屏高 + 72dp 内距」测量，
                    // 结果超出父约束、底部被裁，看起来像没占满整列。
                    .fillMaxHeight()
                    .shadow(24.dp, RoundedCornerShape(8.dp))
                    // [C1] 原来用 0.88f 按屏幕高比例让位，小屏/分屏（heightDp < 600）时
                    // 让出的 12% 不足 TopHudBar 高度，抽屉仍会压住 ESTOP。改成固定顶部内距，
                    // 与屏幕高度无关。TopHudBar 内最高子项是 56dp 的 ESTOP，加外层 8dp
                    // 纵向内距约 64dp，这里给 72dp 保留余量。
                    // [D0-1] 抽屉从顶栏下沿开始：2026-12-12 曾按「调试时不需要急停」的要求
                    // 让右侧竖列从顶到底占满，2026-12-13 用户实测否决——抽屉压住遥测/等遥测/ESTOP，
                    // 锁车态下等于断了唯一急停入口。改为固定让出 TopHudBar 高度。
                    .padding(top = TopHudBarReserve, end = 6.dp, bottom = 6.dp)
                    .width(drawerWidth),
                palette = palette,
                telemetry = telemetry,
                // D3.3 11 状态预览：根屏真实本机状态（touchBrake 是 0..1000 触控轴，>0 视为踩下）
                turnMode = turnMode,
                // 与固件 lighting_engine.cpp 的 realBrake 门槛一致（brakeRaw > 50），
                // 否则 5% 行程内 App 显示刹车而实车不亮。
                touchBrake = touchBrake > 50,
                touchHandbrake = touchHandbrake,
                estopActive = estopActive,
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
                modePalettes = modePalettes,
                onModePalette = onModePalette,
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
                // 与返回键分支一致：关抽屉时把本机触控轴清零并推一次，
                // 否则摇杆残值会带着车继续走。
                onClose = {
                    clearLocalTouch()
                    pushTouch()
                    drawerOpen = false
                }
            )
        }
        }

        // [B-016] 屏幕级解锁进度：左右两侧各 5dp 竖条从底边往上长。
        // 画在根布局里而不是按钮里——按钮变形会推开「外设抽屉 / 等遥测」，这里不参与排版。
        if (screenUnlockPct > 0.001f) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .width(5.dp)
                    .fillMaxHeight(screenUnlockPct)
                    .background(palette.warn)
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .width(5.dp)
                    .fillMaxHeight(screenUnlockPct)
                    .background(palette.warn)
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
    onEstop: () -> Unit,
    drawerOpen: Boolean = false,
    // [B-016] 把本地长按进度回传给屏幕根布局：解锁动画画在屏幕左右两边，而不是按钮自己变形
    onLocalUnlockProgress: (Float) -> Unit = {}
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
        // T-003：锁车态用钢蓝 #6E8BA8（面板上对比度 4.7:1，冷色，不与故障红/警告琥珀混淆），
        // 不再借用 accent —— 旧版这里解析成亮黄，看起来像「警告」而不是「已上锁」。
        else -> palette.lockedState
    }
    val safetyBg = when {
        !telFresh -> palette.warn.copy(alpha = 0.16f)
        estopActive || telemetry.safetyState == SafetyState.FAULT_LATCHED -> palette.danger.copy(alpha = 0.22f)
        telemetry.safetyState == SafetyState.ARMED -> palette.ok.copy(alpha = 0.16f)
        telemetry.safetyState == SafetyState.SOFT_BRAKE -> palette.warn.copy(alpha = 0.18f)
        else -> palette.lockedState.copy(alpha = 0.16f)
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
    val latestOnLocalProgress by rememberUpdatedState(onLocalUnlockProgress)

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
                // [C1] 与另外两个胶囊同一 48dp 基线，行内不再参差
                .heightIn(min = MinTouchTarget)
                .clip(RoundedCornerShape(palette.cornerRadius))
                .background(safetyBg)
                .border(CockpitTokens.strokeEmphasis, safetyColor, RoundedCornerShape(palette.cornerRadius))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = safetyText,
                color = safetyColor,
                fontSize = CockpitTokens.typeHud,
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
        // [P0-2] 这三个控件原来只有约 26–28dp 高、彼此仅隔 6dp，解锁定/ESTOP 连在一起：
        // 「长按解锁」滑偏 6dp 就会摸到 ESTOP，反过来急停时也可能扫到解锁块。
        // 现在统一抬到 MinCriticalTouchTarget(56dp)、间距分两档（普通 10dp、ESTOP 前 16dp），
        // 并把 ESTOP 单独加宽到 96dp 下限，让它在余光里就是一个明显更宽的红色块。
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            HudPill(
                text = "外设抽屉",
                // [B-013][C3] 抽屉开着时按钮自己也要亮：底、描边、字色三层同时抬，
                // 否则在整屏金色元素里看不出「当前正处于抽屉页」
                borderColor = if (drawerOpen) palette.panelBorderStrong else palette.panelBorder,
                textColor = if (drawerOpen) palette.accent else palette.textPrimary,
                bgColor = if (drawerOpen) palette.accentSoft else palette.panelBg,
                palette = palette,
                onClick = onToggleDrawer
            )
            Box(
                modifier = Modifier
                    // [B-016] 固定宽度：文案在「长按解锁 / 长按 45% / 锁车 / 等遥测」之间切换时，
                    // 按钮宽度一变就在 Row 里往左挤，把「外设抽屉」推走。锁定 112dp 后不再重排。
                    .width(112.dp)
                    .height(MinCriticalTouchTarget)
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
                                        // v2.3.2：达成之后不能停发——固件对「满格」只留 800ms 超时，
                                        // 若按住不放却不再续值，白灯会在 0.8s 后自己灭掉。
                                        // 所以达成后继续每 200ms 续一次 100，直到松手（松手发 -1）。
                                        while (isActive) {
                                            if (elapsed < totalMs) {
                                                holdingUnlockProgress =
                                                    (elapsed.toFloat() / totalMs)
                                                        .coerceIn(0.02f, 1f)
                                                latestOnLocalProgress(holdingUnlockProgress)
                                                latestOnUnlockProgress(
                                                    (holdingUnlockProgress * 100).toInt()
                                                        .coerceIn(1, 99)
                                                )
                                                delay(stepMs)
                                                elapsed += stepMs
                                            } else if (!completed) {
                                                holdingUnlockProgress = 1f
                                                latestOnLocalProgress(1f)
                                                latestOnUnlockProgress(100)
                                                completed = true
                                                unlockedHoldingPct = 0f
                                                latestOnUnlock()
                                                delay(200)
                                            } else {
                                                latestOnUnlockProgress(100)
                                                delay(200)
                                            }
                                        }
                                    }
                                    waitForUpOrCancellation()
                                    holdJob.cancel()
                                    // 未完成则保留进度供下次续接（已完成就清零）
                                    if (!completed) unlockedHoldingPct = holdingUnlockProgress
                                    holdingUnlockProgress = 0f
                                    latestOnLocalProgress(0f)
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
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(toggleLabel, color = toggleColor, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
            }
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .heightIn(min = MinCriticalTouchTarget)
                    .widthIn(min = 96.dp)
                    .clip(RoundedCornerShape(palette.cornerRadius))
                    .background(palette.dangerSolid)
                    .clickable(onClick = onEstop)
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("ESTOP", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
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

    // 2) 次要信息（电流/功率/延迟、输入态）：只有用户点顶栏「▾」展开时才出现，默认不占版面
    if (bannerText == null && !statusDetailsExpanded) return

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (statusDetailsExpanded) {
            val metrics = if (telFresh) {
                "${String.format(Locale.US, "%.1f", telemetry.curr)}A · ${String.format(Locale.US, "%.1f", telemetry.pwr)}W · ${telemetry.latUs}µs"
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
        if (bannerText != null && bannerColor != null) {
            val shape = RoundedCornerShape(palette.cornerRadius)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(palette.panelBgElevated)
                    // [C6] 抬升底之上再叠一层淡色：整条仍是「有色」的，
                    // 余光里一眼能认出是告警，而不是一块普通面板。
                    .background(bannerColor.copy(alpha = 0.12f))
                    .border(CockpitTokens.hairline, bannerColor.copy(alpha = 0.55f), shape)
                    // [C6] 左侧 3dp 竖色条用 drawBehind 画，不再依赖 IntrinsicSize：
                    // IntrinsicSize 下的是精确高度，Row 估少一行就会把多行文案直接裁掉（没有省略号）。
                    .drawBehind {
                        drawRoundRect(
                            color = bannerColor,
                            topLeft = Offset.Zero,
                            size = Size(3.dp.toPx(), size.height),
                            cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx())
                        )
                    }
                    .padding(start = 13.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                // 10dp：两个相邻的 48dp 药丸之间留出可辨识的间隙（原来 8dp，配合 25dp 高度极易误触）
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = bannerText,
                    // [C6] 正文不再用告警色：danger #FF2A4B 在抬升底上只有 4.31:1，
                    // 颜色语义交给 3dp 色条 + 描边 + 淡底，正文用主文字色保证可读。
                    color = palette.textPrimary,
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
                    // [P1-4] "强制接管"是危险动作（抢别人的控制权），原来和"立即重连"一样只是 warn 黄，
                    // 且在 8dp 间距下两个 25dp 药丸容易误触。现在改 danger 红 + 加宽间距（见下方 Row 间距）。
                    HudPill(
                        text = "强制接管",
                        borderColor = palette.danger,
                        textColor = palette.danger,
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
            .heightIn(min = MinTouchTarget)
            .clip(shape)
            .background(palette.panelBg)
            .border(CockpitTokens.strokeEmphasis, color, shape)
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
                            .background(if (i <= bars) color else palette.disabled)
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
            text = if (!inaOk) "--% · INA离线" else "$percent% · ${String.format(Locale.US, "%.1f", vbat)}V",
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
    enabled: Boolean = true,
    onHoldChange: (Boolean) -> Unit
) {
    val shape = RoundedCornerShape(palette.cornerRadius)
    Box(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.42f)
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
    // [C2] 底色可注入：默认面板底，抽屉打开态传 accentSoft
    bgColor: Color = palette.panelBg,
    onClick: (() -> Unit)? = null
) {
    val shape = RoundedCornerShape(palette.cornerRadius)
    // [P1-2] 原来 vertical padding 6dp + 11sp ≈ 25dp 高，远低于 48dp 触摸基线。
    // 这里只兜底最小高度并用 contentAlignment 居中，视觉密度基本不变。
    Box(
        modifier = Modifier
            .heightIn(min = MinTouchTarget)
            .clip(shape)
            .background(bgColor)
            .border(CockpitTokens.strokeEmphasis, borderColor, shape)
            .let { if (onClick != null) it.clickable(role = Role.Button, onClick = onClick) else it }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = textColor, fontSize = CockpitTokens.typeBody, fontWeight = FontWeight.Bold)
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
    val drivingNow = telemetry.connected && telemetry.safetyState == SafetyState.ARMED
    Box(
        modifier = modifier
            .clip(shape)
            .background(palette.panelBg)
            // [C9] 非告警态用 panelBorderStrong：行驶 0.7 / 静止 0.4，
            // 余光里也能看出「车在动」，又不抢车模主体。
            .border(
                CockpitTokens.strokeEmphasis,
                if (tiltWarn) palette.danger
                else palette.panelBorderStrong.copy(alpha = if (drivingNow) 0.7f else 0.4f),
                shape
            )
            .padding(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                // [C9] 标签不再直接浮在车模上，加一层半透明面板底衬
                .clip(RoundedCornerShape(palette.cornerRadius))
                .background(palette.panelBgElevated.copy(alpha = 0.55f))
                .padding(horizontal = 6.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "${activeMode.displayName} · G$gear · FAN ${telemetry.fanDutyPct}%",
                color = palette.textPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                "YAW ${String.format(Locale.US, "%.1f", telemetry.yawRateDps)}°/s · 偏航误差 ${String.format(Locale.US, "%.1f", telemetry.slipEstDeg)}° · TILT ${String.format(Locale.US, "%.1f", telemetry.tiltDeg)}°",
                color = if (tiltWarn) palette.danger else palette.textMuted,
                fontSize = 10.sp,
                // [C9] 限一行 + 省略：底衬是 fillMaxWidth，标签一旦换行会把底衬撑高、
                // 直接压住下面的车模画布（Canvas 只让出 18dp）。
                modifier = Modifier.weight(1f, fill = false),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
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

            // [D-007] 固件已在采样处统一翻转 Z 轴（IMU_GZ_SIGN=-1），
            // yawEstDeg 现在是「逆时针为正」，而 Compose rotate 顺时针为正，
            // 所以恢复取负；[B-026] 的符号问题由这次固件翻转一并解决。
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

        // [P2-9] 原来直接下标取 wheelRpm[0..3]：当 telemetry 是首次默认构造或异常帧
        // （数组未填充/长度不足）时会 IndexOutOfBounds 崩在绘制里。同文件 :1109 已用 getOrElse，
        // 这四处漏了，统一兜住。
        Text("FL ${telemetry.wheelRpm.getOrElse(0) { 0 }}", color = palette.accent, fontSize = 13.sp, modifier = Modifier.align(Alignment.TopStart).padding(top = 24.dp))
        Text("FR ${telemetry.wheelRpm.getOrElse(1) { 0 }}", color = palette.accent, fontSize = 13.sp, modifier = Modifier.align(Alignment.TopEnd).padding(top = 24.dp))
        Text("RL ${telemetry.wheelRpm.getOrElse(2) { 0 }}", color = palette.accent, fontSize = 13.sp, modifier = Modifier.align(Alignment.BottomStart))
        Text("RR ${telemetry.wheelRpm.getOrElse(3) { 0 }}", color = palette.accent, fontSize = 13.sp, modifier = Modifier.align(Alignment.BottomEnd))
    }
}

@Composable
private fun TouchControlStick(
    size: Dp,
    palette: CockpitPalette,
    label: String,
    contentDesc: String,
    enabled: Boolean = true,
    onMove: (Float, Float) -> Unit
) {
    var knob by remember { mutableStateOf(Offset.Zero) }
    val shape = if (palette.isArcade) RoundedCornerShape(10.dp) else CircleShape
    // [P0-3] pointerInput(Unit) 会把创建时的 onMove lambda 永久捕获，切驾驶模式后
    // （MECANUM 的横移轴 vs DRIFT 的转向轴语义不同）这里仍在调旧回调。
    // rememberUpdatedState 让 pointerInput 内部永远读最新值，key 也不需要再挂 Unit。
    val latestOnMove by rememberUpdatedState(onMove)
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .size(size)
                // 手柄在线时触控摇杆不参与控制（MainActivity 优先取手柄轴），视觉上压暗，
                // 避免「看得见、推得动、车不动」的误导。
                .alpha(if (enabled) 1f else 0.42f)
                .clip(shape)
                .background(palette.panelBg)
                .border(2.dp, palette.panelBorderStrong, shape)
                .semantics {
                    // Role 枚举里没有 Adjustable（只有 Button/Checkbox/Switch/...），
                    // 摇杆用 Button 语义 + 描述即可，避免编译期 Unresolved reference。
                    role = Role.Button
                    contentDescription = contentDesc
                }
                .pointerInput(size) {
                    // [P1-6] 原来 maxR 是 px、旋钮 offset 却把 px 当 dp 用（/2.5f 后再 .dp），
                    // density=3.0 的平板上旋钮早就越界贴边，density=1.0 上几乎推不动。
                    // 且 0.34 行程 + 0.18 半径 = 0.52 > 0.5，几何上必然溢出。
                    // 现在统一在 px 空间算：行程 0.32R、旋钮半径 0.18R，最大外沿恰好 0.50R。
                    val maxR = size.toPx() * StickTravelRatio
                    detectDragGestures(
                        // [P1-7] 原来只累加 dragAmount、初值恒为 Offset.Zero，且首帧要吃掉
                        // touch slop —— 按在摇杆边缘 70% 处推，车却要等手指移动一段才开始动。
                        // onDragStart 用按下点直接锚定旋钮，松手位置即输出量，符合实体摇杆手感。
                        onDragStart = { start ->
                            val cx = size.toPx() / 2f
                            val raw = Offset(start.x - cx, start.y - cx)
                            val d = hypot(raw.x, raw.y)
                            knob = if (d > maxR && d > 0f) Offset(raw.x / d * maxR, raw.y / d * maxR) else raw
                            latestOnMove(
                                (knob.x / maxR).coerceIn(-1f, 1f),
                                (-knob.y / maxR).coerceIn(-1f, 1f)
                            )
                        },
                        onDragEnd = { knob = Offset.Zero; latestOnMove(0f, 0f) },
                        onDragCancel = { knob = Offset.Zero; latestOnMove(0f, 0f) }
                    ) { change, dragAmount ->
                        change.consume()
                        val nx = knob.x + dragAmount.x
                        val ny = knob.y + dragAmount.y
                        val dist = hypot(nx, ny)
                        knob = if (dist > maxR) Offset(nx / dist * maxR, ny / dist * maxR) else Offset(nx, ny)
                        latestOnMove(
                            (knob.x / maxR).coerceIn(-1f, 1f),
                            (-knob.y / maxR).coerceIn(-1f, 1f)
                        )
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    // px 直接用 IntOffset，不再经 dp 中转（原写法把 px 当 dp，density≠2.5 时比例失真）
                    .offset { IntOffset(knob.x.roundToInt(), knob.y.roundToInt()) }
                    .size(size * KnobDiameterRatio)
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
        DriveModePreset.DRIFT_AVCS ->
            "[AVCS 锁角]  [LS←→ 转向]  [RT 油门 / LT 刹车]  [A 按住手刹]  [LB/RB 挡位]  [B 锁车/解锁]  [Y 解锁]  (故障/ESTOP后长按1.5s)"
        DriveModePreset.DRIFT_STREET, DriveModePreset.DRIFT_NORMAL ->
            "[LS←→ 转向]  [LT/RT 倒车/前进]  [A 按住手刹]  [LB/RB 挡位]  [B 锁车/解锁]  [Y 解锁]  (故障/ESTOP后长按1.5s)"
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(palette.cornerRadius))
            .background(palette.panelBgElevated)
            // [C10] 原来是整圈强调色描边，在满屏金色里太抢；降成常规面板描边
            .border(CockpitTokens.hairline, palette.panelBorder, RoundedCornerShape(palette.cornerRadius))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(hintText, color = palette.textPrimary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun BottomQuickBar(
    palette: CockpitPalette,
    // [D5] 方形内屏（762dp 宽）：三组并排只剩 ~760dp，「漂移正常」被挤成两行，
    // compact = true 时模式组与动作预设换短标签，保证每组单行且点击目标不变。
    compact: Boolean,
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
            .background(palette.panelBgElevated)
            .border(CockpitTokens.hairline, palette.panelBorder, RoundedCornerShape(palette.cornerRadius))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        // [P1-8 / P2-15] 原来 SpaceBetween 把三组均匀散布到 1432dp 全宽，
        // 挡位组被推到屏幕正中，手指要走很远才能换挡；fontScale 抬高后第三组还会被裁。
        // 现在按内容量分配权重（模式组更长），并给第三组兜住不被裁。
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DriveModePreset.VISIBLE_MODES.forEach { preset ->
                val label = if (compact) shortModeLabel(preset) else preset.displayName
                QuickChip(label, activeMode == preset, palette, emphasize = true) { onSelectMode(preset) }
            }
        }
        // [B-010] 三组之间加 1dp 竖分隔，demo 里靠这条线把「模式 | 挡位 | 灯光」切开
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(22.dp)
                .background(palette.panelBorder)
        )
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            (1..4).forEach { g -> QuickChip("${g}挡", gear == g, palette) { onSelectGear(g) } }
        }
        // [B-010] 三组之间加 1dp 竖分隔，demo 里靠这条线把「模式 | 挡位 | 灯光」切开
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(22.dp)
                .background(palette.panelBorder)
        )
        Row(
            modifier = Modifier.weight(1.6f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            QuickChip("左转", turnMode == 1, palette) { onSelectTurn(if (turnMode == 1) 0 else 1) }
            QuickChip("右转", turnMode == 2, palette) { onSelectTurn(if (turnMode == 2) 0 else 2) }
            QuickChip("双闪", turnMode == 3, palette) { onSelectTurn(if (turnMode == 3) 0 else 3) }
            QuickChip("喇叭", false, palette, onClick = onHornShort)
            QuickChip(if (compact) "预设" else "动作预设", macroOpen, palette, onClick = onToggleMacro)
        }
    }
}

/** [D5] 方形内屏用的模式短标签：只裁文案，不裁点击目标。 */
private fun shortModeLabel(preset: DriveModePreset): String = when (preset) {
    DriveModePreset.MECANUM_HEADED -> "轴轮设定"
    DriveModePreset.MECANUM_HEADLESS -> "轴轮车身"
    DriveModePreset.DRIFT_NORMAL -> "漂移"
    DriveModePreset.DRIFT_STREET -> "街道"
    DriveModePreset.DRIFT_AVCS -> "锁角"
}

@Composable
private fun QuickChip(
    text: String,
    active: Boolean,
    palette: CockpitPalette,
    // [C11] 只有「模式」组传 solid 样式；挡位/转向/动作预设同时点亮会让底栏变成一排金块
    emphasize: Boolean = false,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(palette.cornerRadius)
    // T-003 第 2 批：与抽屉 DrawerChip 统一为「透底 + 描边 + 强调字」，
    // 不再用实心 accent 底（底部快捷条会退化成一片亮金）。
    // [C11] 选中态：模式组实心强调 + onAccent 深字（一眼可辨当前模式）；
    // 其余组用 accentSoft 底 + accent 字，保留色语义但不吃亮度预算。
    val solid = active && emphasize
    val bg = when {
        solid -> palette.accent
        active -> palette.accentSoft
        else -> palette.chipIdleBg
    }
    val fg = when {
        solid -> palette.onAccent
        active -> palette.accent
        else -> palette.textMuted
    }
    Box(
        modifier = Modifier
            .heightIn(min = MinTouchTarget)
            .clip(shape)
            .background(bg)
            .then(
                if (active && !solid) Modifier.border(CockpitTokens.hairline, palette.accent.copy(alpha = 0.45f), shape)
                else Modifier
            )
            // [C11] 选中态除了颜色再给一条读屏通道
            .semantics { selected = active }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        // [P1-3] 原来只有 heightIn 没有居中，加上最小高度后文字会顶在上边
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            // [D5] 底衬是固定高度胶囊，文字换行会把胶囊撑高、相邻按钮高度不一致，
            // 方形内屏实测「漂移正常」被拆成两行；单行 + 省略兜底。
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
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
            // [C11] 浮层脱离背景：24dp 阴影 + 抬升底色 + 常规面板描边
            .shadow(24.dp, RoundedCornerShape(palette.cornerRadius))
            .clip(RoundedCornerShape(palette.cornerRadius))
            .background(palette.panelBgElevated)
            .border(CockpitTokens.hairline, palette.panelEdgeFloating, RoundedCornerShape(palette.cornerRadius))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (isMecanum) "麦轮动作预设" else "漂移动作预设",
                color = palette.accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
            // [P1-9] 原来是裸露的 14sp "×" 无 padding，实际可点区约 16dp。
            // 现在装进 48dp 的 Box 并居中，视觉仍是小叉，手指有得按。
            Box(
                modifier = Modifier
                    .size(MinTouchTarget)
                    .clip(RoundedCornerShape(palette.cornerRadius))
                    .clickable(role = Role.Button, onClick = onClose)
                    .semantics { contentDescription = "关闭动作预设" },
                contentAlignment = Alignment.Center
            ) {
                Text("×", color = palette.textPrimary, fontSize = 20.sp)
            }
        }
        items.forEach { macro ->
            // [P1-10] 原来直接显示 "macroId=3" 这种内部协议字段，属于调试信息泄漏给用户。
            // 改成用户能理解的动作说明。
            QuickChip(macro.title, false, palette) { onTrigger(macro) }
        }
    }
}

/**
 * [T-008] 平板右栏遥测：宽屏下把车模两侧的空白换成常读数据。
 * 只读展示：四轮 RPM、电池、姿态、风扇与舵机偏置。不引入新协议字段。
 */
@Composable
private fun TabletTelemetryRail(
    modifier: Modifier = Modifier,
    palette: CockpitPalette,
    telemetry: TelemetryState,
    activeMode: DriveModePreset,
    gear: Int
) {
    val fresh = telemetry.connected && !telemetry.telemetryStale
    val rpm = telemetry.wheelRpm
    // [T-008] 基准改成「档位标称转速」而非每帧最大值，避免条长抖动、跨时刻不可比
    val gearRatios = CarProtocolConfig.GEAR_SPEED_RATIOS
    val rpmRef = 407f * gearRatios[(gear - 1).coerceIn(0, gearRatios.size - 1)]
    Column(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(10.dp))
            .background(palette.panelBg)
            .border(1.dp, palette.panelBorder, RoundedCornerShape(10.dp))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("遥测", color = palette.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)

        // 四轮 RPM：条宽按最大值归一，负值（倒车）用 danger 色
        listOf("FL", "FR", "RL", "RR").forEachIndexed { idx, name ->
            val v = rpm.getOrElse(idx) { 0 }
            val frac = kotlin.math.abs(v).toFloat() / rpmRef
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics(mergeDescendants = true) {
                    contentDescription = if (fresh) {
                        "$name 转速 ${kotlin.math.abs(v)}，${if (v < 0) "倒车" else "前进"}"
                    } else {
                        "$name 无遥测"
                    }
                }
            ) {
                Text(name, color = palette.textMuted, fontSize = 10.sp, modifier = Modifier.width(22.dp))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(palette.panelBorder)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(if (fresh) frac.coerceIn(0f, 1f) else 0f)
                            .fillMaxHeight()
                            .background(if (v < 0) palette.danger else palette.accent)
                    )
                }
                Text(
                    if (fresh) "$v" else "--",
                    color = palette.textPrimary,
                    fontSize = 10.sp,
                    modifier = Modifier.width(38.dp).padding(start = 6.dp)
                )
            }
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.panelBorder))

        listOf(
            "电压" to if (fresh) "%.2f V".format(telemetry.vbat) else "--",
            "电流" to if (fresh) "%.2f A".format(telemetry.curr) else "--",
            "功率" to if (fresh) "%.1f W".format(telemetry.pwr) else "--",
            "偏航率" to if (fresh) "%.1f °/s".format(telemetry.yawRateDps) else "--",
            "侧滑" to if (fresh) "%.1f °".format(telemetry.slipEstDeg) else "--",
            "倾角" to if (fresh) "%.1f °".format(telemetry.tiltDeg) else "--",
            "风扇" to "${telemetry.fanDutyPct}%",
            "舵机" to "${telemetry.torqueBias}%",
            "模式" to activeMode.displayName,
            "档位" to "G$gear"
        ).forEach { (k, v) ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(k, color = palette.textMuted, fontSize = 10.sp)
                Text(v, color = palette.textPrimary, fontSize = 10.sp)
            }
        }

        if (!fresh) {
            Text(
                if (telemetry.connected) "遥测过期" else "未连接",
                color = palette.danger, fontSize = 10.sp
            )
        }
    }
}
