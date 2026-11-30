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
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

data class TileSpec(
    val id: String,
    val label: String,
    val glyph: String,
    val isOn: () -> Boolean,
    val onClick: () -> Unit,
)

private fun View.jiggle(to: Float = 1f) {
    for (p in listOf(DynamicAnimation.SCALE_X, DynamicAnimation.SCALE_Y)) {
        SpringAnimation(this, p, to).apply {
            spring = SpringForce(to).setDampingRatio(0.35f).setStiffness(600f)
            start()
        }
    }
}

/** Squeezes on press and wobbles back on release. */
private fun View.pressFeedback(event: MotionEvent) {
    when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> animate().scaleX(0.9f).scaleY(0.9f).setDuration(90).start()
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
            animate().cancel()
            jiggle()
        }
    }
}

/** A round-cornered glass tile. 1x1 shows the glyph; 2x1 ("wide") adds the label. */
@SuppressLint("ViewConstructor")
class TileView(context: Context, val spec: TileSpec) : View(context) {
    private val dp = resources.displayMetrics.density
    var wide = false
    var on = false
        private set
    var row = 0
    var column = 0

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14f * resources.displayMetrics.scaledDensity
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
    }
    private val rect = RectF()

    init {
        isClickable = true
        isLongClickable = true
        contentDescription = spec.label
    }

    fun refresh() {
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
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        val r = 24f * dp
        bg.color = if (on) Color.WHITE else 0x33FFFFFF
        canvas.drawRoundRect(rect, r, r, bg)
        fg.color = if (on) Color.BLACK else Color.WHITE
        val g = 24f * dp
        if (wide) {
            Glyphs.draw(canvas, spec.glyph, height / 2f, height / 2f, g, fg)
            label.color = fg.color
            val x = height.toFloat() - 4f * dp
            val y = height / 2f - (label.descent() + label.ascent()) / 2f
            val avail = width - x - 12f * dp
            val text = if (label.measureText(spec.label) <= avail) spec.label else {
                val n = label.breakText(spec.label, true, avail - label.measureText("…"), null)
                spec.label.take(n) + "…"
            }
            canvas.drawText(text, x, y, label)
        } else {
            Glyphs.draw(canvas, spec.glyph, width / 2f, height / 2f, g, fg)
        }
    }
}

/** Lays tiles out on a fixed column grid; wide tiles take two cells. */
class TileGrid(context: Context, private val columns: Int, private val gap: Int) : ViewGroup(context) {

    init {
        clipChildren = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val cell = (width - gap * (columns - 1)) / columns
        var col = 0
        var row = 0
        for (i in 0 until childCount) {
            val tile = getChildAt(i) as TileView
            val span = if (tile.wide) 2 else 1
            if (col + span > columns) {
                col = 0
                row++
            }
            tile.row = row
            tile.column = col
            val w = cell * span + gap * (span - 1)
            tile.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY))
            col += span
            if (col >= columns) {
                col = 0
                row++
            }
        }
        val rows = if (childCount == 0) 0 else (getChildAt(childCount - 1) as TileView).row + 1
        setMeasuredDimension(width, rows * cell + (rows - 1).coerceAtLeast(0) * gap)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cell = (width - gap * (columns - 1)) / columns
        for (i in 0 until childCount) {
            val tile = getChildAt(i) as TileView
            val x = tile.column * (cell + gap)
            val y = tile.row * (cell + gap)
            tile.layout(x, y, x + tile.measuredWidth, y + tile.measuredHeight)
        }
    }
}

/** A wide pill slider: drag anywhere to set. */
@SuppressLint("ViewConstructor")
class SliderView(
    context: Context,
    private val glyph: String,
    private val getter: () -> Float,
    /** Returns false when the value can't be set (missing permission). */
    private val setter: (Float) -> Boolean,
) : View(context) {
    private val dp = resources.displayMetrics.density
    private var value = runCatching(getter).getOrDefault(0f).coerceIn(0f, 1f)
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var blocked = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                blocked = false
                animate().scaleY(1.08f).setDuration(90).start()
                update(event.x)
            }
            MotionEvent.ACTION_MOVE -> update(event.x)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                animate().cancel()
                jiggle()
            }
        }
        return true
    }

    private fun update(x: Float) {
        if (blocked) return
        value = (x / width).coerceIn(0f, 1f)
        if (!setter(value)) blocked = true
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val r = h / 2f
        rect.set(0f, 0f, width.toFloat(), h)
        canvas.drawRoundRect(rect, r, r, bg)
        val fw = (h + (width - h) * value)
        rect.set(0f, 0f, fw, h)
        canvas.drawRoundRect(rect, r, r, fill)
        icon.color = Color.rgb(40, 40, 40)
        Glyphs.draw(canvas, glyph, r, r, 22f * dp, icon)
    }
}

/** A round glyph button for media controls. */
@SuppressLint("ViewConstructor")
class GlyphButton(context: Context, private val glyph: String, onClick: () -> Unit) : View(context) {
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
        Glyphs.draw(canvas, glyph, width / 2f, height / 2f, minOf(width, height) * 0.6f, paint)
    }
}
