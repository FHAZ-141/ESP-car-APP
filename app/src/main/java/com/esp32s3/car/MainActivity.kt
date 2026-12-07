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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest

class MainActivity : ComponentActivity() {
    private lateinit var network: CarNetworkClient
    private lateinit var gamepad: GamepadController
    private lateinit var appUpdater: AppUpdateManager

    @Volatile private var hasControlLease = true
    @Volatile private var activeMode = DriveModePreset.MECANUM_HEADED
    @Volatile private var gear = 2
    @Volatile private var pivotCenter = 0
    @Volatile private var tsmGain = 45
    @Volatile private var unlockPulseFrames = 0
    @Volatile private var estopActive = false
    @Volatile private var macroId = 0
    @Volatile private var macroSeq = 0
    @Volatile private var touchAxes = IntArray(4)
    @Volatile private var touchHandbrake = false
    private var udpSeq = 0

    // UI reactive states shared between Activity callbacks and Compose
    private val uiModeState = mutableStateOf(DriveModePreset.MECANUM_HEADED)
    private val uiGearState = mutableIntStateOf(2)
    private val uiPivotState = mutableIntStateOf(0)
    private val uiTurnState = mutableIntStateOf(0)
    private val uiLightModeState = mutableIntStateOf(0)
    private val uiMacroOpenState = mutableStateOf(false)

    // Car Firmware OTA states
    private val otaStatusState = mutableStateOf("待机：锁车后点击按钮选择签名 .bin 固件")
    private val otaProgressState = mutableIntStateOf(0)
    private var pendingFwBytes: ByteArray? = null
    private var pendingFwSha256: String = ""
    private var pendingFwVersionCode: Int = 221
    private var pendingFwMinVersionCode: Int = 161
    private var pendingFwSigHex: String = ""

    // App Self-Update states
    private val appUpdateStatusState = mutableStateOf("需连接外网后点击「检查 App 更新」")
    private val appUpdateProgressState = mutableIntStateOf(0)
    private val availableReleaseState = mutableStateOf<AppReleaseInfo?>(null)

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
        network.bindSoftApWifi()
        network.connectWebSocket(CarProtocolConfig.DEFAULT_PIN, force = false)

        gamepad = GamepadController(
            onEstop = { estopActive = true },
            onUnlock = { estopActive = false; unlockPulseFrames = 3 },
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
                val list = DriveModePreset.entries
                val next = list[(list.indexOf(activeMode) + 1) % list.size]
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
                val axes = if (gamepad.axes.connected) gamepad.toControlAxes(activeMode) else touchAxes
                val hb = if (gamepad.axes.connected) gamepad.axes.handbrake else touchHandbrake

                var flags = 0
                if (hasControlLease) flags = flags or CarProtocolConfig.FLAG_CTRL_LEASE
                if (activeMode.headless) flags = flags or CarProtocolConfig.FLAG_HEADLESS
                if (hb) flags = flags or CarProtocolConfig.FLAG_HANDBRAKE
                if (estopActive) flags = flags or CarProtocolConfig.FLAG_ESTOP
                if (unlockPulseFrames > 0) {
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
                        throttle = axes[0],
                        brake = axes[1],
                        steer = axes[2],
                        strafe = axes[3],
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
                gamepadConnected = gamepad.axes.connected,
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
                onUnlock = { estopActive = false; unlockPulseFrames = 3 },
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
                hasAvailableAppUpdate = availableReleaseState.value != null,
                onGyroCal = { network.sendGyroCal() },
                onUpdateCredentials = { newPin, newApPass -> network.sendSetCred(newPin, newApPass) },
                onSelectFirmwareBin = { pickFirmwareLauncher.launch(arrayOf("application/octet-stream", "*/*")) },
                onSelectFirmwareMeta = { pickManifestLauncher.launch(arrayOf("application/json", "*/*")) },
                onStartFirmwareOta = { startSignedFirmwareOta() },
                onCheckAppUpdate = { checkAppUpdateAsync() },
                onInstallAppUpdate = { downloadAndInstallAppUpdateAsync() },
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
            otaStatusState.value = "请先点击「选择小车固件 (.bin)」"
            return
        }
        if (pendingFwSigHex.isBlank()) {
            otaStatusState.value = "请先加载配套 manifest.json 以提供 ECDSA 签名 (X-FW-SigHex)"
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                otaProgressState.intValue = 10
                otaStatusState.value = "正在向车端申请 60s 一次性 OTA 令牌 (req_ota)..."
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
                otaStatusState.value = "已获令牌，正在上传 ${bytes.size / 1024}KB 签名固件至 192.168.4.1/api/ota..."
            }
            val result = network.uploadSignedOtaResult(
                firmwareBytes = bytes,
                token = validToken,
                fwVersionCode = pendingFwVersionCode,
                minVersionCode = pendingFwMinVersionCode,
                sha256Hex = pendingFwSha256,
                ecdsaSigHex = pendingFwSigHex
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
        lifecycleScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                appUpdateProgressState.intValue = 0
                appUpdateStatusState.value = "正在检查外网更新清单..."
            }
            val res = appUpdater.checkUpdate()
            withContext(Dispatchers.Main) {
                res.onSuccess { info ->
                    availableReleaseState.value = info
                    appUpdateStatusState.value = if (info == null) {
                        "当前 v${CarProtocolConfig.APP_VERSION_NAME} (code ${CarProtocolConfig.APP_VERSION_CODE}) 已是最新版本"
                    } else {
                        "发现新版 v${info.versionName} (code ${info.versionCode})：${info.changelog}"
                    }
                }.onFailure { err ->
                    availableReleaseState.value = null
                    appUpdateStatusState.value = err.message ?: "检查更新失败"
                }
            }
        }
    }

    private fun downloadAndInstallAppUpdateAsync() {
        val info = availableReleaseState.value
        if (info == null) {
            appUpdateStatusState.value = "请先点击「检查 App 更新」"
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                appUpdateProgressState.intValue = 1
                appUpdateStatusState.value = "正在下载 v${info.versionName} APK..."
            }
            val res = appUpdater.downloadAndVerifyApk(info) { pct ->
                lifecycleScope.launch(Dispatchers.Main) { appUpdateProgressState.intValue = pct }
            }
            withContext(Dispatchers.Main) {
                res.onSuccess { file ->
                    appUpdateStatusState.value = "SHA-256 校验通过，正在调起系统安装器..."
                    runCatching { appUpdater.launchInstaller(file) }.onFailure { err ->
                        appUpdateStatusState.value = "调起安装器失败：${err.message}"
                    }
                }.onFailure { err ->
                    appUpdateProgressState.intValue = 0
                    appUpdateStatusState.value = "更新失败：${err.message}"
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

    override fun onResume() {
        super.onResume()
        hasControlLease = true
    }

    override fun onPause() {
        // 退后台立即释放 FLAG_CTRL_LEASE 防止误控
        hasControlLease = false
        super.onPause()
    }

    override fun onDestroy() {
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
