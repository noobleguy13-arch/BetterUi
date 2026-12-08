package io.betterui.irtest

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/** Rolling plot of centre brightness. Red points: emitter on. Grey points: emitter off. */
class GraphView(context: Context) : View(context) {
    private val cap = 300
    private val values = DoubleArray(cap)
    private val states = BooleanArray(cap)
    private var count = 0
    private var head = 0

    private val bg = Paint().apply { color = Color.argb(140, 0, 0, 0) }
    private val onPaint = Paint().apply { color = Color.rgb(255, 80, 80); strokeWidth = 5f }
    private val offPaint = Paint().apply { color = Color.rgb(170, 170, 170); strokeWidth = 5f }
    private val text = Paint().apply { color = Color.WHITE; textSize = 26f; isAntiAlias = true }

    fun add(v: Double, on: Boolean) {
        values[head] = v
        states[head] = on
        head = (head + 1) % cap
        if (count < cap) count++
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bg)
        if (count < 2) return
        var lo = Double.MAX_VALUE
        var hi = -Double.MAX_VALUE
        for (i in 0 until count) {
            val v = values[(head - count + i + cap) % cap]
            if (v < lo) lo = v
            if (v > hi) hi = v
        }
        val span = (hi - lo).coerceAtLeast(1.0)
        val pad = 8f
        for (i in 0 until count) {
            val idx = (head - count + i + cap) % cap
            val x = i.toFloat() / (cap - 1) * width
            val y = (height - pad - ((values[idx] - lo) / span * (height - 2 * pad))).toFloat()
            canvas.drawPoint(x, y, if (states[idx]) onPaint else offPaint)
        }
        canvas.drawText("Y %.1f..%.1f   red = emitter on, grey = off".format(lo, hi), 12f, 30f, text)
    }
}
