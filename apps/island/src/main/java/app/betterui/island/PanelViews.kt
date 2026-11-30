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
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

/*
 * One UI 9 quick panel pieces, measured on the CONTROL_PANEL capture (1080x2340):
 * - glass surfaces: white at ~14% over the blurred wallpaper, a faint lighter edge, big radii
 * - round toggles 65dp: on = light grey (#E3E3E3) with a dark glyph, off = glass with a white glyph
 * - pill tiles 72dp tall, fully rounded, with a 46dp icon circle on the left
 * - two tall sliders 67dp wide, fully rounded, filling from the bottom
 * - a card of small 43dp round toggles, four to a row
 */

const val GLASS_FILL = 0x26FFFFFF
const val GLASS_EDGE = 0x1FFFFFFF
const val ON_FILL = 0xFFE3E3E3.toInt()
const val ON_GLYPH = 0xFF2A2A2A.toInt()
const val SMALL_OFF_FILL = 0x40FFFFFF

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

fun glass(context: Context, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
    val dp = context.resources.displayMetrics.density
    cornerRadius = radiusDp * dp
    setColor(GLASS_FILL)
    setStroke((1 * dp).toInt().coerceAtLeast(1), GLASS_EDGE)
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

    override fun onDraw(canvas: Canvas) {
        val r = minOf(width, height) / 2f
        bg.color = when {
            on -> ON_FILL
            small -> SMALL_OFF_FILL
            else -> GLASS_FILL
        }
        canvas.drawCircle(width / 2f, height / 2f, r, bg)
        fg.color = if (on) ON_GLYPH else Color.WHITE
        Glyphs.draw(canvas, spec.glyph, width / 2f, height / 2f, if (small) 22f * dp else 26f * dp, fg)
    }
}

/**
 * A glass pill with an icon circle and a label (One UI's "Torch", "Modes"...). Long-press makes
 * it compact (just the circle) or full again: the "resizable" tiles.
 */
@SuppressLint("ViewConstructor")
class PillTile(context: Context, val spec: TileSpec) : View(context), Refreshable {
    private val dp = resources.displayMetrics.density
    var compact = false
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GLASS_FILL }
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
        canvas.drawRoundRect(rect, h / 2f, h / 2f, bg)
        val cr = 23f * dp
        val cx = if (compact) w / 2f else 10f * dp + cr
        circle.color = if (on) ON_FILL else GLASS_FILL
        canvas.drawCircle(cx, h / 2f, cr, circle)
        fg.color = if (on) ON_GLYPH else Color.WHITE
        Glyphs.draw(canvas, spec.glyph, cx, h / 2f, 24f * dp, fg)
        if (compact) return
        val x = cx + cr + 12f * dp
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
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GLASS_FILL }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFEDEDED.toInt() }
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
                if (!setter(value)) blocked = true
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                animate().cancel()
                jiggle()
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = w / 2f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, bg)
        val fh = w + (h - w) * value
        rect.set(0f, h - fh, w, h)
        canvas.drawRoundRect(rect, r, r, fill)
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
