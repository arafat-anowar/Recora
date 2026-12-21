package com.arafat.recora.overlay

import android.content.Context
import android.graphics.*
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

    private val paint = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    data class ColoredPath(val path: Path, val color: Int, val strokeWidth: Float, val isEraser: Boolean)

    fun setPenColor(color: Int) {
        isEraser = false
        currentColor = color
        currentStrokeWidth = 12f
    }

    fun setEraser() {
        isEraser = true
        currentStrokeWidth = 40f
    }

    fun clear() {
        paths.clear()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (cp in paths) {
            paint.color = if (cp.isEraser) Color.TRANSPARENT else cp.color
            paint.strokeWidth = cp.strokeWidth
            paint.xfermode = if (cp.isEraser) PorterDuffXfermode(PorterDuff.Mode.CLEAR) else null
            canvas.drawPath(cp.path, paint)
        }
        if (!currentPath.isEmpty) {
            paint.color = if (isEraser) Color.TRANSPARENT else currentColor
            paint.strokeWidth = currentStrokeWidth
            paint.xfermode = if (isEraser) PorterDuffXfermode(PorterDuff.Mode.CLEAR) else null
            canvas.drawPath(currentPath, paint)
        }
    }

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
            MotionEvent.ACTION_UP -> {
                paths.add(ColoredPath(currentPath, currentColor, currentStrokeWidth, isEraser))
                currentPath = Path()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
