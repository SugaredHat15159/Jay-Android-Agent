package com.sugaredhat.jay

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** Tablet home: a side rail with Home, Dashboard, Trace, Boards and Settings. */
class MainActivity : Activity() {
    private lateinit var content: FrameLayout
    private lateinit var railDot: View
    private val railItems = LinkedHashMap<String, LinearLayout>()
    private lateinit var traceEmpty: TextView
    private lateinit var boardsEmpty: TextView
    private var page = PAGE_HOME
    private val pages = HashMap<String, View>()

    // home widgets that refresh on state changes
    private lateinit var homeOrb: View
    private lateinit var homeStatus: TextView
    private lateinit var homePcs: LinearLayout
    private lateinit var homeRecentImages: LinearLayout
    private lateinit var homeRecentBoards: LinearLayout
    private lateinit var homeOverlayState: TextView

    // dashboard
    private lateinit var web: WebView
    private lateinit var errorBox: LinearLayout
    private lateinit var errorText: TextView
    private var pendingMic: PermissionRequest? = null
    private var loadedUrl = ""

    private var imageAdapter: FileGridAdapter? = null
    private var boardAdapter: FileGridAdapter? = null

    private val onState: () -> Unit = { renderState() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildShell())
        askStartupPermissions()
        Updater.announceIfUpdated(this)
        val p = Prefs(this)
        if (p.configured) JayService.start(this) else startActivity(Intent(this, SettingsActivity::class.java))
        show(savedInstanceState?.getString("page") ?: getSharedPreferences("ui", MODE_PRIVATE).getString("page", PAGE_HOME)!!)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("page", page)
    }

    override fun onResume() {
        super.onResume()
        Jay.listen(onState)
        renderState()
        refreshLists()
        if (page == PAGE_DASH) loadDashboardIfNeeded()
        Updater.checkInBackground(this)
    }

    override fun onPause() {
        Jay.unlisten(onState)
        super.onPause()
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    @Deprecated("Still the simplest way to step back through pages")
    override fun onBackPressed() {
        when {
            page == PAGE_DASH && ::web.isInitialized && web.canGoBack() -> web.goBack()
            page != PAGE_HOME -> show(PAGE_HOME)
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    // ── shell: rail + content ─────────────────────────────────────────────────
    private fun buildShell(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Ui.BG) }
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Ui.BAR)
            setPadding(0, dp(18), 0, dp(12))
        }
        railDot = View(this).apply { background = Ui.oval(Ui.OFF) }
        rail.addView(railDot, LinearLayout.LayoutParams(dp(22), dp(22)).apply { bottomMargin = dp(18) })
        rail.addView(railItem(PAGE_HOME, R.drawable.ic_nav_home, "Home"))
        rail.addView(railItem(PAGE_DASH, R.drawable.ic_nav_dashboard, "Dashboard"))
        rail.addView(railItem(PAGE_TRACE, R.drawable.ic_tile_trace, "Trace"))
        rail.addView(railItem(PAGE_BOARDS, R.drawable.ic_tile_board, "Boards"))
        rail.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        rail.addView(railItem(null, R.drawable.ic_nav_settings, "Settings") { startActivity(Intent(this, SettingsActivity::class.java)) })
        root.addView(rail, LinearLayout.LayoutParams(dp(92), MATCH_PARENT))
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        return root
    }

    private fun railItem(id: String?, icon: Int, label: String, onClick: (() -> Unit)? = null) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(0, dp(10), 0, dp(10))
        isClickable = true
        setOnClickListener { if (onClick != null) onClick() else show(id!!) }
        addView(ImageView(this@MainActivity).apply {
            setImageResource(icon); setColorFilter(Ui.SUB)
        }, LinearLayout.LayoutParams(dp(26), dp(26)))
        addView(TextView(this@MainActivity).apply {
            text = label; textSize = 12f; setTextColor(Ui.SUB); gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0)
        })
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            setMargins(dp(8), 0, dp(8), dp(6))
        }
        if (id != null) railItems[id] = this
    }

    private fun styleRail(item: LinearLayout, on: Boolean) {
        val tint = if (on) Color.WHITE else Ui.SUB
        (item.getChildAt(0) as ImageView).setColorFilter(if (on) Jay.personaColor else tint)
        (item.getChildAt(1) as TextView).setTextColor(tint)
        item.background = if (on) Ui.rounded(Ui.CHIP, dp(14).toFloat()) else null
    }

    private fun show(id: String) {
        page = id
        getSharedPreferences("ui", MODE_PRIVATE).edit().putString("page", id).apply()
        for ((k, v) in railItems) styleRail(v, k == id)
        val view = pages.getOrPut(id) {
            when (id) {
                PAGE_DASH -> dashboardPage()
                PAGE_TRACE -> tracePage()
                PAGE_BOARDS -> boardsPage()
                else -> homePage()
            }
        }
        content.removeAllViews()
        (view.parent as? ViewGroup)?.removeView(view)
        content.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (id == PAGE_DASH) loadDashboardIfNeeded()
        renderState()
        refreshLists()
    }

    // ── Home ──────────────────────────────────────────────────────────────────
    private fun homePage(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(28), dp(24), dp(28), dp(32)) }

        val head = Ui.row(this)
        homeOrb = View(this).apply { background = Ui.oval(Ui.OFF) }
        head.addView(homeOrb, LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(18) })
        val headText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        headText.addView(Ui.title(this, "JAY on this tablet", 26f))
        homeStatus = Ui.text(this, "", 14f, Ui.SUB)
        headText.addView(homeStatus)
        head.addView(headText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        col.addView(head)

        col.addView(Ui.section(this, "Trace overlay"))
        homeOverlayState = Ui.text(this, "", 13f, Ui.SUB)
        col.addView(homeOverlayState)
        col.addView(scrollRow(
            Ui.action(this, "📋", "Clipboard image") { traceClipboard() },
            Ui.action(this, "🖼", "Pick an image") { startActivity(Intent(this, PickImageActivity::class.java)) },
            Ui.action(this, "↺", "Last image") { JayService.overlay(this, JayService.OV_SHOW) },
            Ui.action(this, "✕", "Close overlays") { JayService.overlay(this, JayService.OV_CLOSE_ALL) },
        ))
        homeRecentImages = Ui.row(this)
        col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(homeRecentImages) })

        col.addView(Ui.section(this, "Whiteboard"))
        col.addView(scrollRow(
            Ui.action(this, "✎", "New board") { startActivity(Intent(this, WhiteboardActivity::class.java)) },
            Ui.action(this, "✍", "Draw over screen") { JayService.overlay(this, JayService.OV_BOARD) },
            Ui.action(this, "▦", "All boards") { show(PAGE_BOARDS) },
        ))
        homeRecentBoards = Ui.row(this)
        col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(homeRecentBoards) })

        col.addView(Ui.section(this, "Send to a PC"))
        col.addView(Ui.text(this, "Puts the tablet's clipboard (text or image) on that PC's clipboard.", 13f, Ui.SUB))
        homePcs = Ui.row(this)
        col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(homePcs) })

        col.addView(Ui.section(this, "Tips"))
        col.addView(Ui.text(this,
            "• Share any image → \"JAY overlay\" to trace it.\n" +
                "• Swipe down twice → edit tiles → add \"Trace\" and \"Whiteboard\" for one-tap access.\n" +
                "• The JAY notification has Trace / Whiteboard / Close buttons.\n" +
                "• On a PC: \"send my clipboard to the tablet\".", 13f, Ui.SUB))
        return ScrollView(this).apply { addView(col) }
    }

    private fun scrollRow(vararg views: View) = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(Ui.row(this@MainActivity).apply { views.forEach { addView(it) } })
    }

    private fun paperColor(p: Int) = if (p == DrawView.BG_DARK) Color.parseColor("#1a1d24") else Color.parseColor("#fbfbf8")

    // ── Dashboard ─────────────────────────────────────────────────────────────
    @SuppressLint("SetJavaScriptEnabled")
    private fun dashboardPage(): View {
        val frame = FrameLayout(this)
        web = WebView(this).apply { setBackgroundColor(Ui.BG) }
        frame.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        errorBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(Ui.BG); visibility = View.GONE
        }
        errorText = Ui.text(this, "", 16f).apply { gravity = Gravity.CENTER; setPadding(dp(32), 0, dp(32), dp(16)) }
        errorBox.addView(errorText)
        errorBox.addView(Button(this).apply { text = "Try again"; setOnClickListener { web.reload() } })
        frame.addView(errorBox, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        frame.addView(Ui.chip(this, "↻") { web.reload() }.apply { alpha = 0.8f },
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(16), dp(16)) })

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
                return try { startActivity(Intent(Intent.ACTION_VIEW, request.url)); true } catch (_: Exception) { false }
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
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
        return frame
    }

    private fun loadDashboardIfNeeded() {
        if (!::web.isInitialized) return
        val url = Prefs(this).dashboardUrl
        if (url != loadedUrl) { loadedUrl = url; web.loadUrl(url) }
    }

    private fun grantWebMic(request: PermissionRequest) {
        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE !in request.resources) { request.deny(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
        } else {
            pendingMic = request
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        }
    }

    // ── Trace ─────────────────────────────────────────────────────────────────
    private fun tracePage(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(28), dp(24), dp(28), 0) }
        col.addView(Ui.title(this, "Tracing overlay", 26f))
        col.addView(Ui.text(this,
            "A see-through image over any app. Tap the floating ▣ button for opacity, Lock (touches and the S Pen go to " +
                "the app underneath), Fit and Flip. Long-press it to lock/unlock. Unlocked: drag, pinch, double-tap to fit.",
            13f, Ui.SUB))
        col.addView(scrollRow(
            Ui.chip(this, "📋 Clipboard image") { traceClipboard() },
            Ui.chip(this, "🖼 Pick an image") { startActivity(Intent(this, PickImageActivity::class.java)) },
            Ui.chip(this, "↺ Last image") { JayService.overlay(this, JayService.OV_SHOW) },
            Ui.chip(this, "✕ Close") { JayService.overlay(this, JayService.OV_CLOSE) },
        ))
        col.addView(Ui.section(this, "Recent images — tap to trace, long-press to delete"))
        traceEmpty = Ui.text(this, "Nothing yet. Images you put on the overlay (from a PC, the share menu or the buttons above) show up here.", 14f, Ui.SUB)
            .apply { setPadding(0, dp(12), 0, 0) }
        col.addView(traceEmpty)
        val adapter = FileGridAdapter(null)
        imageAdapter = adapter
        col.addView(grid(adapter, { f -> traceFile(f) }, { f, _ -> confirmDelete { f.delete(); refreshLists() } }),
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        return col
    }

    // ── Boards ────────────────────────────────────────────────────────────────
    private fun boardsPage(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(28), dp(24), dp(28), 0) }
        col.addView(Ui.title(this, "Whiteboards", 26f))
        col.addView(Ui.text(this,
            "Draw with the S Pen (pressure-sensitive). The pen's side button erases. \"Pen only\" ignores your palm. " +
                "\"Draw over screen\" puts a see-through board on top of any app.", 13f, Ui.SUB))
        col.addView(scrollRow(
            Ui.chip(this, "✎ New board") { startActivity(Intent(this, WhiteboardActivity::class.java)) },
            Ui.chip(this, "✍ Draw over screen") { JayService.overlay(this, JayService.OV_BOARD) },
        ))
        col.addView(Ui.section(this, "Saved boards — tap to open, long-press for more"))
        boardsEmpty = Ui.text(this, "No boards yet. Start one with \"New board\" — it saves itself.", 14f, Ui.SUB)
            .apply { setPadding(0, dp(12), 0, 0) }
        col.addView(boardsEmpty)
        val adapter = FileGridAdapter { f -> BoardStore.paper(this, BoardStore.idOf(f)) }
        boardAdapter = adapter
        col.addView(grid(adapter, { f -> openBoard(f) }, { f, v -> boardMenu(f, v) }),
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        return col
    }

    private fun grid(adapter: FileGridAdapter, onTap: (File) -> Unit, onLong: (File, View) -> Unit) = GridView(this).apply {
        numColumns = GridView.AUTO_FIT
        columnWidth = dp(190)
        stretchMode = GridView.STRETCH_COLUMN_WIDTH
        horizontalSpacing = dp(12); verticalSpacing = dp(12)
        setPadding(0, dp(10), 0, dp(24)); clipToPadding = false
        this.adapter = adapter
        setOnItemClickListener { _, _, pos, _ -> onTap(adapter.files[pos]) }
        setOnItemLongClickListener { _, v, pos, _ -> onLong(adapter.files[pos], v); true }
    }

    private fun openBoard(f: File) =
        startActivity(Intent(this, WhiteboardActivity::class.java).putExtra(WhiteboardActivity.EXTRA_ID, BoardStore.idOf(f)))

    private fun boardMenu(f: File, anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Open")
        m.menu.add(0, 2, 1, "Put on the tracing overlay")
        m.menu.add(0, 3, 2, "Delete")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> openBoard(f)
                2 -> traceFile(f)
                3 -> confirmDelete { BoardStore.delete(this, f); refreshLists() }
            }
            true
        }
        m.show()
    }

    private fun confirmDelete(doIt: () -> Unit) {
        AlertDialog.Builder(this).setMessage("Delete this?")
            .setPositiveButton("Delete") { _, _ -> doIt() }
            .setNegativeButton("Cancel", null).show()
    }

    /** Grid of image files with async thumbnails; [paperOf] gives a board's paper (null for photos). */
    private inner class FileGridAdapter(private val paperOf: ((File) -> Int)?) : BaseAdapter() {
        var files: List<File> = emptyList()
            set(v) { field = v; notifyDataSetChanged() }

        override fun getCount() = files.size
        override fun getItem(position: Int): Any = files[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val iv = (convertView as? ImageView) ?: ImageView(this@MainActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, dp(150))
            }
            val f = files[position]
            val paper = paperOf?.invoke(f)
            iv.background = Ui.rounded(if (paper == null) Ui.CARD else paperColor(paper), dp(12).toFloat())
            Thumbs.load(iv, f, dp(240))
            return iv
        }
    }

    // ── actions ───────────────────────────────────────────────────────────────
    private fun traceClipboard() {
        startActivity(Intent(this, PickImageActivity::class.java)
            .putExtra(PickImageActivity.EXTRA_MODE, PickImageActivity.MODE_CLIPBOARD))
    }

    private fun traceFile(f: File) {
        ImageStore.makeCurrent(this, f)
        JayService.overlay(this, JayService.OV_SHOW)
    }

    /** Tablet clipboard → a PC's clipboard (text, or an image re-encoded as PNG for the PC app). */
    private fun sendClipboard(pc: String) {
        val clip = getSystemService(ClipboardManager::class.java)!!.primaryClip
        val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        if (item == null) { toast("The clipboard is empty"); return }
        val uri = item.uri
        val text = item.coerceToText(this)?.toString().orEmpty()
        Thread {
            val ok = if (uri != null && (contentResolver.getType(uri)?.startsWith("image/") == true)) {
                val bmp = try { contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }
                if (bmp == null) false else Handoff.sendImage(pc, bmp).also { bmp.recycle() }
            } else if (text.isNotEmpty()) {
                Handoff.sendText(pc, text)
            } else false
            runOnUiThread { toast(if (ok) "Sent to $pc" else "Couldn't send (connected to JAY?)") }
        }.start()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ── refresh ───────────────────────────────────────────────────────────────
    private fun renderState() {
        railItems[page]?.let { styleRail(it, true) }
        val col = if (Jay.connected) Jay.personaColor else Ui.OFF
        (railDot.background as GradientDrawable).setColor(col)
        if (!::homeOrb.isInitialized) return
        (homeOrb.background as GradientDrawable).setColor(col)
        homeStatus.text = Jay.status
        val on = listOfNotNull(if (Jay.traceOn) "tracing overlay" else null, if (Jay.boardOn) "draw-over-screen" else null)
        homeOverlayState.text = if (on.isEmpty()) "No overlay open" else "Open now: ${on.joinToString(" + ")}"
        homePcs.removeAllViews()
        val pcs = Handoff.onlinePcs()
        if (pcs.isEmpty()) {
            homePcs.addView(Ui.text(this, if (Jay.connected) "No PCs online" else "Not connected to JAY", 13f, Ui.SUB)
                .apply { setPadding(0, dp(8), 0, 0) })
        }
        for (pc in pcs) homePcs.addView(Ui.chip(this, "Clipboard → $pc") { sendClipboard(pc) })
    }

    private fun refreshLists() {
        val images = ImageStore.list(this)
        val boards = BoardStore.list(this)
        imageAdapter?.files = images
        boardAdapter?.files = boards
        if (::traceEmpty.isInitialized) traceEmpty.visibility = if (images.isEmpty()) View.VISIBLE else View.GONE
        if (::boardsEmpty.isInitialized) boardsEmpty.visibility = if (boards.isEmpty()) View.VISIBLE else View.GONE
        if (!::homeRecentImages.isInitialized) return
        fill(homeRecentImages, images.take(12), false, "Images you trace show up here") { traceFile(it) }
        fill(homeRecentBoards, boards.take(12), true, "Your saved boards show up here") { openBoard(it) }
    }

    private fun fill(row: LinearLayout, files: List<File>, boards: Boolean, empty: String, onTap: (File) -> Unit) {
        row.removeAllViews()
        if (files.isEmpty()) {
            row.addView(Ui.text(this, empty, 13f, Ui.SUB).apply { setPadding(0, dp(10), 0, 0) }); return
        }
        for (f in files) {
            val paper = if (boards) BoardStore.paper(this, BoardStore.idOf(f)) else null
            val iv = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = Ui.rounded(if (paper == null) Ui.CARD else paperColor(paper), dp(12).toFloat())
                clipToOutline = true
                setOnClickListener { onTap(f) }
                setOnLongClickListener { v ->
                    if (boards) boardMenu(f, v) else confirmDelete { f.delete(); refreshLists() }
                    true
                }
            }
            Thumbs.load(iv, f, dp(200))
            row.addView(iv, LinearLayout.LayoutParams(dp(150), dp(110)).apply { marginEnd = dp(10); topMargin = dp(10) })
        }
    }

    // ── permissions ───────────────────────────────────────────────────────────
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
        } else req.deny()
    }

    companion object {
        private const val REQ_START = 1
        private const val REQ_MIC = 2
        const val PAGE_HOME = "home"
        const val PAGE_DASH = "dash"
        const val PAGE_TRACE = "trace"
        const val PAGE_BOARDS = "boards"
    }
}
