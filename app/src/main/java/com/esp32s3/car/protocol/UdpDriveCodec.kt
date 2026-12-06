package com.esp32s3.car.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class DriveFrameInput(
    val seq: Int,
    val sessionId: Long,
    val flags: Int,
    val profile: Int,
    val mode: Int,
    val gear: Int,
    val pivotCenter: Int,
    val throttle: Int,
    val brake: Int,
    val steer: Int,
    val strafe: Int,
    val tsmGain: Int,
    val macroId: Int,
    val macroSeq: Int
)

/**
 * 36 字节小端序 UDP 驾驶帧打包器 + 96-bit HMAC-SHA256 截断签名
 */
object UdpDriveCodec {
    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    fun encodeSignedFrame(input: DriveFrameInput, sessionKeyBytes: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(CarProtocolConfig.UDP_FRAME_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(CarProtocolConfig.UDP_MAGIC)                                 // 0..1
        buf.putShort((input.seq and 0xFFFF).toShort())                            // 2..3
        buf.putInt((input.sessionId and 0xFFFFFFFFL).toInt())                     // 4..7
        buf.put((input.flags and 0xFF).toByte())                                  // 8
        buf.put((input.profile and 0xFF).toByte())                                // 9
        buf.put((input.mode and 0xFF).toByte())                                   // 10
        buf.put((input.gear.coerceIn(1, 4) and 0xFF).toByte())                    // 11
        buf.put((input.pivotCenter.coerceIn(0, 2) and 0xFF).toByte())             // 12
        buf.putShort(input.throttle.coerceIn(-1000, 1000).toShort())              // 13..14
        buf.putShort(input.brake.coerceIn(0, 1000).toShort())                     // 15..16
        buf.putShort(input.steer.coerceIn(-1000, 1000).toShort())                 // 17..18
        buf.putShort(input.strafe.coerceIn(-1000, 1000).toShort())                // 19..20
        buf.put((input.tsmGain.coerceIn(0, 100) and 0xFF).toByte())               // 21
        val macroCtrl = ((input.macroSeq and 0x0F) shl 4) or (input.macroId and 0x0F)
        buf.put(macroCtrl.toByte())                                               // 22
        buf.put(0x00)                                                             // 23 rsv

        val raw = buf.array()
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(sessionKeyBytes, "HmacSHA256"))
        val digest = mac.doFinal(raw.copyOfRange(0, CarProtocolConfig.UDP_PAYLOAD_SIZE))
        System.arraycopy(digest, 0, raw, CarProtocolConfig.UDP_PAYLOAD_SIZE, CarProtocolConfig.UDP_MAC_SIZE)
        return raw
    }
}
