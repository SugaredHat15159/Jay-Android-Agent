package com.sugaredhat.jay

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView

/** JAY's dashboard in a WebView, with a thin status bar showing the MQTT link. */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var dot: View
    private lateinit var statusText: TextView
    private lateinit var errorBox: LinearLayout
    private lateinit var errorText: TextView
    private var pendingMic: PermissionRequest? = null
    private var loadedUrl = ""

    private val onState: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        setupWeb()
        askStartupPermissions()
        val p = Prefs(this)
        if (p.configured) JayService.start(this) else startActivity(Intent(this, SettingsActivity::class.java))
    }

    override fun onResume() {
        super.onResume()
        Jay.listen(onState)
        render()
        val url = Prefs(this).dashboardUrl
        if (url != loadedUrl) load(url)
        Updater.checkInBackground(this)
    }

    override fun onPause() {
        Jay.unlisten(onState)
        super.onPause()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    @Deprecated("Still the simplest way to step back through the dashboard's history")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    // ── UI ────────────────────────────────────────────────────────────────────
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(4), 0)
            setBackgroundColor(BAR)
        }
        dot = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL } }
        bar.addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(10) })
        statusText = TextView(this).apply { setTextColor(Color.parseColor("#c9ced8")); textSize = 13f; maxLines = 1 }
        bar.addView(statusText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bar.addView(barButton("▣") { traceMenu(it) })
        bar.addView(barButton("↻") { web.reload() })
        bar.addView(barButton("⚙") { startActivity(Intent(this, SettingsActivity::class.java)) })
        root.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)))

        val frame = FrameLayout(this)
        web = WebView(this).apply { setBackgroundColor(BG) }
        frame.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        errorBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(BG)
            visibility = View.GONE
        }
        errorText = TextView(this).apply {
            setTextColor(Color.parseColor("#c9ced8")); textSize = 16f; gravity = Gravity.CENTER
            setPadding(dp(32), 0, dp(32), dp(16))
        }
        errorBox.addView(errorText)
        errorBox.addView(Button(this).apply { text = "Try again"; setOnClickListener { web.reload() } })
        frame.addView(errorBox, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        root.addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        return root
    }

    /** Tracing overlay menu: clipboard image, gallery, last image, close. */
    private fun traceMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Trace: clipboard image")
        m.menu.add(0, 2, 1, "Trace: pick an image…")
        m.menu.add(0, 3, 2, "Trace: last image")
        m.menu.add(0, 4, 3, "Close overlay")
        m.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> startActivity(Intent(this, PickImageActivity::class.java)
                    .putExtra(PickImageActivity.EXTRA_MODE, PickImageActivity.MODE_CLIPBOARD))
                2 -> startActivity(Intent(this, PickImageActivity::class.java))
                3 -> JayService.overlay(this, JayService.OV_SHOW)
                4 -> JayService.overlay(this, JayService.OV_CLOSE)
            }
            true
        }
        m.show()
    }

    private fun barButton(label: String, onClick: (View) -> Unit) = TextView(this).apply {
        text = label
        textSize = 20f
        setTextColor(Color.parseColor("#c9ced8"))
        gravity = Gravity.CENTER
        setPadding(dp(14), 0, dp(14), 0)
        isClickable = true
        setOnClickListener { onClick(it) }
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT)
    }

    private fun render() {
        (dot.background as GradientDrawable).setColor(if (Jay.connected) Jay.personaColor else Color.parseColor("#5b616e"))
        val online = Jay.peers.filterValues { it }.keys.sorted()
        val peers = if (Jay.connected && online.isNotEmpty()) "   ·   also online: ${online.joinToString(", ")}" else ""
        statusText.text = "${Jay.status}$peers"
    }

    // ── WebView ───────────────────────────────────────────────────────────────
    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWeb() {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            setSupportZoom(false)
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val dash = Uri.parse(Prefs(this@MainActivity).dashboardUrl).host
                if (request.url.host == dash) return false
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, request.url)); true
                } catch (_: Exception) {
                    false
                }
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                errorBox.visibility = View.GONE
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                errorText.text = "Can't reach the JAY dashboard.\n\nIs Tailscale connected on this tablet?\n\n(${error.description})"
                errorBox.visibility = View.VISIBLE
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread { grantWebMic(request) }
            }
        }
    }

    private fun load(url: String) {
        loadedUrl = url
        web.loadUrl(url)
    }

    /** The dashboard's in-page mic asks for audio capture; grant it once Android has granted us the mic. */
    private fun grantWebMic(request: PermissionRequest) {
        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE !in request.resources) {
            request.deny(); return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
        } else {
            pendingMic = request
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        }
    }

    private fun askStartupPermissions() {
        val want = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) want += Manifest.permission.POST_NOTIFICATIONS
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            want += Manifest.permission.RECORD_AUDIO
        }
        if (want.isNotEmpty()) requestPermissions(want.toTypedArray(), REQ_START)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val req = pendingMic ?: return
        pendingMic = null
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            req.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
        } else {
            req.deny()
        }
    }

    companion object {
        private const val REQ_START = 1
        private const val REQ_MIC = 2
        private val BG = Color.parseColor("#0d0f14")
        private val BAR = Color.parseColor("#151821")
    }
}
