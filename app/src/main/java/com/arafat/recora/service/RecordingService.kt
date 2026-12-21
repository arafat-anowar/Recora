package com.arafat.recora.service

import android.app.Service
import android.content.Intent
import android.os.IBinder

class RecordingService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                isRunning = true
            }
            ACTION_STOP -> {
                isRunning = false
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    companion object {
        const val ACTION_START = "com.arafat.recora.action.START"
        const val ACTION_STOP = "com.arafat.recora.action.STOP"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_AUDIO_MODE = "extra_audio_mode"

        var isRunning: Boolean = false
    }
}
