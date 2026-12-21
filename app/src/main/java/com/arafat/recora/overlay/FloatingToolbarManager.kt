package com.arafat.recora.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.arafat.recora.R

class FloatingToolbarManager(
    private val context: Context,
    private val listener: Listener
) {

    interface Listener {
        fun onPauseClicked()
        fun onResumeClicked()
        fun onStopClicked()
        fun onMicMuteToggled(isMuted: Boolean)
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var toolbarView: View? = null
    private var drawingOverlayView: DrawingOverlayView? = null
    private var cameraBubbleView: CameraBubbleView? = null

    private var isPaused = false
    private var isMuted = false
    private var isDrawingActive = false
    private var isCameraBubbleActive = false

    private var secondsElapsed = 0
    private val handler = Handler(Looper.getMainLooper())
    private val timerRunnable = object : Runnable {
        override fun run() {
            if (!isPaused) {
                secondsElapsed++
                updateTimerText()
            }
            handler.postDelayed(this, 1000)
        }
    }

    fun showCountdown(onFinished: () -> Unit) {
        if (!Settings.canDrawOverlays(context)) {
            onFinished()
            return
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        val tvCountdown = TextView(context).apply {
            text = "3"
            textSize = 72f
            setTextColor(Color.WHITE)
            setShadowLayer(16f, 0f, 0f, Color.BLACK)
        }

        try {
            windowManager.addView(tvCountdown, params)
        } catch (_: Exception) {
            onFinished()
            return
        }

        object : CountDownTimer(3000, 1000) {
            override fun onTick(millisUntilFinished: Long) {
                val sec = (millisUntilFinished / 1000 + 1).toInt()
                tvCountdown.text = sec.toString()
            }

            override fun onFinish() {
                try {
                    windowManager.removeView(tvCountdown)
                } catch (_: Exception) {}
                onFinished()
            }
        }.start()
    }

    @SuppressLint("ClickableViewAccessibility")
    fun showToolbar() {
        if (!Settings.canDrawOverlays(context) || toolbarView != null) return

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 100
            y = 300
        }

        val rootLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(24, 16, 24, 16)
            setBackgroundColor(Color.parseColor("#CC1E222B"))
            elevation = 16f
        }

        val tvTimer = TextView(context).apply {
            text = "00:00"
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(16, 0, 16, 0)
        }

        val btnPause = ImageView(context).apply {
            setImageResource(android.R.drawable.ic_media_pause)
            setPadding(16, 0, 16, 0)
            setOnClickListener {
                isPaused = !isPaused
                if (isPaused) {
                    setImageResource(android.R.drawable.ic_media_play)
                    listener.onPauseClicked()
                } else {
                    setImageResource(android.R.drawable.ic_media_pause)
                    listener.onResumeClicked()
                }
            }
        }

        val btnStop = ImageView(context).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setPadding(16, 0, 16, 0)
            setOnClickListener {
                listener.onStopClicked()
            }
        }

        val btnMute = ImageView(context).apply {
            setImageResource(android.R.drawable.ic_lock_silent_mode_off)
            setPadding(16, 0, 16, 0)
            setOnClickListener {
                isMuted = !isMuted
                setImageResource(
                    if (isMuted) android.R.drawable.ic_lock_silent_mode
                    else android.R.drawable.ic_lock_silent_mode_off
                )
                listener.onMicMuteToggled(isMuted)
            }
        }

        val btnPen = ImageView(context).apply {
            setImageResource(android.R.drawable.ic_menu_edit)
            setPadding(16, 0, 16, 0)
            setOnClickListener {
                toggleDrawing()
            }
        }

        val btnCamera = ImageView(context).apply {
            setImageResource(android.R.drawable.ic_menu_camera)
            setPadding(16, 0, 16, 0)
            setOnClickListener {
                toggleCameraBubble()
            }
        }

        rootLayout.addView(tvTimer)
        rootLayout.addView(btnPause)
        rootLayout.addView(btnMute)
        rootLayout.addView(btnPen)
        rootLayout.addView(btnCamera)
        rootLayout.addView(btnStop)

        // Make toolbar draggable
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f

        rootLayout.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - touchX).toInt()
                    params.y = initialY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(toolbarView, params)
                    true
                }
                else -> false
            }
        }

        toolbarView = rootLayout
        try {
            windowManager.addView(toolbarView, params)
            handler.post(timerRunnable)
        } catch (_: Exception) {}
    }

    private fun updateTimerText() {
        val min = secondsElapsed / 60
        val sec = secondsElapsed % 60
        val formatted = String.format("%02d:%02d", min, sec)
        (toolbarView as? LinearLayout)?.getChildAt(0)?.let {
            (it as? TextView)?.text = formatted
        }
    }

    private fun toggleDrawing() {
        isDrawingActive = !isDrawingActive
        if (isDrawingActive) {
            if (drawingOverlayView == null) {
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT
                )
                drawingOverlayView = DrawingOverlayView(context)
                try {
                    windowManager.addView(drawingOverlayView, params)
                } catch (_: Exception) {}
            }
        } else {
            drawingOverlayView?.let {
                try { windowManager.removeView(it) } catch (_: Exception) {}
                drawingOverlayView = null
            }
        }
    }

    private fun toggleCameraBubble() {
        isCameraBubbleActive = !isCameraBubbleActive
        if (isCameraBubbleActive) {
            if (cameraBubbleView == null) {
                val size = 280
                val params = WindowManager.LayoutParams(
                    size,
                    size,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                    x = 60
                    y = 200
                }
                cameraBubbleView = CameraBubbleView(context)
                try {
                    windowManager.addView(cameraBubbleView, params)
                } catch (_: Exception) {}
            }
        } else {
            cameraBubbleView?.let {
                it.stopCamera()
                try { windowManager.removeView(it) } catch (_: Exception) {}
                cameraBubbleView = null
            }
        }
    }

    fun dismiss() {
        handler.removeCallbacks(timerRunnable)
        toolbarView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            toolbarView = null
        }
        drawingOverlayView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            drawingOverlayView = null
        }
        cameraBubbleView?.let {
            it.stopCamera()
            try { windowManager.removeView(it) } catch (_: Exception) {}
            cameraBubbleView = null
        }
    }
}
