package com.rawafid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rawafid.app.CELLULAR
import com.rawafid.app.WIFI

@Composable
fun LargeTitle(text: String, sub: String? = null) = Column(Modifier.padding(horizontal = 4.dp).padding(top = 14.dp, bottom = 6.dp)) {
    Text(text, style = T.large, color = C.ink, modifier = Modifier.semantics { heading() })
    if (sub != null) Text(sub, style = T.small, color = C.mute)
}

@Composable
fun Section(text: String) = Text(text, style = T.head, color = C.ink, modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 14.dp).semantics { heading() })

@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, pad: Boolean = true, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxWidth().glass(22).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
        .padding(if (pad) 16.dp else 0.dp), content = content,
)

/** سطح زجاجي: تدرج خفيف وحافة يلمع أعلاها. دون تمويه حي، فهو يثقل الهواتف المتوسطة. */
@Composable
fun Modifier.glass(r: Int, tint: Color? = null): Modifier {
    val c = C
    val shape = RoundedCornerShape(r.dp)
    val fill = if (tint == null) listOf(c.soft.copy(alpha = if (c.bg.red < .5f) .62f else 0f).compositeOver(c.card), c.card) else listOf(tint.copy(alpha = .20f).compositeOver(c.card), tint.copy(alpha = .07f).compositeOver(c.card))
    return clip(shape).background(Brush.verticalGradient(fill)).border(1.dp, Brush.verticalGradient(if (tint == null) listOf(c.edge, c.edge.copy(alpha = c.edge.alpha * .35f)) else listOf(tint.copy(alpha = .6f), tint.copy(alpha = .22f))), shape)
}

@Composable
fun Chip(text: String, on: Boolean, icon: ImageVector? = null, tint: Color = C.accent, pick: () -> Unit) = Row(
    Modifier.heightIn(min = 44.dp).glass(22, if (on) tint else null).selectable(on, role = Role.RadioButton, onClick = pick).padding(horizontal = 14.dp, vertical = 8.dp),
    Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
) {
    if (icon != null) Icon(icon, null, Modifier.size(18.dp), if (on) tint else C.mute)
    Text(text, style = T.label.copy(fontSize = 15.sp), color = if (on) tint else C.ink)
}

@Composable
fun Hair() = HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = C.line)

fun linkIcon(key: String): ImageVector = when { key == com.rawafid.app.VPN -> Icons.Rounded.VpnKey; key.startsWith(CELLULAR) -> Icons.Rounded.SignalCellularAlt; key.startsWith(WIFI) -> Icons.Rounded.Wifi; else -> Icons.Rounded.Cable }

@Composable
fun Badge(icon: ImageVector, tint: Color, size: Int = 44) = Box(Modifier.size(size.dp).clip(RoundedCornerShape((size * .3f).dp)).background(tint.copy(alpha = .16f)), Alignment.Center) {
    Icon(icon, null, Modifier.size((size * .55f).dp), tint)
}

@Composable
fun SwitchRow(title: String, sub: String, on: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = change).padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) { Text(title, style = T.body, color = C.ink); Text(sub, style = T.small, color = C.mute) }
    Switch(on, null, colors = SwitchDefaults.colors(checkedTrackColor = C.accent, checkedThumbColor = C.onAccent, uncheckedTrackColor = C.soft, uncheckedBorderColor = C.mute))
}

/** اختيار من عدة خيارات متجاورة. */
@Composable
fun <X> Segments(items: List<Pair<X, String>>, value: X, pick: (X) -> Unit) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.soft).padding(3.dp)) {
    items.forEach { (v, t) ->
        val on = v == value
        Box(Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(11.dp)).background(if (on) C.card else Color.Transparent)
            .selectable(on, role = Role.RadioButton) { pick(v) }.padding(horizontal = 2.dp, vertical = 6.dp), Alignment.Center) {
            Text(t, style = T.label, color = if (on) C.accent else C.mute, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun Action(text: String, modifier: Modifier = Modifier, filled: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) = Box(
    modifier.heightIn(min = 50.dp).clip(RoundedCornerShape(16.dp)).background(if (!enabled) C.soft else if (filled) C.accent else C.accent.copy(alpha = .13f))
        .clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 18.dp, vertical = 11.dp), Alignment.Center,
) { Text(text, style = T.head, color = if (!enabled) C.mute else if (filled) C.onAccent else C.accent, textAlign = TextAlign.Center) }

@Composable
fun RowScope.Metric(label: String, value: String) = Column(Modifier.weight(1f)) {
    Text(label, style = T.label, color = C.mute)
    Text(value, style = T.head, color = C.ink)
}

@Composable
fun Dot(c: Color) = Box(Modifier.size(9.dp).clip(CircleShape).background(c))

@Composable
fun Tag(text: String) = Text(text, style = T.label, color = C.accent, modifier = Modifier.clip(CircleShape).background(C.accent.copy(alpha = .13f)).padding(horizontal = 9.dp, vertical = 1.dp))

@Composable
fun Meter(part: Float, color: Color, modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(C.soft)) {
    Box(Modifier.fillMaxWidth(part.coerceIn(.02f, 1f)).height(8.dp).clip(CircleShape).background(color))
}

/** سطر يفتح صفحة أو نافذة. */
@Composable
fun LinkRow(title: String, sub: String, warn: Boolean = false, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) { Text(title, style = T.body, color = C.ink); Text(sub, style = T.small, color = if (warn) C.warn else C.mute) }
    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = C.mute)
}

@Composable
fun Choice(title: String, sub: String, on: Boolean, end: String = "", pick: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton, onClick = pick).padding(horizontal = 16.dp, vertical = 11.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) { Text(title, style = T.body, color = C.ink); Text(sub, style = T.small, color = C.mute) }
    if (end.isNotEmpty()) Text(end, style = T.label, color = C.mute)
    if (on) Icon(Icons.Rounded.Check, null, tint = C.accent)
}
