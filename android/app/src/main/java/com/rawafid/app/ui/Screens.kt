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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt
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
import com.rawafid.app.VPN
import com.rawafid.app.WIFI2
import com.rawafid.app.eventText
import com.rawafid.app.kindName
import java.time.LocalDate

data class AppItem(val pkg: String, val uid: Int, val label: String, val icon: ImageBitmap?, val game: Boolean = false)

private val RULES = listOf(
    Triple("auto", R.string.r_auto, R.string.r_auto_d), Triple("ping", R.string.r_ping, R.string.r_ping_d),
    Triple(WIFI, R.string.r_wifi, R.string.r_pin_d), Triple(WIFI2, R.string.r_wifi2, R.string.r_pin_d),
    Triple(CELLULAR, R.string.r_cell, R.string.r_pin_d), Triple(ETHERNET, R.string.r_eth, R.string.r_pin_d),
    Triple(VPN, R.string.r_vpn, R.string.r_vpn_d),
    Triple("nometered", R.string.r_nometered, R.string.r_nometered_d),
)
private fun ruleName(id: String?) = RULES.find { it.first == id }?.second ?: R.string.r_auto

@Composable
fun RoutingScreen(s: State, apps: List<AppItem>?, a: Actions) {
    var q by rememberSaveable { mutableStateOf("") }
    var show by rememberSaveable { mutableStateOf("all") } // all | rules | games
    var exit by rememberSaveable { mutableStateOf(false) }
    var pick by remember { mutableStateOf<AppItem?>(null) }
    val list = apps.orEmpty().filter { (q.isBlank() || it.label.contains(q.trim(), true)) && (show == "all" || show == "rules" && it.pkg in s.prefs.rules || show == "games" && it.game) }
        .sortedWith(compareBy<AppItem> { it.pkg !in s.prefs.rules }.thenBy { it.label.lowercase() })
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { LargeTitle(stringResource(R.string.tab_route), stringResource(R.string.route_sub)) }
        item { ExitCard(s) { exit = true } }
        item { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { SitesPanel(s, a) } }
        item { Section(stringResource(R.string.tab_apps)) }
        item { Text(stringResource(R.string.apps_sub) + " " + stringResource(R.string.bank_tip), style = T.small, color = C.mute, modifier = Modifier.padding(horizontal = 6.dp)) }
        item {
            OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.search), style = T.body) }, singleLine = true, shape = RoundedCornerShape(18.dp),
                leadingIcon = { Icon(Icons.Rounded.Search, null) }, colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = C.card, focusedContainerColor = C.card, unfocusedBorderColor = C.edge))
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip(stringResource(R.string.f_all), show == "all") { show = "all" }
                Chip(stringResource(R.string.f_rules) + if (s.prefs.rules.isEmpty()) "" else " " + Fmt.iso("${s.prefs.rules.size}"), show == "rules") { show = "rules" }
                if (apps.orEmpty().any { it.game }) Chip(stringResource(R.string.f_games), show == "games") { show = "games" }
            }
        }
        if (apps == null || list.isEmpty()) item { Text(stringResource(if (apps == null) R.string.apps_loading else R.string.no_match), style = T.body, color = C.mute, modifier = Modifier.padding(20.dp)) }
        items(list, key = { it.pkg }) { x ->
            val r = s.prefs.rules[x.pkg]
            val col = when (r) { null -> C.mute; "ping" -> C.good; "nometered" -> C.warn; else -> C.of(r) }
            Row(Modifier.fillMaxWidth().glass(18).clickable(role = Role.Button) { pick = x }.padding(12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                if (x.icon != null) Image(x.icon, null, Modifier.size(42.dp).clip(RoundedCornerShape(12.dp))) else Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(C.soft))
                Column(Modifier.weight(1f)) {
                    Text(x.label, style = T.body, color = C.ink)
                    val used = s.apps[x.uid] ?: 0
                    if (used > 100_000) Text(Fmt.bytes(used), style = T.small, color = C.mute)
                }
                if (r != null) Box(Modifier.width(26.dp).height(2.dp).background(Brush.horizontalGradient(if (LocalLayoutDirection.current == LayoutDirection.Rtl) listOf(col, Color.Transparent) else listOf(Color.Transparent, col))))
                Text(stringResource(ruleName(r)), Modifier.widthIn(max = 150.dp).then(if (r == null) Modifier else Modifier.glass(12, col).padding(horizontal = 10.dp, vertical = 5.dp)), style = T.label, color = if (r == null) C.mute else C.ink)
            }
        }
        item { Spacer(Modifier.height(NAV_SPACE)) }
    }
    if (exit) Sheet({ exit = false }) { ExitChoices(s, a) }
    pick?.let { x ->
        Sheet({ pick = null }) {
            Text(x.label, style = T.title, color = C.ink)
            Panel(pad = false) {
                val cur = s.prefs.rules[x.pkg] ?: "auto"
                val shown = RULES.filter { (id) -> if (id == VPN) s.vpns.isNotEmpty() else id != WIFI2 || cur == WIFI2 || s.links.any { it.key == WIFI2 } }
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

/** الإحصائيات: فترة، ثم حلقة التوزيع، ثم أيام يمكن الضغط عليها، ثم الأحداث. */
@Composable
fun StatsScreen(s: State, monthCell: Long) = LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    item { LargeTitle(stringResource(R.string.tab_stats), stringResource(R.string.usage_note)) }
    item { Report(s, monthCell) }
    item { Section(stringResource(R.string.events)) }
    if (s.events.isEmpty()) item { Panel { Text(stringResource(R.string.no_events), style = T.body, color = C.mute) } }
    items(s.events.take(100)) { EventRow(it) }
    item { Spacer(Modifier.height(NAV_SPACE)) }
}

@Composable
private fun Donut(per: List<Pair<String, Usage>>, total: Long) = Box(Modifier.fillMaxWidth().padding(vertical = 14.dp), Alignment.Center) {
    val c = C
    Canvas(Modifier.size(196.dp)) {
        val w = 20.dp.toPx()
        val box = Size(size.width - w, size.height - w)
        drawArc(c.soft, 0f, 360f, false, Offset(w / 2, w / 2), box, style = Stroke(w))
        val shown = per.filter { it.second.total > 0 }
        val gap = if (shown.size > 1) 3f else 0f
        var at = -90f
        shown.forEach { (k, u) ->
            val a = 360f * u.total / maxOf(total, 1)
            val col = c.of(k)
            drawArc(Brush.linearGradient(listOf(col, col.copy(alpha = .72f))), at + gap / 2, (a - gap).coerceAtLeast(.8f), false, Offset(w / 2, w / 2), box, style = Stroke(w))
            at += a
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(Fmt.bytes(total), style = T.title.copy(fontSize = 25.sp), color = c.ink)
        Text(stringResource(R.string.total_used), style = T.label, color = c.mute)
    }
}

@Composable
private fun Report(s: State, monthCell: Long) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    val now = LocalDate.now()
    val ctx = LocalContext.current
    var sel by rememberSaveable { mutableStateOf("month") } // today | week | month أو تاريخ يوم
    Segments(listOf("today" to stringResource(R.string.p_today), "week" to stringResource(R.string.p_week), "month" to stringResource(R.string.p_month)), sel) { sel = it }
    val from = when (sel) { "today" -> now.toString(); "week" -> now.minusDays(6).toString(); "month" -> now.toString().take(7); else -> sel }
    val per = totals(s.usage.filterKeys { if (sel == "month") it.startsWith(from) else if (sel == "week") it >= from else it == from }.values)
    val sum = per.fold(Usage()) { a, (_, u) -> a + u }
    val part = s.usage.keys + s.days.keys
    val best = part.filter { if (sel == "month") it.startsWith(from) else if (sel == "week") it >= from else it == from }.maxOfOrNull { s.days[it]?.peak ?: 0.0 } ?: 0.0
    Panel {
        if (sel.length == 10) Text(Fmt.iso(sel), style = T.small, color = C.mute)
        Donut(per, sum.total)
        Row(Modifier.padding(top = 4.dp)) { Metric(stringResource(R.string.down), Fmt.bytes(sum.rx)); Metric(stringResource(R.string.upl), Fmt.bytes(sum.tx)); Metric(stringResource(R.string.peak), if (best > 0) Fmt.rate(best) else "—") }
        if (per.isEmpty()) Text(stringResource(R.string.no_usage), style = T.small, color = C.mute, modifier = Modifier.padding(top = 8.dp))
        per.forEachIndexed { i, (k, u) ->
            Column(Modifier.padding(top = 16.dp), Arrangement.spacedBy(5.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(kindName(k)), style = T.body, color = C.ink)
                    if (i == 0 && per.size > 1 && u.total > 0) Tag(stringResource(R.string.most))
                    Spacer(Modifier.weight(1f))
                    if (sum.total > 0) Text(Fmt.iso("${(100.0 * u.total / sum.total).roundToInt()}%"), style = T.label, color = C.mute)
                    Text(Fmt.bytes(u.total), style = T.head, color = C.ink)
                }
                Meter(u.total.toFloat() / maxOf(per[0].second.total, 1), C.of(k))
                if (u.up > 0) Text(listOfNotNull(stringResource(R.string.connected_for, duration(ctx, u.up)),
                    if (u.drops == 0) stringResource(R.string.no_drops) else pluralStringResource(R.plurals.drops, u.drops, "${u.drops}"),
                    u.ping?.let { Fmt.ms(it) }).joinToString(" · "), style = T.small, color = C.mute)
            }
        }
    }
    val cap = s.prefs.cellCapGb * 1_000_000_000L
    if (cap > 0) Column(Modifier.fillMaxWidth().glass(18, if (monthCell >= cap * 8 / 10) C.warn else null).padding(14.dp), Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.cap_left, Fmt.iso("${(100 * monthCell / cap).coerceAtMost(100)}%"), Fmt.bytes(maxOf(0, cap - monthCell))), style = T.small, color = C.ink)
        Meter(monthCell.toFloat() / cap, C.cell)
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
private fun EventRow(e: Event) = Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 6.dp), Arrangement.spacedBy(12.dp)) {
    val col = when (e.kind) { "down" -> C.bad; "up", "recovered" -> C.good; else -> C.cell }
    Box(Modifier.width(10.dp).fillMaxHeight(), Alignment.TopCenter) {
        Box(Modifier.padding(top = 14.dp).width(1.dp).fillMaxHeight().background(C.line)); Box(Modifier.padding(top = 8.dp)) { Dot(col) }
    }
    Text(stringResource(eventText(e.kind), if (e.name.isEmpty()) stringResource(kindName(e.key)) else Fmt.iso(e.name)), Modifier.weight(1f).padding(bottom = 12.dp), style = T.body, color = C.ink)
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
    var vpn by rememberSaveable { mutableStateOf(false) }
    var wifi by rememberSaveable { mutableStateOf(false) }
    var about by rememberSaveable { mutableStateOf(false) }
    Section(stringResource(R.string.sec_conn))
    Panel(pad = false) {
        LinkRow(stringResource(R.string.vpn_t), vpnSummary(s)) { vpn = true }
        Hair()
        LinkRow(stringResource(R.string.dns), dnsName(p.dns)) { dns = true }
        Hair()
        LinkRow(stringResource(R.string.wc_t), stringResource(R.string.wc_s)) { wifi = true }
        Hair()
        LinkRow(stringResource(R.string.lock), stringResource(R.string.lock_d)) { open(Settings.ACTION_VPN_SETTINGS) }
    }
    Section(stringResource(R.string.sec_quick))
    Panel {
        Text(stringResource(R.string.quick_d), style = T.small, color = C.mute, modifier = Modifier.padding(bottom = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Action(stringResource(R.string.add_tile), Modifier.weight(1f), filled = false) { a.addTile(false) }
            Action(stringResource(R.string.add_widget), Modifier.weight(1f), filled = false) { a.addWidget() }
        }
        if (s.vpns.isNotEmpty()) Action(stringResource(R.string.add_tile_vpn), Modifier.fillMaxWidth().padding(top = 10.dp), filled = false) { a.addTile(true) }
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
    Section(stringResource(R.string.sec_data))
    Panel {
        val steps = remember(p.cellCapGb) { (listOf(0, 1, 2, 3, 5, 7, 10, 15, 20, 30, 40, 50, 75, 100, 150, 200) + p.cellCapGb).distinct().sorted() }
        var at by remember(p.cellCapGb) { mutableFloatStateOf(steps.indexOf(p.cellCapGb).toFloat()) }
        val gb = steps[at.roundToInt()]
        Row { Text(stringResource(R.string.cap), Modifier.weight(1f), style = T.body, color = C.ink); Text(if (gb == 0) stringResource(R.string.cap_none) else Fmt.iso("$gb GB"), style = T.head, color = C.accent) }
        val desc = stringResource(R.string.cap)
        Slider(at, { at = it }, Modifier.semantics { contentDescription = desc }, valueRange = 0f..steps.lastIndex.toFloat(), steps = steps.size - 2, onValueChangeFinished = { a.edit { it.copy(cellCapGb = gb) } },
            colors = SliderDefaults.colors(thumbColor = C.accent, activeTrackColor = C.accent, inactiveTrackColor = C.soft, activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent))
        Text(stringResource(R.string.cap_sub, Fmt.bytes(monthCell)), style = T.small, color = C.mute)
    }
    Panel {
        Text(stringResource(R.string.prio), style = T.body, color = C.ink)
        Text(stringResource(R.string.prio_d), style = T.small, color = C.mute)
        (listOf(WIFI, CELLULAR) + s.links.map { it.key }).distinct().forEach { k ->
            Row(Modifier.padding(top = 12.dp, bottom = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { Icon(linkIcon(k), null, Modifier.size(20.dp), C.of(k)); Text(stringResource(kindName(k)), style = T.body, color = C.ink) }
            val now = if (k in p.excluded) 2 else if (k in p.backup) 1 else 0
            Segments(listOf(0 to stringResource(R.string.prio_main), 1 to stringResource(R.string.prio_backup), 2 to stringResource(R.string.prio_off)), now) { v ->
                a.edit { it.copy(excluded = if (v == 2) it.excluded + k else it.excluded - k, backup = if (v == 1) it.backup + k else it.backup - k) }
            }
        }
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
                Box(Modifier.weight(1f, false).widthIn(max = 48.dp).aspectRatio(1f).border(2.dp, if (p.accent == i) C.ink else C.card, CircleShape).padding(6.dp).clip(CircleShape).background(if (dark) d else l)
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
    Section(stringResource(R.string.sec_file))
    Panel {
        Text(stringResource(R.string.file_d), style = T.small, color = C.mute, modifier = Modifier.padding(bottom = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Action(stringResource(R.string.export), Modifier.weight(1f), filled = false) { a.exportPrefs() }
            Action(stringResource(R.string.import_), Modifier.weight(1f), filled = false) { a.importPrefs() }
        }
    }
    Panel(pad = false) { LinkRow(stringResource(R.string.about), stringResource(R.string.version, Fmt.iso(BuildConfig.VERSION_NAME))) { about = true } }
    Spacer(Modifier.height(NAV_SPACE))
    if (dns) Sheet({ dns = false }) { DnsSettings(s, a) }
    if (vpn) Sheet({ vpn = false }) { VpnScreen(s, a) }
    if (wifi) Sheet({ wifi = false }) { WifiCheckScreen(s, a) }
    if (about) Sheet({ about = false }) { AboutScreen() }
}
