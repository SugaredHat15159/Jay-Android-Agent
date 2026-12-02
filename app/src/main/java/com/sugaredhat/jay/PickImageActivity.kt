package com.sugaredhat.jay

import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/**
 * Invisible helper that gets an image onto the tracing overlay:
 *  - Android share sheet ("Share → JAY overlay")
 *  - gallery / files picker (default)
 *  - the clipboard (MODE_CLIPBOARD) — Android only lets a focused app read it, hence an activity.
 * The image is copied to the overlay's file and handed to [JayService].
 */
class PickImageActivity : Activity() {
    private var waitingForFocus = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        when {
            intent?.action == Intent.ACTION_SEND -> {
                val uri: Uri? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                use(uri)
            }
            intent?.getStringExtra(EXTRA_MODE) == MODE_CLIPBOARD -> waitingForFocus = true
            else -> {
                val pick = Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
                try {
                    @Suppress("DEPRECATION") startActivityForResult(Intent.createChooser(pick, "Image for the overlay"), REQ_PICK)
                } catch (_: Exception) {
                    toast("No gallery app found"); finish()
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !waitingForFocus) return
        waitingForFocus = false
        val clip = getSystemService(ClipboardManager::class.java)!!.primaryClip
        val uri = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        if (uri == null) {
            toast("There's no image on the clipboard — copy one first, or share it to \"JAY overlay\"")
            finish()
        } else {
            use(uri)
        }
    }

    @Deprecated("Plain Activity has no result API without AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK) use(if (resultCode == RESULT_OK) data?.data else null)
    }

    private fun use(uri: Uri?) {
        if (uri == null) { finish(); return }
        try {
            val out = TraceOverlay.currentFile(this)
            val tmp = java.io.File(out.parentFile, "incoming.tmp")
            contentResolver.openInputStream(uri)!!.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite = true); tmp.delete() }
            JayService.overlay(this, JayService.OV_SHOW_NEW)
        } catch (e: Exception) {
            toast("Couldn't open that image: ${e.message}")
        }
        finish()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    companion object {
        const val EXTRA_MODE = "mode"
        const val MODE_CLIPBOARD = "clipboard"
        private const val REQ_PICK = 7
    }
}
