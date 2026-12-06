package com.esp32s3.car

import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import com.esp32s3.car.input.GamepadController
import com.esp32s3.car.protocol.*
import com.esp32s3.car.ui.CockpitRootScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var network: CarNetworkClient
    private lateinit var gamepad: GamepadController

    @Volatile private var hasControlLease = true
    private val activeModeState = mutableStateOf(DriveModePreset.MECANUM_HEADED)
    private val gearState = mutableIntStateOf(2)
    private val turnState = mutableIntStateOf(0)
    private val lightModeState = mutableIntStateOf(0)
    private val lightBrightState = mutableIntStateOf(180)
    private var activeMode: DriveModePreset
        get() = activeModeState.value
        set(v) { activeModeState.value = v }
    private var gear: Int
        get() = gearState.intValue
        set(v) { gearState.intValue = v }
    @Volatile private var pivotCenter = 0
    @Volatile private var tsmGain = 45
    @Volatile private var unlockPulseFrames = 0
    @Volatile private var estopActive = false
    @Volatile private var macroId = 0
    @Volatile private var macroSeq = 0
    @Volatile private var touchAxes = IntArray(4)
    @Volatile private var touchHandbrake = false
    private var udpSeq = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        network = CarNetworkClient(applicationContext)
        network.bindSoftApWifi()
        network.connectWebSocket(CarProtocolConfig.DEFAULT_PIN, force = false)

        gamepad = GamepadController(
            onEstop = { estopActive = true },
            onUnlock = { estopActive = false; unlockPulseFrames = 3 },
            onGearDelta = { d -> gear = (gear + d).coerceIn(1, 4) },
            onHorn = { network.sendBuzzer(CarProtocolConfig.HORN_SHORT_FREQ, CarProtocolConfig.HORN_SHORT_MS) },
            onPivotCycle = { pivotCenter = (pivotCenter + 1) % 3 },
            onModeCycle = {
                val list = DriveModePreset.entries
                val next = list[(list.indexOf(activeMode) + 1) % list.size]
                activeMode = next
                lightModeState.intValue = next.defaultLightMode
                network.sendLight(next.defaultLightMode, lightBrightState.intValue, turnState.intValue)
            },
            onTurnSelect = { t ->
                turnState.intValue = t
                network.sendLight(lightModeState.intValue, lightBrightState.intValue, t)
            },
            onMacroToggle = { }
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
            val uiMode by activeModeState
            val uiGear by gearState
            val uiTurn by turnState
            var uiFan by remember { mutableIntStateOf(0) }
            var uiTsm by remember { mutableIntStateOf(tsmGain) }
            var uiTorque by remember { mutableIntStateOf(50) }
            val uiLightMode by lightModeState
            val uiBright by lightBrightState

            CockpitRootScreen(
                telemetry = tel,
                activeMode = uiMode,
                gear = uiGear,
                turnMode = uiTurn,
                tsmGain = uiTsm,
                torqueFrontPct = uiTorque,
                fanDuty = uiFan,
                lightMode = uiLightMode,
                lightBright = uiBright,
                gamepadConnected = gamepad.axes.connected,
                onSelectMode = {
                    activeMode = it
                    lightModeState.intValue = it.defaultLightMode
                    network.sendLight(it.defaultLightMode, uiBright, uiTurn)
                },
                onSelectGear = { gear = it },
                onSelectTurn = {
                    turnState.intValue = it
                    network.sendLight(uiLightMode, uiBright, it)
                },
                onUnlock = { estopActive = false; unlockPulseFrames = 3 },
                onEstop = { estopActive = true },
                onHornShort = { network.sendBuzzer(CarProtocolConfig.HORN_SHORT_FREQ, CarProtocolConfig.HORN_SHORT_MS) },
                onHornLong = { network.sendBuzzer(CarProtocolConfig.HORN_SHORT_FREQ, CarProtocolConfig.HORN_LONG_MS) },
                onHornWarn = { network.sendBuzzer(warn = true) },
                onPlaySong = { network.sendBuzzer(song = true) },
                onMacroTrigger = { m -> macroId = m.macroId; macroSeq = (macroSeq + 1) and 0x0F },
                onLightChange = { m, b ->
                    lightModeState.intValue = m
                    lightBrightState.intValue = b
                    network.sendLight(m, b, uiTurn)
                },
                onMatrixPreset = { sign ->
                    network.sendMatrixSign(enable = sign != "关闭", colorHex = "#FFD600", rows = listOf(
                        "000001100001100000", "000011110011110000", "000001111111100000", "000000011110000000"
                    ))
                },
                onFanChange = { uiFan = it; network.sendFan(it) },
                onTsmChange = { uiTsm = it; tsmGain = it },
                onTorqueChange = { uiTorque = it; network.sendTorqueBias(it) },
                onHeadlessZero = { network.sendHeadlessZero() },
                onGyroCal = { network.sendGyroCal() },
                onRequestOta = { network.requestOtaToken() },
                onTouchAxes = { th, br, st, sf, hb ->
                    touchAxes = intArrayOf(th, br, st, sf)
                    touchHandbrake = hb
                }
            )
        }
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
