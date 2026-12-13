package com.esp32s3.car.input

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.esp32s3.car.protocol.CarProtocolConfig
import com.esp32s3.car.protocol.DriveModePreset
import kotlin.math.abs

data class GamepadAxes(
    val connected: Boolean = false,
    val lx: Float = 0f,
    val rx: Float = 0f,
    val lt: Float = 0f,
    val rt: Float = 0f,
    val handbrake: Boolean = false
)

/**
 * 物理手柄映射器：
 * 1. 全模式永久屏蔽左摇杆 Y 轴 (AXIS_Y)
 * 2. 提供 400ms 连接保活检测 isAnyGamepadConnected()
 */
class GamepadController(
    private val onLockToggleKeyDown: () -> Unit,
    private val onLockToggleKeyUp: () -> Unit,
    private val onUnlockKeyDown: () -> Unit,
    private val onUnlockKeyUp: () -> Unit,
    private val onGearDelta: (Int) -> Unit,
    private val onHorn: () -> Unit,
    private val onPivotCycle: () -> Unit,
    private val onModeCycle: () -> Unit,
    private val onTurnSelect: (Int) -> Unit,
    private val onMacroToggle: () -> Unit
) {
    var axes = GamepadAxes()
        private set

    fun isAnyGamepadConnected(): Boolean {
        val ids = InputDevice.getDeviceIds()
        val alive = ids.any { id ->
            val dev = InputDevice.getDevice(id) ?: return@any false
            val src = dev.sources
            ((src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) && !dev.isVirtual
        }
        if (alive != axes.connected) {
            axes = if (alive) axes.copy(connected = true) else GamepadAxes(connected = false)
        }
        return alive
    }

    private fun applyDeadzone(v: Float): Float =
        if (abs(v) < CarProtocolConfig.STICK_DEADZONE) 0f else v.coerceIn(-1f, 1f)

    fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val isJoystick = (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        val isGamepad = (event.source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
        if (!isJoystick && !isGamepad) return false
        val lx = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_X))
        // 红线约定：严禁读取 AXIS_Y 参与油门或刹车！
        val rx = applyDeadzone(
            event.getAxisValue(MotionEvent.AXIS_Z).takeIf { abs(it) > 0.01f }
                ?: event.getAxisValue(MotionEvent.AXIS_RX)
        )
        val lt = event.getAxisValue(MotionEvent.AXIS_LTRIGGER).coerceAtLeast(event.getAxisValue(MotionEvent.AXIS_BRAKE)).coerceIn(0f, 1f)
        val rt = event.getAxisValue(MotionEvent.AXIS_RTRIGGER).coerceAtLeast(event.getAxisValue(MotionEvent.AXIS_GAS)).coerceIn(0f, 1f)

        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        when {
            hatX < -0.5f -> onTurnSelect(1)
            hatX > 0.5f -> onTurnSelect(2)
            hatY > 0.5f -> onTurnSelect(3)
            hatY < -0.5f -> onModeCycle()
        }

        axes = axes.copy(connected = true, lx = lx, rx = rx, lt = lt, rt = rt)
        return true
    }

    fun onKeyDown(keyCode: Int, mode: DriveModePreset, repeatCount: Int = 0): Boolean {
        return when (keyCode) {
            // B / Y 不在 GamepadController 直接发包，交由 MainActivity 按 safetyState/estopActive/长按1.5s 分发；忽略系统长按连发
            KeyEvent.KEYCODE_BUTTON_B -> {
                if (repeatCount == 0) onLockToggleKeyDown()
                true
            }
            KeyEvent.KEYCODE_BUTTON_Y -> {
                if (repeatCount == 0) onUnlockKeyDown()
                true
            }
            KeyEvent.KEYCODE_BUTTON_X -> { onHorn(); true }
            KeyEvent.KEYCODE_BUTTON_L1 -> { onGearDelta(-1); true }
            KeyEvent.KEYCODE_BUTTON_R1 -> { onGearDelta(+1); true }
            KeyEvent.KEYCODE_BUTTON_START -> { onMacroToggle(); true }
            // A 键在所有漂移胎模式（含普通模式）均为持续手刹；麦轮旋转中心不再占用 A，留给 SELECT 键
            KeyEvent.KEYCODE_BUTTON_A -> {
                axes = axes.copy(handbrake = true)
                true
            }
            KeyEvent.KEYCODE_BUTTON_SELECT -> {
                if (mode.isMecanum) {
                    onPivotCycle()
                    true
                } else {
                    false
                }
            }
            else -> false
        }
    }

    fun onKeyUp(keyCode: Int): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> {
                axes = axes.copy(handbrake = false)
                true
            }
            KeyEvent.KEYCODE_BUTTON_B -> {
                onLockToggleKeyUp()
                true
            }
            KeyEvent.KEYCODE_BUTTON_Y -> {
                onUnlockKeyUp()
                true
            }
            else -> false
        }
    }

    /** 将手柄轴按当前驾驶模式转换为 UDP (throttle, brake, steer, strafe) */
    fun toControlAxes(mode: DriveModePreset): IntArray {
        val steerVal: Int
        val strafeVal: Int
        val throttleVal: Int
        val brakeVal: Int

        when (mode) {
            DriveModePreset.MECANUM_HEADED, DriveModePreset.MECANUM_HEADLESS -> {
                strafeVal = (axes.lx * 1000f).toInt()
                steerVal = (-axes.rx * 1000f).toInt() // 左转正、右转负
                throttleVal = ((axes.rt - axes.lt) * 1000f).toInt()
                brakeVal = 0
            }
            DriveModePreset.DRIFT_STREET, DriveModePreset.DRIFT_NORMAL -> {
                strafeVal = 0
                steerVal = (-axes.lx * 1000f).toInt()
                throttleVal = ((axes.rt - axes.lt) * 1000f).toInt()
                brakeVal = 0
            }
            DriveModePreset.DRIFT_AVCS -> {
                // AVCS 锁角：RT=油门 / LT=刹车（刹车走固件 brk>50 优先逻辑，
                // 不会被闭环锁角抢走）；其余两档漂移仍是 RT-LT 单轴。
                strafeVal = 0
                steerVal = (-axes.lx * 1000f).toInt()
                throttleVal = (axes.rt * 1000f).toInt()
                brakeVal = (axes.lt * 1000f).toInt()
            }
        }
        return intArrayOf(throttleVal, brakeVal, steerVal, strafeVal)
    }
}
