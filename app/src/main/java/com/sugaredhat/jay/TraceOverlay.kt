package com.sugaredhat.jay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.os.Build
import android.provider.Settings
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/**
 * The tracing overlay: a see-through image drawn over every app, plus a small control bubble.
 *
 * Unlocked: drag to move, pinch to zoom/rotate, double-tap to fit.
 * Locked:   the image window is FLAG_NOT_TOUCHABLE, so fingers and the S Pen reach the app underneath.
 *           Android 12+ only lets touches through an overlay that is at most ~80 % opaque, so the
 *           opacity is capped at that while locked.
 *
 * Opacity is the window's alpha (not the view's) — that's what Android's pass-through rule looks at.
 * Must be used on the main thread.
 */
class TraceOverlay(private val ctx: Context) {
    private val wm = ctx.getSystemService(WindowManager::class.java)!!
    private val prefs = ctx.getSharedPreferences("overlay", Context.MODE_PRIVATE)

    private var imageView: TraceView? = null
    private var imageParams: WindowManager.LayoutParams? = null
    private var bubble: LinearLayout? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private lateinit var bubbleDot: TextView
    private lateinit var panel: LinearLayout
    private lateinit var seek: SeekBar
    private lateinit var seekLabel: TextView
    private lateinit var lockButton: TextView

    var locked = false; private set
    /** What the user asked for (0.05–1); the window may show less while locked. */
    var opacity = prefs.getFloat("opacity", 0.5f); private set

    val isShowing get() = imageView != null

    /** Show [file] on the overlay (replacing any current image), unlocked and fitted. */
    fun show(file: File): String {
        if (!Settings.canDrawOverlays(ctx)) {
            openPermission()
            return "JAY needs 'draw over other apps' — opened the setting"
        }
        val bmp = decode(file) ?: return "couldn't read that image"
        if (imageView == null) addWindows()
        imageView!!.setImage(bmp)
        setLocked(false)
        applyOpacity()
        Jay.log("Overlay: ${bmp.width}×${bmp.height}")
        return "on the overlay"
    }

    /** Re-show the last image if there is one. */
    fun showLast(): String {
        val f = currentFile(ctx)
        return if (f.exists()) show(f) else "no image yet"
    }

    fun close() {
        imageView?.let { safeRemove(it) }
        bubble?.let { safeRemove(it) }
        imageView?.recycle()
        imageView = null; bubble = null; imageParams = null; bubbleParams = null
        locked = false
    }

    fun setOpacity(v: Float) {
        opacity = v.coerceIn(0.05f, 1f)
        prefs.edit().putFloat("opacity", opacity).apply()
        applyOpacity()
    }

    fun setLocked(want: Boolean) {
        locked = want
        val p = imageParams ?: return
        p.flags = if (want) p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        else p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        applyOpacity()
        if (want) panel.visibility = View.GONE
        renderBubble()
    }

    fun fit() = imageView?.fit()
    fun flip() = imageView?.flip()

    // ── windows ───────────────────────────────────────────────────────────────
    private val overlayType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    private fun addWindows() {
        val v = TraceView(ctx)
        val ip = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, overlayType,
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
        wm.addView(v, ip)
        imageView = v; imageParams = ip

        val b = buildBubble()
        val bp = WindowManager.LayoutParams(
            WRAP_CONTENT, WRAP_CONTENT, overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("bubble_x", dp(16)); y = prefs.getInt("bubble_y", dp(140))
        }
        wm.addView(b, bp)
        bubble = b; bubbleParams = bp
        renderBubble()
    }

    private fun applyOpacity() {
        val p = imageParams ?: return
        val shown = if (locked) min(opacity, maxPassThrough()) else opacity
        p.alpha = shown
        imageView?.let { wm.updateViewLayout(it, p) }
        if (::seekLabel.isInitialized) {
            seekLabel.text = if (locked && opacity > shown) "Opacity ${pct(shown)} (max while locked)" else "Opacity ${pct(opacity)}"
            if (seek.progress != pct0(opacity)) seek.progress = pct0(opacity)
        }
    }

    private fun maxPassThrough(): Float =
        if (Build.VERSION.SDK_INT >= 31) {
            ctx.getSystemService(InputManager::class.java)?.maximumObscuringOpacityForTouch?.minus(0.01f) ?: 0.79f
        } else 1f

    private fun safeRemove(v: View) = try { wm.removeView(v) } catch (_: Exception) { }

    private fun openPermission() {
        val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { ctx.startActivity(i) } catch (_: Exception) { }
    }

    // ── control bubble ────────────────────────────────────────────────────────
    @SuppressLint("ClickableViewAccessibility")
    private fun buildBubble(): LinearLayout {
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        bubbleDot = TextView(ctx).apply {
            gravity = Gravity.CENTER
            textSize = 20f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            elevation = dp(4).toFloat()
        }
        root.addView(bubbleDot, LinearLayout.LayoutParams(dp(52), dp(52)))
        bubbleDot.setOnTouchListener(BubbleDrag())

        panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat(); setColor(Color.parseColor("#ee151821"))
            }
            visibility = View.GONE
        }
        seekLabel = TextView(ctx).apply { setTextColor(Color.parseColor("#c9ced8")); textSize = 13f }
        panel.addView(seekLabel)
        seek = SeekBar(ctx).apply {
            max = 100
            progress = pct0(opacity)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) setOpacity(p / 100f)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        panel.addView(seek, LinearLayout.LayoutParams(dp(260), WRAP_CONTENT))

        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        lockButton = chip("Lock") { setLocked(!locked) }
        row.addView(lockButton)
        row.addView(chip("Fit") { fit() })
        row.addView(chip("Flip") { flip() })
        row.addView(chip("Image…") {
            ctx.startActivity(Intent(ctx, PickImageActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        })
        row.addView(chip("✕") { close() })
        panel.addView(row)

        root.addView(panel, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        applyOpacity()
        return root
    }

    private fun chip(label: String, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        textSize = 14f
        setTextColor(Color.WHITE)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(Color.parseColor("#2a2f3a")) }
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6); topMargin = dp(6) }
        setOnClickListener { onClick() }
    }

    private fun renderBubble() {
        if (bubble == null) return
        bubbleDot.text = if (locked) "🔒" else "✥"
        (bubbleDot.background as GradientDrawable).setColor(
            if (locked) Color.parseColor("#cc3a3f4b") else Jay.personaColor,
        )
        lockButton.text = if (locked) "Unlock" else "Lock"
    }

    /** Drag the bubble anywhere; tap opens the panel; long-press toggles the lock. */
    private inner class BubbleDrag : View.OnTouchListener {
        private var downX = 0f; private var downY = 0f; private var startX = 0; private var startY = 0
        private var moved = false; private var downAt = 0L
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            val p = bubbleParams ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; moved = false; downAt = e.eventTime
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!moved && hypot(dx, dy) > slop) moved = true
                    if (moved) {
                        p.x = startX + dx.toInt(); p.y = startY + dy.toInt()
                        bubble?.let { wm.updateViewLayout(it, p) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        prefs.edit().putInt("bubble_x", p.x).putInt("bubble_y", p.y).apply()
                    } else if (e.eventTime - downAt > ViewConfiguration.getLongPressTimeout()) {
                        setLocked(!locked)
                    } else {
                        panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    }
                }
            }
            return true
        }
    }

    // ── helpers ───────────────────────────────────────────────────────────────
    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    private fun pct0(f: Float) = (f * 100).toInt()
    private fun pct(f: Float) = "${pct0(f)}%"

    companion object {
        fun currentFile(ctx: Context) = File(File(ctx.filesDir, "overlay").apply { mkdirs() }, "current.img")

        /** Decode, shrinking huge images so the overlay never runs out of memory. */
        fun decode(f: File, maxSide: Int = 4096): Bitmap? {
            if (!f.exists()) return null
            val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, b)
            if (b.outWidth <= 0 || b.outHeight <= 0) return null
            var sample = 1
            while (maxOf(b.outWidth, b.outHeight) / sample > maxSide) sample *= 2
            return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }
}

/** Full-screen view that draws one bitmap through a matrix; drag / pinch / rotate / double-tap-to-fit. */
@SuppressLint("ViewConstructor")
class TraceView(ctx: Context) : View(ctx) {
    private var bmp: Bitmap? = null
    private val m = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private var needsFit = true

    private var lastX = 0f; private var lastY = 0f
    private var lastDist = 0f; private var lastAngle = 0f
    private var activeId = -1

    private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean { fit(); return true }
    })

    fun setImage(b: Bitmap) {
        val old = bmp
        bmp = b
        needsFit = true
        if (width > 0) fit()
        old?.takeIf { it != b }?.recycle()
    }

    fun recycle() { bmp?.recycle(); bmp = null }

    fun fit() {
        val b = bmp ?: return
        if (width == 0 || height == 0) { needsFit = true; return }
        val s = min(width.toFloat() / b.width, height.toFloat() / b.height)
        m.reset()
        m.postScale(s, s)
        m.postTranslate((width - b.width * s) / 2f, (height - b.height * s) / 2f)
        needsFit = false
        invalidate()
    }

    fun flip() {
        m.postScale(-1f, 1f, width / 2f, height / 2f)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (needsFit) fit()
        else if (oldw > 0 && oldh > 0) {           // rotation: keep the image centred where it was
            m.postTranslate((w - oldw) / 2f, (h - oldh) / 2f); invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        bmp?.let { canvas.drawBitmap(it, m, paint) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        taps.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeId = e.getPointerId(0); lastX = e.x; lastY = e.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) startTwo(e)
            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount >= 2) {
                    val (mx, my) = mid(e); val d = dist(e); val a = angle(e)
                    m.postTranslate(mx - lastX, my - lastY)
                    if (lastDist > 0f) m.postScale(d / lastDist, d / lastDist, mx, my)
                    var da = a - lastAngle
                    if (da > 180) da -= 360
                    if (da < -180) da += 360
                    if (abs(da) < 45) m.postRotate(da, mx, my)
                    lastX = mx; lastY = my; lastDist = d; lastAngle = a
                } else {
                    val i = e.findPointerIndex(activeId).takeIf { it >= 0 } ?: 0
                    m.postTranslate(e.getX(i) - lastX, e.getY(i) - lastY)
                    lastX = e.getX(i); lastY = e.getY(i)
                }
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // carry on with whichever finger is left
                val gone = e.actionIndex
                val keep = (0 until e.pointerCount).firstOrNull { it != gone } ?: 0
                if (e.pointerCount - 1 >= 2) startTwo(e, skip = gone)
                else { activeId = e.getPointerId(keep); lastX = e.getX(keep); lastY = e.getY(keep) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> activeId = -1
        }
        return true
    }

    private fun startTwo(e: MotionEvent, skip: Int = -1) {
        val (mx, my) = mid(e, skip); lastX = mx; lastY = my
        lastDist = dist(e, skip); lastAngle = angle(e, skip)
    }

    private fun idx(e: MotionEvent, skip: Int): Pair<Int, Int> {
        val ids = (0 until e.pointerCount).filter { it != skip }
        return ids[0] to ids[1]
    }

    private fun mid(e: MotionEvent, skip: Int = -1): Pair<Float, Float> {
        val (a, b) = idx(e, skip); return (e.getX(a) + e.getX(b)) / 2f to (e.getY(a) + e.getY(b)) / 2f
    }

    private fun dist(e: MotionEvent, skip: Int = -1): Float {
        val (a, b) = idx(e, skip); return hypot(e.getX(a) - e.getX(b), e.getY(a) - e.getY(b))
    }

    private fun angle(e: MotionEvent, skip: Int = -1): Float {
        val (a, b) = idx(e, skip)
        return Math.toDegrees(atan2((e.getY(b) - e.getY(a)).toDouble(), (e.getX(b) - e.getX(a)).toDouble())).toFloat()
    }
}
