package com.rawafid.app

import java.util.Locale

/** أرقام لاتينية معزولة الاتجاه كي لا تنقلب داخل النص العربي. */
object Fmt {
    fun iso(s: String) = "\u2066$s\u2069"
    private fun f(v: Double) = String.format(Locale.US, if (v < 10) "%.1f" else "%.0f", v)

    /** بايت/ث → (رقم، وحدة) بالميغابت. */
    fun mbps(bytesPerSec: Double) = String.format(Locale.US, "%.1f", bytesPerSec * 8 / 1e6)
    fun rate(bytesPerSec: Double) = iso(mbps(bytesPerSec) + " Mbps")
    fun bits(bitsPerSec: Double) = iso(f(bitsPerSec / 1e6) + " Mbps")
    fun bytes(b: Long) = iso(when {
        b >= 1_000_000_000 -> String.format(Locale.US, "%.2f GB", b / 1e9)
        b >= 1_000_000 -> f(b / 1e6) + " MB"
        else -> "${b / 1000} KB"
    })
    fun ms(v: Double) = iso(f(v) + " ms")
}

fun eventText(kind: String) = when (kind) {
    "up" -> R.string.ev_up
    "down" -> R.string.ev_down
    "weak" -> R.string.ev_weak
    "recovered" -> R.string.ev_recovered
    "capped" -> R.string.ev_capped
    else -> R.string.ev_cap80
}

fun kindName(key: String) = when {
    key.startsWith(CELLULAR) -> R.string.k_cell
    key == WIFI2 -> R.string.k_wifi2
    key.startsWith(WIFI) -> R.string.k_wifi
    else -> R.string.k_eth
}
