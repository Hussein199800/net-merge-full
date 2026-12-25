package com.rawafid.app.ui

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

@Composable
fun LogScreen(s: State) = LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    val now = LocalDate.now()
    val month = s.usage.filterKeys { it.startsWith(now.toString().take(7)) }.values
    val per = month.flatMap { it.keys }.toSet().associateWith { k -> month.sumOf { it[k]?.total ?: 0 } }.filterValues { it > 0 }.toList().sortedByDescending { it.second }
    item { LargeTitle(stringResource(R.string.tab_log), stringResource(R.string.usage_note)) }
    item {
        Panel {
            Text(stringResource(R.string.month), style = T.small, color = C.mute)
            Text(Fmt.bytes(per.sumOf { it.second }), style = T.large, color = C.ink)
            if (per.isEmpty()) Text(stringResource(R.string.no_usage), style = T.small, color = C.mute)
            per.forEach { (k, v) ->
                Row(Modifier.padding(top = 10.dp)) { Text(stringResource(kindName(k)), Modifier.weight(1f), style = T.body, color = C.ink); Text(Fmt.bytes(v), style = T.head, color = C.ink) }
                Box(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(C.soft)) { Box(Modifier.fillMaxWidth((v.toFloat() / per[0].second).coerceAtLeast(.02f)).height(10.dp).clip(CircleShape).background(C.of(k))) }
            }
        }
    }
    val days = (13 downTo 0).map { now.minusDays(it.toLong()) }.map { d -> d to (s.usage[d.toString()] ?: emptyMap()) }
    val max = days.maxOf { (_, m) -> m.values.sumOf { it.total } }
    if (max > 0) item {
        Panel {
            Text(stringResource(R.string.last14), style = T.head, color = C.ink)
            Row(Modifier.fillMaxWidth().height(130.dp).padding(top = 12.dp), Arrangement.spacedBy(5.dp), Alignment.Bottom) {
                days.forEach { (d, m) ->
                    val tot = m.values.sumOf { it.total }
                    val desc = "$d ${Fmt.bytes(tot)}"
                    Column(Modifier.weight(1f).fillMaxHeight().semantics { contentDescription = desc }, Arrangement.Bottom) {
                        val h = 92f * tot / max
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp))) { m.entries.sortedBy { it.key }.forEach { (k, u) -> Box(Modifier.fillMaxWidth().height((h * u.total / maxOf(tot, 1)).dp).background(C.of(k))) } }
                        Text("${d.dayOfMonth}", style = T.label.copy(fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp)), color = C.mute, modifier = Modifier.align(Alignment.CenterHorizontally), maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
    item { Section(stringResource(R.string.events)) }
    if (s.events.isEmpty()) item { Panel { Text(stringResource(R.string.no_events), style = T.body, color = C.mute) } }
    items(s.events.take(100)) { EventRow(it) }
    item { Spacer(Modifier.height(16.dp)) }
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
    Section(stringResource(R.string.sec_run))
    Panel(pad = false) {
        SwitchRow(stringResource(R.string.boot), stringResource(R.string.boot_sub), p.startOnBoot) { v -> a.edit { it.copy(startOnBoot = v) } }
        Hair()
        SwitchRow(stringResource(R.string.notify), stringResource(R.string.notify_sub), p.notifyChanges) { v -> a.edit { it.copy(notifyChanges = v) } }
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
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val dark = C.bg.red < .5f
            ACCENTS.forEachIndexed { i, (l, d) ->
                val desc = "${stringResource(R.string.accent)} ${i + 1}"
                Box(Modifier.size(48.dp).border(3.dp, if (p.accent == i) C.ink else C.card, CircleShape).padding(6.dp).clip(CircleShape).background(if (dark) d else l)
                    .selectable(p.accent == i, role = Role.RadioButton) { a.edit { it.copy(accent = i) } }.semantics { contentDescription = desc })
            }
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
}
