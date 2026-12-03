package com.sugaredhat.jay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import kotlin.math.min

/**
 * "Draw over screen": a see-through whiteboard on top of every app (like the PC's whiteboard overlay).
 * Unlocked you draw; locked, the ink stays visible and touches go to the app underneath.
 * Closing saves the drawing to Boards if there's anything on it.
 */
class BoardOverlay(private val ctx: Context) {
    private val wm = ctx.getSystemService(WindowManager::class.java)!!
    private var view: DrawView? = null
    private var params: WindowManager.LayoutParams? = null
    private val controls = FloatingControls(ctx, wm, "board_bubble", Ui.dp(ctx, 220))
    private val toolChips = ArrayList<TextView>()
    private val sizeChips = ArrayList<TextView>()
    private val swatches = ArrayList<View>()
    private lateinit var lockButton: TextView
    private var id = BoardStore.newId()

    var locked = false; private set
    val isShowing get() = view != null

    init { buildPanel() }

    fun open(): String {
        if (view != null) { setLocked(false); return "already open" }
        if (!Settings.canDrawOverlays(ctx)) {
            try {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) { }
            return "JAY needs 'draw over other apps' — opened the setting"
        }
        id = BoardStore.newId()
        val v = DrawView(ctx).apply {
            paper = DrawView.BG_NONE
            color = Color.parseColor("#e53935")
            size = 4f * ctx.resources.displayMetrics.density
        }
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        wm.addView(v, p)
        view = v; params = p
        controls.attach()
        setLocked(false)
        Ui.select(toolChips, toolChips[0])
        Ui.select(sizeChips, sizeChips[1])
        Ui.selectSwatch(swatches, swatches[2])
        Jay.boardOn = true; Jay.changed()
        return "whiteboard open — draw on the screen"
    }

    fun close() {
        val v = view ?: return
        save(quiet = true)
        try { wm.removeView(v) } catch (_: Exception) { }
        controls.detach()
        view = null; params = null; locked = false
        Jay.boardOn = false; Jay.changed()
    }

    fun toggle() = if (isShowing) { close(); "closed" } else open()

    fun setLocked(want: Boolean) {
        locked = want
        val p = params ?: return
        p.flags = if (want) p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        else p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        p.alpha = if (want) min(1f, TraceOverlay.maxPassThrough(ctx)) else 1f
        view?.let { wm.updateViewLayout(it, p) }
        if (want) controls.hidePanel()
        controls.locked = locked
        controls.setDot(if (locked) R.drawable.ic_lock else R.drawable.ic_tile_board,
            if (locked) Color.parseColor("#cc3a3f4b") else Jay.personaColor)
        lockButton.text = if (locked) "Unlock" else "Lock"
        Ui.setChipOn(lockButton, locked)
    }

    private fun save(quiet: Boolean) {
        val v = view ?: return
        if (v.isEmpty) { if (!quiet) toast("Nothing drawn yet"); return }
        val ink = v.inkBitmap() ?: return
        BoardStore.save(ctx, id, ink, DrawView.BG_WHITE)
        ink.recycle()
        if (!quiet) toast("Saved to Boards")
        Jay.log("Whiteboard saved")
    }

    private fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()

    private fun buildPanel() {
        controls.onLongPress = { setLocked(!locked) }
        controls.onTapWhenLocked = { setLocked(false); controls.panel.visibility = View.VISIBLE }
        controls.setTitle("Draw over screen")
        val tools = controls.addRow()
        fun tool(label: String, t: DrawView.Tool) = Ui.chip(ctx, label) { c ->
            view?.tool = t; Ui.select(toolChips, c)
        }.also { toolChips += it; tools.addView(it) }
        tool("Pen", DrawView.Tool.PEN)
        tool("Marker", DrawView.Tool.MARKER)
        tool("Eraser", DrawView.Tool.ERASER)
        tools.addView(Ui.chip(ctx, "Pen only") { c ->
            val v = view ?: return@chip
            v.penOnly = !v.penOnly
            Ui.setChipOn(c, v.penOnly)
        })

        val sizes = controls.addRow()
        val d = ctx.resources.displayMetrics.density
        for ((label, px) in listOf("S" to 2f, "M" to 4f, "L" to 8f, "XL" to 16f)) {
            Ui.chip(ctx, label) { c -> view?.size = px * d; Ui.select(sizeChips, c) }.also { sizeChips += it; sizes.addView(it) }
        }

        val colors = controls.addRow()
        for (c in DrawView.PALETTE) colors.addView(Ui.swatch(ctx, c) { sw ->
            Ui.selectSwatch(swatches, sw)
            view?.let { v -> v.color = c; if (v.tool == DrawView.Tool.ERASER) { v.tool = DrawView.Tool.PEN; Ui.select(toolChips, toolChips[0]) } }
        }.also { swatches += it })

        val actions = controls.addRow()
        actions.addView(Ui.chip(ctx, "Undo") { view?.undo() })
        actions.addView(Ui.chip(ctx, "Clear") { view?.clearAll() })
        lockButton = Ui.chip(ctx, "Lock") { setLocked(!locked) }
        actions.addView(lockButton)
        actions.addView(Ui.chip(ctx, "Save") { save(quiet = false) })
        actions.addView(Ui.chip(ctx, "✕") { close() })
        controls.panel.visibility = View.GONE
    }
}
