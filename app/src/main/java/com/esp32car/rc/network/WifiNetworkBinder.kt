package com.esp32car.rc.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import javax.net.SocketFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 方案 A：Wi-Fi 控车 + 5G/蜂窝并发上网的**Socket 级**网卡绑定器（Android 10~15）。
 *
 * 小车 AP 没有互联网出口，系统默认路由会交给蜂窝；若使用全局
 * `ConnectivityManager.bindProcessToNetwork()` 会把 GitHub 更新 / 5G 上网一并拖进无效链路。
 * 本类刻意**不使用任何全局绑定**，只把车端控制通道（UDP / WebSocket / OTA 上传）
 * 定向绑定到车端 Wi-Fi [Network]：
 *   - [bindUdpSocket] 绑定 50Hz 控制帧的 DatagramSocket；
 *   - [carSocketFactory] 注入 OkHttp，专供 ws://小车 与 http://<carIp>/api/ota；
 *   - 外网更新通道（AppUpdateManager）保持默认 OkHttpClient，由系统自动选蜂窝出口。
 *
 * 匹配策略：优先从 [ConnectivityManager.getAllNetworks] 中找 TRANSPORT_WIFI 且链路地址
 * 落在 192.168.4.0/24 或当前 carIp 的 /24 网段；其次接受“未具备 NET_CAPABILITY_VALIDATED”
 * 的无外网 Wi-Fi。若均未命中，则按
 * `NetworkRequest.Builder().addTransportType(TRANSPORT_WIFI).removeCapability(NET_CAPABILITY_INTERNET)`
 * 注册监听，等待车端 AP 就绪（API < 31 无 removeCapability 时退化为 Wi-Fi Transport 过滤，
 * 仍由 refresh() 按网段 / VALIDATED 规则筛选）。
 *
 * 只需清单中已声明的 android.permission.ACCESS_NETWORK_STATE（普通权限），无需定位权限。
 */
class WifiNetworkBinder(
    private val context: Context,
    carIp: String = DEFAULT_CAR_IP
) {
    companion object {
        const val DEFAULT_CAR_IP = "192.168.4.1"
        private val DEFAULT_AP_PREFIX = byteArrayOf(192.toByte(), 168.toByte(), 4.toByte())
        private val DEFAULT_CAR_IP_BYTES =
            byteArrayOf(192.toByte(), 168.toByte(), 4.toByte(), 1.toByte())
    }

    private val cm: ConnectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    /** 目标车 IP 的前三个字节（/24 网段），@Volatile 以便切换车辆时即时生效。 */
    @Volatile private var carPrefix: ByteArray = DEFAULT_AP_PREFIX.copyOf()

    /** 当前已识别的车端 Wi-Fi；未命中时为 null，此时所有绑定方法均为 best-effort 回退默认路由。 */
    @Volatile var carNetwork: Network? = null
        private set

    private val _carNetworkAvailable = MutableStateFlow(false)
    val carNetworkAvailable: StateFlow<Boolean> = _carNetworkAvailable.asStateFlow()

    private val _vpnActive = MutableStateFlow(false)
    val vpnActive: StateFlow<Boolean> = _vpnActive.asStateFlow()

    private var wifiCallbackRegistered = false
    private var fallbackCallbackRegistered = false

    private fun newCallback() = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            evaluateCandidate(network, null, null)
        }

        override fun onLost(network: Network) {
            onNetworkLost(network)
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            evaluateCandidate(network, capabilities, null)
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            evaluateCandidate(network, null, linkProperties)
        }
    }

    private val wifiCallback = newCallback()
    private val fallbackCallback = newCallback()

    init {
        setCarIp(carIp)
        registerWifiCallback()
        refresh()
    }

    /** 切换车辆 IP 后调用：按新目标 /24 网段重新识别车端 Wi-Fi。 */
    fun setCarIp(ip: String) {
        val parsed = runCatching { InetAddress.getByName(ip) }.getOrNull() as? Inet4Address
        val bytes = parsed?.address?.copyOf() ?: DEFAULT_CAR_IP_BYTES.copyOf()
        carPrefix = bytes.copyOfRange(0, 3)
        refresh()
    }

    /** 车端 IP 是否位于 192.168.4.0/24 或当前目标 carIp 的 /24 网段。 */
    fun isCarSubnetAddress(address: InetAddress?): Boolean {
        val v4 = address as? Inet4Address ?: return false
        val b = v4.address
        if (b.size < 4) return false
        return matchesPrefix(b, carPrefix) || matchesPrefix(b, DEFAULT_AP_PREFIX)
    }

    /** 重新扫描已连接网络并刷新 [carNetwork] / [carNetworkAvailable]。 */
    @Synchronized
    fun refresh() {
        val networks = runCatching { cm.allNetworks }.getOrDefault(emptyArray())
        var subnetMatch: Network? = null
        var unvalidatedWifi: Network? = null
        var vpnDetected = false

        for (n in networks) {
            val caps = runCatching { cm.getNetworkCapabilities(n) }.getOrNull() ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                vpnDetected = true
                continue
            }
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue

            val lp = runCatching { cm.getLinkProperties(n) }.getOrNull()
            if (lp != null && isCarSubnetLink(lp)) {
                subnetMatch = n
                break
            }
            // 无外网车机热点常见形态：Wi-Fi 存在但未通过 VALIDATED。
            if (unvalidatedWifi == null &&
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            ) {
                unvalidatedWifi = n
            }
        }

        val found = subnetMatch ?: unvalidatedWifi
        val localIfaceHit = found != null || hasLocalCarInterface()
        carNetwork = found
        _carNetworkAvailable.value = localIfaceHit
        _vpnActive.value = vpnDetected

        // 未命中时按需注册专用监听；命中后释放，避免长期持有无用的 callback。
        if (found == null) registerFallbackCallback() else unregisterFallbackCallback()
    }

    /**
     * 把 UDP 控制套接字**立即**硬绑到车端 Wi-Fi（best-effort，失败仍走默认路由）。
     * UdpDriveClient 必须在创建 DatagramSocket 后、发送第一帧之前调用本方法。
     */
    fun bindUdpSocket(socket: DatagramSocket) {
        val n = carNetwork ?: return
        runCatching { n.bindSocket(socket) }
    }

    /** 专供 ws://小车 / OTA 上传使用的 SocketFactory；无车端网络时返回 null（走默认路由）。 */
    fun carSocketFactory(): SocketFactory? =
        carNetwork?.let { runCatching { it.socketFactory }.getOrNull() }

    /** 取消监听（例如 ViewModel.onCleared 时调用）。 */
    @Synchronized
    fun close() {
        unregisterWifiCallback()
        unregisterFallbackCallback()
        carNetwork = null
        _carNetworkAvailable.value = false
    }

    /**
     * 直接检查回调传入的 [network]，避免部分机型 cm.allNetworks 未收录无外网 Wi-Fi 时漏检。
     */
    @Synchronized
    private fun evaluateCandidate(
        network: Network,
        knownCaps: NetworkCapabilities?,
        knownLp: LinkProperties?
    ) {
        val caps = knownCaps ?: runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
        if (caps != null) {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                _vpnActive.value = true
                return
            }
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                refresh()
                return
            }
        }
        val lp = knownLp ?: runCatching { cm.getLinkProperties(network) }.getOrNull()
        val isSubnet = lp != null && isCarSubnetLink(lp)
        val isUnvalidated = caps != null && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        if (isSubnet || isUnvalidated) {
            carNetwork = network
            _carNetworkAvailable.value = true
            return
        }
        if (caps != null || lp != null) {
            refresh()
        }
    }

    @Synchronized
    private fun onNetworkLost(network: Network) {
        if (carNetwork == network) {
            carNetwork = null
            _carNetworkAvailable.value = false
        }
        refresh()
    }

    @Synchronized
    private fun registerWifiCallback() {
        if (wifiCallbackRegistered) return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, wifiCallback)
            wifiCallbackRegistered = true
        }
    }

    @Synchronized
    private fun registerFallbackCallback() {
        if (fallbackCallbackRegistered) return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, fallbackCallback)
            fallbackCallbackRegistered = true
        }
    }

    private fun hasLocalCarInterface(): Boolean = runCatching {
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching false
        while (ifaces.hasMoreElements()) {
            val iface = ifaces.nextElement()
            if (!iface.isUp || iface.isLoopback) continue
            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                if (isCarSubnetAddress(addrs.nextElement())) return@runCatching true
            }
        }
        false
    }.getOrDefault(false)

    @Synchronized
    private fun unregisterWifiCallback() {
        if (!wifiCallbackRegistered) return
        runCatching { cm.unregisterNetworkCallback(wifiCallback) }
        wifiCallbackRegistered = false
    }

    @Synchronized
    private fun unregisterFallbackCallback() {
        if (!fallbackCallbackRegistered) return
        runCatching { cm.unregisterNetworkCallback(fallbackCallback) }
        fallbackCallbackRegistered = false
    }

    private fun isCarSubnetLink(lp: LinkProperties): Boolean {
        if (lp.linkAddresses.any { isCarSubnetAddress(it.address) }) return true
        // routes 作为补充依据：兼容仅有路由而无链路地址前缀的 ROM。
        return lp.routes.any { route -> isCarSubnetAddress(routeDestinationAddress(route)) }
    }

    private fun matchesPrefix(bytes: ByteArray, prefix: ByteArray): Boolean =
        prefix.size >= 3 && bytes[0] == prefix[0] && bytes[1] == prefix[1] && bytes[2] == prefix[2]

    /**
     * 兼容 API 26~35：不同版本 getDestination() 返回 LinkAddress 或 IpPrefix（API 33+），
     * 用反射同时支持两种返回类型，且不在字节码中直接引用 IpPrefix 以兼容低版本系统。
     */
    private fun routeDestinationAddress(route: Any): InetAddress? = runCatching {
        val value = route.javaClass.getMethod("getDestination").invoke(route)
        when {
            value is LinkAddress -> value.address
            value != null && value.javaClass.name == "android.net.IpPrefix" ->
                value.javaClass.getMethod("getAddress").invoke(value) as? InetAddress
            else -> null
        }
    }.getOrNull()
}
