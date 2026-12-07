package com.esp32s3.car

import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import com.esp32s3.car.input.GamepadController
import com.esp32s3.car.protocol.*
import com.esp32s3.car.ui.CockpitRootScreen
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
    @Volatile private var estopActive = false
    @Volatile private var macroId = 0
    @Volatile private var macroSeq = 0
    @Volatile private var touchAxes = IntArray(4)
    @Volatile private var touchHandbrake = false
    private var udpSeq = 0
    private var unlockCheckJob: Job? = null

    // UI reactive states shared between Activity callbacks and Compose
    private val uiModeState = mutableStateOf(DriveModePreset.DRIFT_STREET)
    private val uiGearState = mutableIntStateOf(2)
    private val uiPivotState = mutableIntStateOf(0)
    private val uiTurnState = mutableIntStateOf(0)
    private val uiLightModeState = mutableIntStateOf(0)
    private val uiMacroOpenState = mutableStateOf(false)
    private val uiGamepadConnectedState = mutableStateOf(false)
    private val uiHasControlLeaseState = mutableStateOf(true)
    private val uiLeasePauseWarningState = mutableStateOf(false)
    private val uiInputsCenteredState = mutableStateOf(true)
    private val uiUnlockFeedbackState = mutableStateOf<String?>(null)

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestHighRefreshRate120Hz()

        network = CarNetworkClient(applicationContext)
        appUpdater = AppUpdateManager(applicationContext)
        cachedFirmwareState.value = appUpdater.loadCachedFirmware()
        network.bindSoftApWifi()
        network.connectWebSocket(CarProtocolConfig.DEFAULT_PIN, force = false)

        gamepad = GamepadController(
            onUserLock = {
                // 手柄 B 键：请求安静锁车 (FLAG_USER_LOCK -> STATE_LOCKED)，不再触发 ESTOP/L7 故障红闪
                touchAxes = IntArray(4)
                touchHandbrake = false
                unlockPulseFrames = 0
                userLockPulseFrames = UNLOCK_PULSE_FRAME_COUNT
            },
            onUnlock = { requestUnlock(fromGamepad = true) },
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
                val list = DriveModePreset.VISIBLE_MODES
                val idx = list.indexOf(activeMode)
                val next = list[if (idx < 0) 0 else (idx + 1) % list.size]
                activeMode = next
                uiModeState.value = next
                uiLightModeState.intValue = next.defaultLightMode
                network.sendLight(next.defaultLightMode, 180, uiTurnState.intValue)
            },
            onTurnSelect = { t ->
                val nextTurn = if (uiTurnState.intValue == t) 0 else t
                uiTurnState.intValue = nextTurn
                network.sendLight(uiLightModeState.intValue, 180, nextTurn)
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
                val rawHb = if (gpConnected) gamepad.axes.handbrake else touchHandbrake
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
                if (estopActive) flags = flags or CarProtocolConfig.FLAG_ESTOP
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
            var uiFan by remember { mutableIntStateOf(60) }
            var uiTsm by remember { mutableIntStateOf(tsmGain) }
            var uiTorque by remember { mutableIntStateOf(50) }
            var uiBright by remember { mutableIntStateOf(180) }
            var uiCustomColor by remember { mutableStateOf("#00D4FF") }
            var uiCustomPattern by remember { mutableIntStateOf(1) }
            var uiCustomSpeed by remember { mutableIntStateOf(5) }
            var uiMatrixRows by remember { mutableStateOf(MatrixPresets.EMPTY) }
            var uiMatrixColor by remember { mutableStateOf("#FFD600") }
            var uiMatrixEnabled by remember { mutableStateOf(false) }

            LaunchedEffect(tel.connected, tel.telemetryStale, tel.safetyState) {
                if (tel.connected && !tel.telemetryStale && tel.safetyState == SafetyState.ARMED) {
                    uiUnlockFeedbackState.value = null
                }
            }

            CockpitRootScreen(
                telemetry = tel,
                activeMode = uiModeState.value,
                gear = uiGearState.intValue,
                pivotCenter = uiPivotState.intValue,
                turnMode = uiTurnState.intValue,
                tsmGain = uiTsm,
                torqueFrontPct = uiTorque,
                fanDuty = uiFan,
                lightMode = uiLightModeState.intValue,
                lightBright = uiBright,
                customColorHex = uiCustomColor,
                customPattern = uiCustomPattern,
                customSpeed = uiCustomSpeed,
                matrixRows = uiMatrixRows,
                matrixColorHex = uiMatrixColor,
                matrixEnabled = uiMatrixEnabled,
                macroOpen = uiMacroOpenState.value,
                onMacroOpenChange = { uiMacroOpenState.value = it },
                gamepadConnected = uiGamepadConnectedState.value,
                hasControlLease = uiHasControlLeaseState.value,
                leasePauseWarning = uiLeasePauseWarningState.value,
                inputsCentered = uiInputsCenteredState.value,
                unlockFeedback = uiUnlockFeedbackState.value,
                onReconnect = { network.manualReconnectWebSocket() },
                onForceTakeover = { network.forceTakeoverWebSocket() },
                onSelectMode = {
                    uiModeState.value = it
                    activeMode = it
                    uiLightModeState.intValue = it.defaultLightMode
                    network.sendLight(it.defaultLightMode, uiBright, uiTurnState.intValue, uiCustomColor, uiCustomPattern, uiCustomSpeed)
                },
                onSelectGear = { uiGearState.intValue = it; gear = it },
                onSelectPivot = { uiPivotState.intValue = it; pivotCenter = it },
                onSelectTurn = {
                    uiTurnState.intValue = it
                    network.sendLight(uiLightModeState.intValue, uiBright, it, uiCustomColor, uiCustomPattern, uiCustomSpeed)
                },
                onUnlock = { requestUnlock(fromGamepad = false) },
                onEstop = { estopActive = true },
                onHornShort = { network.sendBuzzer(CarProtocolConfig.HORN_SHORT_FREQ, CarProtocolConfig.HORN_SHORT_MS) },
                onHornLong = { network.sendBuzzer(CarProtocolConfig.HORN_SHORT_FREQ, CarProtocolConfig.HORN_LONG_MS) },
                onHornWarn = { network.sendBuzzer(warn = true) },
                onPlaySong = { network.sendBuzzer(song = true) },
                onPlayBuzzerSeq = { notes -> network.sendBuzzerSequence(notes) },
                onMacroTrigger = { m -> macroId = m.macroId; macroSeq = (macroSeq + 1) and 0x0F },
                onLightChange = { m, b, color, pat, spd ->
                    uiLightModeState.intValue = m
                    uiBright = b
                    uiCustomColor = color
                    uiCustomPattern = pat
                    uiCustomSpeed = spd
                    network.sendLight(m, b, uiTurnState.intValue, color, pat, spd)
                },
                onMatrixPreset = { sign ->
                    val entry = MatrixPresets.PRESETS[sign]
                    val enable = sign != "关闭" && entry != null
                    val color = entry?.first ?: "#FFD600"
                    val rows = entry?.second ?: MatrixPresets.EMPTY
                    uiMatrixEnabled = enable
                    uiMatrixColor = color
                    uiMatrixRows = rows
                    network.sendMatrixSign(enable = enable, colorHex = color, rows = rows)
                },
                onMatrixToggleCell = { r, c ->
                    uiMatrixRows = MatrixPresets.togglePixel(uiMatrixRows, r, c)
                },
                onMatrixApplyCustom = { enable, color, rows ->
                    uiMatrixEnabled = enable
                    uiMatrixColor = color
                    uiMatrixRows = rows
                    network.sendMatrixSign(enable = enable, colorHex = color, rows = rows)
                },
                onFanChange = { uiFan = it; network.sendFan(it) },
                onTsmChange = { uiTsm = it; tsmGain = it },
                onTorqueChange = { uiTorque = it; network.sendTorqueBias(it) },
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
                onTouchAxes = { th, br, st, sf, hb ->
                    touchAxes = intArrayOf(th, br, st, sf)
                    touchHandbrake = hb
                }
            )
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

    /** 优先从 filesDir/ota_cache/ 刷写已校验缓存固件（保留锁车门禁与 req_ota 一次性令牌） */
    private fun startCachedFirmwareOta() {
        val cached = cachedFirmwareState.value ?: appUpdater.loadCachedFirmware().also { cachedFirmwareState.value = it }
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
            otaStatusState.value = "车端未配置 OTA 公钥 (OTA_PUBKEY_NOT_CONFIGURED)，拒绝刷写"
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
                    otaStatusState.value = "申请 OTA 令牌失败: $reason"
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
                    otaStatusState.value = "OTA 刷写成功，车端即将重启：$msg"
                }.onFailure { err ->
                    otaProgressState.intValue = 0
                    otaStatusState.value = "OTA 失败：${err.message}"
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
                    val carFwCode = network.telemetry.value.fwCode
                    val appSummary = if (manifest.hasValidApk && manifest.appVersionCode > installedCode) {
                        "发现新版 App v${manifest.appVersionName} (code ${manifest.appVersionCode})"
                    } else {
                        "清单已拉取，当前已是最新 (v${CarProtocolConfig.APP_VERSION_NAME} / $installedCode)"
                    }
                    val fwSummary = when {
                        !manifest.hasValidFirmware -> "无车端固件更新（可跳过）"
                        manifest.fwVersionCode > carFwCode -> "发现固件 v${manifest.fwVersion} (code ${manifest.fwVersionCode} > 车端 $carFwCode)"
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
                    val skipNote = if (meta.fwVersionCode <= network.telemetry.value.fwCode) "（版本未高于车端，可跳过刷写）" else "（请连回 SoftAP 锁车后点击「刷写已缓存固件」）"
                    appUpdateStatusState.value = "[$hitSource] 固件已缓存：v${meta.fwVersion} (${meta.fwSize / 1024}KB)$skipNote"
                }.onFailure { err ->
                    appUpdateProgressState.intValue = 0
                    appUpdateStatusState.value = "缓存固件失败：${err.message}"
                }
            }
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

    /** 与车端 MotionSafetyEngine::areInputsZero 阈值一致：|thr/str/stf|<=40, brk<=50 且手刹未按 */
    private fun areAxesCentered(axes: IntArray, handbrake: Boolean): Boolean =
        abs(axes[0]) <= 40 && axes[1] <= 50 && abs(axes[2]) <= 40 && abs(axes[3]) <= 40 && !handbrake

    /**
     * P0-1 显式解锁流程（单次触发，绝不自动连点重试）：
     * 1) 检查 WS 连接与前台状态；
     * 2) 若物理手柄在线且摇杆/扳机未回中，拦截解锁并明确提示“请松开摇杆/扳机后再解锁”，防止上升沿被车端 prevUnlockBit_ 吃掉；
     * 3) 强制清零 touchAxes 与手刹，发送 5 帧全 0 轴的 FLAG_UNLOCK_REQ 脉冲；
     * 4) 一次性延迟校验遥测是否切入 ARMED，未生效则显示明确中文原因。
     */
    private fun requestUnlock(fromGamepad: Boolean) {
        val tel = network.telemetry.value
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
        estopActive = false
        userLockPulseFrames = 0
        unlockPulseFrames = UNLOCK_PULSE_FRAME_COUNT
        uiUnlockFeedbackState.value = if (fromGamepad) "正在通过手柄解锁..." else "正在发送解锁脉冲..."

        unlockCheckJob?.cancel()
        unlockCheckJob = lifecycleScope.launch {
            delay(UNLOCK_VERIFY_DELAY_MS)
            val latest = network.telemetry.value
            if (latest.connected && !latest.telemetryStale && latest.safetyState == SafetyState.ARMED) {
                uiUnlockFeedbackState.value = null
                return@launch
            }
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
        network.close()
        super.onDestroy()
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean =
        gamepad.onGenericMotionEvent(event) || super.onGenericMotionEvent(event)

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        gamepad.onKeyDown(keyCode, activeMode) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        gamepad.onKeyUp(keyCode) || super.onKeyUp(keyCode, event)
}
