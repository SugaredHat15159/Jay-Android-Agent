package com.sugaredhat.jay

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Foreground service that keeps the tablet on JAY's MQTT bus: connection, 30 s presence
 * heartbeat, and the actions PCs/JAY send to pc/command/<name>.
 */
class JayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var link: MqttLink? = null
    private var linkJob: Job? = null
    @Volatile private var screenOffSince = 0L
    private val trace by lazy { TraceOverlay(this) }
    private val board by lazy { BoardOverlay(this) }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> screenOffSince = System.currentTimeMillis()
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> screenOffSince = 0L
            }
            // Tell the dashboard right away instead of waiting for the next heartbeat.
            scope.launch { heartbeat() }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        goForeground("Starting…")
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT)
        }
        registerReceiver(screenReceiver, f)
        Jay.listen(statusListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground(Jay.status)
        if (intent?.action == ACTION_OVERLAY) {
            val res = when (intent!!.getStringExtra(EXTRA_OP)) {
                OV_SHOW -> trace.showLast()
                OV_SHOW_NEW -> trace.show(TraceOverlay.currentFile(this), remember = true)
                OV_TOGGLE -> when {
                    trace.isShowing -> { trace.close(); "closed" }
                    TraceOverlay.currentFile(this).exists() -> trace.showLast()
                    else -> {
                        startActivity(Intent(this, PickImageActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        "pick an image"
                    }
                }
                OV_CLOSE -> { trace.close(); "closed" }
                OV_BOARD -> board.open()
                OV_BOARD_TOGGLE -> board.toggle()
                OV_CLOSE_ALL -> { trace.close(); board.close(); "all closed" }
                else -> "?"
            }
            Jay.log("Overlay: $res")
        }
        if (intent?.action == ACTION_RESTART || linkJob?.isActive != true) restartLink()
        return START_STICKY
    }

    override fun onDestroy() {
        Jay.unlisten(statusListener)
        trace.close()
        board.close()
        Jay.link = null
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) { }
        val l = link
        link = null
        Thread { l?.stop() }.start()
        scope.cancel()
        super.onDestroy()
    }

    private fun restartLink() {
        val old = link
        linkJob?.cancel()
        link = null
        val p = Prefs(this)
        if (!p.configured) {
            Jay.setConnection(false, "Open settings and enter the broker password")
            scope.launch { old?.stop() }
            return
        }
        linkJob = scope.launch {
            old?.stop()
            val l = MqttLink(p.host, p.port, p.user, p.password, p.name) { cmd ->
                scope.launch(Dispatchers.Main) { handleCommand(cmd) }
            }
            link = l
            Jay.link = l
            l.connectBlocking()
            while (isActive) {
                heartbeat()
                delay(30_000)
            }
        }
    }

    // ── presence ──────────────────────────────────────────────────────────────
    private fun heartbeat() {
        val l = link ?: return
        if (!l.isUp) return
        val pm = getSystemService(PowerManager::class.java)!!
        val active = pm.isInteractive && screenOffSince == 0L
        val off = screenOffSince
        val idle = if (active || off == 0L) 0L else (System.currentTimeMillis() - off) / 1000
        val info = JSONObject()
            .put("version", BuildConfig.VERSION_NAME)
            .put("host", deviceName())
            .put("platform", "android")
            .put("idle_s", idle)
            .put("active", active)
            .put("dnd", dnd())
        battery()?.let { (pct, charging) -> info.put("battery", pct).put("charging", charging) }
        l.presence(info)
    }

    private fun deviceName(): String =
        Settings.Global.getString(contentResolver, "device_name")?.takeIf { it.isNotBlank() } ?: Build.MODEL

    private fun dnd(): Boolean = getSystemService(NotificationManager::class.java)!!
        .currentInterruptionFilter.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN }

    private fun battery(): Pair<Int, Boolean>? {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return null
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        return (level * 100 / scale) to charging
    }

    // ── commands from pc/command/<name> ───────────────────────────────────────
    private fun handleCommand(a: JSONObject) {
        val act = a.optString("action").lowercase()
        val from = a.optString("from").ifEmpty { "JAY" }
        val id = a.optString("id")
        val res: Pair<Boolean, String> = try {
            when (act) {
                "open_url" -> openUrl(a.optString("url"))
                "clipboard_set" -> clipboardIn(a, from)
                "overlay_clipboard", "overlay_toggle" ->
                    if (act == "overlay_toggle" && trace.isShowing) { trace.close(); true to "overlay closed" }
                    else if (TraceOverlay.currentFile(this).exists()) true to trace.showLast()
                    else false to "Android doesn't let JAY read the tablet's clipboard in the background — share the image to \"JAY overlay\" instead"
                "overlay_image", "overlay_file" -> overlayFromUrl(a.optString("url").ifEmpty { a.optString("path") })
                "overlay_opacity" -> {
                    val v = a.optDouble("value", a.optDouble("opacity", 50.0)).toFloat()
                    trace.setOpacity(if (v > 1f) v / 100f else v)
                    true to "opacity ${(trace.opacity * 100).toInt()}%"
                }
                "overlay_lock" -> {
                    if (!trace.isShowing) false to "no overlay open"
                    else {
                        val l = a.opt("locked")
                        trace.setLocked(if (l == null || l == "toggle") !trace.locked else (l == true || l.toString().lowercase() in setOf("true", "1", "yes", "on")))
                        true to (if (trace.locked) "locked" else "unlocked")
                    }
                }
                "overlay_close" -> {
                    when (a.optString("which", "all").lowercase()) {
                        "whiteboard", "board" -> board.close()
                        "image", "overlay" -> trace.close()
                        else -> { trace.close(); board.close() }
                    }
                    true to "closed"
                }
                "whiteboard" -> true to board.open()
                "show_text" -> {
                    notifyText(a.optString("title").ifEmpty { "JAY" }, a.optString("text"))
                    true to "shown"
                }
                "system" -> system(a.optString("op").lowercase())
                "say" -> false to "The tablet can't run that yet"
                else -> false to "'$act' isn't supported on the tablet yet"
            }
        } catch (e: Exception) {
            false to "failed: ${e.message}"
        }
        Jay.log("${act.ifEmpty { "?" }} from $from → ${res.second}")
        if (id.isNotEmpty()) scope.launch { link?.result(id, res.first, res.second) }
    }

    private fun openUrl(url: String): Pair<Boolean, String> {
        if (url.isBlank()) return false to "no url"
        val u = if (url.contains("://")) url else "https://$url"
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true to "opened $u"
    }

    private fun clipboardIn(a: JSONObject, from: String): Pair<Boolean, String> {
        val img = a.optString("image")
        if (img.isNotEmpty()) {
            scope.launch {
                val f = TraceOverlay.currentFile(this@JayService)
                val bytes = Base64.decode(img, Base64.DEFAULT)
                File(f.parentFile, "incoming.tmp").apply { writeBytes(bytes); renameTo(f) }
                withContext(Dispatchers.Main) {
                    val res = if (Prefs(this@JayService).autoOpen) trace.show(f) else {
                        ImageStore.add(this@JayService, f)
                        notifyText("Image from $from", "Tap to put it on the tracing overlay.", overlayIntent(OV_SHOW, 3))
                        "saved — tap the notification to trace it"
                    }
                    Jay.log("Image from $from (${bytes.size / 1024} KB) → $res")
                }
            }
            return true to "sent to the tablet"
        }
        val text = a.optString("text")
        if (text.isEmpty()) return false to "nothing to paste"
        getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(ClipData.newPlainText("JAY", text))
        notifyText("Clipboard from $from", text.take(200))
        return true to "copied ${text.length} chars"
    }

    /** overlay_image {url}: download, then show. A PC file path means nothing here. */
    private fun overlayFromUrl(src: String): Pair<Boolean, String> {
        if (!src.startsWith("http://") && !src.startsWith("https://")) {
            return false to "send an image or a link — the tablet can't open a PC file path"
        }
        scope.launch {
            val res = try {
                val c = (URL(src).openConnection() as HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 30_000 }
                val f = TraceOverlay.currentFile(this@JayService)
                val tmp = File(f.parentFile, "incoming.tmp")
                try {
                    if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
                    c.inputStream.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
                } finally { c.disconnect() }
                tmp.renameTo(f)
                withContext(Dispatchers.Main) { trace.show(f) }
            } catch (e: Exception) {
                "couldn't load it: ${e.message}"
            }
            Jay.log("Overlay from link → $res")
        }
        return true to "loading image"
    }

    private fun system(op: String): Pair<Boolean, String> = when (op) {
        "battery" -> battery()?.let { (p, c) -> true to "The tablet is at $p%${if (c) " and charging" else ""}." }
            ?: (false to "no battery info")
        else -> false to "'$op' isn't supported on the tablet yet"
    }

    // ── notifications ─────────────────────────────────────────────────────────
    private val statusListener: () -> Unit = { goForeground(Jay.status) }

    private fun goForeground(text: String) {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val icon = Icon.createWithResource(this, R.drawable.ic_stat_jay)
        val n = Notification.Builder(this, JayApp.CH_STATUS)
            .setSmallIcon(R.drawable.ic_stat_jay)
            .setContentTitle(if (Jay.connected) "JAY · ${Prefs(this).name}" else "JAY · offline")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(icon, "Trace", overlayIntent(OV_TOGGLE, 10)).build())
            .addAction(Notification.Action.Builder(icon, "Whiteboard", overlayIntent(OV_BOARD_TOGGLE, 11)).build())
            .addAction(Notification.Action.Builder(icon, "Close overlays", overlayIntent(OV_CLOSE_ALL, 12)).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_STATUS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_STATUS, n)
        }
    }

    private var nextNotif = 100
    private fun overlayIntent(op: String, req: Int): PendingIntent = PendingIntent.getForegroundService(
        this, req, Intent(this, JayService::class.java).setAction(ACTION_OVERLAY).putExtra(EXTRA_OP, op),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun notifyText(title: String, text: String, tap: PendingIntent? = null) {
        val open = tap ?: PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(this, JayApp.CH_EVENTS)
            .setSmallIcon(R.drawable.ic_stat_jay)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            getSystemService(NotificationManager::class.java)!!.notify(nextNotif++, n)
        } catch (_: SecurityException) {
        }
    }

    companion object {
        const val NOTIF_STATUS = 1
        const val ACTION_RESTART = "com.sugaredhat.jay.RESTART"
        const val ACTION_OVERLAY = "com.sugaredhat.jay.OVERLAY"
        const val EXTRA_OP = "op"
        const val OV_SHOW = "show"
        const val OV_SHOW_NEW = "show_new"
        const val OV_TOGGLE = "toggle"
        const val OV_CLOSE = "close"
        const val OV_BOARD = "board"
        const val OV_BOARD_TOGGLE = "board_toggle"
        const val OV_CLOSE_ALL = "close_all"

        fun overlay(ctx: Context, op: String) {
            ctx.startForegroundService(Intent(ctx, JayService::class.java).setAction(ACTION_OVERLAY).putExtra(EXTRA_OP, op))
        }

        fun start(ctx: Context, restart: Boolean = false) {
            val i = Intent(ctx, JayService::class.java)
            if (restart) i.action = ACTION_RESTART
            ctx.startForegroundService(i)
        }
    }
}
