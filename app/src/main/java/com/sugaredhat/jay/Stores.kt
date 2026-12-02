package com.sugaredhat.jay

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Recent tracing images (newest first), so they can be put back on the overlay with one tap. */
object ImageStore {
    private const val KEEP = 30

    fun dir(ctx: Context) = File(ctx.filesDir, "overlay/history").apply { mkdirs() }

    fun list(ctx: Context): List<File> =
        (dir(ctx).listFiles()?.toList() ?: emptyList()).sortedByDescending { it.lastModified() }

    fun add(ctx: Context, src: File) {
        if (!src.exists()) return
        src.copyTo(File(dir(ctx), "${System.currentTimeMillis()}.img"), overwrite = true)
        list(ctx).drop(KEEP).forEach { it.delete() }
    }

    /** Make [f] the overlay's current image (without adding it to history again). */
    fun makeCurrent(ctx: Context, f: File) {
        f.copyTo(TraceOverlay.currentFile(ctx), overwrite = true)
        f.setLastModified(System.currentTimeMillis())   // re-used images move to the front
    }
}

/** Saved whiteboards: ink as a transparent PNG + the paper style. */
object BoardStore {
    fun dir(ctx: Context) = File(ctx.filesDir, "boards").apply { mkdirs() }

    fun list(ctx: Context): List<File> =
        (dir(ctx).listFiles { f -> f.name.endsWith(".png") }?.toList() ?: emptyList()).sortedByDescending { it.lastModified() }

    fun newId() = System.currentTimeMillis().toString()
    fun file(ctx: Context, id: String) = File(dir(ctx), "$id.png")
    fun idOf(f: File) = f.name.removeSuffix(".png")

    fun paper(ctx: Context, id: String) =
        ctx.getSharedPreferences("boards", Context.MODE_PRIVATE).getInt("paper_$id", DrawView.BG_WHITE)

    fun save(ctx: Context, id: String, ink: Bitmap, paper: Int) {
        val f = file(ctx, id)
        val tmp = File(f.parentFile, "$id.tmp")
        tmp.outputStream().use { ink.compress(Bitmap.CompressFormat.PNG, 100, it) }
        tmp.renameTo(f)
        ctx.getSharedPreferences("boards", Context.MODE_PRIVATE).edit()
            .putInt("paper_$id", if (paper == DrawView.BG_NONE) DrawView.BG_WHITE else paper).apply()
    }

    fun delete(ctx: Context, f: File) {
        f.delete()
        ctx.getSharedPreferences("boards", Context.MODE_PRIVATE).edit().remove("paper_${idOf(f)}").apply()
    }
}

/** Saving to the Gallery (Pictures/JAY) — needs Android 10+, which the Tab FE has. */
object Gallery {
    fun save(ctx: Context, bmp: Bitmap, name: String): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/JAY")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return uri
    }
}

/** Tablet → PC handoff over pc/command/<pc>, the same messages the PC app sends to other PCs. */
object Handoff {
    /** The PC app decodes images as PNG and expects them ≤ ~2600 px. */
    fun imagePayload(bmp: Bitmap, maxSide: Int = 2600): String {
        val scale = minOf(1f, maxSide.toFloat() / maxOf(bmp.width, bmp.height))
        val b = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.PNG, 100, out)
        if (b !== bmp) b.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    fun sendImage(pc: String, bmp: Bitmap): Boolean {
        val l = Jay.link ?: return false
        return l.publish("pc/command/$pc", JSONObject().put("action", "clipboard_set").put("image", imagePayload(bmp)).put("from", l.name))
    }

    fun sendText(pc: String, text: String): Boolean {
        val l = Jay.link ?: return false
        return l.publish("pc/command/$pc", JSONObject().put("action", "clipboard_set").put("text", text).put("from", l.name))
    }

    fun onlinePcs(): List<String> = Jay.peers.filterValues { it }.keys.sorted()
}
