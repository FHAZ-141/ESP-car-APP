package com.esp32s3.car.protocol

/**
 * 集中式协议与参数配置表（后续上传改写参数只改此文件即可）
 * 严格对齐 CAR_INTERFACE_AND_FEATURES.md (v2.1.4 / FW 1.6.1+) + v2.2 扩展契约
 */
object CarProtocolConfig {
    // 1. 网络与端口
    const val CAR_HOST = "192.168.4.1"
    const val UDP_DRIVE_PORT = 4210
    const val WS_CONTROL_PORT = 81
    const val HTTP_OTA_PORT = 80
    const val WS_URL = "ws://$CAR_HOST:$WS_CONTROL_PORT"
    const val OTA_URL = "http://$CAR_HOST:$HTTP_OTA_PORT/api/ota"

    // 2. 默认配对 PIN 与发送频率
    const val DEFAULT_PIN = "202608"
    const val UDP_SEND_HZ = 50L
    const val UDP_INTERVAL_MS = 1000L / UDP_SEND_HZ // 20ms
    const val GAMEPAD_KEEPALIVE_MS = 400L           // 红线：物理手柄 400ms 保活校验

    // 3. UDP 36 字节帧常量
    const val UDP_MAGIC: Short = 0xAA55.toShort()
    const val UDP_FRAME_SIZE = 36
    const val UDP_PAYLOAD_SIZE = 24
    const val UDP_MAC_SIZE = 12

    // 4. DriveFlags 位掩码
    const val FLAG_UNLOCK_REQ = 0x01
    const val FLAG_ESTOP = 0x02
    const val FLAG_HANDBRAKE = 0x04
    const val FLAG_HEADLESS = 0x08
    const val FLAG_CTRL_LEASE = 0x10

    // 5. 3S 电池电压阈值（对齐 FW 1.6.1+ L6 与 FAULT_LOW_VBAT）
    const val VBAT_FULL = 12.60f
    const val VBAT_WARN_RECOVER = 10.60f
    const val VBAT_WARN_TRIGGER = 10.20f // L6 触发 + L0 亮度限幅 100
    const val VBAT_FAULT_LOW = 9.90f     // FAULT_LOW_VBAT

    // 6. 摇杆与手柄参数
    const val STICK_DEADZONE = 0.08f
    val GEAR_SPEED_RATIOS = floatArrayOf(0.35f, 0.58f, 0.80f, 1.00f)

    // 7. 蜂鸣器默认参数
    const val HORN_SHORT_FREQ = 1400
    const val HORN_SHORT_MS = 120
    const val HORN_LONG_MS = 600
}

enum class SafetyState(val code: Int, val label: String) {
    LOCKED(0, "LOCKED"),
    ARMED(1, "ARMED"),
    SOFT_BRAKE(2, "SOFT_BRAKE"),
    FAULT_LATCHED(3, "FAULT_LATCHED");

    companion object {
        fun fromCode(code: Int): SafetyState = entries.firstOrNull { it.code == code } ?: LOCKED
    }
}

enum class DriveModePreset(
    val profile: Int,
    val mode: Int,
    val headless: Boolean,
    val defaultLightMode: Int,
    val displayName: String,
    val isMecanum: Boolean
) {
    MECANUM_HEADED(0, 1, false, 0, "麦轮有头", true),
    MECANUM_HEADLESS(0, 1, true, 5, "麦轮无头", true),
    DRIFT_NORMAL(1, 2, false, 1, "漂移正常", false),
    DRIFT_FORZA(1, 3, false, 2, "Forza", false)
}

enum class MacroPreset(val macroId: Int, val title: String, val isMecanum: Boolean) {
    MEC_SPIN_360(1, "360° 原地陀螺", true),
    MEC_TURN_90(2, "90° 定角转弯", true),
    MEC_TURN_180(3, "180° 精准掉头", true),
    MEC_FIGURE_8(4, "8 字自动走位", true),
    DRIFT_DONUT(5, "定圆甜甜圈", false),
    DRIFT_J_TURN(6, "180° 甩尾掉头", false),
    DRIFT_LAUNCH(7, "弹射起步", false),
    DRIFT_SNAKE(8, "连续蛇形漂移", false)
}
