package com.example.nextgit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.widget.FrameLayout

/** Header bergaris diagonal dengan garis hitam tebal di bawahnya. */
class StripeFrame @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val density = resources.displayMetrics.density
    private val gap = 30f * density
    private val stripe = Paint().apply {
        color = 0xFFF1EDFF.toInt()
        strokeWidth = 13f * density
    }
    private val ink = Paint().apply {
        color = 0xFF141414.toInt()
        strokeWidth = 4f * density
    }

    init {
        setWillNotDraw(false)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        var x = -h
        while (x < w) {
            canvas.drawLine(x, h, x + h, 0f, stripe)
            x += gap
        }
        val y = h - ink.strokeWidth / 2f
        canvas.drawLine(0f, y, w, y, ink)
    }
}
