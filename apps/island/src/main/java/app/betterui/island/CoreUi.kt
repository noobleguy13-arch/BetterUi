/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * BetterUI Core's own look: smoked fluid glass over slow colour light, the same language as the
 * island's player card. Everything here is drawn at runtime; no outside artwork.
 */
object CoreUi {
    const val VERSION_LABEL = "BetterUI Core v1.2.0 BETA"

    /** The three lights drifting behind the glass. */
    val BLOBS = intArrayOf(0xFF2F5BFF.toInt(), 0xFF8A3BFF.toInt(), 0xFF00B3A4.toInt())

    fun ease(t: Float): Float = Kit.EASE.getInterpolation(t.coerceIn(0f, 1f))

    /** Overshooting ease, for things that pop in. */
    fun pop(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        val c = 1.9f
        return 1f + (c + 1f) * (x - 1f) * (x - 1f) * (x - 1f) + c * (x - 1f) * (x - 1f)
    }

    fun seg(t: Float, from: Float, to: Float) = ((t - from) / (to - from)).coerceIn(0f, 1f)
}

/**
 * The app's background, chosen in Customize: Smoke (the default, see [SmokeScene]), Night (dark with a soft light in the accent colour
 * and a fine dot grid the glass can bend), Aurora (slow colour light), Black, or the user's own
 * picture. It also hands a small copy of itself to [AppGlass] for the glass cards.
 */
class GlassBackdrop(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dots = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dp = resources.displayMetrics.density
    private var picture: android.graphics.Bitmap? = null
    private var phase = 0f
    private var lastFrame = 0L
    private val loc = IntArray(2)
    private val src = android.graphics.Rect()
    private val dst = RectF()
    private val anim = ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat()).apply {
        duration = 30_000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
            // The glass copy only needs ~20 updates a second.
            val now = SystemClock.uptimeMillis()
            if (now - lastFrame > 50) {
                lastFrame = now
                renderFrame()
            }
        }
    }

    /** Re-reads the background setting. */
    fun reload() {
        picture = if (AppTheme.background == AppTheme.BG_PICTURE) AppTheme.loadPicture(context) else null
        if (AppTheme.background == AppTheme.BG_AURORA && isAttachedToWindow) anim.start() else anim.cancel()
        renderFrame()
        invalidate()
    }

    // Glass cards that moved re-sample what is behind them (see AppGlass.track). Perf
    // (2026-12-06): this used to be a frame callback that re-posted itself forever, so the
    // settings app woke the main thread on every vsync (120 a second) even when nothing on screen
    // moved. A card can only move when the window draws, so it now runs just before each draw.
    private val tracker = android.view.ViewTreeObserver.OnPreDrawListener {
        if (AppTheme.glass) AppGlass.track()
        true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        reload()
        viewTreeObserver.addOnPreDrawListener(tracker)
    }

    override fun onDetachedFromWindow() {
        anim.cancel()
        viewTreeObserver.removeOnPreDrawListener(tracker)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { renderFrame() }
    }

    override fun onDraw(canvas: Canvas) = paintScene(canvas, width.toFloat(), height.toFloat())

    private fun paintScene(canvas: Canvas, w: Float, h: Float) {
        val accent = AppTheme.accent.color
        when (AppTheme.background) {
            AppTheme.BG_BLACK -> canvas.drawColor(Kit.BG)
            AppTheme.BG_SMOKE -> {
                dst.set(0f, 0f, w, h)
                canvas.drawBitmap(SmokeScene.bitmap(), null, dst, bmpPaint)
            }
            AppTheme.BG_SILK -> paintSilk(canvas, w, h)
            AppTheme.BG_BOKEH -> paintBokeh(canvas, w, h)
            AppTheme.BG_AURORA -> {
                canvas.drawColor(Kit.BG)
                val r = max(w, h) * 0.55f
                val tints = intArrayOf(accent, AppTheme.lighten(accent, 0.35f), CoreUi.BLOBS[2])
                for (i in tints.indices) {
                    val a = phase + i * 2.1f
                    val cx = w * (0.5f + 0.38f * cos(a * (1f + i * 0.15f)))
                    val cy = h * (0.25f + i * 0.28f + 0.06f * sin(a * 1.3f))
                    paint.shader = RadialGradient(cx, cy, r, AppTheme.withAlpha(tints[i], 64), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                    canvas.drawRect(0f, 0f, w, h, paint)
                }
                paint.shader = null
            }
            AppTheme.BG_PICTURE -> {
                val p = picture
                if (p == null) {
                    canvas.drawColor(Kit.BG)
                } else {
                    // Centre-crop, then darken so text stays readable.
                    val s = max(w / p.width, h / p.height)
                    val sw = w / s
                    val sh = h / s
                    src.set(((p.width - sw) / 2f).toInt(), ((p.height - sh) / 2f).toInt(), ((p.width + sw) / 2f).toInt(), ((p.height + sh) / 2f).toInt())
                    dst.set(0f, 0f, w, h)
                    canvas.drawBitmap(p, src, dst, bmpPaint)
                    canvas.drawColor(0x8C000000.toInt())
                }
            }
            else -> {
                // Night: near black with two soft lights in the accent colour (top and lower
                // right) and a dot grid, so the glass has edges and colour to bend.
                canvas.drawColor(0xFF050506.toInt())
                paint.shader = RadialGradient(w * 0.3f, h * 0.02f, h * 0.55f, AppTheme.withAlpha(accent, 110), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = RadialGradient(w * 0.95f, h * 0.7f, h * 0.45f, AppTheme.withAlpha(AppTheme.lighten(accent, 0.3f), 80), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = null
                val step = 20f * dp
                dots.strokeWidth = 2.4f * dp
                dots.color = 0x2EFFFFFF
                var y = step / 2f
                while (y < h) {
                    var x = step / 2f
                    while (x < w) {
                        canvas.drawPoint(x, y, dots)
                        x += step
                    }
                    y += step
                }
            }
        }
    }

    private val fold = android.graphics.Path()

    /**
     * Silk: broad folds of cloth in one hue, the accent's, lit from the upper left
     * and falling into near black. The light stays high on the page, behind the title; under the
     * text it is quiet. The folds' long edges are what the glass cards bend.
     */
    private fun paintSilk(canvas: Canvas, w: Float, h: Float) {
        val accent = AppTheme.accent.color
        val night = AppTheme.mix(0xFF050507.toInt(), accent, 0.05f)
        paint.shader = LinearGradient(0f, 0f, w * 0.5f, h * 0.5f, AppTheme.mix(night, accent, 0.42f), night, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)
        // Back to front: where the fold's edge starts and ends (share of the height), how much it
        // bows, and how much light its edge catches.
        val folds = arrayOf(
            floatArrayOf(0.20f, 0.04f, 0.10f, 0.74f),
            floatArrayOf(0.40f, 0.13f, -0.09f, 0.60f),
            floatArrayOf(0.50f, 0.34f, 0.12f, 0.46f),
            floatArrayOf(0.80f, 0.47f, -0.08f, 0.34f),
            floatArrayOf(0.92f, 0.76f, 0.10f, 0.26f),
        )
        for (f in folds) {
            val y0 = f[0] * h
            val y1 = f[1] * h
            val bow = f[2] * h
            fold.reset()
            fold.moveTo(-w * 0.05f, y0)
            fold.cubicTo(w * 0.32f, y0 + bow, w * 0.62f, y1 - bow * 1.2f, w * 1.05f, y1)
            fold.lineTo(w * 1.05f, h * 1.05f)
            fold.lineTo(-w * 0.05f, h * 1.05f)
            fold.close()
            // The shade this fold throws on the one behind it.
            dots.style = Paint.Style.STROKE
            for (k in 6 downTo 1) {
                dots.strokeWidth = k * 9f * dp
                dots.color = Color.argb(15, 0, 0, 0)
                canvas.drawPath(fold, dots)
            }
            // Lit along the edge, across the slope of the cloth, then gone.
            val mx = w * 0.5f
            val my = (y0 + y1) / 2f
            val len = kotlin.math.hypot(w, y1 - y0)
            val nx = -(y1 - y0) / len
            val ny = w / len
            val reach = h * 0.30f
            val lit = AppTheme.mix(night, AppTheme.lighten(accent, 0.10f), f[3])
            paint.shader = LinearGradient(
                mx - nx * h * 0.04f, my - ny * h * 0.04f, mx + nx * reach, my + ny * reach,
                intArrayOf(lit, AppTheme.mix(night, accent, f[3] * 0.38f), night), floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP,
            )
            canvas.drawPath(fold, paint)
            dots.strokeWidth = 1f * dp
            dots.color = AppTheme.withAlpha(AppTheme.lighten(accent, 0.55f), (110 * f[3]).toInt())
            canvas.drawPath(fold, dots)
        }
        dots.style = Paint.Style.FILL
        paint.shader = null
    }

    private val add = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD) }

    /**
     * City bokeh (the default until 2026-12-23): a navy night sky with faint stars over
     * out-of-focus warm city lights and a few cool ones. Lots of small light sources and a warm
     * and cool split, so the glass cards have edges and colour to bend. Drawn in code, the same
     * every time (fixed seed), still: nothing moves.
     */
    private fun paintBokeh(canvas: Canvas, w: Float, h: Float) {
        paint.shader = LinearGradient(0f, 0f, 0f, h, Color.rgb(8, 10, 26), Color.rgb(18, 12, 22), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)
        // Glow of the city on the horizon, and a cool light high on the left.
        paint.shader = RadialGradient(w * 0.5f, h * 1.02f, h * 0.6f, intArrayOf(Color.argb(140, 255, 140, 70), Color.argb(35, 255, 140, 70), Color.TRANSPARENT), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = RadialGradient(w * 0.1f, h * 0.15f, h * 0.45f, intArrayOf(Color.argb(90, 70, 90, 200), Color.argb(22, 70, 90, 200), Color.TRANSPARENT), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
        val u = w / 1080f
        val rnd = java.util.Random(7)
        // Stars in the upper half.
        dots.strokeWidth = 3.2f * u
        repeat(160) {
            val v = 90 + rnd.nextInt(130)
            dots.color = Color.rgb(v, v, min(255, v + 20))
            canvas.drawPoint(rnd.nextFloat() * w, rnd.nextFloat() * h * 0.5f, dots)
        }
        val warm = intArrayOf(Color.rgb(255, 170, 90), Color.rgb(255, 120, 80), Color.rgb(255, 210, 150), Color.rgb(120, 160, 255))
        fun light(n: Int, top: Float, rMin: Float, rMax: Float, aMin: Float, aMax: Float, cols: IntArray) {
            repeat(n) {
                val x = -50f * u + rnd.nextFloat() * (w + 100f * u)
                val y = h * (top + rnd.nextFloat() * (1f - top))
                val r = (rMin + rnd.nextFloat() * (rMax - rMin)) * u
                val c = cols[rnd.nextInt(cols.size)]
                val a = aMin + rnd.nextFloat() * (aMax - aMin)
                // A lens bokeh disc: flat inside, a slightly brighter rim, a soft edge.
                add.shader = RadialGradient(
                    x, y, r,
                    intArrayOf(scaled(c, a), scaled(c, a), scaled(c, a * 1.6f), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.82f, 0.93f, 1f), Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(x, y, r, add)
            }
        }
        light(70, 0.5f, 30f, 110f, 0.12f, 0.35f, warm)
        light(40, 0.6f, 8f, 24f, 0.45f, 0.85f, intArrayOf(Color.rgb(255, 200, 140), Color.rgb(255, 150, 90)))
        add.shader = null
    }

    private fun scaled(c: Int, a: Float): Int {
        val k = a.coerceIn(0f, 1f)
        return Color.argb(255, (Color.red(c) * k).toInt(), (Color.green(c) * k).toInt(), (Color.blue(c) * k).toInt())
    }

    /** A sixth-size copy in screen coordinates for the glass cards. */
    private fun renderFrame() {
        if (width == 0 || height == 0) return
        val dm = resources.displayMetrics
        // A third of the screen keeps the dots and edges sharp enough to see them bend.
        val scale = 1f / 3f
        val bw = (dm.widthPixels * scale).toInt().coerceAtLeast(1)
        val bh = (dm.heightPixels * scale).toInt().coerceAtLeast(1)
        getLocationOnScreen(loc)
        // A fresh bitmap each time: the renderer may still be reading the last one.
        val bmp = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Kit.BG)
        c.scale(scale, scale)
        c.translate(loc[0].toFloat(), loc[1].toFloat())
        paintScene(c, width.toFloat(), height.toFloat())
        AppGlass.frame = bmp
        AppGlass.changed()
    }
}

/**
 * A card of the app's fluid glass. With glass on (Customize), the body refracts and frosts the
 * app background behind it, read from [AppGlass]: no screen capture, since the app knows what it
 * drew there. Otherwise, or before Android 13, it's a plain smoked card. A thin rim catches light
 * at the top edge.
 */
class GlassDrawable(private val radius: Float, private val density: Float, private val tint: Int = 0x8C121216.toInt()) : Drawable() {
    private val rimShader = GlassShader()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val r = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        r.set(b)
        val host = callback as? View
        var glass = false
        if (AppTheme.glass && host != null) {
            AppGlass.register(host)
            glass = PanelGlass.drawBody(canvas, host, r, radius, AppTheme.refraction * 1.6f, 0.12f, AppGlass.frame, frost = 0.2f + AppTheme.frost * 1.4f)
        }
        // Dark enough to read on, whatever the background puts behind the text.
        fill.color = if (glass) 0x59101014 else tint
        canvas.drawRoundRect(r, radius, radius, fill)
        // The same lit rim and edge bend as the panel glass.
        if (glass && rimShader.draw(canvas, r, radius, density, 1f, 1f, 0.6f, 0.6f + AppTheme.refraction)) return
        val sw = 1f * density
        rim.strokeWidth = sw
        rim.shader = LinearGradient(0f, r.top, 0f, r.bottom, intArrayOf(0x4DFFFFFF, 0x0FFFFFFF, 0x1AFFFFFF), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        r.inset(sw / 2f, sw / 2f)
        canvas.drawRoundRect(r, radius, radius, rim)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/**
 * A live island: it rests as camera punches or a pill, grows into the compact music island, opens
 * into the player, then settles back, on a loop. It moves with the user's Speed and Bounciness.
 */
class IslandPreview(context: Context) : View(context), Choreographer.FrameCallback {
    private val dp = resources.displayMetrics.density
    private val prefs = Prefs.get(context)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val w = Spring(0f)
    private val h = Spring(0f)
    private var stage = -1
    private var stageAt = 0L
    private var last = 0L
    private var running = false

    // Rest, compact, player, compact.
    private val stageMs = longArrayOf(1300L, 1400L, 2200L, 900L)

    // Camera punch style: the side punches bud off, then the record drops out and merges back.
    private val side = Spring(0f)
    private val discR = Spring(0f)
    private val discY = Spring(0f)
    private val bridge = android.graphics.Path()
    private var spin = 0f
    private val punchStyle get() = !Prefs.oneBody(prefs)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (175 * dp).toInt())
    }

    private val pr get() = 11f * dp
    private val py get() = 26f * dp
    private val recordR get() = 50f * dp
    private val recordY get() = py + pr + 12f * dp + recordR

    private fun punchTargets(s: Int) {
        // 0 rest: one punch. 1: music, three punches. 2: the record. 3: record merges back.
        side.target = if (s == 0) 0f else 1f
        discR.target = if (s == 2) recordR else 0f
        discY.target = if (s == 2) recordY else py
        val speed = Prefs.speed(prefs, Prefs.ISLAND_SPEED)
        val damp = Prefs.damping(prefs, Prefs.ISLAND_BOUNCE, 0.55f)
        for (sp in arrayOf(side, discR, discY)) {
            sp.stiffness = 260f * speed * speed
            sp.dampingRatio = damp
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        last = 0L
        found = runCatching { CameraHole.of(context.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics, prefs)?.u }.getOrNull() == true
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onDetachedFromWindow() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        super.onDetachedFromWindow()
    }

    /** This phone's camera hangs from the edge; known once the view has insets. */
    private val uShape: Boolean get() = prefs.getString(Prefs.PUNCH_SHAPE, Prefs.SHAPE_AUTO).let { s ->
        s == Prefs.SHAPE_U || s != Prefs.SHAPE_ROUND && found
    }
    private var found = false

    private val notchStyle get() = Prefs.notch(prefs)
    /** Hangs from the edge: the notch, and a pill around a U-shaped camera. */
    private val notch: Boolean get() = notchStyle || uShape && !punchStyle
    /** The notch as it is set, as far as it fits on this small screen. */
    private fun notchW() = min(prefs.getInt(Prefs.NOTCH_WIDTH, Prefs.NOTCH_WIDTH_DEFAULT).toFloat(), width / dp * 0.75f)
    private fun restH(): Float = if (notch && !notchStyle) 38f else if (notch) prefs.getInt(Prefs.NOTCH_HEIGHT, Prefs.NOTCH_HEIGHT_DEFAULT).toFloat() else 30f
    private fun fullW() = if (notchStyle) max(notchW() + 28f, 150f) else 196f

    private fun restW() = if (notchStyle) notchW() else if (prefs.getString(Prefs.ISLAND_STYLE, Prefs.STYLE_PUNCH) == Prefs.STYLE_PILL) prefs.getInt(Prefs.PILL_WIDTH, 104).toFloat() else 30f

    private fun target(s: Int) {
        val (tw, th) = when (s) {
            1, 3 -> fullW() to (if (notch) restH() else 34f)
            2 -> min(width / dp - 24f, 340f) to 132f
            else -> restW() to restH()
        }
        w.target = tw
        h.target = th
        val speed = Prefs.speed(prefs, Prefs.ISLAND_SPEED)
        val stiff = 300f * speed * speed
        w.stiffness = stiff
        h.stiffness = stiff
        val damp = Prefs.damping(prefs, Prefs.ISLAND_BOUNCE, 0.62f)
        w.dampingRatio = damp
        h.dampingRatio = damp
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val now = SystemClock.uptimeMillis()
        if (stage < 0 || width == 0) {
            if (width > 0) {
                stage = 0
                stageAt = now
                target(0)
                w.snapTo(w.target)
                h.snapTo(h.target)
                punchTargets(0)
                side.snapTo(0f)
                discR.snapTo(0f)
                discY.snapTo(py)
            }
        } else if (now - stageAt > stageMs[stage] * (if (punchStyle && stage == 2) 1.4f else 1f) / Prefs.speed(prefs, Prefs.ISLAND_SPEED)) {
            stage = (stage + 1) % 4
            stageAt = now
            target(stage)
            punchTargets(stage)
        }
        val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceAtMost(0.05f)
        last = now
        w.step(dt)
        h.step(dt)
        side.step(dt)
        discR.step(dt)
        discY.step(dt)
        spin = (spin + dt * 40f) % 360f
        invalidate()
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onDraw(canvas: Canvas) {
        if (punchStyle) {
            drawPunches(canvas)
            return
        }
        val cx = width / 2f
        val top = if (notch) 9.5f * dp else 14f * dp
        // Phone top edge, for scale.
        paint.shader = null
        paint.color = 0x22FFFFFF
        if (notch) rect.set(cx - width * 0.46f, top - 1.5f * dp, cx + width * 0.46f, top)
        else rect.set(cx - width * 0.46f, top - 6f * dp, cx + width * 0.46f, top - 4.5f * dp)
        canvas.drawRoundRect(rect, dp, dp, paint)

        val pw = w.value * dp
        val ph = h.value * dp
        val color = prefs.getInt(Prefs.ISLAND_COLOR, Color.BLACK)
        val style = prefs.getString(Prefs.ISLAND_STYLE, Prefs.STYLE_PUNCH)
        val open = ((h.value - restH()) / (132f - restH())).coerceIn(0f, 1f)
        val compact = ((w.value - restW()) / (fullW() - restW())).coerceIn(0f, 1f)

        if (style != Prefs.STYLE_PILL && !notch && compact < 0.02f) {
            // Three camera punches at rest.
            paint.color = color
            for (i in -1..1) canvas.drawCircle(cx + i * 34f * dp, top + 15f * dp, 12f * dp, paint)
            return
        }
        rect.set(cx - pw / 2f, top, cx + pw / 2f, top + ph)
        val round = if (notchStyle) restH() * 0.7f * prefs.getInt(Prefs.NOTCH_ROUND, 50) / 100f else restH() / 2f
        val radius = if (notch) min(ph, (round + (30f - round) * open) * dp) else min(ph / 2f, 30f * dp + (1f - open) * 100f * dp)
        paint.color = color
        if (notch) {
            // Hung from the line that stands for the screen's edge.
            canvas.save()
            canvas.clipRect(0f, top, width.toFloat(), height.toFloat())
            rect.top -= radius + 2f * dp
        }
        canvas.drawRoundRect(rect, radius, radius, paint)
        // Fluid glass rim, brighter as it opens.
        rimPaint.strokeWidth = 1.1f * dp
        rimPaint.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, Color.argb((70 + 60 * open).toInt(), 255, 255, 255), 0x10FFFFFF, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, radius, radius, rimPaint)
        if (notch) {
            canvas.restore()
            rect.top = top
        }
        if (compact < 0.3f) return
        val a = ((compact - 0.3f) / 0.7f).coerceIn(0f, 1f)
        val art = (restH() - 8f + (74f - restH()) * open) * dp
        val ax = rect.left + (6f + 10f * open) * dp
        val ay = rect.top + (if (notch) 4f + 12f * open else 6f + 10f * open) * dp
        paint.shader = LinearGradient(ax, ay, ax + art, ay + art, 0xFF3E7BF6.toInt(), 0xFF8A3BFF.toInt(), Shader.TileMode.CLAMP)
        paint.alpha = (255 * a).toInt()
        rect.set(ax, ay, ax + art, ay + art)
        canvas.drawRoundRect(rect, 6f * dp + 6f * dp * open, 6f * dp + 6f * dp * open, paint)
        paint.shader = null
        // Waveform.
        paint.color = Color.argb((230 * a).toInt(), 255, 255, 255)
        val t = SystemClock.uptimeMillis() / 140.0
        val wx = cx + pw / 2f - (16f + 10f * open) * dp
        val wy = top + (if (open > 0.5f) 26f else if (notch) restH() / 2f else 17f) * dp
        for (i in 0 until 5) {
            val bh = (5f + 7f * ((sin(t + i * 1.2) + 1.0) / 2.0).toFloat()) * dp
            rect.set(wx - i * 4f * dp, wy - bh / 2f, wx - i * 4f * dp + 2f * dp, wy + bh / 2f)
            canvas.drawRoundRect(rect, dp, dp, paint)
        }
        if (open < 0.4f) return
        val o = ((open - 0.4f) / 0.6f).coerceIn(0f, 1f)
        paint.color = Color.argb((255 * o).toInt(), 255, 255, 255)
        paint.textSize = 15f * dp
        paint.typeface = Typeface.create(Typeface.DEFAULT, 700, false)
        canvas.drawText(tr(R.string.now_playing), ax + art + 12f * dp, ay + 22f * dp, paint)
        paint.color = Color.argb((150 * o).toInt(), 255, 255, 255)
        paint.textSize = 13f * dp
        paint.typeface = Typeface.DEFAULT
        canvas.drawText("BetterUI Core", ax + art + 12f * dp, ay + 42f * dp, paint)
        // Seek bar and controls.
        val sy = ay + art + 16f * dp
        val l = cx - pw / 2f + 18f * dp
        val r = cx + pw / 2f - 18f * dp
        paint.color = Color.argb((60 * o).toInt(), 255, 255, 255)
        rect.set(l, sy, r, sy + 3f * dp)
        canvas.drawRoundRect(rect, dp, dp, paint)
        val p = ((SystemClock.uptimeMillis() % 6000L) / 6000f)
        paint.color = Color.argb((220 * o).toInt(), 255, 255, 255)
        rect.set(l, sy, l + (r - l) * p, sy + 3f * dp)
        canvas.drawRoundRect(rect, dp, dp, paint)
        val cy = sy + 22f * dp
        // Play/pause bars in the middle, skip triangles either side.
        rect.set(cx - 7f * dp, cy - 8f * dp, cx - 3f * dp, cy + 8f * dp)
        canvas.drawRoundRect(rect, dp, dp, paint)
        rect.set(cx + 3f * dp, cy - 8f * dp, cx + 7f * dp, cy + 8f * dp)
        canvas.drawRoundRect(rect, dp, dp, paint)
        for (dir in listOf(-1, 1)) {
            val bx = cx + dir * 52f * dp
            val path = android.graphics.Path()
            path.moveTo(bx - dir * 7f * dp, cy - 7f * dp)
            path.lineTo(bx + dir * 7f * dp, cy)
            path.lineTo(bx - dir * 7f * dp, cy + 7f * dp)
            path.close()
            canvas.drawPath(path, paint)
        }
    }

    /** Camera punch style, as on the phone: side punches with art and meter, then the record. */
    private fun drawPunches(canvas: Canvas) {
        val px = width / 2f
        val black = paint
        black.shader = null
        val color = prefs.getInt(Prefs.ISLAND_COLOR, Color.BLACK)
        black.color = color
        // Faint phone edge for scale.
        black.color = 0x22FFFFFF
        rect.set(px - width * 0.46f, 6f * dp, px + width * 0.46f, 7.5f * dp)
        canvas.drawRoundRect(rect, dp, dp, black)
        black.color = color

        val sd = pr * 2.75f * side.value
        val sr = pr * side.value.coerceIn(0f, 1.15f)
        if (sr > 0.5f) {
            if (Metaball.bridge(bridge, px, py, pr, px - sd, py, sr, pr * 3.2f)) canvas.drawPath(bridge, black)
            if (Metaball.bridge(bridge, px, py, pr, px + sd, py, sr, pr * 3.2f)) canvas.drawPath(bridge, black)
            canvas.drawCircle(px - sd, py, sr, black)
            canvas.drawCircle(px + sd, py, sr, black)
        }
        val dr = discR.value.coerceAtLeast(0f)
        val dy = discY.value
        if (dr > 0.5f) {
            if (Metaball.bridge(bridge, px, py, pr, px, dy, dr, pr + dr + 9f * dp, v = 0.6f)) canvas.drawPath(bridge, black)
            canvas.drawCircle(px, dy, dr, black)
        }
        canvas.drawCircle(px, py, pr, black)
        if (uShape) {
            CameraHole.neck(bridge, px, py, pr, 7f * dp)
            canvas.drawPath(bridge, black)
        }

        // Side content: album art on the left, a level meter on the right.
        if (sr > pr * 0.4f) {
            val a = ((sr / pr - 0.4f) / 0.6f).coerceIn(0f, 1f)
            paint.shader = RadialGradient(px - sd, py, sr * 0.8f, 0xFF8A3BFF.toInt(), 0xFF2F5BFF.toInt(), Shader.TileMode.CLAMP)
            paint.alpha = (255 * a).toInt()
            canvas.drawCircle(px - sd, py, sr * 0.78f, paint)
            paint.shader = null
            paint.color = Color.argb((230 * a).toInt(), 255, 255, 255)
            val t = SystemClock.uptimeMillis() / 130.0
            for (i in -1..1) {
                val bh = (3f + 5f * ((sin(t + i * 1.3) + 1.0) / 2.0).toFloat()) * dp
                val x = px + sd + i * 3.2f * dp
                rect.set(x - 0.9f * dp, py - bh / 2f, x + 0.9f * dp, py + bh / 2f)
                canvas.drawRoundRect(rect, dp, dp, paint)
            }
        }
        // The record: art-tinted vinyl, grooves, label, progress ring.
        if (dr > recordR * 0.3f) {
            val detail = ((dr / recordR - 0.3f) / 0.6f).coerceIn(0f, 1f) * ((dy - py) / (recordY - py)).coerceIn(0f, 1f)
            canvas.save()
            canvas.rotate(spin, px, dy)
            paint.shader = android.graphics.SweepGradient(px, dy, intArrayOf(0xFF1A1030.toInt(), 0xFF0E1A3A.toInt(), 0xFF1A1030.toInt()), null)
            paint.alpha = (255 * detail).toInt()
            canvas.drawCircle(px, dy, dr, paint)
            paint.shader = null
            rimPaint.shader = null
            rimPaint.strokeWidth = 0.8f * dp
            for (i in 0..5) {
                rimPaint.color = Color.argb((30 * detail).toInt(), 255, 255, 255)
                canvas.drawCircle(px, dy, dr * (0.47f + i * 0.085f), rimPaint)
            }
            paint.shader = LinearGradient(px - dr * 0.36f, dy - dr * 0.36f, px + dr * 0.36f, dy + dr * 0.36f, 0xFF3E7BF6.toInt(), 0xFF8A3BFF.toInt(), Shader.TileMode.CLAMP)
            paint.alpha = (255 * detail).toInt()
            canvas.drawCircle(px, dy, dr * 0.36f, paint)
            paint.shader = null
            canvas.restore()
            paint.color = Color.argb((255 * detail).toInt(), 18, 18, 18)
            canvas.drawCircle(px, dy, 3f * dp, paint)
            val rr = dr + 5f * dp
            rect.set(px - rr, dy - rr, px + rr, dy + rr)
            rimPaint.strokeWidth = 2.5f * dp
            rimPaint.color = Color.argb((50 * detail).toInt(), 255, 255, 255)
            canvas.drawCircle(px, dy, rr, rimPaint)
            rimPaint.color = Color.argb((230 * detail).toInt(), 255, 255, 255)
            rimPaint.strokeCap = Paint.Cap.ROUND
            canvas.drawArc(rect, -90f, 360f * ((SystemClock.uptimeMillis() % 8000L) / 8000f), false, rimPaint)
            rimPaint.strokeCap = Paint.Cap.BUTT
        }
    }
}

/**
 * Start-up: three camera punches pop in, flow together into the pill, the pill opens into a glass
 * card that loads, then folds back up and the app appears. Tap to skip.
 */
class SplashView(context: Context, private val onDone: () -> Unit) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private var t = 0f
    private var finished = false
    private val total = 2600L
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = total
        interpolator = LinearInterpolator()
        addUpdateListener {
            t = (it.animatedValue as Float) * total
            invalidate()
        }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: android.animation.Animator) = finish()
        })
    }

    init {
        setOnClickListener { finish() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        anim.start()
    }

    private fun finish() {
        if (finished) return
        finished = true
        anim.cancel()
        animate().alpha(0f).setDuration(320).setInterpolator(Kit.EASE).withEndAction { onDone() }.start()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h * 0.42f
        // Phases in ms.
        val popIn = CoreUi.seg(t, 0f, 520f)
        val merge = CoreUi.ease(CoreUi.seg(t, 520f, 950f))
        val open = CoreUi.ease(CoreUi.seg(t, 950f, 1450f))
        val load = CoreUi.seg(t, 1200f, 2150f)
        val close = CoreUi.ease(CoreUi.seg(t, 2150f, 2600f))

        // Punches (fade as the pill takes over).
        if (merge < 1f) {
            paint.shader = null
            for (i in -1..1) {
                val delay = (i + 1) * 0.18f
                val s = CoreUi.pop(CoreUi.seg(popIn, delay, delay + 0.64f))
                val x = cx + i * 46f * dp * (1f - merge)
                paint.color = Color.argb((255 * (1f - merge * 0.6f)).toInt(), 0, 0, 0)
                canvas.drawCircle(x, cy, 16f * dp * s, paint)
                rim.strokeWidth = 1.2f * dp
                rim.shader = null
                rim.color = Color.argb((110 * (1f - merge)).toInt(), 255, 255, 255)
                if (s > 0.05f) canvas.drawCircle(x, cy, 16f * dp * s, rim)
            }
        }
        // Pill, opening into the loading card, then folding up again.
        if (merge > 0f) {
            val pillW = 150f * dp * merge
            val pillH = 36f * dp
            val cardW = min(w - 48f * dp, 340f * dp)
            val cardH = 190f * dp
            val o = open * (1f - close)
            val bw = pillW + (cardW - pillW) * o
            val bh = pillH + (cardH - pillH) * o
            val top = cy - pillH / 2f - (cardH - pillH) / 2f * o - close * (cy - 40f * dp)
            rect.set(cx - bw / 2f, top, cx + bw / 2f, top + bh)
            val radius = min(bh / 2f, 18f * dp + (1f - o) * 200f * dp)
            paint.shader = null
            paint.color = Color.argb((255 * (1f - close * 0.2f)).toInt(), 14, 14, 18)
            canvas.drawRoundRect(rect, radius, radius, paint)
            rim.strokeWidth = 1.2f * dp
            rim.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, 0x88FFFFFF.toInt(), 0x14FFFFFF, Shader.TileMode.CLAMP)
            canvas.drawRoundRect(rect, radius, radius, rim)

            if (o > 0.6f) {
                val a = CoreUi.seg(o, 0.6f, 1f)
                text.color = Color.argb((255 * a).toInt(), 255, 255, 255)
                text.textSize = 26f * dp
                text.typeface = Typeface.create(Typeface.DEFAULT, 700, false)
                canvas.drawText("BetterUI Core", cx, rect.top + 66f * dp, text)
                text.textSize = 14f * dp
                text.typeface = Typeface.DEFAULT
                text.color = Color.argb((150 * a).toInt(), 255, 255, 255)
                canvas.drawText(stepLabel(load), cx, rect.top + 92f * dp, text)
                // Loading bar.
                val l = rect.left + 30f * dp
                val r = rect.right - 30f * dp
                val by = rect.bottom - 52f * dp
                paint.color = Color.argb((50 * a).toInt(), 255, 255, 255)
                rect.set(l, by, r, by + 5f * dp)
                canvas.drawRoundRect(rect, 3f * dp, 3f * dp, paint)
                paint.shader = LinearGradient(l, 0f, r, 0f, CoreUi.BLOBS[0], CoreUi.BLOBS[1], Shader.TileMode.CLAMP)
                paint.alpha = (255 * a).toInt()
                rect.set(l, by, l + (r - l) * CoreUi.ease(load), by + 5f * dp)
                canvas.drawRoundRect(rect, 3f * dp, 3f * dp, paint)
                paint.shader = null
            } else if (o < 0.2f && merge > 0.6f) {
                // Waveform in the pill.
                paint.color = Color.argb((230 * CoreUi.seg(merge, 0.6f, 1f) * (1f - o * 5f)).toInt(), 255, 255, 255)
                val tt = t / 120.0
                for (i in 0 until 5) {
                    val bh2 = (6f + 10f * ((sin(tt + i * 1.1) + 1.0) / 2.0).toFloat()) * dp
                    val x = cx + bw / 2f - 22f * dp - i * 5f * dp
                    rect.set(x, cy - bh2 / 2f + (top - (cy - pillH / 2f)), x + 2.5f * dp, cy + bh2 / 2f + (top - (cy - pillH / 2f)))
                    canvas.drawRoundRect(rect, dp, dp, paint)
                }
            }
        }
        // Name and version at the bottom.
        val va = CoreUi.seg(t, 300f, 900f)
        text.color = Color.argb((200 * va).toInt(), 255, 255, 255)
        text.textSize = 13f * dp
        text.typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        text.letterSpacing = 0.08f
        canvas.drawText(CoreUi.VERSION_LABEL, cx, h - 48f * dp, text)
        text.letterSpacing = 0f
        // Credits, just under the line above.
        val ca = CoreUi.seg(t, 700f, 1300f)
        text.textSize = 11.5f * dp
        text.typeface = Typeface.DEFAULT
        text.color = Color.argb((130 * ca).toInt(), 255, 255, 255)
        canvas.drawText("by SuleTech @s23plus_hype2323  ·  S23_hype @s23_hype55", cx, h - 28f * dp, text)
    }

    private fun stepLabel(p: Float) = when {
        p < 0.3f -> tr(R.string.waking_the_island)
        p < 0.6f -> tr(R.string.polishing_the_glass)
        p < 0.9f -> tr(R.string.checking_permissions)
        else -> tr(R.string.ready)
    }
}
