package com.example.nextgit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.widget.FrameLayout

/** Latar kotak-kotak lembut di belakang seluruh layar. */
class GridFrame @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val density = resources.displayMetrics.density
    private val step = 36f * density
    private val line = Paint().apply {
        color = 0xFFDDD6FF.toInt()
        strokeWidth = 2f * density
    }

    init {
        setWillNotDraw(false)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        var x = 0f
        while (x < w) {
            canvas.drawLine(x, 0f, x, h, line)
            x += step
        }
        var y = 0f
        while (y < h) {
            canvas.drawLine(0f, y, w, y, line)
            y += step
        }
    }
}
