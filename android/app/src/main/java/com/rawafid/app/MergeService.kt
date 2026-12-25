package com.rawafid.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.PowerManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.rawafid.go.mobile.Mobile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** النفق: يوجه حركة الهاتف إلى المحرك. إذا مات التطبيق يزيل النظام النفق ويعود الإنترنت كالمعتاد. */
class MergeService : VpnService() {
    companion object { const val STOP = "stop"; private const val ID = 1; private const val MTU = 1500 }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running = false
    private var updates: kotlinx.coroutines.Job? = null
    private val ctx get() = localized(core.state.value.prefs.lang)

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == STOP) { shutdown(); return START_NOT_STICKY }
        // أي طريق آخر (الزر، البلاطة، Always-on، إعادة التشغيل) يعني البدء
        channels()
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED) else startForeground(ID, notification())
        if (!running && !establish()) { shutdown(); return START_NOT_STICKY }
        return START_STICKY
    }

    private fun establish(): Boolean {
        val b = Builder().setSession(ctx.getString(R.string.app_name)).setMtu(MTU)
            .addAddress("10.111.222.1", 24).addDnsServer(Mobile.virtualDNS()).addRoute(Mobile.virtualDNS(), 32)
            .setMetered(false) // يتبع حالة الشبكات الأساسية
            .setConfigureIntent(open())
            .addDisallowedApplication(packageName) // مقابس المحرك نفسها خارج النفق
        routesExcept(PRIVATE_NETS).forEach { (a, p) -> b.addRoute(ip(a), p) }
        val c = core
        c.underlying().takeIf { it.isNotEmpty() }?.let(b::setUnderlyingNetworks)
        val fd = try { b.establish() } catch (e: Exception) { Log.e("rawafid", "establish", e); null } ?: return false
        try { c.engine.startTun(fd.detachFd().toLong(), MTU.toLong()) } catch (e: Exception) { Log.e("rawafid", "tun", e); return false }
        running = true
        c.onTunnelLost = { scope.launch { rebuild() } }
        c.onNetworks = { setUnderlyingNetworks(c.underlying()) }
        c.onEvent = ::announce
        c.setMerging(true)
        startService(Intent(this, Keeper::class.java))
        val power = getSystemService(PowerManager::class.java)
        updates?.cancel()
        updates = scope.launch {
            var shown = ""
            c.state.map { s -> s.links.map { it.key to it.usable } to s.prefs.lang }.distinctUntilChanged().collectLatest {
                shown = ""
                while (true) {
                    val key = lines().toString()
                    if (key != shown && (power.isInteractive || shown.isEmpty())) { shown = key; nm().notify(ID, notification()) }
                    delay(3000)
                }
            }
        }
        MergeTile.refresh(this)
        return true
    }

    /** زال النفق دون أن نوقفه: نبنيه من جديد بدل أن يبقى الهاتف يظنه يعمل. */
    private fun rebuild() {
        if (!running) return
        running = false
        Log.w("rawafid", "tunnel lost, rebuilding")
        if (!establish()) shutdown()
    }

    private fun shutdown() {
        scope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
        core.onNetworks = null
        core.onTunnelLost = null
        core.onEvent = null
        if (running) core.engine.stopTun()
        running = false
        core.setMerging(false)
        stopService(Intent(this, Keeper::class.java))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        MergeTile.refresh(this)
    }

    /** المستخدم شغّل VPN آخر أو سحب الإذن. */
    override fun onRevoke() = shutdown()
    override fun onDestroy() { if (running) shutdown(); scope.cancel(); super.onDestroy() }

    private fun nm() = getSystemService(NotificationManager::class.java)
    private fun open() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun channels() {
        nm().createNotificationChannel(NotificationChannel("run", ctx.getString(R.string.ch_run), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        nm().createNotificationChannel(NotificationChannel("change", ctx.getString(R.string.ch_change), NotificationManager.IMPORTANCE_DEFAULT))
    }

    /** عنوان الإشعار ثم سطوره. */
    private fun lines(): List<String> {
        val l = core.state.value.links
        val on = l.filter { it.usable }
        val rx = l.sumOf { it.rxRate }; val tx = l.sumOf { it.txRate }
        val title = if (on.isEmpty()) ctx.getString(R.string.st_none) else "${Fmt.rate(rx + tx)} · " + ctx.resources.getQuantityString(R.plurals.lines_on, on.size, "${on.size}")
        return listOf(title, "↓ ${Fmt.rate(rx)}   ↑ ${Fmt.rate(tx)}") + l.map { x ->
            "${ctx.getString(kindName(x.key))}: " + if (x.usable) listOfNotNull(Fmt.rate(x.rxRate + x.txRate), grade(x)?.let { ctx.getString(gradeName(it)) }).joinToString(" · ") else ctx.getString(stateName(x))
        }
    }

    private fun notification(): Notification {
        val t = lines()
        val stop = PendingIntent.getService(this, 1, Intent(this, MergeService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "run").setSmallIcon(R.drawable.ic_stat).setContentIntent(open()).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setContentTitle(t[0]).setContentText(t[1]).setStyle(Notification.BigTextStyle().bigText(t.drop(1).joinToString("\n")))
            .addAction(Notification.Action.Builder(null, ctx.getString(R.string.stop), stop).build()).build()
    }

    private fun announce(e: Event) {
        if (!core.state.value.prefs.notifyChanges || e.kind == "up" || e.kind == "recovered") return
        nm().notify(e.key.hashCode(), Notification.Builder(this, "change").setSmallIcon(R.drawable.ic_stat).setContentIntent(open()).setAutoCancel(true)
            .setContentTitle(ctx.getString(eventText(e.kind), e.name.ifEmpty { ctx.getString(kindName(e.key)) }))
            .setContentText(ctx.getString(if (core.state.value.links.any { it.usable && it.key != e.key }) R.string.others_continue else R.string.no_other_line)).build())
    }
}

/**
 * يعيد الدمج إذا قُتلت العملية. START_STICKY لا يكفي لخدمة VPN: عند موت العملية تزول واجهة tun أولاً،
 * فيفك النظام ربطه بالخدمة ويسقطها من قائمة إعادة التشغيل. هذه خدمة عادية لا يمسها ذلك.
 */
class Keeper : android.app.Service() {
    override fun onBind(i: Intent?) = null
    /**
     * [MergeService] يشغّلنا والدمج عامل. فإن أُنشئنا وهو متوقف فقد أعادنا النظام بعد موت العملية.
     * نتصرف هنا لا في onStartCommand: Android 10 قد يوقف الخدمة «لخمول التطبيق» قبل أن يصلها.
     */
    override fun onCreate() {
        super.onCreate()
        val app = applicationContext
        fun recover() {
            if (app.core.state.value.merging || !app.core.store.wanted || VpnService.prepare(app) != null) return
            Log.w("rawafid", "process was killed, merging again")
            try { app.core.start(app) } catch (e: Exception) { Log.e("rawafid", "restart", e) }
        }
        recover()
        android.os.Handler(mainLooper).postDelayed(::recover, 3000)
    }
    override fun onStartCommand(i: Intent?, flags: Int, id: Int) = START_STICKY
}

class MergeTile : TileService() {
    companion object { fun refresh(c: Context) = requestListeningState(c, android.content.ComponentName(c, MergeTile::class.java)) }

    override fun onStartListening() {
        qsTile?.apply { state = if (core.state.value.merging) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE; label = localized(core.state.value.prefs.lang).getString(R.string.tile); updateTile() }
    }
    override fun onClick() {
        if (core.state.value.merging) core.stop(this)
        else if (VpnService.prepare(this) == null) core.start(this)
        else {
            val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 2, i, PendingIntent.FLAG_IMMUTABLE))
            else @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(i)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED && i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (c.core.state.value.prefs.startOnBoot && VpnService.prepare(c) == null) c.core.start(c)
    }
}
