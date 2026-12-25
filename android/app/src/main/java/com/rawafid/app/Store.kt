package com.rawafid.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.time.LocalDate
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** الإعدادات وسجل الاستهلاك والأحداث، محلياً فقط. */
class Store(ctx: Context) {
    private val sp = ctx.getSharedPreferences("rawafid", Context.MODE_PRIVATE)
    private val usageFile = File(ctx.filesDir, "usage.json")
    private val eventFile = File(ctx.filesDir, "events.json")

    fun loadPrefs(): Prefs = runCatching { prefsFrom(JSONObject(sp.getString("prefs", "{}")!!)) }.getOrDefault(Prefs())
    fun savePrefs(p: Prefs) = sp.edit().putString("prefs", p.toJson().toString()).apply()

    /** يوم → خط → استهلاك. */
    val usage: MutableMap<String, MutableMap<String, Usage>> = runCatching {
        val o = JSONObject(usageFile.readText())
        o.keys().asSequence().associateWithTo(mutableMapOf()) { d ->
            val x = o.getJSONObject(d)
            x.keys().asSequence().associateWithTo(mutableMapOf()) { k -> x.getJSONArray(k).let { Usage(it.getLong(0), it.getLong(1), it.optLong(2), it.optInt(3), it.optLong(4), it.optLong(5)) } }
        }
    }.getOrDefault(mutableMapOf())

    /** المستخدم يريد الدمج عاملاً. يبقى بعد موت العملية، ويقرؤه [Keeper]. */
    var wanted: Boolean
        get() = sp.getBoolean("wanted", false)
        set(v) = sp.edit().putBoolean("wanted", v).apply()

    /** يوم → أعلى سرعة إجمالية (بايت/ث). */
    val peaks: MutableMap<String, Double> = runCatching { JSONObject(sp.getString("peaks", "{}")!!).let { o -> o.keys().asSequence().associateWithTo(mutableMapOf()) { o.getDouble(it) } } }.getOrDefault(mutableMapOf())

    fun add(day: String, key: String, u: Usage) {
        val m = usage.getOrPut(day) { mutableMapOf() }
        m[key] = (m[key] ?: Usage()) + u
    }

    fun saveUsage() {
        val oldest = LocalDate.now().minusDays(62).toString()
        usage.keys.removeAll { it < oldest }
        peaks.keys.removeAll { it < oldest }
        sp.edit().putString("peaks", JSONObject(peaks as Map<*, *>).toString()).apply()
        val o = JSONObject()
        usage.forEach { (d, m) -> o.put(d, JSONObject().also { x -> m.forEach { (k, u) -> x.put(k, JSONArray(listOf(u.rx, u.tx, u.up, u.drops, u.pingSum, u.pingT))) } }) }
        replace(usageFile, o.toString())
    }

    var events: List<Event> = runCatching {
        val a = JSONArray(eventFile.readText())
        (0 until a.length()).map { a.getJSONObject(it).run { Event(getLong("t"), getString("k"), getString("l"), getString("n")) } }
    }.getOrDefault(emptyList())
        private set

    fun addEvent(e: Event) {
        events = (listOf(e) + events).take(300)
        replace(eventFile, JSONArray(events.map { JSONObject().put("t", it.at).put("k", it.kind).put("l", it.key).put("n", it.name) }).toString())
    }

    /** كتابة ذرية: لا يضيع السجل إذا أُغلق الهاتف أثناء الحفظ. */
    private fun replace(f: File, s: String) {
        val t = File(f.path + ".tmp")
        t.writeText(s)
        t.renameTo(f)
    }

    // ---- Wi-Fi الثاني: كلمة المرور مشفرة بمفتاح لا يغادر الجهاز ----
    data class SavedWifi(val ssid: String, val pass: String, val wpa3: Boolean)

    var secondWifi: SavedWifi?
        get() = runCatching {
            val o = JSONObject(sp.getString("wifi2", null) ?: return null)
            SavedWifi(o.getString("s"), decrypt(o.getString("p")), o.getBoolean("w3"))
        }.getOrNull()
        set(v) {
            val e = sp.edit()
            if (v == null) e.remove("wifi2") else e.putString("wifi2", JSONObject().put("s", v.ssid).put("p", encrypt(v.pass)).put("w3", v.wpa3).toString())
            e.apply()
        }

    // ---- إعدادات VPN: النص كاملاً مشفر، ففيه المفتاح وكلمة المرور ----
    class SavedVpn(val profile: VpnProfile, val conf: String)

    var vpns: List<SavedVpn>
        get() = runCatching {
            val a = JSONArray(decrypt(sp.getString("vpns", null) ?: return emptyList()))
            (0 until a.length()).map { a.getJSONObject(it).run { SavedVpn(VpnProfile(getString("id"), getString("n"), getString("k"), getString("h"), optString("ip"), optString("cc")), getString("c")) } }
        }.getOrDefault(emptyList())
        set(v) {
            val e = sp.edit()
            if (v.isEmpty()) e.remove("vpns") else e.putString("vpns", encrypt(JSONArray(v.map { it.profile.run { JSONObject().put("id", id).put("n", name).put("k", kind).put("h", host).put("ip", ip).put("cc", country).put("c", it.conf) } }).toString()))
            e.apply()
        }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("wifi", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("wifi", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    private fun encrypt(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }
    private fun decrypt(s: String): String {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
        return String(c.doFinal(b, 12, b.size - 12))
    }
}
