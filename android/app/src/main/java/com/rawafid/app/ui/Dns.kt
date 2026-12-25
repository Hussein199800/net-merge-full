package com.rawafid.app.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rawafid.app.DNS_PRESETS
import com.rawafid.app.Fmt
import com.rawafid.app.LinkState
import com.rawafid.app.R
import com.rawafid.app.State
import com.rawafid.app.dnsFrom

private val NAMES = mapOf("cloudflare" to (R.string.dns_cloudflare to R.string.dns_cloudflare_d), "google" to (R.string.dns_google to R.string.dns_google_d),
    "quad9" to (R.string.dns_quad9 to R.string.dns_quad9_d), "adguard" to (R.string.dns_adguard to R.string.dns_adguard_d), "family" to (R.string.dns_family to R.string.dns_family_d))

@Composable
fun dnsName(id: String) = if (id.isEmpty()) stringResource(R.string.dns_auto) else NAMES[id]?.let { stringResource(it.first) } ?: Fmt.iso(id)

@Composable
fun DnsSettings(s: State, a: Actions) {
    val p = s.prefs
    val ctx = LocalContext.current
    val online = s.links.any { it.state == LinkState.UP }
    LaunchedEffect(p.dnsEncrypted, online) { if (online) a.testDns() }
    @Composable fun ms(id: String) = if (id !in s.dnsTests) (if (s.dnsTesting) "…" else "") else s.dnsTests[id]?.let { Fmt.ms(it) } ?: stringResource(R.string.dns_fail)

    Text(stringResource(R.string.dns), style = T.title, color = C.ink)
    Text(stringResource(R.string.dns_info), style = T.body, color = C.mute)
    s.privateDns?.let { d ->
        Panel {
            Text(stringResource(R.string.dns_private, Fmt.iso(d)), style = T.small, color = C.warn)
            Spacer(Modifier.height(10.dp))
            Action(stringResource(R.string.open_settings), Modifier.fillMaxWidth(), filled = false) { runCatching { ctx.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) } }
        }
    }
    Panel(pad = false) {
        Choice(stringResource(R.string.dns_auto), stringResource(R.string.dns_auto_d), p.dns.isEmpty()) { a.edit { it.copy(dns = "") } }
        DNS_PRESETS.keys.forEach { id ->
            Hair()
            val (n, d) = NAMES.getValue(id)
            Choice(stringResource(n), stringResource(d), p.dns == id, ms(id)) { a.edit { it.copy(dns = id) } }
        }
        if (p.dns.isNotEmpty() && p.dns !in DNS_PRESETS) { Hair(); Choice(stringResource(R.string.dns_custom), Fmt.iso(p.dns), true, ms(p.dns)) {} }
    }
    Action(stringResource(if (s.dnsTesting) R.string.testing else R.string.retest), Modifier.fillMaxWidth(), filled = false, enabled = online && !s.dnsTesting) { a.testDns() }
    Panel(pad = false) { SwitchRow(stringResource(R.string.dns_enc), stringResource(R.string.dns_enc_d), p.dnsEncrypted) { v -> a.edit { it.copy(dnsEncrypted = v) } } }
    if (p.dns.isNotEmpty()) Text(stringResource(R.string.dns_note), style = T.small, color = C.mute, modifier = Modifier.padding(horizontal = 6.dp))

    var text by rememberSaveable { mutableStateOf("") }
    val bad = text.isNotBlank() && dnsFrom(text) == null
    Section(stringResource(R.string.dns_custom))
    Panel {
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.dns_hint), style = T.body) }, singleLine = true, shape = RoundedCornerShape(16.dp),
            isError = bad, supportingText = if (bad) ({ Text(stringResource(R.string.dns_bad), style = T.small) }) else null)
        Spacer(Modifier.height(10.dp))
        Action(stringResource(R.string.add), Modifier.fillMaxWidth(), enabled = dnsFrom(text) != null) { val t = text.trim(); a.edit { it.copy(dns = t) }; text = ""; a.testDns() }
    }
}
