/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.Choreographer
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * The built-in charging animations, drawn in code: a style, a colour, the battery level and a
 * moment in time give one frame. The overlay and the preview in the settings share it.
 */
class ChargeScene(private val density: Float) {
    var style = Prefs.CHARGE_LIQUID
    var color = COLORS[0]
        set(value) {
            if (field == value) return
            field = value
            shaderFor = 0
        }

    /** Battery level, 0..1. */
    var level = 0.5f
    var showPercent = true

    /** How long the chosen style takes. */
    val seconds get() = if (style == Prefs.CHARGE_HEAVEN) ChargeHeaven.SECONDS else SECONDS

    private val heaven by lazy { ChargeHeaven(density) }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, 300, false)
    }
    private val path = Path()
    private val segment = Path()
    private val measure = PathMeasure()
    private val rect = RectF()
    private var shaderFor = 0L
    private var liquid: Shader? = null
    private var glow: Shader? = null

    private fun alpha(c: Int, a: Float) = Color.argb((a.coerceIn(0f, 1f) * 255).toInt(), Color.red(c), Color.green(c), Color.blue(c))
    private fun light(c: Int, f: Float) = AppTheme.lighten(c, f)

    /** One frame, [t] seconds in. */
    fun draw(canvas: Canvas, w: Float, h: Float, t: Float) {
        if (w <= 0f || h <= 0f) return
        val env = envelope(t, seconds)
        if (env <= 0f) return
        prepare(w, h)
        // The level climbs to where it is, quickly and then slower.
        val rise = 1f - (1f - (t / RISE).coerceIn(0f, 1f)).let { it * it * it }
        canvas.drawColor(alpha(Color.BLACK, 0.62f * env))
        when (style) {
            Prefs.CHARGE_HEAVEN -> heaven.draw(canvas, w, h, t, env, color, showPercent)
            Prefs.CHARGE_ENERGY -> energy(canvas, w, h, t, env, rise)
            Prefs.CHARGE_EDGE -> edge(canvas, w, h, env, rise)
            else -> liquid(canvas, w, h, t, env, rise)
        }
        if (showPercent) percent(canvas, w / 2f, h * 0.46f, w * 0.2f, env, rise)
    }

    private fun prepare(w: Float, h: Float) {
        val key = w.toLong() * 100_000L + h.toLong()
        if (key == shaderFor) return
        shaderFor = key
        liquid = LinearGradient(0f, 0f, 0f, h, light(color, 0.35f), color, Shader.TileMode.CLAMP)
        glow = RadialGradient(w / 2f, h * 0.46f, w * 0.62f, intArrayOf(alpha(color, 0.55f), alpha(color, 0.16f), alpha(color, 0f)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
    }

    /** The bolt and the level under it, around ([cx], [cy]). */
    fun percent(canvas: Canvas, cx: Float, cy: Float, size: Float, env: Float, rise: Float = 1f) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = alpha(Color.WHITE, env)
        Glyphs.draw(canvas, Symbols.BOLT, cx, cy - size * 0.72f, size * 0.5f, paint)
        text.textSize = size
        text.color = alpha(Color.WHITE, env)
        text.setShadowLayer(size * 0.12f, 0f, 0f, alpha(Color.BLACK, 0.4f * env))
        canvas.drawText("${Math.round(level * rise * 100)}%", cx, cy + size * 0.5f, text)
    }

    /** The screen fills with liquid up to the level. */
    private fun liquid(canvas: Canvas, w: Float, h: Float, t: Float, env: Float, rise: Float) {
        val top = h - h * max(level, 0.05f) * rise
        paint.style = Paint.Style.FILL
        // Rough while it pours in, calmer after.
        val swell = density * (7f + 16f * (1f - rise))
        for (layer in 0..1) {
            val back = layer == 0
            path.reset()
            path.moveTo(0f, h)
            var x = 0f
            while (x <= w + STEP) {
                val a = x / w * 2f * PI.toFloat()
                val y = if (back) sin(a * 1.1f - t * 3.1f) * swell * 1.2f - density * 9f else sin(a * 1.5f + t * 4.2f) * swell
                path.lineTo(x, top + y)
                x += STEP
            }
            path.lineTo(w, h)
            path.close()
            paint.shader = liquid
            paint.alpha = ((if (back) 0.35f else 0.72f) * env * 255).toInt()
            canvas.drawPath(path, paint)
        }
        paint.shader = null
        for (i in 0 until BUBBLES) {
            val seed = i * 0.618f % 1f
            val p = (t * (0.35f + 0.4f * (i * 0.37f % 1f)) + seed) % 1f
            val y = h - (h - top) * p
            val x = w * (0.06f + 0.88f * (i * 0.754f % 1f)) + sin(t * 3f + i) * density * 6f
            paint.color = alpha(Color.WHITE, 0.34f * env * sin(p * PI.toFloat()))
            canvas.drawCircle(x, y, density * (2f + 5f * (i * 0.29f % 1f)), paint)
        }
    }

    /** Sparks fly from the charging port into a ring that closes up to the level. */
    private fun energy(canvas: Canvas, w: Float, h: Float, t: Float, env: Float, rise: Float) {
        val cx = w / 2f
        val cy = h * 0.46f
        val r = w * 0.29f
        paint.style = Paint.Style.FILL
        paint.shader = glow
        paint.alpha = (env * (0.75f + 0.25f * sin(t * 5f)) * 255).toInt()
        canvas.drawCircle(cx, cy, w * 0.62f, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        for (i in 0 until SPARKS) {
            val p = (t * (0.6f + 0.35f * chance(i, 1)) + chance(i, 2)) % 1f
            val side = chance(i, 3) * 2f - 1f
            val size = 0.6f + 0.8f * chance(i, 4)
            // From the port they fan out, then curl onto the ring; faster ones drag a longer tail.
            var x0 = 0f
            var y0 = 0f
            for (k in 0..TAIL) {
                val q = (p - (TAIL - k) * 0.012f).coerceAtLeast(0f)
                val e = q * q * (3f - 2f * q)
                val x = cx + side * sin(q * PI.toFloat()) * w * 0.36f + side * r * 0.8f * e
                val y = h + (cy + r * (0.62f + 0.38f * (1f - side * side)) - h) * e
                if (k > 0) {
                    val f = k / TAIL.toFloat()
                    paint.strokeWidth = density * 3.2f * size * (0.3f + 0.7f * f)
                    paint.color = alpha(light(color, 0.6f * f), env * sin(q * PI.toFloat()) * f * f)
                    canvas.drawLine(x0, y0, x, y, paint)
                }
                x0 = x
                y0 = y
            }
        }
        rect.set(cx - r, cy - r, cx + r, cy + r)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = density * 7f
        paint.color = alpha(Color.WHITE, 0.14f * env)
        canvas.drawCircle(cx, cy, r, paint)
        val sweep = 360f * level * rise
        for (g in 2 downTo 0) {
            paint.strokeWidth = density * (7f + g * 7f)
            paint.color = alpha(color, env * if (g == 0) 1f else 0.16f)
            canvas.drawArc(rect, -90f, sweep, false, paint)
        }
        val head = Math.toRadians((sweep - 90f).toDouble()).toFloat()
        paint.style = Paint.Style.FILL
        paint.color = alpha(Color.WHITE, env)
        canvas.drawCircle(cx + cos(head) * r, cy + sin(head) * r, density * 4.5f, paint)
    }

    /** Light climbs both edges of the screen from the port, as far as the battery is full. */
    private fun edge(canvas: Canvas, w: Float, h: Float, env: Float, rise: Float) {
        val inset = density * 3f
        val corner = w * 0.11f
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        // Once around from the top, so the light can grow both ways from the port in the middle.
        path.reset()
        path.moveTo(w / 2f, inset)
        path.lineTo(inset + corner, inset)
        path.quadTo(inset, inset, inset, inset + corner)
        path.lineTo(inset, h - inset - corner)
        path.quadTo(inset, h - inset, inset + corner, h - inset)
        path.lineTo(w - inset - corner, h - inset)
        path.quadTo(w - inset, h - inset, w - inset, h - inset - corner)
        path.lineTo(w - inset, inset + corner)
        path.quadTo(w - inset, inset, w - inset - corner, inset)
        path.lineTo(w / 2f, inset)
        measure.setPath(path, false)
        val half = measure.length / 2f
        val reach = half * max(level, 0.04f) * rise
        segment.rewind()
        measure.getSegment(half - reach, half + reach, segment, true)
        for (g in GLOW downTo 0) {
            paint.strokeWidth = density * (5f + g * g * 0.42f)
            paint.color = alpha(if (g == 0) light(color, 0.45f) else color, env * if (g == 0) 1f else 0.055f)
            canvas.drawPath(segment, paint)
        }
        paint.style = Paint.Style.FILL
    }

    companion object {
        /** Seconds a built-in animation takes, and how much of that is fading in, filling and fading out. */
        const val SECONDS = 3.2f
        private const val IN = 0.3f
        private const val OUT = 0.5f
        private const val RISE = 1.5f
        private const val STEP = 12f
        private const val BUBBLES = 22
        private const val SPARKS = 46
        private const val TAIL = 8
        private const val GLOW = 14

        val COLORS = intArrayOf(
            0xFF30D158.toInt(), 0xFF22C7D6.toInt(), 0xFF3E8BFF.toInt(), 0xFF9B6BFF.toInt(),
            0xFFFF5C8A.toInt(), 0xFFFFA62B.toInt(), 0xFFE8EBF0.toInt(),
        )

        /** Where the colour of [style] is kept, and the colours to choose from (the first is the default). */
        fun colorKey(style: String?) = if (style == Prefs.CHARGE_HEAVEN) Prefs.CHARGE_HEAVEN_COLOR else Prefs.CHARGE_COLOR
        fun colors(style: String?) = if (style == Prefs.CHARGE_HEAVEN) ChargeHeaven.COLORS else COLORS
        fun color(prefs: SharedPreferences, style: String?) = prefs.getInt(colorKey(style), colors(style)[0])

        /** A fixed 0..1 for spark [i]; [n] picks which of its traits. */
        private fun chance(i: Int, n: Int): Float = abs(sin(i * 12.9898f + n * 78.233f) * 43758.547f) % 1f

        /** 0..1: how much of the animation shows [t] seconds in. */
        fun envelope(t: Float, seconds: Float = SECONDS): Float = minOf(t / IN, (seconds - t) / OUT, 1f).coerceAtLeast(0f)
    }
}

/** The chosen built-in animation on a loop, in the shape of a phone, for the settings page. */
@SuppressLint("ViewConstructor")
class ChargePreview(context: Context) : View(context), Choreographer.FrameCallback {
    private val dp = resources.displayMetrics.density
    private val prefs = Prefs.get(context)
    private val scene = ChargeScene(dp * 0.5f)
    private val clip = Path()
    private val back = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF15171B.toInt() }
    private val level = ChargeAnimation.level(context)
    private var running = false
    private var from = 0L

    /** Seconds into the loop. */
    var clock = 1.8f

    init {
        contentDescription = tr(R.string.charge_animation)
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (250 * dp).toInt())

    override fun onVisibilityAggregated(visible: Boolean) {
        super.onVisibilityAggregated(visible)
        if (visible == running) return
        running = visible
        from = 0L
        Choreographer.getInstance().removeFrameCallback(this)
        // With the phone's animations turned off it stays a picture.
        if (visible && android.animation.ValueAnimator.areAnimatorsEnabled()) Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(now: Long) {
        if (!running) return
        if (from == 0L) from = now
        clock = ((now - from) / 1e9f) % (scene.seconds + 0.4f)
        invalidate()
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onDraw(canvas: Canvas) {
        val h = height - 24f * dp
        val w = h * 0.47f
        val r = 20f * dp
        canvas.save()
        canvas.translate((width - w) / 2f, 12f * dp)
        clip.rewind()
        clip.addRoundRect(0f, 0f, w, h, r, r, Path.Direction.CW)
        canvas.clipPath(clip)
        canvas.drawRect(0f, 0f, w, h, back)
        scene.style = prefs.getString(Prefs.CHARGE_STYLE, Prefs.CHARGE_LIQUID) ?: Prefs.CHARGE_LIQUID
        scene.color = ChargeScene.color(prefs, scene.style)
        scene.showPercent = prefs.getBoolean(Prefs.CHARGE_PERCENT, true)
        scene.level = level
        scene.draw(canvas, w, h, clock)
        canvas.restore()
    }
}
