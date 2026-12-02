/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.PathInterpolator

/**
 * A live sample of the liquid glass settings: a colourful made-up screen with one glass surface
 * on it (the small pill, the open island, a quick panel, the flashlight card). It uses the same
 * glass shader and rim as the real overlays, refracting this drawn screen instead of a capture, so
 * it works without screen capture and follows every slider as it moves.
 */
class GlassPreview(context: Context) : View(context) {
    enum class Shape(val label: String) { PILL("Pill"), OPEN("Expanded"), PANEL("Quick panel"), CARD("Flashlight") }

    private val dp = resources.displayMetrics.density
    private val prefs = Prefs.get(context)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimShader = GlassShader()
    private val loc = IntArray(2)
    private val lastLoc = IntArray(2) { Int.MIN_VALUE }
    private var scene: Bitmap? = null
    private val tmp = RectF()

    var shape = Shape.OPEN
        set(v) {
            if (v == field) return
            from = field
            field = v
            anim.cancel()
            anim.start()
        }
    private var from = Shape.OPEN
    private var t = 1f
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 420
        interpolator = PathInterpolator(0.2f, 0.9f, 0.1f, 1f)
        addUpdateListener {
            t = it.animatedValue as Float
            invalidate()
        }
    }

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, _ ->
        PanelStyle.apply(p)
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        PanelStyle.apply(prefs)
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    override fun onDetachedFromWindow() {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        anim.cancel()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (250 * dp).toInt())
    }

    /** The made-up screen behind the glass: sky, sun, icons and text lines to bend. */
    private fun drawScene(c: Canvas, w: Float, h: Float) {
        paint.shader = LinearGradient(0f, 0f, w * 0.4f, h, intArrayOf(0xFF1B2A6B.toInt(), 0xFF5B2A86.toInt(), 0xFFE0703A.toInt()), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, paint)
        paint.shader = RadialGradient(w * 0.78f, h * 0.3f, 46f * dp, intArrayOf(0xFFFFE6A8.toInt(), 0x00FFE6A8), null, Shader.TileMode.CLAMP)
        c.drawCircle(w * 0.78f, h * 0.3f, 46f * dp, paint)
        paint.shader = null
        // A row of app icons and some lines of text.
        val icon = 44f * dp
        val gap = (w - icon * 4) / 5f
        val colors = intArrayOf(0xFF34C759.toInt(), 0xFF0A84FF.toInt(), 0xFFFF375F.toInt(), 0xFFFFD60A.toInt())
        for (i in 0 until 4) {
            val x = gap + i * (icon + gap)
            tmp.set(x, h - icon - 22f * dp, x + icon, h - 22f * dp)
            paint.color = colors[i]
            c.drawRoundRect(tmp, icon * 0.3f, icon * 0.3f, paint)
        }
        paint.color = 0xCCFFFFFF.toInt()
        for (i in 0 until 4) {
            val y = h * 0.42f + i * 15f * dp
            tmp.set(22f * dp, y, 22f * dp + w * (0.55f - 0.1f * (i % 2)), y + 7f * dp)
            c.drawRoundRect(tmp, 3.5f * dp, 3.5f * dp, paint)
        }
    }

    /** The scene as the glass shader expects it: a quarter-size picture laid out like the screen. */
    private fun ensureScene() {
        getLocationOnScreen(loc)
        if (scene != null && loc[0] == lastLoc[0] && loc[1] == lastLoc[1]) return
        lastLoc[0] = loc[0]
        lastLoc[1] = loc[1]
        val dm = resources.displayMetrics
        val full = CaptureHub.screenWidth.takeIf { it > 0 } ?: dm.widthPixels
        val s = 0.25f
        val b = Bitmap.createBitmap((full * s).toInt().coerceAtLeast(1), (dm.heightPixels * s).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.scale(s, s)
        c.translate(loc[0].toFloat(), loc[1].toFloat())
        drawScene(c, width.toFloat(), height.toFloat())
        scene = b
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f) return
        // Rounded window onto the sample screen.
        canvas.save()
        val clip = android.graphics.Path().apply { addRoundRect(RectF(0f, 0f, w, h), 22f * dp, 22f * dp, android.graphics.Path.Direction.CW) }
        canvas.clipPath(clip)
        drawScene(canvas, w, h)
        ensureScene()
        if (t < 1f) {
            canvas.saveLayerAlpha(0f, 0f, w, h, (255 * (1f - t)).toInt())
            drawShape(canvas, from, w, h)
            canvas.restore()
        }
        canvas.saveLayerAlpha(0f, 0f, w, h, (255 * t).toInt())
        drawShape(canvas, shape, w, h)
        canvas.restore()
        canvas.restore()
        // Keep the sample in step with scrolling (the refraction follows the screen position).
        getLocationOnScreen(loc)
        if (loc[0] != lastLoc[0] || loc[1] != lastLoc[1]) postInvalidateOnAnimation()
    }

    private fun drawShape(canvas: Canvas, s: Shape, w: Float, h: Float) {
        val cx = w / 2f
        when (s) {
            Shape.PILL -> {
                tmp.set(cx - 62f * dp, 14f * dp, cx + 62f * dp, 50f * dp)
                glass(canvas, tmp, tmp.height() / 2f, compact = true)
            }
            Shape.OPEN -> {
                tmp.set(16f * dp, 12f * dp, w - 16f * dp, 12f * dp + 150f * dp)
                glass(canvas, tmp, 44f * dp)
                // A hint of the player: art, title lines, progress.
                paint.shader = null
                paint.color = 0xFFE0703A.toInt()
                val a = RectF(tmp.left + 18f * dp, tmp.top + 18f * dp, tmp.left + 70f * dp, tmp.top + 70f * dp)
                canvas.drawRoundRect(a, 12f * dp, 12f * dp, paint)
                paint.color = Color.WHITE
                canvas.drawRoundRect(RectF(a.right + 14f * dp, a.top + 10f * dp, a.right + 130f * dp, a.top + 20f * dp), 5f * dp, 5f * dp, paint)
                paint.color = 0x99FFFFFF.toInt()
                canvas.drawRoundRect(RectF(a.right + 14f * dp, a.top + 30f * dp, a.right + 90f * dp, a.top + 38f * dp), 4f * dp, 4f * dp, paint)
                paint.color = 0x55FFFFFF
                canvas.drawRoundRect(RectF(tmp.left + 18f * dp, tmp.bottom - 34f * dp, tmp.right - 18f * dp, tmp.bottom - 30f * dp), 2f * dp, 2f * dp, paint)
                paint.color = Color.WHITE
                canvas.drawRoundRect(RectF(tmp.left + 18f * dp, tmp.bottom - 34f * dp, tmp.left + (tmp.width() - 36f * dp) * 0.4f + 18f * dp, tmp.bottom - 30f * dp), 2f * dp, 2f * dp, paint)
            }
            Shape.PANEL -> {
                val size = 62f * dp
                val gap = 14f * dp
                val left = cx - size * 2 - gap * 1.5f
                for (i in 0 until 4) {
                    tmp.set(left + i * (size + gap), 18f * dp, left + i * (size + gap) + size, 18f * dp + size)
                    glass(canvas, tmp, size / 2f)
                }
                tmp.set(cx - size * 2 - gap * 1.5f, 100f * dp, cx + size * 2 + gap * 1.5f, 100f * dp + 56f * dp)
                glass(canvas, tmp, 28f * dp)
            }
            Shape.CARD -> {
                tmp.set(cx - 82f * dp, 10f * dp, cx + 82f * dp, 10f * dp + 200f * dp)
                glass(canvas, tmp, 48f * dp)
            }
        }
    }

    /** One surface of the real glass: body, thin tint, rim. [compact]: black over the camera. */
    private fun glass(canvas: Canvas, r: RectF, radius: Float, compact: Boolean = false) {
        val ok = PanelGlass.drawBody(canvas, this, r, radius, PanelStyle.refract * 0.5f, PanelStyle.glassDim, from = scene)
        if (ok && compact) {
            val reach = r.height() * 1.4f
            paint.shader = RadialGradient(r.centerX(), r.centerY(), reach, intArrayOf(Color.BLACK, Color.BLACK, Color.TRANSPARENT), floatArrayOf(0f, 0.3f, 1f), Shader.TileMode.CLAMP)
            canvas.drawRoundRect(r, radius, radius, paint)
            paint.shader = null
        }
        paint.shader = null
        paint.color = if (ok) PanelStyle.surface else 0xE6101012.toInt()
        canvas.drawRoundRect(r, radius, radius, paint)
        if (!rimShader.draw(canvas, r, radius, dp, PanelStyle.rim, PanelStyle.reflect, PanelStyle.shadow, PanelStyle.refract)) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f * dp
            paint.color = 0x40FFFFFF
            canvas.drawRoundRect(r, radius, radius, paint)
            paint.style = Paint.Style.FILL
        }
    }
}
