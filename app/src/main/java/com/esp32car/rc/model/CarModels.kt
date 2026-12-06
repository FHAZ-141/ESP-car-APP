package com.esp32car.rc.model

enum class SafetyState(val code: Int, val label: String) {
    LOCKED(0, "已锁定 (Q1断)"),
    ARMED(1, "已解锁 (可行驶)"),
    SOFT_BRAKE(2, "平滑软刹"),
    FAULT_LATCHED(3, "故障锁存 (Q1断)");
    companion object { fun fromCode(c: Int) = entries.firstOrNull { it.code == c } ?: LOCKED }
}

/** 默认 GitHub Releases 清单地址（多车配置与新档案的默认值）。 */
const val DEFAULT_GH_MANIFEST_URL =
    "https://github.com/FHAZ-141/ESP-car-APP/releases/latest/download/manifest.json"

/** 标注为不可变，便于 Compose 跳过稳定参数的重组。 */
@androidx.compose.runtime.Immutable
data class CarTelemetry(
    val connected: Boolean = false,
    val fwVersion: String = "--",
    val fwCode: Int = 0,
    val state: SafetyState = SafetyState.LOCKED,
    val profile: Int = 0,          // 0=Mecanum, 1=Drift
    val mode: Int = 1,             // 1=MecStd, 2=DriftNormal, 3=DriftForza
    val gear: Int = 2,             // 1..4
    val pivotCenter: Int = 0,      // 0=Center, 1=Front, 2=Rear
    val q1CmdOn: Boolean = false,
    val vbatV: Float = 0f,
    val currA: Float = 0f,
    val currSat: Boolean = false,
    val pwrW: Float = 0f,
    val tempC: Float = 0f,
    val fanDutyPct: Int = 0,       // 2-wire fan: PWM duty only, NO RPM
    val fanLevel: Int = 0,         // 0=Off, 1=Mid, 2=Full
    val yawRateDps: Float = 0f,
    val yawEstDeg: Float = 0f,     // Estimated relative yaw
    val slipEstDeg: Float = 0f,    // Estimated slip angle
    val wheelRpm: List<Int> = listOf(0, 0, 0, 0),
    val localLatencyUs: Int = 0,
    val faultMask: Int = 0,
    val imuOk: Boolean = true,
    val tempOk: Boolean = true,
    /** v1.6.0 新增：车身倾角（度），fwCode < 160 时保持 0。 */
    val tiltDeg: Float = 0f,
    /** v1.6.0 新增：INA226 电流采样在线（false 表示采样异常/离线）。 */
    val inaOk: Boolean = true,
    /** v1.6.0 新增：本地时延统计有效；仅 fwCode >= 160 时由 WS 解析置 true。 */
    val latUsValid: Boolean = false
) {
    /** 四轮 RPM 便捷 getter（顺序：左前 / 右前 / 左后 / 右后）。 */
    val rpmFl: Int get() = wheelRpm.getOrNull(0) ?: 0
    val rpmFr: Int get() = wheelRpm.getOrNull(1) ?: 0
    val rpmRl: Int get() = wheelRpm.getOrNull(2) ?: 0
    val rpmRr: Int get() = wheelRpm.getOrNull(3) ?: 0
    fun wheelRpmAt(index: Int): Int = wheelRpm.getOrNull(index) ?: 0
}

data class DriveInputState(
    val throttle: Int = 0,         // -1000..+1000
    val brake: Int = 0,            // 0..1000
    val steer: Int = 0,            // -1000..+1000 (+ left)
    val strafe: Int = 0,           // -1000..+1000
    val unlockReq: Boolean = false,
    val estop: Boolean = false,
    val handbrake: Boolean = false,
    val headless: Boolean = false,
    val ctrlLease: Boolean = false, // Bit 4: 安全红线——默认无租约；仅显式解锁脉冲才置 true，手柄断开/退后台立即清零
    val profile: Int = 0,
    val mode: Int = 1,
    val gear: Int = 2,
    val pivotCenter: Int = 0,
    val tsmGain: Int = 50,
    val macroId: Int = 0,
    val macroSeq: Int = 0
)

/** WebSocket 鉴权失败原因（与车端 auth_err.reason 对应）。 */
enum class AuthErrorReason {
    SESSION_BUSY,        // 已有会话占用，可尝试 force=true 接管
    BAD_PIN,             // PIN 错误
    LOCKED_OUT,          // 连续失败被临时锁定
    SESSION_TAKEN_OVER,  // 本会话被其它客户端接管/踢下线
    OTHER                // 其它/未知原因
}

/** 车端 OTA 流程状态机。 */
enum class OtaState {
    IDLE,
    REQ_TOKEN,
    TOKEN_RECEIVED,
    UPLOADING,
    DONE,
    FAILED
}

/** 一辆车的完整连接与更新配置（由 CarProfileRepository 持久化）。 */
data class CarProfile(
    val id: String = "default",
    val name: String = "默认小车",
    val carIp: String = "192.168.4.1",
    val pin: String = "",
    val useLanSource: Boolean = false,
    val ghManifestUrl: String = DEFAULT_GH_MANIFEST_URL,
    val mirrorPrefix: String = "https://ghfast.top/",
    val useMirror: Boolean = true,
    val lanManifestUrl: String = "http://192.168.31.100:8080/manifest.json",
    val deviceLabel: String = ""
)

data class UpdateManifest(
    val appVersionCode: Int,
    val appVersionName: String,
    val apkUrl: String,
    val apkSha256: String,
    val appChangelog: String,
    val fwVersion: String,
    val fwVersionCode: Int,
    val fwMinAllowedCode: Int,
    val fwSize: Int,
    val fwBinUrl: String,
    val fwSha256: String,
    val fwSigHex: String,
    val fwChangelog: String
)
