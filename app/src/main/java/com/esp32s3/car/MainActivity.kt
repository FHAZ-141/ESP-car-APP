package com.esp32s3.car

import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.lifecycleScope
import com.esp32s3.car.audio.BuzzerNote
import com.esp32s3.car.audio.BuzzerPreview
import com.esp32s3.car.audio.BuzzerTextParser
import com.esp32s3.car.audio.MidiParser
import com.esp32s3.car.input.GamepadController
import com.esp32s3.car.protocol.*
import com.esp32s3.car.ui.CockpitRootScreen
import com.esp32s3.car.ui.CockpitThemes
import com.esp32s3.car.ui.MechaHaptics
import com.esp32s3.car.ui.SafetyEventEntry
import com.esp32s3.car.ui.SafetyEventSeverity
import com.esp32s3.car.ui.UnlockGate
import com.esp32s3.car.ui.UNLOCK_LONG_PRESS_MS
import com.esp32s3.car.ui.computeUnlockGate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    companion object {
        private const val UNLOCK_PULSE_FRAME_COUNT = 5
        private const val UNLOCK_VERIFY_DELAY_MS = 350L
        private const val KEY_MODE_LIGHT_BINDS = "mode_light_binds"
        private val ZERO_AXES = intArrayOf(0, 0, 0, 0)
    }

    private lateinit var network: CarNetworkClient
    private lateinit var gamepad: GamepadController
    private lateinit var appUpdater: AppUpdateManager

    @Volatile private var hasControlLease = true
    @Volatile private var activityStarted = true
    @Volatile private var leaseRevokedByGamepadDisconnect = false
    @Volatile private var prevGamepadConnected = false
    @Volatile private var activeMode = DriveModePreset.DRIFT_STREET
    @Volatile private var gear = 2
    @Volatile private var pivotCenter = 0
    @Volatile private var tsmGain = 45
    @Volatile private var unlockPulseFrames = 0
    @Volatile private var userLockPulseFrames = 0

    /**
     * 本地紧急停止锁存（UI 层）：点一次紧急停止即置位，只有「车端遥测新鲜且回读 ARMED」才清除。
     * 它与发帧抑制 [suppressEstopTx] 分开，避免「为了发解锁上升沿先清锁存」把锁存本身弄丢。
     */
    @Volatile private var estopLatch = false

    /**
     * 发帧抑制：解锁上升沿期间暂停发送 FLAG_ESTOP，让车端能完成 estop → unlock 的切换。
     * 它不是解除锁存——锁存仍由 [estopLatch] 保持；任何未确认成功的路径（失败/超时/中途松手）
     * 都必须把它复位为 false，恢复发 ESTOP。
     */
    @Volatile private var suppressEstopTx = false
    @Volatile private var macroId = 0
    @Volatile private var macroSeq = 0
    @Volatile private var touchAxes = IntArray(4)
    @Volatile private var touchHandbrake = false
    private var udpSeq = 0
    private var unlockCheckJob: Job? = null
    private var gamepadLongPressJob: Job? = null

    // UI reactive states shared between Activity callbacks and Compose
    private val uiModeState = mutableStateOf(DriveModePreset.DRIFT_STREET)
    private val uiGearState = mutableIntStateOf(2)
    private val uiPivotState = mutableIntStateOf(0)
    private val uiTurnState = mutableIntStateOf(0)
    private val uiLightModeState = mutableIntStateOf(0)
    private val uiBrightState = mutableIntStateOf(180)
    private val uiCustomColorState = mutableStateOf("#00D4FF")
    private val uiCustomPatternState = mutableIntStateOf(1)
    private val uiCustomSpeedState = mutableIntStateOf(5)
    private val uiFanState = mutableIntStateOf(0)
    private val uiTorqueState = mutableIntStateOf(50)
    private val uiMatrixRowsState = mutableStateOf(MatrixPresets.EMPTY)
    private val uiMatrixColorState = mutableStateOf("#FFD600")
    private val uiMatrixEnabledState = mutableStateOf(false)
    /** v2.3.1：模式→灯效绑定（下标 = drive mode，-1 = 未绑定），App 本地副本 + 车端 NVS 各一份 */
    private val uiModeLightBindsState = mutableStateOf(List(8) { -1 })
    /** v2.3.2-rc7：每灯效三色（mode -> [bg, primary, secondary]），车端 cfg 回读为准 */
    private val uiModePalettesState = mutableStateOf<Map<Int, List<String>>>(emptyMap())
    private val uiMacroOpenState = mutableStateOf(false)
    private val uiGamepadConnectedState = mutableStateOf(false)
    private val uiHasControlLeaseState = mutableStateOf(true)
    private val uiLeasePauseWarningState = mutableStateOf(false)
    private val uiInputsCenteredState = mutableStateOf(true)
    private val uiEstopLatchState = mutableStateOf(false)
    private val uiUnlockFeedbackState = mutableStateOf<String?>(null)
    // Neo-Tokyo Mecha UI preferences & 10-entry safety blackbox
    private val uiMechaThemeIdState = mutableStateOf("acid")
    private val uiFxLiteState = mutableStateOf(false)
    private val uiSafetyEventsState = mutableStateListOf<SafetyEventEntry>()
    private lateinit var mechaHaptics: MechaHaptics

    // Car Firmware OTA states
    private val otaStatusState = mutableStateOf("待机：锁车后点击按钮选择签名 .bin 固件")
    private val otaProgressState = mutableIntStateOf(0)
    private var pendingFwBytes: ByteArray? = null
    private var pendingFwSha256: String = ""
    private var pendingFwVersionCode: Int = 221
    private var pendingFwMinVersionCode: Int = 161
    private var pendingFwSigHex: String = ""

    // App & Firmware Dual-Source Remote Update states
    private val appUpdateStatusState = mutableStateOf("需离开 SoftAP 连外网后点击「检查更新 (App+固件)」")
    private val appUpdateProgressState = mutableIntStateOf(0)
    private val latestManifestState = mutableStateOf<UpdateManifest?>(null)
    private val cachedFirmwareState = mutableStateOf<CachedFirmwareMeta?>(null)
    private val useUpdateMirrorState = mutableStateOf(true)
    private val manifestUrlState = mutableStateOf(AppUpdateManager.DEFAULT_MANIFEST_URL)

    private val pickFirmwareLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        handleFirmwarePicked(uri)
    }

    private val pickManifestLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        handleOtaMetadataPicked(uri)
    }

    // v2.3.1 歌曲导入（.mid → 曲谱文本 → 流式下发）
    private val uiBuzzerImportState = mutableStateOf(BuzzerImportState())
    private var midiSongCache: MidiParser.Song? = null
    private var buzzerStreamJob: Job? = null
    private var activeBuzzerSid: Long = 0L

    private val pickMidiLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        handleMidiPicked(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestHighRefreshRate120Hz()
        // [P0-4] 座舱是插着充电器常亮使用的遥控面板。原来没有任何常亮声明，
        // 系统按默认 30s 息屏 → 行驶中屏幕黑掉，且息屏期间 onStop 会撤销控制租约。
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveMode()

        network = CarNetworkClient(applicationContext)
        appUpdater = AppUpdateManager(applicationContext)
        mechaHaptics = MechaHaptics(applicationContext)
        val uiPrefs = getSharedPreferences("car_ui_prefs", MODE_PRIVATE)
        uiMechaThemeIdState.value = uiPrefs.getString("mecha_theme_id", "acid") ?: "acid"
        uiFxLiteState.value = uiPrefs.getBoolean("mecha_fx_lite", false)
        recordSafetyEvent("BOOT", "新东京机甲座舱已启动", SafetyEventSeverity.INFO)
        cachedFirmwareState.value = appUpdater.loadCachedFirmware()
        uiModeLightBindsState.value = loadModeLightBinds()
        network.bindSoftApWifi()
        network.connectWebSocket(CarProtocolConfig.DEFAULT_PIN, force = false)

        gamepad = GamepadController(
            onLockToggleKeyDown = { handleGamepadLockToggleDown() },
            onLockToggleKeyUp = { cancelGamepadLongPress(cancelledByRelease = true) },
            onUnlockKeyDown = { handleGamepadUnlockKeyDown() },
            onUnlockKeyUp = { cancelGamepadLongPress(cancelledByRelease = true) },
            onGearDelta = { d ->
                gear = (gear + d).coerceIn(1, 4)
                uiGearState.intValue = gear
            },
            onHorn = { network.sendBuzzer(CarProtocolConfig.HORN_SHORT_FREQ, CarProtocolConfig.HORN_SHORT_MS) },
            onPivotCycle = {
                pivotCenter = (pivotCenter + 1) % 3
                uiPivotState.intValue = pivotCenter
            },
            onModeCycle = {
                // 切模式只切驾驶模式：灯效由车端「模式绑定」决定，App 只管跟随显示（B-003 A）
                val list = DriveModePreset.VISIBLE_MODES
                val idx = list.indexOf(activeMode)
                val next = list[if (idx < 0) 0 else (idx + 1) % list.size]
                activeMode = next
                uiModeState.value = next
                syncLightFromCar()
            },
            onTurnSelect = { t ->
                // 使用当前真实用户亮度与自定义灯效参数，不再写死 180
                val nextTurn = if (uiTurnState.intValue == t) 0 else t
                uiTurnState.intValue = nextTurn
                network.sendLight(
                    null,   // 只切双闪：不动灯效模式（B-003）
                    uiBrightState.intValue,
                    nextTurn,
                    uiCustomColorState.value,
                    uiCustomPatternState.intValue,
                    uiCustomSpeedState.intValue
                )
            },
            onMacroToggle = { uiMacroOpenState.value = !uiMacroOpenState.value }
        )

        // 50Hz UDP 实时控制循环 + 400ms 物理手柄连接保活
        lifecycleScope.launch(Dispatchers.IO) {
            var lastGamepadCheck = 0L
            while (isActive) {
                val now = System.currentTimeMillis()
                if (now - lastGamepadCheck >= CarProtocolConfig.GAMEPAD_KEEPALIVE_MS) {
                    gamepad.isAnyGamepadConnected()
                    lastGamepadCheck = now
                }
                val gpConnected = gamepad.axes.connected
                // P0-4：手柄从已连接变为断开时，立即清零触控轴/手刹并撤销控制租约，避免切回脏触控轴继续开车
                val gpJustDisconnected = prevGamepadConnected && !gpConnected
                if (gpJustDisconnected) {
                    touchAxes = IntArray(4)
                    touchHandbrake = false
                    hasControlLease = false
                    leaseRevokedByGamepadDisconnect = true
                }
                prevGamepadConnected = gpConnected

                val rawAxes = if (gpConnected) gamepad.toControlAxes(activeMode) else touchAxes
                val rawHb = if (activeMode == DriveModePreset.DRIFT_STREET) false else if (gpConnected) gamepad.axes.handbrake else touchHandbrake
                val centered = areAxesCentered(rawAxes, rawHb)

                // Compose 状态写入统一投递至主线程（非阻塞，不影响 50Hz UDP 节拍）
                if (gpJustDisconnected || uiGamepadConnectedState.value != gpConnected || uiInputsCenteredState.value != centered) {
                    runOnUiThread {
                        if (gpJustDisconnected) {
                            uiHasControlLeaseState.value = false
                            uiUnlockFeedbackState.value = "手柄已断开：已清零输入并撤销控制租约，请回中后重新解锁"
                        }
                        if (uiGamepadConnectedState.value != gpConnected) {
                            uiGamepadConnectedState.value = gpConnected
                        }
                        if (uiInputsCenteredState.value != centered) {
                            uiInputsCenteredState.value = centered
                        }
                    }
                }

                // P0-1：解锁脉冲或用户安静锁车脉冲帧内强制发送全 0 轴与手刹=0，不改变 50Hz 节拍与帧语义
                val inUnlockPulse = unlockPulseFrames > 0
                val inUserLockPulse = userLockPulseFrames > 0
                val sendAxes = if (inUnlockPulse || inUserLockPulse) ZERO_AXES else rawAxes
                val sendHb = if (inUnlockPulse || inUserLockPulse) false else rawHb

                var flags = 0
                if (hasControlLease) flags = flags or CarProtocolConfig.FLAG_CTRL_LEASE
                if (activeMode.headless) flags = flags or CarProtocolConfig.FLAG_HEADLESS
                if (sendHb) flags = flags or CarProtocolConfig.FLAG_HANDBRAKE
                // ESTOP 锁存与发帧抑制分开：只有「锁存中且未抑制」才带 FLAG_ESTOP
                if (estopLatch && !suppressEstopTx) flags = flags or CarProtocolConfig.FLAG_ESTOP
                if (inUserLockPulse) {
                    flags = flags or CarProtocolConfig.FLAG_USER_LOCK
                    userLockPulseFrames--
                } else if (inUnlockPulse) {
                    flags = flags or CarProtocolConfig.FLAG_UNLOCK_REQ
                    unlockPulseFrames--
                }

                network.sendUdpDrive(
                    DriveFrameInput(
                        seq = (++udpSeq) and 0xFFFF,
                        sessionId = network.sessionId,
                        flags = flags,
                        profile = activeMode.profile,
                        mode = activeMode.mode,
                        gear = gear,
                        pivotCenter = pivotCenter,
                        throttle = sendAxes[0],
                        brake = sendAxes[1],
                        steer = sendAxes[2],
                        strafe = sendAxes[3],
                        tsmGain = tsmGain,
                        macroId = macroId,
                        macroSeq = macroSeq
                    )
                )
                delay(CarProtocolConfig.UDP_INTERVAL_MS)
            }
        }

        setContent {
            val tel by network.telemetry.collectAsState()
            val syncedCfg by network.carConfig.collectAsState()
            var uiTsm by remember { mutableIntStateOf(tsmGain) }

            // 车端为 Source of Truth：每次收到 auth_ok.cfg / type=cfg 时用车端值同步 UI，绝不反向覆盖车端
            LaunchedEffect(syncedCfg?.syncSeq) {
                val cfg = syncedCfg ?: return@LaunchedEffect
                uiLightModeState.intValue = cfg.lightMode
                uiBrightState.intValue = cfg.lightBright
                uiCustomColorState.value = cfg.lightColorHex
                uiCustomPatternState.intValue = cfg.lightPattern
                uiCustomSpeedState.intValue = cfg.lightSpeed
                uiFanState.intValue = cfg.fanDutyReq
                uiTorqueState.intValue = cfg.torqueBias
                uiMatrixEnabledState.value = cfg.matrixEnabled
                uiMatrixColorState.value = cfg.matrixColorHex
                uiMatrixRowsState.value = cfg.matrixRows
                // v2.3.1 双端保存：
                //  - 车端已有绑定 → 用车端的（车端是 source of truth）并回写本地副本；
                //  - 车端还是全未绑定、本地有绑定 → 连上后把本地副本推回车端，避免重连把用户
                //    刚设好的绑定清空（老固件没有 modeLight 字段，推过去会被静默忽略）。
                val carBinds = cfg.modeLight
                val localBinds = uiModeLightBindsState.value
                if (carBinds.any { it >= 0 } && carBinds != localBinds) {
                    uiModeLightBindsState.value = carBinds
                    persistModeLightBinds(carBinds)
                } else if (localBinds.any { it >= 0 } && carBinds.none { it >= 0 }) {
                    network.sendModeLightBinds(localBinds)
                }
                // v2.3.2-rc7：每灯效配色以车端回读为准（老固件没有该字段 -> 保留空表，面板显示出厂色）
                if (cfg.lightPalettes.isNotEmpty()) {
                    uiModePalettesState.value = cfg.lightPalettes
                }
            }

            // 解锁门闩单一入口：界面与手柄都只消费这个结论，不再各自复制一份判断
            val unlockGate = remember(tel, uiEstopLatchState.value) {
                computeUnlockGate(tel, uiEstopLatchState.value)
            }

            // 只有车端回读 ARMED（且遥测新鲜）才清本地 ESTOP 锁存；绝不因本地点击或超时清锁存
            LaunchedEffect(tel.connected, tel.telemetryStale, tel.safetyState) {
                if (tel.connected && !tel.telemetryStale && tel.safetyState == SafetyState.ARMED) {
                    if (estopLatch) {
                        estopLatch = false
                        uiEstopLatchState.value = false
                    }
                    suppressEstopTx = false
                    uiUnlockFeedbackState.value = null
                }
            }

            // [P1-2/P1-5] 整个 App 是深色 HUD，但从未提供过 MaterialTheme —— 
            // 于是抽屉里的 OutlinedTextField / Slider / LinearProgressIndicator 全部走 M3 默认的
            // 亮色 scheme：输入框文字是近黑的 #1D1B20（在 #0A0D12 面板上肉眼几乎不可见），
            // Slider 的轨道与滑块是默认紫 #6750A4（与青/黄主题完全不搭）。
            // 这里就地给一套深色 scheme，一次修掉所有 M3 组件的配色，不必逐个组件写 colors。
            // T-003 第 2 批：MaterialTheme 跟随当前调色板（石墨香槟），
            // 消除 M3 默认的霓虹青滑条 / 紫色开关 / #1D1B20 输入框底。
            val cockpitPalette = if (uiModeState.value.isMecanum) {
                CockpitThemes.MecanumTactileCyan
            } else {
                CockpitThemes.DriftArcadeWhiteYellow
            }
            // 记住 scheme：MainActivity 每帧遥测都会重组，内联 darkColorScheme(...) 会
            // 每帧新建 ColorScheme → CompositionLocal 引用变 → 整棵 M3 子树每帧失效。
            val cockpitScheme = remember(uiModeState.value.isMecanum) {
                darkColorScheme(
                    primary = cockpitPalette.accent,
                    onPrimary = cockpitPalette.onAccent,
                    secondary = cockpitPalette.warn,
                    onSecondary = cockpitPalette.onAccent,
                    tertiary = cockpitPalette.ok,
                    background = cockpitPalette.bgBottom,
                    onBackground = cockpitPalette.textPrimary,
                    surface = cockpitPalette.panelBg,
                    onSurface = cockpitPalette.textPrimary,
                    surfaceVariant = cockpitPalette.panelBgElevated,
                    onSurfaceVariant = cockpitPalette.textMuted,
                    outline = cockpitPalette.panelBorder,
                    outlineVariant = cockpitPalette.panelBorder,
                    error = cockpitPalette.danger,
                    onError = cockpitPalette.onAccent
                )
            }
            MaterialTheme(colorScheme = cockpitScheme) {
            CockpitRootScreen(
                telemetry = tel,
                activeMode = uiModeState.value,
                gear = uiGearState.intValue,
                pivotCenter = uiPivotState.intValue,
                turnMode = uiTurnState.intValue,
                tsmGain = uiTsm,
                torqueFrontPct = uiTorqueState.intValue,
                fanDuty = uiFanState.intValue,
                lightMode = uiLightModeState.intValue,
                lightBright = uiBrightState.intValue,
                customColorHex = uiCustomColorState.value,
                customPattern = uiCustomPatternState.intValue,
                customSpeed = uiCustomSpeedState.intValue,
                matrixRows = uiMatrixRowsState.value,
                matrixColorHex = uiMatrixColorState.value,
                matrixEnabled = uiMatrixEnabledState.value,
                macroOpen = uiMacroOpenState.value,
                onMacroOpenChange = { uiMacroOpenState.value = it },
                gamepadConnected = uiGamepadConnectedState.value,
                hasControlLease = uiHasControlLeaseState.value,
                leasePauseWarning = uiLeasePauseWarningState.value,
                inputsCentered = uiInputsCenteredState.value,
                estopActive = uiEstopLatchState.value,
                unlockGate = unlockGate,
                unlockFeedback = uiUnlockFeedbackState.value,
                onUnlockHint = { msg -> uiUnlockFeedbackState.value = msg },
                onReconnect = { network.manualReconnectWebSocket() },
                onForceTakeover = { network.forceTakeoverWebSocket() },
                onSelectMode = {
                    // B-003 A 方案：切驾驶模式绝不下发灯效——灯效唯一来源是车端
                    // 「模式绑定灯效」（set_mode_light / mode-bind apply），App 只跟随显示。
                    uiModeState.value = it
                    activeMode = it
                    syncLightFromCar()
                },
                onApplyRecommendedLighting = { applyRecommendedLighting() },
                onSaveLightingAsDefault = { saveLightingAsDefault() },
                modeLightBinds = uiModeLightBindsState.value,
                onBindModeLight = { driveMode, lightMode -> updateModeLightBind(driveMode, lightMode) },
                modePalettes = uiModePalettesState.value,
                onModePalette = { mode, bg, pri, sec, reset, persist ->
                    if (mode == null) {
                        network.sendLightPalette(null, reset = true, persist = persist)
                        uiModePalettesState.value = emptyMap()
                    } else if (reset) {
                        // reset 只重置这一套灯效的出厂三色；persist=true 才会写进车端 NVS
                        network.sendLightPalette(mode, reset = true, persist = persist)
                        uiModePalettesState.value = uiModePalettesState.value - mode
                    } else {
                        val cur = uiModePalettesState.value[mode]
                            ?: listOf("#000000", "#00D4FF", "#000000")
                        val next = listOf(
                            bg ?: cur.getOrElse(0) { "#000000" },
                            pri ?: cur.getOrElse(1) { "#00D4FF" },
                            sec ?: cur.getOrElse(2) { "#000000" }
                        )
                        uiModePalettesState.value = uiModePalettesState.value + (mode to next)
                        network.sendLightPalette(
                            mode,
                            next[0],
                            next[1],
                            next[2],
                            persist = persist
                        )
                    }
                },
                onSelectGear = { uiGearState.intValue = it; gear = it },
                onSelectPivot = { uiPivotState.intValue = it; pivotCenter = it },
                onSelectTurn = {
                    uiTurnState.intValue = it
                    network.sendLight(
                        null,   // 只切双闪：不动灯效模式（B-003）
                        uiBrightState.intValue,
                        it,
                        uiCustomColorState.value,
                        uiCustomPatternState.intValue,
                        uiCustomSpeedState.intValue
                    )
                },
                onUnlock = { requestUnlock(fromGamepad = false) },
                onUserLock = { requestUserLock() },
                onUnlockProgress = { pct -> network.sendUnlockProgress(pct) },
                onEstop = {
                    cancelGamepadLongPress(cancelledByRelease = false)
                    // 本地立即锁存，并且立刻恢复发 FLAG_ESTOP（发帧抑制必须为 false）
                    estopLatch = true
                    suppressEstopTx = false
                    uiEstopLatchState.value = true
                    uiUnlockFeedbackState.value = "已发送紧急停止：需长按解锁 1.5s 才能恢复行驶"
                },
                onHornShort = { network.sendBuzzer(CarProtocolConfig.HORN_SHORT_FREQ, CarProtocolConfig.HORN_SHORT_MS) },
                onHornLong = { network.sendBuzzer(CarProtocolConfig.HORN_SHORT_FREQ, CarProtocolConfig.HORN_LONG_MS) },
                onHornWarn = { network.sendBuzzer(warn = true) },
                onPlaySong = { network.sendBuzzer(song = true) },
                onPlayBuzzerSeq = { notes -> network.sendBuzzerSequence(notes) },
                buzzerImport = uiBuzzerImportState.value,
                buzzerStream = network.buzzerStream.collectAsState().value,
                onImportMidi = { pickMidiLauncher.launch(arrayOf("*/*")) },
                onPickMidiTrack = { idx -> handleMidiTrackPicked(idx) },
                onPreviewBuzzer = { notes -> handlePreviewBuzzer(notes) },
                onStopBuzzerPreview = { handleStopBuzzerPreview() },
                onSendBuzzerStream = { notes -> handleSendBuzzerStream(notes) },
                onSendBuzzerAbort = { handleAbortBuzzerStream() },
                songList = network.songList.collectAsState().value,
                onSongSave = { slot, name, notes -> network.sendSongSave(slot, name, notes) },
                onSongPlay = { slot -> network.sendSongPlay(slot) },
                onSongDelete = { slot -> network.sendSongDelete(slot) },
                onSongRefresh = { network.sendSongList() },
                onMacroTrigger = { m -> macroId = m.macroId; macroSeq = (macroSeq + 1) and 0x0F },
                onLightChange = { m, b, color, pat, spd ->
                    // m == null：只调亮度/颜色/图案/速度，不要改动车端灯效模式（B-003）
                    if (m != null) uiLightModeState.intValue = m
                    uiBrightState.intValue = b
                    uiCustomColorState.value = color
                    uiCustomPatternState.intValue = pat
                    uiCustomSpeedState.intValue = spd
                    // [C2] 手动拖滑块/换色/换图案只改会话效果，不写 NVS。
                    // 这里改成 60ms 节流后仍会一次拖动发 ~16 次命令，若不显式传
                    // persist=false，固件会按默认 true 逐次 markUiCfgDirty() 落 NVS。
                    // 写默认只留给「应用推荐灯效」/「保存为默认灯效」两个显式按钮。
                    network.sendLight(m, b, uiTurnState.intValue, color, pat, spd, persist = false)
                },
                onMatrixPreset = { sign ->
                    val entry = MatrixPresets.PRESETS[sign]
                    val enable = sign != "关闭" && entry != null
                    val color = entry?.first ?: "#FFD600"
                    val rows = entry?.second ?: MatrixPresets.EMPTY
                    uiMatrixEnabledState.value = enable
                    uiMatrixColorState.value = color
                    uiMatrixRowsState.value = rows
                    network.sendMatrixSign(enable = enable, colorHex = color, rows = rows)
                },
                onMatrixToggleCell = { r, c ->
                    uiMatrixRowsState.value = MatrixPresets.togglePixel(uiMatrixRowsState.value, r, c)
                },
                onMatrixApplyCustom = { enable, color, rows ->
                    uiMatrixEnabledState.value = enable
                    uiMatrixColorState.value = color
                    uiMatrixRowsState.value = rows
                    network.sendMatrixSign(enable = enable, colorHex = color, rows = rows)
                },
                onFanChange = { uiFanState.intValue = it; network.sendFan(it) },
                onTsmChange = { uiTsm = it; tsmGain = it },
                onTorqueChange = { uiTorqueState.intValue = it; network.sendTorqueBias(it) },
                onHeadlessZero = { network.sendHeadlessZero() },
                otaStatusText = otaStatusState.value,
                otaProgressPct = otaProgressState.intValue,
                appUpdateStatusText = appUpdateStatusState.value,
                appUpdateProgressPct = appUpdateProgressState.intValue,
                latestManifest = latestManifestState.value,
                cachedFirmware = cachedFirmwareState.value,
                useUpdateMirror = useUpdateMirrorState.value,
                manifestUrl = manifestUrlState.value,
                onManifestUrlChange = { manifestUrlState.value = it },
                onToggleUpdateMirror = { useUpdateMirrorState.value = it },
                onGyroCal = { network.sendGyroCal() },
                onUpdateCredentials = { newPin, newApPass -> network.sendSetCred(newPin, newApPass) },
                onSelectFirmwareBin = { pickFirmwareLauncher.launch(arrayOf("application/octet-stream", "*/*")) },
                onSelectFirmwareMeta = { pickManifestLauncher.launch(arrayOf("application/json", "*/*")) },
                onStartFirmwareOta = { startSignedFirmwareOta() },
                onCheckAppUpdate = { checkAppUpdateAsync() },
                onInstallAppUpdate = { downloadAndInstallAppUpdateAsync() },
                onCacheFirmware = { downloadFirmwareToCacheAsync() },
                onStartCachedFirmwareOta = { startCachedFirmwareOta() },
                onOpenNetworkSettings = { openNetworkSettingsForUpdate() },
                onUseCachedFirmware = { useCachedFirmwareFromDrawer() },
                onTouchAxes = { th, br, st, sf, hb ->
                    touchAxes = intArrayOf(th, br, st, sf)
                    touchHandbrake = if (activeMode == DriveModePreset.DRIFT_STREET) false else hb
                },
                mechaThemeId = uiMechaThemeIdState.value,
                onSelectMechaTheme = { id ->
                    uiMechaThemeIdState.value = id
                    getSharedPreferences("car_ui_prefs", MODE_PRIVATE).edit().putString("mecha_theme_id", id).apply()
                    recordSafetyEvent("THEME", "切换机甲配色：$id", SafetyEventSeverity.INFO)
                },
                fxLite = uiFxLiteState.value,
                onToggleFxLite = { lite ->
                    uiFxLiteState.value = lite
                    getSharedPreferences("car_ui_prefs", MODE_PRIVATE).edit().putBoolean("mecha_fx_lite", lite).apply()
                },
                safetyEvents = uiSafetyEventsState,
                haptics = mechaHaptics,
            )
            }
        }
    }

    private fun recordSafetyEvent(tag: String, message: String, severity: SafetyEventSeverity) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        runOnUiThread {
            uiSafetyEventsState.add(0, SafetyEventEntry(ts, tag, message, severity))
            while (uiSafetyEventsState.size > 10) {
                uiSafetyEventsState.removeAt(uiSafetyEventsState.lastIndex)
            }
        }
    }

    private fun handleFirmwarePicked(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("无法读取固件文件")
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                val sha = digest.joinToString("") { "%02x".format(it) }
                pendingFwBytes = bytes
                pendingFwSha256 = sha
                withContext(Dispatchers.Main) {
                    otaProgressState.intValue = 0
                    otaStatusState.value = "已选固件 (${bytes.size / 1024}KB, sha256=${sha.take(10)}...)，请选择配套 manifest.json 签名文件或直接刷写"
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    otaStatusState.value = "读取固件失败: ${err.message}"
                }
            }
        }
    }

    // ---------------- v2.3.1 歌曲导入（.mid / 简谱 / f:ms） ----------------

    private fun handleMidiPicked(uri: Uri) {
        uiBuzzerImportState.value = uiBuzzerImportState.value.copy(busy = true, error = null, csv = null)
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("无法读取文件")
                if (bytes.size > 2 * 1024 * 1024) error("文件过大（>2MB）")
                val song = MidiParser.parse(bytes) ?: error("不是有效的 MIDI 文件")
                midiSongCache = song
                val tracks = song.tracks.map { t ->
                    t.index to ("#${t.index} " + t.name.ifBlank { "未命名" } +
                        " (${t.noteCount}音 ${t.minPitch}-${t.maxPitch})")
                }
                withContext(Dispatchers.Main) {
                    uiBuzzerImportState.value = BuzzerImportState(tracks = tracks)
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    uiBuzzerImportState.value = BuzzerImportState(error = err.message ?: "解析失败")
                }
            }
        }
    }

    private fun handleMidiTrackPicked(trackIndex: Int) {
        val song = midiSongCache ?: return
        val notes = runCatching { MidiParser.selectMelody(song, trackIndex, 0, 1.0f) }.getOrNull()
        if (notes.isNullOrEmpty()) {
            uiBuzzerImportState.value = uiBuzzerImportState.value.copy(error = "该轨没有可用音符")
            return
        }
        val csv = notes.joinToString(",") { "${it.freqHz}:${it.durationMs}" }
        uiBuzzerImportState.value = uiBuzzerImportState.value.copy(csv = csv, error = null)
    }

    private fun handlePreviewBuzzer(notes: List<BuzzerNote>) {
        BuzzerPreview.play(notes)
    }

    private fun handleStopBuzzerPreview() {
        BuzzerPreview.stop()
    }

    /**
     * v2.3.1 流式下发：begin → 按 credit 逐批 append(≤64) → end。
     * 固件不认识 buzzer_stream_*（err code 8）或 3 s 内无回执时，退回一次性 buzzer_seq（≤128 音）。
     * 2026-12-10 评审修正：
     *  1) begin 失败按 err code 分流——code 5（车端已有活流）先 abort 再重试 begin，
     *     只有 code 8（命令未知）才降级到 buzzer_seq。原先把所有失败都降级，
     *     而降级目标 buzzer_seq 在车端流式态下必被 err 6 拒绝，结果是整首静默。
     *  2) 无条件先 abort：activeBuzzerSid 为 0 不代表车端已退出流式态（abort 包可能丢了）。
     *  3) append 回执必须来自 buzzer_stream_append 本身，不能只看 ackSeq 自增。
     *  4) 跳号（code 9）回退到车端 accepted 重发，不再中止整曲。
     */
    private fun handleSendBuzzerStream(notes: List<BuzzerNote>) {
        if (notes.isEmpty()) return
        // 2026-12-10 评审修正（三轮）：128 是旧命令 buzzer_seq 的单条上限（BUZZER_MAX_SEQ），
        // 只应约束「固件不认识 buzzer_stream_* 」时的降级路径。原先在 begin 之前就 take(128)
        // 把整首截断，导致流式路径也被卡在 128 音，与方案文档 §「新固件一律走 buzzer_stream，
        // 不受此限」矛盾。降级截断交给 CarNetworkClient.sendBuzzerSequence（那里才是 bufzer_seq 的落点）。
        buzzerStreamJob?.cancel()
        network.resetBuzzerStreamState()
        // 无条件 abort（固件忽略 sid，非活跃流只是回个 ack）：
        // 车端可能仍处于流式态而 App 侧 sid 已被清零，此时不 abort 就会撞 begin 的 err 5。
        network.buzzerStreamAbort(activeBuzzerSid)
        val sid = (System.currentTimeMillis() and 0xFFFFFFFFL).let { if (it == 0L) 1L else it }
        activeBuzzerSid = sid
        buzzerStreamJob = lifecycleScope.launch {
            val seq0 = network.buzzerStream.value.ackSeq
            network.buzzerStreamBegin(sid, notes.size)
            var begin = awaitBuzzerStream(3000L) {
                it.lastErrCmd != null ||
                    (it.lastAckCmd == "buzzer_stream_begin" && it.ackSeq > seq0 && it.credit > 0)
            }
            if (begin?.lastErrCode == 5) {
                // 车端还有一条活流：abort（忽略 sid）后重试一次 begin
                network.buzzerStreamAbort(0L)
                val s = network.buzzerStream.value.ackSeq
                awaitBuzzerStream(1000L) { it.ackSeq > s }
                // 2026-12-10 评审修正：abort 的 ack 可能丢/迟到，此时 lastErrCode 仍挂着 5，
                // 第二次 begin 即使成功也会在 :623 被判成失败而错误降级（降级目标在车端流式态下必被 err 6 拒）。
                network.clearBuzzerStreamError()
                network.buzzerStreamBegin(sid, notes.size)
                begin = awaitBuzzerStream(3000L) {
                    it.lastErrCmd != null ||
                        (it.lastAckCmd == "buzzer_stream_begin" && it.credit > 0)
                }
            }
            if (begin == null || begin.lastErrCmd != null) {
                // 只有「固件不认识这条命令」（code 8）或真超时才值得降级；
                // 其余错误说明固件在跑流式协议，降级到 buzzer_seq 只会被 err 6 打回。
                network.buzzerStreamAbort(0L)
                network.sendBuzzerSequence(notes.map { it.freqHz to it.durationMs })
                return@launch
            }
            var nextOff = 0
            var remaining = notes
            var jumpRetries = 0
            while (remaining.isNotEmpty()) {
                val chunk = remaining.take(64)
                var ready = awaitBuzzerStream(3000L) {
                    it.lastErrCmd != null || it.credit >= chunk.size
                }
                if (ready == null) {
                    // credit 只在 ack 里到达，而车端播完一个音不会主动回任何东西；
                    // 主动查一次 status 把 credit 刷回来，避免超时后误 abort。
                    network.buzzerStreamStatus(sid)
                    ready = awaitBuzzerStream(2500L) {
                        it.lastErrCmd != null || it.credit >= chunk.size
                    }
                }
                if (ready == null || ready.lastErrCmd != null) {
                    network.buzzerStreamAbort(sid)
                    return@launch
                }
                val off = nextOff
                var ackOk = false
                var jumpTo = -1
                // 首轮 + 一次同 off 重发（固件侧幂等：重复 off 回 ack 但不重复入环）
                for (attempt in 0 until 2) {
                    val before = network.buzzerStream.value.ackSeq
                    network.buzzerStreamAppend(sid, off, chunk)
                    val ack = awaitBuzzerStream(300L) {
                        it.lastErrCmd != null ||
                            (it.lastAckCmd == "buzzer_stream_append" && it.sid == sid &&
                                it.ackSeq > before)
                    }
                    if (ack == null) continue
                    if (ack.lastErrCmd != null) {
                        // code 9 = 跳号（可自愈），车端同时回了 accepted，回退重发而不是中止整曲
                        if (ack.lastErrCode == 9 && ack.accepted in 0 until notes.size &&
                            jumpRetries < 4
                        ) {
                            jumpTo = ack.accepted
                        }
                        break
                    }
                    ackOk = true
                    break
                }
                if (jumpTo >= 0) {
                    // 从车端已接受的位置重新取音符，不能按 64 取整重排（accepted 未必是 64 的倍数）
                    // 2026-12-10 评审修正：必须在这里清掉 lastErrCmd，否则下一轮 credit 闸门的
                    // 「lastErrCmd != null」首轮即真、随后 :646 直接 abort 整曲，回退逻辑成死代码。
                    jumpRetries++
                    network.clearBuzzerStreamError()
                    nextOff = jumpTo
                    remaining = notes.drop(jumpTo)
                    continue
                }
                if (!ackOk) {
                    network.buzzerStreamAbort(sid)
                    return@launch
                }
                nextOff += chunk.size
                remaining = remaining.drop(chunk.size)
            }
            network.buzzerStreamEnd(sid)
        }
    }

    private fun handleAbortBuzzerStream() {
        buzzerStreamJob?.cancel()
        BuzzerPreview.stop()
        // 2026-12-10 评审修正：无条件发送。sid 未知也安全（固件 abort 分支不校验 sid），
        // 而「sid 已清 0 但车端仍在流式态」正是之前整首静默的起点。
        network.buzzerStreamAbort(activeBuzzerSid)
        activeBuzzerSid = 0L
    }

    /** 轮询流式回执：条件满足返回最新状态，超时返回 null */
    private suspend fun awaitBuzzerStream(
        timeoutMs: Long,
        cond: (BuzzerStreamState) -> Boolean
    ): BuzzerStreamState? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val st = network.buzzerStream.value
            if (cond(st)) return st
            delay(50L)
        }
        return null
    }

    private fun handleOtaMetadataPicked(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("无法读取签名清单")
                val root = JSONObject(text)
                val fw = root.optJSONObject("firmware") ?: root
                pendingFwVersionCode = fw.optInt("versionCode", pendingFwVersionCode)
                pendingFwMinVersionCode = fw.optInt("minAllowedVersionCode", pendingFwMinVersionCode)
                pendingFwSigHex = fw.optString("sigHex", "").trim()
                val manifestSha = fw.optString("sha256", "").trim().lowercase()
                if (pendingFwSha256.isNotEmpty() && manifestSha.length == 64 && manifestSha != pendingFwSha256) {
                    error("所选 .bin 与 manifest.json 的 SHA-256 不一致")
                }
                withContext(Dispatchers.Main) {
                    otaStatusState.value = "签名元数据已加载: fwCode=$pendingFwVersionCode, minVer=$pendingFwMinVersionCode, sig=${pendingFwSigHex.take(12)}..."
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    otaStatusState.value = "解析签名清单失败: ${err.message}"
                }
            }
        }
    }

    private fun startSignedFirmwareOta() {
        val bytes = pendingFwBytes
        if (bytes == null) {
            otaStatusState.value = "请先点击「选择固件 (.bin)」"
            return
        }
        if (pendingFwSigHex.isBlank()) {
            otaStatusState.value = "请先加载配套 manifest.json 以提供 ECDSA 签名 (X-FW-SigHex)"
            return
        }
        executeCarOtaUpload(
            bytes = bytes,
            fwVersionCode = pendingFwVersionCode,
            minVersionCode = pendingFwMinVersionCode,
            sha256Hex = pendingFwSha256,
            ecdsaSigHex = pendingFwSigHex,
            sourceLabel = "本地文件"
        )
    }

    /** v2.3.0: 「车热点无外网」失败时的动作——跳到系统网络/移动数据设置 */
    private fun openNetworkSettingsForUpdate() {
        val ok = runCatching { appUpdater.openNetworkSettings() }.getOrDefault(false)
        appUpdateStatusState.value = if (ok) {
            "已打开系统网络设置：开启移动数据，或改连有外网的家用 Wi-Fi 后重试"
        } else {
            "无法打开系统网络设置，请手动进入「设置 → WLAN / 移动网络」开启外网后重试"
        }
    }

    /** v2.3.0: 抽屉里「使用已缓存固件」——先刷新缓存元数据，再给出可直接刷写的提示 */
    private fun useCachedFirmwareFromDrawer() {
        val cached = runCatching { appUpdater.loadCachedFirmware() }.getOrNull()
        cachedFirmwareState.value = cached
        otaStatusState.value = if (cached != null) {
            "已找到缓存固件 v${cached.fwVersion}（${cached.fwSize / 1024} KB），无需外网即可刷写；请使用抽屉里的「刷写缓存固件」"
        } else {
            "本地暂无已缓存固件：需先在能上外网时点一次「缓存固件到本地」"
        }
    }

    /**
     * v2.3.1：模式→灯效绑定（第④项需求）。
     *
     * 双端保存：App 存 SharedPreferences（换手机/重装后仍能恢复并推回车端），
     * 车端存 NVS 的 car_ui/md_light（断连时切模式也能自动套用）。
     * 语义与「会话主题」一致——绑定只改 RAM 里的当前灯效，不覆盖用户保存的默认灯效。
     */
    private fun modeLightPrefs() =
        getSharedPreferences("car_mode_light", MODE_PRIVATE)

    private fun loadModeLightBinds(): List<Int> {
        val raw = modeLightPrefs().getString(KEY_MODE_LIGHT_BINDS, null) ?: return List(8) { -1 }
        val parts = raw.split(',')
        return List(8) { idx ->
            val v = parts.getOrNull(idx)?.trim()?.toIntOrNull() ?: -1
            // 12 套灯效（0..11）都可绑定；旧存档里越界值仍回落为未绑定
            if (v in 0..CarProtocolConfig.LIGHT_MODE_NAMES.lastIndex) v else -1
        }
    }

    private fun persistModeLightBinds(binds: List<Int>) {
        modeLightPrefs().edit()
            .putString(KEY_MODE_LIGHT_BINDS, binds.take(8).joinToString(","))
            .apply()
    }

    /** 抽屉里点某个模式的灯效：本地副本 + 车端 NVS 同时更新，并立即套用到当前模式 */
    private fun updateModeLightBind(driveMode: Int, lightMode: Int) {
        val cur = uiModeLightBindsState.value.toMutableList()
        if (driveMode !in cur.indices) return
        cur[driveMode] = if (lightMode in 0..CarProtocolConfig.LIGHT_MODE_NAMES.lastIndex) lightMode else -1
        uiModeLightBindsState.value = cur
        persistModeLightBinds(cur)
        network.sendModeLightBinds(cur)
    }

    /**
     * B-003 A+C：切驾驶模式后不自己决定灯效，只回头问车端。
     * 车端按「模式绑定灯效」自己切灯，App 延迟发一次 `get_cfg` 把真实灯效拉回来
     * （`LaunchedEffect(syncedCfg?.syncSeq)` 会同步 uiLightModeState 等控件），
     * 这样抽屉里选中的灯效和车上实际灯效不会再各说各话。
     */
    private fun syncLightFromCar(delayMs: Long = 350L) {
        lifecycleScope.launch {
            delay(delayMs)
            network.requestConfig()
        }
    }

    /**
     * 显式「应用推荐灯效」：只换 mode（街车→0、漂移正常→1、AVCS→2），
     * 保留用户当前亮度 / turn / 自定义参数，并 `persist = true` 写入车端 `car_ui`。
     */
    private fun applyRecommendedLighting() {
        val preset = activeMode
        network.sendLight(
            mode = preset.defaultLightMode,
            bright = uiBrightState.intValue,
            turn = uiTurnState.intValue,
            colorHex = uiCustomColorState.value,
            pattern = uiCustomPatternState.intValue,
            speed = uiCustomSpeedState.intValue,
            persist = true
        )
        uiLightModeState.intValue = preset.defaultLightMode
        uiUnlockFeedbackState.value =
            "已应用推荐灯效：${preset.displayName} → 灯效 ${preset.defaultLightMode}（亮度 ${uiBrightState.intValue} 保留，已写入车端）"
    }

    /** 显式「保存为默认灯效」：把灯效页当前全部参数以 `persist = true` 写进 `car_ui` NVS */
    private fun saveLightingAsDefault() {
        network.sendLight(
            mode = uiLightModeState.intValue,
            bright = uiBrightState.intValue,
            turn = uiTurnState.intValue,
            colorHex = uiCustomColorState.value,
            pattern = uiCustomPatternState.intValue,
            speed = uiCustomSpeedState.intValue,
            persist = true
        )
        uiUnlockFeedbackState.value = "已保存为默认灯效：重启后仍会恢复"
    }

    /** 优先从 filesDir/ota_cache/ 刷写已校验缓存固件（保留锁车门禁与 req_ota 一次性令牌） */
    private fun startCachedFirmwareOta() {        val cached = cachedFirmwareState.value ?: appUpdater.loadCachedFirmware().also { cachedFirmwareState.value = it }
        if (cached == null) {
            otaStatusState.value = "本地暂无已缓存固件，请先在外网点击「缓存固件到本地」"
            return
        }
        val bytes = runCatching { cached.file.readBytes() }.getOrElse {
            otaStatusState.value = "读取缓存固件失败：${it.message}"
            return
        }
        executeCarOtaUpload(
            bytes = bytes,
            fwVersionCode = cached.fwVersionCode,
            minVersionCode = cached.fwMinAllowedCode,
            sha256Hex = cached.fwSha256,
            ecdsaSigHex = cached.fwSigHex,
            sourceLabel = "已缓存固件 v${cached.fwVersion} (code ${cached.fwVersionCode})"
        )
    }

    /**
     * [R3] 将 OTA 失败码映射成中文可读提示，不把内部字段名直接泄给用户。
     * 未知码统一降级为「车端拒绝」，避免把内部标识印到控制台上。
     */
    private fun otaErrCn(raw: String): String = when (raw) {
        "NOT_CONNECTED" -> "未连接车端，请先连回 SoftAP"
        "OTA_PUBKEY_NOT_CONFIGURED" -> "车端未配置 OTA 公钥"
        "SESSION_BUSY" -> "会话被占用，请稍后重试"
        "LOCKED_REQUIRED" -> "需先锁车才能刷写"
        "TOKEN_EXPIRED" -> "令牌已过期，请重试"
        "TOKEN_REJECTED" -> "令牌校验未通过"
        "SIGNATURE_INVALID" -> "固件签名校验未通过"
        "VERSION_TOO_LOW" -> "固件版本低于车端允许的下限"
        else -> "车端拒绝（可查看运行日志）"
    }

    private fun executeCarOtaUpload(
        bytes: ByteArray,
        fwVersionCode: Int,
        minVersionCode: Int,
        sha256Hex: String,
        ecdsaSigHex: String,
        sourceLabel: String
    ) {
        val tel = network.telemetry.value
        if (!tel.connected || tel.telemetryStale) {
            otaStatusState.value = "未连接车端或遥测过期，请先连回 SoftAP (192.168.4.1)"
            return
        }
        if (tel.safetyState != SafetyState.LOCKED && tel.safetyState != SafetyState.FAULT_LATCHED) {
            otaStatusState.value = "安全拒绝：当前处于 ${tel.safetyState.label}（非锁车态），请先锁车后再刷写固件"
            return
        }
        if (!tel.otaKeyReady) {
            // [R3] 不把内部字段名泄到界面上。
                    otaStatusState.value = "车端未配置 OTA 公钥，拒绝刷写"
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                otaProgressState.intValue = 10
                otaStatusState.value = "[$sourceLabel] 正在向车端申请 60s 一次性 OTA 令牌 (req_ota)..."
            }
            network.requestOtaToken()
            var token: String? = null
            repeat(30) {
                token = network.lastOtaToken
                if (!token.isNullOrBlank()) return@repeat
                delay(100)
            }
            val validToken = token
            if (validToken.isNullOrBlank()) {
                val reason = network.telemetry.value.lastOtaError ?: "未收到 ota_token（请确认已锁车且连接车端）"
                withContext(Dispatchers.Main) {
                    otaProgressState.intValue = 0
                    otaStatusState.value = "申请 OTA 令牌失败：${otaErrCn(reason)}"
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                otaProgressState.intValue = 45
                otaStatusState.value = "[$sourceLabel] 已获令牌，正在上传 ${bytes.size / 1024}KB 签名固件至 192.168.4.1/api/ota..."
            }
            val result = network.uploadSignedOtaResult(
                firmwareBytes = bytes,
                token = validToken,
                fwVersionCode = fwVersionCode,
                minVersionCode = minVersionCode,
                sha256Hex = sha256Hex,
                ecdsaSigHex = ecdsaSigHex
            )
            withContext(Dispatchers.Main) {
                result.onSuccess { msg ->
                    otaProgressState.intValue = 100
                    otaStatusState.value = "车端 OTA 上传成功，车端即将重启：$msg"
                }.onFailure { err ->
                    otaProgressState.intValue = 0
                    otaStatusState.value = "车端 OTA 上传失败：${err.message}"
                }
            }
        }
    }

    private fun checkAppUpdateAsync() {
        val url = manifestUrlState.value
        val useMirror = useUpdateMirrorState.value
        lifecycleScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                appUpdateProgressState.intValue = 0
                appUpdateStatusState.value = "正在检查双源更新清单 (App + 固件)..."
            }
            var hitSource = ""
            val res = appUpdater.fetchManifest(
                manifestUrl = url,
                useMirror = useMirror,
                onSource = { hitSource = it }
            )
            withContext(Dispatchers.Main) {
                res.onSuccess { manifest ->
                    latestManifestState.value = manifest
                    val installedCode = appUpdater.installedVersionCode()
                    val tel = network.telemetry.value
                    val hasLiveCarFw = tel.connected && !tel.telemetryStale && tel.fwCode > 0
                    val carFwCode = tel.fwCode
                    val appSummary = if (manifest.hasValidApk && manifest.appVersionCode > installedCode) {
                        "发现新版 App v${manifest.appVersionName} (code ${manifest.appVersionCode})"
                    } else {
                        "清单已拉取，当前已是最新 (v${CarProtocolConfig.APP_VERSION_NAME} / $installedCode)"
                    }
                    val fwSummary = when {
                        !manifest.hasValidFirmware -> "清单无车端固件（可跳过）"
                        !hasLiveCarFw -> "固件 v${manifest.fwVersion} (code ${manifest.fwVersionCode}，当前未连车，无法比对车端版本，可先缓存)"
                        manifest.fwVersionCode > carFwCode -> "发现新版固件 v${manifest.fwVersion} (code ${manifest.fwVersionCode} > 车端 $carFwCode)"
                        else -> "固件 code ${manifest.fwVersionCode} ≤ 车端 $carFwCode（无需强制刷，可跳过）"
                    }
                    appUpdateStatusState.value = "[$hitSource] $appSummary；$fwSummary"
                }.onFailure { err ->
                    latestManifestState.value = null
                    appUpdateStatusState.value = "检查更新失败：${err.message}"
                }
            }
        }
    }

    private fun downloadAndInstallAppUpdateAsync() {
        val manifest = latestManifestState.value
        if (manifest == null || !manifest.hasValidApk) {
            appUpdateStatusState.value = "请先点击「检查更新 (App+固件)」"
            return
        }
        val useMirror = useUpdateMirrorState.value
        lifecycleScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                appUpdateProgressState.intValue = 1
                appUpdateStatusState.value = "正在下载 v${manifest.appVersionName} APK..."
            }
            var hitSource = ""
            val res = appUpdater.downloadAndVerifyApk(
                manifest = manifest,
                useMirror = useMirror,
                onProgress = { pct -> runOnUiThread { appUpdateProgressState.intValue = pct } },
                onSource = { hitSource = it }
            )
            withContext(Dispatchers.Main) {
                res.onSuccess { file ->
                    val installHint = runCatching { appUpdater.launchApkInstaller(file) }
                        .getOrElse { "调起安装器失败：${it.message}" }
                    appUpdateStatusState.value = "[$hitSource] SHA-256 校验通过，$installHint"
                }.onFailure { err ->
                    appUpdateProgressState.intValue = 0
                    appUpdateStatusState.value = "APK 更新失败：${err.message}"
                }
            }
        }
    }

    private fun downloadFirmwareToCacheAsync() {
        val manifest = latestManifestState.value
        if (manifest == null || !manifest.hasValidFirmware) {
            appUpdateStatusState.value = "请先检查更新，且清单需包含有效签名固件 (SHA-256 + sigHex)"
            return
        }
        val useMirror = useUpdateMirrorState.value
        lifecycleScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                appUpdateProgressState.intValue = 1
                appUpdateStatusState.value = "正在缓存固件 v${manifest.fwVersion} 至本地 ota_cache/..."
            }
            var hitSource = ""
            val res = appUpdater.cacheFirmwareForOfflineOta(
                manifest = manifest,
                useMirror = useMirror,
                onProgress = { pct -> runOnUiThread { appUpdateProgressState.intValue = pct } },
                onSource = { hitSource = it }
            )
            withContext(Dispatchers.Main) {
                res.onSuccess { meta ->
                    cachedFirmwareState.value = meta
                    val tel = network.telemetry.value
                    val hasLiveCarFw = tel.connected && !tel.telemetryStale && tel.fwCode > 0
                    val nextNote = when {
                        !hasLiveCarFw -> "已在手机，请连回 SoftAP 锁车再刷"
                        meta.fwVersionCode <= tel.fwCode -> "版本未高于车端(${tel.fwCode})，默认无需强制刷，可跳过"
                        else -> "已连车，锁车后点击「刷写已缓存固件（优先）」"
                    }
                    appUpdateStatusState.value = "[$hitSource] 固件已缓存：v${meta.fwVersion} (${meta.fwSize / 1024}KB) — $nextNote"
                }.onFailure { err ->
                    appUpdateProgressState.intValue = 0
                    appUpdateStatusState.value = "缓存固件失败（下载阶段）：${err.message}"
                }
            }
        }
    }

    /**
     * [P0-5] 全屏沉浸：座舱是固定安装的车机面板，状态栏/导航栏会吃掉上下各一条，
     * 而顶栏（ESTOP / 解锁）恰好贴着上沿。enableEdgeToEdge() 只做了"内容画到栏下面"，
     * 没有隐藏栏，所以栏本身仍然盖在顶栏上。
     * 这里把 systemBars 隐掉并用 BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE 允许边缘下滑临时唤出。
     */
    private fun applyImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /** 优先锁定 120Hz（或当前分辨率下最高刷新率）以匹配 120fps 驾驶舱渲染 */
    private fun requestHighRefreshRate120Hz() {
        val disp = display ?: return
        val cur = disp.mode
        val best = disp.supportedModes
            .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
            .minByOrNull { kotlin.math.abs(it.refreshRate - CarProtocolConfig.TARGET_UI_FPS) }
            ?: disp.supportedModes.maxByOrNull { it.refreshRate }
        val attrs = window.attributes
        if (best != null) {
            attrs.preferredDisplayModeId = best.modeId
        }
        attrs.preferredRefreshRate = CarProtocolConfig.TARGET_UI_FPS
        window.attributes = attrs
    }

    /**
     * 解锁门闩：本 Activity 内唯一判断入口（实现见 ui/UnlockGate.kt 的 computeUnlockGate）。
     * v2.3.1 起只有两种结论：LONG_PRESS 必须长按 1.5s / WAIT_TELEMETRY 只提示等待、绝不发解锁请求。
     */
    private fun unlockGate(): UnlockGate = computeUnlockGate(network.telemetry.value, estopLatch)

    /** 手柄 B 键：行驶中短按锁车；其余情况一律长按 1.5s 解锁；遥测过期只提示等待 */
    private fun handleGamepadLockToggleDown() {
        if (unlockGate() == UnlockGate.WAIT_TELEMETRY) {
            uiUnlockFeedbackState.value = "等待实时遥测：暂不解锁，请确认车端在线后重试"
            return
        }
        val state = network.telemetry.value.safetyState
        if (state == SafetyState.ARMED || state == SafetyState.SOFT_BRAKE) {
            requestUserLock()
        } else {
            startGamepadFaultUnlockLongPress(keyLabel = "B")
        }
    }

    /** 手柄 Y 键：v2.3.1 起与 B 键一致——解锁必须长按 1.5s，禁止单击恢复行驶 */
    private fun handleGamepadUnlockKeyDown() {
        if (unlockGate() == UnlockGate.WAIT_TELEMETRY) {
            uiUnlockFeedbackState.value = "等待实时遥测：暂不解锁，请确认车端在线后重试"
            return
        }
        startGamepadFaultUnlockLongPress(keyLabel = "Y")
    }

    /**
     * 纯 UI 计时长按确认（v2.3.1 所有解锁共用）：计时期间不发 FLAG_UNLOCK_REQ/FLAG_USER_LOCK，
     * 也不清 ESTOP 锁存；同时每 100ms 把进度下发给车灯，让小车灯跟着长按进度走。
     */
    /** v2.3.1：手柄长按解锁已积累比例（0..1），松手后保留、下次续接。 */
    private var gamepadUnlockPct: Float = 0f

    private var gamepadUnlockElapsedMs: Long = 0L

    /** v2.3.2：本轮长按是否已满 1.5s 并发出过 requestUnlock。
     *  单独记一个标志，是因为达成后 job 必须继续活着发「满格心跳」，
     *  不能再像旧代码那样把 gamepadLongPressJob 置 null——否则松手时
     *  cancelGamepadLongPress 会认为"没在跑"，-1 发不出去，白灯只能等固件超时。 */
    private var gamepadUnlockCompleted: Boolean = false

    private fun startGamepadFaultUnlockLongPress(keyLabel: String) {
        if (gamepadLongPressJob?.isActive == true) return
        uiUnlockFeedbackState.value = "解锁需长按手柄 $keyLabel 键 1.5s，小车灯会同步显示进度..."
        gamepadUnlockCompleted = false
        gamepadLongPressJob = lifecycleScope.launch {
            val stepMs = 100L
            // v2.3.1：上次松开时已积累的进度作为起点（触屏与手柄共用同一语义）
            var elapsed = (gamepadUnlockPct * UNLOCK_LONG_PRESS_MS.toFloat()).toLong()
            // v2.3.2：达成后继续心跳（固件满格只留 800ms 超时），松手由 cancel 发 -1。
            while (isActive) {
                if (elapsed < UNLOCK_LONG_PRESS_MS) {
                    val pct = ((elapsed.toFloat() / UNLOCK_LONG_PRESS_MS) * 100f)
                        .toInt().coerceIn(1, 99)
                    network.sendUnlockProgress(pct)
                    gamepadUnlockElapsedMs = elapsed
                    delay(stepMs)
                    elapsed += stepMs
                } else if (!gamepadUnlockCompleted) {
                    network.sendUnlockProgress(100)
                    gamepadUnlockCompleted = true
                    gamepadUnlockPct = 0f
                    requestUnlock(fromGamepad = true)
                    delay(200)
                } else {
                    network.sendUnlockProgress(100)
                    delay(200)
                }
            }
        }
    }

    private fun cancelGamepadLongPress(cancelledByRelease: Boolean) {
        val wasRunning = gamepadLongPressJob?.isActive == true
        gamepadLongPressJob?.cancel()
        gamepadLongPressJob = null
        if (wasRunning) {
            // 未达成才保留进度供下次续接；已达成要清零，否则下次一按就从 100% 起步、
            // 直接跳过 1.5s 长按（旧代码这里会把完成态的 elapsed 换算成约 1.0）。
            gamepadUnlockPct = if (gamepadUnlockCompleted) 0f else
                (gamepadUnlockElapsedMs / UNLOCK_LONG_PRESS_MS.toFloat()).coerceIn(0f, 1f)
            network.sendUnlockProgress(-1)
        }
        gamepadUnlockCompleted = false
        // 注意：这里**不能**无条件清 suppressEstopTx。
        // 长按达成后 requestUnlock() 会把它置 true 并发 100ms 的解锁脉冲；用户松手
        // 必然发生在达成之后，若在此清掉，50Hz 循环会立刻恢复 FLAG_ESTOP，把刚刚
        // 解锁的会话重新锁存成 FAULT_ESTOP。抑制只由 requestUnlock 的 350ms 校验
        // 与 ARMED 的 LaunchedEffect 负责收回（见 unlockCheckJob / estopLatch 分支）。
        if (wasRunning && cancelledByRelease) {
            uiUnlockFeedbackState.value = "已取消：解锁需长按 1.5s"
        }
    }

    /** 用户主动安静锁车（座舱「锁车」按钮与手柄 B 键共用）：仅发 FLAG_USER_LOCK，不置 FLAG_ESTOP / ESTOP 锁存 */
    private fun requestUserLock() {
        cancelGamepadLongPress(cancelledByRelease = false)
        touchAxes = IntArray(4)
        touchHandbrake = false
        unlockPulseFrames = 0
        userLockPulseFrames = UNLOCK_PULSE_FRAME_COUNT
    }

    /** 与车端 MotionSafetyEngine::areInputsZero 阈值一致：|thr/str/stf|<=40, brk<=50 且手刹未按 */
    private fun areAxesCentered(axes: IntArray, handbrake: Boolean): Boolean =
        abs(axes[0]) <= 40 && axes[1] <= 50 && abs(axes[2]) <= 40 && abs(axes[3]) <= 40 && !handbrake

    /**
     * P0-1 显式解锁流程（单次触发，绝不自动连点重试）：
     * 0) 先过统一门闩 unlockGate()：遥测过期且无 ESTOP 锁存时只提示等待，绝不发 FLAG_UNLOCK_REQ；
     * 1) 检查 WS 连接与前台状态；
     * 2) 若物理手柄在线且摇杆/扳机未回中，拦截解锁并明确提示“请松开摇杆/扳机后再解锁”，防止上升沿被车端 prevUnlockBit_ 吃掉；
     * 3) 强制清零 touchAxes 与手刹，抑制 FLAG_ESTOP 发帧但保留锁存，发送 5 帧全 0 轴的 FLAG_UNLOCK_REQ 脉冲；
     * 4) 一次性延迟校验遥测是否切入 ARMED：成功才清锁存，失败立刻恢复发 ESTOP 并显示明确中文原因。
     */
    private fun requestUnlock(fromGamepad: Boolean) {
        val tel = network.telemetry.value
        if (unlockGate() == UnlockGate.WAIT_TELEMETRY) {
            uiUnlockFeedbackState.value = "等待实时遥测：暂不解锁，请确认车端在线后重试"
            return
        }
        if (!tel.connected) {
            uiUnlockFeedbackState.value = if (tel.lastAuthError == "SESSION_BUSY") {
                "解锁失败：会话被其他端占用，请确认车端锁车后点击「强制接管」"
            } else {
                "解锁失败：未连接车辆，请等待重连"
            }
            return
        }
        if (!activityStarted) {
            uiUnlockFeedbackState.value = "解锁失败：应用在后台，无控制租约"
            return
        }
        if (gamepad.axes.connected) {
            val gpAxes = gamepad.toControlAxes(activeMode)
            if (!areAxesCentered(gpAxes, gamepad.axes.handbrake)) {
                uiUnlockFeedbackState.value = "请松开摇杆/扳机后再解锁"
                return
            }
        }
        if (!hasControlLease) {
            if (leaseRevokedByGamepadDisconnect) {
                // 手柄断开撤销租约后，由用户显式点击解锁重新申请前台控制权（仍需车端零位上升沿解锁，绝不自动恢复 ARMED）
                leaseRevokedByGamepadDisconnect = false
                hasControlLease = true
                uiHasControlLeaseState.value = true
            } else {
                uiUnlockFeedbackState.value = "解锁失败：控制租约未生效"
                return
            }
        }

        // 解锁前强制清零触控输入与手刹
        touchAxes = IntArray(4)
        touchHandbrake = false
        userLockPulseFrames = 0
        // 只抑制 ESTOP 发帧，不清锁存：锁存必须等车端回读 ARMED 才清
        suppressEstopTx = true
        unlockPulseFrames = UNLOCK_PULSE_FRAME_COUNT
        uiUnlockFeedbackState.value = if (fromGamepad) "正在通过手柄解锁..." else "正在发送解锁脉冲..."

        unlockCheckJob?.cancel()
        unlockCheckJob = lifecycleScope.launch {
            delay(UNLOCK_VERIFY_DELAY_MS)
            val latest = network.telemetry.value
            if (latest.connected && !latest.telemetryStale && latest.safetyState == SafetyState.ARMED) {
                // 车端确认已解锁行驶：这才是唯一允许清锁存的地方
                suppressEstopTx = false
                if (estopLatch) {
                    estopLatch = false
                    uiEstopLatchState.value = false
                }
                uiUnlockFeedbackState.value = null
                return@launch
            }
            // 解锁未生效（含超时）：立刻恢复发 ESTOP，锁存仍在，仍需长按确认后才能重试
            suppressEstopTx = false
            val reason = when {
                !latest.connected || latest.telemetryStale -> "连接已断开或遥测过期"
                !hasControlLease -> "控制租约已失效"
                !uiInputsCenteredState.value -> "请松开摇杆/扳机后再解锁"
                latest.faultMask != 0 -> {
                    val labels = CarProtocolConfig.decodeFaults(latest.faultMask)
                    if (labels.isNotEmpty()) "车端仍锁存：${labels.joinToString(" / ")}"
                    else "车端仍处于 ${latest.safetyState.label}"
                }
                else -> "车端仍处于 ${latest.safetyState.label}（请确认输入回中后重试）"
            }
            uiUnlockFeedbackState.value = "解锁未生效：$reason"
        }
    }

    // =========================================================================
    // [P1-SAFETY-SENSITIVE] 生命周期控制租约策略（独立隔离区）
    // - onPause() 不再立刻置 hasControlLease = false，仅在顶栏提示“即将释放控制权”；
    // - onStop() 才真正释放 FLAG_CTRL_LEASE，避免系统通知/半透明弹窗误触发 FAULT_LEASE_LOST；
    // - 风险提示：半透明弹窗遮挡期间仍可能短暂持有控制权，必须经实车验证清单 A/B 两项确认；
    // - 严禁在此处叠加任何自动解锁或自动恢复 ARMED 逻辑。
    // =========================================================================
    override fun onStart() {
        super.onStart()
        activityStarted = true
        if (!leaseRevokedByGamepadDisconnect) {
            hasControlLease = true
            uiHasControlLeaseState.value = true
        }
    }

    override fun onResume() {
        super.onResume()
        uiLeasePauseWarningState.value = false
    }

    override fun onPause() {
        // [P1-SAFETY-SENSITIVE] 仅告警不立即撤销租约，防止通知横幅/系统对话框误锁车
        uiLeasePauseWarningState.value = true
        super.onPause()
    }

    override fun onStop() {
        // [P1-SAFETY-SENSITIVE] 真正退到后台（不可见）时释放 FLAG_CTRL_LEASE 防止误控
        activityStarted = false
        hasControlLease = false
        uiHasControlLeaseState.value = false
        uiLeasePauseWarningState.value = false
        super.onStop()
    }

    override fun onDestroy() {
        unlockCheckJob?.cancel()
        gamepadLongPressJob?.cancel()
        // v2.3.0: 归还会话级蜂窝租约，避免回调/网络引用泄漏（TTL 只是兜底）
        runCatching { appUpdater.closeCellularSession() }
        network.close()
        super.onDestroy()
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean =
        gamepad.onGenericMotionEvent(event) || super.onGenericMotionEvent(event)

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        gamepad.onKeyDown(keyCode, activeMode, event.repeatCount) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        gamepad.onKeyUp(keyCode) || super.onKeyUp(keyCode, event)
}
