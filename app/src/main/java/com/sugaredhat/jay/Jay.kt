package com.sugaredhat.jay

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/** Settings, stored in SharedPreferences. Defaults match the JAY server on the tailnet. */
class Prefs(ctx: Context) {
    private val sp: SharedPreferences = ctx.getSharedPreferences("jay", Context.MODE_PRIVATE)

    var host: String
        get() = sp.getString("host", DEFAULT_HOST)!!.trim()
        set(v) = sp.edit().putString("host", v.trim()).apply()
    var port: Int
        get() = sp.getInt("port", 1884)
        set(v) = sp.edit().putInt("port", v).apply()
    var user: String
        get() = sp.getString("user", "jay-agent")!!.trim()
        set(v) = sp.edit().putString("user", v.trim()).apply()
    var password: String
        get() = sp.getString("password", "")!!
        set(v) = sp.edit().putString("password", v).apply()
    var name: String
        get() = sp.getString("name", "tablet")!!.trim().lowercase(Locale.ROOT).ifEmpty { "tablet" }
        set(v) = sp.edit().putString("name", v.trim().lowercase(Locale.ROOT)).apply()
    var dashboardUrl: String
        get() = sp.getString("dashboard", DEFAULT_DASHBOARD)!!.trim()
        set(v) = sp.edit().putString("dashboard", v.trim()).apply()
    /** Images sent from a PC go straight onto the overlay (otherwise: a notification to tap). */
    var autoOpen: Boolean
        get() = sp.getBoolean("auto_open", true)
        set(v) = sp.edit().putBoolean("auto_open", v).apply()
    var lastUpdateCheck: Long
        get() = sp.getLong("last_update_check", 0L)
        set(v) = sp.edit().putLong("last_update_check", v).apply()

    val configured get() = host.isNotEmpty() && password.isNotEmpty()

    companion object {
        const val DEFAULT_HOST = "100.119.255.57"
        const val DEFAULT_DASHBOARD = "https://jay.tail4772b7.ts.net"
    }
}

/** Process-wide live state the service writes and the screens read. All listeners run on the main thread. */
object Jay {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val stamp = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile var connected = false; private set
    @Volatile var status = "Not started"; private set
    @Volatile var personaName = "Jay"; private set
    @Volatile var personaColor = Color.parseColor("#ff7a1a"); private set
    @Volatile var peers: Map<String, Boolean> = emptyMap(); private set
    /** The live MQTT link (null while disconnected / not configured). */
    @Volatile var link: MqttLink? = null
    /** Which floating overlays are open (for the quick-settings tiles and the home screen). */
    @Volatile var traceOn = false
    @Volatile var boardOn = false

    fun changed() = fire()

    private val logLines = ArrayDeque<String>()

    fun setConnection(up: Boolean, text: String) {
        val changed = up != connected || text != status
        connected = up; status = text
        if (changed) { log(text); fire() }
    }

    fun setPersona(name: String, color: Int) {
        personaName = name; personaColor = color; fire()
    }

    fun setPeer(name: String, online: Boolean) {
        peers = peers + (name to online); fire()
    }

    fun log(line: String) {
        synchronized(logLines) {
            logLines.addLast("${stamp.format(Date())}  $line")
            while (logLines.size > 200) logLines.removeFirst()
        }
        fire()
    }

    fun logText(): String = synchronized(logLines) { logLines.reversed().joinToString("\n") }

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private fun fire() = main.post { listeners.forEach { it() } }
}
