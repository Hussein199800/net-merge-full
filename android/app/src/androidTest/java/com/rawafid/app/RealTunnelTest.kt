package com.rawafid.app

import android.content.Intent
import android.os.ParcelFileDescriptor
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
            if (System.currentTimeMillis() > end) throw AssertionError("$what\n${core.state.value.links}\n${core.state.value.events}")
            Thread.sleep(300)
        }
    }
    /** تنزيل من تطبيق آخر؛ يعيد عدد البايتات أو 0. */
    private fun get(n: Int = 1_000_000) = sh("curl -s -m 25 -o /dev/null -w %{size_download} https://speed.cloudflare.com/__down?bytes=$n").trim().toLongOrNull() ?: 0
    private fun rx(k: String): Long { Thread.sleep(1500); return link(k)?.rx ?: 0 }
    private fun shot(n: String) { dev.takeScreenshot(java.io.File(app.getExternalFilesDir(null), "$n.png")) }

    @After fun restore() { sh("svc wifi enable"); sh("svc data enable") }

    @Test fun mergeForReal() {
        sh("appops set ${app.packageName} ACTIVATE_VPN allow")
        if (android.os.Build.VERSION.SDK_INT >= 33) sh("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        sh("svc wifi enable"); sh("svc data enable")
        core.edit { Prefs(lang = "en", mode = Mode.SPEED) }
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

        val start = dev.wait(Until.findObject(By.text("Start")), 20_000)
        assertNotNull("start button", start)
        start.click()
        wait("both lines up", 60) { core.state.value.merging && link(WIFI)?.usable == true && link(CELLULAR)?.usable == true }

        // الدمج: حركة تطبيق آخر تتوزع على الخطين وتصل كاملة
        val w = rx(WIFI); val c = rx(CELLULAR)
        repeat(8) { assertEquals(1_000_000L, get()) }
        val dw = rx(WIFI) - w; val dc = rx(CELLULAR) - c
        assertTrue("both used: wifi=$dw cell=$dc", dw > 900_000 && dc > 900_000 && dw + dc > 8_000_000)
        assertTrue("traffic attributed to the app", (core.state.value.apps[2000] ?: 0) > 7_000_000)
        shot("merged")

        // عنوان خروج واحد
        core.edit { it.copy(exit = CELLULAR) }
        val w1 = rx(WIFI); val c1 = rx(CELLULAR)
        repeat(4) { assertEquals(1_000_000L, get()) }
        val dw1 = rx(WIFI) - w1; val dc1 = rx(CELLULAR) - c1
        assertTrue("exit: wifi=$dw1 cell=$dc1", dc1 > 4_000_000 && dw1 < 100_000)
        shot("exit")

        // موقع محدد يخالف عنوان الخروج، بالاسم الحقيقي القادم من DNS
        core.edit { it.copy(sites = mapOf("cloudflare.com" to WIFI)) }
        val w2 = rx(WIFI)
        repeat(3) { assertEquals(1_000_000L, get()) }
        assertTrue("site rule", rx(WIFI) - w2 > 3_000_000)
        core.edit { it.copy(sites = emptyMap()) }

        // انقطاع الخط المختار: الصارم يمنع، وغير الصارم يكمل من الآخر
        core.edit { it.copy(strict = true) }
        sh("svc data disable")
        wait("cell gone") { link(CELLULAR)?.usable != true }
        assertEquals("strict must not leak", 0L, get(1000))
        core.edit { it.copy(strict = false) }
        wait("falls back to wifi") { get() == 1_000_000L }
        sh("svc data enable")
        wait("cell back", 60) { link(CELLULAR)?.usable == true }

        // قاعدة تطبيق
        core.edit { it.copy(exit = "", rules = mapOf("com.android.shell" to CELLULAR)) }
        val w3 = rx(WIFI)
        repeat(3) { assertEquals(1_000_000L, get()) }
        assertTrue("app rule", rx(WIFI) - w3 < 100_000)
        core.edit { it.copy(rules = emptyMap()) }

        // انقطاع Wi-Fi وعودته أثناء الدمج
        sh("svc wifi disable")
        wait("wifi gone") { link(WIFI)?.usable != true }
        wait("continues on cell", 20) { get() == 1_000_000L }
        shot("wifi-off")
        sh("svc wifi enable")
        wait("wifi back", 90) { link(WIFI)?.usable == true }

        core.speedTest("all")
        wait("speed test", 60) { core.state.value.tests["all"] != null }
        val r = core.state.value.tests["all"]!!.getOrThrow()
        assertTrue("$r", r.down > 1e5 && r.up > 1e5)

        val stop = dev.wait(Until.findObject(By.text("Stop")), 10_000)
        assertNotNull("stop button", stop)
        stop.click()
        wait("stopped") { !core.state.value.merging }
        wait("internet normal after stop", 20) { get() == 1_000_000L }
        assertTrue("tunnel removed", "10.111.222.1" !in sh("ip addr"))
    }
}
