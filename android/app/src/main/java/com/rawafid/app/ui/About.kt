package com.rawafid.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rawafid.app.BuildConfig
import com.rawafid.app.Fmt
import com.rawafid.app.R

@Composable
fun AboutScreen() {
    val c = C
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
        // الأيقونة نفسها التي على الشاشة الرئيسية
        Box(Modifier.background(Brush.radialGradient(listOf(c.accent.copy(alpha = .30f), Color.Transparent))).padding(26.dp)) {
            Box(Modifier.size(96.dp).glass(28).background(Color(0xFF0A101C)), Alignment.Center) { Image(painterResource(R.drawable.ic_fg), null, Modifier.requiredSize(144.dp)) }
        }
        Text(stringResource(R.string.app_name), style = T.title, color = c.ink)
        Text(stringResource(R.string.version, Fmt.iso(BuildConfig.VERSION_NAME)), style = T.small, color = c.mute)
        Text(stringResource(R.string.about_d), style = T.body, color = c.ink, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Brush.linearGradient(listOf(Color(0xFF5B2FC4), Color(0xFF2C4FC0), Color(0xFF0B6E93)))).padding(18.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Box(Modifier.size(54.dp).clip(CircleShape).background(Color.White.copy(alpha = .18f)), Alignment.Center) { Icon(Icons.Rounded.Person, null, Modifier.size(30.dp), Color.White) }
        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
            Text(stringResource(R.string.dev), style = T.small, color = Color.White.copy(alpha = .9f))
            Text(stringResource(R.string.dev_name), style = T.head, color = Color.White)
            Text(stringResource(R.string.dev_dua), style = T.small, color = Color.White, modifier = Modifier.padding(top = 5.dp))
            Text(stringResource(R.string.dev_ask), style = T.small, color = Color.White)
        }
    }
    Info(R.string.privacy, listOf(R.string.privacy_1, R.string.privacy_2))
    Info(R.string.sec_about, listOf(R.string.a_speed, R.string.a_drop, R.string.a_vpn))
    Info(R.string.licenses, listOf(R.string.licenses_d))
}

@Composable
private fun Info(title: Int, text: List<Int>) = Panel {
    Text(stringResource(title), style = T.head, color = C.ink)
    text.forEach { Text(stringResource(it), style = T.small, color = C.mute, modifier = Modifier.padding(top = 8.dp)) }
}
