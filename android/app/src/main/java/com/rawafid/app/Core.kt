package com.rawafid.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.Network
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.rawafid.go.mobile.Engine
import com.rawafid.go.mobile.Host
import com.rawafid.go.mobile.Mobile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.time.LocalDate
import java.util.Locale

class App : Application() {
    val core by lazy { Core(this) }
}

val Context.core get() = (applicationContext as App).core

/** سياق بلغة المستخدم المختارة، للواجهة والإشعارات معاً. */
fun Context.localized(lang: String): Context =
    if (lang.isEmpty()) this else createConfigurationContext(Configuration(resources.configuration).apply { setLocale(Locale.forLanguageTag(lang)) })

data class State(
    val merging: Boolean = false,
    val links: List<LinkUi> = emptyList(),
    val prefs: Prefs = Prefs(),
    val history: List<Float> = emptyList(), // تنزيل كلي بايت/ث، نقطة كل ثانية
    val events: List<Event> = emptyList(),
    val usage: Map<String, Map<String, Usage>> = emptyMap(),
    val days: Map<String, Day> = emptyMap(),
    val apps: Map<Int, Long> = emptyMap(),
    val second: SecondWifi = SecondWifi.UNSUPPORTED,
    val secondSsid: String = "",
    val systemDual: Boolean = false,
    val privateDns: String? = null, // خادم Private DNS المفروض من إعدادات الهاتف
    val dnsTests: Map<String, Double?> = emptyMap(), // ms، و null إذا لم يجب
    val dnsTesting: Boolean = false,
    val testing: String? = null, // مفتاح الخط قيد القياس أو "all"
    val tests: Map<String, Result<SpeedResult>> = emptyMap(),
    val vpns: List<VpnProfile> = emptyList(),
    val vpn: VpnLive? = null, // النفق العامل الآن
    val vpnTests: Map<String, Result<VpnTest>?> = emptyMap(), // null = جارٍ
    val vpnDraft: VpnDraft? = null,
    val wifi: WifiSupport? = null,
    val wifiTrial: WifiTrial? = null,
    val wifiTrying: Boolean = false,
)

/** يصل المحرك بالنظام والواجهة. كل التغييرات على خيط واحد. */
@OptIn(ExperimentalCoroutinesApi::class)
class Core(private val app: App) {
    private val one = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + one)
    internal val store = Store(app)
    private val power = app.getSystemService(PowerManager::class.java)
    private val _state = MutableStateFlow(State(prefs = store.loadPrefs(), vpns = store.vpns.map { it.profile }, events = store.events, usage = copyUsage()))
    val state: StateFlow<State> = _state

    private var nets: List<Net> = emptyList()
    private val lastBytes = HashMap<Long, Pair<Long, Long>>()
    private var visible = false
    private val nudge = Channel<Unit>(Channel.CONFLATED)
    private var capWarned = ""
    private var capped = false

    var onNetworks: (() -> Unit)? = null // الخدمة تحدّث الشبكات الأساسية للـ VPN
    var onEvent: ((Event) -> Unit)? = null
    var onTunnelLost: (() -> Unit)? = null
    private var lastRefresh = SystemClock.elapsedRealtime()


    private val host = object : Host {
        override fun bind(link: Long, fd: Long): Boolean = try {
            ParcelFileDescriptor.fromFd(fd.toInt()).use { Network.fromNetworkHandle(link).bindSocket(it.fileDescriptor) }
            true
        } catch (e: Exception) { false } // الشبكة اختفت للتو

        override fun owner(proto: Long, srcIP: String, srcPort: Long, dstIP: String, dstPort: Long): Long = try {
            networks.cm.getConnectionOwnerUid(proto.toInt(), InetSocketAddress(srcIP, srcPort.toInt()), InetSocketAddress(dstIP, dstPort.toInt())).toLong()
        } catch (e: Exception) { -1 }

        override fun event(kind: String, linkKey: String, linkName: String) { if (kind == "tunnel") { onTunnelLost?.invoke(); return }; scope.launch { record(Event(System.currentTimeMillis(), kind, linkKey, linkName)) } }
    }
    val engine: Engine = Mobile.newEngine(host)
    // بعد المحرك حتماً: أول حدث شبكة قد يصل قبل اكتمال هذا البناء
    private val networks = Networks(app, { l -> scope.launch { nets = l; pushLinks(); refresh() } }, { s -> _state.update { it.copy(second = s) } })

    init {
        _state.update {
            it.copy(second = if (networks.canSecondWifi) SecondWifi.IDLE else SecondWifi.UNSUPPORTED, secondSsid = store.secondWifi?.ssid ?: "", systemDual = networks.systemDualWifi)
        }
        scope.launch { pushConfig() }
        // البلاطات والويدجت تتبع حالة المحرك نفسها، من أي مكان تغيرت
        scope.launch {
            _state.map { s -> listOf(s.status(), statusLine(app, s), s.prefs.exit == VPN, s.prefs.lang, s.vpns.isEmpty()) }.distinctUntilChanged().collect { MergeTile.refresh(app); MergeWidget.refresh(app) }
        }
        // قواعد التطبيقات بمعرّف النظام، ويتغير عند إعادة تثبيت التطبيق
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { scope.launch { pushConfig() } }
        }, IntentFilter().apply { addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addDataScheme("package") })
        scope.launch {
            var ticks = 0
            while (true) {
                val wait = when { visible -> 1000L; !_state.value.merging -> 60_000L; watchingCap() || power.isInteractive -> 3000L; else -> 30_000L }
                withTimeoutOrNull(wait) { nudge.receive() }
                refresh()
                if (++ticks % (if (visible) 20 else 5) == 0) store.saveUsage()
            }
        }
    }

    // قرب الحد لا ننتظر دورة طويلة، وإلا تجاوزه تنزيل سريع بمئات الميغابايت
    private fun watchingCap() = _state.value.run { prefs.cellCapGb > 0 && links.any { base(it.key) == CELLULAR && it.rxRate + it.txRate > 100_000 } }

    private fun copyUsage() = store.usage.mapValues { it.value.toMap() }

    private fun linkOff(n: Net): Boolean {
        val p = _state.value.prefs
        return n.captive || base(n.key) in p.excluded || n.key in p.excluded || (capped && base(n.key) == CELLULAR)
    }
    private fun base(k: String) = if (k.startsWith(CELLULAR)) CELLULAR else k

    private fun pushLinks() {
        val p = _state.value.prefs
        val a = JSONArray(nets.map {
            JSONObject().put("id", it.network.networkHandle).put("key", it.key).put("name", it.name).put("metered", it.metered)
                .put("disabled", linkOff(it)).put("backup", it.key in p.backup).put("validated", it.validated).put("dns", JSONArray(it.dns))
        })
        runCatching { engine.setLinks(a.toString()) }.onFailure { Log.e("rawafid", "links", it) }
        networks.hold(_state.value.merging, CELLULAR !in p.excluded && !capped)
        onNetworks?.invoke()
    }

    private fun pushConfig() {
        val p = _state.value.prefs
        val rules = JSONObject()
        p.rules.forEach { (pkg, r) -> runCatching { rules.put(app.packageManager.getPackageUid(pkg, 0).toString(), r) } }
        runCatching { engine.setConfig(JSONObject().put("mode", p.mode.id).put("rules", rules).put("exit", p.exit).put("strict", p.strict).put("sites", JSONObject(p.sites))
            .put("lowPower", p.lowPower)
            .put("vpn", if (_state.value.merging && p.usesVpn()) store.vpns.run { find { it.profile.id == p.vpn } ?: firstOrNull() }?.conf ?: "" else "").put("dns", p.dnsServer()?.json(p.dnsEncrypted) ?: JSONObject()).toString()) }.onFailure { Log.e("rawafid", "config", it) }
    }

    /** الشبكات التي يستخدمها النفق الآن، بترتيب التفضيل. */
    fun underlying(): Array<Network> {
        val on = nets.filterNot(::linkOff)
        val free = on.filterNot { it.metered }
        return (if (_state.value.prefs.mode == Mode.SAVER && free.isNotEmpty()) free else on).sortedWith(compareBy({ it.key != _state.value.prefs.exit }, { it.metered })).map { it.network }.toTypedArray()
    }

    private fun refresh() {
        val t = SystemClock.elapsedRealtime()
        val sec = (t - lastRefresh) / 1000
        if (sec > 0) lastRefresh += sec * 1000
        val s = JSONObject(engine.snapshot())
        val arr = s.getJSONArray("links")
        val by = (0 until arr.length()).map(arr::getJSONObject).associateBy { it.getLong("id") }
        val day = LocalDate.now().toString()
        val p = _state.value.prefs
        val links = nets.map { n ->
            val id = n.network.networkHandle
            val j = by[id]
            val rx = j?.getLong("rx") ?: 0
            val tx = j?.getLong("tx") ?: 0
            val last = lastBytes.put(id, rx to tx) ?: (0L to 0L)
            if (rx > last.first || tx > last.second) store.add(day, base(n.key), Usage(maxOf(0, rx - last.first), maxOf(0, tx - last.second)))
            LinkUi(
                id, n.key, n.name,
                when { n.captive -> LinkState.LOGIN; j?.getString("state") == "up" -> LinkState.UP; j?.getString("state") == "down" -> LinkState.DOWN; else -> LinkState.CHECKING },
                n.metered, base(n.key) in p.excluded || n.key in p.excluded, capped && base(n.key) == CELLULAR, n.key in p.backup,
                j?.getDouble("rxRate") ?: 0.0, j?.getDouble("txRate") ?: 0.0,
                if (j?.getBoolean("measured") == true) j.getDouble("ping") else null, j?.getDouble("jitter") ?: 0.0, j?.getDouble("loss") ?: 0.0,
                j?.getBoolean("weak") ?: false, j?.getString("ip") ?: "", j?.getString("country") ?: "", rx, tx,
            )
        }
        lastBytes.keys.retainAll(links.map { it.id }.toSet())
        if (_state.value.merging && sec > 0) links.filter { it.usable }.forEach { l ->
            store.add(day, base(l.key), Usage(up = sec, pingSum = ((l.ping ?: 0.0) * sec).toLong(), pingT = if (l.ping != null) sec else 0))
        }
        val now = links.sumOf { it.rxRate + it.txRate }
        if (_state.value.merging && now > (store.peaks[day] ?: 0.0)) store.peaks[day] = now
        checkCap()
        val apps = s.getJSONObject("apps").let { o -> o.keys().asSequence().associate { it.toInt() to o.getLong(it) } }
        val vpn = s.optJSONObject("vpn")?.run {
            VpnLive(when (getString("state")) { "up" -> LinkState.UP; "down" -> LinkState.DOWN; else -> LinkState.CHECKING }, getString("ip"), getString("country"),
                if (getBoolean("measured")) getDouble("ping") else null, optJSONArray("via")?.let { a -> (0 until a.length()).map(a::getString) } ?: emptyList(), getDouble("rxRate") + getDouble("txRate"), getLong("since"), getString("err"), getLong("rx") + getLong("tx"))
        }
        _state.update {
            it.copy(vpn = vpn, privateDns = networks.privateDns, links = links, apps = apps, usage = copyUsage(), days = store.peaks.mapValues { p -> Day(p.value) }, history = if (visible) (it.history + now.toFloat()).takeLast(90) else it.history)
        }
    }

    fun monthCell(): Long { val m = LocalDate.now().toString().take(7); return store.usage.filterKeys { it.startsWith(m) }.values.sumOf { it[CELLULAR]?.total ?: 0 } }

    private fun checkCap() {
        val gb = _state.value.prefs.cellCapGb
        val used = if (gb > 0) monthCell() else 0
        val cap = gb * 1_000_000_000L
        val now = gb > 0 && used >= cap
        if (now != capped) { capped = now; if (now) record(Event(System.currentTimeMillis(), "capped", CELLULAR, "")); pushLinks() }
        val tag = LocalDate.now().toString().take(7) + gb
        if (gb > 0 && !now && used >= cap * 8 / 10 && capWarned != tag) { capWarned = tag; record(Event(System.currentTimeMillis(), "cap80", CELLULAR, "")) }
    }

    private fun record(e: Event) {
        // تشغيل المراقبة وحدها لا يملأ السجل: أحداث الاتصال تُسجل أثناء الدمج فقط
        if (_state.value.merging) { if (e.kind == "down" && e.key != VPN) store.add(LocalDate.now().toString(), base(e.key), Usage(drops = 1)); store.addEvent(e); _state.update { it.copy(events = store.events) }; onEvent?.invoke(e) }
        refresh()
    }

    // ---- أوامر الواجهة والخدمة ----

    fun setVisible(v: Boolean) { scope.launch { visible = v; engine.setActive(v); if (!v) _state.update { it.copy(history = emptyList()) }; nudge.trySend(Unit) } }

    fun setMerging(on: Boolean) {
        _state.update { it.copy(merging = on) }
        store.wanted = on
        scope.launch { pushConfig(); pushLinks(); if (!on) { refresh(); store.saveUsage() }; nudge.trySend(Unit) }
    }

    fun edit(f: (Prefs) -> Prefs) {
        _state.update { s -> s.copy(prefs = f(s.prefs).let { if (s.vpns.isEmpty()) it.withoutVpn() else if (s.vpns.none { v -> v.id == it.vpn }) it.copy(vpn = s.vpns[0].id) else it }) }
        scope.launch { store.savePrefs(_state.value.prefs); pushConfig(); pushLinks(); refresh() }
    }

    fun connectSecond(ssid: String, pass: String?, wpa3: Boolean) {
        scope.launch {
            val w = if (pass == null) store.secondWifi ?: return@launch else Store.SavedWifi(ssid, pass, wpa3)
            store.secondWifi = w
            _state.update { it.copy(secondSsid = w.ssid) }
            networks.connectSecond(w)
        }
    }
    fun disconnectSecond() { networks.disconnectSecond() }

    fun speedTest(key: String) {
        if (_state.value.testing != null) return
        val ids = _state.value.links.filter { it.state == LinkState.UP && (if (key == "all") it.usable else it.key == key) }.map { it.id }
        if (ids.isEmpty()) return
        _state.update { it.copy(testing = key, tests = it.tests - key) }
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { JSONObject(engine.speedTest(JSONArray(ids).toString())).run { SpeedResult(getDouble("down"), getDouble("up"), getLong("used"), getDouble("idle"), getDouble("load")) } } }
            _state.update { it.copy(testing = null, tests = it.tests + (key to r)) }
        }
    }
    /** يقيس كل الخوادم معاً عبر الخط الحالي. */
    fun testDns() {
        if (_state.value.dnsTesting) return
        _state.update { it.copy(dnsTesting = true, dnsTests = emptyMap()) }
        scope.launch(Dispatchers.IO) {
            val p = _state.value.prefs
            val all = DNS_PRESETS + if (p.dns.isNotEmpty() && p.dns !in DNS_PRESETS) listOfNotNull(p.dnsServer()?.let { p.dns to it }) else emptyList()
            coroutineScope { all.forEach { (id, d) -> launch {
                val ms = runCatching { engine.testDNS(d.json(p.dnsEncrypted).toString()) }.getOrNull()
                _state.update { it.copy(dnsTests = it.dnsTests + (id to ms)) }
            } } }
            _state.update { it.copy(dnsTesting = false) }
        }
    }
    // ---- VPN ----
    fun draftVpn(text: String?, name: String = "") = _state.update { it.copy(vpnDraft = text?.let { t -> VpnDraft(t, name) }) }

    /** يعيد وصف الإعداد، أو يرمي رمز الخطأ في رسالته. */
    fun checkVpn(text: String) = JSONObject(Mobile.checkVPN(text))

    fun addVpn(text: String, name: String): String {
        val i = checkVpn(text)
        val v = VpnProfile(java.util.UUID.randomUUID().toString(), name.trim().ifEmpty { i.getString("name").ifEmpty { i.getString("host") } }.take(40), i.getString("kind"), i.getString("host"))
        store.vpns += Store.SavedVpn(v, text)
        _state.update { it.copy(vpns = it.vpns + v, vpnDraft = null) }
        edit { it.copy(vpn = v.id) }
        testVpn(v.id)
        return v.id
    }

    fun removeVpn(id: String) {
        store.vpns = store.vpns.filter { it.profile.id != id }
        _state.update { it.copy(vpns = it.vpns.filter { v -> v.id != id }, vpnTests = it.vpnTests - id) }
        edit { it }
    }

    /** اتصال حقيقي بالخادم، ثم قراءة العنوان والدولة من خارجه. */
    fun testVpn(id: String) {
        val conf = store.vpns.find { it.profile.id == id }?.conf ?: return
        if (id in _state.value.vpnTests && _state.value.vpnTests[id] == null) return
        _state.update { it.copy(vpnTests = it.vpnTests + (id to null)) }
        scope.launch(Dispatchers.IO) {
            val r = runCatching { JSONObject(engine.testVPN(conf)).run { VpnTest(getString("ip"), getString("country"), getDouble("ping")) } }
            withContext(one) {
                r.onSuccess { t -> store.vpns = store.vpns.map { if (it.profile.id == id) Store.SavedVpn(it.profile.copy(ip = t.ip, country = t.country), it.conf) else it } }
                _state.update { it.copy(vpnTests = it.vpnTests + (id to r), vpns = store.vpns.map { v -> v.profile }) }
            }
        }
    }

    /** من البلاطة والويدجت: بين الدمج العادي وكل شيء عبر VPN. */
    fun toggleVpn() { if (_state.value.vpns.isNotEmpty()) edit { it.copy(exit = if (it.exit == VPN) "" else VPN) } }

    // ---- فحص Wi-Fi المزدوج ----
    private val wifiCheck = WifiCheck(app)
    fun checkWifi(live: Boolean) {
        if (_state.value.wifiTrying) return
        _state.update { it.copy(wifi = wifiCheck.support(), wifiTrying = live, wifiTrial = if (live) null else it.wifiTrial) }
        if (live) scope.launch { val t = wifiCheck.trial(); _state.update { it.copy(wifi = wifiCheck.support(), wifiTrial = t, wifiTrying = false) } }
    }
    fun wifiReport() = _state.value.run { wifiCheck.report(wifi ?: wifiCheck.support(), wifiTrial) }

    private var toggled = 0L
    /** تشغيل أو إيقاف من بلاطة أو ويدجت. الضغط المتكرر لا يبدأ مرتين. false: تلزم موافقة المستخدم من التطبيق. */
    fun toggle(ctx: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - toggled < 900) return true
        if (!_state.value.merging && android.net.VpnService.prepare(ctx) != null) return false
        toggled = now
        if (_state.value.merging) stop(ctx) else start(ctx)
        return true
    }

    fun cancelTest() = engine.cancelSpeedTest()

    fun start(ctx: Context) { ctx.startForegroundService(Intent(ctx, MergeService::class.java)) }
    fun stop(ctx: Context) { ctx.startService(Intent(ctx, MergeService::class.java).setAction(MergeService.STOP)) }
}
