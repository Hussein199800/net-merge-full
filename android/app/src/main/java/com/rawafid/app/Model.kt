package com.rawafid.app

import org.json.JSONArray
import org.json.JSONObject

const val WIFI = "wifi"
const val WIFI2 = "wifi2"
const val ETHERNET = "ethernet"
const val CELLULAR = "cellular"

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
data class SpeedResult(val down: Double, val up: Double, val used: Long)
data class Usage(val rx: Long, val tx: Long) { val total get() = rx + tx }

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
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val accent: Int = 0,
    val lang: String = "",
    val startOnBoot: Boolean = false,
    val notifyChanges: Boolean = true,
)

fun Prefs.toJson(): JSONObject = JSONObject()
    .put("mode", mode.id).put("rules", JSONObject(rules)).put("exit", exit).put("strict", strict).put("sites", JSONObject(sites)).put("excluded", JSONArray(excluded)).put("backup", JSONArray(backup))
    .put("cap", cellCapGb).put("theme", theme.name).put("accent", accent).put("lang", lang).put("boot", startOnBoot).put("notify", notifyChanges)

fun prefsFrom(o: JSONObject): Prefs {
    fun set(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map(a::getString).toSet() } ?: emptySet()
    fun map(k: String) = (o.optJSONObject(k) ?: JSONObject()).let { m -> m.keys().asSequence().associateWith { m.getString(it) } }
    return Prefs(
        Mode.entries.find { it.id == o.optString("mode") } ?: Mode.BALANCED,
        map("rules"), o.optString("exit"), o.optBoolean("strict"), map("sites"), set("excluded"), set("backup"),
        o.optInt("cap"), ThemeMode.entries.find { it.name == o.optString("theme") } ?: ThemeMode.SYSTEM,
        o.optInt("accent"), o.optString("lang"), o.optBoolean("boot"), o.optBoolean("notify", true),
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
