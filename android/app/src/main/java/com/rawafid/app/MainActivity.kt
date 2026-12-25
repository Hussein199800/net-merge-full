package com.rawafid.app

import android.Manifest
import android.content.Context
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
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
import com.rawafid.app.ui.AppsScreen
import com.rawafid.app.ui.C
import com.rawafid.app.ui.HomeScreen
import com.rawafid.app.ui.LogScreen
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

    override fun attachBaseContext(base: Context) {
        shownLang = base.core.state.value.prefs.lang
        super.attachBaseContext(base.localized(shownLang))
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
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
        .map { AppItem(it.packageName, it.uid, it.loadLabel(packageManager).toString(), runCatching { it.loadIcon(packageManager).toBitmap(96, 96).asImageBitmap() }.getOrNull()) }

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
}

@Composable
fun Root(s: State, apps: List<AppItem>?, monthCell: Long, a: Actions, start: Int = 0) {
    var tab by rememberSaveable { mutableIntStateOf(start) }
    androidx.activity.compose.BackHandler(tab != 0) { tab = 0 }
    Column(Modifier.fillMaxSize().background(C.bg)) {
        Box(Modifier.weight(1f).statusBarsPadding().align(Alignment.CenterHorizontally).widthIn(max = 640.dp)) {
            Crossfade(tab, animationSpec = tween(180), label = "tab") { t -> when (t) { 0 -> HomeScreen(s, a); 1 -> AppsScreen(s, apps, a); 2 -> LogScreen(s); else -> SettingsScreen(s, monthCell, a) } }
        }
        NavigationBar(containerColor = C.card, tonalElevation = 0.dp) {
            listOf(Icons.Rounded.Home to R.string.tab_home, Icons.Rounded.Apps to R.string.tab_apps, Icons.Rounded.BarChart to R.string.tab_log, Icons.Rounded.Settings to R.string.tab_settings).forEachIndexed { i, (icon, t) ->
                NavigationBarItem(tab == i, { tab = i }, { Icon(icon, null) }, label = { Text(stringResource(t), style = T.label) },
                    colors = NavigationBarItemDefaults.colors(selectedIconColor = C.accent, selectedTextColor = C.accent, indicatorColor = C.accent.copy(alpha = .14f), unselectedIconColor = C.mute, unselectedTextColor = C.mute))
            }
        }
    }
}
