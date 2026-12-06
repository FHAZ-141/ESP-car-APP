package com.esp32car.rc.vm

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.esp32car.rc.data.CarProfileRepository
import com.esp32car.rc.input.ActiveInputSource
import com.esp32car.rc.input.DriveAxes
import com.esp32car.rc.input.GamepadController
import com.esp32car.rc.input.InputArbiter
import com.esp32car.rc.model.AuthErrorReason
import com.esp32car.rc.model.CarProfile
import com.esp32car.rc.model.CarTelemetry
import com.esp32car.rc.model.DriveInputState
import com.esp32car.rc.model.OtaState
import com.esp32car.rc.model.SafetyState
import com.esp32car.rc.model.UpdateManifest
import com.esp32car.rc.network.CarOtaUploader
import com.esp32car.rc.network.UdpDriveClient
import com.esp32car.rc.network.WifiNetworkBinder
import com.esp32car.rc.network.WsTelemetryClient
import com.esp32car.rc.updater.AppUpdateManager
import com.esp32car.rc.updater.CachedFirmwareMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * 低频配置 / 灯光 / 风扇 / 多车 / OTA 聚合状态。
 *
 * 高频遥测走 [CarViewModel.telemetry]（10Hz）、电流历史走 [CarViewModel.currentHistory]、下载进度走
 * [CarViewModel.transferProgress]，三者互不污染；本状态只在配置发生变化时更新。
 */
data class ConfigOtaState(
    val profiles: List<CarProfile> = emptyList(),
    val activeProfile: CarProfile = CarProfile(),
    val carNetworkBound: Boolean = false,
    val lightMode: Int = 0,
    val lightBrightness: Int = 180,
    val turnSignal: Int = 0,
    val lightColorHex: String = "#00D4FF",
    val lightPattern: Int = 1, // 0=常亮, 1=呼吸, 2=流光跑马, 3=彩虹渐变
    val lightSpeed: Int = 5,   // 1..10
    val autoSyncLightWithMode: Boolean = true,
    val fanDutyPct: Int = 0,
    val latestManifest: UpdateManifest? = null,
    val cachedFirmware: CachedFirmwareMeta? = null,
    val otaState: OtaState = OtaState.IDLE,
    val updateStatus: String = "就绪（GitHub Releases 多镜像回退）",
    val statusBanner: String = "未连接小车热点 (192.168.4.1)",
    val sessionBusyReason: String? = null,
    val otaKeyReady: Boolean = false,
    val activeInputSource: ActiveInputSource = ActiveInputSource.NONE
)

/**
 * 兼容旧版 Compose UI 的聚合状态；T6 新 UI 使用上面四条独立 StateFlow，无需读取本类。
 */
data class UiState(
    val carIp: String = "192.168.4.1",
    val pin: String = "",
    val statusBanner: String = "未连接 — 请先连入小车热点 ESP32-RC-Car",
    val telemetry: CarTelemetry = CarTelemetry(),
    val driveInput: DriveInputState = DriveInputState(ctrlLease = false),
    val lightMode: Int = 0,
    val lightBrightness: Int = 180,
    val turnSignal: Int = 0,
    val lightColorHex: String = "#00D4FF",
    val lightPattern: Int = 1, // 0=常亮, 1=呼吸, 2=流光跑马, 3=彩虹渐变
    val lightSpeed: Int = 5,   // 1..10
    val autoSyncLightWithMode: Boolean = true,
    val fanDutyPct: Int = 0,
    val useLanSource: Boolean = false,
    val githubManifestUrl: String = "",
    val mirrorPrefix: String = "https://ghfast.top/",
    val useMirror: Boolean = true,
    val lanManifestUrl: String = "http://192.168.31.100:8080/manifest.json",
    val latestManifest: UpdateManifest? = null,
    val cachedFirmware: CachedFirmwareMeta? = null,
    val downloadedApk: File? = null,
    val transferProgress: Float = 0f,
    val updateStatus: String = "就绪（GitHub Releases 多镜像回退）",
    val otaBusy: Boolean = false
)

class CarViewModel(app: Application) : AndroidViewModel(app) {

    companion object {
        /** CurrentSparkline 使用的最近 INA226 电流采样数。 */
        const val CURRENT_HISTORY_SIZE = 44
        private const val UDP_PERIOD_MS = 20L        // 50 Hz
        private const val BACKGROUND_ZERO_FRAMES = 3
        private const val OTA_TOKEN_TIMEOUT_MS = 15_000L
        private const val UNLOCK_FALLING_EDGE_DELAY_MS = 150L
        private const val HANDBRAKE_PULSE_MS = 160L
    }

    // ---- 公开状态流（T6 UI 契约）-------------------------------------------------

    private val _telemetry = MutableStateFlow(CarTelemetry())
    val telemetry: StateFlow<CarTelemetry> = _telemetry.asStateFlow()

    private val _currentHistory = MutableStateFlow<List<Float>>(emptyList())
    val currentHistory: StateFlow<List<Float>> = _currentHistory.asStateFlow()

    private val _driveConfig = MutableStateFlow(DriveInputState(ctrlLease = false))
    val driveConfig: StateFlow<DriveInputState> = _driveConfig.asStateFlow()

    private val _configOta = MutableStateFlow(ConfigOtaState())
    val configOta: StateFlow<ConfigOtaState> = _configOta.asStateFlow()

    private val _transferProgress = MutableStateFlow(0f)
    val transferProgress: StateFlow<Float> = _transferProgress.asStateFlow()

    /** 旧版 UI 兼容聚合流；新 UI 不要使用。 */
    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    // ---- 基础设施 ---------------------------------------------------------------

    private val profileRepo = CarProfileRepository(app)

    /** 方案 A：仅车端控车通道做 Socket 级绑定；外网更新通道始终走默认路由。 */
    private val wifiNetwork = WifiNetworkBinder(app)
    val vpnActive: StateFlow<Boolean> = wifiNetwork.vpnActive
    private val udpClient = UdpDriveClient(wifiNetwork = wifiNetwork)
    private val otaUploader = CarOtaUploader(wifiNetwork.carSocketFactory())
    private val updateManager = AppUpdateManager(app)

    val arbiter = InputArbiter()

    @Volatile private var appInForeground = true
    @Volatile private var userDisconnected = false
    @Volatile private var autoConnectSuppressedByAuth = false
    private val pendingOtaPush = AtomicBoolean(false)

    private var udpLoopJob: Job? = null
    private var backgroundZeroJob: Job? = null
    private var unlockPulseJob: Job? = null
    private var handbrakePulseJob: Job? = null
    private var otaTimeoutJob: Job? = null
    private var autoConnectJob: Job? = null

    private val historyLock = Any()
    private val currentSamples = ArrayDeque<Float>()

    /** 触控摇杆原始值只放在普通字段：绝不通过 StateFlow 触发 Compose 重组。 */
    @Volatile private var touchLeftX = 0f
    @Volatile private var touchLeftY = 0f
    @Volatile private var touchRightX = 0f
    @Volatile private var touchRightY = 0f

    @Volatile private var legacyDownloadedApk: File? = null
    @Volatile private var legacyOtaBusy = false

    private val wsClient: WsTelemetryClient = WsTelemetryClient(
        onAuthOk = { sid, key ->
            udpClient.sessionId = sid
            udpClient.sessionKey = key
            _configOta.update {
                it.copy(
                    sessionBusyReason = null,
                    otaKeyReady = wsClient.lastOtaKeyReady
                )
            }
            if (appInForeground) startUdp50HzLoop()
            syncLightIfAuto()
        },
        onTelemetry = { tel ->
            _telemetry.value = tel
            synchronized(historyLock) {
                currentSamples.addLast(tel.currA)
                while (currentSamples.size > CURRENT_HISTORY_SIZE) currentSamples.removeFirst()
                _currentHistory.value = currentSamples.toList()
            }
        },
        onOtaToken = { token ->
            if (pendingOtaPush.compareAndSet(true, false)) {
                otaTimeoutJob?.cancel()
                if (token.isBlank()) {
                    failOta("车端返回空 OTA Token")
                } else {
                    patchConfigOta {
                        it.copy(
                            otaState = OtaState.TOKEN_RECEIVED,
                            updateStatus = "已获取一次性 OTA Token，准备推送固件..."
                        )
                    }
                    executeCarOtaUpload(token)
                }
            }
        },
        onStatusMsg = { msg -> banner(msg) },
        onAuthError = { reason, raw ->
            if (reason == AuthErrorReason.BAD_PIN || reason == AuthErrorReason.LOCKED_OUT) {
                autoConnectSuppressedByAuth = true
                autoConnectJob?.cancel()
            }
            if (reason == AuthErrorReason.SESSION_BUSY) {
                _configOta.update {
                    it.copy(sessionBusyReason = "车辆会话已被其它客户端占用（${raw.ifBlank { reason.name }}）")
                }
                banner("会话繁忙：对方客户端仍占用车辆；请让对方锁车，或点击强制接管")
            } else {
                _configOta.update { it.copy(sessionBusyReason = null) }
                banner("认证失败：${reason.name}")
            }
        },
        onOtaError = { reason -> failOta("车端拒绝：$reason") },
        onAck = { _ -> Unit }, // ACK 仅用于调试，不推进安全状态机
        onDisconnected = { reason ->
            // 断链一律视为 OTA 流程失败，并撤销控制租约（安全红线）。
            pendingOtaPush.set(false)
            otaTimeoutJob?.cancel()
            _configOta.update { it.copy(otaState = OtaState.FAILED) }
            dropLease("WS 断链（$reason）：控制租约已撤销，OTA 状态复位为失败")
            _telemetry.update { it.copy(connected = false) }
        }
    )

    val gamepad: GamepadController = GamepadController(
        onEstop = { triggerEstop() },
        onToggleMode = { cycleModeCompat() },
        onStepGear = { delta -> setGear(_driveConfig.value.gear + delta) },
        onStepTsm = { delta -> setTsmGain(_driveConfig.value.tsmGain + delta) },
        onTriggerMacro = { id -> triggerMacro(id) },
        onHandbrake = { down -> patchDrive { it.copy(handbrake = down) } },
        onAxisUpdate = { deviceId, th, br, st, sf ->
            if (deviceId == GamepadController.KEYBOARD_DEVICE_ID) {
                arbiter.submitKeyboardAxes(th, br, st, sf)
            } else {
                arbiter.submitGamepadAxes(
                    deviceId,
                    gamepad.activeDeviceDescriptor,
                    th, br, st, sf
                )
            }
            syncActiveInputSource()
        },
        onUnlock = { requestUnlock() },
        onLeaseRevoke = { deviceId -> onGamepadLeaseRevoked(deviceId) }
    )

    init {
        val selected = profileRepo.migrateLegacy()
        _configOta.value = ConfigOtaState(
            profiles = profileRepo.getProfiles(),
            activeProfile = selected,
            cachedFirmware = updateManager.loadCachedFirmware()
        )
        wifiNetwork.setCarIp(selected.carIp)
        otaUploader.updateCarSocketFactory(wifiNetwork.carSocketFactory())

        viewModelScope.launch {
            wifiNetwork.carNetworkAvailable.collect { bound ->
                patchConfigOta { it.copy(carNetworkBound = bound) }
                if (!bound) {
                    // 热点断开后复位手动断开标记，待下次热点重连时可自动连接。
                    userDisconnected = false
                    autoConnectJob?.cancel()
                } else {
                    scheduleAutoConnectIfReady(bound = true)
                }
            }
        }

        // 旧版 UI 兼容投影：低频聚合，不参与驾驶控制。
        viewModelScope.launch {
            combine(_telemetry, _driveConfig, _configOta, _transferProgress) { tel, drv, coa, prog ->
                UiState(
                    carIp = coa.activeProfile.carIp,
                    pin = coa.activeProfile.pin,
                    statusBanner = coa.statusBanner,
                    telemetry = tel,
                    driveInput = drv,
                    lightMode = coa.lightMode,
                    lightBrightness = coa.lightBrightness,
                    turnSignal = coa.turnSignal,
                    fanDutyPct = coa.fanDutyPct,
                    useLanSource = coa.activeProfile.useLanSource,
                    githubManifestUrl = coa.activeProfile.ghManifestUrl,
                    mirrorPrefix = coa.activeProfile.mirrorPrefix,
                    useMirror = coa.activeProfile.useMirror,
                    lanManifestUrl = coa.activeProfile.lanManifestUrl,
                    latestManifest = coa.latestManifest,
                    cachedFirmware = coa.cachedFirmware,
                    downloadedApk = legacyDownloadedApk,
                    transferProgress = prog,
                    updateStatus = coa.updateStatus,
                    otaBusy = legacyOtaBusy
                )
            }.collect { _ui.value = it }
        }
    }

    // ---- 连接 / 会话 -------------------------------------------------------------

    /**
     * 连接小车：同步完成路由切换、UDP 重开与 WS 鉴权，并把当前 IP / PIN 落盘到选中的车辆档案。
     * 租约永不在此处自动置位，仍需用户显式零位解锁。
     */
    fun connectCar(
        ip: String = _configOta.value.activeProfile.carIp,
        pin: String = _configOta.value.activeProfile.pin,
        force: Boolean = false
    ) {
        userDisconnected = false
        autoConnectSuppressedByAuth = false
        autoConnectJob?.cancel()
        val effectivePin = pin.ifBlank { WsTelemetryClient.DEFAULT_PIN }
        wifiNetwork.setCarIp(ip)
        wifiNetwork.refresh()
        // UdpDriveClient 内部在新建 DatagramSocket 后立即调用 wifiNetwork.bindUdpSocket。
        udpClient.open(ip, 4210)
        otaUploader.updateCarSocketFactory(wifiNetwork.carSocketFactory())

        val saved = _configOta.value.activeProfile.copy(carIp = ip, pin = effectivePin)
        profileRepo.setSelectedProfile(saved)
        _configOta.update {
            it.copy(
                activeProfile = saved,
                profiles = profileRepo.getProfiles(),
                sessionBusyReason = null
            )
        }
        _telemetry.update { it.copy(connected = false) }
        val carFactory = wifiNetwork.carSocketFactory()
        if (wifiNetwork.carNetwork == null) {
            banner("未识别到车端 Wi-Fi（当前可能走 5G 路由），尝试连接 ws://$ip:${WsTelemetryClient.WS_PORT} ...")
        } else {
            banner("已绑定车端 Wi-Fi，正在连接 ws://$ip:${WsTelemetryClient.WS_PORT} ...")
        }
        wsClient.connect(ip, effectivePin, force, carFactory)
    }

    private fun scheduleAutoConnectIfReady(bound: Boolean = wifiNetwork.carNetworkAvailable.value) {
        if (!bound || !appInForeground || wsClient.isConnected || _telemetry.value.connected ||
            userDisconnected || autoConnectSuppressedByAuth || _configOta.value.sessionBusyReason != null
        ) {
            return
        }
        autoConnectJob?.cancel()
        autoConnectJob = viewModelScope.launch {
            delay(400L)
            if (!wifiNetwork.carNetworkAvailable.value || !appInForeground || wsClient.isConnected ||
                _telemetry.value.connected || userDisconnected || autoConnectSuppressedByAuth ||
                _configOta.value.sessionBusyReason != null
            ) {
                return@launch
            }
            val p = _configOta.value.activeProfile
            val effectivePin = p.pin.ifBlank { WsTelemetryClient.DEFAULT_PIN }
            connectCar(ip = p.carIp, pin = effectivePin)
        }
    }

    fun disconnectCar() {
        userDisconnected = true
        autoConnectJob?.cancel()
        udpLoopJob?.cancel()
        udpLoopJob = null
        backgroundZeroJob?.cancel()
        unlockPulseJob?.cancel()
        handbrakePulseJob?.cancel()
        otaTimeoutJob?.cancel()
        autoConnectJob?.cancel()
        pendingOtaPush.set(false)
        udpClient.close()
        wsClient.disconnect()
        arbiter.resetAll()
        syncActiveInputSource()
        patchDrive {
            it.copy(
                throttle = 0, brake = 0, steer = 0, strafe = 0,
                handbrake = false, unlockReq = false, estop = false, ctrlLease = false
            )
        }
        _telemetry.update { it.copy(connected = false) }
        banner("已主动断开连接")
    }

    /** 清除“会话被占用”提示，不发送任何强制接管指令。 */
    fun dismissSessionBusy() {
        patchConfigOta { it.copy(sessionBusyReason = null) }
    }

    /**
     * 强制接管会话：只有车端处于 LOCKED / FAULT_LATCHED 或尚未连接时才发送 force=true。
     * 对方仍在驾驶（ARMED / SOFT_BRAKE）时拒绝接管，提示先让对方锁车。
     */
    fun forceTakeoverSession() {
        val tel = _telemetry.value
        if (tel.connected && tel.state != SafetyState.LOCKED && tel.state != SafetyState.FAULT_LATCHED) {
            banner("对方仍在驾驶中（${tel.state.label}）：请先让对方急停并锁车，再强制接管")
            return
        }
        val p = _configOta.value.activeProfile
        patchConfigOta { it.copy(sessionBusyReason = null) }
        connectCar(p.carIp, p.pin, force = true)
    }

    // ---- 多车档案 ---------------------------------------------------------------

    fun selectCarProfile(profileId: String) {
        if (_telemetry.value.connected || udpClient.isOpen) disconnectCar()
        profileRepo.selectProfile(profileId)
        val p = profileRepo.getSelectedProfile()
        wifiNetwork.setCarIp(p.carIp)
        otaUploader.updateCarSocketFactory(wifiNetwork.carSocketFactory())
        _configOta.update {
            it.copy(
                profiles = profileRepo.getProfiles(),
                activeProfile = p,
                sessionBusyReason = null
            )
        }
        banner("已切换车辆：${p.name} (${p.carIp})，请重新连接并零位解锁")
    }

    fun saveCarProfile(profile: CarProfile) {
        profileRepo.setSelectedProfile(profile)
        val p = profileRepo.getSelectedProfile()
        _configOta.update {
            it.copy(profiles = profileRepo.getProfiles(), activeProfile = p)
        }
        banner("已保存车辆档案：${p.name}")
    }

    // ---- 触控输入：只写 InputArbiter，绝不更新 Compose State --------------------

    private data class Axes4(val throttle: Int, val brake: Int, val steer: Int, val strafe: Int)

    fun submitTouchLeft(x: Float, y: Float) {
        touchLeftX = x.coerceIn(-1f, 1f)
        touchLeftY = y.coerceIn(-1f, 1f)
        pushTouchAxes()
    }

    fun submitTouchRight(x: Float, y: Float) {
        touchRightX = x.coerceIn(-1f, 1f)
        touchRightY = y.coerceIn(-1f, 1f)
        pushTouchAxes()
    }

    fun releaseTouchSticks() {
        touchLeftX = 0f
        touchLeftY = 0f
        touchRightX = 0f
        touchRightY = 0f
        pushTouchAxes()
    }

    private fun pushTouchAxes() {
        val profile = _driveConfig.value.profile
        val lx = touchLeftX
        val ly = touchLeftY
        val rx = touchRightX
        val ry = touchRightY
        val axes = if (profile == 0) {
            // 麦轮：SpatialJoystick 向上为 +1f，左摇杆前后=油门 / 左右=横移，右摇杆水平=原地自转（steer 正数为左）。
            Axes4(
                throttle = (ly * 1000f).roundToInt(),
                brake = 0,
                steer = (-rx * 1000f).roundToInt(),
                strafe = (lx * 1000f).roundToInt()
            )
        } else {
            // 漂移：SpatialJoystick 向上为 +1f，左摇杆水平=转向，右摇杆垂直上=油门 / 下=刹车。
            Axes4(
                throttle = if (ry > 0f) (ry * 1000f).roundToInt() else 0,
                brake = if (ry < 0f) (-ry * 1000f).roundToInt() else 0,
                steer = (-lx * 1000f).roundToInt(),
                strafe = 0
            )
        }
        arbiter.submitTouchAxes(axes.throttle, axes.brake, axes.steer, axes.strafe)
        syncActiveInputSource()
    }

    /** 只有活跃输入源发生变化才写低频状态，普通轴事件不会触发重组。 */
    private fun syncActiveInputSource() {
        val src = arbiter.activeSource
        if (_configOta.value.activeInputSource != src) {
            patchConfigOta { it.copy(activeInputSource = src) }
        }
    }

    // ---- 安全状态机 -------------------------------------------------------------

    /** 零输入检查 + 4 步上升沿解锁脉冲。 */
    fun requestUnlock() {
        if (!appInForeground) return
        val a = arbiter.currentAxes
        if (a.throttle != 0 || a.brake != 0 || a.steer != 0 || a.strafe != 0) {
            banner("解锁被拒：请先将油门 / 刹车 / 转向摇杆归零")
            return
        }
        unlockPulseJob?.cancel()
        unlockPulseJob = viewModelScope.launch {
            // 1) 清急停与旧脉冲，保证干净的低电平起点
            patchDrive { it.copy(estop = false, unlockReq = false, ctrlLease = false) }
            delay(40L)
            // 2) 置控制租约，unlockReq 仍为低
            patchDrive { it.copy(estop = false, unlockReq = false, ctrlLease = true) }
            delay(40L)
            // 3) 上升沿
            patchDrive { it.copy(estop = false, unlockReq = true, ctrlLease = true) }
            banner("已发送零位解锁上升沿脉冲（等待车端确认 Q1 吸合）")
            delay(UNLOCK_FALLING_EDGE_DELAY_MS)
            // 4) 下降沿，保留租约
            patchDrive { it.copy(unlockReq = false) }
        }
    }

    /** 最高优先级急停：切断 Q1、置故障锁存并全量复位仲裁器。 */
    fun triggerEstop() {
        unlockPulseJob?.cancel()
        handbrakePulseJob?.cancel()
        arbiter.resetAll()
        syncActiveInputSource()
        patchDrive {
            it.copy(
                estop = true,
                unlockReq = false,
                ctrlLease = false,
                handbrake = false,
                throttle = 0, brake = 0, steer = 0, strafe = 0
            )
        }
        banner("急停已触发：Q1 动力切断，所有通道归零")
    }

    /** 手刹 160ms 自动释放脉冲。 */
    fun triggerHandbrakePulse() {
        handbrakePulseJob?.cancel()
        patchDrive { it.copy(handbrake = true) }
        handbrakePulseJob = viewModelScope.launch {
            delay(HANDBRAKE_PULSE_MS)
            patchDrive { it.copy(handbrake = false) }
        }
    }

    /** 轮胎 / 底盘类型切换：仅 LOCKED / FAULT_LATCHED 允许，运行中拒绝。 */
    fun setTireProfile(profile: Int) {
        val state = _telemetry.value.state
        if (state != SafetyState.LOCKED && state != SafetyState.FAULT_LATCHED) {
            banner("安全拦截：车辆处于 ${state.label}，运行中禁止切换轮胎配置，请先急停锁车")
            return
        }
        val p = profile.coerceIn(0, 1)
        val defaultMode = if (p == 0) 1 else 3
        gamepad.setProfileAndMode(p, defaultMode)
        arbiter.resetAll()
        syncActiveInputSource()
        patchDrive {
            it.copy(
                profile = p,
                mode = defaultMode,
                throttle = 0, brake = 0, steer = 0, strafe = 0
            )
        }
        val typeName = if (p == 0) "麦轮" else "漂移"
        banner("已切换车型：$typeName（仅锁车状态允许）")
        syncLightIfAuto()
    }

    fun setDriveMode(mode: Int) {
        val m = mode.coerceIn(1, 3)
        patchDrive { it.copy(mode = m) }
        gamepad.setProfileAndMode(_driveConfig.value.profile, m)
        syncLightIfAuto()
    }

    fun setGear(gear: Int) {
        patchDrive { it.copy(gear = gear.coerceIn(1, 4)) }
    }

    fun cyclePivotCenter() {
        patchDrive { it.copy(pivotCenter = (it.pivotCenter + 1) % 3) }
    }

    fun setTsmGain(gain: Int) {
        patchDrive { it.copy(tsmGain = gain.coerceIn(0, 100)) }
    }

    fun triggerMacro(macroId: Int) {
        val id = macroId.coerceIn(0, 15)
        patchDrive { it.copy(macroId = id, macroSeq = (it.macroSeq + 1) and 0x0F) }
    }

    // ---- 灯光 / 风扇 / 蜂鸣器 / 标定 -------------------------------------------

    fun setAutoSyncLightWithMode(enabled: Boolean) {
        patchConfigOta { it.copy(autoSyncLightWithMode = enabled) }
        if (enabled) syncLightIfAuto()
    }

    private fun recommendedLightModeFor(profile: Int, mode: Int, headless: Boolean): Int = when {
        profile == 0 && headless -> 5
        profile == 0 -> 0
        mode == 2 -> 1
        else -> 2
    }

    private fun syncLightIfAuto() {
        val coa = _configOta.value
        if (!coa.autoSyncLightWithMode) return
        val drv = _driveConfig.value
        val rec = recommendedLightModeFor(drv.profile, drv.mode, drv.headless)
        if (coa.lightMode != rec || wsClient.isConnected) {
            setLight(mode = rec, disableAutoSync = false)
        }
    }

    fun setLight(
        mode: Int = _configOta.value.lightMode,
        brightness: Int = _configOta.value.lightBrightness,
        turn: Int = _configOta.value.turnSignal,
        color: String = _configOta.value.lightColorHex,
        pattern: Int = _configOta.value.lightPattern,
        speed: Int = _configOta.value.lightSpeed,
        disableAutoSync: Boolean = false
    ) {
        // v3.0：mode=0..7 / bright=0..255 / turn=0..3（0关闭、1左、2右、3双闪）/ color=#RRGGBB / pattern=0..3 / speed=1..10。
        val m = mode.coerceIn(0, 7)
        val bright = brightness.coerceIn(0, 255)
        val t = turn.coerceIn(0, 3)
        val hexBody = color.trim().removePrefix("#").uppercase()
        val c = if (hexBody.length == 6 && hexBody.all { it in '0'..'9' || it in 'A'..'F' }) {
            "#$hexBody"
        } else {
            _configOta.value.lightColorHex
        }
        val pat = pattern.coerceIn(0, 3)
        val spd = speed.coerceIn(1, 10)
        patchConfigOta {
            it.copy(
                lightMode = m,
                lightBrightness = bright,
                turnSignal = t,
                lightColorHex = c,
                lightPattern = pat,
                lightSpeed = spd,
                autoSyncLightWithMode = if (disableAutoSync) false else it.autoSyncLightWithMode
            )
        }
        wsClient.sendLight(m, bright, t, c, pat, spd)
    }

    /** 旧版 UI 使用的 `setLight(bright = ...)` 兼容重载；新 UI 请使用上面的三参数方法。 */
    fun setLight(bright: Int, legacyUnused: Boolean = false) {
        setLight(_configOta.value.lightMode, bright, _configOta.value.turnSignal)
    }

    fun setFanDuty(dutyPct: Int) {
        val duty = dutyPct.coerceIn(0, 100)
        patchConfigOta { it.copy(fanDutyPct = duty) }
        wsClient.sendFan(duty)
    }

    fun playHaruhikage() {
        wsClient.sendBuzzerSong()
        banner("正在演奏《春日影》蜂鸣器彩蛋...")
    }

    fun playHorn() {
        wsClient.sendBuzzerBeep(1400, 120)
    }

    fun playWarnBeep() {
        wsClient.sendBuzzerWarn()
    }

    fun requestGyroCal() {
        wsClient.sendGyroCal()
        banner("已排队陀螺仪零偏校准（请保持车辆静止且 Q1 锁定）")
    }

    fun updateCarCredentials(newPin: String, newApPass: String) {
        wsClient.sendSetCred(newPin, newApPass)
        if (newPin.length >= 6) {
            val updated = _configOta.value.activeProfile.copy(pin = newPin)
            profileRepo.setSelectedProfile(updated)
            _configOta.update {
                it.copy(activeProfile = updated, profiles = profileRepo.getProfiles())
            }
        }
        banner("已下发新的 PIN / 热点密码，车端生效后请重新连接")
    }

    // ---- 更新与车端 OTA ---------------------------------------------------------

    /**
     * 更新下载源配置。参数顺序为 (useLan, ghUrl, useMirror, mirrorPrefix, lanUrl)。
     */
    fun updateSourceConfig(
        useLan: Boolean,
        ghUrl: String,
        useMirror: Boolean,
        mirrorPrefix: String,
        lanUrl: String
    ) {
        val updated = _configOta.value.activeProfile.copy(
            useLanSource = useLan,
            ghManifestUrl = ghUrl,
            useMirror = useMirror,
            mirrorPrefix = mirrorPrefix,
            lanManifestUrl = lanUrl
        )
        profileRepo.setSelectedProfile(updated)
        _configOta.update {
            it.copy(activeProfile = updated, profiles = profileRepo.getProfiles())
        }
        // 外网源配置变更不需要重绑网卡：更新下载始终走默认路由。
    }

    /** 旧版 UI 的参数顺序 (useLan, ghUrl, mirrorPrefix, useMirror, lanUrl) 兼容重载。 */
    fun updateSourceConfig(
        useLan: Boolean,
        ghUrl: String,
        mirrorPrefix: String,
        useMirror: Boolean,
        lanUrl: String
    ) = updateSourceConfig(useLan, ghUrl, useMirror, mirrorPrefix, lanUrl)

    fun checkUpdates() {
        val st = _configOta.value
        val p = st.activeProfile
        val url = if (p.useLanSource) p.lanManifestUrl else p.ghManifestUrl
        if (url.isBlank() || url.contains("YOUR_USER")) {
            patchConfigOta { it.copy(updateStatus = "请先填写真实的 GitHub Releases 或局域网 manifest.json 地址") }
            return
        }
        patchConfigOta { it.copy(updateStatus = "正在拉取更新清单...") }
        viewModelScope.launch {
            // 默认 OkHttpClient：连着无外网小车热点时系统自动走 5G 蜂窝。
            val res = updateManager.fetchManifest(
                url,
                useMirror = !p.useLanSource && p.useMirror,
                mirrorPrefix = p.mirrorPrefix
            )
            res.onSuccess { m ->
                patchConfigOta {
                    it.copy(
                        latestManifest = m,
                        updateStatus = "发现清单：App v${m.appVersionName} | 车端固件 v${m.fwVersion} (Code ${m.fwVersionCode})"
                    )
                }
            }.onFailure { e ->
                patchConfigOta { it.copy(updateStatus = "检查更新失败: ${e.message}") }
            }
        }
    }

    fun downloadAndInstallApk() {
        val st = _configOta.value
        val m = st.latestManifest ?: return
        val p = st.activeProfile
        viewModelScope.launch {
            patchConfigOta { it.copy(updateStatus = "正在下载并校验 APK SHA-256...") }
            _transferProgress.value = 0f
            val res = updateManager.downloadAndVerifyApk(
                m,
                useMirror = !p.useLanSource && p.useMirror,
                mirrorPrefix = p.mirrorPrefix,
                onProgress = { prog -> _transferProgress.value = prog }
            )
            res.onSuccess { file ->
                legacyDownloadedApk = file
                val hint = updateManager.launchApkInstaller(file)
                _ui.update { it.copy(downloadedApk = file) }
                _transferProgress.value = 1f
                patchConfigOta { it.copy(updateStatus = hint) }
            }.onFailure { e ->
                patchConfigOta { it.copy(updateStatus = "APK 更新失败: ${e.message}") }
            }
        }
    }

    fun downloadFirmwareToCache() {
        val st = _configOta.value
        val m = st.latestManifest ?: return
        val p = st.activeProfile
        viewModelScope.launch {
            patchConfigOta { it.copy(updateStatus = "正在下载并缓存车端固件...") }
            _transferProgress.value = 0f
            val res = updateManager.cacheFirmwareForOfflineOta(
                m,
                useMirror = !p.useLanSource && p.useMirror,
                mirrorPrefix = p.mirrorPrefix,
                onProgress = { prog -> _transferProgress.value = prog }
            )
            res.onSuccess { cached ->
                _transferProgress.value = 1f
                patchConfigOta {
                    it.copy(
                        cachedFirmware = cached,
                        updateStatus = "已缓存固件 v${cached.fwVersion} (${cached.fwSize} B)，切回小车热点后即可一键刷入"
                    )
                }
            }.onFailure { e ->
                patchConfigOta { it.copy(updateStatus = "固件缓存失败: ${e.message}") }
            }
        }
    }

    /** 申请一次性 OTA Token；15 秒内未收到 Token 则复位为 FAILED。 */
    fun startCarWirelessOta() {
        if (!_telemetry.value.connected || !wsClient.isConnected) {
            patchConfigOta { it.copy(updateStatus = "请先连入小车并完成 PIN 认证后再刷写") }
            return
        }
        val st = _configOta.value
        if (st.cachedFirmware == null) {
            patchConfigOta { it.copy(updateStatus = "本地无缓存固件，请先在有网 / 局域网下缓存固件") }
            return
        }
        val state = _telemetry.value.state
        if (state != SafetyState.LOCKED && state != SafetyState.FAULT_LATCHED) {
            patchConfigOta { it.copy(updateStatus = "安全联锁：请先急停 / 锁定断开 Q1 后再刷机") }
            return
        }
        if (!pendingOtaPush.compareAndSet(false, true)) {
            patchConfigOta { it.copy(updateStatus = "已有 OTA 流程在进行中，请稍候") }
            return
        }
        legacyOtaBusy = true
        _ui.update { it.copy(otaBusy = true) }
        _transferProgress.value = 0f
        patchConfigOta {
            it.copy(
                otaState = OtaState.REQ_TOKEN,
                updateStatus = "正在向小车申请一次性 OTA Token..."
            )
        }
        otaTimeoutJob?.cancel()
        otaTimeoutJob = viewModelScope.launch {
            delay(OTA_TOKEN_TIMEOUT_MS)
            if (pendingOtaPush.get()) {
                pendingOtaPush.set(false)
                patchConfigOta {
                    it.copy(
                        otaState = OtaState.FAILED,
                        updateStatus = "OTA Token 15 秒超时：小车未返回令牌"
                    )
                }
                clearLegacyOtaBusy()
                banner("OTA 失败：Token 15 秒超时，请重试")
            }
        }
        wsClient.sendReqOta()
    }

    private fun executeCarOtaUpload(token: String) {
        val st = _configOta.value
        val cached = st.cachedFirmware ?: run {
            failOta("本地无缓存固件")
            return
        }
        val carIp = st.activeProfile.carIp
        viewModelScope.launch {
            patchConfigOta {
                it.copy(
                    otaState = OtaState.UPLOADING,
                    updateStatus = "已获取一次性 Token，正在绑定车端 Wi-Fi 并推送固件至备用分区..."
                )
            }
            // 推车前强制刷新并绑定车端 Wi-Fi Socket，确保 5G 下载固件后推车严格走车端 Wi-Fi。
            wifiNetwork.refresh()
            otaUploader.updateCarSocketFactory(wifiNetwork.carSocketFactory())
            val res = otaUploader.uploadFirmware(carIp, token, cached) { prog ->
                _transferProgress.value = prog
            }
            res.onSuccess { msg ->
                _transferProgress.value = 1f
                clearLegacyOtaBusy()
                patchConfigOta { it.copy(otaState = OtaState.DONE, updateStatus = msg) }
                banner(msg)
            }.onFailure { e ->
                failOta("推送失败：${e.message}")
            }
        }
    }

    /** onOtaError / Token 超时 / WS 断链统一收口到 OtaState.FAILED。 */
    private fun failOta(reason: String) {
        pendingOtaPush.set(false)
        otaTimeoutJob?.cancel()
        clearLegacyOtaBusy()
        patchConfigOta {
            it.copy(otaState = OtaState.FAILED, updateStatus = "车端 OTA 失败: $reason")
        }
    }

    private fun clearLegacyOtaBusy() {
        legacyOtaBusy = false
        _ui.update { it.copy(otaBusy = false) }
    }

    // ---- 前后台与手柄生命周期 ---------------------------------------------------

    /**
     * 退后台：发 3 帧无租约零帧，随后停止 50Hz 循环，绝不在后台空跑。
     */
    fun onAppBackgrounded() {
        if (!appInForeground) return
        appInForeground = false
        unlockPulseJob?.cancel()
        handbrakePulseJob?.cancel()
        arbiter.resetAll()
        syncActiveInputSource()
        patchDrive {
            it.copy(
                throttle = 0, brake = 0, steer = 0, strafe = 0,
                handbrake = false, unlockReq = false, estop = false, ctrlLease = false
            )
        }
        banner("应用退至后台：已发送无租约零帧并停止 50Hz 循环，返回后请重新零位解锁")
        backgroundZeroJob?.cancel()
        backgroundZeroJob = viewModelScope.launch(Dispatchers.IO) {
            // 先停 50Hz 循环，保证最后发出的 3 帧一定是无租约零帧。
            udpLoopJob?.cancel()
            udpLoopJob = null
            val zeroFrame = _driveConfig.value.copy(
                throttle = 0, brake = 0, steer = 0, strafe = 0,
                handbrake = false, unlockReq = false, estop = false, ctrlLease = false
            )
            repeat(BACKGROUND_ZERO_FRAMES) {
                if (!isActive) return@launch
                udpClient.sendFrame(zeroFrame)
                delay(UDP_PERIOD_MS)
            }
            // 若期间已回到前台，新的循环由 onAppForegrounded() 启动，不要误取消它。
            if (!appInForeground) {
                udpLoopJob?.cancel()
                udpLoopJob = null
            }
        }
    }

    /**
     * 回前台：重启 50Hz 循环，但绝不自动恢复 ctrlLease。
     */
    fun onAppForegrounded() {
        val wasBackground = !appInForeground
        appInForeground = true
        if (wasBackground) userDisconnected = false
        wifiNetwork.refresh()
        if (wsClient.isConnected && udpClient.isOpen) startUdp50HzLoop()
        if (wasBackground) banner("已回到前台：控制租约未自动恢复，请确认零位后手动解锁")
        scheduleAutoConnectIfReady()
    }

    /** InputManager.InputDeviceListener：手柄移除后立即撤租约。 */
    fun onGamepadRemoved(deviceId: Int) {
        gamepad.onDeviceDisconnected(deviceId)
        arbiter.releaseGamepad(deviceId)
        syncActiveInputSource()
    }

    private fun onGamepadLeaseRevoked(deviceId: Int) {
        arbiter.releaseGamepad(deviceId)
        dropLease("物理手柄已断开（deviceId=$deviceId）：已清零输入并撤销控制租约，请重连后重新零位解锁")
    }

    /** 失去连接 / 死手 / 手柄断开时统一撤租约归零。 */
    private fun dropLease(reason: String) {
        unlockPulseJob?.cancel()
        handbrakePulseJob?.cancel()
        arbiter.resetAll()
        syncActiveInputSource()
        patchDrive {
            it.copy(
                throttle = 0, brake = 0, steer = 0, strafe = 0,
                handbrake = false, unlockReq = false, ctrlLease = false
            )
        }
        banner(reason)
    }

    // ---- 50Hz UDP 循环 ----------------------------------------------------------

    private fun startUdp50HzLoop() {
        if (!appInForeground) return
        udpLoopJob?.cancel()
        udpLoopJob = viewModelScope.launch(Dispatchers.IO) {
            var gamepadCheckDiv = 0
            while (isActive && appInForeground) {
                val cfg = _driveConfig.value
                val now = SystemClock.elapsedRealtime()
                val source = arbiter.activeSource
                // 无锁读取轴量：不分配任何 Compose 状态。
                val axes = arbiter.currentAxes
                var gamepadLost = false
                if (source == ActiveInputSource.GAMEPAD && axes.hasDrive()) {
                    if (gamepadCheckDiv == 0) {
                        if (gamepad.isActiveDeviceStillConnected()) {
                            arbiter.refreshGamepadWatchdog(now)
                        } else {
                            gamepadLost = true
                        }
                    }
                    gamepadCheckDiv = (gamepadCheckDiv + 1) % 20 // 每 400ms 复核一次物理手柄在线状态
                } else {
                    gamepadCheckDiv = 0
                }
                val expired = arbiter.isWatchdogExpired(now)
                // 仅当存在「非零驾驶轴」且超过安全时限未刷新（或手柄失联）时才触发死手保护；正常松手全零待机绝不撤租约。
                val staleActive = gamepadLost || (axes.hasDrive() &&
                    source != ActiveInputSource.NONE &&
                    arbiter.lastDriveAxisElapsedMs > 0L &&
                    expired)
                if (staleActive) {
                    val reason = if (gamepadLost) {
                        "物理手柄已失联：已归零并撤销控制租约"
                    } else {
                        "死手保护：${source} 非零输入超时未刷新，已归零并撤销控制租约"
                    }
                    dropLease(reason)
                }
                val safeAxes = if (staleActive) DriveAxes() else axes
                udpClient.sendFrame(
                    cfg.copy(
                        throttle = safeAxes.throttle,
                        brake = safeAxes.brake,
                        steer = safeAxes.steer,
                        strafe = safeAxes.strafe,
                        ctrlLease = cfg.ctrlLease && !staleActive
                    )
                )
                delay(UDP_PERIOD_MS)
            }
        }
    }

    override fun onCleared() {
        udpLoopJob?.cancel()
        backgroundZeroJob?.cancel()
        unlockPulseJob?.cancel()
        handbrakePulseJob?.cancel()
        otaTimeoutJob?.cancel()
        autoConnectJob?.cancel()
        pendingOtaPush.set(false)
        udpClient.close()
        wsClient.disconnect()
        wifiNetwork.close()
        super.onCleared()
    }

    // ---- 内部工具 ---------------------------------------------------------------

    private fun patchDrive(transform: (DriveInputState) -> DriveInputState) {
        _driveConfig.update(transform)
    }

    private fun patchConfigOta(transform: (ConfigOtaState) -> ConfigOtaState) {
        _configOta.update(transform)
    }

    private fun banner(msg: String) {
        patchConfigOta { it.copy(statusBanner = msg) }
    }

    // ---- 旧版 UI 兼容入口（T6 新 UI 不需要）------------------------------------

    fun updateDrive(transform: (DriveInputState) -> DriveInputState) {
        val before = _driveConfig.value
        patchDrive(transform)
        val after = _driveConfig.value
        if (before.mode != after.mode || before.headless != after.headless || before.profile != after.profile) {
            gamepad.setProfileAndMode(after.profile, after.mode)
            syncLightIfAuto()
        }
    }

    /** @deprecated 使用 [onAppForegrounded] / [onAppBackgrounded]。 */
    fun onAppForegroundChanged(inForeground: Boolean) {
        if (inForeground) onAppForegrounded() else onAppBackgrounded()
    }

    /** @deprecated 使用 [setTireProfile]。 */
    fun setProfile(profile: Int) = setTireProfile(profile)

    /** @deprecated 使用 [setDriveMode]。 */
    fun cycleMode() = cycleModeCompat()

    private fun cycleModeCompat() {
        val cur = _driveConfig.value
        if (cur.profile == 0) {
            val nextHeadless = !cur.headless
            patchDrive { it.copy(headless = nextHeadless) }
            gamepad.setProfileAndMode(0, 1)
            banner(if (nextHeadless) "已切换麦轮模式：无头模式" else "已切换麦轮模式：标准有头")
        } else {
            val nextMode = if (cur.mode == 2) 3 else 2
            patchDrive { it.copy(mode = nextMode) }
            gamepad.setProfileAndMode(1, nextMode)
            banner(if (nextMode == 3) "已切换漂移模式：Forza 甩尾" else "已切换漂移模式：正常差速")
        }
        syncLightIfAuto()
    }

    /** @deprecated 使用 [setGear]。 */
    fun stepGear(delta: Int) = setGear(_driveConfig.value.gear + delta)

    /** @deprecated 使用 [cyclePivotCenter]。 */
    fun setPivotCenter(pivot: Int) = patchDrive { it.copy(pivotCenter = pivot.coerceIn(0, 2)) }

    /** @deprecated 使用 [setTsmGain]。 */
    fun stepTsm(delta: Int) = setTsmGain(_driveConfig.value.tsmGain + delta)

    /** @deprecated 使用 [playHorn]。 */
    fun beepHorn() = playHorn()

    /** @deprecated 使用 [requestGyroCal]。 */
    fun calibrateGyroZero() = requestGyroCal()
}
