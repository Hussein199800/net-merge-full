package com.rawafid.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import java.net.URL

/** ما يقوله النظام عن شبكتي Wi-Fi معاً. null = لا يجيب هذا الإصدار من Android. */
data class WifiSupport(
    val app: Boolean?, val system: Boolean?, val wifi7: Boolean?, val sameTimeBands: Boolean?, val on: List<WifiNow> = emptyList(),
)
data class WifiNow(val mhz: Int, val gateway: String, val internet: Boolean, val second: Boolean, val mlo: Int)

/** نتيجة تشغيل الشبكتين معاً فعلاً: نجاحات كل شبكة من [rounds]، وهل خرجتا بعنوانين مختلفين. */
data class WifiTrial(val rounds: Int, val ok: List<Int>, val sameIp: Boolean?)

enum class WifiVerdict { WORKS, SAME_NET, SYSTEM, APP, NO, OLD }

/** لا نحكم من مواصفات Wi-Fi 7: إما شبكتان متصلتان الآن، أو ما يصرح به النظام. */
fun verdict(w: WifiSupport, t: WifiTrial?): WifiVerdict = when {
    t != null && t.ok.size > 1 && t.ok.all { it == t.rounds } -> if (t.sameIp == true) WifiVerdict.SAME_NET else WifiVerdict.WORKS
    w.app == true -> WifiVerdict.APP
    w.system == true -> WifiVerdict.SYSTEM
    w.app == null -> WifiVerdict.OLD
    else -> WifiVerdict.NO
}

fun band(mhz: Int) = when (mhz) { in 2400..2500 -> "2.4 GHz"; in 4900..5900 -> "5 GHz"; in 5925..7125 -> "6 GHz"; else -> "?" }

class WifiCheck(private val ctx: Context) {
    private val wm = ctx.getSystemService(WifiManager::class.java)
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)

    @Suppress("DEPRECATION")
    private fun networks(): List<Pair<Network, NetworkCapabilities>> = cm.allNetworks.mapNotNull { n -> cm.getNetworkCapabilities(n)?.let { n to it } }
        .filter { (_, c) -> c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }

    fun support() = WifiSupport(
        if (Build.VERSION.SDK_INT >= 31) wm?.isStaConcurrencyForLocalOnlyConnectionsSupported else null,
        if (Build.VERSION.SDK_INT >= 33) wm?.isStaConcurrencyForMultiInternetSupported else null,
        if (Build.VERSION.SDK_INT >= 33) wm?.isWifiStandardSupported(ScanResult.WIFI_STANDARD_11BE) else null,
        if (Build.VERSION.SDK_INT >= 34) wm?.isDualBandSimultaneousSupported else null,
        networks().map { (n, c) ->
            val i = if (Build.VERSION.SDK_INT >= 31) c.transportInfo as? WifiInfo else null
            WifiNow(i?.frequency ?: 0, cm.getLinkProperties(n)?.routes?.firstNotNullOfOrNull { r -> r.gateway?.hostAddress?.takeIf { r.isDefaultRoute && '.' in it } } ?: "",
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET), !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                if (Build.VERSION.SDK_INT >= 33) i?.affiliatedMloLinks?.size ?: 0 else 0)
        },
    )

    /** يطلب صفحة صغيرة من كل شبكة في اللحظة نفسها خمس مرات. لا يكفي أن تظهر الشبكتان متصلتين. */
    suspend fun trial(): WifiTrial = coroutineScope {
        val nets = networks().map { it.first }
        val ips = Array(nets.size) { "" }
        val ok = IntArray(nets.size)
        repeat(ROUNDS) { r ->
            nets.mapIndexed { i, n ->
                async(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        (n.openConnection(URL("https://1.1.1.1/cdn-cgi/trace")) as java.net.HttpURLConnection).run {
                            connectTimeout = 4000; readTimeout = 4000; useCaches = false; setRequestProperty("Connection", "close")
                            try { inputStream.bufferedReader().readText() } finally { disconnect() }
                        }
                    }.getOrNull()?.let { t -> ok[i]++; ips[i] = t.lineSequence().firstOrNull { it.startsWith("ip=") }?.drop(3) ?: "" }
                }
            }.awaitAll()
            if (r < ROUNDS - 1) delay(1500)
        }
        WifiTrial(ROUNDS, ok.toList(), if (ips.size > 1 && ips.all { it.isNotEmpty() }) ips.toSet().size == 1 else null)
    }

    /** نص للمشاركة، بلا أسماء شبكات ولا عناوين. */
    fun report(w: WifiSupport, t: WifiTrial?) = buildString {
        fun b(v: Boolean?) = when (v) { true -> "yes"; false -> "no"; null -> "unknown on this Android version" }
        appendLine("NetFusion ${BuildConfig.VERSION_NAME} dual Wi-Fi check")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}), Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
        appendLine("Build: ${Build.DISPLAY}, patch ${Build.VERSION.SECURITY_PATCH}")
        appendLine("isStaConcurrencyForLocalOnlyConnectionsSupported: ${b(w.app)}")
        appendLine("isStaConcurrencyForMultiInternetSupported: ${b(w.system)}")
        appendLine("Wi-Fi 7 (802.11be): ${b(w.wifi7)}")
        appendLine("isDualBandSimultaneousSupported: ${b(w.sameTimeBands)}")
        appendLine("Connected Wi-Fi networks: ${w.on.size}")
        w.on.forEachIndexed { i, n -> appendLine("  ${i + 1}: ${n.mhz} MHz (${band(n.mhz)}), ${if (n.second) "requested by app" else "system"}, MLO links ${n.mlo}, router group ${w.on.indexOfFirst { it.gateway == n.gateway } + 1}") }
        appendLine(if (t == null) "Live test: not run" else "Live test: ${t.ok.joinToString { "$it/${t.rounds}" }}, same public address: ${t.sameIp ?: "n/a"}")
        append("Verdict: ${verdict(w, t)}")
    }

    companion object { const val ROUNDS = 5 }
}
