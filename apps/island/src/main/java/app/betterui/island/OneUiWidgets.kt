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
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator

/*
 * One UI settings controls, drawn to the measurements of the SETTINGS_UI and
 * HOMESCREEN_SETTINGS_MENU captures (no Samsung assets; the font is the device's own).
 */
object OneUi {
    const val BG = 0xFF010101.toInt()
    const val CARD = 0xFF171719.toInt()
    const val DIVIDER = 0xFF3A3A3C.toInt()
    /** Set from the app's accent colour (Customize). */
    var SUMMARY = 0xFF6390E9.toInt()
    var BLUE = 0xFF3E7BF6.toInt()
    const val SECONDARY = 0x99FFFFFF.toInt()
    const val SWITCH_OFF = 0xFF646469.toInt()
    const val TRACK = 0xFF3B3B3D.toInt()

    /** One UI's standard ease. */
    val EASE = PathInterpolator(0.22f, 0.25f, 0f, 1f)
}

/** The One UI switch: 30 x 17.5dp pill, white 15dp thumb, grey off, blue on. */
class OneUiSwitch(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var pos = 0f
    var onChange: ((Boolean) -> Unit)? = null

    // One spring for the thumb: a quick on-off-on turns it around mid-way. Each flip used to start
    // its own animation, and two of them fought over the thumb.
    private val thumb = androidx.dynamicanimation.animation.SpringAnimation(
        androidx.dynamicanimation.animation.FloatValueHolder(),
    ).apply {
        spring = androidx.dynamicanimation.animation.SpringForce().apply {
            stiffness = Motion.stiffness(0.3f)
            dampingRatio = Motion.dampingRatio(0.12f)
        }
        minimumVisibleChange = 0.002f
        addUpdateListener { _, value, _ ->
            pos = value.coerceIn(0f, 1f)
            invalidate()
        }
    }

    var checked = false
        set(v) {
            if (field == v) return
            field = v
            val to = if (v) 1f else 0f
            if (settled || !ValueAnimator.areAnimatorsEnabled()) {
                thumb.cancel()
                pos = to
                invalidate()
            } else {
                if (!thumb.isRunning) thumb.setStartValue(pos)
                thumb.animateToFinalPosition(to)
            }
        }

    /** While set, [checked] moves the thumb at once (a page opening isn't the user flipping it). */
    private var settled = false

    fun setInitial(v: Boolean) {
        settled = true
        checked = v
        settled = false
    }

    init {
        isClickable = true
        setOnClickListener { toggle() }
    }

    fun toggle() {
        checked = !checked
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onChange?.invoke(checked)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((44 * dp).toInt(), (32 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = 30f * dp
        val h = 17.5f * dp
        val left = width - w - 2f * dp
        val top = (height - h) / 2f
        rect.set(left, top, left + w, top + h)
        paint.color = blend(OneUi.SWITCH_OFF, OneUi.BLUE, pos)
        if (!isEnabled) paint.alpha = 100
        canvas.drawRoundRect(rect, h / 2f, h / 2f, paint)
        val r = 7.5f * dp
        val cx = left + h / 2f + (w - h) * pos
        paint.color = Color.WHITE
        if (!isEnabled) paint.alpha = 140
        canvas.drawCircle(cx, top + h / 2f, r, paint)
    }

    private fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )
}

/** The One UI slider: a 12dp dark track with a blue fill and a dark thumb ringed in blue. */
@SuppressLint("ViewConstructor")
class OneUiSlider(context: Context, val min: Int, val max: Int) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    var onChange: ((Int) -> Unit)? = null
    var onRelease: ((Int) -> Unit)? = null

    var value = min
        set(v) {
            val c = v.coerceIn(min, max)
            if (field == c) return
            field = c
            invalidate()
        }

    /** Moves to [v] and saves it, as if dragged there. */
    fun set(v: Int) {
        value = v
        onChange?.invoke(value)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (40 * dp).toInt())
    }

    private val thumbR get() = 9.5f * dp
    private val trackLeft get() = thumbR + 2f * dp
    private val trackRight get() = width - thumbR - 2f * dp

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> parent.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                onRelease?.invoke(value)
                return true
            }
        }
        val t = ((event.x - trackLeft) / (trackRight - trackLeft)).coerceIn(0f, 1f)
        val v = Math.round(min + t * (max - min))
        if (v != value) {
            value = v
            if (v == min || v == max || (max - min) <= 20) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onChange?.invoke(v)
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val cy = height / 2f
        val th = 12f * dp
        rect.set(trackLeft - th / 2f, cy - th / 2f, trackRight + th / 2f, cy + th / 2f)
        paint.color = OneUi.TRACK
        canvas.drawRoundRect(rect, th / 2f, th / 2f, paint)
        val t = if (max == min) 0f else (value - min) / (max - min).toFloat()
        val x = trackLeft + (trackRight - trackLeft) * t
        rect.right = x + th / 2f
        paint.color = if (isEnabled) OneUi.BLUE else OneUi.SWITCH_OFF
        canvas.drawRoundRect(rect, th / 2f, th / 2f, paint)
        paint.color = 0xFF0B0B0C.toInt()
        canvas.drawCircle(x, cy, thumbR, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f * dp
        paint.color = if (isEnabled) OneUi.BLUE else OneUi.SWITCH_OFF
        canvas.drawCircle(x, cy, thumbR - 1.25f * dp, paint)
        paint.style = Paint.Style.FILL
    }
}

/** A pad to drag on, for moving something small elsewhere on screen that a finger would cover. */
@SuppressLint("ViewConstructor")
class MovePad(context: Context, private val hint: String) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
        color = OneUi.SUMMARY
    }
    private val rect = RectF()
    private var down = false
    private var tx = 0f
    private var ty = 0f
    var onStart: (() -> Unit)? = null
    /** Movement since the last call, in dp. Slower than the finger, to place things exactly. */
    var onMove: ((Float, Float) -> Unit)? = null
    var onEnd: (() -> Unit)? = null

    init { contentDescription = hint }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                down = true
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onStart?.invoke()
            }
            MotionEvent.ACTION_MOVE -> onMove?.invoke((event.x - tx) / dp * SPEED, (event.y - ty) / dp * SPEED)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                down = false
                onEnd?.invoke()
            }
            else -> return true
        }
        tx = event.x
        ty = event.y
        invalidate()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        paint.color = 0x14FFFFFF
        canvas.drawRoundRect(rect, 18f * dp, 18f * dp, paint)
        val gap = 24f * dp
        paint.color = 0x26FFFFFF
        var y = (height % gap) / 2f
        while (y < height) {
            var x = (width % gap) / 2f
            while (x < width) {
                canvas.drawCircle(x, y, 1.2f * dp, paint)
                x += gap
            }
            y += gap
        }
        if (down) {
            paint.color = OneUi.BLUE
            canvas.drawCircle(tx.coerceIn(0f, rect.right), ty.coerceIn(0f, rect.bottom), 14f * dp, paint)
        } else {
            canvas.drawText(hint, width / 2f, height / 2f - (label.ascent() + label.descent()) / 2f, label)
        }
    }

    private companion object { const val SPEED = 0.6f }
}

/** A row of colour dots; the chosen one gets a ring. */
@SuppressLint("ViewConstructor")
class ColorDots(context: Context, private val colors: IntArray, selected: Int, private val onPick: (Int) -> Unit) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var selected = selected

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (48 * dp).toInt())
    }

    private fun cx(i: Int) = width / colors.size.toFloat() * (i + 0.5f)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val i = (event.x / (width / colors.size.toFloat())).toInt().coerceIn(0, colors.size - 1)
            selected = colors[i]
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            invalidate()
            onPick(selected)
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val cy = height / 2f
        val r = 13f * dp
        colors.forEachIndexed { i, c ->
            paint.style = Paint.Style.FILL
            paint.color = c
            canvas.drawCircle(cx(i), cy, r, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f * dp
            paint.color = 0x40FFFFFF
            canvas.drawCircle(cx(i), cy, r, paint)
            if (c == selected) {
                paint.strokeWidth = 2.5f * dp
                paint.color = OneUi.BLUE
                canvas.drawCircle(cx(i), cy, r + 4f * dp, paint)
            }
        }
        paint.style = Paint.Style.FILL
    }
}
