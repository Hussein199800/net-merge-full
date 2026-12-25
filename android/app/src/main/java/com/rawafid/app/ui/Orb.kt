package com.rawafid.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawafid.app.Fmt
import com.rawafid.app.LinkState
import com.rawafid.app.R
import com.rawafid.app.State
import com.rawafid.app.kindName
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * نواة الدمج: كل خط تيار ضوئي يصب في الكرة، وسماكته من سرعته الفعلية.
 * لا حركة حين لا تمر بيانات: الحركة هنا معلومة، وتوقفها يوفر الطاقة أيضاً.
 */
@Composable
fun Core(s: State, open: (String) -> Unit) {
    val links = s.links.take(4)
    val rx = s.links.sumOf { it.rxRate }
    val tx = s.links.sumOf { it.txRate }
    val total = rx + tx
    val c = C
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val moving = s.merging && total > 2000
    val phase = if (moving) rememberInfiniteTransition(label = "flow").animateFloat(0f, 1f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "p").value else 0f
    val widths = links.map { l -> animateFloatAsState(if (!l.usable) 2f else (4 + 9 * ((l.rxRate + l.txRate) * 8 / 1e6 / 60).coerceIn(0.0, 1.0)).toFloat(), tween(700), label = "w").value }
    val glow by animateFloatAsState(if (s.merging) 1f else .35f, tween(600), label = "g")
    val h = (LocalConfiguration.current.screenHeightDp * .37f).coerceIn(236f, 340f).dp
    val lit = c.bg.red < .5f

    if (links.isNotEmpty()) Row(Modifier.fillMaxWidth()) {
        links.forEach { l ->
            val col = if (l.state == LinkState.DOWN) c.bad else if (l.usable) c.of(l.key) else c.mute
            Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button) { open(l.key) }.padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(linkIcon(l.key), null, Modifier.size(17.dp), col)
                    Text(stringResource(kindName(l.key)), Modifier.weight(1f, false), style = T.label, color = c.ink, textAlign = TextAlign.Center)
                }
                Text(Fmt.rate(l.rxRate + l.txRate), style = T.head, color = col, textAlign = TextAlign.Center)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(h), Alignment.Center) {
        val rad = minOf(maxWidth * .4f, h * .41f)
        val small = rad < 120.dp
        Canvas(Modifier.fillMaxSize()) {
            val r = rad.toPx()
            val m = Offset(size.width / 2, size.height - r - 10.dp.toPx())
            val colors = links.filter { it.usable }.map { c.of(it.key) }.ifEmpty { listOf(c.mute) }
            val ring = Brush.sweepGradient(colors + colors.first(), m)

            // هالة ثم زجاج الكرة
            drawCircle(Brush.radialGradient(listOf(c.accent.copy(.22f * glow), Color.Transparent), m, r * 1.55f), r * 1.55f, m)
            drawCircle(Brush.radialGradient(0f to c.card.copy(if (lit) .55f else 1f), .72f to c.accent.copy(.05f), 1f to c.accent.copy(.24f * glow), center = m, radius = r), r, m)

            links.forEachIndexed { i, l ->
                var x = size.width * (i + .5f) / links.size
                if (rtl) x = size.width - x
                val side = if (abs(x - m.x) < 2f) -.45f else (x - m.x) / (size.width / 2)
                // ينزل من اسمه، يلامس جدار الكرة، ثم يلتف معه: مساحة الأرقام تبقى خالية
                val dir = if (side > 0 || abs(x - m.x) < 2f) -1f else 1f
                val rr = r * (.93f - .055f * i)
                val a0 = -90f + side * 32f
                val e = Offset(m.x + rr * cos(Math.toRadians(a0.toDouble())).toFloat(), m.y + rr * sin(Math.toRadians(a0.toDouble())).toFloat())
                val t = Math.toRadians(a0 + 90.0 * dir)
                val pull = maxOf(e.y, r * .5f) * .75f
                val p = Path().apply {
                    moveTo(x, 0f)
                    cubicTo(x, e.y * .75f, e.x - pull * cos(t).toFloat(), e.y - pull * sin(t).toFloat(), e.x, e.y)
                    arcTo(Rect(m, rr), a0, dir * 165f, false)
                }
                val on = l.usable && (s.merging || links.first { it.usable }.id == l.id)
                val col = if (l.state == LinkState.DOWN) c.bad else c.of(l.key)
                val fade = { a: Float -> Brush.verticalGradient(0f to col.copy(a * .35f), .16f to col.copy(a), .45f to col.copy(a * .8f), 1f to col.copy(a * .1f), startY = 0f, endY = m.y + r) }
                val w = widths[i].dp.toPx()
                if (!on) {
                    drawPath(p, col.copy(if (l.state == LinkState.DOWN) .6f else .28f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 20f))))
                    return@forEachIndexed
                }
                drawPath(p, fade(.10f), style = Stroke(w * 4.2f, cap = StrokeCap.Round))
                drawPath(p, fade(.20f), style = Stroke(w * 2.3f, cap = StrokeCap.Round))
                drawPath(p, fade(.95f), style = Stroke(w, cap = StrokeCap.Round))
                if (lit) drawPath(p, Brush.verticalGradient(0f to Color.White.copy(.1f), .3f to Color.White.copy(.65f), .8f to Color.Transparent, startY = 0f, endY = m.y + r), style = Stroke(w * .3f, cap = StrokeCap.Round))
                if (moving && l.rxRate + l.txRate > 1000) drawPath(p, Color.White.copy(.85f), style = Stroke(2.6.dp.toPx(), cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(1f, 95f), -phase * 96f * 12)))
            }

            // مدارات رفيعة وحافة مضيئة بألوان الخطوط العاملة
            for ((k, a) in listOf(24f, 98f).withIndex()) rotate(a + phase * 360f * (if (k == 0) 1 else -1), m) {
                drawOval(ring, Offset(m.x - r * 1.04f, m.y - r * .95f), Size(r * 2.08f, r * 1.9f), .35f * glow, Stroke(1.2.dp.toPx()))
            }
            drawCircle(ring, r, m, .16f * glow, Stroke(11.dp.toPx()))
            drawCircle(ring, r, m, .9f * glow, Stroke(2.dp.toPx()))
            if (lit) drawOval(Brush.verticalGradient(listOf(Color.White.copy(.13f), Color.Transparent), m.y - r * .95f, m.y - r * .5f), Offset(m.x - r * .55f, m.y - r * .95f), Size(r * 1.1f, r * .42f))
        }
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp).size(rad * 2), Arrangement.Center, Alignment.CenterHorizontally) {
            if (!small) Text("Mbps", style = T.label, color = c.mute)
            Text(Fmt.mbps(total), style = T.number.copy(brush = Brush.verticalGradient(listOf(c.ink, c.accent)), fontSize = if (small || total * 8 / 1e6 >= 1000) 36.sp else 50.sp, lineHeight = if (small) 40.sp else 54.sp))
            Text(Fmt.iso("↓ ${Fmt.mbps(rx)}") + "   " + Fmt.iso("↑ ${Fmt.mbps(tx)}"), style = T.head.copy(fontSize = if (small) 14.sp else 16.sp), color = c.ink)
            Wave(s.history, rad * 1.15f, small)
        }
    }
}

/** آخر 90 ثانية داخل الكرة. اللمس يعرض السرعة في تلك اللحظة. */
@Composable
private fun Wave(h: List<Float>, width: Dp, small: Boolean) {
    val c = C
    var at by remember { mutableStateOf<Float?>(null) }
    if (h.size < 4) { Text(stringResource(R.string.total_now), style = T.label, color = c.mute); return }
    val pick = at?.let { (h.lastIndex - ((1 - it) * 89).toInt()).coerceIn(0, h.lastIndex) }
    Text(if (pick == null) stringResource(R.string.total_now) else Fmt.iso("−${h.lastIndex - pick}s  ${Fmt.mbps(h[pick].toDouble())} Mbps"), style = T.label, color = if (pick == null) c.mute else c.ink)
    Canvas(Modifier.width(width).height(if (small) 24.dp else 34.dp).pointerInput(Unit) {
        awaitEachGesture {
            at = awaitFirstDown(requireUnconsumed = false).position.x / size.width
            do { val e = awaitPointerEvent(); at = e.changes[0].position.x / size.width } while (e.changes.any { it.pressed } && !e.changes[0].isConsumed)
            at = null
        }
    }) {
        val max = maxOf(h.max(), 125_000f)
        val step = size.width / 89
        fun y(v: Float) = size.height - 2 - (size.height - 6) * v / max
        val line = Path()
        h.forEachIndexed { i, v -> val x = size.width - (h.lastIndex - i) * step; if (i == 0) line.moveTo(x, y(v)) else line.lineTo(x, y(v)) }
        val b = Brush.horizontalGradient(listOf(c.wifi2, c.accent, c.wifi))
        drawPath(line, b, .2f, Stroke(6.dp.toPx(), cap = StrokeCap.Round))
        drawPath(line, b, 1f, Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        if (pick != null) drawCircle(c.ink, 4.dp.toPx(), Offset(size.width - (h.lastIndex - pick) * step, y(h[pick])))
    }
}
