package com.veylco.record.overlay

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.veylco.record.capture.AudioMode
import com.veylco.record.ui.PromptActivity
import java.util.Locale
import kotlin.math.abs

class FloatingToolbarManager(
    private val context: Context,
    private val audioMode: AudioMode,
    private val listener: Listener
) {

    interface Listener {
        fun onPauseClicked()
        fun onResumeClicked()
        fun onStopClicked()
        fun onMicMuteToggled(isMuted: Boolean)
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private var countdownTimer: CountDownTimer? = null
    private var countdownView: View? = null

    private var toolbarView: LinearLayout? = null
    private var toolbarParams: WindowManager.LayoutParams? = null
    private var controlsContainer: LinearLayout? = null
    private var timerTextView: TextView? = null
    private var pauseButton: ImageView? = null
    private var muteButton: ImageView? = null
    private var penButton: ImageView? = null
    private var cameraButton: ImageView? = null
    private var collapseButton: ImageView? = null

    private var drawingOverlayView: DrawingOverlayView? = null
    private var drawingBarView: LinearLayout? = null
    private var cameraBubbleContainer: FrameLayout? = null
    private var cameraBubbleView: CameraBubbleView? = null
    private var cameraBubbleParams: WindowManager.LayoutParams? = null

    private var isPaused = false
    private var isMuted = false
    private var isCollapsed = false
    private var isDrawingActive = false
    private var isCameraBubbleActive = false
    private var cameraSizeIndex = 0
    private val cameraSizesDp = intArrayOf(110, 148, 190)

    private var secondsElapsed = 0
    private val timerRunnable = object : Runnable {
        override fun run() {
            if (!isPaused) {
                secondsElapsed++
                updateTimerText()
            }
            handler.postDelayed(this, 1000)
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }

    private fun pillBackground(colorHex: String = "#D91C212B"): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24).toFloat()
            setColor(Color.parseColor(colorHex))
            setStroke(dp(1), Color.parseColor("#33FFFFFF"))
        }
    }

    fun showCountdown(onFinished: () -> Unit) {
        if (!Settings.canDrawOverlays(context)) {
            onFinished()
            return
        }

        cancelCountdown()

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
            setShadowLayer(20f, 0f, 0f, Color.BLACK)
        }

        try {
            windowManager.addView(tvCountdown, params)
            countdownView = tvCountdown
        } catch (_: Exception) {
            onFinished()
            return
        }

        countdownTimer = object : CountDownTimer(3000, 1000) {
            override fun onTick(millisUntilFinished: Long) {
                val sec = (millisUntilFinished / 1000 + 1).toInt().coerceIn(1, 3)
                tvCountdown.text = sec.toString()
            }

            override fun onFinish() {
                removeCountdownView()
                countdownTimer = null
                onFinished()
            }
        }.start()
    }

    private fun cancelCountdown() {
        countdownTimer?.cancel()
        countdownTimer = null
        removeCountdownView()
    }

    private fun removeCountdownView() {
        countdownView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            countdownView = null
        }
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
            x = dp(16)
            y = dp(96)
        }
        toolbarParams = params

        val rootLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBackground()
            setPadding(dp(12), dp(8), dp(12), dp(8))
            elevation = dp(8).toFloat()
        }

        // Red recording dot
        val dotView = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E53935"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginEnd = dp(6)
            }
        }

        val tvTimer = TextView(context).apply {
            text = "00:00"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(0, 0, dp(8), 0)
        }
        timerTextView = tvTimer

        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        controlsContainer = controls

        val iconSize = dp(32)
        val iconPad = dp(6)

        val btnPause = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            setPadding(iconPad, iconPad, iconPad, iconPad)
            setColorFilter(Color.WHITE)
            setImageResource(android.R.drawable.ic_media_pause)
            setOnClickListener {
                if (isPaused) {
                    listener.onResumeClicked()
                } else {
                    listener.onPauseClicked()
                }
            }
        }
        pauseButton = btnPause

        val btnMute = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            setPadding(iconPad, iconPad, iconPad, iconPad)
            setColorFilter(Color.WHITE)
            setImageResource(android.R.drawable.ic_lock_silent_mode_off)
            visibility = if (audioMode == AudioMode.MEDIA_AND_MIC) View.VISIBLE else View.GONE
            setOnClickListener {
                listener.onMicMuteToggled(!isMuted)
            }
        }
        muteButton = btnMute

        val btnPen = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            setPadding(iconPad, iconPad, iconPad, iconPad)
            setColorFilter(Color.WHITE)
            setImageResource(android.R.drawable.ic_menu_edit)
            setOnClickListener { toggleDrawing() }
        }
        penButton = btnPen

        val btnCamera = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            setPadding(iconPad, iconPad, iconPad, iconPad)
            setColorFilter(Color.WHITE)
            setImageResource(android.R.drawable.ic_menu_camera)
            setOnClickListener { toggleCameraBubble() }
        }
        cameraButton = btnCamera

        val btnStop = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            setPadding(iconPad, iconPad, iconPad, iconPad)
            setColorFilter(Color.parseColor("#FF5252"))
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setOnClickListener { listener.onStopClicked() }
        }

        val btnCollapse = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setColorFilter(Color.parseColor("#B3FFFFFF"))
            setImageResource(android.R.drawable.arrow_down_float)
            rotation = 90f
            setOnClickListener { toggleCollapsed() }
        }
        collapseButton = btnCollapse

        controls.addView(btnPause)
        controls.addView(btnMute)
        controls.addView(btnPen)
        controls.addView(btnCamera)
        controls.addView(btnStop)

        rootLayout.addView(dotView)
        rootLayout.addView(tvTimer)
        rootLayout.addView(controls)
        rootLayout.addView(btnCollapse)

        attachDragListener(rootLayout, params, onTap = {
            if (isCollapsed) toggleCollapsed()
        })

        toolbarView = rootLayout
        try {
            windowManager.addView(rootLayout, params)
            secondsElapsed = 0
            handler.postDelayed(timerRunnable, 1000)
        } catch (_: Exception) {
            toolbarView = null
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(
        view: View,
        params: WindowManager.LayoutParams,
        onTap: (() -> Unit)? = null
    ) {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        val slop = dp(6)

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > slop || abs(dy) > slop) moved = true
                    params.x = initialX + dx
                    params.y = initialY + dy
                    try {
                        windowManager.updateViewLayout(view, params)
                    } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onTap?.invoke()
                    true
                }
                else -> false
            }
        }
    }

    private fun toggleCollapsed() {
        isCollapsed = !isCollapsed
        controlsContainer?.visibility = if (isCollapsed) View.GONE else View.VISIBLE
        collapseButton?.rotation = if (isCollapsed) -90f else 90f
        toolbarView?.let { v ->
            toolbarParams?.let { p ->
                try { windowManager.updateViewLayout(v, p) } catch (_: Exception) {}
            }
        }
    }

    fun setPausedState(paused: Boolean) {
        isPaused = paused
        pauseButton?.setImageResource(
            if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause
        )
    }

    fun setMicMutedState(muted: Boolean) {
        isMuted = muted
        muteButton?.setImageResource(
            if (muted) android.R.drawable.ic_lock_silent_mode else android.R.drawable.ic_lock_silent_mode_off
        )
        muteButton?.setColorFilter(if (muted) Color.parseColor("#FF5252") else Color.WHITE)
    }

    private fun updateTimerText() {
        val min = secondsElapsed / 60
        val sec = secondsElapsed % 60
        timerTextView?.text = String.format(Locale.US, "%02d:%02d", min, sec)
    }

    private fun toggleDrawing() {
        isDrawingActive = !isDrawingActive
        penButton?.setColorFilter(if (isDrawingActive) Color.parseColor("#2196F3") else Color.WHITE)

        if (isDrawingActive) {
            if (drawingOverlayView == null) {
                val drawParams = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT
                )
                val overlay = DrawingOverlayView(context)
                drawingOverlayView = overlay
                try {
                    windowManager.addView(overlay, drawParams)
                } catch (_: Exception) {
                    drawingOverlayView = null
                    isDrawingActive = false
                    penButton?.setColorFilter(Color.WHITE)
                    return
                }

                showDrawingBar(overlay)
                bringToolbarToFront()
            }
        } else {
            removeDrawingOverlays()
        }
    }

    private fun showDrawingBar(overlay: DrawingOverlayView) {
        if (drawingBarView != null) return

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBackground("#E61C212B")
            setPadding(dp(12), dp(8), dp(12), dp(8))
            elevation = dp(10).toFloat()
        }

        fun colorDot(color: Int): View = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                marginEnd = dp(8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                setStroke(dp(2), Color.WHITE)
            }
            setOnClickListener { overlay.setPenColor(color) }
        }

        bar.addView(colorDot(Color.parseColor("#FF3B30")))
        bar.addView(colorDot(Color.parseColor("#2196F3")))
        bar.addView(colorDot(Color.WHITE))

        val eraserBtn = TextView(context).apply {
            text = "Eraser"
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { overlay.setEraser() }
        }
        val clearBtn = TextView(context).apply {
            text = "Clear"
            textSize = 12f
            setTextColor(Color.parseColor("#FFB74D"))
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { overlay.clear() }
        }
        val doneBtn = TextView(context).apply {
            text = "Done"
            textSize = 12f
            setTextColor(Color.parseColor("#4FC3F7"))
            setPadding(dp(10), dp(4), dp(6), dp(4))
            setOnClickListener { toggleDrawing() }
        }

        bar.addView(eraserBtn)
        bar.addView(clearBtn)
        bar.addView(doneBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(48)
        }

        drawingBarView = bar
        try {
            windowManager.addView(bar, params)
        } catch (_: Exception) {
            drawingBarView = null
        }
    }

    private fun bringToolbarToFront() {
        val tb = toolbarView ?: return
        val params = toolbarParams ?: return
        try {
            windowManager.removeView(tb)
            windowManager.addView(tb, params)
        } catch (_: Exception) {}
    }

    private fun removeDrawingOverlays() {
        drawingBarView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            drawingBarView = null
        }
        drawingOverlayView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            drawingOverlayView = null
        }
    }

    fun enableCameraBubbleIfPermitted() {
        if (!isCameraBubbleActive) {
            toggleCameraBubble()
        }
    }

    private fun toggleCameraBubble() {
        if (!isCameraBubbleActive) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED
            ) {
                Toast.makeText(context, "Grant camera permission for selfie bubble", Toast.LENGTH_SHORT).show()
                val intent = Intent(context, PromptActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra(PromptActivity.EXTRA_REQUEST_CAMERA, true)
                }
                try { context.startActivity(intent) } catch (_: Exception) {}
                return
            }

            isCameraBubbleActive = true
            cameraButton?.setColorFilter(Color.parseColor("#2196F3"))
            showCameraBubble()
        } else {
            isCameraBubbleActive = false
            cameraButton?.setColorFilter(Color.WHITE)
            removeCameraBubble()
        }
    }

    private fun showCameraBubble() {
        if (cameraBubbleContainer != null) return

        val sizePx = dp(cameraSizesDp[cameraSizeIndex])
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = dp(20)
            y = dp(96)
        }
        cameraBubbleParams = params

        val container = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
                setStroke(dp(2), Color.parseColor("#CCFFFFFF"))
            }
            setPadding(dp(2), dp(2), dp(2), dp(2))
            elevation = dp(10).toFloat()
        }

        val cameraView = CameraBubbleView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        container.addView(cameraView)

        // Drag to move, tap to cycle size (Small -> Medium -> Large)
        attachDragListener(container, params, onTap = {
            cameraSizeIndex = (cameraSizeIndex + 1) % cameraSizesDp.size
            val nextPx = dp(cameraSizesDp[cameraSizeIndex])
            params.width = nextPx
            params.height = nextPx
            try { windowManager.updateViewLayout(container, params) } catch (_: Exception) {}
        })

        cameraBubbleView = cameraView
        cameraBubbleContainer = container

        try {
            windowManager.addView(container, params)
        } catch (_: Exception) {
            cameraView.stopCamera()
            cameraBubbleView = null
            cameraBubbleContainer = null
            isCameraBubbleActive = false
            cameraButton?.setColorFilter(Color.WHITE)
        }
    }

    private fun removeCameraBubble() {
        cameraBubbleView?.stopCamera()
        cameraBubbleView = null
        cameraBubbleContainer?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            cameraBubbleContainer = null
        }
    }

    fun dismiss() {
        cancelCountdown()
        handler.removeCallbacks(timerRunnable)
        removeDrawingOverlays()
        removeCameraBubble()
        toolbarView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            toolbarView = null
        }
        toolbarParams = null
        controlsContainer = null
        timerTextView = null
        pauseButton = null
        muteButton = null
        penButton = null
        cameraButton = null
        collapseButton = null
    }
}
