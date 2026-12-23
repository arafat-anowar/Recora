package com.veylco.record.service

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.veylco.record.R
import com.veylco.record.capture.AudioMode
import com.veylco.record.capture.ScreenRecorderEngine
import com.veylco.record.overlay.FloatingToolbarManager
import com.veylco.record.tile.RecoraTileService
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class RecordingService : Service(), FloatingToolbarManager.Listener {

    private var recorderEngine: ScreenRecorderEngine? = null
    private var toolbarManager: FloatingToolbarManager? = null
    private var mediaProjection: MediaProjection? = null

    private var audioMode: AudioMode = AudioMode.MEDIA_SOUNDS
    private var isPaused = false
    private var isMicMuted = false
    private var recordingBaseTimeMs = 0L
    private var pausedAtMs = 0L
    private var hasStartedEngine = false

    private val isStopping = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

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

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_DEVICE_STORAGE_LOW)
        }
        ContextCompat.registerReceiver(
            this,
            systemReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (isRunning) {
                    return START_NOT_STICKY
                }
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                val modeId = intent.getStringExtra(EXTRA_AUDIO_MODE)
                audioMode = AudioMode.fromId(modeId)

                startForegroundSafely()

                if (resultCode == Activity.RESULT_OK && resultData != null) {
                    startRecording(resultCode, resultData)
                } else {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            ACTION_PAUSE -> {
                if (isRunning && hasStartedEngine && !isPaused) {
                    setPaused(true)
                }
            }
            ACTION_RESUME -> {
                if (isRunning && hasStartedEngine && isPaused) {
                    setPaused(false)
                }
            }
            ACTION_TOGGLE_MUTE -> {
                if (isRunning && audioMode == AudioMode.MEDIA_AND_MIC) {
                    setMicMuted(!isMicMuted)
                }
            }
            ACTION_OPEN_CAMERA -> {
                if (isRunning) {
                    toolbarManager?.enableCameraBubbleIfPermitted()
                }
            }
            ACTION_STOP -> stopRecording()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundSafely() {
        val hasMicPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val fgType = if (audioMode == AudioMode.MEDIA_AND_MIC && hasMicPermission) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }

        val notification = createNotification(isCountingDown = true)
        startForeground(NOTIFICATION_ID, notification, fgType)
    }

    private fun startRecording(resultCode: Int, resultData: Intent) {
        isStopping.set(false)
        isPaused = false
        isMicMuted = false
        hasStartedEngine = false
        isRunning = true
        RecoraTileService.requestTileUpdate(this)

        val projection = try {
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionManager.getMediaProjection(resultCode, resultData)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get MediaProjection", e)
            showToast("Could not start screen capture")
            stopRecording()
            return
        }

        if (projection == null) {
            showToast("Screen capture permission was not granted")
            stopRecording()
            return
        }

        mediaProjection = projection
        toolbarManager = FloatingToolbarManager(this, audioMode, this)

        toolbarManager?.showCountdown {
            // Abort if stopped during countdown
            if (!isRunning || isStopping.get()) return@showCountdown

            mainHandler.postDelayed({
                if (!isRunning || isStopping.get()) return@postDelayed

                try {
                    val engine = ScreenRecorderEngine(
                        context = this,
                        mediaProjection = projection,
                        audioMode = audioMode,
                        onStopCallback = {
                            mainHandler.post { stopRecording() }
                        }
                    )
                    recorderEngine = engine
                    engine.start()
                    hasStartedEngine = true
                    recordingBaseTimeMs = System.currentTimeMillis()
                    updateNotification(isCountingDown = false)
                    toolbarManager?.showToolbar()
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start ScreenRecorderEngine", e)
                    showToast("Recording failed: ${e.message ?: "encoder error"}")
                    stopRecording()
                }
            }, 120L)
        }
    }

    private fun setPaused(paused: Boolean) {
        if (isPaused == paused) return
        isPaused = paused
        if (paused) {
            pausedAtMs = System.currentTimeMillis()
            recorderEngine?.pause()
        } else {
            if (pausedAtMs > 0L) {
                recordingBaseTimeMs += (System.currentTimeMillis() - pausedAtMs)
                pausedAtMs = 0L
            }
            recorderEngine?.resume()
        }
        toolbarManager?.setPausedState(paused)
        updateNotification(isCountingDown = false)
    }

    private fun setMicMuted(muted: Boolean) {
        if (isMicMuted == muted) return
        isMicMuted = muted
        recorderEngine?.setMicMuted(muted)
        toolbarManager?.setMicMutedState(muted)
        updateNotification(isCountingDown = false)
    }

    private fun stopRecording() {
        if (!isStopping.compareAndSet(false, true)) return
        isRunning = false
        hasStartedEngine = false
        RecoraTileService.requestTileUpdate(this)

        mainHandler.post {
            toolbarManager?.dismiss()
            toolbarManager = null
        }

        val engineToStop = recorderEngine
        recorderEngine = null
        val projectionToStop = mediaProjection
        mediaProjection = null

        thread(name = "RecoraServiceStop") {
            try {
                engineToStop?.stop()
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping recorderEngine: ${e.message}")
            }
            try {
                projectionToStop?.stop()
            } catch (_: Exception) {}

            mainHandler.post {
                RecoraTileService.requestTileUpdate(this@RecordingService)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(systemReceiver)
        } catch (_: Exception) {}
        if (isRunning) {
            stopRecording()
        } else {
            toolbarManager?.dismiss()
            toolbarManager = null
            RecoraTileService.requestTileUpdate(this)
        }
        super.onDestroy()
    }

    // FloatingToolbarManager.Listener
    override fun onPauseClicked() {
        setPaused(true)
    }

    override fun onResumeClicked() {
        setPaused(false)
    }

    override fun onStopClicked() {
        stopRecording()
    }

    override fun onMicMuteToggled(isMuted: Boolean) {
        setMicMuted(isMuted)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Screen Recording",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows recording status and controls"
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(isCountingDown: Boolean) {
        if (!isRunning) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, createNotification(isCountingDown))
    }

    private fun createNotification(isCountingDown: Boolean): Notification {
        val stopIntent = Intent(this, RecordingService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_record)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (isCountingDown) {
            builder.setContentTitle("Starting screen recording…")
            builder.setContentText("Get ready")
        } else if (isPaused) {
            builder.setContentTitle("Recording paused")
            builder.setContentText("Tap Resume to continue")
            builder.setUsesChronometer(false)

            val resumeIntent = Intent(this, RecordingService::class.java).apply { action = ACTION_RESUME }
            val resumePendingIntent = PendingIntent.getService(
                this, 2, resumeIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(android.R.drawable.ic_media_play, "Resume", resumePendingIntent)
        } else {
            builder.setContentTitle("Recording screen")
            builder.setContentText(
                when (audioMode) {
                    AudioMode.NO_SOUND -> "No sound"
                    AudioMode.MEDIA_SOUNDS -> "Media sounds"
                    AudioMode.MEDIA_AND_MIC -> if (isMicMuted) "Media sounds (mic muted)" else "Media sounds & mic"
                }
            )
            if (recordingBaseTimeMs > 0L) {
                builder.setWhen(recordingBaseTimeMs)
                builder.setShowWhen(true)
                builder.setUsesChronometer(true)
            }

            val pauseIntent = Intent(this, RecordingService::class.java).apply { action = ACTION_PAUSE }
            val pausePendingIntent = PendingIntent.getService(
                this, 3, pauseIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(android.R.drawable.ic_media_pause, "Pause", pausePendingIntent)
        }

        if (!isCountingDown && audioMode == AudioMode.MEDIA_AND_MIC) {
            val muteIntent = Intent(this, RecordingService::class.java).apply { action = ACTION_TOGGLE_MUTE }
            val mutePendingIntent = PendingIntent.getService(
                this, 4, muteIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                if (isMicMuted) android.R.drawable.ic_lock_silent_mode else android.R.drawable.ic_lock_silent_mode_off,
                if (isMicMuted) "Unmute" else "Mute",
                mutePendingIntent
            )
        }

        builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPendingIntent)
        return builder.build()
    }

    private fun showToast(message: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val TAG = "RecordingService"
        const val CHANNEL_ID = "recora_recording_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.veylco.record.action.START"
        const val ACTION_PAUSE = "com.veylco.record.action.PAUSE"
        const val ACTION_RESUME = "com.veylco.record.action.RESUME"
        const val ACTION_TOGGLE_MUTE = "com.veylco.record.action.TOGGLE_MUTE"
        const val ACTION_OPEN_CAMERA = "com.veylco.record.action.OPEN_CAMERA"
        const val ACTION_STOP = "com.veylco.record.action.STOP"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_AUDIO_MODE = "extra_audio_mode"

        @Volatile
        var isRunning: Boolean = false
    }
}
