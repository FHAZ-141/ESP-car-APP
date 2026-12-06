package com.esp32car.rc.input

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 当前真正掌握驾驶控制权输入来源。
 *
 * 注意：本类只做「轴量 + 活跃源 + 看门狗时间戳」的仲裁，
 * 绝不读取、设置或自动开启 ctrlLease / unlockReq / estop —— 租约始终由上层显式控制。
 */
enum class ActiveInputSource { NONE, TOUCH, GAMEPAD, KEYBOARD }

/**
 * 归一化驾驶轴。
 *  - throttle : -1000(倒车) .. +1000(前进)
 *  - brake    :     0 .. 1000
 *  - steer    : -1000(右) .. +1000(左)
 *  - strafe   : -1000 .. +1000
 */
data class DriveAxes(
    val throttle: Int = 0,
    val brake: Int = 0,
    val steer: Int = 0,
    val strafe: Int = 0
) {
    /** 是否存在真实驾驶轴输入（用于死手看门狗续命判定）。 */
    fun hasDrive(): Boolean = throttle != 0 || brake != 0 || steer != 0 || strafe != 0
}

/**
 * 统一输入仲裁层（触控 / 物理手柄 / 键盘）。
 *
 * 线程模型：
 *  - 写入：三个 submit* 入口可能来自 UI 触控线程、InputDispatcher 线程、键盘分发线程，
 *    因此写侧全部由 [lock] 串行化，保证「切换源 -> 清零旧源残留 -> 写入新轴」原子完成。
 *  - 读取：50Hz UDP 循环通过 [currentAxes] / [readAxes] 直接读 AtomicReference，
 *    完全无锁、不分配 Compose State / StateFlow，因此不会触发任何重组。
 *
 * 安全红线：本类不持有、不触碰、不自动开启 ctrlLease。
 */
class InputArbiter {

    companion object {
        /** 手柄死手看门狗：2.5s（与既有 CarViewModel.gamepadDeadmanTimeoutMs 对齐）。 */
        const val GAMEPAD_WATCHDOG_MS: Long = 2500L

        /** 触控死手看门狗：1.2s（手指离开后必须更快归零）。 */
        const val TOUCH_WATCHDOG_MS: Long = 1200L

        /** 键盘沿用 2.5s，防止按键卡住导致无人值守持续的油门。 */
        const val KEYBOARD_WATCHDOG_MS: Long = 2500L
    }

    private val lock = Any()

    /** UDP 50Hz 循环无锁直读的唯一真相源。 */
    private val axesRef = AtomicReference(DriveAxes())
    private val sourceRef = AtomicReference(ActiveInputSource.NONE)
    private val lastDriveAxisElapsedMsRef = AtomicLong(0L)

    /** 主手柄绑定：deviceId + descriptor，防止多手柄互相抢权（与 GamepadController 双层防护）。 */
    private var boundGamepadId: Int = -1
    private var boundGamepadDescriptor: String? = null

    /** 无锁读取当前应发给车端的轴量（不会触发 Compose 重组）。 */
    val currentAxes: DriveAxes get() = axesRef.get()

    /** 无锁读取当前活跃输入源。 */
    val activeSource: ActiveInputSource get() = sourceRef.get()

    /** 最近一次「真实非零驾驶轴」事件时间（elapsedRealtime 时基）；按钮事件不会更新它。 */
    val lastDriveAxisElapsedMs: Long get() = lastDriveAxisElapsedMsRef.get()

    /** 与 [currentAxes] 等价的方法形式，便于 UDP 循环调用。 */
    fun readAxes(): DriveAxes = axesRef.get()

    // ------------------------------------------------------------------
    // 独立提交入口
    // ------------------------------------------------------------------

    /** 触控提交；返回 true 表示已获得控制权。 */
    fun submitTouchAxes(throttle: Int, brake: Int, steer: Int, strafe: Int): Boolean = synchronized(lock) {
        applyLocked(
            ActiveInputSource.TOUCH,
            DriveAxes(
                throttle = throttle.coerceIn(-1000, 1000),
                brake = brake.coerceIn(0, 1000),
                steer = steer.coerceIn(-1000, 1000),
                strafe = strafe.coerceIn(-1000, 1000)
            )
        )
        true
    }

    /**
     * 物理手柄提交。
     * @param descriptor 来自 InputDevice.getDescriptor()；与 deviceId 共同构成主手柄绑定。
     * @return false 表示不是当前绑定的主手柄，本次事件被丢弃（防止多手柄抢权）。
     */
    fun submitGamepadAxes(
        deviceId: Int,
        descriptor: String?,
        throttle: Int,
        brake: Int,
        steer: Int,
        strafe: Int
    ): Boolean = synchronized(lock) {
        if (!bindGamepadLocked(deviceId, descriptor)) return@synchronized false
        applyLocked(
            ActiveInputSource.GAMEPAD,
            DriveAxes(
                throttle = throttle.coerceIn(-1000, 1000),
                brake = brake.coerceIn(0, 1000),
                steer = steer.coerceIn(-1000, 1000),
                strafe = strafe.coerceIn(-1000, 1000)
            )
        )
        true
    }

    /** 键盘驾驶辅助提交；四个轴必须一次给全（未按键的轴传 0）。 */
    fun submitKeyboardAxes(throttle: Int, brake: Int, steer: Int, strafe: Int): Boolean = synchronized(lock) {
        applyLocked(
            ActiveInputSource.KEYBOARD,
            DriveAxes(
                throttle = throttle.coerceIn(-1000, 1000),
                brake = brake.coerceIn(0, 1000),
                steer = steer.coerceIn(-1000, 1000),
                strafe = strafe.coerceIn(-1000, 1000)
            )
        )
        true
    }

    /** 全量复位：轴归零、活跃源归 NONE、看门狗时间戳清零、手柄绑定解除。 */
    fun resetAll() {
        synchronized(lock) {
            axesRef.set(DriveAxes())
            sourceRef.set(ActiveInputSource.NONE)
            lastDriveAxisElapsedMsRef.set(0L)
            clearGamepadBindingLocked()
        }
    }

    /**
     * 手柄断开时的定点释放（不影响触控/键盘当前控制权）。
     * @return false 表示断开的不是当前主手柄，未做任何改动。
     */
    fun releaseGamepad(deviceId: Int): Boolean = synchronized(lock) {
        val bound = boundGamepadId
        if (bound >= 0 && bound != deviceId) return@synchronized false
        clearGamepadBindingLocked()
        if (sourceRef.get() == ActiveInputSource.GAMEPAD) {
            sourceRef.set(ActiveInputSource.NONE)
            axesRef.set(DriveAxes())
            lastDriveAxisElapsedMsRef.set(0L)
        }
        true
    }

    // ------------------------------------------------------------------
    // 看门狗
    // ------------------------------------------------------------------

    /** 当主手柄仍物理在线时由 50Hz 循环周期性续命，防止稳住油门/方向超过 2.5s 被误判死手。 */
    fun refreshGamepadWatchdog(nowElapsedMs: Long = SystemClock.elapsedRealtime()) {
        if (sourceRef.get() == ActiveInputSource.GAMEPAD && axesRef.get().hasDrive()) {
            lastDriveAxisElapsedMsRef.set(nowElapsedMs)
        }
    }

    /**
     * 死手看门狗判定。
     * 仅当「存在非零驾驶轴输入」且超过安全时限未刷新时才判定过期；
     * 正常松手归零（!axes.hasDrive()）待机时绝不触发死手撤租约。
     */
    fun isWatchdogExpired(nowElapsedMs: Long): Boolean {
        if (!axesRef.get().hasDrive()) return false
        val timeout = when (sourceRef.get()) {
            ActiveInputSource.GAMEPAD -> GAMEPAD_WATCHDOG_MS
            ActiveInputSource.TOUCH -> TOUCH_WATCHDOG_MS
            ActiveInputSource.KEYBOARD -> KEYBOARD_WATCHDOG_MS
            ActiveInputSource.NONE -> return false
        }
        val last = lastDriveAxisElapsedMsRef.get()
        if (last <= 0L) return false
        // 时基异常（now 回退）时不要误判过期。
        if (nowElapsedMs <= last) return false
        return (nowElapsedMs - last) > timeout
    }

    // ------------------------------------------------------------------
    // 内部：全部在 lock 内调用
    // ------------------------------------------------------------------

    /**
     * 原子应用一次轴提交：
     *  1) 源切换时直接以新源的轴覆盖输出 —— 旧源的残留轴被整体清零，绝不叠加；
     *  2) 只有真实非零驾驶轴才刷新看门狗时间戳；
     *  3) 写入顺序保证 UDP 线程读到新轴时，元信息已是新源/新时间戳。
     */
    private fun applyLocked(source: ActiveInputSource, axes: DriveAxes) {
        if (sourceRef.get() != source) {
            sourceRef.set(source)
            // 离开手柄源时解绑，允许后续新手柄显式接管；手柄源之间不重绑。
            if (source != ActiveInputSource.GAMEPAD) clearGamepadBindingLocked()
        }
        if (axes.hasDrive()) {
            lastDriveAxisElapsedMsRef.set(SystemClock.elapsedRealtime())
        }
        axesRef.set(axes)
    }

    private fun bindGamepadLocked(deviceId: Int, descriptor: String?): Boolean {
        val boundId = boundGamepadId
        val desc = descriptor?.takeIf { it.isNotEmpty() }

        if (boundId >= 0) {
            if (boundId != deviceId) return false
            val boundDesc = boundGamepadDescriptor
            // 同一 deviceId 被另一台物理设备复用：立即撤绑并要求重新建立绑定/租约。
            if (boundDesc != null && desc != null && boundDesc != desc) {
                clearGamepadBindingLocked()
                return false
            }
            return true
        }

        boundGamepadId = deviceId
        boundGamepadDescriptor = desc
        return true
    }

    private fun clearGamepadBindingLocked() {
        boundGamepadId = -1
        boundGamepadDescriptor = null
    }
}
