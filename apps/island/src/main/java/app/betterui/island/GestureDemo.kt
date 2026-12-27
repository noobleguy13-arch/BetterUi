/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.Choreographer
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Shows how a shake action is done, over and over: the phone from behind chops or twists twice and
 * its light comes on. It also feels for the real gesture while on screen, so it can be tried
 * before it is turned on; a hit lights the phone up and says so.
 */
@SuppressLint("ViewConstructor")
class GestureDemo(context: Context, private val gesture: ShakeSense.Gesture) : View(context), Choreographer.FrameCallback {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private val sense = ShakeSense(context) { if (it == gesture) hit() }
    private val light = Spring(0f, epsilon = 0.002f).apply { tune(0.35f, 0.15f) }
    private var running = false
    private var last = 0L
    private var hitAt = -10f
    private val moves get() = ValueAnimator.areAnimatorsEnabled()

    /** Seconds since the loop began. */
    var clock = 0f

    init {
        contentDescription = if (gesture == ShakeSense.Gesture.CHOP) tr(R.string.animation_chop_twice_with_the_phone) else tr(R.string.animation_twist_your_wrist_twice)
    }

    private fun hit() {
        hitAt = clock
        // With the move turned on, the service is feeling it too and gives the right buzz itself.
        val key = if (gesture == ShakeSense.Gesture.CHOP) Prefs.SHAKE_TORCH else Prefs.SHAKE_FLICK
        val p = Prefs.get(context)
        if (IslandAccessibilityService.instance == null || !Prefs.master(p) || !p.getBoolean(key, false)) ShakeSense.buzz(context)
        invalidate()
    }

    private val justHit get() = clock - hitAt < 2f

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (210 * dp).toInt())

    override fun onVisibilityAggregated(visible: Boolean) {
        super.onVisibilityAggregated(visible)
        if (visible == running) return
        running = visible
        last = 0L
        Choreographer.getInstance().removeFrameCallback(this)
        if (visible) {
            sense.listen(chops = true, flicks = true)
            Choreographer.getInstance().postFrameCallback(this)
        } else {
            sense.stop()
        }
    }

    override fun doFrame(t: Long) {
        if (!running) return
        val dt = if (last == 0L) 0f else ((t - last) / 1e9f).coerceIn(0f, 0.05f)
        last = t
        advance(dt)
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun advance(dt: Float) {
        clock += dt
        light.target = if (justHit || (clock % LOOP) in LIT..OUT) 1f else 0f
        light.step(dt)
        invalidate()
    }

    /** Out and back once, starting at [at]: 0, up to 1, and 0 again, soft at both ends. */
    private fun swing(t: Float, at: Float, long: Float): Float {
        val u = ((t - at) / long).coerceIn(0f, 1f)
        return ((1 - cos(2 * PI * u)) / 2).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        val t = clock % LOOP
        val still = justHit || !moves
        val swing = if (still) 0f else swing(t, 0.5f, 0.36f) + swing(t, 0.9f, 0.36f)
        val cx = width / 2f
        val cy = 88f * dp
        if (gesture == ShakeSense.Gesture.CHOP) {
            // Pivots low, like from the elbow. Fainter copies trail behind the fast part.
            for (i in 3 downTo 0) {
                val s = if (i == 0 || still) swing else swing(t - 0.022f * i, 0.5f, 0.36f) + swing(t - 0.022f * i, 0.9f, 0.36f)
                if (i > 0 && abs(s - swing) < 0.02f) continue
                canvas.save()
                canvas.rotate(-14f + 58f * s, cx, cy + 105f * dp)
                phone(canvas, cx, cy, 1f, if (i == 0) 1f else 0.16f / i)
                canvas.restore()
            }
        } else {
            val turn = (80f * swing) * PI.toFloat() / 180f
            // Small arcs beside the phone say which way it turns.
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.5f * dp
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = OneUi.BLUE
            paint.alpha = (60 + 160 * swing).toInt().coerceAtMost(255)
            rect.set(cx - 62 * dp, cy + 44 * dp, cx + 62 * dp, cy + 84 * dp)
            canvas.drawArc(rect, 25f, 130f, false, paint)
            paint.style = Paint.Style.FILL
            canvas.save()
            canvas.rotate(-6f, cx, cy)
            phone(canvas, cx + 8f * dp * sin(turn), cy, cos(turn).coerceAtLeast(0.08f), 1f)
            canvas.restore()
        }
        label.color = if (justHit) OneUi.BLUE else OneUi.SECONDARY
        canvas.drawText(if (justHit) tr(R.string.got_it) else tr(R.string.try_it_now_with_your_phone), cx, height - 14f * dp, label)
    }

    /** The phone from behind, [wide] as seen while it turns; its light follows [light]. */
    private fun phone(canvas: Canvas, cx: Float, cy: Float, wide: Float, strength: Float) {
        val hw = 32f * dp * wide
        val hh = 62f * dp
        val r = 11f * dp
        val a = (255 * strength).toInt()
        fun shade(c: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
        rect.set(cx - hw, cy - hh, cx + hw, cy + hh)
        paint.color = shade(0xFF5B6272.toInt())
        canvas.drawRoundRect(rect, r * wide.coerceAtLeast(0.3f), r, paint)
        val edge = 1.5f * dp
        rect.inset(edge * wide, edge)
        paint.color = shade(0xFF2A2F3A.toInt())
        canvas.drawRoundRect(rect, (r - edge) * wide.coerceAtLeast(0.3f), r - edge, paint)
        if (strength < 1f) return
        fun oval(x: Float, y: Float, size: Float, c: Int) {
            paint.color = c
            rect.set(cx + x * dp * wide - size * dp * wide, cy + (y - size) * dp, cx + x * dp * wide + size * dp * wide, cy + (y + size) * dp)
            canvas.drawOval(rect, paint)
        }
        for (i in 0..2) {
            val y = -46f + 19f * i
            oval(-17f, y, 7.5f, 0xFF14171D.toInt())
            oval(-17f, y, 3.4f, 0xFF39435A.toInt())
        }
        val on = light.value.coerceIn(0f, 1.2f)
        oval(-1f, -46f, 3f, if (on > 0.5f) Color.WHITE else 0xFF8A8F9A.toInt())
        if (on < 0.01f) return
        val gx = cx - dp * wide
        val gy = cy - 46f * dp
        val gr = 74f * dp * on
        val k = on.coerceAtMost(1f)
        paint.shader = RadialGradient(
            gx, gy, gr,
            intArrayOf(Color.argb((235 * k).toInt(), 255, 250, 232), Color.argb((90 * k).toInt(), 255, 236, 190), Color.TRANSPARENT),
            floatArrayOf(0f, 0.25f, 1f), Shader.TileMode.CLAMP,
        )
        paint.alpha = 255
        canvas.drawCircle(gx, gy, gr, paint)
        paint.shader = null
    }

    private companion object {
        const val LOOP = 3.4f
        /** The light comes on as the second move ends, and goes out before the loop starts over. */
        const val LIT = 1.22f
        const val OUT = 2.7f
    }
}
