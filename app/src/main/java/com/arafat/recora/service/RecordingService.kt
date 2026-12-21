package com.arafat.recora.service

import android.app.Service
import android.content.Intent
import android.os.IBinder

class RecordingService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            isRunning = false
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        const val ACTION_STOP = "com.arafat.recora.action.STOP"
        var isRunning: Boolean = false
    }
}
