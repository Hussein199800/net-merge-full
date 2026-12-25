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
        val p = Prefs(Mode.GAMING, mapOf("a.b" to "ping"), "cellular", true, mapOf("x.com" to "wifi"), setOf("wifi2"), setOf("cellular"), 20, ThemeMode.DARK, 2, "en", true, false)
        assertEquals(p, prefsFrom(JSONObject(p.toJson().toString())))
        assertEquals(Prefs(), prefsFrom(JSONObject("{}")))
    }
    @Test fun sites() {
        assertEquals("example.com", siteOf(" https://www.Example.com:443/a?b=1 "))
        assertEquals("a.b.co", siteOf("a.b.co"))
        for (x in listOf("", "localhost", "a b.com", "1.2.3.4", "-x.com")) assertEquals(x, null, siteOf(x))
    }
    @Test fun usable() {
        val l = LinkUi(1, WIFI, "", LinkState.UP)
        assertTrue(l.usable); assertFalse(l.copy(capped = true).usable); assertFalse(l.copy(state = LinkState.DOWN).usable)
    }
    @Test fun units() { assertEquals("8.0", Fmt.mbps(1e6)); assertTrue("1.50 GB" in Fmt.bytes(1_500_000_000)) }
}
