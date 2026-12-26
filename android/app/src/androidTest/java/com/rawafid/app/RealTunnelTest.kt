package com.rawafid.app

import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Debug
import android.os.Process
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * الدمج الحقيقي على محاكٍ فيه Wi-Fi وبيانات: نشغّل من الزر، ونمرر حركة تطبيق آخر (shell)،
 * ثم نغيّر عنوان الخروج ونقطع الخطوط ونعيدها.
 */
@RunWith(AndroidJUnit4::class)
class RealTunnelTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val app = ins.targetContext
    private val core get() = app.core
    private val dev = UiDevice.getInstance(ins)

    private fun sh(c: String) = ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand(c)).bufferedReader().readText()
    private fun link(k: String) = core.state.value.links.find { it.key == k }
    private fun wait(what: String, sec: Int = 40, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + sec * 1000
        while (!ok()) {
            if (System.currentTimeMillis() > end) throw AssertionError("$what; last error: $lastError\n${core.state.value.links}\n${core.state.value.events}")
            Thread.sleep(300)
        }
    }
    private var lastError = ""
    /** الإعداد يصل إلى المحرك على خيط آخر؛ ننتظره قبل السؤال. */
    private fun edit(f: (Prefs) -> Prefs) { core.edit(f); Thread.sleep(500) }
    private fun ask(method: String, arg: String, rate: Int = 0) = app.contentResolver.call(Uri.parse("content://com.rawafid.app.test.traffic"), method, arg, android.os.Bundle().apply { putInt("rate", rate) })!!.also { lastError = it.getString("e") ?: "" }
    /** تنزيل من تطبيق آخر؛ يعيد عدد البايتات أو 0. */
    private fun get(n: Int = 1_000_000, rate: Int = 0) = ask("get", "https://speed.cloudflare.com/__down?bytes=$n", rate).getLong("n")
    private val other by lazy { app.packageManager.getPackageUid("com.rawafid.app.test", 0) }
    private fun step(s: String) = Log.i("rawafid-test", s)
    private fun notifications() = app.getSystemService(NotificationManager::class.java).activeNotifications.map { it.notification.extras }

    private fun rx(k: String): Long { Thread.sleep(1500); return link(k)?.rx ?: 0 }
    private fun shot(n: String) { dev.takeScreenshot(java.io.File(app.getExternalFilesDir(null), "$n.png")) }

    @After fun restore() { sh("svc wifi enable"); sh("svc data enable") }

    private fun arg(k: String) = InstrumentationRegistry.getArguments().getString(k)?.let { String(android.util.Base64.decode(it, android.util.Base64.DEFAULT)) }
    private fun add(conf: String, name: String): String {
        val id = core.addVpn(conf, name)
        wait("vpn test $name", 60) { core.state.value.vpnTests[id] != null }
        step("vpn test $name: ${core.state.value.vpnTests[id]}")
        return id
    }

    /** خادما WireGuard وShadowsocks حقيقيان على الجهاز المضيف، يصلهما المحاكي من خطيه. */
    private fun vpn() {
        val wg = arg("wg"); val ss = arg("ss")
        if (wg == null || ss == null) { step("vpn skipped: no servers"); return }
        assertEquals("kind", runCatching { core.checkVpn("vless://a@b:1") }.exceptionOrNull()?.message)
        val a = add(wg, "WG")
        core.state.value.vpnTests[a]!!.getOrThrow()
        edit { it.copy(exit = VPN) }
        wait("vpn up", 30) { core.state.value.vpn?.state == LinkState.UP }
        val b0 = core.state.value.vpn!!.bytes
        repeat(3) { assertEquals(lastError, 1_000_000L, get()) }
        Thread.sleep(1500)
        val moved = core.state.value.vpn!!.bytes - b0
        assertTrue("through vpn: $moved", moved > 3_000_000)
        assertEquals(Status.ON, core.state.value.status())

        // خادم لا يجيب: لا شيء يخرج بالعنوان الحقيقي، والحالة «مشكلة»
        val dead = add(wg.replace(Regex(":\\d+\\s*$"), ":9\n"), "dead")
        assertEquals("handshake", core.state.value.vpnTests[dead]!!.exceptionOrNull()?.message)
        assertEquals("must not leak", 0L, get(1000))
        wait("problem shown", 60) { core.state.value.status() == Status.PROBLEM }
        shot("vpn-dead")
        core.removeVpn(dead)
        wait("back on WG", 40) { get() == 1_000_000L }

        // Shadowsocks: الدمج وVPN معاً، فتمر التنزيلات من الخطين وبعنوان الخادم
        val b = add(ss, "SS")
        core.state.value.vpnTests[b]!!.getOrThrow()
        wait("ss up", 30) { core.state.value.vpn?.state == LinkState.UP }
        val w = rx(WIFI); val c = rx(CELLULAR); val v = core.state.value.vpn!!.bytes
        val sizes = java.util.Collections.synchronizedList(mutableListOf<Long>())
        List(20) { kotlin.concurrent.thread { sizes += get(3_000_000, 600_000) } }.forEach { it.join() }
        assertEquals(lastError, List(20) { 3_000_000L }, sizes.toList())
        val dw = rx(WIFI) - w; val dc = rx(CELLULAR) - c; val dv = core.state.value.vpn!!.bytes - v
        step("vpn wg=$moved; ss wifi=$dw cell=$dc vpn=$dv")
        assertTrue("merged through vpn: wifi=$dw cell=$dc vpn=$dv", dw > 3_000_000 && dc > 3_000_000 && dv > 60_000_000)
        shot("vpn-ss")

        // البلاطة الثانية: العودة إلى الدمج العادي ثم إلى VPN
        val tile = "com.rawafid.app/.VpnTile"
        sh("cmd statusbar add-tile $tile"); Thread.sleep(2000)
        sh("cmd statusbar click-tile $tile")
        wait("vpn tile off") { core.state.value.prefs.exit.isEmpty() }
        wait("normal again", 20) { get() == 1_000_000L }
        sh("cmd statusbar click-tile $tile")
        wait("vpn tile on") { core.state.value.prefs.exit == VPN }
        sh("cmd statusbar remove-tile $tile"); sh("cmd statusbar collapse")
        // المحفوظ على القرص لا يحوي المفتاح
        val disk = java.io.File(app.dataDir, "shared_prefs").listFiles()!!.joinToString { it.readText() }
        assertTrue("key in the clear", Regex("PrivateKey = (\\S+)").find(wg)!!.groupValues[1] !in disk && ss.trim() !in disk && "PrivateKey" !in disk)
        core.state.value.vpns.forEach { core.removeVpn(it.id) }
        wait("vpn removed") { core.state.value.prefs.exit.isEmpty() && core.state.value.vpns.isEmpty() }
        step("vpn ok")
    }

    /** الويدجت كما يرسمها النظام، وزرها يوقف ويشغّل، والضغط المتكرر لا يعكس. */
    private fun widget() {
        fun press(times: Int) = ins.runOnMainSync {
            val v = MergeWidget.views(app).apply(app, android.widget.FrameLayout(app))
            repeat(times) { v.findViewById<android.view.View>(R.id.w_power).performClick() }
        }
        press(3)
        wait("widget stops") { !core.state.value.merging }
        Thread.sleep(2000)
        assertTrue(!core.state.value.merging)
        press(1)
        wait("widget starts", 60) { core.state.value.merging && link(WIFI)?.usable == true && link(CELLULAR)?.usable == true }
        step("widget ok; ${core.run { checkWifi(false); wifiReport() }}")
    }

    @Test fun mergeForReal() {
        sh("appops set ${app.packageName} ACTIVATE_VPN allow")
        if (android.os.Build.VERSION.SDK_INT >= 33) sh("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        sh("svc wifi enable"); sh("svc data enable")
        edit { Prefs(lang = "en", mode = Mode.SPEED) }
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

        wait("internet before merging", 60) { get(1000) == 1000L }
        val start = dev.wait(Until.findObject(By.text("Start merging")), 20_000)
        assertNotNull("start button", start)
        start.click()
        wait("both lines up", 60) { core.state.value.merging && link(WIFI)?.usable == true && link(CELLULAR)?.usable == true }

        // الدمج: حركة تطبيق آخر تتوزع على الخطين وتصل كاملة
        val w = rx(WIFI); val c = rx(CELLULAR)
        // عشرون تنزيلاً معاً (الخط المقيس سريعاً يأخذ الأولى إذا كان الآخر مشغولاً بحركة خلفية، انظر TestSpreadReachesUnmeasuredLine)، كما يفعل مدير تنزيل. بسرعة محدودة كي تتزامن فعلاً: شبكة المحاكي تنهي كلاً منها قبل بدء التالي
        val sizes = java.util.Collections.synchronizedList(mutableListOf<Long>())
        List(20) { kotlin.concurrent.thread { sizes += get(3_000_000, 600_000) } }.forEach { it.join() }
        assertEquals(lastError, List(20) { 3_000_000L }, sizes.toList())
        val dw = rx(WIFI) - w; val dc = rx(CELLULAR) - c
        assertTrue("both used: wifi=$dw cell=$dc", dw > 3_000_000 && dc > 3_000_000 && dw + dc > 60_000_000)
        assertTrue("traffic attributed to the app", (core.state.value.apps[other] ?: 0) > 60_000_000)
        shot("merged")
        step("merged wifi=$dw cell=$dc")

        // الإشعار الدائم: السرعة وعدد الخطوط وسطر لكل خط وزر إيقاف
        val n = app.getSystemService(NotificationManager::class.java).activeNotifications.first { it.id == 1 }.notification
        val big = n.extras.getCharSequence("android.bigText").toString()
        assertTrue(n.extras.getCharSequence("android.title").toString(), "2 lines" in n.extras.getCharSequence("android.title").toString())
        assertTrue(big, "Wi-Fi:" in big && "Mobile data:" in big && "↓" in big)
        assertEquals(1, n.actions.size)

        // عنوان خروج واحد
        edit { it.copy(exit = CELLULAR) }
        val w1 = rx(WIFI); val c1 = rx(CELLULAR)
        repeat(4) { assertEquals(lastError, 1_000_000L, get()) }
        val dw1 = rx(WIFI) - w1; val dc1 = rx(CELLULAR) - c1
        assertTrue("exit: wifi=$dw1 cell=$dc1", dc1 > 4_000_000 && dw1 < 100_000)
        shot("exit")

        // موقع محدد يخالف عنوان الخروج، بالاسم الحقيقي القادم من DNS
        edit { it.copy(sites = mapOf("cloudflare.com" to WIFI)) }
        val w2 = rx(WIFI)
        repeat(3) { assertEquals(lastError, 1_000_000L, get()) }
        assertTrue("site rule", rx(WIFI) - w2 > 3_000_000)
        edit { it.copy(sites = emptyMap()) }
        step("exit wifi=$dw1 cell=$dc1; site rule ok")

        // DNS المختار: كل خادم جاهز يُقاس فعلاً، والعائلي يحجب فنعرف أن السؤال مر منه
        core.testDns()
        wait("dns tests", 30) { !core.state.value.dnsTesting }
        step("dns ms: ${core.state.value.dnsTests}")
        assertTrue("${core.state.value.dnsTests}", core.state.value.dnsTests.values.count { it != null } >= 3)
        val normal = ask("dns", "malware.testcategory.com").getString("r")
        edit { it.copy(dns = "family") }
        val blocked = ask("dns", "nudity.testcategory.com").getString("r")
        step("dns normal=$normal family=$blocked ($lastError)")
        assertEquals("0.0.0.0", blocked)
        edit { it.copy(dnsEncrypted = false) }
        assertEquals("0.0.0.0", ask("dns", "phishing.testcategory.com").getString("r"))
        edit { it.copy(dns = "192.0.2.1") } // لا يجيب: لا رجوع صامتاً إلى خادم آخر
        assertEquals(null, ask("dns", "never-${System.nanoTime()}.example.com").getString("r"))
        edit { it.copy(dns = "", dnsEncrypted = true) }

        // انقطاع الخط المختار: الصارم يمنع، وغير الصارم يكمل من الآخر
        edit { it.copy(strict = true) }
        sh("svc data disable")
        wait("cell gone") { link(CELLULAR)?.usable != true }
        assertEquals("strict must not leak", 0L, get(1000))
        edit { it.copy(strict = false) }
        wait("falls back to wifi") { get() == 1_000_000L }
        sh("svc data enable")
        wait("cell back", 60) { link(CELLULAR)?.usable == true }

        // قاعدة تطبيق
        edit { it.copy(exit = "", rules = mapOf("com.rawafid.app.test" to CELLULAR)) }
        // تطبيقات النظام الأخرى حرة في استخدام Wi-Fi، فنطرح ما عُدّ لها: كل ما بقي هو تسرب من تطبيقنا
        fun others() = core.state.value.apps.filterKeys { it != other }.values.sum()
        val w3 = rx(WIFI); val c3 = rx(CELLULAR); val o3 = others(); val m3 = core.state.value.apps[other] ?: 0
        repeat(3) { assertEquals(lastError, 1_000_000L, get()) }
        val dw3 = rx(WIFI) - w3; val dc3 = rx(CELLULAR) - c3; val do3 = others() - o3; val dm3 = (core.state.value.apps[other] ?: 0) - m3
        step("app rule wifi=$dw3 cell=$dc3 otherApps=$do3 thisApp=$dm3")
        assertTrue("app rule: wifi=$dw3 otherApps=$do3", dw3 - do3 < 100_000 && dc3 > 3_000_000 && dm3 > 3_000_000)
        edit { it.copy(rules = emptyMap()) }

        // انقطاع Wi-Fi وعودته أثناء الدمج
        sh("svc wifi disable")
        wait("wifi gone") { link(WIFI)?.usable != true }
        wait("continues on cell", 20) { get() == 1_000_000L }
        shot("wifi-off")
        sh("svc wifi enable")
        wait("wifi back", 90) { link(WIFI)?.usable == true }

        // الحد الشهري: يتوقف خط البيانات وحده ويُسجل الحدث
        val day = java.time.LocalDate.now().toString()
        edit { it.copy(cellCapGb = 5) }
        core.store.add(day, CELLULAR, Usage(5_000_000_000, 0))
        wait("cap reached") { link(CELLULAR)?.capped == true }
        val c4 = rx(CELLULAR)
        repeat(3) { assertEquals(lastError, 1_000_000L, get()) }
        (rx(CELLULAR) - c4).let { assertTrue("cap: $it", it < 100_000) }
        assertTrue(core.state.value.events.any { it.kind == "capped" })
        core.store.add(day, CELLULAR, Usage(-5_000_000_000, 0))
        edit { it.copy(cellCapGb = 0) }
        wait("cap lifted") { link(CELLULAR)?.usable == true }

        // التقارير: ما عددناه موجود فيها، ومنه الانقطاعات ومدة الاتصال
        val u = totals(core.state.value.usage.values).toMap()
        step("report: $u")
        assertTrue("$u", u[WIFI]!!.drops >= 1 && u[WIFI]!!.up > 10 && u[WIFI]!!.ping!! > 0 && u[CELLULAR]!!.rx > 5_000_000)

        // الخلفية والشاشة مطفأة: النفق يعمل، ونقيس كلفته على المعالج والشبكة وهو خامل
        dev.pressHome(); dev.sleep()
        Thread.sleep(5000)
        assertEquals(lastError, 1_000_000L, get())
        Thread.sleep(5000)
        val cpu = Process.getElapsedCpuTime(); val b0 = core.state.value.links.sumOf { it.rx + it.tx }
        Thread.sleep(45_000)
        val used = Process.getElapsedCpuTime() - cpu
        core.setVisible(true); Thread.sleep(1500)
        val mem = Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss / 1024
        step("idle 45s: cpu=${used}ms traffic=${core.state.value.links.sumOf { it.rx + it.tx } - b0}B; memory=${mem}MB")
        assertTrue("idle cpu ${used}ms", used < 4500)
        assertTrue("memory ${mem}MB", mem < 400)
        dev.wakeUp(); sh("wm dismiss-keyguard")
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

        // زر الإعدادات السريعة: إيقاف ثم تشغيل
        val tile = "com.rawafid.app/.MergeTile"
        sh("cmd statusbar add-tile $tile"); Thread.sleep(2000)
        sh("cmd statusbar click-tile $tile")
        wait("tile stops") { !core.state.value.merging }
        Thread.sleep(1500)
        sh("cmd statusbar click-tile $tile")
        wait("tile starts") { core.state.value.merging && link(WIFI)?.usable == true && link(CELLULAR)?.usable == true }
        sh("cmd statusbar remove-tile $tile"); sh("cmd statusbar collapse")
        step("tile ok")

        vpn()
        widget()

        core.speedTest("all")
        wait("speed test", 60) { core.state.value.tests["all"] != null }
        val r = core.state.value.tests["all"]!!.getOrThrow()
        step("speed: $r")
        assertTrue("speed test cap: $r", r.used < 330_000_000)
        assertTrue("$r", r.idle > 0 && r.load > 0)
        assertTrue("$r", r.down > 1e5 && r.up > 1e5)

        val stop = dev.wait(Until.findObject(By.text("Stop merging")), 10_000)
        assertNotNull("stop button", stop)
        stop.click()
        wait("stopped") { !core.state.value.merging }
        wait("internet normal after stop", 20) { get() == 1_000_000L }
        assertTrue("tunnel removed", "10.111.222.1" !in sh("ip addr"))
    }
}
