package com.sugaredhat.jay

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Self-update from GitHub releases (same idea as the PC app's updater): the newest release's
 * .apk is downloaded and handed to Android's package installer, which asks to confirm.
 */
object Updater {
    private const val REPO = "SugaredHat15159/Jay-Android-Agent"
    private const val EVERY_MS = 6 * 60 * 60 * 1000L

    fun checkInBackground(act: Activity) {
        val p = Prefs(act)
        if (System.currentTimeMillis() - p.lastUpdateCheck < EVERY_MS) return
        p.lastUpdateCheck = System.currentTimeMillis()
        check(act, quiet = true)
    }

    fun checkNow(act: Activity) {
        Toast.makeText(act, "Checking GitHub…", Toast.LENGTH_SHORT).show()
        check(act, quiet = false)
    }

    private fun check(act: Activity, quiet: Boolean) = Thread {
        try {
            val rel = JSONObject(get("https://api.github.com/repos/$REPO/releases/latest"))
            val tag = rel.optString("tag_name").removePrefix("v")
            val assets = rel.optJSONArray("assets")
            var apk: String? = null
            for (i in 0 until (assets?.length() ?: 0)) {
                val a = assets!!.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) apk = a.optString("browser_download_url")
            }
            val current = BuildConfig.VERSION_NAME
            if (apk == null || !newer(tag, current)) {
                if (!quiet) act.runOnUiThread { toast(act, "Up to date (v$current)") }
                return@Thread
            }
            act.runOnUiThread {
                if (act.isFinishing) return@runOnUiThread
                AlertDialog.Builder(act)
                    .setTitle("JAY v$tag is available")
                    .setMessage("You have v$current.\n\n${rel.optString("body").take(600)}")
                    .setPositiveButton("Install") { _, _ -> install(act, apk, tag) }
                    .setNegativeButton("Later", null)
                    .show()
            }
        } catch (e: Exception) {
            Jay.log("Update check failed: ${e.message}")
            if (!quiet) act.runOnUiThread { toast(act, "Update check failed: ${e.message}") }
        }
    }.start()

    fun newer(a: String, b: String): Boolean {
        val x = a.split(".").map { it.toIntOrNull() ?: 0 }
        val y = b.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    @SuppressLint("UnspecifiedImmutableFlag")
    private fun install(act: Activity, url: String, tag: String) {
        if (!act.packageManager.canRequestPackageInstalls()) {
            toast(act, "Allow JAY to install updates, then tap Install again")
            act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
            return
        }
        toast(act, "Downloading v$tag…")
        val app = act.applicationContext
        Thread {
            try {
                val f = File(app.cacheDir, "update.apk")
                download(url, f)
                val pi = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val id = pi.createSession(params)
                pi.openSession(id).use { s ->
                    s.openWrite("jay.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out) }; s.fsync(out) }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    val cb = PendingIntent.getBroadcast(app, id, Intent(app, InstallResult::class.java), flags)
                    s.commit(cb.intentSender)
                }
                Jay.log("Update v$tag downloaded — waiting for confirmation")
            } catch (e: Exception) {
                Jay.log("Update failed: ${e.message}")
                act.runOnUiThread { toast(act, "Update failed: ${e.message}") }
            }
        }.start()
    }

    /** Receives the package installer's answer; shows the system "Update this app?" prompt when asked. */
    class InstallResult : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (val st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    }
                    confirm?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
                PackageInstaller.STATUS_SUCCESS -> Jay.log("Update installed")
                else -> Jay.log("Update not installed ($st): ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
            }
        }
    }

    private fun toast(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_LONG).show()

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = true
        setRequestProperty("User-Agent", "jay-android/${BuildConfig.VERSION_NAME}")
        setRequestProperty("Accept", "application/vnd.github+json")
    }

    private fun get(url: String): String {
        val c = open(url)
        try {
            if (c.responseCode == 404) throw IllegalStateException("no releases yet")
            if (c.responseCode != 200) throw IllegalStateException("GitHub said ${c.responseCode}")
            return c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    private fun download(url: String, to: File) {
        val c = open(url)
        c.setRequestProperty("Accept", "application/octet-stream")
        try {
            if (c.responseCode != 200) throw IllegalStateException("download said ${c.responseCode}")
            c.inputStream.use { inp -> to.outputStream().use { inp.copyTo(it) } }
        } finally {
            c.disconnect()
        }
    }
}
