package com.veylco.record.tile

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.veylco.record.R
import com.veylco.record.service.RecordingService
import com.veylco.record.ui.PromptActivity

class RecoraTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTileState(RecordingService.isRunning)
    }

    override fun onClick() {
        super.onClick()
        if (RecordingService.isRunning) {
            val stopIntent = Intent(this, RecordingService::class.java).apply {
                action = RecordingService.ACTION_STOP
            }
            try {
                startService(stopIntent)
            } catch (_: Exception) {}
            updateTileState(isActive = false)
        } else {
            val promptIntent = Intent(this, PromptActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                promptIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pendingIntent)
        }
    }

    private fun updateTileState(isActive: Boolean) {
        val tile = qsTile ?: return
        if (isActive) {
            tile.state = Tile.STATE_ACTIVE
            tile.label = getString(R.string.tile_label_recording)
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.label = getString(R.string.tile_label)
        }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_record)
        tile.updateTile()
    }

    companion object {
        fun requestTileUpdate(context: Context) {
            try {
                requestListeningState(
                    context,
                    ComponentName(context, RecoraTileService::class.java)
                )
            } catch (_: Exception) {}
        }
    }
}
