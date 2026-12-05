/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

/*
 * One UI 9 quick panel pieces, measured on the CONTROL_PANEL capture (1080x2340, 2.8125 px/dp):
 * - surfaces: dark glass, black at ~15% over the blurred wallpaper, with a 1px lighter rim
 * - round toggles 65dp: on = #D5D5D5 with a dark glyph, off = white ~20% with a white glyph
 * - pill tiles 72.5dp tall, fully rounded, a 45.5dp icon circle inset 14dp, label at 66dp, 16sp/600
 * - two tall sliders 67dp x 238dp: track white ~25%, fill #E5E5E5 from the bottom
 * - a 155dp card of small 43dp round toggles (off white ~20%, on #B3B3B5), four to a row
 */

/** Surface look, set from the quick panel settings (glass opacity and refraction). */
object PanelStyle {
    var surface = 0x26000000
    var edge = 0x24FFFFFF
    /** 0..1: how strongly the rim catches the light along the top edge. */
    var refraction = 0.5f
    /** How much the see-through glass body is darkened, for readable white text on top. */
    var glassDim = 0.45f
    // GlassLayer's glass style (1 = its default, up to 2).
    var blur = 1f
    var refract = 1f
    var reflect = 1f
    var rim = 1f
    var shadow = 1f
    // The open island (music player and events): liquid glass on/off and its own strength.
    var islandGlass = true
    var islandRefract = 1f
    var islandBlur = 0.6f
    var islandDim = 0.45f
    var islandGlassCompact = false

    fun apply(p: android.content.SharedPreferences) {
        islandGlass = p.getBoolean(Prefs.ISLAND_GLASS, true)
        islandRefract = p.getInt(Prefs.ISLAND_REFRACT, 100) / 100f
        islandBlur = p.getInt(Prefs.ISLAND_BLUR, 60) / 100f
        islandDim = p.getInt(Prefs.ISLAND_DIM, 45) / 100f
        islandGlassCompact = p.getString(Prefs.ISLAND_GLASS_WHERE, Prefs.GLASS_OPEN) == Prefs.GLASS_ALWAYS
        CaptureHub.maxFps = (p.getString(Prefs.GLASS_FPS, "60")?.toIntOrNull() ?: 60).coerceIn(30, 120)
        val opacity = p.getInt(Prefs.PANEL_GLASS, 15).coerceIn(0, 100)
        surface = Color.argb((255 * opacity / 100f).toInt(), 0, 0, 0)
        refraction = p.getInt(Prefs.PANEL_REFRACTION, 50) / 100f
        glassDim = (0.3f + opacity / 100f).coerceIn(0f, 0.9f)
        blur = p.getInt(Prefs.GLASS_BLUR, 100) / 100f
        refract = p.getInt(Prefs.GLASS_REFRACT, 100) / 100f
        reflect = p.getInt(Prefs.GLASS_REFLECT, 100) / 100f
        rim = p.getInt(Prefs.GLASS_RIM, 100) / 100f
        shadow = p.getInt(Prefs.GLASS_SHADOW, 100) / 100f
        edge = Color.argb((255 * (0.06f + 0.16f * refraction)).toInt(), 255, 255, 255)
    }
}

const val OFF_FILL = 0x33FFFFFF
const val ON_FILL = 0xFFD5D5D5.toInt()
const val ON_GLYPH = 0xFF222222.toInt()
const val SMALL_OFF_FILL = 0x33FFFFFF
const val SMALL_ON_FILL = 0xFFB3B3B5.toInt()
const val SLIDER_TRACK = 0x40FFFFFF

data class TileSpec(
    val id: String,
    val label: String,
    val glyph: String,
    val isOn: () -> Boolean,
    val subtitle: (() -> String?)? = null,
    val onClick: () -> Unit,
)

interface Refreshable {
    fun refresh()
}

fun glass(context: Context, radiusDp: Float): android.graphics.drawable.Drawable {
    val dp = context.resources.displayMetrics.density
    val base = GradientDrawable().apply {
        cornerRadius = radiusDp * dp
        setColor(PanelStyle.surface)
        setStroke(1, PanelStyle.edge)
    }
    // Every panel surface is liquid glass (user: "apply to all"); the gradients are only the
    // fallback where AGSL isn't available.
    // Refraction: a brighter rim along the top, fading down the sides.
    val sheen = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(Color.argb((255 * 0.22f * PanelStyle.refraction).toInt(), 255, 255, 255), 0, 0),
    ).apply {
        cornerRadius = radiusDp * dp
    }
    val rim = GradientDrawable().apply {
        cornerRadius = radiusDp * dp
        setColor(0)
        setStroke((1.2f * dp).toInt().coerceAtLeast(1), Color.argb((255 * 0.18f * PanelStyle.refraction).toInt(), 255, 255, 255))
    }
    val rimMask = android.graphics.drawable.ClipDrawable(rim, Gravity.TOP, android.graphics.drawable.ClipDrawable.VERTICAL).apply { level = 4000 }
    sheen.alpha = 90
    return GlassCard(base, android.graphics.drawable.LayerDrawable(arrayOf(rimMask, sheen)), radiusDp * dp, dp)
}

/** A panel surface lit by the GPU glass shader; the gradient [fallback] where AGSL isn't available. */
private class GlassCard(
    private val base: android.graphics.drawable.Drawable,
    private val fallback: android.graphics.drawable.Drawable,
    private val radius: Float,
    private val dp: Float,
) : android.graphics.drawable.Drawable() {
    private val shader = GlassShader()
    private val rect = RectF()

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        fallback.bounds = bounds
    }

    override fun draw(canvas: Canvas) {
        rect.set(bounds)
        (callback as? View)?.let { host ->
            PanelGlass.drawBody(canvas, host, rect, radius, PanelStyle.refract * 0.5f, PanelStyle.glassDim)
        }
        base.bounds = bounds
        base.draw(canvas)
        if (!shader.draw(canvas, rect, radius, dp, PanelStyle.rim, PanelStyle.reflect, PanelStyle.shadow, PanelStyle.refract)) {
            fallback.draw(canvas)
        }
    }

    override fun setAlpha(alpha: Int) {
        fallback.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

fun View.jiggle(to: Float = 1f) {
    for (p in listOf(DynamicAnimation.SCALE_X, DynamicAnimation.SCALE_Y)) {
        SpringAnimation(this, p, to).apply {
            spring = SpringForce(to).setDampingRatio(0.35f).setStiffness(600f)
            start()
        }
    }
}

/** Squeezes on press and wobbles back on release. */
fun View.pressFeedback(event: MotionEvent) {
    when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start()
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
            animate().cancel()
            jiggle()
        }
    }
}

/** A round toggle. [small] is the 43dp kind in the bottom card. */
@SuppressLint("ViewConstructor")
class CircleTile(context: Context, val spec: TileSpec, private val small: Boolean) : View(context), Refreshable {
    private val dp = resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fg = Paint(Paint.ANTI_ALIAS_FLAG)
    private var on = false

    init {
        isClickable = true
        contentDescription = spec.label
        setOnClickListener {
            spec.onClick()
            refresh()
        }
    }

    override fun refresh() {
        on = runCatching { spec.isOn() }.getOrDefault(false)
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        pressFeedback(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        return super.onTouchEvent(event)
    }

    private val glassShader = GlassShader()
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val r = minOf(width, height) / 2f
        // Liquid glass, like the wide tiles: the screen behind through the glass, a lit rim.
        rect.set(width / 2f - r, height / 2f - r, width / 2f + r, height / 2f + r)
        if (!on) PanelGlass.drawBody(canvas, this, rect, r, PanelStyle.refract * 0.5f, PanelStyle.glassDim)
        bg.color = when {
            on && small -> SMALL_ON_FILL
            on -> ON_FILL
            else -> PanelStyle.surface
        }
        canvas.drawCircle(width / 2f, height / 2f, r, bg)
        if (!glassShader.draw(canvas, rect, r, dp, PanelStyle.rim, PanelStyle.reflect, PanelStyle.shadow, PanelStyle.refract) && !on) {
            bg.color = if (small) SMALL_OFF_FILL else OFF_FILL
            canvas.drawCircle(width / 2f, height / 2f, r, bg)
        }
        fg.color = if (on) ON_GLYPH else Color.WHITE
        Glyphs.draw(canvas, spec.glyph, width / 2f, height / 2f, if (small) 22f * dp else 26f * dp, fg)
    }
}

/**
 * A glass pill with an icon circle and a label (One UI's "Torch", "Modes"...). Long-press makes
 * it compact (just the circle) or full again: the "resizable" tiles.
 */
@SuppressLint("ViewConstructor")
class PillTile(context: Context, val spec: TileSpec, private val bareGlyph: Boolean = false) : View(context), Refreshable {
    private val dp = resources.displayMetrics.density
    var compact = false
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f }
    private val circle = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 16f * resources.displayMetrics.scaledDensity
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
    }
    private val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB3FFFFFF.toInt()
        textSize = 13f * resources.displayMetrics.scaledDensity
    }
    private val rect = RectF()
    private val glassShader = GlassShader()
    private var on = false
    private var subtitle: String? = null

    init {
        isClickable = true
        isLongClickable = true
        contentDescription = spec.label
        setOnClickListener {
            spec.onClick()
            refresh()
        }
    }

    override fun refresh() {
        on = runCatching { spec.isOn() }.getOrDefault(false)
        subtitle = runCatching { spec.subtitle?.invoke() }.getOrNull()
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        pressFeedback(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val w = if (compact) h else width.toFloat()
        rect.set(0f, 0f, w, h)
        PanelGlass.drawBody(canvas, this, rect, h / 2f, PanelStyle.refract * 0.5f, PanelStyle.glassDim)
        bg.color = PanelStyle.surface
        canvas.drawRoundRect(rect, h / 2f, h / 2f, bg)
        edge.color = PanelStyle.edge
        if (!glassShader.draw(canvas, rect, h / 2f, dp, PanelStyle.rim, PanelStyle.reflect, PanelStyle.shadow, PanelStyle.refract)) {
            rect.inset(0.5f, 0.5f)
            canvas.drawRoundRect(rect, h / 2f, h / 2f, edge)
        }
        val cr = 22.75f * dp
        val cx = if (compact) w / 2f else 14f * dp + cr
        if (!bareGlyph) {
            circle.color = if (on) ON_FILL else OFF_FILL
            canvas.drawCircle(cx, h / 2f, cr, circle)
        }
        fg.color = if (on && !bareGlyph) ON_GLYPH else Color.WHITE
        Glyphs.draw(canvas, spec.glyph, cx, h / 2f, if (bareGlyph) 28f * dp else 24f * dp, fg)
        if (compact) return
        val x = 66f * dp
        val avail = w - x - 14f * dp
        val s = subtitle
        if (s.isNullOrEmpty()) {
            canvas.drawText(fit(spec.label, title, avail), x, h / 2f - (title.descent() + title.ascent()) / 2f, title)
        } else {
            canvas.drawText(fit(spec.label, title, avail), x, h / 2f - 2f * dp, title)
            canvas.drawText(fit(s, sub, avail), x, h / 2f - sub.ascent() + 1f * dp, sub)
        }
    }

    private fun fit(text: String, paint: Paint, avail: Float): String {
        if (paint.measureText(text) <= avail) return text
        val n = paint.breakText(text, true, (avail - paint.measureText("…")).coerceAtLeast(0f), null)
        return text.take(n) + "…"
    }
}

/** A tall One UI slider: fills from the bottom, glyph at the bottom. Drag up and down. */
@SuppressLint("ViewConstructor")
class VerticalSlider(
    context: Context,
    private val glyph: String,
    private val glyphOnFill: Int,
    private val getter: () -> Float,
    /** Returns false when the value can't be set (missing permission). */
    private val setter: (Float) -> Boolean,
) : View(context), Refreshable {
    private val dp = resources.displayMetrics.density
    private var value = 0f
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SLIDER_TRACK }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE5E5E5.toInt() }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var blocked = false
    private var downY = 0f
    private var downValue = 0f

    init {
        refresh()
    }

    override fun refresh() {
        value = runCatching(getter).getOrDefault(0f).coerceIn(0f, 1f)
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                blocked = false
                downY = event.y
                downValue = value
                animate().scaleX(1.06f).setDuration(90).start()
            }
            MotionEvent.ACTION_MOVE -> {
                if (blocked) return true
                // Relative drag, like One UI: the finger moves the level, it doesn't jump to it.
                value = (downValue + (downY - event.y) / height).coerceIn(0f, 1f)
                // A refused or failing write (permission, DND, fixed volume, OEM quirk) stops the
                // drag and shows the real level again; it must never take the service down.
                if (!runCatching { setter(value) }.getOrDefault(false)) {
                    blocked = true
                    refresh()
                    return true
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                animate().cancel()
                jiggle()
            }
        }
        return true
    }

    private val glassShader = GlassShader()
    private val whole = RectF()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = w / 2f
        // A liquid glass tube: the screen behind through it, filled with milky light.
        whole.set(0f, 0f, w, h)
        PanelGlass.drawBody(canvas, this, whole, r, PanelStyle.refract * 0.5f, PanelStyle.glassDim)
        bg.color = PanelStyle.surface
        canvas.drawRoundRect(whole, r, r, bg)
        val fh = w + (h - w) * value
        rect.set(0f, h - fh, w, h)
        fill.color = 0xE6E5E5E5.toInt()
        canvas.drawRoundRect(rect, r, r, fill)
        glassShader.draw(canvas, whole, r, dp, PanelStyle.rim, PanelStyle.reflect, PanelStyle.shadow, PanelStyle.refract)
        icon.color = glyphOnFill
        Glyphs.draw(canvas, glyph, w / 2f, h - w / 2f, 24f * dp, icon)
    }
}

/** A plain glyph button (header icons, media controls). */
@SuppressLint("ViewConstructor")
class GlyphButton(context: Context, private val glyph: String, private val sizeDp: Float = 24f, onClick: () -> Unit) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    init {
        setOnClickListener { onClick() }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        pressFeedback(event)
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        Glyphs.draw(canvas, glyph, width / 2f, height / 2f, sizeDp * resources.displayMetrics.density, paint)
    }
}
