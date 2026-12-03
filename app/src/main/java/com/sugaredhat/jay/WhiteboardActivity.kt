package com.sugaredhat.jay

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** Full-screen whiteboard: S Pen pressure, pen/marker/eraser, colours, undo/redo, paper, save/share/send to a PC. */
class WhiteboardActivity : Activity() {
    private lateinit var board: DrawView
    private lateinit var id: String
    private val toolChips = ArrayList<TextView>()
    private val sizeChips = ArrayList<TextView>()
    private val swatches = ArrayList<View>()
    private lateinit var paperChip: TextView
    private lateinit var penOnlyChip: TextView
    private var dirty = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = savedInstanceState?.getString("id") ?: intent.getStringExtra(EXTRA_ID) ?: BoardStore.newId()
        val prefs = getSharedPreferences("boards", MODE_PRIVATE)

        board = DrawView(this).apply {
            paper = BoardStore.paper(this@WhiteboardActivity, this@WhiteboardActivity.id)
            penOnly = prefs.getBoolean("pen_only", false)
            color = prefs.getInt("color", DrawView.PALETTE[0])
            onChange = { dirty = true }
        }
        BoardStore.file(this, id).takeIf { it.exists() }?.let { board.load(Thumbs.decode(it, 8192)) }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BAR) }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(toolbar())
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(board, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
        Ui.select(toolChips, toolChips[0])
        Ui.select(sizeChips, sizeChips[1])
        Ui.selectSwatch(swatches, swatches.getOrNull(DrawView.PALETTE.indexOf(board.color)))
        Ui.setChipOn(penOnlyChip, board.penOnly)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("id", id)
        save()
    }

    override fun onPause() {
        save()
        super.onPause()
    }

    private fun save() {
        if (!dirty) return
        val ink = board.inkBitmap() ?: return
        BoardStore.save(this, id, ink, board.paper)
        ink.recycle()
        dirty = false
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun toolbar(): LinearLayout {
        val bar = Ui.row(this).apply { setPadding(dp(8), 0, dp(8), dp(8)) }
        val prefs = getSharedPreferences("boards", MODE_PRIVATE)

        bar.addView(Ui.chip(this, "←") { finish() })
        fun tool(label: String, t: DrawView.Tool) = Ui.chip(this, label) { c -> board.tool = t; Ui.select(toolChips, c) }
            .also { toolChips += it; bar.addView(it) }
        tool("✎ Pen", DrawView.Tool.PEN)
        tool("▬ Marker", DrawView.Tool.MARKER)
        tool("⌫ Eraser", DrawView.Tool.ERASER)

        bar.addView(gap())
        for (c in DrawView.PALETTE) bar.addView(Ui.swatch(this, c) { sw ->
            Ui.selectSwatch(swatches, sw)
            board.color = c
            prefs.edit().putInt("color", c).apply()
            if (board.tool == DrawView.Tool.ERASER) { board.tool = DrawView.Tool.PEN; Ui.select(toolChips, toolChips[0]) }
        }.also { swatches += it })

        bar.addView(gap())
        val d = resources.displayMetrics.density
        for ((label, px) in listOf("S" to 2f, "M" to 4f, "L" to 8f, "XL" to 16f)) {
            Ui.chip(this, label) { c -> board.size = px * d; Ui.select(sizeChips, c) }.also { sizeChips += it; bar.addView(it) }
        }

        bar.addView(gap())
        bar.addView(Ui.chip(this, "↶") { board.undo() })
        bar.addView(Ui.chip(this, "↷") { board.redo() })

        bar.addView(gap())
        paperChip = Ui.chip(this, "Paper: ${DrawView.BG_NAMES[board.paper.coerceIn(0, 3)]}") {
            board.paper = (board.paper + 1) % DrawView.BG_NAMES.size
            paperChip.text = "Paper: ${DrawView.BG_NAMES[board.paper]}"
            dirty = true
        }
        bar.addView(paperChip)
        penOnlyChip = Ui.chip(this, "Pen only") {
            board.penOnly = !board.penOnly
            prefs.edit().putBoolean("pen_only", board.penOnly).apply()
            Ui.setChipOn(penOnlyChip, board.penOnly)
        }
        bar.addView(penOnlyChip)

        bar.addView(gap())
        bar.addView(Ui.chip(this, "Send to PC") { sendToPc(it) })
        bar.addView(Ui.chip(this, "Trace it") { traceIt() })
        bar.addView(Ui.chip(this, "Save to Gallery") { toGallery(share = false) })
        bar.addView(Ui.chip(this, "Share") { toGallery(share = true) })
        bar.addView(Ui.chip(this, "Clear") {
            AlertDialog.Builder(this).setMessage("Clear the whole board? (Undo brings it back.)")
                .setPositiveButton("Clear") { _, _ -> board.clearAll() }
                .setNegativeButton("Cancel", null).show()
        })
        return bar
    }

    private fun gap() = View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(14), 1) }

    private fun exported(): Bitmap? = board.export().also { if (it == null) toast("Nothing to export yet") }

    private fun sendToPc(anchor: View) {
        val pcs = Handoff.onlinePcs()
        if (pcs.isEmpty()) { toast("No PCs online"); return }
        val m = PopupMenu(this, anchor)
        pcs.forEachIndexed { i, pc -> m.menu.add(0, i, i, "Send to $pc") }
        m.setOnMenuItemClickListener { item ->
            val pc = pcs[item.itemId]
            val bmp = exported() ?: return@setOnMenuItemClickListener true
            Thread {
                val ok = Handoff.sendImage(pc, bmp)
                bmp.recycle()
                runOnUiThread { toast(if (ok) "Sent to $pc's clipboard" else "Not connected to JAY") }
            }.start()
            true
        }
        m.show()
    }

    private fun traceIt() {
        val bmp = exported() ?: return
        val f = File(cacheDir, "board-trace.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        f.copyTo(TraceOverlay.currentFile(this), overwrite = true)
        JayService.overlay(this, JayService.OV_SHOW_NEW)
        moveTaskToBack(true)
    }

    private fun toGallery(share: Boolean) {
        val bmp = exported() ?: return
        val uri = Gallery.save(this, bmp, "JAY board $id")
        bmp.recycle()
        if (uri == null) { toast("Couldn't save to the Gallery"); return }
        if (!share) { toast("Saved to Pictures/JAY"); return }
        startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            "Share board",
        ))
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    companion object {
        const val EXTRA_ID = "board_id"
    }
}
