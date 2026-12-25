package com.rawafid.app.ui

import android.provider.Settings
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.rounded.Balance
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Savings
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.ui.platform.LocalDensity
import com.rawafid.app.Status
import com.rawafid.app.VPN
import com.rawafid.app.WIFI2
import com.rawafid.app.status
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawafid.app.Fmt
import com.rawafid.app.Grade
import com.rawafid.app.LinkState
import com.rawafid.app.LinkUi
import com.rawafid.app.Mode
import com.rawafid.app.Prefs
import com.rawafid.app.R
import com.rawafid.app.SecondWifi
import com.rawafid.app.SpeedResult
import com.rawafid.app.State
import com.rawafid.app.bestLink
import com.rawafid.app.grade
import com.rawafid.app.gradeName
import com.rawafid.app.kindName
import com.rawafid.app.score
import com.rawafid.app.stateName
import java.time.LocalDate

/** أوامر الشاشات؛ تفصلها عن المحرك فتُختبر وحدها. */
interface Actions {
    fun toggle()
    fun edit(f: (Prefs) -> Prefs)
    fun speedTest(key: String)
    fun testDns()
    fun exportPrefs()
    fun importPrefs()
    fun connectSecond(ssid: String, pass: String?, wpa3: Boolean)
    fun disconnectSecond()
    fun pickVpnFile()
    fun draftVpn(text: String?)
    fun checkVpn(text: String): Result<org.json.JSONObject>
    fun addVpn(text: String, name: String)
    fun removeVpn(id: String)
    fun testVpn(id: String)
    fun checkWifi(live: Boolean)
    fun shareWifiReport()
    fun addTile(vpn: Boolean)
    fun addWidget()
}

fun modeName(m: Mode) = when (m) { Mode.BALANCED -> R.string.m_balanced; Mode.SPEED -> R.string.m_speed; Mode.STABILITY -> R.string.m_stability; Mode.GAMING -> R.string.m_gaming; Mode.SAVER -> R.string.m_saver }
private fun modeInfo(m: Mode) = when (m) { Mode.BALANCED -> R.string.d_balanced; Mode.SPEED -> R.string.d_speed; Mode.STABILITY -> R.string.d_stability; Mode.GAMING -> R.string.d_gaming; Mode.SAVER -> R.string.d_saver }

private fun modeIcon(m: Mode) = when (m) { Mode.BALANCED -> Icons.Rounded.Balance; Mode.SPEED -> Icons.Rounded.Download; Mode.STABILITY -> Icons.Rounded.Shield; Mode.GAMING -> Icons.Rounded.SportsEsports; Mode.SAVER -> Icons.Rounded.Savings }

/** مساحة شريط التنقل العائم فوق المحتوى. */
val NAV_SPACE = 104.dp

@Composable
fun HomeScreen(s: State, a: Actions) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var second by rememberSaveable { mutableStateOf(false) }
    var test by rememberSaveable { mutableStateOf(false) }
    var vpn by rememberSaveable { mutableStateOf(false) }
    var wifi by rememberSaveable { mutableStateOf(false) }
    var exit by rememberSaveable { mutableStateOf(false) }
    val up = s.links.filter { it.usable }
    val ips = up.map { it.ip }.filter { it.isNotEmpty() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp)) {
        val (t, sub) = when {
            s.links.none { it.state != LinkState.DOWN } -> stringResource(R.string.st_none) to stringResource(R.string.st_none_sub)
            !s.merging -> stringResource(R.string.st_off) to stringResource(R.string.st_off_sub)
            up.size < 2 && s.prefs.exit != VPN -> stringResource(R.string.st_one) to stringResource(R.string.st_one_sub)
            s.prefs.exit == VPN -> stringResource(if (s.status() == Status.PROBLEM) R.string.vpn_bad else if (s.vpn?.state == LinkState.UP) R.string.vpn_on else R.string.vpn_wait) to
                stringResource(if (s.status() == Status.PROBLEM) R.string.vpn_down_d else if (vpnMerges(s)) R.string.vpn_merges else R.string.vpn_one_line)
            up.any { it.key == s.prefs.exit } -> stringResource(R.string.exit_on, stringResource(kindName(s.prefs.exit))) to stringResource(R.string.exit_pin_d)
            else -> pluralStringResource(R.plurals.lines_up, up.size, "${up.size}") to stringResource(R.string.st_on_sub)
        }
        val live = s.status() == Status.ON && up.isNotEmpty()
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Text(stringResource(R.string.app_name), style = T.title, color = C.ink)
            Row(Modifier.weight(1f), Arrangement.End) {
                Row(Modifier.glass(18, if (live) C.good else null).padding(horizontal = 12.dp, vertical = 5.dp), Arrangement.spacedBy(7.dp), Alignment.CenterVertically) {
                    Dot(if (live) C.good else if (s.merging) C.bad else C.mute); Text(t, style = T.label, color = C.ink)
                }
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Core(s) { open = it }
            Row(Modifier.padding(top = 4.dp).heightIn(min = 56.dp).glass(28, C.accent).testTag("power").toggleable(s.merging, role = Role.Switch) { a.toggle() }.padding(horizontal = 20.dp, vertical = 8.dp),
                Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Text(stringResource(if (s.merging) R.string.power_off else R.string.power_on), style = T.head, color = C.ink)
                Switch(s.merging, null, colors = SwitchDefaults.colors(checkedTrackColor = C.accent, checkedThumbColor = C.onAccent, uncheckedTrackColor = C.soft, uncheckedBorderColor = C.mute))
            }
            Text(sub, style = T.small, color = C.mute, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        }

        if (s.prefs.exit.isEmpty() && ips.size != ips.toSet().size) Note(stringResource(R.string.same_net))

        Section(stringResource(R.string.modes))
        Text(stringResource(modeInfo(s.prefs.mode)), style = T.small, color = C.mute, modifier = Modifier.padding(horizontal = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            Mode.entries.forEach { m -> Chip(stringResource(modeName(m)), m == s.prefs.mode, modeIcon(m)) { a.edit { it.copy(mode = m) } } }
        }

        Section(stringResource(R.string.lines))
        val best = bestLink(s.links)
        val cells = buildList<@Composable (Modifier) -> Unit> {
            s.links.forEach { l -> add { m -> LinkCard(l, l === best, m) { open = l.key } } }
            if (s.links.none { it.key == WIFI2 } || s.second == SecondWifi.CONNECTED) add { m -> SecondCard(s, m) { second = true } }
        }
        val cols = if (LocalDensity.current.fontScale > 1.25f) 1 else 2
        cells.chunked(cols).forEach { r ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(10.dp)) { r.forEach { it(Modifier.weight(1f).fillMaxHeight()) }; if (r.size < cols) Spacer(Modifier.weight(1f)) }
        }
        if (!s.merging && s.links.none { it.key.startsWith("cellular") }) Text(stringResource(R.string.cell_waits), style = T.small, color = C.mute, modifier = Modifier.padding(horizontal = 6.dp))

        ExitCard(s) { exit = true }
        VpnCard(s) { vpn = true }
        Panel(onClick = { test = true }) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Badge(Icons.Rounded.Speed, C.accent)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.test_all), style = T.head, color = C.ink)
                    TestLine(s, "all")
                }
            }
        }
        Spacer(Modifier.height(NAV_SPACE))
    }

    open?.let { k -> s.links.find { it.key == k }?.let { LinkSheet(it, s, a) { open = null } } ?: run { open = null } }
    if (vpn) Sheet({ vpn = false }) { VpnScreen(s, a) }
    if (wifi) Sheet({ wifi = false }) { WifiCheckScreen(s, a) }
    if (exit) Sheet({ exit = false }) { ExitChoices(s, a) }
    if (second) SecondSheet(s, a, { second = false; wifi = true }) { second = false }
    if (test) Sheet({ test = false }) { TestBlock(s, "all", R.string.test_all, a) }
}

@Composable
private fun Note(text: String) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.cell.copy(alpha = .15f)).padding(14.dp), Arrangement.spacedBy(10.dp)) {
    Icon(Icons.Rounded.Info, null, Modifier.size(22.dp), C.warn)
    Text(text, style = T.small, color = C.ink)
}

@Composable
private fun status(l: LinkUi): Pair<String, Color> = when {
    l.excluded || l.state == LinkState.CHECKING -> stringResource(stateName(l)) to C.mute
    l.capped || l.state == LinkState.LOGIN -> stringResource(stateName(l)) to C.warn
    l.state == LinkState.DOWN -> stringResource(stateName(l)) to C.bad
    else -> {
        val g = grade(l)
        val t = listOfNotNull(if (l.backup) stringResource(R.string.s_backup) else null, g?.let { stringResource(gradeName(it)) }).joinToString(" · ")
        t.ifEmpty { stringResource(stateName(l)) } to if (l.weak || g == Grade.POOR || g == Grade.FAIR) C.warn else C.good
    }
}

@Composable
private fun LinkCard(l: LinkUi, best: Boolean, modifier: Modifier, onClick: () -> Unit) = Column(
    modifier.glass(20, if (l.usable) C.of(l.key) else null).clickable(role = Role.Button, onClick = onClick).padding(13.dp), Arrangement.spacedBy(3.dp),
) {
    val (t, col) = status(l)
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(linkIcon(l.key), null, Modifier.size(20.dp), C.of(l.key))
        Text(if (l.name.isBlank()) stringResource(kindName(l.key)) else Fmt.iso(l.name), style = T.label.copy(fontSize = 15.sp), color = C.ink, modifier = Modifier.weight(1f))
    }
    Text(Fmt.rate(l.rxRate + l.txRate), style = T.head, color = C.ink)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Dot(col); Text(t + (l.ping?.let { " · " + Fmt.ms(it) } ?: ""), style = T.label, color = C.mute)
    }
    if (best) Tag(stringResource(R.string.best))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(close: () -> Unit, content: @Composable () -> Unit) = ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(true), containerColor = C.sheet) {
    Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 20.dp), Arrangement.spacedBy(12.dp)) { content() }
}

@Composable
private fun LinkSheet(l: LinkUi, s: State, a: Actions, close: () -> Unit) = Sheet(close) { LinkDetails(l, s, a) }

@Composable
fun LinkDetails(l: LinkUi, s: State, a: Actions) {
    Text(if (l.name.isBlank()) stringResource(kindName(l.key)) else l.name, style = T.title, color = C.ink)
    Panel {
        val has = l.ping != null
        Row { Metric(stringResource(R.string.ping), if (has) Fmt.ms(l.ping!!) else "—"); Metric(stringResource(R.string.jitter), if (has) Fmt.ms(l.jitter) else "—"); Metric(stringResource(R.string.loss), if (l.state == LinkState.CHECKING) "—" else Fmt.iso("%.0f%%".format(java.util.Locale.US, l.loss))) }
        Spacer(Modifier.height(12.dp))
        val u = s.usage[LocalDate.now().toString()]?.get(if (l.key.startsWith("cellular")) "cellular" else l.key)
        score(l)?.let { q ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.quality), style = T.label, color = C.mute); Meter(q / 100f, if (q >= 65) C.good else C.warn, Modifier.weight(1f)); Text(stringResource(gradeName(grade(l)!!)), style = T.label, color = C.ink)
            }
            Spacer(Modifier.height(12.dp))
        }
        Row { Metric(stringResource(R.string.public_ip), if (l.ip.isEmpty()) "—" else Fmt.iso(l.ip)); Metric(stringResource(R.string.today), Fmt.bytes(u?.total ?: 0)) }
    }
    Panel(pad = false) {
        SwitchRow(stringResource(R.string.include), stringResource(R.string.include_sub), !l.excluded) { on -> a.edit { it.copy(excluded = if (on) it.excluded - l.key else it.excluded + l.key) } }
        Hair()
        SwitchRow(stringResource(R.string.backup), stringResource(R.string.backup_sub), l.backup) { on -> a.edit { it.copy(backup = if (on) it.backup + l.key else it.backup - l.key) } }
    }
    TestBlock(s, l.key, R.string.test_line, a)
}

@Composable
private fun TestLine(s: State, key: String) {
    val r = s.tests[key]
    val t = when {
        s.testing == key -> stringResource(R.string.testing)
        r == null -> stringResource(R.string.lines)
        else -> r.fold({ v: SpeedResult -> stringResource(R.string.test_result, Fmt.bits(v.down), Fmt.bits(v.up)) }, { stringResource(R.string.test_fail) })
    }
    if (r != null || s.testing == key) Text(t, style = T.small, color = C.mute)
}

@Composable
private fun TestBlock(s: State, key: String, title: Int, a: Actions) = Panel {
    Text(stringResource(title), style = T.head, color = C.ink)
    Text(stringResource(R.string.test_note), style = T.small, color = C.mute)
    s.tests[key]?.fold({ v ->
        Row(Modifier.padding(top = 12.dp)) { Metric("↓", Fmt.bits(v.down)); Metric("↑", Fmt.bits(v.up)) }
        if (v.idle > 0 && v.load > 0) {
            val more = v.load - v.idle
            Column(Modifier.padding(vertical = 10.dp)) {
                Text(stringResource(R.string.load_ping), style = T.label, color = C.mute)
                Text(stringResource(R.string.load_vs, Fmt.ms(v.idle), Fmt.ms(v.load)), style = T.head, color = C.ink)
                Text(stringResource(if (more < 60) R.string.load_good else if (more < 200) R.string.load_mid else R.string.load_bad), style = T.small, color = if (more < 60) C.good else C.warn)
            }
        }
        Text(stringResource(R.string.test_used, Fmt.bytes(v.used)), style = T.small, color = C.mute)
    }, { Text(stringResource(R.string.test_fail), style = T.small, color = C.bad, modifier = Modifier.padding(top = 8.dp)) })
    Spacer(Modifier.height(12.dp))
    if (s.testing == key) Row(Modifier.heightIn(min = 50.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(24.dp), C.accent, 3.dp); Text(stringResource(R.string.testing), style = T.body, color = C.ink)
    } else Action(stringResource(R.string.test_start), Modifier.fillMaxWidth(), enabled = s.testing == null && s.links.any { it.state == LinkState.UP && (key == "all" || it.key == key) }) { a.speedTest(key) }
}

@Composable
private fun SecondCard(s: State, modifier: Modifier, onClick: () -> Unit) = Column(modifier.glass(20).clickable(role = Role.Button, onClick = onClick).padding(13.dp), Arrangement.spacedBy(3.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (s.second == SecondWifi.CONNECTED) Icons.Rounded.Settings else Icons.Rounded.Add, null, Modifier.size(20.dp), C.wifi2)
        Text(stringResource(if (s.second == SecondWifi.CONNECTED) R.string.k_wifi2 else R.string.second_title), style = T.label.copy(fontSize = 15.sp), color = C.ink)
    }
    Text(when (s.second) {
        SecondWifi.UNSUPPORTED -> stringResource(R.string.second_no)
        SecondWifi.IDLE -> stringResource(R.string.second_sub)
        SecondWifi.CONNECTING -> stringResource(R.string.second_wait)
        SecondWifi.CONNECTED -> stringResource(R.string.second_on, Fmt.iso(s.secondSsid))
        SecondWifi.FAILED -> stringResource(R.string.second_fail)
    }, style = T.label, color = if (s.second == SecondWifi.FAILED) C.bad else C.mute)
}

@Composable
private fun SecondSheet(s: State, a: Actions, check: () -> Unit, close: () -> Unit) = Sheet(close) {
    Text(stringResource(R.string.second_title), style = T.title, color = C.ink)
    if (s.second == SecondWifi.UNSUPPORTED) {
        Action(stringResource(R.string.wc_why), Modifier.fillMaxWidth(), onClick = check)
        val ctx = LocalContext.current
        Panel { Text(stringResource(R.string.second_no), style = T.head, color = C.ink); Spacer(Modifier.height(6.dp)); Text(stringResource(R.string.second_no_sub), style = T.body, color = C.mute) }
        Action(stringResource(R.string.k_wifi), Modifier.fillMaxWidth(), filled = false) { runCatching { ctx.startActivity(android.content.Intent(Settings.ACTION_WIFI_SETTINGS)) } }
        return@Sheet
    }
    var ssid by rememberSaveable { mutableStateOf(s.secondSsid) }
    var pass by remember { mutableStateOf("") } // لا تُحفظ في حالة الشاشة
    var wpa3 by rememberSaveable { mutableStateOf(false) }
    Text(stringResource(R.string.second_help), style = T.body, color = C.mute)
    if (s.second == SecondWifi.FAILED) Text(stringResource(R.string.second_fail), style = T.small, color = C.bad)
    if (s.second == SecondWifi.CONNECTED || s.second == SecondWifi.CONNECTING) {
        Action(stringResource(R.string.disconnect), Modifier.fillMaxWidth(), filled = false) { a.disconnectSecond(); close() }
        return@Sheet
    }
    if (s.secondSsid.isNotEmpty()) Action(stringResource(R.string.reconnect, Fmt.iso(s.secondSsid)), Modifier.fillMaxWidth(), filled = false) { a.connectSecond(s.secondSsid, null, false); close() }
    OutlinedTextField(ssid, { ssid = it.take(32) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ssid)) }, singleLine = true, shape = RoundedCornerShape(16.dp))
    OutlinedTextField(pass, { pass = it.take(63) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.pass)) }, singleLine = true, shape = RoundedCornerShape(16.dp),
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
    Panel(pad = false) { SwitchRow(stringResource(R.string.wpa3), "WPA3-Personal", wpa3) { wpa3 = it } }
    Action(stringResource(R.string.connect), Modifier.fillMaxWidth(), enabled = ssid.isNotBlank() && (pass.isEmpty() || pass.length >= 8)) { a.connectSecond(ssid.trim(), pass, wpa3); close() }
}
