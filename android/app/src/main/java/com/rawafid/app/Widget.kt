package com.rawafid.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.view.View
import android.widget.RemoteViews
import java.time.LocalDate

/** ويدجت الشاشة الرئيسية: الحالة، والخطوط، وزر الدمج، وزر VPN إن وُجد إعداد له. يُحدَّث عند تغير الحالة فقط. */
class MergeWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = m.updateAppWidget(ids, views(c))

    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            TOGGLE -> c.core.toggle(c)
            VPN_TOGGLE -> c.core.toggleVpn()
            else -> super.onReceive(c, i)
        }
    }

    companion object {
        const val TOGGLE = "com.rawafid.app.TOGGLE"
        const val VPN_TOGGLE = "com.rawafid.app.VPN"

        fun refresh(c: Context) {
            val m = AppWidgetManager.getInstance(c) ?: return
            val me = ComponentName(c, MergeWidget::class.java)
            if (m.getAppWidgetIds(me).isNotEmpty()) m.updateAppWidget(me, views(c))
        }

        fun views(c: Context, s: State = c.core.state.value): RemoteViews {
            val t = c.localized(s.prefs.lang)
            val st = s.status()
            fun self(a: String) = PendingIntent.getBroadcast(c, 0, Intent(c, MergeWidget::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)
            val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val vpnOn = s.prefs.exit == VPN
            return RemoteViews(c.packageName, R.layout.widget).apply {
                setTextViewText(R.id.w_state, t.getString(st.label))
                setTextViewText(R.id.w_lines, statusLine(t, s))
                val used = s.usage[LocalDate.now().toString()]?.values?.sumOf { it.total } ?: 0
                setTextViewText(R.id.w_used, t.getString(R.string.w_today, Fmt.bytes(used)))
                setInt(R.id.w_dot, "setColorFilter", when (st) { Status.ON -> 0xFF5BE49B; Status.PROBLEM -> 0xFFFF8F98; Status.OFF -> 0xFF9DAABD }.toInt())
                setInt(R.id.w_power, "setBackgroundResource", if (st == Status.OFF) R.drawable.w_off else R.drawable.w_on)
                setInt(R.id.w_power, "setColorFilter", (if (st == Status.OFF) 0xFFF2F6FB else 0xFF04121A).toInt())
                setContentDescription(R.id.w_power, t.getString(if (st == Status.OFF) R.string.power_on else R.string.power_off))
                // موافقة VPN الأولى لا تُطلب إلا من شاشة
                setOnClickPendingIntent(R.id.w_power, if (s.merging || VpnService.prepare(c) == null) self(TOGGLE) else open)
                setViewVisibility(R.id.w_vpn, if (s.vpns.isEmpty()) View.GONE else View.VISIBLE)
                setInt(R.id.w_vpn, "setBackgroundResource", if (vpnOn) R.drawable.w_on else R.drawable.w_off)
                setTextColor(R.id.w_vpn, (if (vpnOn) 0xFF04121A else 0xFFF2F6FB).toInt())
                setContentDescription(R.id.w_vpn, t.getString(if (vpnOn) R.string.vpn_mode_off else R.string.vpn_mode_all))
                setOnClickPendingIntent(R.id.w_vpn, self(VPN_TOGGLE))
                setOnClickPendingIntent(R.id.w_root, open)
            }
        }
    }
}

/** ما وراء الحالة بسطر واحد، للويدجت والبلاطة. */
fun statusLine(t: Context, s: State): String {
    val up = s.links.filter { it.usable }
    return when {
        !s.merging -> t.getString(R.string.w_tap)
        up.isEmpty() -> t.getString(R.string.st_none)
        s.prefs.exit == VPN && s.vpn?.state != LinkState.UP -> t.getString(R.string.vpn_wait)
        else -> {
            // علامة الاتجاه تبقي الأسماء اللاتينية المتجاورة بترتيب القراءة العربي
            val rtl = t.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
            (up.map { t.getString(kindName(it.key)) } + if (s.prefs.exit == VPN) listOf("VPN") else emptyList()).joinToString(if (rtl) "\u200F، " else ", ", if (rtl) "\u200F" else "")
        }
    }
}
