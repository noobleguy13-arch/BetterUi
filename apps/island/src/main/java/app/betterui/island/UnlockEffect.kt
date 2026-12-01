/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import kotlin.math.hypot

/**
 * A short effect drawn over the home screen as the phone unlocks. The stock unlock animation still
 * runs underneath (that part belongs to the system); this only adds a layer on top for half a
 * second. The window never takes touches and removes itself even if the animation never runs.
 */
object UnlockEffect {
    private const val DURATION_MS = 560L
    private val handler = Handler(Looper.getMainLooper())
    private var current: View? = null

    fun play(context: Context) {
        val kind = Prefs.get(context).getString(Prefs.UNLOCK_EFFECT, Prefs.UNLOCK_NONE) ?: Prefs.UNLOCK_NONE
        if (kind == Prefs.UNLOCK_NONE || !Prefs.master(Prefs.get(context))) return
        val wm = context.getSystemService(WindowManager::class.java)
        current?.let { old -> runCatching { wm.removeViewImmediate(old) } }
        val v = EffectView(context, kind)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }
        if (runCatching { wm.addView(v, lp) }.isFailure) return
        current = v
        val remove = Runnable {
            runCatching { if (v.isAttachedToWindow) wm.removeViewImmediate(v) }
            if (current === v) current = null
        }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = DURATION_MS
            interpolator = PathInterpolator(0.22f, 0.25f, 0f, 1f)
            addUpdateListener { v.t = it.animatedValue as Float; v.invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) = remove.run()
            })
            start()
        }
        // Safety: gone even if no frame ever arrives.
        handler.postDelayed(remove, DURATION_MS + 400L)
    }

    private class EffectView(context: Context, private val kind: String) : View(context) {
        /** Progress, 0 (covered) to 1 (home fully shown). */
        var t = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            when (kind) {
                // Out of the dark: the home screen brightens in.
                Prefs.UNLOCK_FADE -> {
                    paint.shader = null
                    paint.color = Color.argb(((1f - t) * 255).toInt(), 0, 0, 0)
                    canvas.drawRect(0f, 0f, w, h, paint)
                }
                // Opens from the fingerprint sensor in a growing circle.
                Prefs.UNLOCK_IRIS -> {
                    val cx = w / 2f
                    val cy = h * 0.82f
                    val r = hypot(maxOf(cx, w - cx), maxOf(cy, h - cy)) * t
                    path.reset()
                    path.fillType = Path.FillType.EVEN_ODD
                    path.addRect(0f, 0f, w, h, Path.Direction.CW)
                    path.addCircle(cx, cy, r, Path.Direction.CW)
                    paint.shader = null
                    paint.color = Color.BLACK
                    canvas.drawPath(path, paint)
                }
                // A dark curtain lifts off the top, with a soft edge.
                Prefs.UNLOCK_CURTAIN -> {
                    val edge = h * 0.12f
                    val bottom = (h + edge) * (1f - t)
                    paint.shader = null
                    paint.color = Color.BLACK
                    canvas.drawRect(0f, 0f, w, (bottom - edge).coerceAtLeast(0f), paint)
                    paint.shader = android.graphics.LinearGradient(
                        0f, bottom - edge, 0f, bottom, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP,
                    )
                    canvas.drawRect(0f, bottom - edge, w, bottom, paint)
                }
                // A soft light blooms from the sensor and fades away.
                Prefs.UNLOCK_GLOW -> {
                    val cx = w / 2f
                    val cy = h * 0.82f
                    val r = (h * (0.25f + 0.9f * t)).coerceAtLeast(1f)
                    val a = ((1f - t) * 150).toInt()
                    paint.shader = RadialGradient(
                        cx, cy, r, intArrayOf(Color.argb(a, 255, 255, 255), Color.argb(a / 3, 255, 255, 255), Color.TRANSPARENT),
                        floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
                    )
                    canvas.drawRect(0f, 0f, w, h, paint)
                }
            }
        }
    }
}
