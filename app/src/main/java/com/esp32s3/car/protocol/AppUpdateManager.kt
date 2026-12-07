package com.esp32s3.car.protocol

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class AppReleaseInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val changelog: String
)

/**
 * App 自身更新管理器（与车端 SoftAP 解耦，走系统外网/移动数据）
 * 兼容仓库 manifest.json (`app.{...}`) 与扁平 manifest 两种格式。
 */
class AppUpdateManager(private val context: Context) {
    private val internetClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun hasInternetConnection(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun checkUpdate(manifestUrl: String = CarProtocolConfig.APP_UPDATE_MANIFEST_URL): Result<AppReleaseInfo?> {
        if (!manifestUrl.startsWith("https://", ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("更新清单地址必须使用 HTTPS"))
        }
        if (!hasInternetConnection()) {
            return Result.failure(IllegalStateException("当前仅连车端无外网 Wi-Fi，请切回外网或移动数据后检查更新"))
        }
        return runCatching {
            val req = Request.Builder().url(manifestUrl).get().build()
            internetClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("清单拉取失败: HTTP ${resp.code}")
                val raw = resp.body?.string().orEmpty()
                val root = JSONObject(raw)
                val appObj = root.optJSONObject("app") ?: root
                val code = appObj.optInt("versionCode", 0)
                val name = appObj.optString("versionName", "")
                val url = appObj.optString("apkUrl", "")
                val sha = appObj.optString("sha256", "").trim().lowercase()
                val log = appObj.optString("changelog", "")
                if (code <= 0 || url.isBlank()) error("更新清单缺少 versionCode 或 apkUrl")
                if (!url.startsWith("https://", ignoreCase = true)) error("APK 下载地址必须使用 HTTPS")
                if (!sha.matches(Regex("^[0-9a-f]{64}$"))) error("更新清单缺少合法的 64 位 SHA-256 校验值")
                if (code <= CarProtocolConfig.APP_VERSION_CODE) {
                    null // 已是最新
                } else {
                    AppReleaseInfo(code, name, url, sha, log)
                }
            }
        }
    }

    fun downloadAndVerifyApk(
        info: AppReleaseInfo,
        onProgress: (Int) -> Unit = {}
    ): Result<File> {
        if (!hasInternetConnection()) {
            return Result.failure(IllegalStateException("无外网连接，请切回外网或移动数据"))
        }
        return runCatching {
            val outDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val outFile = File(outDir, "esp32s3_car_v${info.versionName}.apk")
            val req = Request.Builder().url(info.apkUrl).get().build()
            internetClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("APK 下载失败: HTTP ${resp.code}")
                val body = resp.body ?: error("APK 响应为空")
                val total = body.contentLength()
                val md = MessageDigest.getInstance("SHA-256")
                body.byteStream().use { input ->
                    outFile.outputStream().use { output ->
                        val buf = ByteArray(16 * 1024)
                        var readTotal = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            md.update(buf, 0, n)
                            readTotal += n
                            if (total > 0) {
                                onProgress(((readTotal * 100L) / total).toInt().coerceIn(0, 100))
                            }
                        }
                    }
                }
                val actualSha = md.digest().joinToString("") { "%02x".format(it) }
                if (!info.sha256.matches(Regex("^[0-9a-f]{64}$")) || actualSha != info.sha256) {
                    outFile.delete()
                    error("APK SHA-256 校验不通过或缺失，已中止安装")
                }
                onProgress(100)
                outFile
            }
        }
    }

    fun launchInstaller(apkFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
