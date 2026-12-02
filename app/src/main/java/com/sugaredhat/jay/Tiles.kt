package com.sugaredhat.jay

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Shared behaviour: toggle an overlay from the quick-settings panel. */
abstract class OverlayTile : TileService() {
    abstract val isOn: Boolean
    abstract val op: String

    override fun onStartListening() {
        super.onStartListening()
        render(isOn)
    }

    override fun onClick() {
        super.onClick()
        if (!Settings.canDrawOverlays(this)) {
            openApp(); return
        }
        JayService.overlay(this, op)
        render(!isOn)
    }

    private fun render(on: Boolean) {
        val t = qsTile ?: return
        t.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(i)
        }
    }
}

class TraceTile : OverlayTile() {
    override val isOn get() = Jay.traceOn
    override val op = JayService.OV_TOGGLE
}

class BoardTile : OverlayTile() {
    override val isOn get() = Jay.boardOn
    override val op = JayService.OV_BOARD_TOGGLE
}
