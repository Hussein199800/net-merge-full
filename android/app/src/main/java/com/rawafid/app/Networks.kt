package com.rawafid.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.telephony.TelephonyManager
import android.util.Log

/** شبكة يوفرها النظام الآن. */
data class Net(val network: Network, val key: String, val name: String, val metered: Boolean, val captive: Boolean, val validated: Boolean, val dns: List<String>)

enum class SecondWifi { UNSUPPORTED, IDLE, CONNECTING, CONNECTED, FAILED }

/**
 * يكتشف كل شبكات الهاتف ويبقيها متصلة معاً أثناء الدمج.
 * الاستماع سلبي حين يكون الدمج متوقفاً، فلا نبقي بيانات الهاتف مفتوحة بلا داعٍ.
 */
class Networks(private val ctx: Context, private val onChange: (List<Net>) -> Unit, private val onSecond: (SecondWifi) -> Unit) {
    val cm: ConnectivityManager = ctx.getSystemService(ConnectivityManager::class.java)
    private val wm = ctx.getSystemService(WifiManager::class.java)
    private val handler = Handler(HandlerThread("networks").apply { start() }.looper)

    private class Seen(val network: Network, val order: Int, val second: Boolean) {
        var caps: NetworkCapabilities? = null
        var props: LinkProperties? = null
    }
    private val seen = LinkedHashMap<Network, Seen>()
    private var counter = 0
    private val holds = HashMap<String, ConnectivityManager.NetworkCallback>()

    private inner class Watch(val second: Boolean) : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) { entry(n).caps = c; publish() }
        override fun onLinkPropertiesChanged(n: Network, p: LinkProperties) { entry(n).props = p; publish() }
        override fun onLost(n: Network) {
            seen.remove(n); publish()
            if (second) retrySecond()
        }
        override fun onAvailable(n: Network) { entry(n); if (second) { joined = true; retries = 0; onSecond(SecondWifi.CONNECTED) } }
        override fun onUnavailable() { if (second) handler.post { retrySecond() } }
        private fun entry(n: Network) = seen.getOrPut(n) { Seen(n, counter++, second) }
    }

    /** اسم خادم Private DNS إذا فرضه المستخدم في إعدادات الهاتف؛ عندها يتجاوز النظام DNS التطبيق. */
    @Volatile var privateDns: String? = null
        private set

    // إعادة الاتصال بشبكة Wi-Fi الثانية بعد انقطاعها: ثلاث محاولات متباعدة، ولا إلحاح إن رفضها المستخدم
    private var wanted: Store.SavedWifi? = null
    private var joined = false
    private var retries = 0
    private fun retrySecond() {
        release("second")
        onSecond(SecondWifi.FAILED)
        val w = wanted ?: return
        if (!joined || retries >= 3) return
        retries++
        handler.postDelayed({ if (wanted === w && "second" !in holds) ask(w) }, retries * retries * 5000L)
    }

    init {
        // كل شبكة فيها إنترنت وليست VPN، ومنها شبكتا Wi-Fi إذا وفّرهما النظام
        cm.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), Watch(false), handler)
    }

    private fun publish() {
        privateDns = seen.values.firstNotNullOfOrNull { it.props?.privateDnsServerName }
        val list = seen.values.mapNotNull { s ->
            val c = s.caps ?: return@mapNotNull null
            val p = s.props ?: return@mapNotNull null
            val kind = when {
                c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> WIFI
                c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> ETHERNET
                Build.VERSION.SDK_INT >= 31 && c.hasTransport(NetworkCapabilities.TRANSPORT_USB) -> ETHERNET
                c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> CELLULAR
                else -> return@mapNotNull null
            }
            s to Net(s.network, kind, name(kind, c, s.second), !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) && !s.second,
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL), c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED), p.dnsServers.mapNotNull { it.hostAddress?.substringBefore('%') })
        }.sortedWith(compareBy({ it.first.second }, { it.first.order }))
        // مفتاح ثابت لكل خط: أول Wi-Fi ثم الثاني، والمتكرر من غيره يُرقَّم
        val used = HashMap<String, Int>()
        onChange(list.map { (_, n) ->
            val i = (used[n.key] ?: 0) + 1
            used[n.key] = i
            if (i == 1) n else n.copy(key = n.key + i)
        })
    }

    private fun name(kind: String, c: NetworkCapabilities, second: Boolean): String = when (kind) {
        WIFI -> {
            val f = if (Build.VERSION.SDK_INT >= 31) (c.transportInfo as? WifiInfo)?.frequency ?: 0
            else if (!second) @Suppress("DEPRECATION") wm?.connectionInfo?.frequency ?: 0 else 0
            when (f) { in 2400..2500 -> "Wi-Fi 2.4 GHz"; in 4900..5900 -> "Wi-Fi 5 GHz"; in 5925..7125 -> "Wi-Fi 6 GHz"; else -> "Wi-Fi" }
        }
        CELLULAR -> ctx.getSystemService(TelephonyManager::class.java)?.networkOperatorName?.ifBlank { null } ?: "4G/5G"
        else -> "Ethernet"
    }

    /** يطلب من النظام إبقاء كل نوع متصلاً أثناء الدمج، حتى لو كان Wi-Fi هو الافتراضي. */
    fun hold(on: Boolean, cellular: Boolean) = handler.post {
        fun want(name: String, transport: Int, yes: Boolean) {
            if (!yes) release(name)
            else if (name !in holds) request(name, NetworkRequest.Builder().addTransportType(transport).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), ConnectivityManager.NetworkCallback())
        }
        want("w", NetworkCapabilities.TRANSPORT_WIFI, on)
        want("e", NetworkCapabilities.TRANSPORT_ETHERNET, on)
        want("c", NetworkCapabilities.TRANSPORT_CELLULAR, on && cellular)
        holdBands(on)
    }

    /** Android 13+ على أجهزة تسمح بشبكتي إنترنت: نطلب نطاقاً لكل منهما. تجاهل الفشل آمن. */
    private fun holdBands(on: Boolean) {
        if (Build.VERSION.SDK_INT < 33) return
        val ok = on && wm?.isStaConcurrencyForMultiInternetSupported == true
        for ((n, band) in listOf("b2" to ScanResult.WIFI_BAND_24_GHZ, "b5" to ScanResult.WIFI_BAND_5_GHZ)) {
            if (!ok) release(n)
            else if (n !in holds) runCatching {
                request(n, NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(WifiNetworkSpecifier.Builder().setBand(band).build()).build(), ConnectivityManager.NetworkCallback())
            }.onFailure { Log.w("rawafid", "band request: $it") }
        }
    }

    private fun request(name: String, r: NetworkRequest, cb: ConnectivityManager.NetworkCallback) {
        cm.requestNetwork(r, cb, handler)
        holds[name] = cb
    }

    private fun release(name: String) { holds.remove(name)?.let { runCatching { cm.unregisterNetworkCallback(it) } } }

    /**
     * هل يستطيع الهاتف الاتصال بشبكة ثانية دون قطع الأولى؟ على غيره يؤدي الطلب إلى قطع
     * Wi-Fi الحالي، لذلك لا نعرض الخيار أصلاً.
     */
    val canSecondWifi get() = Build.VERSION.SDK_INT >= 31 && wm?.isStaConcurrencyForLocalOnlyConnectionsSupported == true
    val systemDualWifi get() = Build.VERSION.SDK_INT >= 33 && wm?.isStaConcurrencyForMultiInternetSupported == true

    /** يفتح نافذة موافقة من النظام ثم يتصل. الاتصال متاح لهذا التطبيق وحده، وهو ما يحتاجه المحرك. */
    fun connectSecond(w: Store.SavedWifi) = handler.post {
        if (!canSecondWifi) return@post
        dropSecond()
        wanted = w; joined = false; retries = 0
        ask(w)
    }

    private fun ask(w: Store.SavedWifi) {
        onSecond(SecondWifi.CONNECTING)
        runCatching {
            val s = WifiNetworkSpecifier.Builder().setSsid(w.ssid).apply {
                if (w.pass.isNotEmpty()) { if (w.wpa3) setWpa3Passphrase(w.pass) else setWpa2Passphrase(w.pass) }
            }.build()
            val r = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(s).build()
            request("second", r, Watch(true))
        }.onFailure { Log.w("rawafid", "second wifi: $it"); onSecond(SecondWifi.FAILED) }
    }

    fun disconnectSecond() = handler.post { wanted = null; dropSecond(); onSecond(SecondWifi.IDLE) }

    private fun dropSecond() {
        release("second")
        if (seen.values.removeAll { it.second }) publish()
    }
}
