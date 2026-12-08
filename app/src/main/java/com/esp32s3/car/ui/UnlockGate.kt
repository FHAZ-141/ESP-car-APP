package com.esp32s3.car.ui

import com.esp32s3.car.protocol.SafetyState
import com.esp32s3.car.protocol.TelemetryState

/** 遥测 faultMask 里的 ESTOP 位（车端 FAULT_ESTOP = 1u << 0） */
const val CAR_FAULT_BIT_ESTOP = 0x0001

/**
 * 解锁门闩结论（批次 2）。全 App 只在这里算，界面、手柄、解锁流程都只消费结果，
 * 不再各自复制一份「遥测是否新鲜 / 是否故障」的判断：
 *
 * - [SHORT]：遥测新鲜且没有故障或 ESTOP 锁存 —— 短按即执行。具体动作由车端状态决定：
 *   LOCKED 发解锁上升沿，ARMED/SOFT_BRAKE 发安静锁车。
 * - [LONG_PRESS]：本地 ESTOP 锁存，或（遥测新鲜且）车端处于故障锁存 / faultMask 带 ESTOP 位
 *   —— 必须长按约 1.5s 确认，禁止单击恢复行驶。
 * - [WAIT_TELEMETRY]：遥测过期且本地也没有 ESTOP 锁存 —— 只提示等待遥测，
 *   绝不发 FLAG_UNLOCK_REQ（避免盲发上升沿把车端状态搅乱）。
 *
 * 注意：估计侧滑角 slipEstDeg 不参与这里的任何判断。
 */
enum class UnlockGate { SHORT, LONG_PRESS, WAIT_TELEMETRY }

/**
 * 计算解锁门闩。纯函数，便于回归与后续单测。
 *
 * @param telemetry 当前遥测快照
 * @param estopLatch 本地 ESTOP 锁存（用户点过紧急停止且尚未被车端 ARMED 回读清除）
 */
fun computeUnlockGate(telemetry: TelemetryState, estopLatch: Boolean): UnlockGate {
    val telFresh = telemetry.connected && !telemetry.telemetryStale
    val faultLike = estopLatch ||
        (telFresh && (telemetry.safetyState == SafetyState.FAULT_LATCHED ||
            (telemetry.faultMask and CAR_FAULT_BIT_ESTOP) != 0))
    return when {
        faultLike -> UnlockGate.LONG_PRESS
        !telFresh -> UnlockGate.WAIT_TELEMETRY
        else -> UnlockGate.SHORT
    }
}
