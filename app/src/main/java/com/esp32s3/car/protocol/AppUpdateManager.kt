package com.esp32s3.car.protocol

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** 完整双源更新清单（兼容 ESP32_CAR_OTA_V2 的 app + firmware 节点） */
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
) {
    val hasValidApk: Boolean
        get() = appVersionCode > 0 && apkUrl.isNotBlank() && HEX64.matches(apkSha256.trim())

    val hasValidFirmware: Boolean
        get() = fwVersionCode > 0 && fwBinUrl.isNotBlank() && HEX64.matches(fwSha256.trim()) && fwSigHex.trim().length >= 64

    companion object {
        private val HEX64 = Regex("^[0-9a-fA-F]{64}$")
    }
}

/** 本地离线固件缓存元数据（落在 filesDir/ota_cache/） */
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
 * 双源 OTA / APK 更新管理器（迁移自 v2.1.4 权威实现）：
 * - 公网源：GitHub Releases（FHAZ-141/ESP-car-APP），支持镜像前缀回退链；
 * - 局域网源：局域网 HTTP 清单地址（如 http://192.168.x.x:8080/manifest.json）。
 *
 * 安全约束：
 * 1. APK 固定落在 filesDir/apk_updates/esp32car_update.apk；
 * 2. 固件固定落在 filesDir/ota_cache/firmware_cached.bin + firmware_meta.json；
 * 3. 所有下载先写 *.part，SHA-256 校验通过后才原子 renameTo；
 * 4. 公网强制 HTTPS，仅局域网/本机允许明文 HTTP；
 * 5. 公网下载显式绑定蜂窝 Network（socketFactory + Dns），不调用
 *    ConnectivityManager.bindProcessToNetwork（避免影响车控链路）；
 * 6. 无可用蜂窝时回退默认 internetClient，允许离开车热点连普通 Wi-Fi 后正常更新。
 */
class AppUpdateManager(private val context: Context) {
    companion object {
        const val DEFAULT_MANIFEST_URL = CarProtocolConfig.APP_UPDATE_MANIFEST_URL
        private const val APK_DIR = "apk_updates"
        private const val APK_NAME = "esp32car_update.apk"
        private const val OTA_DIR = "ota_cache"
        private const val FW_NAME = "firmware_cached.bin"
        private const val META_NAME = "firmware_meta.json"
        private const val PART_SUFFIX = ".part"

        private val HEX64 = Regex("^[0-9a-fA-F]{64}$")
        private val DEFAULT_MIRRORS = listOf("https://ghfast.top/", "https://gh-proxy.com/")

        // 超时分级：镜像快速失败跳过，大文件（APK/固件 bin）给足 150s readTimeout
        private const val MANIFEST_MIRROR_CONNECT_SEC = 4L
        private const val MANIFEST_MIRROR_READ_SEC = 8L
        private const val MANIFEST_DIRECT_CONNECT_SEC = 6L
        private const val MANIFEST_DIRECT_READ_SEC = 15L
        private const val LARGE_MIRROR_CONNECT_SEC = 5L
        private const val LARGE_DIRECT_CONNECT_SEC = 10L
        private const val LARGE_FILE_READ_SEC = 150L
        // v2.3.0: 一次更新（拉清单 + 下载 APK/固件）共用同一段蜂窝租约：
        // 1) 只在会话开始等一次 VALIDATED，等待上限放宽到 10s（真我等机型拉起蜂窝很慢）；
        // 2) 会话内的每个候选 URL 复用同一个 Network，不再短开短关回调（旧的 3.5s + 每 URL 申请
        //    会让镜像回退链在半途把蜂窝关掉，表现为「第一个源超时后全挂」）；
        // 3) 会话由 TTL 与 Activity onDestroy 的 closeCellularSession() 收尾，绝不 bindProcessToNetwork。
        private const val CELLULAR_REQUEST_WAIT_MS = 10000L
        private const val CELLULAR_SESSION_TTL_MS = 120000L
    }

    /** 未绑定任何车端 Network 的默认外网客户端 */
    private val internetClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(LARGE_DIRECT_CONNECT_SEC, TimeUnit.SECONDS)
        .readTimeout(LARGE_FILE_READ_SEC, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val apkCacheDir: File
        get() = File(context.filesDir, APK_DIR).apply { mkdirs() }

    private val otaCacheDir: File
        get() = File(context.filesDir, OTA_DIR).apply { mkdirs() }

    fun hasInternetConnection(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun installedVersionCode(): Int = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode.toInt()
        else @Suppress("DEPRECATION") info.versionCode
    } catch (_: Exception) {
        CarProtocolConfig.APP_VERSION_CODE
    }

    fun isPrivateOrLocalHost(url: String): Boolean {
        val host = runCatching { URI.create(url).host }.getOrNull()?.lowercase() ?: return false
        if (host == "localhost" || host == "127.0.0.1" || host == "::1") return true
        val seg = host.split('.')
        if (seg.size != 4) return false
        val n = seg.map { it.toIntOrNull() }
        if (!n.all { v -> v != null && v in 0..255 }) return false
        val a = n[0]!!
        val b = n[1]!!
        return a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
    }

    /** 判断指定 Network 是否是车端 SoftAP（192.168.4.x 网段/网关）或无外网校验的 Wi-Fi */
    private fun isSoftApOrUnvalidatedWifi(cm: ConnectivityManager, net: Network): Boolean {
        val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: return false
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return true
        val lp = runCatching { cm.getLinkProperties(net) }.getOrNull() ?: return false
        val hasSoftApAddr = lp.linkAddresses.any {
            it.address?.hostAddress?.startsWith("192.168.4.") == true
        }
        val hasSoftApGw = lp.routes.any {
            it.gateway?.hostAddress?.startsWith("192.168.4.") == true
        }
        return hasSoftApAddr || hasSoftApGw
    }

    /** 当前活跃网络是否为车端 SoftAP 或无外网校验 Wi-Fi */
    fun isOnSoftApOrUnvalidatedWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        return isSoftApOrUnvalidatedWifi(cm, active)
    }

    /** 当前活跃网络是否已有外网 VALIDATED 且非车端 SoftAP（普通家用 Wi-Fi 或以太网） */
    private fun hasValidatedNonSoftApActiveNetwork(cm: ConnectivityManager): Boolean {
        val active = cm.activeNetwork ?: return false
        val caps = runCatching { cm.getNetworkCapabilities(active) }.getOrNull() ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        ) {
            return false
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return true
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            return !isSoftApOrUnvalidatedWifi(cm, active)
        }
        return false
    }

    /**
     * 查找已存在的蜂窝数据 Network（仅遍历，不改变进程默认网络）：
     * 优先 TRANSPORT_CELLULAR + INTERNET + VALIDATED；次选 TRANSPORT_CELLULAR + INTERNET。
     */
    fun findCellularInternetNetwork(): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val networks = runCatching { cm.allNetworks }.getOrNull() ?: return null
        var fallback: Network? = null
        for (net in networks) {
            val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return net
            if (fallback == null) fallback = net
        }
        return fallback
    }

    // ---- 会话级蜂窝租约：整段更新共用同一条已验证可上网的蜂窝 ----
    private val cellularLock = Any()
    private var cellularSessionNetwork: Network? = null
    private var cellularSessionRelease: (() -> Unit)? = null
    private var cellularSessionLastUsedMs = 0L

    /** 只认「蜂窝 + INTERNET + VALIDATED」：未验证连通性的蜂窝不能拿来拉清单/下大文件 */
    private fun findValidatedCellularNetwork(): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val networks = runCatching { cm.allNetworks }.getOrNull() ?: return null
        return networks.firstOrNull { net ->
            val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: return@firstOrNull false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
    }

    /**
     * 申请一段「已验证可上网」的蜂窝网络（不调用 bindProcessToNetwork）：
     * onAvailable 不算成功——必须等到 onCapabilitiesChanged 带 VALIDATED 才返回，否则半通不通的
     * 蜂窝会让清单/大文件卡在超时。失败返回 null，由调用方回退默认客户端并给出可执行提示。
     */
    private fun acquireValidatedCellular(): Pair<Network?, () -> Unit> {
        findValidatedCellularNetwork()?.let { net -> return Pair(net, {}) }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return Pair(null, {})
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val ref = AtomicReference<Network?>(null)
        val latch = CountDownLatch(1)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    ref.compareAndSet(null, network)
                    latch.countDown()
                }
            }

            override fun onUnavailable() {
                latch.countDown()
            }
        }
        if (!runCatching { cm.requestNetwork(req, cb) }.isSuccess) return Pair(null, {})
        runCatching { latch.await(CELLULAR_REQUEST_WAIT_MS, TimeUnit.MILLISECONDS) }
        val acquired = ref.get()
        val release: () -> Unit = { runCatching { cm.unregisterNetworkCallback(cb) } }
        if (acquired == null) {
            release()
            return Pair(null, {})
        }
        return Pair(acquired, release)
    }

    /** 取当前更新会话的蜂窝 Network：TTL 内复用同一段租约，过期才重建。 */
    private fun ensureCellularSession(): Network? {
        synchronized(cellularLock) {
            val now = SystemClock.elapsedRealtime()
            val cached = cellularSessionNetwork
            if (cached != null && now - cellularSessionLastUsedMs < CELLULAR_SESSION_TTL_MS) {
                cellularSessionLastUsedMs = now
                return cached
            }
            releaseCellularSessionLocked()
            val (net, release) = acquireValidatedCellular()
            cellularSessionNetwork = net
            cellularSessionRelease = release
            cellularSessionLastUsedMs = now
            return net
        }
    }

    private fun touchCellularSession() {
        synchronized(cellularLock) { cellularSessionLastUsedMs = SystemClock.elapsedRealtime() }
    }

    private fun releaseCellularSessionLocked() {
        cellularSessionRelease?.let { release -> runCatching { release() } }
        cellularSessionRelease = null
        cellularSessionNetwork = null
    }

    /** 更新流程结束/失败或 Activity 销毁时立即归还蜂窝回调（TTL 只是兜底）。 */
    fun closeCellularSession() {
        synchronized(cellularLock) { releaseCellularSessionLocked() }
    }

    /** 「车热点无外网」失败提示里的动作：打开系统网络/移动数据设置。 */
    fun openNetworkSettings(): Boolean {
        val candidates = listOf(
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_DATA_USAGE_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return true
        }
        return false
    }

    private data class ClientLease(
        val client: OkHttpClient,
        val usedCellular: Boolean,
        val onSoftAp: Boolean,
        val release: () -> Unit
    )

    /**
     * 精准选网与超时构造（严禁调用 bindProcessToNetwork）：
     * 1. 私网/局域网地址：直接用默认客户端；
     * 2. 已有 VALIDATED 的非 SoftAP Wi-Fi 或以太网：用默认客户端，绝不强绑蜂窝；
     * 3. 活跃 Wi-Fi 是 SoftAP（192.168.4.x 或无 VALIDATED）：走「会话级蜂窝租约」——只在会话首次
     *    等一次 VALIDATED（上限 10s），之后所有候选 URL 复用同一个 Network 的 socketFactory + Dns；
     * 4. 镜像源给短 connectTimeout 快速跳过，大文件（APK/bin）给 150s readTimeout。
     */
    private fun acquireClient(
        candidateUrl: String,
        rawUrl: String,
        isLargeFile: Boolean
    ): ClientLease {
        val isMirror = candidateUrl != rawUrl && !isPrivateOrLocalHost(rawUrl)
        val connectSec = when {
            isLargeFile && isMirror -> LARGE_MIRROR_CONNECT_SEC
            isLargeFile -> LARGE_DIRECT_CONNECT_SEC
            isMirror -> MANIFEST_MIRROR_CONNECT_SEC
            else -> MANIFEST_DIRECT_CONNECT_SEC
        }
        val readSec = when {
            isLargeFile -> LARGE_FILE_READ_SEC
            isMirror -> MANIFEST_MIRROR_READ_SEC
            else -> MANIFEST_DIRECT_READ_SEC
        }

        val builder = internetClient.newBuilder()
            .connectTimeout(connectSec, TimeUnit.SECONDS)
            .readTimeout(readSec, TimeUnit.SECONDS)
        if (!isLargeFile) {
            builder.callTimeout(if (isMirror) 12L else 20L, TimeUnit.SECONDS)
        }

        if (isPrivateOrLocalHost(candidateUrl)) {
            return ClientLease(builder.build(), usedCellular = false, onSoftAp = false, release = {})
        }

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null && hasValidatedNonSoftApActiveNetwork(cm)) {
            // 普通有外网 Wi-Fi 或以太网：直接走该网，不强绑蜂窝
            return ClientLease(builder.build(), usedCellular = false, onSoftAp = false, release = {})
        }

        val onSoftAp = cm != null && isOnSoftApOrUnvalidatedWifi()
        if (onSoftAp) {
            // 会话级蜂窝租约：整段更新复用同一条「已验证可上网」的蜂窝，
            // 候选 URL 之间只 touch 续期，不再每个源都 requestNetwork/unregister 短开短关。
            val cellNet = ensureCellularSession()
            if (cellNet != null) {
                val cellClient = builder
                    .connectionPool(ConnectionPool(4, 5, TimeUnit.MINUTES))
                    .socketFactory(cellNet.socketFactory)
                    .dns(object : Dns {
                        override fun lookup(hostname: String): List<InetAddress> =
                            cellNet.getAllByName(hostname).toList()
                    })
                    .build()
                return ClientLease(
                    cellClient,
                    usedCellular = true,
                    onSoftAp = true,
                    release = { touchCellularSession() }
                )
            }
        }
        return ClientLease(builder.build(), usedCellular = false, onSoftAp = onSoftAp, release = {})
    }

    private fun requireSecureUrl(url: String) {
        val uri = runCatching { URI.create(url) }.getOrNull() ?: error("非法 URL: $url")
        val scheme = uri.scheme?.lowercase()
        if (!isPrivateOrLocalHost(url) && scheme != "https") {
            error("安全拒绝：公网地址必须使用 HTTPS（$url）")
        }
    }

    fun buildCandidateUrls(rawUrl: String, useMirror: Boolean, primaryMirror: String = ""): List<String> {
        val direct = rawUrl.trim()
        requireSecureUrl(direct)
        if (isPrivateOrLocalHost(direct) || !useMirror) return listOf(direct)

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
        else -> "镜像 " + (runCatching { URI.create(candidate).host }.getOrNull() ?: "自定义")
    }

    /** 拉取并解析完整双源清单（app + firmware）；不因 SoftAP 是 activeNetwork 而前置阻断 */
    suspend fun fetchManifest(
        manifestUrl: String = DEFAULT_MANIFEST_URL,
        useMirror: Boolean = true,
        mirrorPrefix: String = "",
        onSource: ((String) -> Unit)? = null
    ): Result<UpdateManifest> = withContext(Dispatchers.IO) {
        val raw = manifestUrl.trim().ifBlank { DEFAULT_MANIFEST_URL }
        var usedCellular = false
        try {
            val candidates = buildCandidateUrls(raw, useMirror, mirrorPrefix)
            var parsed: UpdateManifest? = null
            var hit = ""
            var lastError: Exception? = null
            for (candidate in candidates) {
                val lease = acquireClient(candidateUrl = candidate, rawUrl = raw, isLargeFile = false)
                try {
                    currentCoroutineContext().ensureActive()
                    usedCellular = lease.usedCellular
                    val req = Request.Builder().url(candidate).get().build()
                    lease.client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code} @ ${mirrorLabel(candidate, raw)}")
                        val body = resp.body?.string().orEmpty()
                        if (body.isBlank()) error("清单内容为空")
                        parsed = parseManifestJson(body)
                    }
                    hit = mirrorLabel(candidate, raw)
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                } finally {
                    lease.release()
                }
            }
            val manifest = parsed ?: throw (lastError ?: error("所有更新源均失败"))
            onSource?.invoke(hit)
            Result.success(manifest)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(enhanceNetworkError(raw, e, usedCellular))
        }
    }

    fun parseManifestJson(jsonStr: String): UpdateManifest {
        val root = JSONObject(jsonStr)
        val appObj = root.optJSONObject("app") ?: root
        val fwObj = root.optJSONObject("firmware") ?: JSONObject()
        return UpdateManifest(
            appVersionCode = appObj.optInt("versionCode", 0),
            appVersionName = appObj.optString("versionName", ""),
            apkUrl = appObj.optString("apkUrl", ""),
            apkSha256 = appObj.optString("sha256", "").trim().lowercase(),
            appChangelog = appObj.optString("changelog", ""),
            fwVersion = fwObj.optString("version", ""),
            fwVersionCode = fwObj.optInt("versionCode", 0),
            fwMinAllowedCode = fwObj.optInt("minAllowedVersionCode", fwObj.optInt("minAllowedCode", 161)),
            fwSize = fwObj.optInt("size", 0),
            fwBinUrl = fwObj.optString("binUrl", ""),
            fwSha256 = fwObj.optString("sha256", "").trim().lowercase(),
            fwSigHex = fwObj.optString("sigHex", "").trim(),
            fwChangelog = fwObj.optString("changelog", "")
        )
    }

    /** 下载并校验 APK（落盘 filesDir/apk_updates/esp32car_update.apk；允许 SoftAP+蜂窝双通道） */
    suspend fun downloadAndVerifyApk(
        manifest: UpdateManifest,
        useMirror: Boolean = true,
        mirrorPrefix: String = "",
        onProgress: (Int) -> Unit = {},
        currentVersionCode: Int = installedVersionCode(),
        allowDowngrade: Boolean = false,
        onSource: ((String) -> Unit)? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        val rawUrl = manifest.apkUrl.trim()
        var usedCellular = false
        try {
            if (rawUrl.isBlank()) error("更新清单缺少 APK 下载地址")
            if (!allowDowngrade && manifest.appVersionCode < currentVersionCode) {
                error("拒绝降级安装：清单 versionCode=${manifest.appVersionCode} < 当前 $currentVersionCode")
            }
            val sha = manifest.apkSha256.trim().lowercase()
            if (!HEX64.matches(sha)) {
                error("安全拒绝：更新清单缺少合法的 64 位 APK SHA-256 校验值")
            }
            val dest = File(apkCacheDir, APK_NAME)
            val label = downloadVerified(
                candidates = buildCandidateUrls(rawUrl, useMirror, mirrorPrefix),
                rawUrl = rawUrl,
                dest = dest,
                expectedSha256 = sha,
                onProgress = onProgress,
                onCellular = { usedCellular = it }
            )
            onSource?.invoke(label)
            Result.success(dest)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(enhanceNetworkError(rawUrl, e, usedCellular))
        }
    }

    /** 下载并缓存已签名车端固件到本地 filesDir/ota_cache/（允许 SoftAP+蜂窝双通道） */
    suspend fun cacheFirmwareForOfflineOta(
        manifest: UpdateManifest,
        useMirror: Boolean = true,
        mirrorPrefix: String = "",
        onProgress: (Int) -> Unit = {},
        onSource: ((String) -> Unit)? = null
    ): Result<CachedFirmwareMeta> = withContext(Dispatchers.IO) {
        val rawUrl = manifest.fwBinUrl.trim()
        var usedCellular = false
        try {
            if (rawUrl.isBlank()) error("更新清单未提供车端固件下载地址")
            val sha = manifest.fwSha256.trim().lowercase()
            val sigHex = manifest.fwSigHex.trim()
            if (!HEX64.matches(sha) || sigHex.length < 64) {
                error("安全拒绝：固件清单缺少合法的 64 位 SHA-256 或 ECDSA P-256 签名")
            }
            val binFile = File(otaCacheDir, FW_NAME)
            val label = downloadVerified(
                candidates = buildCandidateUrls(rawUrl, useMirror, mirrorPrefix),
                rawUrl = rawUrl,
                dest = binFile,
                expectedSha256 = sha,
                onProgress = onProgress,
                onCellular = { usedCellular = it }
            )
            val actualSha = sha256Hex(binFile)
            val metaFile = File(otaCacheDir, META_NAME)
            val metaJson = JSONObject()
                .put("version", manifest.fwVersion)
                .put("versionCode", manifest.fwVersionCode)
                .put("minAllowedCode", manifest.fwMinAllowedCode)
                .put("size", binFile.length().toInt())
                .put("sha256", actualSha)
                .put("sigHex", sigHex)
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
                    fwSigHex = sigHex
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(enhanceNetworkError(rawUrl, e, usedCellular))
        }
    }

    private fun enhanceNetworkError(rawUrl: String, err: Exception, usedCellular: Boolean = false): Exception {
        val msg = err.message ?: err.javaClass.simpleName
        if (rawUrl.isBlank() || isPrivateOrLocalHost(rawUrl)) return err
        if (msg.contains("车热点无外网") || msg.contains("未检测到可用移动数据")) return err
        if (!usedCellular && isOnSoftApOrUnvalidatedWifi()) {
            // 车热点无外网：给三条可执行动作（重试 / 开移动数据或换 Wi-Fi / 用已缓存固件）
            val cached = loadCachedFirmware()
            val cacheHint = if (cached != null) {
                "或直接用已缓存固件（v${cached.fwVersion}，无需外网）"
            } else {
                "或用已缓存固件（当前未缓存，需先联网缓存一次）"
            }
            return IllegalStateException(
                "$msg（车热点无外网：请开移动数据或改连家用 Wi-Fi 后重试；$cacheHint）",
                err
            )
        }
        if (!usedCellular && findCellularInternetNetwork() == null && !hasInternetConnection()) {
            return IllegalStateException("$msg（未检测到可用外网或移动数据，请检查网络）", err)
        }
        return err
    }

    fun loadCachedFirmware(): CachedFirmwareMeta? {
        val binFile = File(otaCacheDir, FW_NAME)
        val metaFile = File(otaCacheDir, META_NAME)
        if (!binFile.exists() || !metaFile.exists()) return null
        return runCatching {
            val j = JSONObject(metaFile.readText())
            val size = j.getInt("size")
            val sha = j.getString("sha256").trim().lowercase()
            val sig = j.getString("sigHex").trim()
            if (binFile.length() != size.toLong() || !HEX64.matches(sha) || sig.length < 64) {
                return@runCatching null
            }
            CachedFirmwareMeta(
                file = binFile,
                fwVersion = j.getString("version"),
                fwVersionCode = j.getInt("versionCode"),
                fwMinAllowedCode = j.getInt("minAllowedCode"),
                fwSize = size,
                fwSha256 = sha,
                fwSigHex = sig
            )
        }.getOrNull()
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
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return "已拉起系统安装界面，请点击确认安装"
    }

    private suspend fun downloadVerified(
        candidates: List<String>,
        rawUrl: String,
        dest: File,
        expectedSha256: String,
        onProgress: (Int) -> Unit,
        onCellular: (Boolean) -> Unit = {}
    ): String {
        val part = File(dest.parentFile, dest.name + PART_SUFFIX)
        var lastError: Exception? = null
        for (candidate in candidates) {
            try {
                currentCoroutineContext().ensureActive()
                part.delete()
                downloadToFile(candidate, rawUrl, part, onProgress, onCellular)
                val actual = sha256Hex(part)
                if (!actual.equals(expectedSha256, ignoreCase = true)) {
                    part.delete()
                    lastError = IllegalStateException(
                        "SHA-256 校验失败 @ ${mirrorLabel(candidate, rawUrl)}: 期望 ${expectedSha256.take(12)}，实际 ${actual.take(12)}"
                    )
                    continue
                }
                commitPart(part, dest)
                onProgress(100)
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

    private suspend fun downloadToFile(
        url: String,
        rawUrl: String,
        dest: File,
        onProgress: (Int) -> Unit,
        onCellular: (Boolean) -> Unit = {}
    ) {
        val lease = acquireClient(candidateUrl = url, rawUrl = rawUrl, isLargeFile = true)
        try {
            onCellular(lease.usedCellular)
            val req = Request.Builder().url(url).get().build()
            lease.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("下载失败 HTTP ${resp.code} @ ${mirrorLabel(url, rawUrl)}")
                val body = resp.body ?: error("响应体为空 @ ${mirrorLabel(url, rawUrl)}")
                val total = body.contentLength()
                var downloaded = 0L
                body.byteStream().use { input ->
                    FileOutputStream(dest).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            downloaded += n
                            if (total > 0L) {
                                onProgress(((downloaded * 100L) / total).toInt().coerceIn(0, 100))
                            }
                        }
                    }
                }
            }
        } finally {
            lease.release()
        }
    }

    private fun commitPart(part: File, dest: File) {
        if (!part.exists()) error("临时文件不存在: ${part.name}")
        if (dest.exists() && !dest.delete()) error("无法替换旧文件: ${dest.name}")
        if (!part.renameTo(dest)) error("原子重命名失败: ${part.name} -> ${dest.name}")
    }

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
