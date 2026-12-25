package com.rawafid.app.ui

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PowerSettingsNew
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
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
    fun connectSecond(ssid: String, pass: String?, wpa3: Boolean)
    fun disconnectSecond()
}

fun modeName(m: Mode) = when (m) { Mode.BALANCED -> R.string.m_balanced; Mode.SPEED -> R.string.m_speed; Mode.STABILITY -> R.string.m_stability; Mode.GAMING -> R.string.m_gaming; Mode.SAVER -> R.string.m_saver }
private fun modeInfo(m: Mode) = when (m) { Mode.BALANCED -> R.string.d_balanced; Mode.SPEED -> R.string.d_speed; Mode.STABILITY -> R.string.d_stability; Mode.GAMING -> R.string.d_gaming; Mode.SAVER -> R.string.d_saver }

@Composable
fun HomeScreen(s: State, a: Actions) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var second by rememberSaveable { mutableStateOf(false) }
    var test by rememberSaveable { mutableStateOf(false) }
    var exit by rememberSaveable { mutableStateOf(false) }
    val up = s.links.filter { it.usable }
    val ips = up.map { it.ip }.filter { it.isNotEmpty() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp)) {
        val (t, sub) = when {
            s.links.none { it.state != LinkState.DOWN } -> stringResource(R.string.st_none) to stringResource(R.string.st_none_sub)
            !s.merging -> stringResource(R.string.st_off) to stringResource(R.string.st_off_sub)
            up.size < 2 -> stringResource(R.string.st_one) to stringResource(R.string.st_one_sub)
            up.any { it.key == s.prefs.exit } -> stringResource(R.string.exit_on, stringResource(kindName(s.prefs.exit))) to stringResource(R.string.exit_pin_d)
            else -> pluralStringResource(R.plurals.lines_up, up.size, "${up.size}") to stringResource(R.string.st_on_sub)
        }
        LargeTitle(t, sub)
        River(s, a::toggle) { open = it }

        if (s.prefs.exit.isEmpty() && ips.size != ips.toSet().size) Note(stringResource(R.string.same_net))

        Section(stringResource(R.string.modes))
        Panel(pad = false) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp), Arrangement.spacedBy(8.dp)) {
                Mode.entries.forEach { m ->
                    val on = m == s.prefs.mode
                    Box(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(22.dp)).background(if (on) C.accent else C.soft)
                        .selectable(on, role = Role.RadioButton) { a.edit { it.copy(mode = m) } }.padding(horizontal = 16.dp, vertical = 9.dp), Alignment.Center) {
                        Text(stringResource(modeName(m)), style = T.label.copy(fontSize = 15.sp), color = if (on) C.onAccent else C.ink)
                    }
                }
            }
            Text(stringResource(modeInfo(s.prefs.mode)), style = T.small, color = C.mute, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp))
        }

        ExitCard(s) { exit = true }

        Section(stringResource(R.string.lines))
        val best = bestLink(s.links)
        s.links.forEach { LinkCard(it, it === best) { open = it.key } }
        if (!s.merging && s.links.none { it.key.startsWith("cellular") }) Text(stringResource(R.string.cell_waits), style = T.small, color = C.mute, modifier = Modifier.padding(horizontal = 6.dp))
        SecondCard(s) { second = true }
        Panel(onClick = { test = true }) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Badge(Icons.Rounded.Speed, C.accent)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.test_all), style = T.head, color = C.ink)
                    TestLine(s, "all")
                }
            }
        }
        Spacer(Modifier.height(20.dp))
    }

    open?.let { k -> s.links.find { it.key == k }?.let { LinkSheet(it, s, a) { open = null } } ?: run { open = null } }
    if (exit) Sheet({ exit = false }) { ExitSettings(s, a) }
    if (second) SecondSheet(s, a) { second = false }
    if (test) Sheet({ test = false }) { TestBlock(s, "all", R.string.test_all, a) }
}

@Composable
private fun Note(text: String) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.cell.copy(alpha = .15f)).padding(14.dp), Arrangement.spacedBy(10.dp)) {
    Icon(Icons.Rounded.Info, null, Modifier.size(22.dp), C.warn)
    Text(text, style = T.small, color = C.ink)
}

/** المشهد الحي: كل خط رافد، سماكته من سرعته الفعلية، وتتوقف الحركة حين لا تمر بيانات. */
@Composable
private fun River(s: State, toggle: () -> Unit, open: (String) -> Unit) {
    val links = s.links.take(4)
    val rx = s.links.sumOf { it.rxRate }
    val tx = s.links.sumOf { it.txRate }
    val total = rx + tx
    val c = C
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val moving = s.merging && total > 2000
    val phase = if (moving) rememberInfiniteTransition(label = "flow").animateFloat(0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "p").value else 0f
    val widths = links.map { l -> animateFloatAsState(if (!l.usable) 2f else (5 + 17 * ((l.rxRate + l.txRate) * 8 / 1e6 / 60).coerceIn(0.0, 1.0)).toFloat(), tween(700), label = "w").value }
    val trunk by animateFloatAsState((8 + 26 * (total * 8 / 1e6 / 120).coerceIn(0.0, 1.0)).toFloat(), tween(700), label = "t")
    val btn by animateColorAsState(if (s.merging) c.accent else c.card, label = "b")

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(c.card)
        .background(Brush.verticalGradient(listOf(c.accent.copy(if (s.merging) .02f else 0f), c.accent.copy(if (s.merging) .13f else .05f)))).padding(16.dp)) {
        if (links.isNotEmpty()) Row(Modifier.fillMaxWidth()) {
            links.forEach { l ->
                Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button) { open(l.key) }.padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Badge(linkIcon(l.key), if (l.state == LinkState.DOWN) c.bad else if (l.usable) c.of(l.key) else c.mute, 48)
                    Text(stringResource(kindName(l.key)), style = T.label, color = c.ink, textAlign = TextAlign.Center)
                    Text(Fmt.iso(Fmt.mbps(l.rxRate + l.txRate)), style = T.head, color = if (l.usable) c.ink else c.mute)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(214.dp), Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val n = links.size
                val mid = Offset(size.width / 2, size.height * .56f)
                links.forEachIndexed { i, l ->
                    var x = size.width * (i + .5f) / n
                    if (rtl) x = size.width - x
                    val p = Path().apply { moveTo(x, 4f); cubicTo(x, mid.y * .62f, mid.x, mid.y * .35f, mid.x, mid.y) }
                    val on = l.usable && (s.merging || links.first { it.usable }.id == l.id)
                    val w = widths[i].dp.toPx()
                    drawPath(p, if (l.state == LinkState.DOWN) c.bad.copy(.6f) else c.of(l.key).copy(if (on) 1f else .25f),
                        style = Stroke(if (on) w else 3.dp.toPx(), cap = StrokeCap.Round, pathEffect = if (l.usable) null else PathEffect.dashPathEffect(floatArrayOf(4f, 22f))))
                    if (moving && on && l.rxRate + l.txRate > 1000) drawPath(p, Color.White.copy(.55f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 46f), -phase * 60f)))
                }
                if (s.merging && links.any { it.usable }) drawLine(Brush.verticalGradient(listOf(c.accent, c.accent.copy(.0f)), mid.y, size.height), mid, Offset(mid.x, size.height), trunk.dp.toPx(), StrokeCap.Butt)
            }
            Box(Modifier.padding(top = 26.dp).size(124.dp).clip(CircleShape).background(c.card).padding(6.dp).clip(CircleShape).background(btn).background(Brush.linearGradient(listOf(Color.White.copy(if (s.merging) .22f else 0f), Color.Transparent, Color.Black.copy(if (s.merging) .12f else 0f))))
                .border(2.dp, if (s.merging) Color.Transparent else c.accent, CircleShape).testTag("power").clickable(role = Role.Button, onClick = toggle), Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val on = if (s.merging) c.onAccent else c.accent
                    Icon(Icons.Rounded.PowerSettingsNew, null, Modifier.size(38.dp), on)
                    Text(stringResource(if (s.merging) R.string.stop else R.string.start), style = T.head, color = on)
                }
            }
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                val num = @Composable { Text(Fmt.mbps(total), style = T.number, color = c.ink, modifier = Modifier.alignByBaseline()) }
                val unit = @Composable { Text("Mbps", style = T.title, color = c.mute, modifier = Modifier.alignByBaseline()) }
                if (rtl) { unit(); num() } else { num(); unit() }
            }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.spacedBy(10.dp)) {
                Flow("↓", stringResource(R.string.down), rx); Flow("↑", stringResource(R.string.upl), tx)
            }
        }
        if (s.history.size > 3) Chart(s.history)
    }
}

@Composable
private fun RowScope.Flow(arrow: String, label: String, v: Double) = Row(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(C.card.copy(alpha = .7f)).padding(horizontal = 9.dp, vertical = 8.dp),
    Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
    Text(arrow, style = T.head, color = C.accent)
    Column { Text(label, style = T.label, color = C.mute); Text(Fmt.rate(v), style = T.head, color = C.ink) }
}

/** آخر 90 ثانية. اللمس أو السحب يعرض السرعة في تلك اللحظة. */
@Composable
private fun Chart(h: List<Float>) {
    val c = C.accent
    val ink = C.ink
    var at by remember { mutableStateOf<Float?>(null) }
    val pick = at?.let { (h.lastIndex - ((1 - it) * 89).toInt()).coerceIn(0, h.lastIndex) }
    Text(if (pick == null) "" else Fmt.iso("−${h.lastIndex - pick}s") + "  " + Fmt.rate(h[pick].toDouble()), style = T.label, color = C.ink, modifier = Modifier.padding(top = 6.dp))
    Canvas(Modifier.fillMaxWidth().height(60.dp).pointerInput(Unit) {
        awaitEachGesture {
            val d = awaitFirstDown(requireUnconsumed = false)
            at = d.position.x / size.width
            // السحب الأفقي يتتبع القيمة، والعمودي يبقى لتمرير الشاشة
            do { val e = awaitPointerEvent(); at = e.changes[0].position.x / size.width } while (e.changes.any { it.pressed } && !e.changes[0].isConsumed)
            at = null
        }
    }) {
        val max = maxOf(h.max(), 125_000f)
        val step = size.width / 89
        val line = Path()
        h.forEachIndexed { i, v ->
            val x = size.width - (h.lastIndex - i) * step
            val y = size.height - 2 - (size.height - 6) * v / max
            if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
        }
        val fill = Path().apply { addPath(line); lineTo(size.width, size.height); lineTo(size.width - h.lastIndex * step, size.height); close() }
        drawPath(fill, Brush.verticalGradient(listOf(c.copy(.28f), c.copy(.02f))))
        drawPath(line, c, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        if (pick != null) {
            val x = size.width - (h.lastIndex - pick) * step
            drawLine(ink.copy(.35f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            drawCircle(c, 5.dp.toPx(), Offset(x, size.height - 2 - (size.height - 6) * h[pick] / max))
        }
    }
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
private fun LinkCard(l: LinkUi, best: Boolean, onClick: () -> Unit) = Panel(onClick = onClick) {
    val (t, col) = status(l)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Badge(linkIcon(l.key), C.of(l.key))
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (l.name.isBlank()) stringResource(kindName(l.key)) else Fmt.iso(l.name), style = T.head, color = C.ink, modifier = Modifier.weight(1f, false))
                if (best) Tag(stringResource(R.string.best))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { Dot(col); Text(t, style = T.small, color = C.mute) }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(Fmt.rate(l.rxRate + l.txRate), style = T.head, color = C.ink)
            Text(l.ping?.let { "${stringResource(R.string.ping)} ${Fmt.ms(it)}" } ?: "—", style = T.small, color = C.mute)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(close: () -> Unit, content: @Composable () -> Unit) = ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(true), containerColor = C.bg) {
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
private fun SecondCard(s: State, onClick: () -> Unit) {
    if (s.links.any { it.key == "wifi2" } && s.second != SecondWifi.CONNECTED) return // وفّرها النظام بنفسه
    Panel(onClick = onClick) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Badge(Icons.Rounded.Add, C.wifi2)
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (s.second == SecondWifi.CONNECTED) R.string.k_wifi2 else R.string.second_title), style = T.head, color = C.ink)
                Text(when (s.second) {
                    SecondWifi.UNSUPPORTED -> stringResource(R.string.second_no)
                    SecondWifi.IDLE -> stringResource(R.string.second_sub)
                    SecondWifi.CONNECTING -> stringResource(R.string.second_wait)
                    SecondWifi.CONNECTED -> stringResource(R.string.second_on, Fmt.iso(s.secondSsid))
                    SecondWifi.FAILED -> stringResource(R.string.second_fail)
                }, style = T.small, color = if (s.second == SecondWifi.FAILED) C.bad else C.mute)
            }
        }
    }
}

@Composable
private fun SecondSheet(s: State, a: Actions, close: () -> Unit) = Sheet(close) {
    Text(stringResource(R.string.second_title), style = T.title, color = C.ink)
    if (s.second == SecondWifi.UNSUPPORTED) {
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
