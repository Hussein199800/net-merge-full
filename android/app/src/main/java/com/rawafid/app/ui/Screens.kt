package com.rawafid.app.ui

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.sp
import com.rawafid.app.Usage
import com.rawafid.app.duration
import com.rawafid.app.totals
import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.rawafid.app.BuildConfig
import com.rawafid.app.CELLULAR
import com.rawafid.app.ETHERNET
import com.rawafid.app.Event
import com.rawafid.app.Fmt
import com.rawafid.app.R
import com.rawafid.app.State
import com.rawafid.app.ThemeMode
import com.rawafid.app.WIFI
import com.rawafid.app.WIFI2
import com.rawafid.app.eventText
import com.rawafid.app.kindName
import java.time.LocalDate

data class AppItem(val pkg: String, val uid: Int, val label: String, val icon: ImageBitmap?)

private val RULES = listOf(
    Triple("auto", R.string.r_auto, R.string.r_auto_d), Triple("ping", R.string.r_ping, R.string.r_ping_d),
    Triple(WIFI, R.string.r_wifi, R.string.r_pin_d), Triple(WIFI2, R.string.r_wifi2, R.string.r_pin_d),
    Triple(CELLULAR, R.string.r_cell, R.string.r_pin_d), Triple(ETHERNET, R.string.r_eth, R.string.r_pin_d),
    Triple("nometered", R.string.r_nometered, R.string.r_nometered_d),
)
private fun ruleName(id: String?) = RULES.find { it.first == id }?.second ?: R.string.r_auto

@Composable
fun AppsScreen(s: State, apps: List<AppItem>?, a: Actions) {
    var q by rememberSaveable { mutableStateOf("") }
    var pick by remember { mutableStateOf<AppItem?>(null) }
    val list = apps.orEmpty().filter { q.isBlank() || it.label.contains(q.trim(), true) }
        .sortedWith(compareBy<AppItem> { it.pkg !in s.prefs.rules }.thenBy { it.label.lowercase() })
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { LargeTitle(stringResource(R.string.tab_apps), stringResource(R.string.apps_sub)) }
        item {
            OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.search), style = T.body) }, singleLine = true, shape = RoundedCornerShape(16.dp),
                leadingIcon = { Icon(Icons.Rounded.Search, null) }, colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = C.card, focusedContainerColor = C.card, unfocusedBorderColor = C.line))
        }
        item { Text(stringResource(R.string.bank_tip), style = T.small, color = C.mute, modifier = Modifier.padding(horizontal = 6.dp)) }
        if (apps == null || list.isEmpty()) item { Text(stringResource(if (apps == null) R.string.apps_loading else R.string.no_match), style = T.body, color = C.mute, modifier = Modifier.padding(20.dp)) }
        items(list, key = { it.pkg }) { x ->
            val r = s.prefs.rules[x.pkg]
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.card).clickable(role = Role.Button) { pick = x }.padding(12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                if (x.icon != null) Image(x.icon, null, Modifier.size(42.dp).clip(RoundedCornerShape(12.dp))) else Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(C.soft))
                Column(Modifier.weight(1f)) {
                    Text(x.label, style = T.body, color = C.ink)
                    val used = s.apps[x.uid] ?: 0
                    if (used > 100_000) Text(Fmt.bytes(used), style = T.small, color = C.mute)
                }
                Text(stringResource(ruleName(r)), style = T.label, color = if (r == null) C.mute else C.accent)
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
    pick?.let { x ->
        Sheet({ pick = null }) {
            Text(x.label, style = T.title, color = C.ink)
            Panel(pad = false) {
                val cur = s.prefs.rules[x.pkg] ?: "auto"
                val shown = RULES.filter { (id) -> id != WIFI2 || cur == WIFI2 || s.links.any { it.key == WIFI2 } }
                shown.forEachIndexed { i, (id, name, info) ->
                    if (i > 0) Hair()
                    Row(Modifier.fillMaxWidth().selectable(id == cur, role = Role.RadioButton) {
                        a.edit { it.copy(rules = if (id == "auto") it.rules - x.pkg else it.rules + (x.pkg to id)) }; pick = null
                    }.padding(horizontal = 16.dp, vertical = 11.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(stringResource(name), style = T.body, color = C.ink); Text(stringResource(info), style = T.small, color = C.mute) }
                        if (id == cur) Icon(Icons.Rounded.Check, null, tint = C.accent)
                    }
                }
            }
        }
    }
}

/** تقارير الاستهلاك: فترة، ثم كل خط، ثم أيام يمكن الضغط عليها، ثم الأحداث. */
@Composable
fun LogScreen(s: State) = LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    item { LargeTitle(stringResource(R.string.tab_log), stringResource(R.string.usage_note)) }
    item { Report(s) }
    item { Section(stringResource(R.string.events)) }
    if (s.events.isEmpty()) item { Panel { Text(stringResource(R.string.no_events), style = T.body, color = C.mute) } }
    items(s.events.take(100)) { EventRow(it) }
    item { Spacer(Modifier.height(16.dp)) }
}

@Composable
private fun Report(s: State) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    val now = LocalDate.now()
    val ctx = LocalContext.current
    var sel by rememberSaveable { mutableStateOf("month") } // today | week | month أو تاريخ يوم
    Segments(listOf("today" to stringResource(R.string.p_today), "week" to stringResource(R.string.p_week), "month" to stringResource(R.string.p_month)), sel) { sel = it }
    val from = when (sel) { "today" -> now.toString(); "week" -> now.minusDays(6).toString(); "month" -> now.toString().take(7); else -> sel }
    val per = totals(s.usage.filterKeys { if (sel == "month") it.startsWith(from) else if (sel == "week") it >= from else it == from }.values)
    val sum = per.fold(Usage()) { a, (_, u) -> a + u }
    Panel {
        if (sel.length == 10) Text(Fmt.iso(sel), style = T.small, color = C.mute)
        Text(Fmt.bytes(sum.total), style = T.large, color = C.ink)
        Row(Modifier.padding(top = 4.dp)) { Metric(stringResource(R.string.down), Fmt.bytes(sum.rx)); Metric(stringResource(R.string.upl), Fmt.bytes(sum.tx)) }
        if (per.isEmpty()) Text(stringResource(R.string.no_usage), style = T.small, color = C.mute, modifier = Modifier.padding(top = 8.dp))
        per.forEachIndexed { i, (k, u) ->
            Column(Modifier.padding(top = 16.dp), Arrangement.spacedBy(5.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(kindName(k)), style = T.body, color = C.ink)
                    if (i == 0 && per.size > 1 && u.total > 0) Tag(stringResource(R.string.most))
                    Spacer(Modifier.weight(1f))
                    Text(Fmt.bytes(u.total), style = T.head, color = C.ink)
                }
                Meter(u.total.toFloat() / maxOf(per[0].second.total, 1), C.of(k))
                if (u.up > 0) Text(listOfNotNull(stringResource(R.string.connected_for, duration(ctx, u.up)),
                    if (u.drops == 0) stringResource(R.string.no_drops) else pluralStringResource(R.plurals.drops, u.drops, "${u.drops}"),
                    u.ping?.let { Fmt.ms(it) }).joinToString(" · "), style = T.small, color = C.mute)
            }
        }
    }
    val days = (13 downTo 0).map { now.minusDays(it.toLong()) }.map { d -> d to (s.usage[d.toString()] ?: emptyMap()) }
    val max = days.maxOf { (_, m) -> m.values.sumOf { it.total } }
    if (max > 0) Panel {
        Text(stringResource(R.string.last14), style = T.head, color = C.ink)
        Text(stringResource(R.string.chart_hint), style = T.small, color = C.mute)
        Row(Modifier.fillMaxWidth().height(134.dp).padding(top = 10.dp), Arrangement.spacedBy(2.dp)) {
            days.forEach { (d, m) ->
                val tot = m.values.sumOf { it.total }
                val on = sel == d.toString()
                val desc = "$d ${Fmt.bytes(tot)}"
                Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(8.dp)).background(if (on) C.soft else Color.Transparent)
                    .selectable(on, role = Role.Button) { sel = if (on) "month" else d.toString() }.padding(horizontal = 2.dp, vertical = 3.dp).semantics { contentDescription = desc }, Arrangement.Bottom) {
                    val h = 92f * tot / max
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp))) { m.entries.sortedBy { it.key }.forEach { (k, u) -> Box(Modifier.fillMaxWidth().height((h * u.total / maxOf(tot, 1)).dp).background(C.of(k))) } }
                    Text("${d.dayOfMonth}", style = T.label.copy(fontSize = 11.sp), color = if (on) C.ink else C.mute, modifier = Modifier.align(Alignment.CenterHorizontally), maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun EventRow(e: Event) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.card).padding(14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
    Dot(when (e.kind) { "down" -> C.bad; "up", "recovered" -> C.good; else -> C.cell })
    Text(stringResource(eventText(e.kind), if (e.name.isEmpty()) stringResource(kindName(e.key)) else Fmt.iso(e.name)), Modifier.weight(1f), style = T.body, color = C.ink)
    val d = java.time.Instant.ofEpochMilli(e.at).atZone(java.time.ZoneId.systemDefault())
    Text(Fmt.iso(d.format(java.time.format.DateTimeFormatter.ofPattern(if (DateUtils.isToday(e.at)) "HH:mm" else "d/M HH:mm", java.util.Locale.US))), style = T.small, color = C.mute)
}

@Composable
fun SettingsScreen(s: State, monthCell: Long, a: Actions) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp)) {
    val p = s.prefs
    LargeTitle(stringResource(R.string.tab_settings))
    val ctx = LocalContext.current
    fun open(action: String, app: Boolean = false) { runCatching { ctx.startActivity(Intent(action).apply { if (app) data = Uri.fromParts("package", ctx.packageName, null) }) } }
    var dns by rememberSaveable { mutableStateOf(false) }
    Section(stringResource(R.string.sec_conn))
    Panel(pad = false) {
        LinkRow(stringResource(R.string.dns), dnsName(p.dns)) { dns = true }
        Hair()
        LinkRow(stringResource(R.string.lock), stringResource(R.string.lock_d)) { open(Settings.ACTION_VPN_SETTINGS) }
    }
    Section(stringResource(R.string.sec_run))
    Panel(pad = false) {
        SwitchRow(stringResource(R.string.boot), stringResource(R.string.boot_sub), p.startOnBoot) { v -> a.edit { it.copy(startOnBoot = v) } }
        Hair()
        SwitchRow(stringResource(R.string.notify), stringResource(R.string.notify_sub), p.notifyChanges) { v -> a.edit { it.copy(notifyChanges = v) } }
        Hair()
        SwitchRow(stringResource(R.string.low_power), stringResource(R.string.low_power_d), p.lowPower) { v -> a.edit { it.copy(lowPower = v) } }
        Hair()
        val free = ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true
        LinkRow(stringResource(R.string.bg), stringResource(if (free) R.string.bg_ok else R.string.bg_no), !free) { open(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) }
        Hair()
        LinkRow(stringResource(R.string.battery), stringResource(R.string.battery_d)) { open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, true) }
    }
    Panel {
        Text(stringResource(R.string.cap), style = T.body, color = C.ink)
        Text(stringResource(R.string.cap_sub, Fmt.bytes(monthCell)), style = T.small, color = C.mute)
        Spacer(Modifier.height(10.dp))
        Segments(listOf(0 to stringResource(R.string.cap_none)) + listOf(5, 10, 20, 50, 100).map { it to Fmt.iso("$it GB") }, p.cellCapGb) { v -> a.edit { it.copy(cellCapGb = v) } }
    }
    Section(stringResource(R.string.sec_look))
    Panel {
        Text(stringResource(R.string.theme), style = T.body, color = C.ink, modifier = Modifier.padding(bottom = 8.dp))
        Segments(listOf(ThemeMode.SYSTEM to stringResource(R.string.t_system), ThemeMode.LIGHT to stringResource(R.string.t_light), ThemeMode.DARK to stringResource(R.string.t_dark)), p.theme) { v -> a.edit { it.copy(theme = v) } }
        Text(stringResource(R.string.accent), style = T.body, color = C.ink, modifier = Modifier.padding(top = 14.dp, bottom = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val dark = C.bg.red < .5f
            ACCENTS.forEachIndexed { i, (l, d) ->
                val desc = "${stringResource(R.string.accent)} ${i + 1}"
                Box(Modifier.size(48.dp).border(3.dp, if (p.accent == i) C.ink else C.card, CircleShape).padding(6.dp).clip(CircleShape).background(if (dark) d else l)
                    .selectable(p.accent == i, role = Role.RadioButton) { a.edit { it.copy(accent = i) } }.semantics { contentDescription = desc })
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp).toggleable(p.black, role = Role.Switch) { v -> a.edit { it.copy(black = v) } }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(stringResource(R.string.black), style = T.body, color = C.ink); Text(stringResource(R.string.black_d), style = T.small, color = C.mute) }
            Switch(p.black, null, colors = SwitchDefaults.colors(checkedTrackColor = C.accent, checkedThumbColor = C.onAccent, uncheckedTrackColor = C.soft, uncheckedBorderColor = C.mute))
        }
        Text(stringResource(R.string.lang), style = T.body, color = C.ink, modifier = Modifier.padding(top = 14.dp, bottom = 8.dp))
        Segments(listOf("" to stringResource(R.string.t_system), "ar" to "العربية", "en" to "English"), p.lang) { v -> a.edit { it.copy(lang = v) } }
    }
    Section(stringResource(R.string.sec_about))
    Panel(pad = false) {
        listOf(R.string.a_speed, R.string.a_drop, R.string.a_vpn, R.string.a_private).forEachIndexed { i, t -> if (i > 0) Hair(); Text(stringResource(t), style = T.small, color = C.ink, modifier = Modifier.padding(16.dp)) }
    }
    Text(stringResource(R.string.version, Fmt.iso(BuildConfig.VERSION_NAME)), style = T.small, color = C.mute, modifier = Modifier.padding(6.dp))
    Spacer(Modifier.height(16.dp))
    if (dns) Sheet({ dns = false }) { DnsSettings(s, a) }
}
