package com.sugaredhat.jay

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class JayApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)!!
        nm.createNotificationChannel(
            NotificationChannel(CH_STATUS, "Connection", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Keeps JAY connected in the background"
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_EVENTS, "From JAY and your PCs", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Clipboard handoffs, pinned text and updates"
            },
        )
    }

    companion object {
        const val CH_STATUS = "status"
        const val CH_EVENTS = "events"
    }
}

/** Reconnects after a reboot or an app update, as long as settings are filled in. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (Prefs(context).configured) JayService.start(context)
    }
}
