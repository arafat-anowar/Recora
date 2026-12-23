package com.veylco.record.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

class DrawingOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val paths = mutableListOf<ColoredPath>()
    private var currentPath = Path()
    private var currentColor = Color.RED
    private var currentStrokeWidth = 12f
    private var isEraser = false

    private val eraserXfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    private val paint = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    init {
        // Required so PorterDuff.Mode.CLEAR erases to transparent instead of drawing black
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    data class ColoredPath(
        val path: Path,
        val color: Int,
        val strokeWidth: Float,
        val isEraser: Boolean
    )

    fun setPenColor(color: Int) {
        isEraser = false
        currentColor = color
        currentStrokeWidth = 12f
    }

    fun setEraser() {
        isEraser = true
        currentStrokeWidth = 44f
    }

    fun clear() {
        paths.clear()
        currentPath.reset()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (cp in paths) {
            paint.color = if (cp.isEraser) Color.TRANSPARENT else cp.color
            paint.strokeWidth = cp.strokeWidth
            paint.xfermode = if (cp.isEraser) eraserXfermode else null
            canvas.drawPath(cp.path, paint)
        }
        if (!currentPath.isEmpty) {
            paint.color = if (isEraser) Color.TRANSPARENT else currentColor
            paint.strokeWidth = currentStrokeWidth
            paint.xfermode = if (isEraser) eraserXfermode else null
            canvas.drawPath(currentPath, paint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                currentPath = Path()
                currentPath.moveTo(x, y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                currentPath.lineTo(x, y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!currentPath.isEmpty) {
                    paths.add(ColoredPath(currentPath, currentColor, currentStrokeWidth, isEraser))
                }
                currentPath = Path()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
