package com.sugaredhat.jay

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** Broker + device settings, permission shortcuts, updates, and a live activity log. */
class SettingsActivity : Activity() {
    private lateinit var host: EditText
    private lateinit var port: EditText
    private lateinit var user: EditText
    private lateinit var password: EditText
    private lateinit var name: EditText
    private lateinit var dashboard: EditText
    private lateinit var status: TextView
    private lateinit var permsText: TextView
    private lateinit var logView: TextView

    private val onState: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = Prefs(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(32))
        }
        col.addView(title("JAY on this tablet  ·  v${BuildConfig.VERSION_NAME}"))
        status = text("").also { col.addView(it) }

        col.addView(header("Connection"))
        host = field(col, "Broker host (JAY server's Tailscale IP)", p.host)
        port = field(col, "Broker port", p.port.toString(), InputType.TYPE_CLASS_NUMBER)
        user = field(col, "Broker user", p.user)
        password = field(col, "Broker password (same as the PC app)", p.password,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        name = field(col, "Device name (\"…on the tablet\")", p.name)
        dashboard = field(col, "Dashboard URL", p.dashboardUrl, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        col.addView(button("Save and connect") { save() })

        col.addView(header("Overlay"))
        col.addView(Switch(this).apply {
            text = "Put images sent from a PC straight onto the overlay"
            setTextColor(Color.parseColor("#c9ced8"))
            isChecked = p.autoOpen
            setOnCheckedChangeListener { _, on -> Prefs(this@SettingsActivity).autoOpen = on }
            setPadding(0, dp(8), 0, dp(8))
        })

        col.addView(header("Permissions"))
        permsText = text("").also { col.addView(it) }
        col.addView(button("Allow drawing over other apps (tracing overlay)") {
            open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        col.addView(button("Keep running in the background (battery)") { askBatteryExemption() })
        col.addView(button("Allow installing updates") {
            open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        })

        col.addView(header("Updates"))
        col.addView(button("Check for updates") { Updater.checkNow(this) })

        col.addView(header("Activity"))
        logView = text("").apply { typeface = Typeface.MONOSPACE; textSize = 12f }
        col.addView(logView)

        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        Jay.listen(onState)
        render()
    }

    override fun onPause() {
        Jay.unlisten(onState)
        super.onPause()
    }

    private fun save() {
        val p = Prefs(this)
        p.host = host.text.toString()
        p.port = port.text.toString().toIntOrNull() ?: 1884
        p.user = user.text.toString()
        p.password = password.text.toString()
        p.name = name.text.toString()
        p.dashboardUrl = dashboard.text.toString().ifBlank { Prefs.DEFAULT_DASHBOARD }
        name.setText(p.name)
        JayService.start(this, restart = true)
        Toast.makeText(this, "Saved — connecting as '${p.name}'", Toast.LENGTH_SHORT).show()
    }

    @SuppressLint("BatteryLife")
    private fun askBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)!!
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Already allowed", Toast.LENGTH_SHORT).show(); return
        }
        open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }

    private fun render() {
        status.text = (if (Jay.connected) "● " else "○ ") + Jay.status
        status.setTextColor(if (Jay.connected) Jay.personaColor else Color.parseColor("#9aa1ad"))
        val pm = getSystemService(PowerManager::class.java)!!
        fun mark(ok: Boolean) = if (ok) "✓" else "✗"
        permsText.text = listOf(
            "${mark(Settings.canDrawOverlays(this))} Draw over other apps",
            "${mark(pm.isIgnoringBatteryOptimizations(packageName))} Unrestricted battery",
            "${mark(packageManager.canRequestPackageInstalls())} Install updates",
        ).joinToString("\n")
        logView.text = Jay.logText().ifEmpty { "(nothing yet)" }
    }

    private fun open(i: Intent) {
        try { startActivity(i) } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    // ── tiny view helpers ─────────────────────────────────────────────────────
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun title(s: String) = TextView(this).apply {
        text = s; textSize = 22f; setTextColor(Color.WHITE); setPadding(0, 0, 0, dp(6))
    }

    private fun header(s: String) = TextView(this).apply {
        text = s.uppercase(); textSize = 12f; letterSpacing = 0.1f
        setTextColor(Color.parseColor("#ff7a1a")); setPadding(0, dp(24), 0, dp(6))
    }

    private fun text(s: String) = TextView(this).apply {
        text = s; textSize = 14f; setTextColor(Color.parseColor("#c9ced8")); setTextIsSelectable(true)
    }

    private fun field(parent: LinearLayout, label: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT): EditText {
        parent.addView(TextView(this).apply {
            text = label; textSize = 12f; setTextColor(Color.parseColor("#9aa1ad")); setPadding(0, dp(10), 0, 0)
        })
        return EditText(this).apply {
            setSingleLine(true); setText(value); inputType = type
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }.also { parent.addView(it) }
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    }
}
