package com.rawafid.app

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.rawafid.app.ui.Actions
import com.rawafid.app.ui.AppItem
import com.rawafid.app.ui.C
import com.rawafid.app.ui.DnsSettings
import com.rawafid.app.ui.ExitChoices
import com.rawafid.app.ui.SitesPanel
import com.rawafid.app.ui.LinkDetails
import com.rawafid.app.ui.RawafidTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate

/** يرسم الشاشات الفعلية ببيانات اختبار، ويحفظها PNG إذا ضُبط RAWAFID_SHOTS. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class ShotsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var toggles = 0
    private val act = object : Actions {
        override fun toggle() { toggles++ }
        override fun edit(f: (Prefs) -> Prefs) {}
        override fun speedTest(key: String) {}
        override fun testDns() {}
        override fun exportPrefs() {}
        override fun importPrefs() {}
        override fun connectSecond(ssid: String, pass: String?, wpa3: Boolean) {}
        override fun disconnectSecond() {}
        override fun pickVpnFile() {}
        override fun draftVpn(text: String?) {}
        override fun checkVpn(text: String) = runCatching { if ("remote" !in text) error("kind"); org.json.JSONObject().put("kind", "openvpn").put("host", "vpn.example.net").put("name", "").put("auth", true) }
        override fun addVpn(text: String, name: String) {}
        override fun removeVpn(id: String) {}
        override fun testVpn(id: String) {}
        override fun checkWifi(live: Boolean) {}
        override fun shareWifiReport() {}
        override fun addTile(vpn: Boolean) {}
        override fun addWidget() {}
    }
    private val links = listOf(
        LinkUi(1, WIFI, "Wi-Fi 5 GHz", LinkState.UP, rxRate = 7.8e6, txRate = 1.1e6, ping = 18.4, jitter = 2.1, ip = "203.0.113.7"),
        LinkUi(2, WIFI2, "Wi-Fi 2.4 GHz", LinkState.UP, rxRate = 3.1e6, txRate = .3e6, ping = 27.0, jitter = 4.0, ip = "198.51.100.2"),
        LinkUi(3, CELLULAR, "Touch", LinkState.UP, metered = true, rxRate = 4.4e6, txRate = .8e6, ping = 41.0, jitter = 9.0, ip = "192.0.2.9", country = "LB"),
    )
    private val on = State(true, links, history = (0..89).map { 9e6f + 6e6f * kotlin.math.sin(it / 7f) }, second = SecondWifi.CONNECTED, secondSsid = "Office",
        usage = (0..13L).associate { LocalDate.now().minusDays(it).toString() to mapOf(WIFI to Usage(3_000_000_000 - it * 150_000_000, 210_000_000, 30_000, if (it == 2L) 2 else 0, 30_000L * 19, 30_000), CELLULAR to Usage(700_000_000 + it * 30_000_000, 60_000_000, 28_000, 1, 28_000L * 44, 28_000)) },
        events = listOf(Event(System.currentTimeMillis(), "down", WIFI, "Wi-Fi 5 GHz"), Event(System.currentTimeMillis() - 90_000, "up", WIFI, "Wi-Fi 5 GHz"), Event(System.currentTimeMillis() - 200_000_000, "cap80", CELLULAR, "")),
        prefs = Prefs(rules = mapOf("game" to "ping", "bank" to WIFI), sites = mapOf("example.com" to CELLULAR, "game.net" to "ping"), cellCapGb = 50), days = mapOf(LocalDate.now().toString() to Day(26e6)))
    private val apps = listOf("المتصفح" to "b", "تدفّق" to "t", "لعبة" to "game", "تطبيق البنك" to "bank").mapIndexed { i, (l, p) -> AppItem(p, i, l, null, p == "game") }

    private fun shot(name: String, dark: Boolean = false, ltr: Boolean = false, ui: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent { CompositionLocalProvider(LocalLayoutDirection provides if (ltr) LayoutDirection.Ltr else LayoutDirection.Rtl) { RawafidTheme(if (dark) ThemeMode.DARK else ThemeMode.LIGHT, 0, content = ui) } }
        rule.mainClock.advanceTimeBy(1500)
        rule.onRoot().assertExists()
        val v = rule.activity.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888) // الساعة متوقفة بسبب الحركة المستمرة، فنرسم مباشرة
        rule.runOnUiThread { v.draw(android.graphics.Canvas(b)) }
        System.getenv("RAWAFID_SHOTS")?.let { d -> File(d).mkdirs(); File(d, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    @Test fun home() { shot("home") { Root(on, apps, 0, act) }; rule.onNodeWithTag("power").performClick(); assertEquals(1, toggles) }
    @Test fun homeDark() = shot("home-dark", true) { Root(on, apps, 0, act) }
    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h1500dp-xhdpi") fun homeFull() = shot("home-full", true) { Root(on, apps, 0, act) }
    @Test fun homeDrop() = shot("home-drop", true) { Root(on.copy(links = listOf(links[0].copy(state = LinkState.DOWN, rxRate = 0.0, txRate = 0.0, ping = null), links[2])), apps, 0, act) }
    @Test fun homeOff() = shot("home-off", true) { Root(State(links = links.take(1).map { it.copy(rxRate = 0.0, txRate = 0.0) }), apps, 0, act) }
    @Test fun homeEmpty() = shot("home-empty", true) { Root(State(), apps, 0, act) }
    @Test @Config(qualifiers = "en-ldltr-w360dp-h740dp-xhdpi") fun homeEnglish() = shot("home-en", true, ltr = true) { Root(on, apps, 0, act) }
    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h1500dp-xhdpi") fun apps() = shot("apps", true) { Root(on, apps, 0, act, 1) }
    @Test fun log() = shot("log") { Root(on, apps, 41_000_000_000, act, 2) }
    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h2900dp-xhdpi") fun settings() = shot("settings", true) { Root(on, apps, 1_200_000_000, act, 3) }
    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h1300dp-xhdpi") fun exit() = shot("exit") { Column(Modifier.fillMaxSize().background(C.bg).padding(16.dp), Arrangement.spacedBy(12.dp)) { ExitChoices(on.copy(prefs = Prefs(exit = CELLULAR)), act); SitesPanel(on, act) } }
    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h1300dp-xhdpi") fun logFull() = shot("log-full", true) { Root(on, apps, 41_000_000_000, act, 2) }
    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h1300dp-xhdpi") fun dns() = shot("dns", true) { Column(Modifier.fillMaxSize().background(C.bg).padding(16.dp), Arrangement.spacedBy(12.dp)) { DnsSettings(on.copy(prefs = Prefs(dns = "cloudflare"), dnsTests = mapOf("cloudflare" to 14.2, "google" to 21.0, "quad9" to 33.0, "adguard" to null, "family" to 15.0)), act) } }
    @Test @Config(qualifiers = "ar-ldrtl-w320dp-h600dp-xhdpi") fun homeSmall() = shot("home-small", true) { Root(on, apps, 0, act) }
    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h1150dp-xhdpi") fun about() = shot("about", true, ltr = false) { Column(Modifier.fillMaxSize().background(C.bg).padding(16.dp), Arrangement.spacedBy(12.dp)) { com.rawafid.app.ui.AboutScreen() } }
    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h1150dp-xhdpi") fun aboutLight() = shot("aboutLight", false, ltr = false) { Column(Modifier.fillMaxSize().background(C.bg).padding(16.dp), Arrangement.spacedBy(12.dp)) { com.rawafid.app.ui.AboutScreen() } }
    @Test @Config(qualifiers = "en-ldltr-w360dp-h1150dp-xhdpi") fun aboutEn() = shot("aboutEn", true, ltr = true) { Column(Modifier.fillMaxSize().background(C.bg).padding(16.dp), Arrangement.spacedBy(12.dp)) { com.rawafid.app.ui.AboutScreen() } }
    private val vpns = listOf(VpnProfile("1", "هولندا", "wireguard", "192.0.2.10", "192.0.2.10", "NL"), VpnProfile("2", "مفتاح البوت", "shadowsocks", "192.0.2.20", "192.0.2.20", "DE"))
    private val viaVpn = on.copy(vpns = vpns, prefs = on.prefs.copy(exit = VPN, vpn = "2"), vpn = VpnLive(LinkState.UP, "192.0.2.20", "DE", 58.0, listOf(WIFI, CELLULAR), 2e6, 1_766_000_000, "", 48_000_000),
        vpnTests = mapOf("1" to Result.failure(Exception("handshake")), "2" to Result.success(VpnTest("192.0.2.20", "DE", 58.0))))
    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h1700dp-xhdpi") fun vpn() = shot("vpn", true) { Column(Modifier.fillMaxSize().background(C.bg).padding(16.dp), Arrangement.spacedBy(12.dp)) { com.rawafid.app.ui.VpnScreen(viaVpn, act) } }
    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h1000dp-xhdpi") fun vpnEmpty() = shot("vpn-empty") { Column(Modifier.fillMaxSize().background(C.bg).padding(16.dp), Arrangement.spacedBy(12.dp)) { com.rawafid.app.ui.VpnScreen(on, act) } }
    @Test fun vpnAdd() = shot("vpn-add", true) { Column(Modifier.fillMaxSize().background(C.bg).padding(16.dp), Arrangement.spacedBy(12.dp)) { com.rawafid.app.ui.VpnAdd(VpnDraft("client\nremote vpn.example.net 1194", "bot"), act) } }
    @Test fun vpnBad() = shot("vpn-bad", true) { Column(Modifier.fillMaxSize().background(C.bg).padding(16.dp), Arrangement.spacedBy(12.dp)) { com.rawafid.app.ui.VpnAdd(VpnDraft("vless://abc", ""), act) } }
    @Test fun homeVpn() = shot("home-vpn", true) { Root(viaVpn, apps, 0, act) }
    @Test fun homeVpnDown() = shot("home-vpn-down", true) { Root(viaVpn.copy(vpn = viaVpn.vpn!!.copy(state = LinkState.DOWN)), apps, 0, act) }
    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h1000dp-xhdpi") fun wifiNo() = shot("wifi-no", true) { Column(Modifier.fillMaxSize().background(C.bg).padding(16.dp), Arrangement.spacedBy(12.dp)) { com.rawafid.app.ui.WifiCheckScreen(on.copy(wifi = WifiSupport(false, false, true, true, listOf(WifiNow(5180, "192.0.2.1", true, false, 2)))), act) } }
    @Test @Config(qualifiers = "en-ldltr-w360dp-h1100dp-xhdpi") fun wifiYes() = shot("wifi-yes", ltr = true) { Column(Modifier.fillMaxSize().background(C.bg).padding(16.dp), Arrangement.spacedBy(12.dp)) { com.rawafid.app.ui.WifiCheckScreen(on.copy(wifi = WifiSupport(true, false, true, true, listOf(WifiNow(5180, "192.0.2.1", true, false, 0), WifiNow(2437, "192.0.2.65", false, true, 0))), wifiTrial = WifiTrial(5, listOf(5, 5), false)), act) } }
    private fun widget(name: String, s: State) {
        lateinit var v: android.view.View
        shot(name) { Column(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF5B7A9D)).padding(16.dp)) { androidx.compose.ui.viewinterop.AndroidView({ c -> MergeWidget.views(c, s).apply(c, android.widget.FrameLayout(c)).also { v = it } }, Modifier.padding(4.dp)) } }
        assertEquals(rule.activity.localized(s.prefs.lang).getString(s.status().label), v.findViewById<android.widget.TextView>(R.id.w_state).text.toString())
        assertEquals(if (s.vpns.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE, v.findViewById<android.view.View>(R.id.w_vpn).visibility)
    }
    @Test @Config(qualifiers = "ar-ldrtl-w320dp-h110dp-xhdpi") fun widgetOn() = widget("widget-on", viaVpn)
    @Test @Config(qualifiers = "ar-ldrtl-w320dp-h110dp-xhdpi") fun widgetOff() = widget("widget-off", State())
    @Test fun details() = shot("details") { Column(Modifier.fillMaxSize().background(C.bg).padding(16.dp), Arrangement.spacedBy(12.dp)) { LinkDetails(links[0], on.copy(tests = mapOf(WIFI to Result.success(SpeedResult(88e6, 21e6, 91_000_000, 18.0, 96.0)))), act) } }
}
