package com.rawafid.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    @Test fun routesCoverPublicOnly() {
        val r = routesExcept(PRIVATE_NETS)
        fun covered(a: String) = ip(a).let { x -> r.count { (b, p) -> x >= b && x < b + (1L shl (32 - p)) } }
        for (a in listOf("1.1.1.1", "8.8.8.8", "93.184.216.34", "172.15.0.1", "172.32.0.1", "192.167.1.1", "100.64.0.1", "223.255.255.255", "11.0.0.1")) assertEquals(a, 1, covered(a))
        for (a in listOf("192.168.1.1", "10.0.0.138", "172.16.5.5", "224.0.0.251", "255.255.255.255", "127.0.0.1", "169.254.1.1")) assertEquals(a, 0, covered(a))
        r.forEach { (b, p) -> assertEquals("host bits", 0, b and ((1L shl (32 - p)) - 1)) }
        assertTrue(r.size < 60)
    }
    @Test fun prefsRoundTrip() {
        val p = Prefs(Mode.GAMING, mapOf("a.b" to "ping"), "cellular", true, mapOf("x.com" to "wifi"), setOf("wifi2"), setOf("cellular"), 20, ThemeMode.DARK, 2, "en", true, false, "1.2.3.4", false, true, true)
        assertEquals(p, prefsFrom(JSONObject(p.toJson().toString())))
        assertEquals(Prefs(), prefsFrom(JSONObject("{}")))
    }
    @Test fun sites() {
        assertEquals("example.com", siteOf(" https://www.Example.com:443/a?b=1 "))
        assertEquals("a.b.co", siteOf("a.b.co"))
        for (x in listOf("", "localhost", "a b.com", "1.2.3.4", "-x.com")) assertEquals(x, null, siteOf(x))
    }
    @Test fun dns() {
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), dnsFrom("1.1.1.1, 8.8.8.8")!!.servers)
        assertEquals("https://dns.example/q", dnsFrom(" https://dns.example/q ")!!.doh)
        for (x in listOf("", "1.1.1", "1.1.1.256", "::1", "http://a.b/q", "https://", "https://u:p@a.b/", "abc")) assertEquals(x, null, dnsFrom(x))
        assertEquals("", DNS_PRESETS["google"]!!.json(false).getString("doh"))
        assertTrue(DNS_PRESETS.values.all { it.doh.startsWith("https://") && dnsFrom(it.servers.joinToString(",")) != null })
        assertEquals(null, Prefs().dnsServer())
    }
    @Test fun qualityAndBest() {
        val a = LinkUi(1, WIFI, "", LinkState.UP, ping = 15.0, jitter = 1.0)
        val b = a.copy(id = 2, key = CELLULAR, ping = 90.0, jitter = 20.0, loss = 10.0)
        assertEquals(Grade.EXCELLENT, grade(a)); assertTrue(score(b)!! < score(a)!!); assertEquals(Grade.POOR, grade(a.copy(loss = 40.0)))
        assertEquals(null, score(a.copy(ping = null)))
        assertEquals(a, bestLink(listOf(b, a))); assertEquals(null, bestLink(listOf(a))); assertEquals(null, bestLink(listOf(a, b.copy(state = LinkState.DOWN))))
    }
    @Test fun reports() {
        val t = totals(listOf(mapOf(WIFI to Usage(100, 10, 60, 1, 600, 60)), mapOf(WIFI to Usage(50, 0, 60, 0, 1800, 60), CELLULAR to Usage(900, 0))))
        assertEquals(CELLULAR, t[0].first)
        val w = t[1].second
        assertEquals(160, w.total); assertEquals(1, w.drops); assertEquals(120, w.up); assertEquals(20.0, w.ping!!, .01)
        assertEquals(null, Usage(1, 1).ping)
    }
    @Test fun importSettings() {
        val p = Prefs(Mode.GAMING, mapOf("a.b" to "ping"), sites = mapOf("x.com" to "auto"), cellCapGb = 7, dns = "google")
        assertEquals(p, importPrefs(p.toJson().toString(2)))
        assertEquals(null, importPrefs("hello")); assertEquals(null, importPrefs("{}")); assertEquals(null, importPrefs("[1]"))
        val bad = importPrefs(p.toJson().put("exit", "x").put("dns", "evil").put("cap", -4).put("rules", JSONObject("{\"a\":\"zz\"}")).toString())!!
        assertEquals("", bad.exit); assertEquals("", bad.dns); assertEquals(0, bad.cellCapGb); assertTrue(bad.rules.isEmpty())
    }
    @Test fun usable() {
        val l = LinkUi(1, WIFI, "", LinkState.UP)
        assertTrue(l.usable); assertFalse(l.copy(capped = true).usable); assertFalse(l.copy(state = LinkState.DOWN).usable)
    }
    @Test fun vpnPrefs() {
        val p = Prefs(exit = VPN, rules = mapOf("a" to VPN, "b" to WIFI), sites = mapOf("x.com" to VPN), vpn = "id1")
        assertEquals(p, importPrefs(p.toJson().toString())); assertTrue(p.usesVpn())
        val q = p.withoutVpn()
        assertFalse(q.usesVpn()); assertEquals("", q.exit); assertEquals(mapOf("b" to WIFI), q.rules); assertEquals("", q.vpn)
        // سطر جديد داخل كلمة المرور لا يضيف تعليمات إلى الملف
        assertEquals("client\n<auth-user-pass>\nu\npx\n</auth-user-pass>\n", withLogin("client\n", "u", "p\nx"))
    }
    @Test fun status() {
        val up = LinkUi(1, WIFI, "", LinkState.UP)
        val v = VpnLive(LinkState.UP, "", "", null, emptyList(), 0.0, 0, "")
        assertEquals(Status.OFF, State(links = listOf(up)).status())
        assertEquals(Status.ON, State(true, listOf(up)).status())
        assertEquals(Status.PROBLEM, State(true, listOf(up.copy(state = LinkState.DOWN))).status())
        val s = State(true, listOf(up), prefs = Prefs(exit = VPN))
        assertEquals(Status.ON, s.copy(vpn = v).status()); assertEquals(Status.PROBLEM, s.copy(vpn = v.copy(state = LinkState.DOWN)).status()); assertEquals(Status.PROBLEM, s.copy(vpn = v.copy(err = "auth")).status())
        assertEquals("rule only", Status.ON, s.copy(prefs = Prefs(), vpn = v.copy(state = LinkState.DOWN)).status())
    }
    @Test fun dualWifi() {
        val no = WifiSupport(false, false, true, true) // Wi-Fi 7 وحده لا يعني شبكتين
        assertEquals(WifiVerdict.NO, verdict(no, null)); assertEquals(WifiVerdict.OLD, verdict(WifiSupport(null, null, null, null), null))
        assertEquals(WifiVerdict.APP, verdict(no.copy(app = true), null)); assertEquals(WifiVerdict.SYSTEM, verdict(no.copy(system = true), WifiTrial(5, listOf(5), null)))
        assertEquals(WifiVerdict.WORKS, verdict(no.copy(app = true), WifiTrial(5, listOf(5, 5), false))); assertEquals(WifiVerdict.SAME_NET, verdict(no, WifiTrial(5, listOf(5, 5), true)))
        assertEquals(WifiVerdict.APP, verdict(no.copy(app = true), WifiTrial(5, listOf(5, 2), false)))
        assertEquals(listOf("2.4 GHz", "5 GHz", "6 GHz", "?"), listOf(2437, 5180, 6115, 0).map(::band))
    }
    @Test fun units() { assertEquals("8.0", Fmt.mbps(1e6)); assertTrue("1.50 GB" in Fmt.bytes(1_500_000_000)) }
}
