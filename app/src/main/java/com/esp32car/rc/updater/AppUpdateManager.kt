package com.esp32car.rc.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.esp32car.rc.model.UpdateManifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class CachedFirmwareMeta(
    val file: File,
    val fwVersion: String,
    val fwVersionCode: Int,
    val fwMinAllowedCode: Int,
    val fwSize: Int,
    val fwSha256: String,
    val fwSigHex: String
)

/**
 * 双源 OTA / APK 更新器：
 * - 公网源 A：GitHub Releases（FHAZ-141/ESP-car-APP），可配置任意镜像前缀并按候选链自动回退；
 * - 局域网源 B：天选 5 Pro 本机 HTTP 服务（如 http://192.168.4.1:8080/manifest.json）。
 *
 * 安全约束：
 * 1. APK 固定落在 filesDir/apk_updates/esp32car_update.apk（固定文件名，杜绝路径穿越，不会被系统清理 cacheDir）；
 * 2.固件固定落在 filesDir/ota_cache/firmware_cached.bin + firmware_meta.json；
 * 3.所有下载先写 *.part，SHA-256 校验通过后才原子 renameTo 到目标文件；
 * 4.公网地址强制 HTTPS，局域网/本机地址才允许明文 HTTP；
 * 5.任何 catch 都显式重抛 CancellationException，绝不吞掉协程取消；
 * 6.方案 A 外网隔离：GitHub Releases / 镜像 / APK / 固件下载一律使用**未绑定网卡的默认
 *    OkHttpClient**，既不绑定车端 Wi-Fi，也不硬绑某个可能失效的接口；手机连着无外网小车
 *    热点时由系统自动经 5G 蜂窝拉取更新。不做 bindProcessToNetwork，也不注入 SocketFactory。
 */
class AppUpdateManager(
    private val context: Context
) {
    companion object {
        /** 默认仓库清单直链（稳定 latest 地址，与 release.yml 发布的 manifest.json 对应）。 */
        const val DEFAULT_GH_MANIFEST_URL =
            "https://github.com/FHAZ-141/ESP-car-APP/releases/latest/download/manifest.json"

        private const val APK_DIR = "apk_updates"
        private const val APK_NAME = "esp32car_update.apk"
        private const val OTA_DIR = "ota_cache"
        private const val FW_NAME = "firmware_cached.bin"
        private const val META_NAME = "firmware_meta.json"
        private const val PART_SUFFIX = ".part"

        private val HEX64 = Regex("^[0-9a-fA-F]{64}$")
        private val DEFAULT_MIRRORS = listOf("https://ghfast.top/", "https://gh-proxy.com/")
    }

    /**
     * 外网客户端：刻意保持默认 SocketFactory（不绑定任何 Network）。
     * Android 会在 Wi-Fi 无外网时自动选择蜂窝数据；若这里注入车端 / 某固定网卡的
     * SocketFactory，反而会在无外网热点下把 GitHub 更新卡死。
     */
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /** FileProvider 声明的 files-path = apk_updates/，文件名固定，杜绝路径穿越。 */
    private val apkCacheDir: File
        get() = File(context.filesDir, APK_DIR).apply { mkdirs() }

    /** FileProvider 声明的 files-path = ota_cache/。 */
    private val otaCacheDir: File
        get() = File(context.filesDir, OTA_DIR).apply { mkdirs() }

    /** 纯字符串判断：192.168.* / 10.* / 172.16-31.* / localhost 均视为局域网，不做 DNS 解析。 */
    fun isPrivateOrLocalHost(url: String): Boolean {
        val host = runCatching { URI.create(url).host }.getOrNull()?.lowercase() ?: return false
        if (host == "localhost" || host == "127.0.0.1" || host == "::1") return true
        val seg = host.split('.')
        if (seg.size != 4) return false
        val n = seg.map { it.toIntOrNull() }
        if (!n.all { v -> v != null && v >= 0 && v <= 255 }) return false
        val a = n[0]!!
        val b = n[1]!!
        return a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
    }

    /** 公网强制 HTTPS；仅局域网/本机允许明文 HTTP。 */
    private fun requireSecureUrl(url: String) {
        val uri = runCatching { URI.create(url) }.getOrNull() ?: error("非法 URL: $url")
        val scheme = uri.scheme?.lowercase()
        if (!isPrivateOrLocalHost(url) && scheme != "https") {
            error("安全拒绝：公网地址必须使用 HTTPS（$url）")
        }
    }

    /**
     * 构造候选 URL 回退链（自动去重）：
     * - 局域网/本机地址：只直连，不套镜像；
     * - useMirror == true：[primaryMirror, https://ghfast.top/, https://gh-proxy.com/, 原始直链]；
     * - useMirror == false：[原始直链]。
     * 前一个候选超时或 HTTP 非 2xx 时，由 [downloadVerified] / [fetchManifest] 自动回退下一个，
     * 并通过 onSource / usedMirrorLabel 回传当前命中源。
     */
    fun buildCandidateUrls(rawUrl: String, useMirror: Boolean, primaryMirror: String): List<String> {
        val direct = rawUrl.trim()
        requireSecureUrl(direct)
        if (isPrivateOrLocalHost(direct)) return listOf(direct)
        if (!useMirror) return listOf(direct)

        val mirrors = LinkedHashMap<String, String>()
        fun addMirror(prefix: String) {
            if (prefix.isBlank()) return
            val normalized = if (prefix.endsWith("/")) prefix else "$prefix/"
            val full = normalized + direct
            if (!mirrors.containsKey(normalized) && full != direct) mirrors[normalized] = full
        }
        addMirror(primaryMirror)
        DEFAULT_MIRRORS.forEach(::addMirror)

        val result = mirrors.values.toMutableList()
        if (direct !in result) result.add(direct)
        result.forEach(::requireSecureUrl)
        return result
    }

    private fun mirrorLabel(candidate: String, rawUrl: String): String = when {
        isPrivateOrLocalHost(rawUrl) -> "局域网直连"
        candidate == rawUrl -> "官方直链"
        candidate.contains("ghfast.top") -> "镜像 ghfast.top"
        candidate.contains("gh-proxy.com") -> "镜像 gh-proxy.com"
        else -> "镜像 " + (runCatching { URI.create(candidate).host }.getOrNull() ?: "自定义镜像")
    }

    suspend fun fetchManifest(
        manifestUrl: String = DEFAULT_GH_MANIFEST_URL,
        useMirror: Boolean = true,
        mirrorPrefix: String = "",
        onSource: ((String) -> Unit)? = null
    ): Result<UpdateManifest> = withContext(Dispatchers.IO) {
        try {
            val raw = manifestUrl.trim().ifBlank { DEFAULT_GH_MANIFEST_URL }
            val candidates = buildCandidateUrls(raw, useMirror, mirrorPrefix)
            var parsed: UpdateManifest? = null
            var hit = ""
            var lastError: Exception? = null
            for (candidate in candidates) {
                try {
                    currentCoroutineContext().ensureActive()
                    val req = Request.Builder().url(candidate).build()
                    http.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code} @ ${mirrorLabel(candidate, raw)}")
                        val body = resp.body?.string() ?: error("Empty manifest")
                        parsed = parseManifestJson(body)
                    }
                    hit = mirrorLabel(candidate, raw)
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                }
            }
            val manifest = parsed ?: throw (lastError ?: error("所有清单源均失败"))
            onSource?.invoke(hit)
            Result.success(manifest)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun parseManifestJson(jsonStr: String): UpdateManifest {
        val root = JSONObject(jsonStr)
        val appObj = root.optJSONObject("app") ?: JSONObject()
        val fwObj = root.optJSONObject("firmware") ?: JSONObject()
        return UpdateManifest(
            appVersionCode = appObj.optInt("versionCode", 1),
            appVersionName = appObj.optString("versionName", "1.0.0"),
            apkUrl = appObj.optString("apkUrl", ""),
            apkSha256 = appObj.optString("sha256", ""),
            appChangelog = appObj.optString("changelog", ""),
            fwVersion = fwObj.optString("version", "1.0.0"),
            fwVersionCode = fwObj.optInt("versionCode", 10000),
            fwMinAllowedCode = fwObj.optInt("minAllowedVersionCode", fwObj.optInt("minAllowedCode", 100)),
            fwSize = fwObj.optInt("size", 0),
            fwBinUrl = fwObj.optString("binUrl", ""),
            fwSha256 = fwObj.optString("sha256", ""),
            fwSigHex = fwObj.optString("sigHex", ""),
            fwChangelog = fwObj.optString("changelog", "")
        )
    }

    /**
     * 下载并校验 APK。
     * @param currentVersionCode 当前已安装版本；清单版本低于它时拒绝降级（allowDowngrade=true 可放行）
     * @param usedMirrorLabel 回传本次实际命中的下载源标签（官方直链 / 某镜像 / 局域网直连）
     */
    suspend fun downloadAndVerifyApk(
        manifest: UpdateManifest,
        useMirror: Boolean,
        mirrorPrefix: String,
        onProgress: (Float) -> Unit,
        currentVersionCode: Int = installedVersionCode(),
        allowDowngrade: Boolean = false,
        usedMirrorLabel: ((String) -> Unit)? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            if (!allowDowngrade && manifest.appVersionCode < currentVersionCode) {
                error("拒绝降级安装：清单 appVersionCode=${manifest.appVersionCode} < 当前版本 $currentVersionCode")
            }
            val sha = manifest.apkSha256.trim()
            if (!HEX64.matches(sha)) {
                error("安全拒绝：更新清单缺少合法的 64 位 APK SHA-256 校验值")
            }
            val dest = File(apkCacheDir, APK_NAME)
            val rawUrl = manifest.apkUrl.trim()
            val label = downloadVerified(
                buildCandidateUrls(rawUrl, useMirror, mirrorPrefix), rawUrl, dest, sha, onProgress
            )
            usedMirrorLabel?.invoke(label)
            Result.success(dest)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun launchApkInstaller(apkFile: File): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(settingsIntent)
            return "请在系统设置中允许安装未知来源应用，然后再次点击安装"
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return "已拉起系统安装界面，请点击确认安装"
    }

    suspend fun cacheFirmwareForOfflineOta(
        manifest: UpdateManifest,
        useMirror: Boolean,
        mirrorPrefix: String,
        onProgress: (Float) -> Unit,
        onSource: ((String) -> Unit)? = null
    ): Result<CachedFirmwareMeta> = withContext(Dispatchers.IO) {
        try {
            val sha = manifest.fwSha256.trim()
            if (!HEX64.matches(sha) || manifest.fwSigHex.length < 64) {
                error("安全拒绝：车端固件清单缺少合法的 SHA-256 或 ECDSA P-256 签名")
            }
            val binFile = File(otaCacheDir, FW_NAME)
            val rawUrl = manifest.fwBinUrl.trim()
            val label = downloadVerified(
                buildCandidateUrls(rawUrl, useMirror, mirrorPrefix), rawUrl, binFile, sha, onProgress
            )
            val actualSha = sha256Hex(binFile)
            val metaFile = File(otaCacheDir, META_NAME)
            val metaJson = JSONObject()
                .put("version", manifest.fwVersion)
                .put("versionCode", manifest.fwVersionCode)
                .put("minAllowedCode", manifest.fwMinAllowedCode)
                .put("size", binFile.length().toInt())
                .put("sha256", actualSha)
                .put("sigHex", manifest.fwSigHex)
            val metaPart = File(otaCacheDir, "$META_NAME$PART_SUFFIX")
            metaPart.writeText(metaJson.toString())
            commitPart(metaPart, metaFile)

            onSource?.invoke(label)
            Result.success(
                CachedFirmwareMeta(
                    file = binFile,
                    fwVersion = manifest.fwVersion,
                    fwVersionCode = manifest.fwVersionCode,
                    fwMinAllowedCode = manifest.fwMinAllowedCode,
                    fwSize = binFile.length().toInt(),
                    fwSha256 = actualSha,
                    fwSigHex = manifest.fwSigHex
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun loadCachedFirmware(): CachedFirmwareMeta? {
        val binFile = File(otaCacheDir, FW_NAME)
        val metaFile = File(otaCacheDir, META_NAME)
        if (!binFile.exists() || !metaFile.exists()) return null
        return runCatching {
            val j = JSONObject(metaFile.readText())
            val size = j.getInt("size")
            if (binFile.length() != size.toLong()) return@runCatching null
            CachedFirmwareMeta(
                file = binFile,
                fwVersion = j.getString("version"),
                fwVersionCode = j.getInt("versionCode"),
                fwMinAllowedCode = j.getInt("minAllowedCode"),
                fwSize = size,
                fwSha256 = j.getString("sha256"),
                fwSigHex = j.getString("sigHex")
            )
        }.getOrNull()
    }

    /**
     * 逐候选下载：写 *.part → SHA-256 校验 → 原子 renameTo。
     * 超时 / HTTP 非 2xx / 哈希不符都自动回退下一个候选，返回命中源标签。
     */
    private suspend fun downloadVerified(
        candidates: List<String>,
        rawUrl: String,
        dest: File,
        expectedSha256: String,
        onProgress: (Float) -> Unit
    ): String {
        val part = File(dest.parentFile, dest.name + PART_SUFFIX)
        var lastError: Exception? = null
        for (candidate in candidates) {
            try {
                currentCoroutineContext().ensureActive()
                part.delete()
                downloadToFile(candidate, part, onProgress)
                val actual = sha256Hex(part)
                if (!actual.equals(expectedSha256, ignoreCase = true)) {
                    part.delete()
                    lastError = IllegalStateException(
                        "SHA-256 校验失败 @ ${mirrorLabel(candidate, rawUrl)}: " +
                            "期望 ${expectedSha256.take(12)}，实际 ${actual.take(12)}"
                    )
                    continue
                }
                commitPart(part, dest)
                return mirrorLabel(candidate, rawUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                part.delete()
            }
        }
        throw lastError ?: error("所有下载源均失败")
    }

    private suspend fun downloadToFile(url: String, dest: File, onProgress: (Float) -> Unit) {
        val req = Request.Builder().url(url).build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("下载失败 HTTP ${resp.code} @ $url")
            val body = resp.body ?: error("Empty body @ $url")
            val total = body.contentLength().coerceAtLeast(1L)
            var downloaded = 0L
            body.byteStream().use { input ->
                FileOutputStream(dest).use { output ->
                    val buf = ByteArray(16384)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                    }
                }
            }
            onProgress(1f)
        }
    }

    /** part 与目标同目录同一文件系统，renameTo 即原子替换。 */
    private fun commitPart(part: File, dest: File) {
        if (!part.exists()) error("临时文件不存在: ${part.name}")
        if (dest.exists() && !dest.delete()) error("无法移除旧文件: ${dest.name}")
        if (!part.renameTo(dest)) error("原子重命名失败: ${part.name} -> ${dest.name}")
    }

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16384)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun installedVersionCode(): Int = try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionCode
    } catch (e: Exception) {
        0
    }
}
