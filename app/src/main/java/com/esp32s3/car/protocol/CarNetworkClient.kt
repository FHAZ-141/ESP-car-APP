package com.esp32s3.car.protocol

import android.content.Context
import android.util.Log
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.esp32s3.car.audio.BuzzerNote
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

data class TelemetryState(
    val connected: Boolean = false,
    val telemetryStale: Boolean = true,
    val reconnecting: Boolean = false,
    val reconnectAttempt: Int = 0,
    val fw: String = "--",
    val fwCode: Int = 0,
    val minVer: Int = 161,
    val otaKeyReady: Boolean = true,
    val safetyState: SafetyState = SafetyState.LOCKED,
    val vbat: Float = 11.82f,
    val curr: Float = 0.45f,
    val currSat: Boolean = false,
    val pwr: Float = 5.3f,
    val fanDutyPct: Int = 0,
    val torqueBias: Int = 50,
    val macroId: Int = 0,
    val matrixEnabled: Boolean = false,
    /** v2.3.1：车端灯效/解锁进度回显（-1 = 无进度层，0..100 = 当前进度）。 */
    val lightProgress: Int = -1,
    val yawRateDps: Float = 0f,
    val yawEstDeg: Float = 0f,
    val slipEstDeg: Float = 0f,
    val tiltDeg: Float = 0f,
    val latUs: Int = 0,
    val faultMask: Int = 0,
    val imuOk: Boolean = true,
    val inaOk: Boolean = true,
    val tempOk: Boolean = true,
    val wheelRpm: IntArray = intArrayOf(0, 0, 0, 0),
    val lastAuthError: String? = null,
    val authLockSec: Int = 0,
    val lastOtaError: String? = null,
    val lastCmdError: String? = null,
    val lastAckCmd: String? = null
) {
    val batteryPercent: Int
        get() = (((vbat - CarProtocolConfig.VBAT_FAULT_LOW) /
            (CarProtocolConfig.VBAT_FULL - CarProtocolConfig.VBAT_FAULT_LOW)) * 100f)
            .toInt().coerceIn(0, 100)
}

/**
 * v2.3.1 流式蜂鸣器状态：由 buzzer_stream_* 的 ack/err 更新。
 * credit = 车端还能再收多少音（App 必须 credit >= 批大小 才发下一批）。
 */
data class BuzzerStreamState(
    val active: Boolean = false,
    val off: Int = 0,
    val played: Int = 0,
    val credit: Int = 0,
    val ended: Boolean = false,
    val lastErrCmd: String? = null,
    val lastErrCode: Int = 0,
    /** 每收到一条 buzzer_stream_* ack 自增；App 用它做「这一批到底回执了没」的精确判定 */
    val ackSeq: Int = 0,
    /** 车端回执标注本次 append 为重复批次（off 已被接受过），音不会重复入环 */
    val lastDup: Boolean = false,
    /**
     * 最近一条 buzzer_stream_* 回执/错误的命令名。
     * 2026-12-10 评审修正：ackSeq 对 begin/append/status/end/abort/flush 六种回执都会自增，
     * 只判 ackSeq 变化会把迟到 300 ms 的 abort/status ack 误认成本批已接受，
     * 于是 App 前移 off、车端 accepted 没动 -> 下一批被判跳号 -> 整曲 abort。
     * 判定本批回执必须同时校验 lastAckCmd == "buzzer_stream_append"。
     */
    val lastAckCmd: String? = null,
    /** 车端已接受的音符总数（append 的 ack/err 都带）；-1 表示尚未收到 */
    val accepted: Int = -1,
    /**
     * 最近一条带 sid 的回执所属的流 id（begin/append/status/end ack 都带 sid，err 不带）。
     * 2026-12-10 评审修正：上一首被 cancel 后迟到的 append ack 会落在新一轮的 before 基线之后，
     * 只判 lastAckCmd + ackSeq 会把它误认成本批已接受 -> off 前移、车端 accepted 没动
     * -> 下一批判跳号。带上 sid 比对即可挡掉跨曲迟到回执。
     */
    val sid: Long = 0L
)

/**
 * v2.3.1 MIDI 导入面板的状态（由 MainActivity 持有，抽屉只读展示）。
 * tracks: MIDI 轨摘要（原始轨号 -> 展示名），点选后由 Activity 生成 csv 回填文本框。
 */
data class BuzzerImportState(
    val busy: Boolean = false,
    val error: String? = null,
    val tracks: List<Pair<Int, String>> = emptyList(),
    val csv: String? = null
)

/** v2.3.1 车端歌单（NVS）槽位：id 1..6，最多 240 音/首 */
data class SongSlot(
    val id: Int = 0,
    val count: Int = 0,
    val name: String = ""
)

/** 车端歌单面板状态（由 buzzer_song_* 的 ack/err 更新） */
data class SongListState(
    val songs: List<SongSlot> = emptyList(),
    val status: String? = null,
    /**
     * 每次 ack/err 落库自增。
     *
     * 2026-12-10 评审：抽屉需要把 ack 里的真实音数回填到用户先看到的那句提示上，
     * 但「同一首歌连存两次」的 status 文案完全相同，只靠 status 变化做 key 收不到
     * 第二次 ack。用单调自增的 revision 做 Compose 的 LaunchedEffect key。
     */
    val revision: Long = 0L
)

/** 车端持久化的用户设定回读快照（来自 auth_ok.cfg 或 type=cfg），作为 App UI 的 Source of Truth */
data class CarRuntimeConfig(
    val lightMode: Int = 0,
    val lightBright: Int = 180,
    val lightColorHex: String = "#00D4FF",
    val lightPattern: Int = 1,
    val lightSpeed: Int = 5,
    val fanDutyReq: Int = 0,
    val torqueBias: Int = 50,
    val matrixEnabled: Boolean = false,
    val matrixColorHex: String = "#FFD600",
    val matrixRows: List<String> = MatrixPresets.EMPTY,
    /** v2.3.1：驾驶模式 → 预设灯效绑定（下标 = drive mode，-1 = 未绑定） */
    val modeLight: List<Int> = List(8) { -1 },
    /** v2.3.2-rc7：每灯效三色（mode -> [bg, primary, secondary]），来自车端 lightPalettes */
    val lightPalettes: Map<Int, List<String>> = emptyMap(),
    val syncSeq: Int = 0
)

/**
 * SoftAP 纯 Socket 级绑定（不劫持 5G 全局路由）+ WebSocket 81 + UDP 4210 + HTTP 80 OTA 统一通信层
 */
class CarNetworkClient(private val context: Context) {
    private val _telemetry = MutableStateFlow(TelemetryState())
    val telemetry: StateFlow<TelemetryState> = _telemetry
    private val _buzzerStream = MutableStateFlow(BuzzerStreamState())
    /** v2.3.1：流式蜂鸣器的 credit/played 回执（导入面板据此节流与显示进度） */
    val buzzerStream: StateFlow<BuzzerStreamState> = _buzzerStream
    private val _songList = MutableStateFlow(SongListState())
    /** v2.3.1：车端 NVS 歌单（1..6 槽位）的回读与操作结果 */
    val songList: StateFlow<SongListState> = _songList
    private val _carConfig = MutableStateFlow<CarRuntimeConfig?>(null)
    val carConfig: StateFlow<CarRuntimeConfig?> = _carConfig
    private var cfgSyncCounter = 0

    private var okHttp = OkHttpClient.Builder()
        .pingInterval(10, TimeUnit.SECONDS)
        .connectTimeout(4, TimeUnit.SECONDS)
        .build()

    @Volatile private var boundWifiNetwork: Network? = null
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private var ws: WebSocket? = null
    private var udpSocket: DatagramSocket? = null
    private var targetAddr: InetAddress = InetAddress.getByName(CarProtocolConfig.CAR_HOST)
    @Volatile var sessionId: Long = 0L
        private set
    @Volatile var sessionKeyBytes: ByteArray? = null
        private set
    @Volatile var lastOtaToken: String? = null
        private set

    // WS 自动重连（带上限指数退避，默认 force=false）
    private val reconnectExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "ws-reconnect").apply { isDaemon = true }
    }
    @Volatile private var reconnectFuture: ScheduledFuture<*>? = null
    @Volatile private var closed = false
    @Volatile private var autoReconnectSuppressed = false
    @Volatile private var lastPin: String = CarProtocolConfig.DEFAULT_PIN
    @Volatile private var lastConfirmedCarState: SafetyState? = null
    @Volatile private var reconnectAttemptCount = 0

    companion object {
        private const val RECONNECT_BASE_MS = 1000L
        private const val RECONNECT_MAX_MS = 10000L
        /** 车端单首歌单容量（NVS blob 决定，见 firmware song_store.h） */
        const val MAX_SONG_NOTES = 240
    }

    fun bindSoftApWifi() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        wifiCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                boundWifiNetwork = network
                // 仅 Socket 级绑定，严禁 bindProcessToNetwork，保留手机 5G 外网并发能力
                okHttp = okHttp.newBuilder().socketFactory(network.socketFactory).build()
                udpSocket?.let { sock -> runCatching { network.bindSocket(sock) } }
                if (!closed && !_telemetry.value.connected && !autoReconnectSuppressed) {
                    reconnectAttemptCount = 0
                    scheduleReconnect(delayOverrideMs = 200L)
                }
            }

            override fun onLost(network: Network) {
                if (boundWifiNetwork == network) boundWifiNetwork = null
            }
        }
        wifiCallback = cb
        runCatching { cm.registerNetworkCallback(req, cb) }
    }

    fun connectWebSocket(pin: String = CarProtocolConfig.DEFAULT_PIN, force: Boolean = false) {
        if (closed) return
        lastPin = pin
        autoReconnectSuppressed = false
        cancelPendingReconnect()
        val oldWs = ws
        ws = null
        oldWs?.close(1000, "reconnect")

        val request = Request.Builder().url(CarProtocolConfig.WS_URL).build()
        val newWs = okHttp.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== ws) return
                val auth = JSONObject().apply {
                    put("cmd", "auth")
                    put("pin", pin)
                    put("force", force)
                }
                webSocket.send(auth.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== ws) return
                handleWsJson(webSocket, text)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket === ws) {
                    ws = null
                    clearSessionState(authErr = null)
                    if (!closed && !autoReconnectSuppressed) {
                        scheduleReconnect()
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket === ws) {
                    ws = null
                    clearSessionState(authErr = null)
                    if (!closed && !autoReconnectSuppressed) {
                        scheduleReconnect()
                    }
                }
            }
        })
        ws = newWs
    }

    /** 用户显式点击「强制接管」或手动重连 */
    fun forceTakeoverWebSocket(pin: String = lastPin) {
        reconnectAttemptCount = 0
        connectWebSocket(pin = pin, force = true)
    }

    fun manualReconnectWebSocket(pin: String = lastPin) {
        reconnectAttemptCount = 0
        connectWebSocket(pin = pin, force = shouldAutoForceTakeover())
    }

    /** 仅在明确得知车端处于 LOCKED / FAULT_LATCHED 时，自动重连才允许 force=true */
    private fun shouldAutoForceTakeover(): Boolean =
        lastConfirmedCarState == SafetyState.LOCKED || lastConfirmedCarState == SafetyState.FAULT_LATCHED

    private fun cancelPendingReconnect() {
        reconnectFuture?.cancel(false)
        reconnectFuture = null
    }

    private fun scheduleReconnect(delayOverrideMs: Long? = null) {
        if (closed || autoReconnectSuppressed) return
        cancelPendingReconnect()
        val attempt = (++reconnectAttemptCount).coerceAtLeast(1)
        val expShift = (attempt - 1).coerceAtMost(4)
        val delayMs = delayOverrideMs ?: (RECONNECT_BASE_MS shl expShift).coerceAtMost(RECONNECT_MAX_MS)
        _telemetry.value = _telemetry.value.copy(
            connected = false,
            telemetryStale = true,
            reconnecting = true,
            reconnectAttempt = attempt
        )
        runCatching {
            reconnectFuture = reconnectExecutor.schedule({
                if (!closed && !autoReconnectSuppressed && !_telemetry.value.connected) {
                    connectWebSocket(pin = lastPin, force = shouldAutoForceTakeover())
                }
            }, delayMs, TimeUnit.MILLISECONDS)
        }
    }

    private fun clearSessionState(authErr: String?, lockSec: Int = 0) {
        sessionId = 0L
        sessionKeyBytes = null
        lastOtaToken = null
        _telemetry.value = _telemetry.value.copy(
            connected = false,
            telemetryStale = true,
            reconnecting = false,
            lastAuthError = authErr ?: _telemetry.value.lastAuthError,
            authLockSec = lockSec
        )
    }

    private fun handleWsJson(webSocket: WebSocket, text: String) {
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (obj.optString("type")) {
            "auth_ok" -> {
                val keyHex = obj.optString("sessionKey", "")
                if (keyHex.length == 32) {
                    sessionId = obj.optLong("sessionId", 0L)
                    sessionKeyBytes = UdpDriveCodec.hexToBytes(keyHex)
                } else {
                    sessionId = 0L
                    sessionKeyBytes = null
                }
                val ok = sessionKeyBytes != null && sessionId != 0L
                if (ok) {
                    reconnectAttemptCount = 0
                    cancelPendingReconnect()
                }
                _telemetry.value = _telemetry.value.copy(
                    connected = ok,
                    // 刚认证成功尚未收到首帧实时 tel 前，仍标记 telemetryStale=true，防止展示断连前的旧状态
                    telemetryStale = true,
                    reconnecting = false,
                    reconnectAttempt = 0,
                    fw = obj.optString("fw", _telemetry.value.fw),
                    fwCode = obj.optInt("fwCode", _telemetry.value.fwCode),
                    minVer = obj.optInt("minVer", 161),
                    otaKeyReady = obj.optBoolean("otaKeyReady", false),
                    lastAuthError = if (sessionKeyBytes == null) "INVALID_SESSION_KEY" else null,
                    authLockSec = 0
                )
                if (ok) {
                    val cfgObj = obj.optJSONObject("cfg")
                    if (cfgObj != null) {
                        applyCarConfigJson(cfgObj)
                    } else {
                        // 兼容不带 auth_ok.cfg 的固件：主动请求一次 get_cfg
                        requestConfig()
                    }
                    // v2.3.1：连上就回读一次车端歌单，避免抽屉沿用上次连接的旧槽位
                    sendSongList()
                }
            }
            "cfg" -> {
                applyCarConfigJson(obj)
            }
            "auth_err" -> {
                val reason = obj.optString("reason", "AUTH_ERR")
                val lockSec = obj.optInt("lockSec", if (reason == "LOCKED_OUT") 30 else 0)
                if (reason == "BAD_PIN" || reason == "SESSION_TAKEN_OVER") {
                    // 密码错误或被其他客户端接管时，停止自动重连，避免死循环锁 PIN 或互相抢占
                    autoReconnectSuppressed = true
                    cancelPendingReconnect()
                }
                clearSessionState(authErr = reason, lockSec = lockSec)
                if (reason == "SESSION_TAKEN_OVER" || reason == "MAC_FLOOD_SESSION_RESET") {
                    webSocket.close(1000, reason)
                } else if (reason == "LOCKED_OUT" && !closed) {
                    scheduleReconnect(delayOverrideMs = lockSec.coerceAtLeast(30) * 1000L)
                }
            }
            "ota_token" -> {
                lastOtaToken = obj.optString("token", null)
                _telemetry.value = _telemetry.value.copy(lastOtaError = null)
            }
            "ota_err" -> {
                lastOtaToken = null
                _telemetry.value = _telemetry.value.copy(
                    lastOtaError = obj.optString("reason", "OTA_ERR")
                )
            }
            "err" -> {
                val cmd = obj.optString("cmd", "")
                val reason = obj.optString("reason", "ERR")
                if (cmd.startsWith("buzzer_stream")) {
                    val code = obj.optInt("code", 0)
                    _buzzerStream.value = _buzzerStream.value.copy(
                        // code 5 = 车端还有一条活着的流（拒绝重复 begin），流本身仍在，
                        // 此时把 active 标 false 会让抽屉进度条误判成「已停止」。
                        active = if (code == 5) _buzzerStream.value.active else false,
                        lastErrCmd = cmd,
                        lastErrCode = code,
                        lastAckCmd = cmd,
                        accepted = obj.optInt("accepted", _buzzerStream.value.accepted),
                        ackSeq = _buzzerStream.value.ackSeq + 1,
                        lastDup = false
                    )
                }
                if (cmd.startsWith("buzzer_song")) {
                    val code = obj.optInt("code", 0)
                    _songList.value = _songList.value.copy(
                        status = "车端歌单操作失败：$cmd(code $code)",
                        revision = _songList.value.revision + 1
                    )
                }
                _telemetry.value = _telemetry.value.copy(
                    lastCmdError = if (cmd.isNotEmpty()) "$cmd:$reason" else reason
                )
            }
            "ack" -> {
                val ackCmd = obj.optString("cmd", "")
                if (ackCmd.startsWith("buzzer_stream")) {
                    val cur = _buzzerStream.value
                    val isBeginOrAppend = ackCmd == "buzzer_stream_begin" ||
                        ackCmd == "buzzer_stream_append" ||
                        ackCmd == "buzzer_stream_status"
                    _buzzerStream.value = cur.copy(
                        active = obj.optBoolean("active", isBeginOrAppend),
                        off = obj.optInt("off", cur.off),
                        played = obj.optInt("played", cur.played),
                        credit = obj.optInt("credit", cur.credit),
                        ended = obj.optBoolean("ended", ackCmd == "buzzer_stream_end" || cur.ended),
                        lastErrCmd = null,
                        lastErrCode = 0,
                        lastAckCmd = ackCmd,
                        accepted = obj.optInt("accepted", cur.accepted),
                        sid = obj.optLong("sid", cur.sid),
                        ackSeq = cur.ackSeq + 1,
                        lastDup = obj.optInt("dup", 0) != 0
                    )
                }
                if (ackCmd == "buzzer_song_list") {
                    val arr = obj.optJSONArray("songs")
                    val list = ArrayList<SongSlot>()
                    for (i in 0 until (arr?.length() ?: 0)) {
                        val o = arr?.optJSONObject(i) ?: continue
                        list.add(
                            SongSlot(
                                id = o.optInt("id", 0),
                                count = o.optInt("count", 0),
                                name = o.optString("name", "")
                            )
                        )
                    }
                    _songList.value = SongListState(
                        songs = list,
                        status = if (list.isEmpty()) "车端歌单为空" else "车端歌单：${list.size} 首",
                        revision = _songList.value.revision + 1
                    )
                } else if (ackCmd == "buzzer_song_save") {
                    val id = obj.optInt("id", 0)
                    val cnt = obj.optInt("count", 0)
                    val ms = obj.optInt("ms", 0)
                    _songList.value = _songList.value.copy(
                        status = "已保存到槽位 $id：$cnt 个音 / $ms ms",
                        revision = _songList.value.revision + 1
                    )
                } else if (ackCmd == "buzzer_song_play") {
                    val id = obj.optInt("id", 0)
                    val cnt = obj.optInt("count", 0)
                    val ms = obj.optInt("ms", 0)
                    _songList.value = _songList.value.copy(
                        status = "槽位 $id 正在播放：$cnt 个音 / $ms ms",
                        revision = _songList.value.revision + 1
                    )
                } else if (ackCmd == "buzzer_song_delete") {
                    _songList.value = _songList.value.copy(
                        status = "已删除槽位 ${obj.optInt("id", 0)}",
                        revision = _songList.value.revision + 1
                    )
                }
                _telemetry.value = _telemetry.value.copy(
                    lastAckCmd = ackCmd,
                    lastCmdError = null
                )
            }
            "tel" -> {
                val rpmArr = obj.optJSONArray("wheelRpm")
                val rpms = IntArray(4) { idx -> rpmArr?.optInt(idx, 0) ?: 0 }
                val parsedState = SafetyState.fromCode(obj.optInt("state", 0))
                lastConfirmedCarState = parsedState
                _telemetry.value = _telemetry.value.copy(
                    connected = true,
                    telemetryStale = false,
                    reconnecting = false,
                    fw = obj.optString("fw", _telemetry.value.fw),
                    fwCode = obj.optInt("fwCode", _telemetry.value.fwCode),
                    safetyState = parsedState,
                    vbat = obj.optDouble("vbat", 11.8).toFloat(),
                    curr = obj.optDouble("curr", 0.0).toFloat(),
                    currSat = obj.optBoolean("currSat", false),
                    pwr = obj.optDouble("pwr", 0.0).toFloat(),
                    fanDutyPct = obj.optInt("fanDutyPct", 0),
                    torqueBias = obj.optInt("torqueBias", _telemetry.value.torqueBias),
                    macroId = obj.optInt("macroId", 0),
                    matrixEnabled = obj.optBoolean("matrixEn", _telemetry.value.matrixEnabled),
            lightProgress = obj.optInt("lp", _telemetry.value.lightProgress),
                    yawRateDps = obj.optDouble("yawRateDps", 0.0).toFloat(),
                    yawEstDeg = obj.optDouble("yawEstDeg", 0.0).toFloat(),
                    slipEstDeg = obj.optDouble("slipEstDeg", 0.0).toFloat(),
                    tiltDeg = obj.optDouble("tiltDeg", 0.0).toFloat(),
                    latUs = obj.optInt("latUs", 0),
                    faultMask = obj.optInt("faultMask", 0),
                    imuOk = obj.optBoolean("imuOk", true),
                    inaOk = obj.optBoolean("inaOk", true),
                    tempOk = obj.optBoolean("tempOk", true),
                    wheelRpm = rpms
                )
            }
        }
    }

    fun sendUdpDrive(input: DriveFrameInput) {
        val key = sessionKeyBytes ?: return
        val sid = sessionId
        if (sid == 0L || !_telemetry.value.connected) return
        val bytes = UdpDriveCodec.encodeSignedFrame(input.copy(sessionId = sid), key)
        if (udpSocket == null || udpSocket!!.isClosed) {
            val sock = DatagramSocket()
            boundWifiNetwork?.let { runCatching { it.bindSocket(sock) } }
            udpSocket = sock
        }
        val packet = DatagramPacket(bytes, bytes.size, targetAddr, CarProtocolConfig.UDP_DRIVE_PORT)
        runCatching { udpSocket?.send(packet) }
    }

    fun requestConfig() {
        ws?.send(JSONObject().put("cmd", "get_cfg").toString())
    }

    private fun applyCarConfigJson(cfgObj: JSONObject) {
        val rowsArr = cfgObj.optJSONArray("matrixRows")
        val rows = if (rowsArr != null && rowsArr.length() == 4) {
            List(4) { idx ->
                val raw = rowsArr.optString(idx, "000000000000000000")
                raw.padEnd(18, '0').take(18)
            }
        } else {
            _carConfig.value?.matrixRows ?: MatrixPresets.EMPTY
        }
        val prev = _carConfig.value ?: CarRuntimeConfig()
        val modeLightArr = cfgObj.optJSONArray("modeLight")
        val modeLight = if (modeLightArr != null) {
            List(8) { idx -> modeLightArr.optInt(idx, -1).let { if (it in 0..11) it else -1 } }
        } else {
            prev.modeLight
        }
        val palArr = cfgObj.optJSONArray("lightPalettes")
        val palMap: Map<Int, List<String>> = if (palArr != null && palArr.length() > 0) {
            buildMap {
                for (i in 0 until palArr.length()) {
                    val o = palArr.optJSONObject(i) ?: continue
                    val m = o.optInt("mode", -1)
                    if (m !in 0..11) continue
                    put(
                        m,
                        listOf(
                            o.optString("bg", "#000000").ifBlank { "#000000" },
                            o.optString("primary", "#00D4FF").ifBlank { "#00D4FF" },
                            o.optString("secondary", "#000000").ifBlank { "#000000" }
                        )
                    )
                }
            }
        } else {
            prev.lightPalettes
        }
        _carConfig.value = CarRuntimeConfig(
            lightMode = cfgObj.optInt("lightMode", prev.lightMode).coerceIn(0, 11),
            lightBright = cfgObj.optInt("lightBright", prev.lightBright).coerceIn(0, 255),
            lightColorHex = cfgObj.optString("lightColor", prev.lightColorHex).ifBlank { prev.lightColorHex },
            lightPattern = cfgObj.optInt("lightPattern", prev.lightPattern).coerceIn(0, 3),
            lightSpeed = cfgObj.optInt("lightSpeed", prev.lightSpeed).coerceIn(1, 10),
            fanDutyReq = cfgObj.optInt("fanDutyReq", prev.fanDutyReq).coerceIn(0, 100),
            torqueBias = cfgObj.optInt("torqueBias", prev.torqueBias).coerceIn(0, 100),
            matrixEnabled = cfgObj.optBoolean("matrixEn", prev.matrixEnabled),
            matrixColorHex = cfgObj.optString("matrixColor", prev.matrixColorHex).ifBlank { prev.matrixColorHex },
            matrixRows = rows,
            modeLight = modeLight,
            lightPalettes = palMap,
            syncSeq = ++cfgSyncCounter
        )
    }

    /**
     * 灯光设定。
     *
     * [persist] 是 v2.3.0 的会话主题开关（固件批次 9 起识别）：
     * - `null`（默认）：不发该字段，让车端按自身规则处理（现役固件 = 写 car_ui）；
     * - `false`：只改车端 RAM 里的会话主题，不写 NVS，重启后回到已保存灯效；
     * - `true`：显式持久化，只有用户在界面上点「应用推荐灯效 / 保存为默认灯效」时才用。
     *
     * 注意：`false` 只有在车端固件支持该字段时才是"不持久"语义。
     * 老固件会忽略未知字段并按默认规则写 car_ui，所以切驾驶模式时不要盲目下发
     * `persist = false`（只有用户显式「应用推荐灯效 / 保存为默认灯效」才传 true）。
     */
    /**
     * @param mode 传 null = 「这次不动灯效模式」（只调亮度/转向/双闪时必须传 null）。
     *             否则 App 里那份可能过期的 uiLightModeState 会把车端刚套用的自定义
     *             灯效覆盖回默认（B-003）；固件 `doc["mode"] | uiCfg.lightMode` 会保留现值。
     */
    fun sendLight(
        mode: Int?,
        bright: Int,
        turn: Int,
        colorHex: String = "#00D4FF",
        pattern: Int = 1,
        speed: Int = 5,
        persist: Boolean? = null
    ) {
        val json = JSONObject().apply {
            put("cmd", "set_light")
            if (mode != null) put("mode", mode.coerceIn(0, 11))
            put("bright", bright.coerceIn(0, 255))
            put("turn", turn.coerceIn(0, 3))
            put("color", colorHex)
            put("pattern", pattern.coerceIn(0, 3))
            put("speed", speed.coerceIn(1, 10))
            if (persist != null) put("persist", persist)
        }
        // B-003 诊断：手机侧也能看到发了什么（adb logcat -s CarNet）
        Log.i("CarNet", "sendLight mode=${mode ?: "keep"} turn=${turn.coerceIn(0, 3)} " +
            "bright=$bright persist=${persist ?: "default"} color=$colorHex " +
            "pattern=$pattern speed=$speed")
        ws?.send(json.toString())
    }

    /**
     * v2.3.2-rc7：单个灯效的三色配色。
     * [reset] = true 时只恢复该灯效（[mode] 为 null 则恢复全部）。
     * 传 null 的通道表示「这一路不改」。
     */
    fun sendLightPalette(
        mode: Int?,
        bg: String? = null,
        primary: String? = null,
        secondary: String? = null,
        reset: Boolean = false,
        persist: Boolean = true
    ) {
        val json = JSONObject().apply {
            put("cmd", "set_light_pal")
            if (mode != null) put("mode", mode.coerceIn(0, 11))
            if (reset) {
                put("reset", true)
            } else {
                bg?.let { put("bg", it) }
                primary?.let { put("primary", it) }
                secondary?.let { put("secondary", it) }
            }
            put("persist", persist)
        }
        Log.i("CarNet", "sendLightPalette mode=${mode ?: "all"} reset=$reset bg=$bg pri=$primary sec=$secondary")
        ws?.send(json.toString())
    }

    fun sendMatrixSign(enable: Boolean, colorHex: String, rows: List<String>) {
        val json = JSONObject().apply {
            put("cmd", "set_matrix")
            put("enable", enable)
            put("color", colorHex)
            put("rows", JSONArray(rows))
        }
        ws?.send(json.toString())
    }

    fun sendFan(duty: Int) {
        ws?.send(JSONObject().put("cmd", "set_fan").put("duty", duty.coerceIn(0, 100)).toString())
    }

    fun sendBuzzer(freq: Int? = null, ms: Int? = null, warn: Boolean = false, song: Boolean = false) {
        val json = JSONObject().put("cmd", "buzzer")
        when {
            warn -> json.put("warn", true)
            song -> json.put("song", true)
            else -> {
                json.put("freq", freq ?: CarProtocolConfig.HORN_SHORT_FREQ)
                json.put("ms", ms ?: CarProtocolConfig.HORN_SHORT_MS)
            }
        }
        ws?.send(json.toString())
    }

    /** v2.2 自定义蜂鸣器音符序列（最多 128 个，f=0 为休止符） */
    fun sendBuzzerSequence(notes: List<Pair<Int, Int>>) {
        val arr = JSONArray()
        // v2.3.2：一次性 seq 上限提到 512（固件 BUZZER_MAX_SEQ）
        notes.take(512).forEach { (freq, durMs) ->
            arr.put(JSONObject().put("f", freq.coerceIn(0, 8000)).put("ms", durMs.coerceIn(0, 5000)))
        }
        ws?.send(JSONObject().put("cmd", "buzzer_seq").put("notes", arr).toString())
    }

    // ---------------- v2.3.1 流式蜂鸣器（buzzer_stream_*） ----------------

    /**
     * 开一个流。sid 由 App 生成（建议 System.currentTimeMillis() and 0xFFFFFFFF，非 0），
     * total = 总音符数（只用于 UI 提示，固件不读；整首长度不限，受 credit 流控约束）。
     * 车端回 ack{credit, played, sid}。
     */
    fun buzzerStreamBegin(sid: Long, total: Int) {
        ws?.send(
            JSONObject()
                .put("cmd", "buzzer_stream_begin")
                .put("sid", sid and 0xFFFFFFFFL)
                .put("total", total.coerceAtLeast(1))
                .toString()
        )
    }

    /** 追加一批（服务端上限 64；off 是该批第一个音在整首里的绝对下标） */
    fun buzzerStreamAppend(sid: Long, off: Int, notes: List<BuzzerNote>) {
        if (notes.isEmpty()) return
        val arr = JSONArray()
        notes.take(64).forEach { n ->
            arr.put(
                JSONObject()
                    .put("f", n.freqHz.coerceIn(0, 8000))
                    .put("ms", n.durationMs.coerceIn(1, 5000))
            )
        }
        ws?.send(
            JSONObject()
                .put("cmd", "buzzer_stream_append")
                .put("sid", sid and 0xFFFFFFFFL)
                .put("off", off.coerceAtLeast(0))
                .put("notes", arr)
                .toString()
        )
    }

    /** 查一下车端缓冲/credit（断线重连后用来对齐，不必重发整首） */
    fun buzzerStreamStatus(sid: Long) {
        ws?.send(
            JSONObject()
                .put("cmd", "buzzer_stream_status")
                .put("sid", sid and 0xFFFFFFFFL)
                .toString()
        )
    }

    /** 声明"没有更多了"：车端会播放完缓冲再结束 */
    fun buzzerStreamEnd(sid: Long) {
        ws?.send(
            JSONObject()
                .put("cmd", "buzzer_stream_end")
                .put("sid", sid and 0xFFFFFFFFL)
                .toString()
        )
    }

    /** 中止播放并丢弃缓冲（用户停止 / ESTOP 场景） */
    fun buzzerStreamAbort(sid: Long) {
        ws?.send(
            JSONObject()
                .put("cmd", "buzzer_stream_abort")
                .put("sid", sid and 0xFFFFFFFFL)
                .toString()
        )
    }

    /** 只清空缓冲、不回拍子，用于重连后清残留音 */
    fun buzzerStreamFlush(sid: Long) {
        ws?.send(
            JSONObject()
                .put("cmd", "buzzer_stream_flush")
                .put("sid", sid and 0xFFFFFFFFL)
                .toString()
        )
    }

    fun resetBuzzerStreamState() {
        _buzzerStream.value = BuzzerStreamState()
    }

    /**
     * 清掉挂着的错误标记（lastErrCmd/lastErrCode）。
     * 2026-12-10 评审修正：err 之后没有任何后续 ack 之前，lastErrCmd 会一直挂着；
     * 而 credit 闸门条件是「lastErrCmd != null || credit >= n」，于是跳号（code 9）回退后
     * 的下一轮闸门首轮即真、紧接着判 lastErrCmd != null 直接 abort 整曲 —— 回退重发逻辑
     * 变成了死代码。凡是「已经消化掉这个错误」的地方（跳号回退、err 5 后重试 begin）都必须先清。
     */
    fun clearBuzzerStreamError() {
        val cur = _buzzerStream.value
        if (cur.lastErrCmd != null || cur.lastErrCode != 0) {
            _buzzerStream.value = cur.copy(lastErrCmd = null, lastErrCode = 0)
        }
    }

    // ---------------- v2.3.1 车端歌单（NVS，buzzer_song_*） ----------------

    /** 把已解析好的音符序列存进车端 1..6 号槽位 */
    fun sendSongSave(id: Int, name: String, notes: List<BuzzerNote>) {
        val arr = JSONArray()
        notes.take(MAX_SONG_NOTES).forEach { n ->
            arr.put(JSONObject().put("f", n.freqHz.coerceIn(0, 8000)).put("ms", n.durationMs.coerceIn(1, 5000)))
        }
        ws?.send(
            JSONObject()
                .put("cmd", "buzzer_song_save")
                .put("id", id.coerceIn(1, 6))
                .put("name", name.take(31))
                .put("notes", arr)
                .toString()
        )
    }

    fun sendSongPlay(id: Int) {
        ws?.send(JSONObject().put("cmd", "buzzer_song_play").put("id", id.coerceIn(1, 6)).toString())
    }

    fun sendSongDelete(id: Int) {
        ws?.send(JSONObject().put("cmd", "buzzer_song_delete").put("id", id.coerceIn(1, 6)).toString())
    }

    fun sendSongList() {
        ws?.send(JSONObject().put("cmd", "buzzer_song_list").toString())
    }

    fun sendTorqueBias(frontPct: Int) {
        ws?.send(JSONObject().put("cmd", "set_torque_bias").put("frontPct", frontPct.coerceIn(0, 100)).toString())
    }

    /** v2.3.1：下发「驾驶模式 → 预设灯效」绑定（binds[driveMode] = 0..11，-1 = 不绑定） */
    fun sendModeLightBinds(binds: List<Int>) {
        val arr = JSONArray()
        binds.take(8).forEach { v -> arr.put(if (v in 0..11) v else -1) }
        ws?.send(JSONObject().put("cmd", "set_mode_light").put("binds", arr).toString())
    }

    fun sendHeadlessZero() {
        ws?.send(JSONObject().put("cmd", "headless_zero").toString())
    }

    /**
     * v2.3.1 解锁进度：App 长按解锁期间持续下发 0..100，固件用两条底灯显示进度。
     * pct < 0 表示取消（松手/放弃），固件立刻关闭进度层。
     */
    fun sendUnlockProgress(pct: Int) {
        ws?.send(
            JSONObject()
                .put("cmd", "unlock_progress")
                .put("pct", pct.coerceIn(-1, 100))
                .toString()
        )
    }

    fun sendGyroCal() {
        ws?.send(JSONObject().put("cmd", "gyro_cal").toString())
    }

    fun sendSetCred(newPin: String, newApPass: String) {
        ws?.send(JSONObject().put("cmd", "set_cred").put("newPin", newPin).put("newApPass", newApPass).toString())
    }

    fun requestOtaToken() {
        val tel = _telemetry.value
        if (!tel.connected) {
            _telemetry.value = tel.copy(lastOtaError = "NOT_CONNECTED")
            return
        }
        if (!tel.otaKeyReady) {
            _telemetry.value = tel.copy(lastOtaError = "OTA_PUBKEY_NOT_CONFIGURED")
            return
        }
        lastOtaToken = null
        ws?.send(JSONObject().put("cmd", "req_ota").toString())
    }

    fun uploadSignedOtaResult(
        firmwareBytes: ByteArray,
        token: String,
        fwVersionCode: Int,
        minVersionCode: Int,
        sha256Hex: String,
        ecdsaSigHex: String
    ): Result<String> {
        val tel = _telemetry.value
        if (!tel.otaKeyReady) return Result.failure(IllegalStateException("OTA_PUBKEY_NOT_CONFIGURED"))
        if (fwVersionCode < tel.minVer) return Result.failure(IllegalArgumentException("ROLLBACK_BLOCKED($fwVersionCode<${tel.minVer})"))
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("firmware", "firmware.bin", firmwareBytes.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        val req = Request.Builder()
            .url(CarProtocolConfig.OTA_URL)
            .header("X-OTA-Token", token)
            .header("X-FW-VersionCode", fwVersionCode.toString())
            .header("X-FW-MinVersionCode", minVersionCode.toString())
            .header("X-FW-Size", firmwareBytes.size.toString())
            .header("X-FW-SHA256", sha256Hex.lowercase())
            .header("X-FW-SigHex", ecdsaSigHex)
            .post(body)
            .build()
        lastOtaToken = null // 一次性令牌发出即清空
        return runCatching {
            okHttp.newCall(req).execute().use { resp ->
                val respBody = resp.body?.string().orEmpty()
                if (resp.isSuccessful) respBody.ifBlank { "OK" }
                else {
                    val errMsg = "HTTP_${resp.code}:${respBody.take(120)}"
                    _telemetry.value = _telemetry.value.copy(lastOtaError = errMsg)
                    throw IllegalStateException(errMsg)
                }
            }
        }
    }

    fun uploadSignedOta(
        firmwareBytes: ByteArray,
        token: String,
        fwVersionCode: Int,
        minVersionCode: Int,
        sha256Hex: String,
        ecdsaSigHex: String
    ): Boolean = uploadSignedOtaResult(
        firmwareBytes, token, fwVersionCode, minVersionCode, sha256Hex, ecdsaSigHex
    ).isSuccess

    fun close() {
        closed = true
        autoReconnectSuppressed = true
        cancelPendingReconnect()
        runCatching { reconnectExecutor.shutdownNow() }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        wifiCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        wifiCallback = null
        boundWifiNetwork = null
        ws?.close(1000, "dispose")
        ws = null
        udpSocket?.close()
        udpSocket = null
        clearSessionState(authErr = null)
    }
}
