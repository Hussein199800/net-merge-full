package com.rawafid.app

import android.content.Intent
import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AltRoute
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rawafid.app.ui.Actions
import com.rawafid.app.ui.AppItem
import com.rawafid.app.ui.C
import com.rawafid.app.ui.HomeScreen
import com.rawafid.app.ui.RoutingScreen
import com.rawafid.app.ui.StatsScreen
import com.rawafid.app.ui.glass
import com.rawafid.app.ui.RawafidTheme
import com.rawafid.app.ui.SettingsScreen
import com.rawafid.app.ui.T
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity(), Actions {
    private var shownLang = ""
    private val vpn = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) core.start(this) else Toast.makeText(this, getString(R.string.vpn_denied), Toast.LENGTH_LONG).show()
    }
    private val notif = registerForActivityResult(ActivityResultContracts.RequestPermission()) { askVpn() } // الدمج يعمل حتى دون إذن الإشعارات

    // نسخ الإعدادات إلى ملف يختاره المستخدم. لا يحوي كلمة مرور Wi-Fi ولا السجل
    private val save = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { u ->
        if (u != null) done(runCatching { contentResolver.openOutputStream(u, "wt")!!.use { it.write(core.state.value.prefs.toJson().toString(2).toByteArray()) } }.isSuccess, R.string.export_ok, R.string.export_bad)
    }
    private val load = registerForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) done(runCatching { contentResolver.openInputStream(u)!!.use { importPrefs(String(it.readNBytesCompat(1 shl 20)))!! }.let { p -> core.edit { p } } }.isSuccess, R.string.import_ok, R.string.import_bad)
    }
    private fun done(ok: Boolean, yes: Int, no: Int) = Toast.makeText(this, getString(if (ok) yes else no), Toast.LENGTH_LONG).show()
    override fun exportPrefs() = save.launch("netfusion-settings.json")
    override fun importPrefs() = load.launch(arrayOf("*/*"))

    override fun attachBaseContext(base: Context) {
        shownLang = base.core.state.value.prefs.lang
        super.attachBaseContext(base.localized(shownLang))
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        if (b == null) take(intent)
        setContent {
            val s by core.state.collectAsStateWithLifecycle()
            LaunchedEffect(s.prefs.lang) { if (s.prefs.lang != shownLang) recreate() }
            RawafidTheme(s.prefs.theme, s.prefs.accent, s.prefs.black) {
                val light = C.bg.red > .5f
                LaunchedEffect(light) { WindowCompat.getInsetsController(window, window.decorView).run { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light } }
                var apps by remember { mutableStateOf<List<AppItem>?>(null) }
                LaunchedEffect(Unit) { apps = withContext(Dispatchers.IO) { loadApps() } }
                Root(s, apps, core.monthCell(), this)
            }
        }
    }

    override fun onStart() { super.onStart(); core.setVisible(true) }
    override fun onStop() { super.onStop(); core.setVisible(false) }

    private fun loadApps(): List<AppItem> = packageManager.getInstalledApplications(0)
        .filter { it.packageName != packageName && packageManager.getLaunchIntentForPackage(it.packageName) != null }
        .map { AppItem(it.packageName, it.uid, it.loadLabel(packageManager).toString(), runCatching { it.loadIcon(packageManager).toBitmap(96, 96).asImageBitmap() }.getOrNull(), it.category == ApplicationInfo.CATEGORY_GAME) }

    override fun toggle() {
        if (core.state.value.merging) core.stop(this)
        else if (Build.VERSION.SDK_INT >= 33 && !getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()) notif.launch(Manifest.permission.POST_NOTIFICATIONS)
        else askVpn()
    }
    private fun askVpn() { VpnService.prepare(this)?.let(vpn::launch) ?: core.start(this) }
    override fun edit(f: (Prefs) -> Prefs) = core.edit(f)
    override fun speedTest(key: String) = core.speedTest(key)
    override fun testDns() = core.testDns()
    override fun connectSecond(ssid: String, pass: String?, wpa3: Boolean) = core.connectSecond(ssid, pass, wpa3)
    override fun disconnectSecond() = core.disconnectSecond()

    // ---- VPN ----
    private val vpnFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) readVpn(u) }
    override fun pickVpnFile() = vpnFile.launch(arrayOf("*/*"))
    private fun readVpn(u: android.net.Uri) {
        val name = runCatching { contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: ""
        runCatching { contentResolver.openInputStream(u)!!.use { String(it.readNBytesCompat(1 shl 18)) } }
            .onSuccess { core.draftVpn(it, name.substringBeforeLast('.')) }.onFailure { done(false, 0, R.string.vpn_e_read) }
    }
    override fun draftVpn(text: String?) = core.draftVpn(text)
    override fun checkVpn(text: String) = runCatching { core.checkVpn(text) }
    override fun addVpn(text: String, name: String) { runCatching { core.addVpn(text, name) } }
    override fun removeVpn(id: String) = core.removeVpn(id)
    override fun testVpn(id: String) = core.testVpn(id)

    override fun checkWifi(live: Boolean) = core.checkWifi(live)
    override fun shareWifiReport() {
        runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, core.wifiReport()), null)) }
    }

    override fun addTile(vpn: Boolean) {
        if (Build.VERSION.SDK_INT < 33) { Toast.makeText(this, getString(R.string.tile_how), Toast.LENGTH_LONG).show(); return }
        getSystemService(android.app.StatusBarManager::class.java)?.requestAddTileService(android.content.ComponentName(this, if (vpn) VpnTile::class.java else MergeTile::class.java),
            getString(if (vpn) R.string.tile_vpn else R.string.tile), android.graphics.drawable.Icon.createWithResource(this, if (vpn) R.drawable.ic_vpn else R.drawable.ic_stat), mainExecutor) { r ->
            if (r == android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) Toast.makeText(this, getString(R.string.tile_there), Toast.LENGTH_LONG).show()
        }
    }
    override fun addWidget() {
        val m = getSystemService(android.appwidget.AppWidgetManager::class.java)
        if (m?.isRequestPinAppWidgetSupported != true || !m.requestPinAppWidget(android.content.ComponentName(this, MergeWidget::class.java), null, null)) Toast.makeText(this, getString(R.string.widget_how), Toast.LENGTH_LONG).show()
    }

    /** رابط ss:// أو ملف ‎.ovpn فُتح بالتطبيق: نعرضه للتأكيد ولا نضيفه وحدنا. */
    private fun take(i: Intent?) {
        val u = i?.data ?: return
        if (i.action != Intent.ACTION_VIEW) return
        i.data = null
        if (u.scheme.equals("ss", true)) core.draftVpn(u.toString()) else if (u.scheme == "content") readVpn(u)
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); take(intent) }
}

@Composable
fun Root(s: State, apps: List<AppItem>?, monthCell: Long, a: Actions, start: Int = 0) {
    var tab by rememberSaveable { mutableIntStateOf(start) }
    androidx.activity.compose.BackHandler(tab != 0) { tab = 0 }
    val c = C
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(c.top, c.bg, c.bg)))) {
        Box(Modifier.fillMaxSize().statusBarsPadding().align(Alignment.TopCenter).widthIn(max = 640.dp)) {
            Crossfade(tab, animationSpec = tween(180), label = "tab") { t ->
                when (t) { 0 -> HomeScreen(s, a); 1 -> RoutingScreen(s, apps, a); 2 -> StatsScreen(s, monthCell); else -> SettingsScreen(s, monthCell, a) }
            }
        }
        if (s.vpnDraft != null) com.rawafid.app.ui.Sheet({ a.draftVpn(null) }) { com.rawafid.app.ui.VpnAdd(s.vpnDraft, a) }
        // شريط عائم؛ يخفت المحتوى تحته كي تبقى أسماؤه مقروءة
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, c.bg.copy(alpha = .92f), c.bg))).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 10.dp), Alignment.Center) {
            Row(Modifier.widthIn(max = 460.dp).fillMaxWidth().glass(30).padding(5.dp)) {
                listOf(Icons.Rounded.Home to R.string.tab_home, Icons.AutoMirrored.Rounded.AltRoute to R.string.tab_route, Icons.Rounded.BarChart to R.string.tab_stats, Icons.Rounded.Settings to R.string.tab_settings).forEachIndexed { i, (icon, t) ->
                    val on = tab == i
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(25.dp)).background(if (on) c.accent.copy(alpha = .16f) else Color.Transparent)
                        .selectable(on, role = Role.Tab) { tab = i }.padding(vertical = 7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(icon, null, tint = if (on) c.accent else c.mute)
                        Text(stringResource(t), style = T.label, color = if (on) c.accent else c.mute, maxLines = 1)
                    }
                }
            }
        }
    }
}

private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val o = java.io.ByteArrayOutputStream()
    val b = ByteArray(8192)
    while (o.size() < max) { val n = read(b); if (n < 0) break; o.write(b, 0, n) }
    return o.toByteArray()
}
