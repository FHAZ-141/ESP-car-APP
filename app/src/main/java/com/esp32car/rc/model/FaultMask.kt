package com.esp32car.rc.model

/**
 * 车端故障位掩码解码，位级严格对齐固件 `include/car_state.h` 的 `faultMask`（Bit0 ~ Bit8，共 9 位）。
 *
 * Bit0 = 急停锁存
 * Bit1 = UDP 失联超时
 * Bit2 = 翻车保护（倾角 > 55°）
 * Bit3 = 电池低压（< 9.9V）
 * Bit4 = INA226 电流饱和
 * Bit5 = GY-521 / MPU6050 离线
 * Bit6 = 感温器件离线
 * Bit7 = INA226 离线
 * Bit8 = 控制租约丢失
 *
 * 与 `CarTelemetry.faultMask` / WebSocket `tel.faultMask` 字段配套使用。
 * 常量值直接对应固件中的 `1 << n` 宏；[LABELS] 按 Bit0 -> Bit8 顺序排列，不可调整。
 */
object FaultMask {
    const val BIT0: Int = 1     // 1 << 0
    const val BIT1: Int = 2     // 1 << 1
    const val BIT2: Int = 4     // 1 << 2
    const val BIT3: Int = 8     // 1 << 3
    const val BIT4: Int = 16    // 1 << 4
    const val BIT5: Int = 32    // 1 << 5
    const val BIT6: Int = 64    // 1 << 6
    const val BIT7: Int = 128   // 1 << 7
    const val BIT8: Int = 256   // 1 << 8

    // ---- 语义别名（与固件宏含义一一对应）------------------------------------

    /** Bit0：急停锁存 / 故障锁存，Q1 已断开。 */
    const val FAULT_ESTOP_LATCHED: Int = BIT0
    const val FAULT_ESTOP: Int = BIT0

    /** Bit1：UDP 控制帧失联超时。 */
    const val FAULT_UDP_TIMEOUT: Int = BIT1
    const val FAULT_UDP_LOST: Int = BIT1

    /** Bit2：翻车保护，车身倾角 > 55°。 */
    const val FAULT_ROLLOVER: Int = BIT2
    const val FAULT_TILT: Int = BIT2

    /** Bit3：电池低压，< 9.9V。 */
    const val FAULT_VBAT_LOW: Int = BIT3
    const val FAULT_BATTERY_LOW: Int = BIT3

    /** Bit4：INA226 电流采样饱和。 */
    const val FAULT_INA_SAT: Int = BIT4
    const val FAULT_CURRENT_SAT: Int = BIT4

    /** Bit5：GY-521（MPU6050）离线或通信失败。 */
    const val FAULT_GY521_OFFLINE: Int = BIT5
    const val FAULT_IMU: Int = BIT5

    /** Bit6：温度传感器离线或读数异常。 */
    const val FAULT_TEMP_OFFLINE: Int = BIT6
    const val FAULT_TEMP: Int = BIT6

    /** Bit7：INA226 离线或通信失败。 */
    const val FAULT_INA_OFFLINE: Int = BIT7
    const val FAULT_INA: Int = BIT7

    /** Bit8：控制租约丢失（会话/心跳看门狗超时）。 */
    const val FAULT_LEASE_LOST: Int = BIT8
    const val FAULT_CTRL_LEASE_LOST: Int = BIT8
    const val FAULT_WATCHDOG: Int = BIT8

    /** 与 Bit0 ~ Bit8 一一对应的中文语义（顺序与固件位定义一致）。 */
    val LABELS: List<String> = listOf(
        "Bit0 急停锁存（Q1 已断开）",
        "Bit1 UDP 失联超时",
        "Bit2 翻车保护（倾角 > 55°）",
        "Bit3 电池低压（< 9.9V）",
        "Bit4 INA226 电流饱和",
        "Bit5 GY-521(MPU6050) 离线",
        "Bit6 感温器件离线",
        "Bit7 INA226 离线",
        "Bit8 控制租约丢失"
    )

    /** 掩码中是否置位了指定故障位。 */
    fun hasFault(mask: Int, bit: Int): Boolean = (mask and bit) != 0

    /** 返回已置位的 Bit 序号（0 ~ 8）。 */
    fun activeBits(mask: Int): List<Int> =
        (0..8).filter { (mask and (1 shl it)) != 0 }

    /** 中文语义解码（对象形式，供 Java / Kotlin 统一调用）。 */
    fun decode(mask: Int): List<String> = decodeFaults(mask)
}

/**
 * 将故障掩码解码为按 Bit0 -> Bit8 排列的中文语义列表；含未知高位时只返回已置位的已知故障。
 */
fun decodeFaults(mask: Int): List<String> =
    (0..8).filter { (mask and (1 shl it)) != 0 }.map { FaultMask.LABELS[it] }
