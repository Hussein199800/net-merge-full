package com.rawafid.app.ui

import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.rawafid.app.Fmt
import com.rawafid.app.LinkState
import com.rawafid.app.R
import com.rawafid.app.State
import com.rawafid.app.VPN
import com.rawafid.app.VpnDraft
import com.rawafid.app.VpnProfile
import com.rawafid.app.WifiVerdict
import com.rawafid.app.band
import com.rawafid.app.kindName
import com.rawafid.app.usesVpn
import com.rawafid.app.verdict
import com.rawafid.app.withLogin

/** مع Shadowsocks يصل كل اتصال إلى الخادم وحده، فتُدمج الخطوط فعلاً. غيره نفق واحد على خط واحد. */
fun vpnMerges(s: State) = (s.vpns.find { it.id == s.prefs.vpn } ?: s.vpns.firstOrNull())?.kind == "shadowsocks"

private fun kindLabel(k: String) = when (k) { "wireguard" -> "WireGuard"; "openvpn" -> "OpenVPN"; else -> "Shadowsocks / Outline" }

private fun errorText(code: String?) = when (code) {
    "kind" -> R.string.vpn_e_kind
    "ipv4" -> R.string.vpn_e_ipv4
    "split" -> R.string.vpn_e_split
    "files" -> R.string.vpn_e_files
    "auth" -> R.string.vpn_e_auth
    "handshake" -> R.string.vpn_e_hand
    "net" -> R.string.vpn_e_net
    else -> R.string.vpn_e_conf
}

@Composable
fun vpnSummary(s: State): String = when {
    s.vpns.isEmpty() -> stringResource(R.string.vpn_sub)
    !s.prefs.usesVpn() -> stringResource(R.string.vpn_mode_off)
    !s.merging -> stringResource(R.string.vpn_ready)
    s.vpn?.state == LinkState.UP -> listOf(stringResource(R.string.s_up), s.vpn.country, s.vpn.ip).filter { it.isNotEmpty() }.joinToString(" · ") { Fmt.iso(it) }
    else -> stringResource(R.string.vpn_wait)
}

@Composable
fun VpnCard(s: State, onClick: () -> Unit) = Panel(onClick = onClick) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Badge(Icons.Rounded.VpnKey, if (s.vpn?.state == LinkState.UP) C.good else C.accent)
        Column(Modifier.weight(1f)) { Text(stringResource(R.string.vpn_t), style = T.head, color = C.ink); Text(vpnSummary(s), style = T.small, color = C.mute) }
    }
}

@Composable
fun VpnScreen(s: State, a: Actions) {
    val ctx = LocalContext.current
    val p = s.prefs
    Text(stringResource(R.string.vpn_t), style = T.title, color = C.ink)
    if (s.vpns.isEmpty()) Text(stringResource(R.string.vpn_info), style = T.body, color = C.mute)
    else {
        Panel(pad = false) {
            Choice(stringResource(R.string.vpn_mode_off), stringResource(R.string.vpn_mode_off_d), !p.usesVpn()) { a.edit { x -> x.copy(exit = if (x.exit == VPN) "" else x.exit, rules = x.rules.filterValues { it != VPN }, sites = x.sites.filterValues { it != VPN }) } }
            Hair()
            Choice(stringResource(R.string.vpn_mode_all), stringResource(if (vpnMerges(s)) R.string.vpn_merges else R.string.vpn_one_line), p.exit == VPN) { a.edit { it.copy(exit = VPN) } }
        }
        val some = p.rules.count { it.value == VPN } + p.sites.count { it.value == VPN }
        Text(stringResource(R.string.vpn_some_d) + if (some > 0) " " + stringResource(R.string.vpn_some_n, "$some") else "", style = T.small, color = C.mute, modifier = Modifier.padding(horizontal = 6.dp))
        if (p.usesVpn()) Status(s)
        Section(stringResource(R.string.vpn_mine))
        s.vpns.forEach { Profile(it, s, a) }
    }
    Section(stringResource(R.string.vpn_add))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Action(stringResource(R.string.vpn_file), Modifier.weight(1f)) { a.pickVpnFile() }
        Action(stringResource(R.string.vpn_paste), Modifier.weight(1f), filled = false) {
            a.draftVpn(ctx.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty())
        }
    }
    Text(stringResource(R.string.vpn_types), style = T.small, color = C.mute, modifier = Modifier.padding(horizontal = 6.dp))
    Section(stringResource(R.string.vpn_free))
    Panel {
        Text("Proton VPN", style = T.head, color = C.ink)
        Text(stringResource(R.string.vpn_proton), style = T.small, color = C.mute)
        Spacer(Modifier.height(10.dp))
        Action(stringResource(R.string.vpn_proton_go), Modifier.fillMaxWidth(), filled = false) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://account.protonvpn.com/downloads"))) } }
    }
    Panel {
        Text(stringResource(R.string.vpn_bots), style = T.head, color = C.ink)
        Text(stringResource(R.string.vpn_bots_d), style = T.small, color = C.mute)
    }
}

@Composable
private fun Status(s: State) = Panel {
    val v = s.vpn
    val up = v?.state == LinkState.UP
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Dot(if (up) C.good else if (!s.merging) C.mute else if (v?.state == LinkState.DOWN) C.bad else C.warn)
        Text(when {
            !s.merging -> stringResource(R.string.vpn_ready)
            !v?.err.isNullOrEmpty() -> stringResource(errorText(v?.err))
            up -> stringResource(R.string.vpn_on)
            v?.state == LinkState.DOWN -> stringResource(R.string.vpn_bad)
            else -> stringResource(R.string.vpn_wait)
        }, style = T.head, color = C.ink)
    }
    if (v != null && up) {
        Row(Modifier.padding(top = 12.dp)) { Metric(stringResource(R.string.public_ip), v.ip.ifEmpty { "—" }.let { Fmt.iso(it) }); Metric(stringResource(R.string.vpn_country), v.country.ifEmpty { "—" }) }
        Row(Modifier.padding(top = 10.dp)) { Metric(stringResource(R.string.vpn_used), Fmt.bytes(v.bytes)); Metric(stringResource(R.string.vpn_seen), if (v.since > 0) android.text.format.DateUtils.formatDateTime(LocalContext.current, v.since * 1000, android.text.format.DateUtils.FORMAT_SHOW_TIME) else "—") }
        Row(Modifier.padding(top = 10.dp)) { Metric(stringResource(R.string.ping), v.ping?.let { Fmt.ms(it) } ?: "—"); Metric(stringResource(R.string.vpn_via), v.via.map { stringResource(kindName(it)) }.joinToString(" + ").ifEmpty { "—" }) }
    }
    Text(stringResource(R.string.vpn_strict), style = T.small, color = C.mute, modifier = Modifier.padding(top = 10.dp))
}

@Composable
private fun Profile(v: VpnProfile, s: State, a: Actions) = Panel(pad = false) {
    val on = v.id == s.prefs.vpn || s.vpns.none { it.id == s.prefs.vpn } && v === s.vpns[0]
    Choice(v.name, "${kindLabel(v.kind)}${if (v.country.isEmpty()) "" else " · ${v.country}"}", on) { a.edit { it.copy(vpn = v.id) } }
    val busy = v.id in s.vpnTests && s.vpnTests[v.id] == null
    s.vpnTests[v.id]?.let { r ->
        Text(r.fold({ stringResource(R.string.vpn_ok, Fmt.iso(it.ip), it.country, Fmt.ms(it.ping)) }, { stringResource(errorText(it.message)) }), style = T.small, color = if (r.isSuccess) C.good else C.bad, modifier = Modifier.padding(horizontal = 16.dp))
    }
    Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Action(stringResource(if (busy) R.string.vpn_testing else R.string.vpn_test), Modifier.weight(1f), filled = false, enabled = !busy) { a.testVpn(v.id) }
        IconButton({ a.removeVpn(v.id) }) { Icon(Icons.Rounded.Delete, stringResource(R.string.remove), tint = C.mute) }
    }
}

/** تأكيد إضافة إعداد جاء من ملف أو لصق أو رابط. */
@Composable
fun VpnAdd(d: VpnDraft, a: Actions) {
    var text by remember(d) { mutableStateOf(d.text) }
    var name by rememberSaveable(d.name) { mutableStateOf(d.name.take(40)) }
    var user by rememberSaveable { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    val r = remember(text) { a.checkVpn(text) }
    val i = r.getOrNull()
    Text(stringResource(R.string.vpn_add), style = T.title, color = C.ink)
    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().heightIn(max = 130.dp), label = { Text(stringResource(R.string.vpn_text)) }, shape = RoundedCornerShape(16.dp), textStyle = T.label,
        isError = text.isNotBlank() && i == null, supportingText = if (text.isNotBlank() && i == null) ({ Text(stringResource(errorText(r.exceptionOrNull()?.message)), style = T.small) }) else null)
    if (i != null) {
        Text("${kindLabel(i.getString("kind"))} · ${Fmt.iso(i.getString("host"))}", style = T.head, color = C.ink)
        LaunchedEffect(i.getString("name")) { if (name.isBlank()) name = i.getString("name").take(40) }
        OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.vpn_name)) }, singleLine = true, shape = RoundedCornerShape(16.dp))
        if (i.getBoolean("auth")) {
            Text(stringResource(R.string.vpn_login), style = T.small, color = C.mute)
            OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.vpn_user)) }, singleLine = true, shape = RoundedCornerShape(16.dp))
            OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.vpn_pass)) }, singleLine = true, shape = RoundedCornerShape(16.dp),
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        }
        Text(stringResource(R.string.vpn_trust), style = T.small, color = C.warn)
        val ready = !i.getBoolean("auth") || user.isNotBlank() && pass.isNotEmpty()
        Action(stringResource(R.string.vpn_save), Modifier.fillMaxWidth(), enabled = ready) { a.addVpn(if (i.getBoolean("auth")) withLogin(text, user, pass) else text, name) }
    }
}

@Composable
fun WifiCheckScreen(s: State, a: Actions) {
    LaunchedEffect(Unit) { a.checkWifi(false) }
    Text(stringResource(R.string.wc_t), style = T.title, color = C.ink)
    val w = s.wifi ?: return
    val v = verdict(w, s.wifiTrial)
    val (title, info) = when (v) {
        WifiVerdict.WORKS -> R.string.wc_works to R.string.wc_works_d
        WifiVerdict.SAME_NET -> R.string.wc_same to R.string.wc_same_d
        WifiVerdict.APP -> R.string.wc_app to R.string.wc_app_d
        WifiVerdict.SYSTEM -> R.string.wc_sys to R.string.wc_sys_d
        WifiVerdict.OLD -> R.string.wc_old to R.string.wc_old_d
        WifiVerdict.NO -> R.string.wc_no to R.string.wc_no_d
    }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Dot(when (v) { WifiVerdict.WORKS -> C.good; WifiVerdict.NO, WifiVerdict.OLD -> C.bad; else -> C.warn }); Text(stringResource(title), style = T.head, color = C.ink)
        }
        Text(stringResource(info), style = T.small, color = C.mute, modifier = Modifier.padding(top = 6.dp))
    }
    Panel(pad = false) {
        @Composable fun row(t: Int, x: Boolean?) = Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp), Arrangement.spacedBy(12.dp)) {
            Text(stringResource(t), Modifier.weight(1f), style = T.body, color = C.ink)
            Text(stringResource(when (x) { true -> R.string.yes; false -> R.string.no; null -> R.string.wc_unknown }), style = T.label, color = when (x) { true -> C.good; false -> C.bad; null -> C.mute })
        }
        row(R.string.wc_q_app, w.app); Hair(); row(R.string.wc_q_sys, w.system); Hair(); row(R.string.wc_q_dbs, w.sameTimeBands); Hair(); row(R.string.wc_q_7, w.wifi7)
    }
    Panel {
        Text(stringResource(R.string.wc_now, "${w.on.size}"), style = T.head, color = C.ink)
        w.on.forEachIndexed { i, n ->
            val ok = s.wifiTrial?.ok?.getOrNull(i)
            Text("${i + 1}. " + listOfNotNull(if (n.mhz > 0) Fmt.iso("${band(n.mhz)}, ${n.mhz} MHz") else null, if (n.mlo > 1) stringResource(R.string.wc_mlo, "${n.mlo}") else null, ok?.let { stringResource(R.string.wc_ok, "$it", "${s.wifiTrial.rounds}") }).joinToString(" · "), style = T.small, color = C.mute, modifier = Modifier.padding(top = 6.dp))
        }
        if (w.on.size > 1 && w.on.map { it.gateway }.toSet().size == 1) Text(stringResource(R.string.wc_router), style = T.small, color = C.warn, modifier = Modifier.padding(top = 6.dp))
    }
    Action(stringResource(if (s.wifiTrying) R.string.wc_trying else R.string.wc_try), Modifier.fillMaxWidth(), enabled = !s.wifiTrying && w.on.isNotEmpty()) { a.checkWifi(true) }
    Action(stringResource(R.string.wc_share), Modifier.fillMaxWidth(), filled = false) { a.shareWifiReport() }
    Text(stringResource(R.string.wc_note), style = T.small, color = C.mute, modifier = Modifier.padding(horizontal = 6.dp))
}
