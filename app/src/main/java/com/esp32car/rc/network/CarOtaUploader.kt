package com.esp32car.rc.network

import com.esp32car.rc.updater.CachedFirmwareMeta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.FileInputStream
import java.net.Proxy
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * 将已缓存且验签通过的 ESP32-S3 .bin 以流式 multipart 推送到 POST http://<carIp>/api/ota。
 *
 * carSocketFactory 应传入 WifiNetworkBinder.carSocketFactory()（车端 Wi-Fi Network 的
 * SocketFactory；为 null 时回退默认路由），并强制 NO_PROXY，确保令牌与固件只走车端链路，
 * 绝不经过公网代理，也不做任何全局网卡绑定。
 */
class CarOtaUploader(
    private val carSocketFactory: SocketFactory? = null
) {
    @Volatile
    private var client: OkHttpClient = buildCarClient(carSocketFactory)

    private fun buildCarClient(socketFactory: SocketFactory?): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .proxy(Proxy.NO_PROXY)
            .apply { if (socketFactory != null) socketFactory(socketFactory) }
            .build()

    /** 切换车端 Wi-Fi 链路（例如车机 AP 变化后重新绑定 Network）。 */
    fun updateCarSocketFactory(socketFactory: SocketFactory?) {
        client = buildCarClient(socketFactory)
    }

    /** 仅允许 RFC1918 私网/回环地址，防止 OTA Token 与固件被投递到公网。 */
    private fun isLanIp(ip: String): Boolean {
        val seg = ip.trim().split('.')
        if (seg.size != 4) return true // 主机名等非 IPv4 字面量交由网络层解析
        val n = seg.map { it.toIntOrNull() }
        if (!n.all { v -> v != null && v >= 0 && v <= 255 }) return true
        val a = n[0]!!
        val b = n[1]!!
        return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
    }

    suspend fun uploadFirmware(
        carIp: String,
        otaToken: String,
        meta: CachedFirmwareMeta,
        onProgress: (Float) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            if (!isLanIp(carIp)) error("安全拒绝：OTA 目标 $carIp 不是局域网地址")
            val file = meta.file
            if (!file.exists()) error("本地缓存固件不存在: ${file.absolutePath}")

            // 发送前先核对本地缓存文件大小与 meta.size 一致，避免半包/损坏文件刷入车端
            val actualSize = file.length()
            if (actualSize != meta.fwSize.toLong()) {
                error("本地缓存固件大小与 meta.size 不一致: 实际 ${actualSize} B，清单 ${meta.fwSize} B，请重新缓存固件")
            }

            val ctx = currentCoroutineContext()
            val fileBody = object : RequestBody() {
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength() = actualSize
                override fun writeTo(sink: BufferedSink) {
                    try {
                        val total = actualSize.coerceAtLeast(1L)
                        var sent = 0L
                        FileInputStream(file).use { fis ->
                            val buf = ByteArray(8192)
                            while (true) {
                                ctx.ensureActive()
                                val n = fis.read(buf)
                                if (n <= 0) break
                                sink.write(buf, 0, n)
                                sent += n
                                onProgress((sent.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                        onProgress(1f)
                    } catch (e: CancellationException) {
                        throw e // 绝不吞掉协程取消
                    }
                }
            }

            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("firmware", "firmware.bin", fileBody)
                .build()

            val req = Request.Builder()
                .url("http://$carIp/api/ota")
                .header("X-OTA-Token", otaToken)
                .header("X-FW-VersionCode", meta.fwVersionCode.toString())
                .header("X-FW-MinVersionCode", meta.fwMinAllowedCode.toString())
                .header("X-FW-Size", actualSize.toString())
                .header("X-FW-SHA256", meta.fwSha256)
                .header("X-FW-SigHex", meta.fwSigHex)
                .post(multipart)
                .build()

            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("车端拒收 OTA (HTTP ${resp.code}): $bodyStr")
                }
                Result.success("固件 v${meta.fwVersion} 验签通过并写入备用分区，小车正在自动重启...")
            }
        } catch (e: CancellationException) {
            throw e // 绝不吞掉协程取消
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
