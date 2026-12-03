package com.sugaredhat.jay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.hypot

/** Colours and tiny view builders shared by every screen (no AndroidX, so we roll our own). */
object Ui {
    val BG = Color.parseColor("#0d0f14")
    val BAR = Color.parseColor("#151821")
    val CARD = Color.parseColor("#1b1f2a")
    val CHIP = Color.parseColor("#2a2f3a")
    val TEXT = Color.parseColor("#e6e8ee")
    val SUB = Color.parseColor("#9aa1ad")
    val OFF = Color.parseColor("#5b616e")

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun rounded(color: Int, radiusPx: Float): GradientDrawable =
        GradientDrawable().apply { cornerRadius = radiusPx; setColor(color) }

    fun ripple(bg: Drawable?): Drawable =
        RippleDrawable(ColorStateList.valueOf(Color.parseColor("#33ffffff")), bg, bg ?: rounded(Color.WHITE, 0f))

    fun oval(color: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }

    /** Pill button. */
    fun chip(ctx: Context, label: String, color: Int = CHIP, onClick: (View) -> Unit) = TextView(ctx).apply {
        text = label
        textSize = 14f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(dp(ctx, 14), dp(ctx, 9), dp(ctx, 14), dp(ctx, 9))
        background = ripple(rounded(color, dp(ctx, 18).toFloat()))
        isClickable = true
        setOnClickListener(onClick)
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginEnd = dp(ctx, 8); topMargin = dp(ctx, 8)
        }
    }

    /** Big tile button for the home screen. */
    fun action(ctx: Context, icon: String, label: String, onClick: (View) -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(ctx, 10), dp(ctx, 14), dp(ctx, 10), dp(ctx, 12))
        background = ripple(rounded(CHIP, dp(ctx, 14).toFloat()))
        isClickable = true
        setOnClickListener(onClick)
        addView(TextView(ctx).apply { text = icon; textSize = 26f; setTextColor(Color.WHITE); gravity = Gravity.CENTER })
        addView(TextView(ctx).apply {
            text = label; textSize = 13f; setTextColor(TEXT); gravity = Gravity.CENTER; setPadding(0, dp(ctx, 4), 0, 0)
        })
        layoutParams = LinearLayout.LayoutParams(dp(ctx, 128), WRAP_CONTENT).apply { marginEnd = dp(ctx, 10); topMargin = dp(ctx, 10) }
    }

    fun title(ctx: Context, s: String, size: Float = 22f) = TextView(ctx).apply {
        text = s; textSize = size; setTextColor(Color.WHITE)
    }

    fun section(ctx: Context, s: String) = TextView(ctx).apply {
        text = s.uppercase(); textSize = 12f; letterSpacing = 0.1f
        setTextColor(Jay.personaColor); setPadding(0, dp(ctx, 22), 0, dp(ctx, 2))
    }

    fun text(ctx: Context, s: String, size: Float = 14f, color: Int = TEXT) = TextView(ctx).apply {
        text = s; textSize = size; setTextColor(color)
    }

    fun row(ctx: Context) = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    /** Colour swatch circle. */
    fun swatch(ctx: Context, color: Int, sizeDp: Int = 30, onClick: (View) -> Unit) = View(ctx).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(color); setStroke(dp(ctx, 2), Color.parseColor("#55ffffff"))
        }
        isClickable = true
        setOnClickListener(onClick)
        layoutParams = LinearLayout.LayoutParams(dp(ctx, sizeDp), dp(ctx, sizeDp)).apply { marginEnd = dp(ctx, 8); topMargin = dp(ctx, 8) }
    }

    /** Highlight the selected chip in a group with the persona colour. */
    fun select(chips: List<View>, selected: View) {
        for (c in chips) setChipOn(c, c == selected)
    }

    fun setChipOn(c: View, on: Boolean) {
        c.alpha = 1f
        c.background = ripple(rounded(if (on) Jay.personaColor else CHIP, dp(c.context, 18).toFloat()))
    }

    /** Ring the selected colour swatch. */
    fun selectSwatch(swatches: List<View>, selected: View?) {
        for (v in swatches) {
            val on = v == selected
            (v.background as? GradientDrawable)?.setStroke(
                dp(v.context, if (on) 4 else 2), if (on) Color.WHITE else Color.parseColor("#55ffffff"),
            )
        }
    }
}

/** Async thumbnails with a small memory cache. */
object Thumbs {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val exec = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun load(iv: ImageView, f: File, sizePx: Int) {
        val key = "${f.path}:${f.lastModified()}:$sizePx"
        iv.tag = key
        cache.get(key)?.let { iv.setImageBitmap(it); return }
        iv.setImageDrawable(null)
        exec.execute {
            val b = decode(f, sizePx) ?: return@execute
            cache.put(key, b)
            main.post { if (iv.tag == key) iv.setImageBitmap(b) }
        }
    }

    fun decode(f: File, maxSide: Int): Bitmap? {
        if (!f.exists()) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) return null
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= maxSide) s *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
    }
}

/**
 * The draggable round button + pop-out panel used by the floating overlays.
 * Tap = show/hide the panel, long-press = [onLongPress], drag = move (position remembered under [key]).
 */
class FloatingControls(private val ctx: Context, private val wm: WindowManager, private val key: String, private val defaultY: Int) {
    private val prefs = ctx.getSharedPreferences("overlay", Context.MODE_PRIVATE)
    val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    val dot = ImageView(ctx)
    val panel = LinearLayout(ctx)
    private val header = TextView(ctx)
    var onLongPress: (() -> Unit)? = null
    /** While [locked], a tap calls this (unlock) instead of opening the panel. */
    var onTapWhenLocked: (() -> Unit)? = null
    var locked = false
    private var params: WindowManager.LayoutParams? = null

    init {
        dot.apply {
            val pad = Ui.dp(ctx, 14)
            setPadding(pad, pad, pad, pad)
            background = Ui.oval(Jay.personaColor); elevation = Ui.dp(ctx, 6).toFloat()
        }
        root.addView(dot, LinearLayout.LayoutParams(Ui.dp(ctx, 54), Ui.dp(ctx, 54)))
        panel.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 10), Ui.dp(ctx, 16), Ui.dp(ctx, 14))
            background = Ui.rounded(Color.parseColor("#f2151821"), Ui.dp(ctx, 16).toFloat())
            elevation = Ui.dp(ctx, 8).toFloat()
            visibility = View.GONE
        }
        header.apply { textSize = 13f; setTextColor(Ui.SUB); letterSpacing = 0.08f }
        panel.addView(header)
        root.addView(panel, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = Ui.dp(ctx, 8) })
        dot.setOnTouchListener(Drag())
    }

    fun setTitle(s: String) { header.text = s.uppercase() }

    fun attach() {
        if (params != null) return
        val p = WindowManager.LayoutParams(
            WRAP_CONTENT, WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("${key}_x", ctx.resources.displayMetrics.widthPixels - Ui.dp(ctx, 80))
            y = prefs.getInt("${key}_y", defaultY)
        }
        wm.addView(root, p)
        params = p
    }

    fun detach() {
        if (params == null) return
        try { wm.removeView(root) } catch (_: Exception) { }
        params = null
        panel.visibility = View.GONE
    }

    fun setDot(icon: Int, color: Int) {
        dot.setImageResource(icon)
        (dot.background as GradientDrawable).setColor(color)
    }

    fun hidePanel() { panel.visibility = View.GONE }

    fun addRow(): LinearLayout = Ui.row(ctx).also { panel.addView(it) }

    private inner class Drag : View.OnTouchListener {
        private var downX = 0f; private var downY = 0f; private var startX = 0; private var startY = 0
        private var moved = false; private var downAt = 0L
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            val p = params ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; moved = false; downAt = e.eventTime
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!moved && hypot(dx, dy) > slop) moved = true
                    if (moved) {
                        p.x = startX + dx.toInt(); p.y = startY + dy.toInt()
                        try { wm.updateViewLayout(root, p) } catch (_: Exception) { }
                    }
                }
                MotionEvent.ACTION_UP -> when {
                    moved -> prefs.edit().putInt("${key}_x", p.x).putInt("${key}_y", p.y).apply()
                    e.eventTime - downAt > ViewConfiguration.getLongPressTimeout() && onLongPress != null -> onLongPress?.invoke()
                    locked && onTapWhenLocked != null -> onTapWhenLocked?.invoke()
                    else -> panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                }
            }
            return true
        }
    }
}
