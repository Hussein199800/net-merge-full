package com.rawafid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.rawafid.app.CELLULAR
import com.rawafid.app.ETHERNET
import com.rawafid.app.Fmt
import com.rawafid.app.R
import com.rawafid.app.State
import com.rawafid.app.WIFI
import com.rawafid.app.WIFI2
import com.rawafid.app.kindName
import com.rawafid.app.siteOf

/** الخطوط التي يمكن اختيارها: المتصلة، والأساسية، والمختارة سابقاً. */
private fun choices(s: State, keep: String) = (listOf(WIFI, CELLULAR) + s.links.map { it.key } + listOf(keep, ETHERNET)).filter { it.isNotEmpty() }.distinct()

@Composable
private fun address(s: State, key: String): String {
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
        if (s.prefs.sites.isNotEmpty()) Text(Fmt.iso("+${s.prefs.sites.size}"), style = T.head, color = C.accent)
    }
}

@Composable
fun ExitSettings(s: State, a: Actions) {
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
    if (p.exit.isNotEmpty()) Text(stringResource(R.string.exit_pin_d), style = T.small, color = C.mute, modifier = Modifier.padding(horizontal = 6.dp))

    Section(stringResource(R.string.sites))
    Text(stringResource(R.string.sites_d), style = T.small, color = C.mute, modifier = Modifier.padding(horizontal = 6.dp))
    if (p.sites.isNotEmpty()) Panel(pad = false) {
        p.sites.entries.forEachIndexed { i, (site, k) ->
            if (i > 0) Hair()
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(Fmt.iso(site), style = T.body, color = C.ink); Text(stringResource(kindName(k)), style = T.small, color = C.of(k)) }
                IconButton({ a.edit { it.copy(sites = it.sites - site) } }) { Icon(Icons.Rounded.Close, stringResource(R.string.remove), tint = C.mute) }
            }
        }
    }
    var text by rememberSaveable { mutableStateOf("") }
    var key by rememberSaveable { mutableStateOf(CELLULAR) }
    Panel {
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.site_hint), style = T.body) }, singleLine = true, shape = RoundedCornerShape(16.dp),
            isError = text.isNotBlank() && siteOf(text) == null, supportingText = if (text.isNotBlank() && siteOf(text) == null) ({ Text(stringResource(R.string.site_bad), style = T.small) }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        Spacer(Modifier.height(10.dp))
        Segments(choices(s, "").map { it to stringResource(kindName(it)) }, key) { key = it }
        Spacer(Modifier.height(10.dp))
        Action(stringResource(R.string.add), Modifier.fillMaxWidth(), enabled = siteOf(text) != null) {
            siteOf(text)?.let { d -> a.edit { it.copy(sites = it.sites + (d to key), excluded = it.excluded - key) }; text = "" }
        }
    }
    if (p.exit.isNotEmpty() || p.sites.isNotEmpty()) Panel(pad = false) {
        SwitchRow(stringResource(R.string.strict), stringResource(R.string.strict_d), p.strict) { v -> a.edit { it.copy(strict = v) } }
    }
}

@Composable
private fun Choice(title: String, sub: String, on: Boolean, pick: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton, onClick = pick).padding(horizontal = 16.dp, vertical = 11.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) { Text(title, style = T.body, color = C.ink); Text(sub, style = T.small, color = C.mute) }
    if (on) Icon(Icons.Rounded.Check, null, tint = C.accent)
}
