package com.esp32s3.car.protocol

import com.esp32s3.car.BuildConfig

/**
 * 集中式协议与参数配置表（唯一参数入口，后续改端口/PIN/挡位/更新地址只改此文件）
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
    const val FLAG_USER_LOCK = 0x20 // 用户主动安静锁车 -> STATE_LOCKED（不触发 FAULT_LATCHED / L7 红闪）

    // 5. 3S 电池电压阈值（对齐 FW 1.6.1+ L6 与 FAULT_LOW_VBAT）
    const val VBAT_FULL = 12.60f
    const val VBAT_WARN_RECOVER = 10.60f
    const val VBAT_WARN_TRIGGER = 10.20f // L6 触发 + L0 亮度限幅 100
    const val VBAT_FAULT_LOW = 9.90f     // FAULT_LOW_VBAT

    // 6. 摇杆与手柄参数
    const val STICK_DEADZONE = 0.08f
    // [T-013] 与固件 ControlParams::gearScale 对齐（G1..G4 = 0.45/0.65/0.85/1.00）。
    // 旧值 0.35/0.58/0.80 是固件里从未生效的那一套，导致转速条基准偏低。
    val GEAR_SPEED_RATIOS = floatArrayOf(0.45f, 0.65f, 0.85f, 1.00f)

    // 7. 蜂鸣器默认参数
    const val HORN_SHORT_FREQ = 1400
    const val HORN_SHORT_MS = 120
    const val HORN_LONG_MS = 600

    // 8. App 自身更新清单地址（与车端 SoftAP 解耦，外网环境拉取比对 versionCode）
    val APP_VERSION_NAME: String = BuildConfig.VERSION_NAME
    val APP_VERSION_CODE: Int = BuildConfig.VERSION_CODE
    const val APP_UPDATE_MANIFEST_URL =
        "https://github.com/FHAZ-141/ESP-car-APP/releases/latest/download/manifest.json"

    // 9. 120fps 高刷渲染与 20Hz 遥测平滑插值参数
    const val TARGET_UI_FPS = 120f
    const val TELEMETRY_SMOOTH_RATE = 24f // 20Hz -> 120fps 指数平滑系数

    // 10. 12 种基础灯效名称（严格对应 FW lighting_engine.cpp mode 0..11）
    val LIGHT_MODE_NAMES = listOf(
        "0 穹光呼吸",
        "1 星轨流光",
        "2 夜雨烈焰",
        "3 警灯双闪",
        "4 自定义",
        "5 赛博脉冲",
        "6 极光波浪",
        "7 赛道遥测",
        "8 参量像素",
        "9 矩阵微雨",
        "10 骑士扫描",
        "11 离心光翼"
    )

    // 11. 9 位故障掩码说明（严格对应 FW car_state.h FaultBits 0x0001..0x0100）
    val FAULT_BIT_LABELS = listOf(
        0x0001 to "ESTOP 软急停锁存",
        0x0002 to "UDP 通信超时 (1.5s)",
        0x0004 to "翻滚倾角保护 (>55°)",
        0x0008 to "3S 欠压告警 (<9.90V)",
        0x0010 to "INA226 电流饱和 (>8.05A)",
        0x0020 to "IMU 离线 (TSM/无头关闭, 60%限速)",
        0x0040 to "温度传感器离线 (提示)",
        0x0080 to "INA226 离线 (50%限速)",
        0x0100 to "控制租约丢失 (退后台/手柄断开)",
        0x0200 to "编码器失步/堵转保护 (单轮切断)"
    )

    fun decodeFaults(mask: Int): List<String> =
        FAULT_BIT_LABELS.filter { (bit, _) -> (mask and bit) != 0 }.map { it.second }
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
    // 麦轮枚举保留用于协议向后兼容，常规 UI 默认隐藏
    MECANUM_HEADED(0, 1, false, 0, "麦轮有头", true),
    MECANUM_HEADLESS(0, 1, true, 5, "麦轮无头", true),
    DRIFT_STREET(1, 4, false, 0, "普通模式", false),
    DRIFT_NORMAL(1, 2, false, 1, "漂移正常", false),
    DRIFT_FORZA(1, 3, false, 2, "Forza", false);

    companion object {
        /** 下版常规 UI 仅提供三种漂移胎模式，默认普通模式 */
        val VISIBLE_MODES: List<DriveModePreset> = listOf(DRIFT_STREET, DRIFT_NORMAL, DRIFT_FORZA)
    }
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
