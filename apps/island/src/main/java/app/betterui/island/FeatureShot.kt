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
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.Choreographer
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** What a [FeatureShot] shows. [pose] is the moment, in seconds, that tells the most when it stands still. */
enum class Shot(val pose: Float) {
    GROUPS(0.5f), NOTES(1f), PLACE(1f), LOG(3f),
    EVENTS(0.8f), NOTICE(2f), CALL(1.6f), POUR(1.3f), DOTS(2f), NOTCH(1.2f), PUNCHES(2f), CORNER(2f), PLAYER(2f), TOUCH(1.9f),
    PARALLAX(1f), SUPER(1.4f), CHARGE(2f), UNLOCK(1.5f), AOD(2f), STANDBY(1f),
    TORCH(2f), SHAKE(2.2f), TRACKPAD(2.1f), MUSIC(2f), STATUS(2.4f), BUDDY(0.2f), LINKS(0f),

    // For single notes of What's new, see NoteShots.kt.
    HEAVEN(2f), THUMBS(0.8f), SMEARS(0.6f), TORCH_CARD(2.4f), AREAS(2f), PICTURES(1.8f), OWN_PAGES(2f),
    OBJECTS(1.7f), EDGES(2.8f), FOUR_D(1f),
    POUR_APPS(1f), POUR_PICTURE(1.35f), FLOW(1.2f), LIGHT(2.6f), SHARP(1.4f), RELIABLE(2.4f), STEADY(1.6f),
    LINE_UP(1.2f), SETTLE(2.2f),
    SPLIT(1.4f), TWO(2f), TOGGLES(1.1f), DOT_SIZE(1.2f), CHARACTER(1.25f), STRETCH(1.6f), DOT_ROW(0.5f), WAVE(1.5f),
    CARDS(1.2f), FULL_SPEED(0.6f), FLICK(1.1f), MELT(1.15f), ALBUM(0.6f), GLASS(2f),
    SPRINGS(0.5f), STYLES(2.6f), STUCK(2f),
    TORCH_TILE(1.9f), SHAKE_LEAVE(1.8f), BUZZ(1.4f), STATUS_PLACE(2.1f), STANDBY_TILT(2.4f), BUDDY_NOW(1.6f), AOD_KEY(1f),
    FLOW_BACK(1.9f), MUSIC_STRENGTH(1.8f), MUSIC_PLAYER(1f), MUSIC_VOLUME(2.4f),
}

/**
 * A small moving picture of a feature, for What's new and the top of the settings pages. All of it
 * is drawn here from the time alone, in a space 118 units tall with 0 in the middle across, so it
 * needs no artwork, no permission and no running service. It only draws while it can be seen, and
 * stands still when the phone's animations are off.
 */
@SuppressLint("ViewConstructor")
class FeatureShot(context: Context, private val shots: List<Shot>, private val tall: Float = HEIGHT) : View(context), Choreographer.FrameCallback {
    constructor(context: Context, shot: Shot) : this(context, listOf(shot))

    /** The one it shows now: several take turns, a loop each. */
    internal var shot = shots.first()
    private val dp = resources.displayMetrics.density
    internal val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    internal val rect = RectF()
    internal val clip = Path()
    internal val path = Path()
    private val seen = Rect()
    internal val accent = AppTheme.accent.color
    private val charge by lazy { ChargeScene(0.5f).apply { level = 0.76f; color = accent } }
    internal val heaven by lazy {
        ChargeScene(0.35f).apply {
            style = Prefs.CHARGE_HEAVEN
            color = ChargeHeaven.COLORS[0]
            showPercent = false
        }
    }
    private var back: Shader? = null
    internal var screen: Shader? = null
    private var running = false
    private var from = 0L

    /** Half the width, in units. */
    internal var half = 160f

    /** Seconds into the loop. */
    var clock = shot.pose

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (tall * dp).toInt())

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        half = w / 2f / (h / UNITS)
        back = LinearGradient(0f, 0f, 0f, UNITS, AppTheme.mix(0xFF20242E.toInt(), accent, 0.30f), 0xFF0D0E12.toInt(), Shader.TileMode.CLAMP)
        screen = LinearGradient(0f, 14f, 0f, UNITS, AppTheme.mix(0xFF3A4152.toInt(), accent, 0.35f), 0xFF1B1E27.toInt(), Shader.TileMode.CLAMP)
    }

    override fun onVisibilityAggregated(visible: Boolean) {
        super.onVisibilityAggregated(visible)
        if (visible == running) return
        running = visible
        from = 0L
        Choreographer.getInstance().removeFrameCallback(this)
        if (visible && ValueAnimator.areAnimatorsEnabled()) Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(now: Long) {
        if (!running) return
        if (from == 0L) from = now
        // Scrolled off the page: keep time, but don't draw.
        if (getLocalVisibleRect(seen)) {
            val t = (now - from) / 1e9
            clock = (t % LOOP).toFloat()
            shot = shots[((t / LOOP).toLong() % shots.size).toInt()]
            invalidate()
        }
        Choreographer.getInstance().postFrameCallback(this)
    }

    // ---- timing: every shot starts and ends its loop the same way ------------------------------

    /** 0 before [a], 1 after [b], soft in between. */
    internal fun go(a: Float, b: Float, t: Float = clock): Float {
        val u = ((t - a) / (b - a)).coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }

    /** Like [go], and a little past the mark first, as the island does. */
    internal fun pop(a: Float, b: Float) = CoreUi.pop((clock - a) / (b - a))

    /** There from [a] to [b], back again by the end of the loop. */
    internal fun stay(a: Float, b: Float) = if (clock < b) pop(a, a + 0.5f) else 1f - go(b, b + 0.4f)

    internal fun wave(speed: Float) = sin(clock / LOOP * 2 * PI * speed).toFloat()

    internal fun mix(a: Float, b: Float, k: Float) = a + (b - a) * k

    // ---- small things to draw with -------------------------------------------------------------

    internal fun ink(c: Int, a: Float = 1f): Paint {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = AppTheme.withAlpha(c, (Color.alpha(c) * a.coerceIn(0f, 1f)).toInt())
        return paint
    }

    internal fun box(c: Canvas, l: Float, t: Float, r: Float, b: Float, round: Float, p: Paint) {
        rect.set(l, t, r, b)
        c.drawRoundRect(rect, round, round, p)
    }

    /** A line of "text". */
    internal fun line(c: Canvas, x: Float, y: Float, w: Float, a: Float = 1f, tall: Float = 4f) = box(c, x, y, x + w, y + tall, tall / 2, ink(Color.WHITE, a))

    internal fun glyph(c: Canvas, g: String, x: Float, y: Float, size: Float, color: Int = Color.WHITE, a: Float = 1f) = Glyphs.draw(c, g, x, y, size, ink(color, a))

    /** The top of a phone, with its status bar; the island goes on top of it. */
    internal fun phone(c: Canvas) {
        box(c, -112f, 12f, 112f, 170f, 24f, ink(0xFF08090B.toInt()))
        paint.shader = screen
        box(c, -108f, 16f, 108f, 170f, 20f, paint)
        words.typeface = Typeface.DEFAULT_BOLD
        words.textSize = 8f
        words.color = 0xCCFFFFFF.toInt()
        c.drawText("10:08", -86f, 32f, words)
        glyph(c, Glyphs.BATTERY, 90f, 29f, 10f, a = 0.8f)
        glyph(c, Glyphs.WIFI, 78f, 29f, 10f, a = 0.8f)
    }

    internal fun black(c: Canvas, l: Float, t: Float, r: Float, b: Float, round: Float) {
        box(c, l, t, r, b, round, ink(Color.BLACK))
    }

    /** Five bars that move with music. */
    internal fun bars(c: Canvas, x: Float, y: Float, a: Float) {
        for (i in 0..3) {
            val h = 2.5f + 4f * abs(sin(clock * 5f + i * 1.3f))
            box(c, x + i * 3.6f, y - h, x + i * 3.6f + 2f, y + h, 1f, ink(accent, a))
        }
    }

    /** Where a finger presses. */
    internal fun finger(c: Canvas, x: Float, y: Float, k: Float) {
        if (k <= 0f) return
        c.drawCircle(x, y, 13f - 4f * k, ink(Color.WHITE, 0.38f * k))
    }

    internal fun hills(c: Canvas, y: Float, shift: Float, size: Float, color: Int) {
        path.rewind()
        path.moveTo(-half - 40f, UNITS + 60f)
        var x = -half - 40f
        while (x <= half + 40f) {
            path.lineTo(x, y + size * sin((x - shift) / 34f) + size * 0.5f * sin((x - shift) / 13f))
            x += 6f
        }
        path.lineTo(half + 40f, UNITS + 60f)
        path.close()
        c.drawPath(path, ink(color))
    }

    // ---- the shots -----------------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        val u = height / UNITS
        canvas.save()
        clip.rewind()
        clip.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), height * CORNER, height * CORNER, Path.Direction.CW)
        canvas.clipPath(clip)
        canvas.translate(width / 2f, 0f)
        canvas.scale(u, u)
        paint.shader = back
        paint.style = Paint.Style.FILL
        paint.alpha = 255
        canvas.drawRect(-half, 0f, half, UNITS, paint)
        when (shot) {
            Shot.GROUPS -> pages(canvas, 0f)
            Shot.PLACE -> pages(canvas, go(0.2f, 1f) - go(3.7f, 4f))
            Shot.NOTES -> notes(canvas)
            Shot.LOG -> log(canvas)
            Shot.EVENTS -> events(canvas)
            Shot.NOTICE -> notice(canvas)
            Shot.CALL -> call(canvas)
            Shot.POUR -> pour(canvas)
            Shot.DOTS -> dots(canvas)
            Shot.NOTCH -> notch(canvas)
            Shot.PUNCHES -> punches(canvas)
            Shot.CORNER -> corner(canvas)
            Shot.PLAYER -> player(canvas)
            Shot.TOUCH -> touch(canvas)
            Shot.PARALLAX -> tilted(canvas)
            Shot.FOUR_D -> parallax(canvas)
            Shot.SUPER -> film(canvas)
            Shot.CHARGE -> charging(canvas)
            Shot.UNLOCK -> unlock(canvas)
            Shot.AOD -> aod(canvas)
            Shot.STANDBY -> standby(canvas)
            Shot.TORCH -> torch(canvas)
            Shot.SHAKE -> shake(canvas)
            Shot.MUSIC -> music(canvas)
            Shot.TRACKPAD -> trackpad(canvas)
            Shot.STATUS -> status(canvas)
            Shot.BUDDY -> buddy(canvas)
            Shot.LINKS -> {
                tile(canvas, Glyphs.NOTE, -30f, 59f + 3f * wave(2f), 40f)
                tile(canvas, Icons.SEND, 30f, 59f - 3f * wave(2f), 40f)
            }
            else -> note(canvas, shot)
        }
        canvas.restore()
    }

    internal fun tile(c: Canvas, g: String, x: Float, y: Float, size: Float) {
        box(c, x - size / 2, y - size / 2, x + size / 2, y + size / 2, size * 0.34f, ink(accent))
        glyph(c, g, x, y, size * 0.54f)
    }

    /** The list of groups, and one of them opening. [down] is how far the list is scrolled. */
    internal fun pages(c: Canvas, down: Float) {
        val open = go(1.5f, 1.9f) - go(3.1f, 3.5f)
        val icons = arrayOf(Icons.PUNCHES, Icons.IMAGE, Glyphs.MOON, Glyphs.TORCH, Icons.BRUSH)
        c.save()
        c.clipRect(-104f, 0f, 104f, UNITS)
        c.translate(-60f * open, -52f * down)
        for (i in icons.indices) {
            val y = 12f + i * 36f
            box(c, -92f, y, 92f, y + 31f, 10f, ink(0xFF0C0D10.toInt(), 0.85f * (1f - open)))
            box(c, -85f, y + 6f, -66f, y + 25f, 6f, ink(accent, 1f - open))
            glyph(c, icons[i], -75.5f, y + 15.5f, 11f, a = 1f - open)
            line(c, -58f, y + 8f, 52f + (i * 23) % 30, 0.95f * (1f - open))
            line(c, -58f, y + 18f, 116f - (i * 17) % 34, 0.4f * (1f - open), 3f)
        }
        val row = if (down > 0f) 2 else 1
        finger(c, 30f, 12f + row * 36f + 15f, go(1.2f, 1.4f) - go(1.5f, 1.7f))
        c.restore()
        if (open <= 0f) return
        c.save()
        c.translate(90f * (1f - open), 0f)
        line(c, -88f, 14f, 60f, open, 6f)
        for (i in 0..2) {
            val y = 32f + i * 28f
            box(c, -92f, y, 92f, y + 24f, 9f, ink(0xFF0C0D10.toInt(), 0.85f * open))
            line(c, -82f, y + 10f, 70f - i * 12f, 0.9f * open)
            toggle(c, 74f, y + 12f, if (i == 1) go(2.2f, 2.5f) else 1f, open)
        }
        c.restore()
    }

    internal fun toggle(c: Canvas, x: Float, y: Float, on: Float, a: Float) {
        box(c, x - 9f, y - 5f, x + 9f, y + 5f, 5f, ink(if (on > 0.5f) accent else 0xFF646469.toInt(), a))
        c.drawCircle(x - 4f + 8f * on, y, 3.6f, ink(Color.WHITE, a))
    }

    /** One entry of What's new; a tap goes to its setting. */
    internal fun notes(c: Canvas) {
        val open = go(1.6f, 2.1f) - go(3.5f, 3.9f)
        c.save()
        c.translate(-46f * open, 0f)
        val a = 1f - open
        box(c, -78f, 12f, 78f, 106f, 14f, ink(0xFF0C0D10.toInt(), 0.85f * a))
        box(c, -70f, 20f, 70f, 66f, 9f, ink(accent, 0.45f * a))
        val w = 20f + 16f * (0.5f + 0.5f * wave(2f))
        box(c, -w, 30f, w, 44f, 7f, ink(Color.BLACK, a))
        line(c, -68f, 76f, 62f, 0.95f * a, 5f)
        line(c, -68f, 87f, 126f, 0.4f * a, 3f)
        line(c, -68f, 94f, 90f, 0.4f * a, 3f)
        finger(c, 20f, 78f, go(1.2f, 1.4f) - go(1.6f, 1.8f))
        c.restore()
        if (open <= 0f) return
        c.save()
        c.translate(90f * (1f - open), 0f)
        line(c, -88f, 18f, 66f, open, 6f)
        box(c, -92f, 40f, 92f, 74f, 11f, ink(0xFF0C0D10.toInt(), 0.85f * open))
        line(c, -80f, 50f, 72f, 0.95f * open)
        line(c, -80f, 60f, 104f, 0.4f * open, 3f)
        toggle(c, 74f, 57f, go(2.5f, 2.8f), open)
        c.restore()
    }

    internal fun log(c: Canvas) {
        box(c, -92f, 14f, 92f, 140f, 12f, ink(0xFF08090B.toInt()))
        for (i in 0..6) {
            val a = go(0.2f + i * 0.35f, 0.4f + i * 0.35f) * (1f - go(3.6f, 3.9f))
            box(c, -82f, 25f + i * 13f, -62f, 29f + i * 13f, 2f, ink(accent, a))
            line(c, -56f, 25f + i * 13f, 50f + (i * 37) % 74, 0.6f * a)
        }
    }

    /** Music, a timer and the charger take turns in the pill. */
    internal fun events(c: Canvas) {
        phone(c)
        val each = LOOP / 3f
        val i = (clock / each).toInt().coerceIn(0, 2)
        val t = clock - i * each
        val k = CoreUi.pop(t / 0.4f) * (1f - go(each - 0.25f, each, t))
        val w = mix(17f, 52f, k)
        black(c, -w, 22f, w, 46f, 12f)
        val a = go(0.15f, 0.4f, t) * (1f - go(each - 0.4f, each - 0.2f, t))
        val g = arrayOf(Glyphs.NOTE, Glyphs.TIMER, Glyphs.BOLT)[i]
        glyph(c, g, -38f, 34f, 13f, if (i == 2) 0xFF4CD07D.toInt() else accent, a)
        if (i == 0) bars(c, 28f, 34f, a) else word(c, if (i == 1) "4:59" else "76%", 34f, 37.5f, 9.5f, a)
    }

    internal fun word(c: Canvas, t: String, x: Float, y: Float, size: Float, a: Float, weight: Int = 700) {
        words.textSize = size
        words.typeface = Typeface.create(Typeface.DEFAULT, weight, false)
        words.color = Color.argb((255 * a.coerceIn(0f, 1f)).toInt(), 255, 255, 255)
        c.drawText(t, x, y, words)
    }

    /** The pill opened into a card of its own; [k] 0 is the pill. Returns how clear its contents are. */
    internal fun card(c: Canvas, k: Float, tall: Float): Float {
        val w = mix(30f, 96f, k)
        val h = mix(24f, tall, k)
        black(c, -w, 22f, w, 22f + h, mix(12f, 20f, k.coerceIn(0f, 1f)))
        return ((k - 0.55f) / 0.4f).coerceIn(0f, 1f)
    }

    internal fun notice(c: Canvas) {
        phone(c)
        val a = card(c, stay(0.4f, 3f), 74f)
        c.drawCircle(-74f, 45f, 11f, ink(accent, a))
        glyph(c, Glyphs.BELL, -74f, 45f, 12f, a = a)
        line(c, -56f, 38f, 62f, 0.95f * a)
        line(c, -56f, 48f, 118f, 0.45f * a, 3f)
        val press = go(1.8f, 2f) - go(2.3f, 2.5f)
        box(c, -84f, 66f, -4f, 86f, 10f, ink(AppTheme.mix(0xFF2C2F37.toInt(), accent, press), a))
        box(c, 4f, 66f, 84f, 86f, 10f, ink(0xFF2C2F37.toInt(), a))
        line(c, -58f, 74f, 28f, a)
        line(c, 28f, 74f, 32f, 0.8f * a)
        finger(c, -44f, 76f, press)
    }

    internal fun call(c: Canvas) {
        phone(c)
        val a = card(c, stay(0.4f, 2.5f), 52f)
        c.drawCircle(-72f, 48f, 14f, ink(0xFF5B6272.toInt(), a))
        c.drawCircle(-72f, 44.5f, 4.6f, ink(Color.WHITE, 0.9f * a))
        box(c, -79f, 50.5f, -65f, 57f, 4f, ink(Color.WHITE, 0.9f * a))
        line(c, -48f, 41f, 48f, 0.95f * a)
        line(c, -48f, 51f, 28f, 0.45f * a, 3f)
        val press = go(1.9f, 2.1f) - go(2.4f, 2.6f)
        c.drawCircle(72f, 48f, 14f - 2f * press, ink(0xFFFF453A.toInt(), a))
        c.save()
        c.rotate(135f, 72f, 48f)
        glyph(c, Glyphs.PHONE, 72f, 48f, 15f, a = a)
        c.restore()
        finger(c, 72f, 48f, press)
    }

    /** An app narrows and slips into the pill, which swells as it swallows. */
    internal fun pour(c: Canvas) {
        phone(c)
        val k = go(0.9f, 1.7f)
        val gulp = go(1.4f, 1.7f) - go(1.7f, 2.2f)
        val back = go(3.5f, 3.9f)
        val w = mix(30f, 46f, pop(1.5f, 2f)) + 5f * gulp - 16f * back
        if (k < 1f) {
            val half = mix(108f, 14f, k)
            val top = mix(16f, 30f, k)
            val low = mix(150f, 44f, go(0.9f, 1.65f))
            val neck = mix(1f, 0.35f, sin(k * PI).toFloat())
            path.rewind()
            path.moveTo(-half * neck, top)
            path.lineTo(half * neck, top)
            path.cubicTo(half * neck, mix(top, low, 0.45f), half, mix(top, low, 0.4f), half, low - 6f)
            path.quadTo(half, low, half - 8f, low)
            path.lineTo(-half + 8f, low)
            path.quadTo(-half, low, -half, low - 6f)
            path.cubicTo(-half, mix(top, low, 0.4f), -half * neck, mix(top, low, 0.45f), -half * neck, top)
            path.close()
            // Inside the screen, and up from its bottom edge when the loop starts.
            c.save()
            clip.rewind()
            clip.addRoundRect(-108f, 16f, 108f, 170f, 20f, 20f, Path.Direction.CW)
            c.clipPath(clip)
            c.translate(0f, 110f * (1f - go(0f, 0.4f)))
            c.drawPath(path, ink(AppTheme.mix(accent, 0xFF101218.toInt(), 0.35f)))
            val a = 1f - go(0.9f, 1.3f)
            box(c, -36f, 56f, 36f, 100f, 10f, ink(Color.WHITE, 0.85f * a))
            glyph(c, Glyphs.NOTE, 0f, 78f, 26f, accent, a)
            c.restore()
        }
        black(c, -w, 22f - gulp, w, 46f + 2f * gulp, 13f)
        val a = go(1.8f, 2.1f) * (1f - go(3.4f, 3.6f))
        glyph(c, Glyphs.NOTE, -33f, 34f, 13f, accent, a)
        bars(c, 24f, 34f, a)
    }

    /** Two dots snap off the pill, one after the other. */
    internal fun dots(c: Canvas) {
        phone(c)
        c.save()
        // Room for both dots before the status icons.
        c.translate(-15f, 0f)
        black(c, -46f, 22f, 26f, 46f, 12f)
        glyph(c, Glyphs.NOTE, -33f, 34f, 13f, accent)
        bars(c, -1f, 34f, 1f)
        for (i in 1 downTo 0) {
            val k = stay(0.4f + i * 0.5f, 3f + (1 - i) * 0.2f)
            val r = 11f * k.coerceIn(0f, 1f)
            val x = mix(14f, 45f + i * 26f, k)
            if (i == 0 && Metaball.bridge(path, 14f, 34f, 12f, x, 34f, r, 29f)) c.drawPath(path, ink(Color.BLACK))
            c.drawCircle(x, 34f, r, ink(Color.BLACK))
            glyph(c, if (i == 0) Glyphs.TIMER else Glyphs.DOWNLOAD, x, 34f, 12f * k.coerceIn(0f, 1f), if (i == 0) 0xFFFFB340.toInt() else 0xFF4CD07D.toInt(), go(0.6f, 1f, k))
        }
        c.restore()
    }

    /** A tablet's top edge: the notch opens into a player and goes back up. */
    private fun notch(c: Canvas) {
        box(c, -132f, 12f, 132f, 170f, 14f, ink(0xFF08090B.toInt()))
        paint.shader = screen
        box(c, -126f, 18f, 126f, 170f, 9f, paint)
        val k = stay(0.7f, 3f)
        val w = mix(42f, 74f, k)
        val low = mix(40f, 88f, k)
        val round = mix(8f, 16f, k.coerceIn(0f, 1f))
        c.save()
        c.clipRect(-126f, 18f, 126f, UNITS)
        black(c, -w, 18f - round, w, low, round)
        c.restore()
        // The inward curves where it meets the edge.
        for (s in intArrayOf(-1, 1)) {
            path.rewind()
            path.moveTo(s * (w + 6f), 18f)
            path.quadTo(s * w, 18f, s * w, 24f)
            path.lineTo(s * (w - 1f), 24f)
            path.lineTo(s * (w - 1f), 18f)
            path.close()
            c.drawPath(path, ink(Color.BLACK))
        }
        val o = k.coerceIn(0f, 1f)
        val art = mix(15f, 28f, o)
        val x = -w + mix(5f, 12f, o)
        val y = mix(21.5f, 28f, o)
        box(c, x, y, x + art, y + art, mix(4f, 7f, o), ink(accent))
        glyph(c, Glyphs.NOTE, x + art / 2, y + art / 2, art * 0.6f)
        bars(c, w - mix(20f, 28f, o), y + art / 2, 1f)
        val a = go(0.6f, 1f, k)
        line(c, x + art + 9f, 34f, 46f, 0.9f * a)
        line(c, x + art + 9f, 44f, 30f, 0.45f * a)
        line(c, -w + 12f, 70f, 2 * w - 24f, 0.25f * a)
        line(c, -w + 12f, 70f, (2 * w - 24f) * 0.4f, 0.9f * a)
    }

    internal fun punches(c: Canvas) {
        phone(c)
        val k = stay(0.5f, 3.1f)
        for (s in intArrayOf(-1, 1)) {
            val x = s * 33f * k
            val r = 12f * k.coerceIn(0f, 1.1f)
            if (Metaball.bridge(path, 0f, 36f, 12f, x, 36f, r, 30f)) c.drawPath(path, ink(Color.BLACK))
            c.drawCircle(x, 36f, r, ink(Color.BLACK))
        }
        c.drawCircle(0f, 36f, 12f, ink(Color.BLACK))
        c.drawCircle(0f, 36f, 3f, ink(0xFF2A3350.toInt()))
        val a = go(0.7f, 1f, k)
        c.drawCircle(-33f * k, 36f, 9f * a, ink(accent, a))
        if (a > 0f) bars(c, 33f * k - 6.4f, 36f, a)
    }

    internal fun corner(c: Canvas) {
        phone(c)
        // The camera sits where the clock was.
        val k = stay(0.5f, 3.1f)
        paint.shader = screen
        paint.alpha = 255
        c.drawRect(-102f, 22f, -68f, 40f, paint)
        black(c, -98f, 24f, mix(-74f, 6f, k), 48f, 12f)
        c.drawCircle(-86f, 36f, 3f, ink(0xFF2A3350.toInt()))
        val a = go(0.7f, 1f, k)
        glyph(c, Glyphs.NOTE, -62f, 36f, 13f, accent, a)
        bars(c, -18f, 36f, a)
    }

    internal fun player(c: Canvas) {
        phone(c)
        val k = stay(0.5f, 3f)
        val a = card(c, k, 76f)
        val art = mix(9f, 17f, k.coerceIn(0f, 1f))
        val x = mix(-19f, -72f, k)
        val y = mix(34f, 46f, k)
        box(c, x - art, y - art, x + art, y + art, art * 0.4f, ink(accent))
        glyph(c, Glyphs.NOTE, x, y, art * 1.1f)
        line(c, -46f, 38f, 66f, 0.95f * a)
        line(c, -46f, 48f, 44f, 0.45f * a, 3f)
        line(c, -84f, 71f, 168f, 0.2f * a, 3f)
        box(c, -84f, 71f, -84f + 26f * clock, 74f, 1.5f, ink(accent, a))
        glyph(c, Glyphs.PREV, -26f, 86f, 13f, a = a)
        glyph(c, Glyphs.PAUSE, 0f, 86f, 15f, a = a)
        glyph(c, Glyphs.NEXT, 26f, 86f, 13f, a = a)
    }

    /** Two taps on the island open the camera. */
    internal fun touch(c: Canvas) {
        phone(c)
        black(c, -30f, 22f, 30f, 46f, 12f)
        finger(c, 0f, 34f, (go(0.5f, 0.65f) - go(0.65f, 0.85f)) + (go(0.95f, 1.1f) - go(1.1f, 1.3f)))
        val k = stay(1.3f, 3.3f)
        if (k > 0f) tile(c, Icons.PUNCHES, 0f, mix(50f, 82f, k), 38f * k)
    }

    /** The phone tilts, and what is near moves more than what is far. */
    internal fun tilted(c: Canvas) {
        val x = wave(1f)
        c.save()
        c.rotate(5f * x, 0f, 59f)
        c.scale(1f - 0.05f * abs(x), 1f)
        box(c, -96f, 8f, 96f, 110f, 16f, ink(0xFF08090B.toInt()))
        clip.rewind()
        clip.addRoundRect(-92f, 12f, 92f, 106f, 13f, 13f, Path.Direction.CW)
        c.clipPath(clip)
        paint.shader = screen
        paint.alpha = 255
        c.drawRect(-92f, 12f, 92f, 106f, paint)
        c.drawCircle(40f - 4f * x, 36f, 13f, ink(0xFFFFE2B0.toInt()))
        hills(c, 64f, -6f * x, 8f, AppTheme.mix(0xFF2A3042.toInt(), accent, 0.55f))
        hills(c, 82f, 14f * x + 50f, 7f, AppTheme.mix(0xFF1C2130.toInt(), accent, 0.32f))
        hills(c, 98f, 34f * x + 20f, 8f, 0xFF090A0E.toInt())
        c.restore()
    }

    /** It drifts by itself, with dust between what is near and what is far. */
    internal fun parallax(c: Canvas) {
        val x = wave(1f)
        c.drawCircle(46f - 5f * x, 36f, 15f, ink(0xFFFFE2B0.toInt()))
        hills(c, 66f, -8f * x, 9f, AppTheme.mix(0xFF2A3042.toInt(), accent, 0.55f))
        hills(c, 84f, 14f * x + 50f, 8f, AppTheme.mix(0xFF1C2130.toInt(), accent, 0.32f))
        for (i in 0 until 14) {
            val px = ((i * 53f + clock * 12f) % (2 * half)) - half + 22f * x
            c.drawCircle(px, 14f + (i * 37) % 84 + 4f * wave(1f + i % 3), 1.2f + i % 3 * 0.5f, ink(Color.WHITE, 0.55f))
        }
        hills(c, 104f, 34f * x + 20f, 9f, 0xFF090A0E.toInt())
    }

    /** The lock screen's video runs on to the home screen. */
    internal fun film(c: Canvas) {
        val k = go(0.6f, 3f) - go(3.6f, 4f)
        c.drawCircle(mix(-60f, 50f, k), 70f - 40f * sin(k * PI * 0.6f).toFloat(), 14f, ink(AppTheme.mix(0xFFFFB36B.toInt(), 0xFFFFF0D0.toInt(), k)))
        hills(c, 74f, 30f * k, 9f, AppTheme.mix(0xFF2A3042.toInt(), accent, 0.5f))
        hills(c, 94f, 60f * k + 40f, 8f, 0xFF0B0D13.toInt())
        glyph(c, Icons.LOCK_OPEN, 0f, 26f, 15f, a = 1f - go(1.2f, 1.6f))
        for (i in -1..1) {
            val a = go(1.7f, 2.1f) * (1f - go(3.5f, 3.8f))
            box(c, i * 34f - 11f, 84f, i * 34f + 11f, 106f, 7f, ink(if (i == 0) accent else Color.WHITE, 0.85f * a))
        }
    }

    /** The real charging animation, in a phone on its side. */
    internal fun charging(c: Canvas) {
        box(c, -100f, 8f, 100f, 110f, 16f, ink(0xFF08090B.toInt()))
        c.save()
        clip.rewind()
        clip.addRoundRect(-96f, 12f, 96f, 106f, 13f, 13f, Path.Direction.CW)
        c.clipPath(clip)
        c.translate(-96f, 12f)
        charge.showPercent = false
        charge.draw(c, 192f, 94f, clock * (ChargeScene.SECONDS / LOOP))
        c.restore()
        word(c, "76%", 0f, 66f, 24f, go(0.3f, 0.8f) - go(3.4f, 3.8f), 300)
    }

    internal fun unlock(c: Canvas) {
        phone(c)
        val k = go(0.7f, 1.9f) - go(3.6f, 4f)
        val y = 88f
        c.save()
        clip.rewind()
        clip.addRoundRect(-108f, 16f, 108f, 170f, 20f, 20f, Path.Direction.CW)
        c.clipPath(clip)
        c.drawRect(-108f, 16f, 108f, UNITS, ink(Color.BLACK, 0.7f))
        if (k > 0f) {
            clip.rewind()
            clip.addCircle(0f, y, 150f * k, Path.Direction.CW)
            c.clipPath(clip)
            phone(c)
            for (i in -1..1) box(c, i * 40f - 13f, 76f, i * 40f + 13f, 102f, 8f, ink(if (i == 0) accent else Color.WHITE, 0.85f))
        }
        c.restore()
        paint.shader = null
        paint.style = Paint.Style.STROKE
        for (i in 0..2) {
            val r = 14f + 130f * k - i * 7f * (1f - k)
            if (r <= 0f || k >= 1f) continue
            paint.strokeWidth = 2.4f
            paint.color = AppTheme.withAlpha(AppTheme.lighten(accent, 0.3f), (220 * (1f - k)).toInt())
            c.drawCircle(0f, y, r, paint)
        }
        paint.style = Paint.Style.FILL
    }

    internal fun aod(c: Canvas) {
        box(c, -112f, 12f, 112f, 170f, 24f, ink(0xFF2B2E36.toInt()))
        c.save()
        clip.rewind()
        clip.addRoundRect(-108f, 16f, 108f, 170f, 20f, 20f, Path.Direction.CW)
        c.clipPath(clip)
        c.drawColor(Color.BLACK)
        val a = go(0.6f, 1.3f) - go(3.4f, 3.9f)
        hills(c, 78f, 0f, 9f, AppTheme.mix(Color.BLACK, accent, 0.55f * a))
        hills(c, 98f, 50f, 8f, AppTheme.mix(Color.BLACK, accent, 0.25f * a))
        c.restore()
        word(c, "10:08", 0f, 56f, 28f, 0.85f, 300)
    }

    internal fun standby(c: Canvas) {
        box(c, -100f, 8f, 100f, 110f, 16f, ink(0xFF2B2E36.toInt()))
        box(c, -96f, 12f, 96f, 106f, 13f, ink(Color.BLACK))
        word(c, "10", -58f, 69f, 32f, 0.95f, 500)
        word(c, ":", -34f, 66f, 30f, 0.45f + 0.5f * abs(wave(2f)), 500)
        word(c, "08", -10f, 69f, 32f, 0.95f, 500)
        for (i in 0 until 28) {
            val x = 28f + (i % 7) * 9.4f
            val y = 38f + (i / 7) * 13f
            if (i == 16) c.drawCircle(x, y, 5f, ink(accent)) else c.drawCircle(x, y, 1.7f, ink(Color.WHITE, 0.5f))
        }
    }

    internal fun beam(c: Canvas, x: Float, y: Float, r: Float, k: Float) {
        if (k <= 0.01f) return
        paint.shader = RadialGradient(
            x, y, r,
            intArrayOf(Color.argb((235 * k).toInt(), 255, 250, 232), Color.argb((90 * k).toInt(), 255, 236, 190), Color.TRANSPARENT),
            floatArrayOf(0f, 0.25f, 1f), Shader.TileMode.CLAMP,
        )
        paint.alpha = 255
        c.drawCircle(x, y, r, paint)
        paint.shader = null
    }

    /** It fades in and out, instead of cutting. */
    internal fun torch(c: Canvas) {
        val k = go(0.4f, 1.5f) - go(2.6f, 3.7f)
        beam(c, 0f, 40f, 40f + 44f * k, k)
        tile(c, Glyphs.TORCH, 0f, 76f, 46f)
        for (i in 0..4) box(c, -32f + i * 13f, 105f, -22f + i * 13f, 108f, 1.5f, ink(Color.WHITE, 0.2f + 0.8f * go(i / 5f, (i + 1) / 5f, k)))
    }

    internal fun shake(c: Canvas) {
        fun swing(at: Float) = ((1 - cos(2 * PI * ((clock - at) / 0.36f).coerceIn(0f, 1f))) / 2).toFloat()
        c.save()
        c.rotate(-12f + 50f * (swing(0.6f) + swing(1f)), 0f, 130f)
        val k = go(1.35f, 1.6f) - go(3f, 3.4f)
        box(c, -22f, 14f, 22f, 100f, 9f, ink(0xFF5B6272.toInt()))
        box(c, -20.8f, 15.2f, 20.8f, 98.8f, 8f, ink(0xFF2A2F3A.toInt()))
        for (i in 0..2) c.drawCircle(-12f, 26f + i * 13f, 5f, ink(0xFF14171D.toInt()))
        c.drawCircle(0f, 26f, 2.2f, ink(0xFF8A8F9A.toInt()))
        beam(c, 0f, 26f, 60f, k)
        c.restore()
    }

    /** A phone hums a tune: the notes come out of it as waves, higher ones quicker. */
    private fun music(c: Canvas) {
        val notes = floatArrayOf(0.35f, 0.35f, 0.5f, 0.8f, 0.8f, 0.5f, 0.35f, 0.15f)
        val at = clock / LOOP * notes.size
        val k = at.toInt().coerceAtMost(notes.size - 1)
        val hit = 1f - (at - k)
        val shake = 1.6f * hit * sin(clock * (50f + 50f * notes[k]))
        c.save()
        c.translate(shake, 0f)
        box(c, -22f, 14f, 22f, 104f, 9f, ink(0xFF08090B.toInt()))
        paint.shader = screen
        box(c, -19f, 17f, 19f, 101f, 7f, paint)
        glyph(c, Glyphs.NOTE, 0f, 59f, 22f)
        c.restore()
        for (side in intArrayOf(-1, 1)) {
            path.rewind()
            for (i in 0..60) {
                val x = 32f + i * 1.3f
                val y = 59f + 20f * hit * (1f - i / 60f) * sin(i * (0.25f + 0.55f * notes[k]) - clock * 14f)
                if (i == 0) path.moveTo(side * x, y) else path.lineTo(side * x, y)
            }
            val p = ink(accent, 0.35f + 0.65f * hit)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 3f
            c.drawPath(path, p)
            p.style = Paint.Style.FILL
        }
    }

    /** Two swipes from the edge, the pad opens, and its pointer goes to tap something far away. */
    private fun trackpad(c: Canvas) {
        box(c, -112f, 10f, 112f, 170f, 14f, ink(0xFF08090B.toInt()))
        paint.shader = screen
        box(c, -107f, 15f, 107f, 170f, 10f, paint)
        for (i in 0..2) box(c, -96f + i * 34f, 26f, -68f + i * 34f, 54f, 8f, ink(Color.WHITE, 0.16f))
        val hit = go(2.55f, 2.65f) - go(3.3f, 3.6f)
        box(c, -96f, 26f, -68f, 54f, 8f, ink(accent, hit))
        for (at in floatArrayOf(0.15f, 0.6f)) finger(c, 108f - 38f * go(at, at + 0.3f), 78f, go(at, at + 0.08f) - go(at + 0.24f, at + 0.36f))
        val k = go(0.95f, 1.2f) - go(3.7f, 4f)
        val way = go(1.4f, 2.3f)
        box(c, 32f, 54f, 98f, 108f, 11f, ink(0xFF1B1B1F.toInt(), k))
        box(c, 35f, 63f, 86f, 105f, 8f, ink(Color.WHITE, 0.12f * k))
        box(c, 58f, 57.5f, 72f, 59.5f, 1f, ink(Color.WHITE, 0.5f * k))
        box(c, 91.2f, 70f, 92.8f, 98f, 0.8f, ink(Color.WHITE, 0.5f * k))
        finger(c, mix(74f, 50f, way), mix(92f, 78f, way), (go(1.25f, 1.4f) - go(2.3f, 2.4f) + go(2.45f, 2.55f) - go(2.65f, 2.75f)) * k)
        val x = mix(10f, -82f, way)
        val y = mix(72f, 40f, way)
        path.rewind()
        path.moveTo(x, y)
        path.lineTo(x, y + 13f)
        path.lineTo(x + 3.4f, y + 10f)
        path.lineTo(x + 9.5f, y + 9.3f)
        path.close()
        c.drawPath(path, ink(Color.WHITE, k))
    }

    /** A picture lands on the battery, and empties with it. */
    internal fun status(c: Canvas) {
        box(c, -104f, 36f, 104f, 82f, 23f, ink(0xFF08090B.toInt()))
        word(c, "10:08", -70f, 65f, 17f, 0.95f)
        glyph(c, Icons.SIGNAL, 10f, 59f, 20f, a = 0.9f)
        glyph(c, Glyphs.WIFI, 40f, 59f, 21f, a = 0.9f)
        val k = go(0.6f, 1.2f) - go(3.6f, 3.9f)
        glyph(c, Glyphs.BATTERY, 72f, 59f, 24f, a = 0.9f * (1f - k))
        val y = mix(16f, 59f, k)
        glyph(c, Glyphs.HEART, 72f, y, 29f, 0xFF5B6272.toInt(), k)
        c.save()
        c.clipRect(50f, y - 14f + 20f * go(1.6f, 3.2f), 94f, y + 20f)
        glyph(c, Glyphs.HEART, 72f, y, 29f, 0xFFFF4F6D.toInt(), k)
        c.restore()
    }

    internal fun buddy(c: Canvas, color: Int = accent) {
        val u = ((clock - 1.2f) / 0.75f).coerceIn(0f, 1f)
        val up = 26f * sin(u * PI).toFloat()
        val squash = if (u > 0f && u < 1f) 0f else 1.2f * wave(3f)
        val y = 74f - up
        c.save()
        c.scale(1f + up / 130f, 1f)
        box(c, -22f, 100f, 22f, 105f, 2.5f, ink(Color.BLACK, 0.35f - up / 130f))
        c.restore()
        box(c, -27f - squash, y - 25f + squash, 27f + squash, y + 26f, 24f, ink(color))
        val look = 4f * (go(2.3f, 2.5f) - go(3.2f, 3.4f))
        val open = if (clock in 0.7f..0.85f || clock in 3.6f..3.75f) 0.15f else 1f
        for (s in intArrayOf(-1, 1)) {
            rect.set(s * 9f - 3.4f + look, y - 4f - 5f * open, s * 9f + 3.4f + look, y - 4f + 5f * open)
            c.drawOval(rect, ink(0xFF14171D.toInt()))
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.strokeCap = Paint.Cap.ROUND
        rect.set(-5f + look, y + 1f, 5f + look, y + 8f)
        c.drawArc(rect, 20f, 140f, false, paint)
        paint.style = Paint.Style.FILL
    }

    companion object {
        /** How tall it is, in dp, and the units that stands for. */
        const val HEIGHT = 132f
        private const val CORNER = 18f / HEIGHT
        private const val UNITS = 118f

        /** Every shot runs this long, then starts over. */
        const val LOOP = 4.2f
    }
}
