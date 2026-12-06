package com.esp32car.rc.input

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 已识别的手柄品牌。用于 A/B 键位互换与品牌专属附加键映射。
 */
enum class GamepadBrand { XBOX, SWITCH_PRO, PLAYSTATION, GENERIC }

/**
 * 物理 Bluetooth / USB 手柄映射器：
 *  - 自动识别 Xbox / Switch Pro（A/B 互换）/ PlayStation / 通用 HID；
 *  - 绑定主手柄 deviceId + descriptor，阻止第二只手柄抢权；
 *  - 麦轮：左摇杆平移(X/Y)，右摇杆水平(X=Z / RX)转向；
 *  - 漂移：左摇杆水平(X)转向，RT/LT 与右摇杆垂直 AXIS_RZ 取绝对值更大者做油门/倒车；
 *  - AXIS_HAT_Y 边沿锁存，每次按下只步进一次 TSM ±10%；
 *  - 死手看门狗时间戳只由真实非零驾驶轴事件刷新，按键事件绝不续命；
 *  - 提供键盘驾驶辅助（W/S/A/D/Q/E/Space/Enter/Esc），仅在驾驶页无输入框焦点时由 UI 调用。
 *
 * 本类不直接触碰 ctrlLease；[onLeaseRevoke] 只是把「手柄断开」事件上报给上层，
 * 由上层（CarViewModel）决定如何安全撤租约。
 */
class GamepadController(
    private val onEstop: () -> Unit,
    private val onToggleMode: () -> Unit,
    private val onStepGear: (Int) -> Unit,
    private val onStepTsm: (Int) -> Unit,
    private val onTriggerMacro: (Int) -> Unit,
    private val onHandbrake: (Boolean) -> Unit,
    private val onAxisUpdate: (deviceId: Int, throttle: Int, brake: Int, steer: Int, strafe: Int) -> Unit,
    /** 键盘 Enter（零位解锁）回调；批次 2 可接到 vm.requestUnlock()。 */
    private val onUnlock: () -> Unit = {},
    /** 主手柄断开时的安全撤租约上报；批次 2 可接到 vm 的租约撤销逻辑。 */
    private val onLeaseRevoke: (deviceId: Int) -> Unit = {}
) {
    companion object {
        /** 键盘轴事件使用的伪 deviceId，便于上层按 deviceId 路由到 InputArbiter.submitKeyboardAxes。 */
        const val KEYBOARD_DEVICE_ID: Int = -2

        private const val K_W = 1 shl 0
        private const val K_S = 1 shl 1
        private const val K_A = 1 shl 2
        private const val K_D = 1 shl 3
        private const val K_Q = 1 shl 4
        private const val K_E = 1 shl 5

        private const val HAT_UP = -1
        private const val HAT_DOWN = 1
        private const val HAT_NEUTRAL = 0
    }

    private val deadzone = 0.08f
    private val keyboardLock = Any()

    @Volatile var profile: Int = 0 // 0=Mecanum, 1=Drift
        private set

    @Volatile var activeDeviceId: Int = -1
        private set

    /** 主手柄 descriptor，供 InputArbiter.submitGamepadAxes 做双层绑定校验。 */
    @Volatile var activeDeviceDescriptor: String? = null
        private set

    @Volatile var detectedBrand: GamepadBrand = GamepadBrand.GENERIC
        private set

    /** 只由真实非零驾驶轴事件刷新；按键（含 D-Pad / 手刹 / 急停）永不刷新。 */
    @Volatile var lastDriveAxisElapsedMs: Long = 0L
        private set

    /** 兼容旧调用点：按键不再续命，故此值与 lastDriveAxisElapsedMs 完全一致。 */
    @Deprecated("请使用 lastDriveAxisElapsedMs；按键事件不再续命死手看门狗")
    val lastEventElapsedMs: Long get() = lastDriveAxisElapsedMs

    /** HAT_Y 边沿锁存，防止长按方向键时每帧重复 stepTsm。 */
    private var hatYLatch: Int = HAT_NEUTRAL

    /** 当前按住的驾驶键位掩码。 */
    private var keyboardMask: Int = 0

    fun setProfile(p: Int) {
        profile = p.coerceIn(0, 1)
        hatYLatch = HAT_NEUTRAL
    }

    fun clearActiveDevice() {
        activeDeviceId = -1
        activeDeviceDescriptor = null
        detectedBrand = GamepadBrand.GENERIC
        lastDriveAxisElapsedMs = 0L
        hatYLatch = HAT_NEUTRAL
    }

    /**
     * 手柄断开入口：仅当断开的是当前主手柄（或尚未绑定任何手柄）时，
     * 清零本地绑定并通过 [onLeaseRevoke] 通知上层立即安全撤租约。
     */
    fun onDeviceDisconnected(deviceId: Int): Boolean {
        val bound = activeDeviceId
        if (bound >= 0 && bound != deviceId) return false
        clearActiveDevice()
        onLeaseRevoke(deviceId)
        return true
    }

    fun isActiveDeviceStillConnected(): Boolean {
        val id = activeDeviceId
        if (id < 0) return false
        val device = InputDevice.getDevice(id) ?: return false
        // 同一 deviceId 被另一台设备复用时视为失联。
        val boundDesc = activeDeviceDescriptor
        if (!boundDesc.isNullOrEmpty()) {
            val nowDesc = descriptorOf(id)
            if (!nowDesc.isNullOrEmpty() && nowDesc != boundDesc) return false
        }
        return true
    }

    fun isGamepadSource(source: Int): Boolean {
        return (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
               (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    }

    // ------------------------------------------------------------------
    // 物理手柄：轴
    // ------------------------------------------------------------------

    fun handleMotionEvent(event: MotionEvent): Boolean {
        if (!isGamepadSource(event.source) || event.action != MotionEvent.ACTION_MOVE) return false
        if (!acceptsDevice(event.deviceId)) return false

        val lx = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_X))
        val ly = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_Y))
        // 右摇杆水平：多数手柄为 AXIS_Z，部分通用 HID 走 AXIS_RX。
        val rxRaw = event.getAxisValue(MotionEvent.AXIS_Z).let { z ->
            if (abs(z) > 0.01f) z else event.getAxisValue(MotionEvent.AXIS_RX)
        }
        val rx = applyDeadzone(rxRaw)
        // 右摇杆垂直：AXIS_RZ（漂移模式油门/倒车备选）。
        val rz = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_RZ))

        val rt = maxOf(
            event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
            event.getAxisValue(MotionEvent.AXIS_GAS)
        ).coerceIn(0f, 1f)
        val lt = maxOf(
            event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
            event.getAxisValue(MotionEvent.AXIS_BRAKE)
        ).coerceIn(0f, 1f)

        // AXIS_HAT_Y 边沿锁存：只有从回中状态重新按下才会触发一次 ±10%。
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        val hatDir = when {
            hatY < -0.5f -> HAT_UP
            hatY > 0.5f -> HAT_DOWN
            else -> HAT_NEUTRAL
        }
        if (hatDir != HAT_NEUTRAL && hatDir != hatYLatch) {
            onStepTsm(if (hatDir == HAT_UP) +10 else -10)
        }
        hatYLatch = hatDir

        if (profile == 0) {
            // 麦轮：左摇杆平移（Y=前后，X=横移），右摇杆水平=原地自转；扳机优先于左 Y。
            val longitudinal = if (rt > 0.05f || lt > 0.05f) rt - lt else -ly
            val throttleVal = toMilli(longitudinal)
            val brakeVal = toMilli(lt)
            val steerVal = toMilli(-rx)
            val strafeVal = toMilli(lx)
            emitAxes(event.deviceId, throttleVal, brakeVal, steerVal, strafeVal)
        } else {
            // 漂移：左摇杆水平=线性转向。
            val steerVal = toMilli(-lx)
            // 纵向：RT/LT 扳机与右摇杆垂直 AXIS_RZ 共存，取绝对值更大者。
            // triggerCmd > 0 => 前进油门；< 0 => 刹车（LT）。
            // stickCmd  > 0 => 前进油门；< 0 => 倒车（负 throttle）。
            val triggerCmd = rt - lt
            var stickCmd = -rz // 摇杆上推为 -1 => 前进
            if (abs(stickCmd) < 0.05f && abs(ly) > 0.15f) stickCmd = -ly // 无 RZ 的老设备回退
            if (abs(triggerCmd) >= abs(stickCmd)) {
                val throttleVal = if (triggerCmd > 0f) toMilli(triggerCmd) else 0
                val brakeVal = if (triggerCmd < 0f) toMilli(-triggerCmd) else 0
                emitAxes(event.deviceId, throttleVal, brakeVal, steerVal, 0)
            } else {
                emitAxes(event.deviceId, toMilli(stickCmd), 0, steerVal, 0)
            }
        }
        return true
    }

    // ------------------------------------------------------------------
    // 物理手柄：按键（绝不刷新 lastDriveAxisElapsedMs）
    // ------------------------------------------------------------------

    fun handleKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!isGamepadSource(event.source) || event.repeatCount > 0) return false
        if (!acceptsDevice(event.deviceId)) return false

        // Switch Pro 物理 A/B 与 Xbox 布局互换：物理 B 仍是「返回/急停」，物理 A 变成主键。
        val logicalA = if (detectedBrand == GamepadBrand.SWITCH_PRO)
            KeyEvent.KEYCODE_BUTTON_B else KeyEvent.KEYCODE_BUTTON_A
        val logicalB = if (detectedBrand == GamepadBrand.SWITCH_PRO)
            KeyEvent.KEYCODE_BUTTON_A else KeyEvent.KEYCODE_BUTTON_B

        return when (keyCode) {
            logicalB -> { onEstop(); true }
            KeyEvent.KEYCODE_BUTTON_Y -> { onToggleMode(); true }
            KeyEvent.KEYCODE_BUTTON_L1 -> { onStepGear(-1); true }
            KeyEvent.KEYCODE_BUTTON_R1 -> { onStepGear(+1); true }
            logicalA -> {
                if (profile == 1) onHandbrake(true) else onTriggerMacro(1)
                true
            }
            KeyEvent.KEYCODE_BUTTON_X -> { onTriggerMacro(2); true }
            KeyEvent.KEYCODE_DPAD_UP -> { onStepTsm(+10); true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { onStepTsm(-10); true }
            KeyEvent.KEYCODE_BUTTON_THUMBL -> {
                if (detectedBrand == GamepadBrand.PLAYSTATION) { onTriggerMacro(1); true } else false
            }
            KeyEvent.KEYCODE_BUTTON_THUMBR -> {
                if (detectedBrand == GamepadBrand.PLAYSTATION) { onTriggerMacro(2); true } else false
            }
            else -> false
        }
    }

    fun handleKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (!isGamepadSource(event.source)) return false
        val bound = activeDeviceId
        if (bound >= 0 && bound != event.deviceId) return false
        val logicalA = if (detectedBrand == GamepadBrand.SWITCH_PRO)
            KeyEvent.KEYCODE_BUTTON_B else KeyEvent.KEYCODE_BUTTON_A
        if (keyCode == logicalA && profile == 1) {
            onHandbrake(false)
            return true
        }
        return false
    }

    // ------------------------------------------------------------------
    // 键盘驾驶辅助（仅驾驶页、无输入框焦点时由 UI 调用）
    // ------------------------------------------------------------------

    /**
     * 键盘驾驶键位：
     *  W / S = 前进 / 倒车油门，A / D = 左 / 右转向，Q / E = 左 / 右横移，
     *  Space = 手刹（按住抱死），Enter = 零位解锁，Esc = 急停。
     *
     * @return true 表示 keyCode 已被驾驶层消费；false 表示应继续交给 UI 处理（如输入框）。
     * 只有 W/S/A/D/Q/E 会产生轴事件并刷新死手看门狗；Space/Enter/Esc 属于按钮，不续命。
     */
    fun handleKeyboardEvent(keyCode: Int, isDown: Boolean, profile: Int): Boolean {
        if (profile == 0 || profile == 1) this.profile = profile

        val bit = when (keyCode) {
            KeyEvent.KEYCODE_W -> K_W
            KeyEvent.KEYCODE_S -> K_S
            KeyEvent.KEYCODE_A -> K_A
            KeyEvent.KEYCODE_D -> K_D
            KeyEvent.KEYCODE_Q -> K_Q
            KeyEvent.KEYCODE_E -> K_E
            else -> 0
        }
        if (bit != 0) {
            synchronized(keyboardLock) {
                keyboardMask = if (isDown) keyboardMask or bit else keyboardMask and bit.inv()
            }
            publishKeyboardAxes()
            return true
        }

        return when (keyCode) {
            KeyEvent.KEYCODE_SPACE -> { onHandbrake(isDown); true }
            KeyEvent.KEYCODE_ENTER -> { if (isDown) onUnlock(); true }
            KeyEvent.KEYCODE_ESCAPE -> { if (isDown) onEstop(); true }
            else -> false
        }
    }

    /** 失焦/切页时清空按键锁存并归零键盘轴，避免粘键。 */
    fun clearKeyboardState() {
        synchronized(keyboardLock) { keyboardMask = 0 }
        emitAxes(KEYBOARD_DEVICE_ID, 0, 0, 0, 0)
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /**
     * 唯一轴出口：只有真实非零驾驶轴事件才刷新 lastDriveAxisElapsedMs。
     * handleKeyDown / handleKeyUp / handleKeyboardEvent 的按钮分支都不经过这里，
     * 因此按钮永远不会误续命死手看门狗。
     */
    private fun emitAxes(deviceId: Int, throttle: Int, brake: Int, steer: Int, strafe: Int) {
        if (throttle != 0 || brake != 0 || steer != 0 || strafe != 0) {
            lastDriveAxisElapsedMs = SystemClock.elapsedRealtime()
        }
        onAxisUpdate(deviceId, throttle, brake, steer, strafe)
    }

    private fun publishKeyboardAxes() {
        var mask = 0
        synchronized(keyboardLock) { mask = keyboardMask }

        val w = (mask and K_W) != 0
        val s = (mask and K_S) != 0
        val a = (mask and K_A) != 0
        val d = (mask and K_D) != 0
        val q = (mask and K_Q) != 0
        val e = (mask and K_E) != 0

        val throttle = when {
            w && !s -> 1000
            s && !w -> -1000
            else -> 0
        }
        // 车道坐标约定：steer 正数为左；strafe 正数为右。
        val steer = when {
            a && !d -> 1000
            d && !a -> -1000
            else -> 0
        }
        val strafe = when {
            e && !q -> 1000
            q && !e -> -1000
            else -> 0
        }
        emitAxes(KEYBOARD_DEVICE_ID, throttle, 0, steer, strafe)
    }

    /**
     * 主手柄绑定：只接受已绑定 deviceId 的事件；descriptor 变化时（同 id 被复用）
     * 立即撤绑并要求上层撤租约，防止第二只手柄顶替控制。
     */
    private fun acceptsDevice(deviceId: Int): Boolean {
        val bound = activeDeviceId
        if (bound >= 0) {
            if (bound != deviceId) return false
            val boundDesc = activeDeviceDescriptor
            if (!boundDesc.isNullOrEmpty()) {
                val nowDesc = descriptorOf(deviceId)
                if (!nowDesc.isNullOrEmpty() && nowDesc != boundDesc) {
                    onDeviceDisconnected(deviceId)
                    return false
                }
            }
            return true
        }

        val device = InputDevice.getDevice(deviceId)
        activeDeviceId = deviceId
        activeDeviceDescriptor = descriptorOf(deviceId)
        detectedBrand = detectBrand(device)
        return true
    }

    private fun descriptorOf(deviceId: Int): String? = try {
        InputDevice.getDevice(deviceId)?.descriptor
    } catch (_: Throwable) {
        null
    }

    private fun detectBrand(device: InputDevice?): GamepadBrand {
        val name = (device?.name ?: "").lowercase(Locale.ROOT)
        val vendor = device?.vendorId ?: -1
        return when {
            vendor == 0x057E || name.contains("switch") ||
                name.contains("joy-con") || name.contains("pro controller") -> GamepadBrand.SWITCH_PRO

            vendor == 0x045E || name.contains("xbox") || name.contains("xinput") -> GamepadBrand.XBOX

            vendor == 0x054C || name.contains("playstation") || name.contains("dualshock") ||
                name.contains("dualsense") || name.contains("ps4") || name.contains("ps5") -> GamepadBrand.PLAYSTATION

            else -> GamepadBrand.GENERIC
        }
    }

    private fun applyDeadzone(v: Float): Float =
        if (abs(v) < deadzone) 0f else ((abs(v) - deadzone) / (1f - deadzone)) * if (v < 0f) -1f else 1f

    private fun toMilli(v: Float): Int = (v.coerceIn(-1f, 1f) * 1000f).roundToInt()
}
