package com.arafat.recora.tile

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.arafat.recora.R
import com.arafat.recora.service.RecordingService
import com.arafat.recora.ui.PromptActivity

class RecoraTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTileState()
    }

    override fun onClick() {
        super.onClick()
        if (RecordingService.isRunning) {
            val stopIntent = Intent(this, RecordingService::class.java).apply {
                action = RecordingService.ACTION_STOP
            }
            startService(stopIntent)
            updateTileState()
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

    private fun updateTileState() {
        val tile = qsTile ?: return
        if (RecordingService.isRunning) {
            tile.state = Tile.STATE_ACTIVE
            tile.label = getString(R.string.tile_label_recording)
            tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_record)
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.label = getString(R.string.tile_label)
            tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_record)
        }
        tile.updateTile()
    }

    companion object {
        fun requestTileUpdate(service: TileService) {
            service.qsTile?.let {
                it.state = if (RecordingService.isRunning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                it.updateTile()
            }
        }
    }
}
