package com.rawafid.app

import org.json.JSONArray
import org.json.JSONObject

const val WIFI = "wifi"
const val WIFI2 = "wifi2"
const val ETHERNET = "ethernet"
const val CELLULAR = "cellular"
const val VPN = "vpn" // خط افتراضي: خادم من إعداد المستخدم

enum class Mode(val id: String) { BALANCED("balanced"), SPEED("speed"), STABILITY("stability"), GAMING("gaming"), SAVER("saver") }

/** حالة الخط كما يراها المستخدم. */
enum class LinkState { CHECKING, UP, DOWN, LOGIN }

data class LinkUi(
    val id: Long, val key: String, val name: String, val state: LinkState,
    val metered: Boolean = false, val excluded: Boolean = false, val capped: Boolean = false, val backup: Boolean = false,
    val rxRate: Double = 0.0, val txRate: Double = 0.0,
    val ping: Double? = null, val jitter: Double = 0.0, val loss: Double = 0.0, val weak: Boolean = false,
    val ip: String = "", val country: String = "", val rx: Long = 0, val tx: Long = 0,
) {
    val usable get() = state == LinkState.UP && !excluded && !capped
}

data class Event(val at: Long, val kind: String, val key: String, val name: String)
data class SpeedResult(val down: Double, val up: Double, val used: Long, val idle: Double = 0.0, val load: Double = 0.0)

/** ما سُجل لخط في يوم. [up] ثواني الاتصال أثناء الدمج، و[pingSum]/[pingT] متوسط الاستجابة الموزون بالزمن. */
data class Usage(val rx: Long = 0, val tx: Long = 0, val up: Long = 0, val drops: Int = 0, val pingSum: Long = 0, val pingT: Long = 0) {
    val total get() = rx + tx
    val ping get() = if (pingT > 0) pingSum.toDouble() / pingT else null
    operator fun plus(o: Usage) = Usage(rx + o.rx, tx + o.tx, up + o.up, drops + o.drops, pingSum + o.pingSum, pingT + o.pingT)
}

/** مجموع كل خط خلال أيام، الأكثر استخداماً أولاً. */
fun totals(days: Collection<Map<String, Usage>>): List<Pair<String, Usage>> =
    days.flatMap { it.entries }.groupBy({ it.key }, { it.value }).mapValues { (_, v) -> v.reduce(Usage::plus) }.toList().sortedByDescending { it.second.total }

enum class Grade { EXCELLENT, GOOD, FAIR, POOR }

/** درجة 0..100 من الاستجابة والتذبذب والفقد المقيسة، أو null قبل أول قياس. */
fun score(l: LinkUi): Int? = l.ping?.let { p ->
    (100 - ((p - 20) * .15).coerceIn(0.0, 40.0) - (l.jitter * .8).coerceIn(0.0, 25.0) - (l.loss * 3).coerceIn(0.0, 60.0)).toInt().coerceAtLeast(0)
}
fun grade(l: LinkUi): Grade? = score(l)?.let { if (it >= 85) Grade.EXCELLENT else if (it >= 65) Grade.GOOD else if (it >= 40) Grade.FAIR else Grade.POOR }

/** أفضل خط جودةً، إذا وُجد ما يُقارن به. */
fun bestLink(ls: List<LinkUi>): LinkUi? = ls.filter { it.usable && it.ping != null }.takeIf { it.size > 1 }?.minWithOrNull(compareBy({ -(score(it) ?: 0) }, { it.ping }))

// ---- VPN ----
/** إعداد حفظه المستخدم. نصه وأسراره في [Store] مشفرة، ولا تصل إلى الشاشات. */
data class VpnProfile(val id: String, val name: String, val kind: String, val host: String, val ip: String = "", val country: String = "")
data class VpnLive(val state: LinkState, val ip: String, val country: String, val ping: Double?, val via: List<String>, val rate: Double, val since: Long, val err: String, val bytes: Long = 0)
data class VpnTest(val ip: String, val country: String, val ping: Double)

/** قيم من ملف أو رابط لم يؤكدها المستخدم بعد. */
data class VpnDraft(val text: String, val name: String)

fun Prefs.usesVpn() = exit == VPN || rules.containsValue(VPN) || sites.containsValue(VPN)
fun Prefs.withoutVpn() = copy(exit = if (exit == VPN) "" else exit, rules = rules.filterValues { it != VPN }, sites = sites.filterValues { it != VPN }, vpn = "")

/** اسم مستخدم وكلمة مرور داخل ملف OpenVPN نفسه، كما تسمح صيغته. */
fun withLogin(conf: String, user: String, pass: String): String {
    fun one(s: String) = s.replace("\r", "").replace("\n", "")
    return conf.trimEnd() + "\n<auth-user-pass>\n${one(user)}\n${one(pass)}\n</auth-user-pass>\n"
}

enum class Status(val label: Int) { OFF(R.string.t_off), ON(R.string.t_on), PROBLEM(R.string.t_problem) }
fun State.status() = when {
    !merging -> Status.OFF
    links.none { it.usable } && links.none { it.state == LinkState.CHECKING } -> Status.PROBLEM
    prefs.exit == VPN && vpn != null && (vpn.state == LinkState.DOWN || vpn.err.isNotEmpty()) -> Status.PROBLEM
    else -> Status.ON
}

// ---- DNS ----
data class Dns(val servers: List<String>, val doh: String) {
    fun json(encrypted: Boolean): JSONObject = JSONObject().put("servers", JSONArray(servers)).put("doh", if (encrypted || servers.isEmpty()) doh else "")
}
val DNS_PRESETS = linkedMapOf(
    "cloudflare" to Dns(listOf("1.1.1.1", "1.0.0.1"), "https://cloudflare-dns.com/dns-query"),
    "google" to Dns(listOf("8.8.8.8", "8.8.4.4"), "https://dns.google/dns-query"),
    "quad9" to Dns(listOf("9.9.9.9", "149.112.112.112"), "https://dns.quad9.net/dns-query"),
    "adguard" to Dns(listOf("94.140.14.14", "94.140.15.15"), "https://dns.adguard-dns.com/dns-query"),
    "family" to Dns(listOf("1.1.1.3", "1.0.0.3"), "https://family.cloudflare-dns.com/dns-query"),
)

/** خادم يكتبه المستخدم: عنوان IPv4 أو أكثر، أو رابط DoH. null إذا لم يكن صالحاً. */
fun dnsFrom(s: String): Dns? {
    val t = s.trim()
    if (t.startsWith("https://", true)) {
        val u = runCatching { java.net.URI(t) }.getOrNull() ?: return null
        return if (u.host.isNullOrEmpty() || u.userInfo != null) null else Dns(emptyList(), t)
    }
    val ips = t.split(',', ' ', '\n').filter { it.isNotBlank() }
    val ok = ips.isNotEmpty() && ips.size <= 4 && ips.all { x -> x.split('.').let { p -> p.size == 4 && p.all { n -> n.length in 1..3 && n.all(Char::isDigit) && n.toInt() <= 255 } } && x != "0.0.0.0" }
    return if (ok) Dns(ips, "") else null
}
fun Prefs.dnsServer(): Dns? = if (dns.isEmpty()) null else DNS_PRESETS[dns] ?: dnsFrom(dns)

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class Prefs(
    val mode: Mode = Mode.BALANCED,
    val rules: Map<String, String> = emptyMap(), // اسم الحزمة → القاعدة
    val exit: String = "", // خط واحد يخرج منه كل شيء، أو فارغ للدمج
    val strict: Boolean = false,
    val sites: Map<String, String> = emptyMap(), // نطاق → خط
    val excluded: Set<String> = emptySet(),
    val backup: Set<String> = emptySet(),
    val cellCapGb: Int = 0, // 0 = بلا حد
    val theme: ThemeMode = ThemeMode.DARK,
    val accent: Int = 0,
    val lang: String = "",
    val startOnBoot: Boolean = false,
    val notifyChanges: Boolean = true,
    val dns: String = "", // فارغ = DNS كل خط، أو اسم من DNS_PRESETS، أو خادم مكتوب
    val dnsEncrypted: Boolean = true,
    val lowPower: Boolean = false,
    val black: Boolean = false, // خلفية سوداء تماماً في السمة الداكنة
    val vpn: String = "", // معرّف إعداد VPN المختار
)

fun Prefs.toJson(): JSONObject = JSONObject()
    .put("mode", mode.id).put("rules", JSONObject(rules)).put("exit", exit).put("strict", strict).put("sites", JSONObject(sites)).put("excluded", JSONArray(excluded)).put("backup", JSONArray(backup))
    .put("cap", cellCapGb).put("theme", theme.name).put("accent", accent).put("lang", lang).put("boot", startOnBoot).put("notify", notifyChanges)
    .put("dns", dns).put("dnsEnc", dnsEncrypted).put("low", lowPower).put("black", black).put("vpn", vpn)

/** يقبل ملف إعدادات صدّره التطبيق فقط، ويتجاهل القيم غير المعروفة. */
fun importPrefs(text: String): Prefs? = runCatching {
    val o = JSONObject(text)
    if (!o.has("mode") || !o.has("rules")) return null
    val lines = setOf(WIFI, WIFI2, CELLULAR, ETHERNET, VPN)
    val p = prefsFrom(o)
    p.copy(rules = p.rules.filterValues { it in lines || it == "ping" || it == "nometered" }, exit = p.exit.takeIf { it in lines } ?: "",
        sites = p.sites.filter { (d, k) -> siteOf(d) == d && (k in lines || k == "ping" || k == "auto") }, cellCapGb = p.cellCapGb.coerceIn(0, 10_000),
        accent = p.accent.coerceIn(0, 6), lang = p.lang.takeIf { it == "ar" || it == "en" } ?: "", dns = p.dns.takeIf { it in DNS_PRESETS || dnsFrom(it) != null } ?: "")
}.getOrNull()

/** أعلى سرعة إجمالية في يوم، بايت/ث. */
data class Day(val peak: Double)

fun prefsFrom(o: JSONObject): Prefs {
    fun set(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map(a::getString).toSet() } ?: emptySet()
    fun map(k: String) = (o.optJSONObject(k) ?: JSONObject()).let { m -> m.keys().asSequence().associateWith { m.getString(it) } }
    return Prefs(
        Mode.entries.find { it.id == o.optString("mode") } ?: Mode.BALANCED,
        map("rules"), o.optString("exit"), o.optBoolean("strict"), map("sites"), set("excluded"), set("backup"),
        o.optInt("cap"), ThemeMode.entries.find { it.name == o.optString("theme") } ?: ThemeMode.DARK,
        o.optInt("accent"), o.optString("lang"), o.optBoolean("boot"), o.optBoolean("notify", true),
        o.optString("dns"), o.optBoolean("dnsEnc", true), o.optBoolean("low"), o.optBoolean("black"), o.optString("vpn"),
    )
}

/** ينظف ما يلصقه المستخدم (رابطاً كاملاً مثلاً) إلى نطاق، أو null إن لم يكن صالحاً. */
fun siteOf(s: String): String? {
    val h = s.trim().lowercase().substringAfter("://").substringBefore('/').substringBefore(':').removePrefix("www.").trimEnd('.')
    val a = runCatching { java.net.IDN.toASCII(h) }.getOrNull() ?: return null
    return a.takeIf { Regex("([a-z0-9]([a-z0-9-]*[a-z0-9])?\\.)+[a-z][a-z0-9-]+").matches(it) }
}

/**
 * نطاقات IPv4 العامة فقط: الشبكة المحلية (طابعة، راوتر، تلفاز) تبقى خارج النفق كي تعمل كالمعتاد.
 * يعيد أقل عدد من المسارات تغطي كل شيء عدا [skip].
 */
fun routesExcept(skip: List<Pair<Long, Int>>): List<Pair<Long, Int>> {
    fun size(p: Int) = 1L shl (32 - p)
    fun walk(base: Long, p: Int): List<Pair<Long, Int>> {
        val end = base + size(p)
        val hits = skip.filter { (b, q) -> b < end && b + size(q) > base }
        if (hits.isEmpty()) return listOf(base to p)
        if (hits.any { (b, q) -> b <= base && b + size(q) >= end }) return emptyList()
        return walk(base, p + 1) + walk(base + size(p + 1), p + 1)
    }
    return walk(0, 0)
}

fun ip(s: String): Long = s.split('.').fold(0L) { a, x -> a * 256 + x.toLong() }
fun ip(v: Long): String = "${v shr 24 and 255}.${v shr 16 and 255}.${v shr 8 and 255}.${v and 255}"

val PRIVATE_NETS = listOf("0.0.0.0" to 8, "10.0.0.0" to 8, "127.0.0.0" to 8, "169.254.0.0" to 16, "172.16.0.0" to 12, "192.168.0.0" to 16, "224.0.0.0" to 3).map { ip(it.first) to it.second }
