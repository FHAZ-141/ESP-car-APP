package com.esp32car.rc.network

import com.esp32car.rc.model.DriveInputState
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 36-byte Little-Endian UDP Control Frame Sender (50 Hz) with 96-bit (12-byte) truncated HMAC-SHA256.
 * Bit-for-bit aligned with ESP32-S3 v1.6.0 include/car_protocol.h:
 * 24-byte LE header + 12-byte truncated HMAC-SHA256 over the header = 36 bytes.
 * 每次切换 IP/重连都会重新解析 InetAddress，且在创建 DatagramSocket 后立即通过
 * [WifiNetworkBinder.bindUdpSocket] 把控制帧硬绑到车端 Wi-Fi（方案 A Socket 级绑定，
 * 不使用任何全局 bindProcessToNetwork）。
 */
class UdpDriveClient(
    private val host: String = "192.168.4.1",
    private val port: Int = 4210,
    private val wifiNetwork: WifiNetworkBinder? = null
) {
    companion object {
        const val DEFAULT_CAR_HOST = "192.168.4.1"
        const val DEFAULT_CAR_PORT = 4210
        const val FRAME_SIZE = 36
        const val HEADER_SIZE = 24
        const val MAC_SIZE = 12
    }

    private var socket: DatagramSocket? = null
    private var addr: InetAddress? = null
    private var targetHost: String = host
    private var targetPort: Int = port
    private var seq: Int = 0

    @Volatile var sessionId: Long = 0L
    @Volatile var sessionKey: ByteArray? = null

    val isOpen: Boolean get() = socket != null && addr != null

    fun currentTarget(): Pair<String, Int> = targetHost to targetPort

    /** 兼容旧调用：使用构造参数/上一次目标重新 open。 */
    fun open() = open(targetHost, targetPort, null)

    /**
     * 修复 host 硬编码 bug：每次切换 IP 或重连都重新解析 InetAddress；
     * 新建 DatagramSocket 后**立即**调用 [WifiNetworkBinder.bindUdpSocket] 定向绑定车端 Wi-Fi，
     * 再发送任何控制帧。[networkBinder] 仅保留给旧调用点，默认无需传入。
     */
    @Synchronized
    fun open(
        targetHost: String,
        targetPort: Int = DEFAULT_CAR_PORT,
        networkBinder: ((DatagramSocket) -> Unit)? = null
    ) {
        socket?.close()
        socket = null
        addr = null
        seq = 0
        val newSocket = DatagramSocket()
        // 方案 A：先绑定车端 Wi-Fi，再发包；失败时 best-effort 回退默认路由。
        wifiNetwork?.bindUdpSocket(newSocket)
        try {
            networkBinder?.invoke(newSocket)
        } catch (_: Throwable) {
            // 绑定失败仍走默认路由，避免车端网络暂未就绪时完全不可发送。
        }
        val resolved = InetAddress.getByName(targetHost) // 每次 open 重新解析，禁止缓存旧 IP
        this.targetHost = targetHost
        this.targetPort = targetPort
        this.addr = resolved
        this.socket = newSocket
    }

    @Synchronized
    fun close() {
        socket?.close()
        socket = null
        addr = null
    }

    fun buildPacketBytes(state: DriveInputState, seqVal: Int, sessId: Long, key: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0xAA55.toShort())
        buf.putShort((seqVal and 0xFFFF).toShort())
        buf.putInt((sessId and 0xFFFFFFFFL).toInt())

        var flags = 0
        if (state.unlockReq) flags = flags or 0x01
        if (state.estop)     flags = flags or 0x02
        if (state.handbrake) flags = flags or 0x04
        if (state.headless)  flags = flags or 0x08
        if (state.ctrlLease) flags = flags or 0x10
        buf.put(flags.toByte())
        buf.put(state.profile.toByte())
        buf.put(state.mode.toByte())
        buf.put(state.gear.coerceIn(1, 4).toByte())
        buf.put(state.pivotCenter.coerceIn(0, 2).toByte())
        buf.putShort(state.throttle.coerceIn(-1000, 1000).toShort())
        buf.putShort(state.brake.coerceIn(0, 1000).toShort())
        buf.putShort(state.steer.coerceIn(-1000, 1000).toShort())
        buf.putShort(state.strafe.coerceIn(-1000, 1000).toShort())
        buf.put(state.tsmGain.coerceIn(0, 100).toByte())
        val macroByte = ((state.macroSeq and 0x0F) shl 4) or (state.macroId and 0x0F)
        buf.put(macroByte.toByte())
        buf.put(0.toByte()) // rsv

        val raw = buf.array()
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        mac.update(raw, 0, 24)
        val fullTag = mac.doFinal()
        System.arraycopy(fullTag, 0, raw, 24, 12) // 96-bit MAC tag
        return raw
    }

    @Synchronized
    fun sendFrame(state: DriveInputState) {
        val key = sessionKey ?: return
        val s = socket ?: return
        val target = addr ?: return
        seq = (seq + 1) and 0xFFFF
        val payload = buildPacketBytes(state, seq, sessionId, key)
        try {
            s.send(DatagramPacket(payload, payload.size, target, targetPort))
        } catch (_: Throwable) {}
    }
}
