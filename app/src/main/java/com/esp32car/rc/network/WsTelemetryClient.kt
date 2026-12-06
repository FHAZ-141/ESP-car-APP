package com.esp32car.rc.network

import com.esp32car.rc.model.AuthErrorReason
import com.esp32car.rc.model.CarTelemetry
import com.esp32car.rc.model.SafetyState
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * 车端 WebSocket 遥测/指令客户端（ws://<ip>:81）。
 *
 * 认证帧：{"cmd":"auth","pin":pin,"force":force}
 * v1.6.0 auth_ok 携带 fw / fwCode / minVer / otaKeyReady / sessionId / sessionKey(32 位 hex)。
 * 所有新增回调均带默认值，旧调用方（仅传前 4 个回调）无需改动即可编译。
 */
class WsTelemetryClient(
    private val onAuthOk: (sessionId: Long, sessionKey: ByteArray) -> Unit,
    private val onTelemetry: (CarTelemetry) -> Unit,
    private val onOtaToken: (String) -> Unit,
    private val onStatusMsg: (String) -> Unit,
    private val onAuthError: (reason: AuthErrorReason, raw: String) -> Unit = { _, _ -> },
    private val onOtaError: (reason: String) -> Unit = { _ -> },
    private val onAck: (cmd: String) -> Unit = { _ -> },
    private val onDisconnected: (reason: String) -> Unit = { _ -> }
) {
    companion object {
        const val DEFAULT_CAR_IP = "192.168.4.1"
        const val DEFAULT_PIN = "202608"
        const val WS_PORT = 81
        /** v1.6.0 会话密钥固定 16 字节 = 32 位十六进制字符。 */
        const val SESSION_KEY_HEX_LENGTH = 32
        const val FIRMWARE_LAT_US_MIN_CODE = 160
    }

    private var client: OkHttpClient = buildClient(null)
    private var ws: WebSocket? = null

    @Volatile var lastFw: String = "--"
        private set
    @Volatile var lastFwCode: Int = 0
        private set
    @Volatile var lastMinVer: Int = 0
        private set
    @Volatile var lastOtaKeyReady: Boolean = false
        private set

    val isConnected: Boolean get() = ws != null

    /**
     * 连接小车；[socketFactory] 通常传 WifiNetworkBinder.carSocketFactory() 以绑定车端 Wi-Fi。
     * 传 null（例如车端 Wi-Fi 尚未就绪）时回退系统默认 OkHttp 路由，绝不做全局网卡绑定。
     */
    @Synchronized
    fun connect(
        ip: String = DEFAULT_CAR_IP,
        pin: String = DEFAULT_PIN,
        force: Boolean = false,
        socketFactory: SocketFactory? = null
    ) {
        disconnect()
        client = buildClient(socketFactory)
        val req = Request.Builder().url("ws://$ip:$WS_PORT").build()
        ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== this@WsTelemetryClient.ws) return
                onStatusMsg("已连入小车，正在验证 PIN...")
                webSocket.send(
                    JSONObject()
                        .put("cmd", "auth")
                        .put("pin", pin)
                        .put("force", force)
                        .toString()
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== this@WsTelemetryClient.ws) return
                try {
                    val obj = JSONObject(text)
                    when (obj.optString("type")) {
                        "auth_ok" -> {
                            val keyHex = obj.optString("sessionKey", "")
                            // 安全：先校验长度与字符集，再解析，避免 substring 越界/畸形密钥。
                            if (keyHex.length != SESSION_KEY_HEX_LENGTH || !isHex(keyHex)) {
                                onAuthError(AuthErrorReason.OTHER, text)
                                onStatusMsg("会话密钥格式异常（期望 32 位十六进制），已拒绝认证")
                                return
                            }
                            val keyBytes = ByteArray(16) { i ->
                                keyHex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                            }
                            lastFw = obj.optString("fw", "--")
                            lastFwCode = obj.optInt("fwCode", 0)
                            lastMinVer = obj.optInt("minVer", 0)
                            lastOtaKeyReady = obj.optBoolean("otaKeyReady", false)
                            onAuthOk(obj.optLong("sessionId", 0L), keyBytes)
                            onStatusMsg("会话认证通过 (v$lastFw, Code $lastFwCode)")
                        }
                        "auth_err" -> {
                            val raw = obj.optString("reason", "")
                            onAuthError(mapAuthReason(raw), text)
                            onStatusMsg("认证失败: ${raw.ifBlank { "未知原因" }}")
                        }
                        "ota_token" -> onOtaToken(obj.optString("token", ""))
                        "ota_err" -> {
                            val reason = obj.optString("reason", "unknown")
                            onOtaError(reason)
                            onStatusMsg("OTA 拒绝: $reason")
                        }
                        "err" -> {
                            val reason = obj.optString("reason", "unknown")
                            onOtaError(reason)
                            onStatusMsg("车端错误: $reason")
                        }
                        "ack" -> onAck(obj.optString("cmd", ""))
                        "tel" -> {
                            val rpmArr = obj.optJSONArray("wheelRpm")
                            val rpms = if (rpmArr != null && rpmArr.length() == 4) {
                                List(4) { rpmArr.optInt(it, 0) }
                            } else listOf(0, 0, 0, 0)
                            val fwCode = obj.optInt("fwCode", 0)
                            val latUsValid = fwCode >= FIRMWARE_LAT_US_MIN_CODE &&
                                obj.optBoolean("latUsValid", obj.has("latUs"))
                            onTelemetry(
                                CarTelemetry(
                                    connected = true,
                                    fwVersion = obj.optString("fw", "--"),
                                    fwCode = fwCode,
                                    state = SafetyState.fromCode(obj.optInt("state", 0)),
                                    profile = obj.optInt("profile", 0),
                                    mode = obj.optInt("mode", 1),
                                    gear = obj.optInt("gear", 2),
                                    pivotCenter = obj.optInt("pivot", 0),
                                    q1CmdOn = obj.optInt("q1Cmd", 0) == 1,
                                    vbatV = obj.optDouble("vbat", 0.0).toFloat(),
                                    currA = obj.optDouble("curr", 0.0).toFloat(),
                                    currSat = obj.optBoolean("currSat", false),
                                    pwrW = obj.optDouble("pwr", 0.0).toFloat(),
                                    tempC = obj.optDouble("tempC", 0.0).toFloat(),
                                    fanDutyPct = obj.optInt("fanDutyPct", 0),
                                    fanLevel = obj.optInt("fanLevel", 0),
                                    yawRateDps = obj.optDouble("yawRateDps", 0.0).toFloat(),
                                    yawEstDeg = obj.optDouble("yawEstDeg", 0.0).toFloat(),
                                    slipEstDeg = obj.optDouble("slipEstDeg", 0.0).toFloat(),
                                    wheelRpm = rpms,
                                    localLatencyUs = obj.optInt("latUs", 0),
                                    faultMask = obj.optInt("faultMask", 0),
                                    imuOk = obj.optBoolean("imuOk", true),
                                    tempOk = obj.optBoolean("tempOk", true),
                                    tiltDeg = obj.optDouble("tiltDeg", 0.0).toFloat(),
                                    inaOk = obj.optBoolean("inaOk", true),
                                    latUsValid = latUsValid
                                )
                            )
                        }
                    }
                } catch (_: Throwable) {
                    // 单帧解析异常不应中断 WebSocket 会话。
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== this@WsTelemetryClient.ws) return
                val reason = t.message ?: t::class.java.simpleName
                onDisconnected(reason)
                onStatusMsg("连接断开: $reason")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== this@WsTelemetryClient.ws) return
                onDisconnected("closed($code): $reason")
                onStatusMsg("连接已关闭 ($code): $reason")
            }
        })
    }

    fun sendJson(obj: JSONObject) { ws?.send(obj.toString()) }

    @Synchronized
    fun disconnect() {
        ws?.close(1000, "bye")
        ws = null
    }

    // ---- 便捷指令 -------------------------------------------------------------

    /** v1.6.1 set_light：mode=0..4 / bright=0..255 / turn=0..3（关闭/左/右/双闪）/ color=#RRGGBB / pattern=0..3 / speed=1..10。 */
    fun sendLight(
        mode: Int,
        bright: Int,
        turn: Int,
        color: String = "#00D4FF",
        pattern: Int = 1,
        speed: Int = 5
    ) {
        val cleanHex = normalizeHexColor(color)
        sendJson(
            JSONObject()
                .put("cmd", "set_light")
                .put("mode", mode.coerceIn(0, 4))
                .put("bright", bright.coerceIn(0, 255))
                .put("turn", turn.coerceIn(0, 3))
                .put("color", cleanHex)
                .put("pattern", pattern.coerceIn(0, 3))
                .put("speed", speed.coerceIn(1, 10))
        )
    }

    private fun normalizeHexColor(raw: String): String {
        val stripped = raw.trim().removePrefix("#").uppercase()
        return if (stripped.length == 6 && isHex(stripped)) "#$stripped" else "#00D4FF"
    }

    /** v1.6.0 set_fan：仅手动占空比 duty=0..100，不发送任何温度 / 自动温控字段。 */
    fun sendFan(duty: Int) {
        sendJson(JSONObject().put("cmd", "set_fan").put("duty", duty.coerceIn(0, 100)))
    }

    fun sendBuzzerSong() {
        sendJson(JSONObject().put("cmd", "buzzer").put("song", true))
    }

    fun sendBuzzerBeep(freq: Int, ms: Int) {
        sendJson(JSONObject().put("cmd", "buzzer").put("freq", freq).put("ms", ms))
    }

    fun sendBuzzerWarn() {
        sendJson(JSONObject().put("cmd", "buzzer").put("warn", true))
    }

    fun sendGyroCal() {
        sendJson(JSONObject().put("cmd", "gyro_cal"))
    }

    fun sendSetCred(newPin: String, newApPass: String) {
        sendJson(JSONObject().put("cmd", "set_cred").put("newPin", newPin).put("newApPass", newApPass))
    }

    fun sendReqOta() {
        sendJson(JSONObject().put("cmd", "req_ota"))
    }

    private fun buildClient(socketFactory: SocketFactory?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .pingInterval(5, TimeUnit.SECONDS)
            .connectTimeout(3, TimeUnit.SECONDS)
        if (socketFactory != null) builder.socketFactory(socketFactory)
        return builder.build()
    }

    private fun isHex(s: String): Boolean =
        s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    private fun mapAuthReason(raw: String): AuthErrorReason = when (raw.lowercase()) {
        "session_busy", "busy", "already_connected", "occupied" -> AuthErrorReason.SESSION_BUSY
        "bad_pin", "badpin", "wrong_pin", "invalid_pin", "pin_error" -> AuthErrorReason.BAD_PIN
        "locked_out", "locked", "lockout", "too_many_attempts" -> AuthErrorReason.LOCKED_OUT
        "session_taken_over", "taken_over", "kicked", "session_stolen" -> AuthErrorReason.SESSION_TAKEN_OVER
        else -> AuthErrorReason.OTHER
    }
}
