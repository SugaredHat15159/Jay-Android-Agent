package com.sugaredhat.jay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.view.MotionEvent
import android.view.View

/**
 * Ink canvas with S Pen support.
 *  - Pen: pressure-sensitive, drawn straight into a cached bitmap as you go.
 *  - Marker: translucent, wide; previewed live and committed on lift (so it doesn't darken where it overlaps itself).
 *  - Eraser: clears ink only (the background is drawn separately). The S Pen's side button or eraser end also erases.
 * Undo/redo replays the stroke list into the cache. [penOnly] ignores fingers (palm rejection).
 */
@SuppressLint("ViewConstructor")
class DrawView(ctx: Context) : View(ctx) {
    enum class Tool { PEN, MARKER, ERASER, CLEAR }

    var tool = Tool.PEN
    var color = Color.parseColor("#111111")
    var size = 4f * resources.displayMetrics.density
    var penOnly = false
    /** One of the BG_ constants. */
    var paper = BG_WHITE
        set(v) { field = v; invalidate() }
    var onChange: (() -> Unit)? = null

    private class Stroke(val tool: Tool, val color: Int, val width: Float) {
        var pts = FloatArray(96); var n = 0     // x, y, pressure triples
        fun add(x: Float, y: Float, p: Float) {
            if (n + 3 > pts.size) pts = pts.copyOf(pts.size * 2)
            pts[n++] = x; pts[n++] = y; pts[n++] = p
        }
        val count get() = n / 3
    }

    private val strokes = ArrayList<Stroke>()
    private val redo = ArrayList<Stroke>()
    private var current: Stroke? = null
    private var activePointer = -1

    private var base: Bitmap? = null
    private var cache: Bitmap? = null
    private var cacheCanvas: Canvas? = null

    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clear = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    private val gridPaint = Paint().apply { strokeWidth = 1f }
    private val livePath = Path()

    val isEmpty get() = strokes.none { it.tool != Tool.CLEAR } && base == null
    val canUndo get() = strokes.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    /** Start from a saved drawing (its ink, without background). */
    fun load(b: Bitmap?) {
        base = b
        rebuild()
    }

    fun undo() {
        if (strokes.isEmpty()) return
        redo += strokes.removeAt(strokes.size - 1)
        rebuild(); onChange?.invoke()
    }

    fun redo() {
        if (redo.isEmpty()) return
        val s = redo.removeAt(redo.size - 1)
        strokes += s
        cacheCanvas?.let { render(it, s) }
        invalidate(); onChange?.invoke()
    }

    /** Clear is a stroke too, so it can be undone. */
    fun clearAll() {
        if (isEmpty) return
        val s = Stroke(Tool.CLEAR, 0, 0f)
        strokes += s; redo.clear()
        cacheCanvas?.let { render(it, s) }
        invalidate(); onChange?.invoke()
    }

    /** Ink only, transparent where nothing is drawn. */
    fun inkBitmap(): Bitmap? = cache?.copy(Bitmap.Config.ARGB_8888, false)

    /** Ink on its background (white if the board is transparent). */
    fun export(): Bitmap? {
        val c = cache ?: return null
        val out = Bitmap.createBitmap(c.width, c.height, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        drawBackground(cv, if (paper == BG_NONE) BG_WHITE else paper, c.width, c.height)
        cv.drawBitmap(c, 0f, 0f, null)
        return out
    }

    // ── layout / drawing ──────────────────────────────────────────────────────
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val old = cache
        // keep the canvas at least as big as it's ever been, so rotating doesn't crop ink
        val cw = maxOf(w, old?.width ?: 0); val ch = maxOf(h, old?.height ?: 0)
        if (old != null && old.width == cw && old.height == ch) return
        cache = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        cacheCanvas = Canvas(cache!!)
        rebuild()
        old?.recycle()
    }

    private fun rebuild() {
        val c = cache ?: return
        val cv = cacheCanvas ?: return
        c.eraseColor(Color.TRANSPARENT)
        base?.let { cv.drawBitmap(it, 0f, 0f, null) }
        for (s in strokes) render(cv, s)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        drawBackground(canvas, paper, width, height)
        cache?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        val cur = current
        if (cur != null && cur.tool == Tool.MARKER) render(canvas, cur)
    }

    private fun drawBackground(cv: Canvas, bg: Int, w: Int, h: Int) {
        when (bg) {
            BG_WHITE -> cv.drawColor(Color.WHITE)
            BG_DARK -> cv.drawColor(Color.parseColor("#1a1d24"))
            BG_GRID, BG_DOTS -> {
                cv.drawColor(Color.parseColor("#fbfbf8"))
                val step = 32f * resources.displayMetrics.density
                gridPaint.color = Color.parseColor("#d9dde4")
                if (bg == BG_GRID) {
                    var x = step; while (x < w) { cv.drawLine(x, 0f, x, h.toFloat(), gridPaint); x += step }
                    var y = step; while (y < h) { cv.drawLine(0f, y, w.toFloat(), y, gridPaint); y += step }
                } else {
                    gridPaint.color = Color.parseColor("#b8bec9")
                    var x = step
                    while (x < w) {
                        var y = step
                        while (y < h) { cv.drawCircle(x, y, 2f * resources.displayMetrics.density, gridPaint); y += step }
                        x += step
                    }
                }
            }
            else -> {}   // BG_NONE: see-through (draw over screen)
        }
    }

    /** Render a whole stroke (used for replay, redo, and the live marker). */
    private fun render(cv: Canvas, s: Stroke) {
        when (s.tool) {
            Tool.CLEAR -> cv.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            Tool.PEN -> for (i in 0 until s.count) segment(cv, s, i)
            Tool.MARKER, Tool.ERASER -> {
                if (s.count == 0) return
                pathOf(s, livePath)
                ink.xfermode = if (s.tool == Tool.ERASER) clear else null
                ink.color = if (s.tool == Tool.ERASER) Color.BLACK else s.color
                if (s.tool == Tool.MARKER) ink.alpha = 90
                ink.strokeWidth = s.width
                if (s.count == 1) {
                    dotPaint.xfermode = ink.xfermode; dotPaint.color = ink.color
                    cv.drawCircle(s.pts[0], s.pts[1], s.width / 2, dotPaint)
                    dotPaint.xfermode = null
                } else {
                    cv.drawPath(livePath, ink)
                }
                ink.xfermode = null
            }
        }
    }

    /** Pen: the segment ending at point i (a dot for the first point), width from pressure. */
    private fun segment(cv: Canvas, s: Stroke, i: Int) {
        val k = i * 3
        val w = s.width * (0.35f + 0.9f * s.pts[k + 2].coerceIn(0f, 1f))
        if (i == 0) {
            dotPaint.color = s.color
            cv.drawCircle(s.pts[0], s.pts[1], w / 2, dotPaint)
            return
        }
        ink.xfermode = null; ink.color = s.color; ink.strokeWidth = w
        cv.drawLine(s.pts[k - 3], s.pts[k - 2], s.pts[k], s.pts[k + 1], ink)
    }

    private fun pathOf(s: Stroke, p: Path) {
        p.reset()
        p.moveTo(s.pts[0], s.pts[1])
        var i = 1
        while (i < s.count) {
            val k = i * 3
            val mx = (s.pts[k - 3] + s.pts[k]) / 2; val my = (s.pts[k - 2] + s.pts[k + 1]) / 2
            p.quadTo(s.pts[k - 3], s.pts[k - 2], mx, my)
            i++
        }
        val last = (s.count - 1) * 3
        p.lineTo(s.pts[last], s.pts[last + 1])
    }

    // ── input ─────────────────────────────────────────────────────────────────
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val idx = if (e.actionMasked == MotionEvent.ACTION_DOWN) 0 else e.findPointerIndex(activePointer)
        if (idx < 0) return true
        val toolType = e.getToolType(idx)
        val stylus = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (penOnly && !stylus) return true
                activePointer = e.getPointerId(0)
                val erase = toolType == MotionEvent.TOOL_TYPE_ERASER ||
                    (e.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                val t = if (erase) Tool.ERASER else tool
                val d = resources.displayMetrics.density
                val w = when (t) {
                    Tool.MARKER -> size * 4f
                    Tool.ERASER -> maxOf(size * 5f, 18f * d)
                    else -> size
                }
                current = Stroke(t, color, w).also { addPoint(it, e.getX(0), e.getY(0), pressure(e, 0, stylus)) }
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val s = current ?: return true
                for (h in 0 until e.historySize) {
                    addPoint(s, e.getHistoricalX(idx, h), e.getHistoricalY(idx, h),
                        if (stylus) e.getHistoricalPressure(idx, h) else 0.5f)
                }
                addPoint(s, e.getX(idx), e.getY(idx), pressure(e, idx, stylus))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> finish(e.actionMasked == MotionEvent.ACTION_CANCEL)
            MotionEvent.ACTION_POINTER_UP -> if (e.getPointerId(e.actionIndex) == activePointer) finish(false)
        }
        return true
    }

    private fun pressure(e: MotionEvent, i: Int, stylus: Boolean) = if (stylus) e.getPressure(i) else 0.5f

    private fun addPoint(s: Stroke, x: Float, y: Float, p: Float) {
        s.add(x, y, p)
        val cv = cacheCanvas ?: return
        when (s.tool) {
            Tool.PEN -> segment(cv, s, s.count - 1)
            Tool.ERASER -> {   // erase as you go
                val k = (s.count - 1) * 3
                ink.xfermode = clear; ink.strokeWidth = s.width
                if (s.count == 1) {
                    dotPaint.xfermode = clear; cv.drawCircle(x, y, s.width / 2, dotPaint); dotPaint.xfermode = null
                } else {
                    cv.drawLine(s.pts[k - 3], s.pts[k - 2], x, y, ink)
                }
                ink.xfermode = null
            }
            else -> {}
        }
        invalidate()
    }

    private fun finish(cancel: Boolean) {
        val s = current ?: return
        current = null
        activePointer = -1
        if (cancel && s.tool == Tool.MARKER) { invalidate(); return }
        if (s.tool == Tool.MARKER) cacheCanvas?.let { render(it, s) }
        strokes += s
        redo.clear()
        invalidate()
        onChange?.invoke()
    }

    companion object {
        const val BG_WHITE = 0
        const val BG_DARK = 1
        const val BG_GRID = 2
        const val BG_DOTS = 3
        const val BG_NONE = 4
        val BG_NAMES = listOf("White", "Dark", "Grid", "Dots")
        val PALETTE = listOf("#111111", "#ffffff", "#e53935", "#ff7a1a", "#fdd835", "#43a047", "#1e88e5", "#8e24aa")
            .map { Color.parseColor(it) }
    }
}
