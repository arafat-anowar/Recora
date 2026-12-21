package com.arafat.recora.service

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.arafat.recora.R
import com.arafat.recora.capture.AudioMode
import com.arafat.recora.capture.ScreenRecorderEngine
import com.arafat.recora.overlay.FloatingToolbarManager

class RecordingService : Service(), FloatingToolbarManager.Listener {

    private var recorderEngine: ScreenRecorderEngine? = null
    private var toolbarManager: FloatingToolbarManager? = null
    private var mediaProjection: MediaProjection? = null

    private var audioMode: AudioMode = AudioMode.MEDIA_SOUNDS

    @Suppress("DEPRECATION")
    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF,
                Intent.ACTION_DEVICE_STORAGE_LOW -> {
                    stopRecording()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_DEVICE_STORAGE_LOW)
        }
        registerReceiver(systemReceiver, filter)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val modeId = intent.getStringExtra(EXTRA_AUDIO_MODE)
                audioMode = AudioMode.fromId(modeId)

                if (resultCode == Activity.RESULT_OK && resultData != null) {
                    startRecording(resultCode, resultData)
                } else {
                    stopSelf()
                }
            }
            ACTION_PAUSE -> recorderEngine?.pause()
            ACTION_RESUME -> recorderEngine?.resume()
            ACTION_STOP -> stopRecording()
        }
        return START_NOT_STICKY
    }

    private fun startRecording(resultCode: Int, resultData: Intent) {
        val notification = createNotification()
        val fgType = if (audioMode == AudioMode.MEDIA_AND_MIC) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }

        startForeground(NOTIFICATION_ID, notification, fgType)
        isRunning = true

        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = projectionManager.getMediaProjection(resultCode, resultData)

        toolbarManager = FloatingToolbarManager(this, this)
        toolbarManager?.showCountdown {
            mediaProjection?.let { projection ->
                recorderEngine = ScreenRecorderEngine(
                    context = this,
                    mediaProjection = projection,
                    audioMode = audioMode,
                    onStopCallback = { stopRecording() }
                )
                recorderEngine?.start()
                toolbarManager?.showToolbar()
            }
        }
    }

    private fun stopRecording() {
        if (!isRunning) return
        isRunning = false

        toolbarManager?.dismiss()
        recorderEngine?.stop()
        mediaProjection?.stop()

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(systemReceiver)
        } catch (_: Exception) {}
        stopRecording()
        super.onDestroy()
    }

    // FloatingToolbarManager Listener Callbacks
    override fun onPauseClicked() {
        recorderEngine?.pause()
    }

    override fun onResumeClicked() {
        recorderEngine?.resume()
    }

    override fun onStopClicked() {
        stopRecording()
    }

    override fun onMicMuteToggled(isMuted: Boolean) {
        recorderEngine?.setMicMuted(isMuted)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Screen Recording Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows recording status and controls"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        val stopIntent = Intent(this, RecordingService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Screen recording active")
            .setContentText("Recording screen and audio")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPendingIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "recora_recording_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.arafat.recora.action.START"
        const val ACTION_PAUSE = "com.arafat.recora.action.PAUSE"
        const val ACTION_RESUME = "com.arafat.recora.action.RESUME"
        const val ACTION_STOP = "com.arafat.recora.action.STOP"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_AUDIO_MODE = "extra_audio_mode"

        var isRunning: Boolean = false
    }
}
