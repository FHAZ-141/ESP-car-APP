package com.esp32s3.car.ui

import com.esp32s3.car.protocol.SafetyState
import com.esp32s3.car.protocol.TelemetryState

/** 统一解锁长按时长（v2.3.1：所有解锁入口一致，不再区分短按/长按） */
const val UNLOCK_LONG_PRESS_MS = 1500L

/**
 * 解锁门闩结论（批次 2；v2.3.1 起只有两种）。
 *
 * v2.3.1 真机反馈：普通解锁是短按、故障/ESTOP 才是长按，手感不一致，且短按容易误触。
 * 现在**所有解锁都必须长按 [UNLOCK_LONG_PRESS_MS]**：
 * - [LONG_PRESS]：可以解锁，但必须按住 1.5s（界面会同时显示进度，并把进度下发给车灯）。
 * - [WAIT_TELEMETRY]：**从未连上过车端** —— 只提示等待遥测，绝不发 FLAG_UNLOCK_REQ。
 *   已经连上、只是遥测短暂过期（弱信号/丢包）时不再拦解锁：v2.3.1 真机反馈里
 *   「固件版本未知/遥测抖一下就点不了解锁」是最烦的一类卡死，车端本身有 lease 与
 *   上升沿保护，这里放开只会让解锁更顺手。与是否 ESTOP 无关。
 *
 * 注意：估计侧滑角 slipEstDeg 不参与这里的任何判断。
 */
enum class UnlockGate { LONG_PRESS, WAIT_TELEMETRY }

/**
 * 计算解锁门闩。纯函数，便于回归与后续单测。
 *
 * @param telemetry 当前遥测快照
 * @param estopLatch 本地 ESTOP 锁存（保留参数，当前不改变结论：所有解锁统一长按）
 */
@Suppress("UNUSED_PARAMETER")
fun computeUnlockGate(telemetry: TelemetryState, estopLatch: Boolean): UnlockGate {
    // 只有「根本没有链路」才拦住；连上过就算遥测过期也放行长按解锁。
    if (!telemetry.connected) return UnlockGate.WAIT_TELEMETRY
    // v2.3.1：短按解锁取消——无论 LOCKED / FAULT_LATCHED / ESTOP，统一长按。
    return UnlockGate.LONG_PRESS
}
