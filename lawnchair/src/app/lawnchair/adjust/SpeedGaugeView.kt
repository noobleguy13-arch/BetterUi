/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.lawnchair.adjust

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** A speedometer-style half dial, 0 (very slow) to 100 (very fast). Drag the needle. */
class SpeedGaugeView(context: Context) : View(context) {

    var value = 50
        set(v) {
            field = v.coerceIn(0, 100)
            invalidate()
        }
    var onChange: ((Int) -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val colors = intArrayOf(0xFF43A047.toInt(), 0xFFC0CA33.toInt(), 0xFFFDD835.toInt(), 0xFFFB8C00.toInt(), 0xFFE53935.toInt())
    private val labels = arrayOf("VERY SLOW", "SLOW", "MODERATE", "FAST", "VERY FAST")
    private val band = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
    }
    private val needle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.RED }
    private val oval = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (w * 0.56f).toInt())
    }

    private val cx get() = width / 2f
    private val cy get() = height - 14 * dp
    private val radius get() = min(width / 2f - 8 * dp, cy - 8 * dp)

    override fun onDraw(canvas: Canvas) {
        val r = radius
        val bw = r * 0.32f
        band.strokeWidth = bw
        val rb = r - bw / 2f
        oval.set(cx - rb, cy - rb, cx + rb, cy + rb)
        for (i in 0..4) {
            band.color = colors[i]
            canvas.drawArc(oval, 180f + i * 36f, 36.5f, false, band)
        }
        // Labels along the band.
        text.textSize = bw * 0.26f
        for (i in 0..4) {
            val a = Math.toRadians((180 + i * 36 + 18).toDouble())
            val x = cx + cos(a).toFloat() * rb
            val y = cy + sin(a).toFloat() * rb
            canvas.save()
            canvas.rotate(-90f + i * 36f + 18f, x, y)
            canvas.drawText(labels[i], x, y - (text.descent() + text.ascent()) / 2f, text)
            canvas.restore()
        }
        // Ticks inside the band.
        val ri = r - bw - 6 * dp
        for (i in 0..20) {
            val a = Math.toRadians((180 + i * 9).toDouble())
            val len = if (i % 5 == 0) 12 * dp else 7 * dp
            tick.strokeWidth = if (i % 5 == 0) 2.5f * dp else 1.5f * dp
            canvas.drawLine(
                cx + cos(a).toFloat() * ri, cy + sin(a).toFloat() * ri,
                cx + cos(a).toFloat() * (ri - len), cy + sin(a).toFloat() * (ri - len),
                tick,
            )
        }
        // Needle.
        val a = Math.toRadians((180 + value * 1.8).toDouble())
        needle.strokeWidth = 5 * dp
        needle.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(cx, cy, cx + cos(a).toFloat() * (r - bw * 0.4f), cy + sin(a).toFloat() * (r - bw * 0.4f), needle)
        canvas.drawCircle(cx, cy, 8 * dp, needle)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent.requestDisallowInterceptTouchEvent(true)
                var deg = Math.toDegrees(atan2((event.y - cy).toDouble(), (event.x - cx).toDouble()))
                // atan2 gives -180..180 with up = -90; the dial runs from -180 (left) to 0 (right).
                if (deg > 90) deg -= 360
                val v = ((deg + 180) / 1.8).toInt().coerceIn(0, 100)
                if (v != value) {
                    value = v
                    onChange?.invoke(v)
                }
            }
        }
        return true
    }
}
