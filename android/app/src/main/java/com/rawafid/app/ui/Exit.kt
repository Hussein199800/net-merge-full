package com.rawafid.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.rawafid.app.CELLULAR
import com.rawafid.app.VPN
import com.rawafid.app.ETHERNET
import com.rawafid.app.Fmt
import com.rawafid.app.R
import com.rawafid.app.State
import com.rawafid.app.WIFI
import com.rawafid.app.WIFI2
import com.rawafid.app.kindName
import com.rawafid.app.siteOf

/** الخطوط التي يمكن اختيارها: المتصلة، والأساسية، والمختارة سابقاً. */
private fun choices(s: State, keep: String) = (listOf(WIFI, CELLULAR) + s.links.map { it.key } + listOf(keep, ETHERNET) + if (s.vpns.isEmpty()) emptyList() else listOf(VPN)).filter { it.isNotEmpty() }.distinct()

@Composable
private fun address(s: State, key: String): String {
    if (key == VPN) return s.vpn?.takeIf { it.state == com.rawafid.app.LinkState.UP }?.let { v -> Fmt.iso(v.ip + if (v.country.isEmpty()) "" else "  ${v.country}") } ?: stringResource(if (s.merging) R.string.vpn_wait else R.string.vpn_ready)
    val l = s.links.find { it.key == key } ?: return stringResource(R.string.exit_off)
    return if (l.ip.isEmpty()) stringResource(R.string.exit_unknown) else Fmt.iso(l.ip + if (l.country.isEmpty()) "" else "  ${l.country}")
}

@Composable
fun ExitCard(s: State, onClick: () -> Unit) = Panel(onClick = onClick) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        val k = s.prefs.exit
        Badge(Icons.Rounded.Public, if (k.isEmpty()) C.accent else C.of(k))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.exit), style = T.head, color = C.ink)
            Text(if (k.isEmpty()) stringResource(R.string.exit_auto) else "${stringResource(kindName(k))} · ${address(s, k)}", style = T.small, color = C.mute)
        }
    }
}

@Composable
fun ExitChoices(s: State, a: Actions) {
    val p = s.prefs
    Text(stringResource(R.string.exit), style = T.title, color = C.ink)
    Text(stringResource(R.string.exit_info), style = T.body, color = C.mute)
    Panel(pad = false) {
        Choice(stringResource(R.string.exit_auto), stringResource(R.string.exit_auto_d), p.exit.isEmpty()) { a.edit { it.copy(exit = "") } }
        choices(s, p.exit).forEach { k ->
            Hair()
            // اختيار خط مستبعد يعيده إلى الاستخدام، وإلا بقي الاختيار بلا أثر
            Choice(stringResource(kindName(k)), address(s, k), p.exit == k) { a.edit { it.copy(exit = k, excluded = it.excluded - k) } }
        }
    }
    if (p.exit.isNotEmpty()) Text(stringResource(if (p.exit == VPN) R.string.vpn_strict else R.string.exit_pin_d), style = T.small, color = C.mute, modifier = Modifier.padding(horizontal = 6.dp))

    if (p.exit.isNotEmpty() && p.exit != VPN) StrictSwitch(s, a)
}

@Composable
private fun StrictSwitch(s: State, a: Actions) = Panel(pad = false) {
    SwitchRow(stringResource(R.string.strict), stringResource(R.string.strict_d), s.prefs.strict) { v -> a.edit { it.copy(strict = v) } }
}

@Composable
private fun siteTarget(k: String) = when (k) { "auto" -> stringResource(R.string.site_auto); "ping" -> stringResource(R.string.r_ping); else -> stringResource(kindName(k)) }
@Composable
private fun siteColor(k: String) = when (k) { "auto" -> C.accent; "ping" -> C.good; else -> C.of(k) }

@Composable
fun SitesPanel(s: State, a: Actions) {
    val p = s.prefs
    var text by rememberSaveable { mutableStateOf("") }
    var key by rememberSaveable { mutableStateOf(CELLULAR) }
    val site = siteOf(text)
    Column(Modifier.fillMaxWidth().glass(22, if (p.sites.isNotEmpty()) C.accent else null).padding(16.dp), Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.sites), style = T.head, color = C.ink)
        Text(stringResource(R.string.sites_d), style = T.small, color = C.mute)
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.site_hint), style = T.body) }, singleLine = true, shape = RoundedCornerShape(16.dp),
            isError = text.isNotBlank() && site == null, supportingText = if (text.isNotBlank() && site == null) ({ Text(stringResource(R.string.site_bad), style = T.small) }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        if (text.isNotBlank()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) { (choices(s, "") + "ping" + "auto").forEach { k -> Chip(siteTarget(k), key == k, tint = siteColor(k)) { key = k } } }
            Action(stringResource(R.string.add), Modifier.fillMaxWidth(), enabled = site != null) {
                site?.let { d -> a.edit { it.copy(sites = it.sites + (d to key), excluded = it.excluded - key) }; text = "" }
            }
        }
        p.sites.forEach { (d, k) ->
            Row(Modifier.fillMaxWidth().glass(16, siteColor(k)).padding(start = 14.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Text(Fmt.iso(d), Modifier.weight(1f).padding(vertical = 8.dp), style = T.body, color = C.ink)
                Text(siteTarget(k), style = T.label, color = siteColor(k))
                IconButton({ a.edit { it.copy(sites = it.sites - d) } }) { Icon(Icons.Rounded.Close, stringResource(R.string.remove), tint = C.mute) }
            }
        }
    }
    if (p.sites.values.any { it != "auto" && it != "ping" && it != VPN } && p.exit.isEmpty()) StrictSwitch(s, a)
}
