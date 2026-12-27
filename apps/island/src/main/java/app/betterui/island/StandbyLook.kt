/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** How the user wants standby to look. Fonts are the phone's own; none are bundled. */
class StandbyLook(p: SharedPreferences) {
    private val font = p.getString(Prefs.STANDBY_FONT, FONTS[0].first) ?: FONTS[0].first
    val clockWeight = p.getInt(Prefs.STANDBY_WEIGHT, 500).coerceIn(100, 900)
    val clockSize = p.getInt(Prefs.STANDBY_CLOCK_SIZE, 100) / 100f
    val clockColor = p.getInt(Prefs.STANDBY_CLOCK_COLOR, CLOCK_COLOR)
    val textSize = p.getInt(Prefs.STANDBY_TEXT_SIZE, 100) / 100f
    val textColor = p.getInt(Prefs.STANDBY_TEXT_COLOR, OneUi.SUMMARY)
    val date = p.getBoolean(Prefs.STANDBY_DATE, true)
    val battery = p.getBoolean(Prefs.STANDBY_BATTERY, true)
    val alarm = p.getBoolean(Prefs.STANDBY_ALARM, true)
    val note = p.getString(Prefs.STANDBY_NOTE, "").orEmpty()
    val monthSize = p.getInt(Prefs.STANDBY_MONTH_SIZE, 100) / 100f
    val monthColor = p.getInt(Prefs.STANDBY_MONTH_COLOR, Color.WHITE)
    val todayColor = p.getInt(Prefs.STANDBY_TODAY_COLOR, OneUi.BLUE)
    val clockRight = p.getBoolean(Prefs.STANDBY_SWAP, false)
    val clockX = p.getInt(Prefs.STANDBY_CLOCK_X, 0)
    val clockY = p.getInt(Prefs.STANDBY_CLOCK_Y, 0)
    val sideX = p.getInt(Prefs.STANDBY_SIDE_X, 0)
    val sideY = p.getInt(Prefs.STANDBY_SIDE_Y, 0)

    fun face(weight: Int): Typeface =
        Typeface.create(if (font.isEmpty()) Typeface.DEFAULT else Typeface.create(font, Typeface.NORMAL), weight, false)

    companion object {
        const val CLOCK_COLOR = 0xFFF2F2F2.toInt()
        val FONTS get() = listOf(
            "" to tr(R.string.your_phones_font), "sans-serif-condensed" to tr(R.string.narrow), "serif" to tr(R.string.serif),
            "monospace" to tr(R.string.typewriter), "cursive" to tr(R.string.handwritten),
        )

        /** [first] is the usual colour of that part; the rest suit a dark room, red most of all. */
        fun colors(first: Int) = (listOf(first) + listOf(
            Color.WHITE, 0xFF8FB4FF.toInt(), 0xFF7BD88F.toInt(), 0xFFFFC46B.toInt(), 0xFFFF6B5E.toInt(), 0xFFC9A2FF.toInt(),
        )).distinct().toIntArray()
    }
}

/** The clock and what is beside it, laid out as the user set them. Standby and its preview share it. */
@SuppressLint("ViewConstructor")
class StandbyBoard(context: Context, val side: View?) : LinearLayout(context) {
    private val dp = resources.displayMetrics.density
    val clock = StandbyClock(context)

    init {
        gravity = Gravity.CENTER
        clipChildren = false
        clipToPadding = false
    }

    /** Side by side when [wide], stacked when tall. */
    fun arrange(wide: Boolean, look: StandbyLook) {
        clock.look = look
        (side as? StandbyMonth)?.look = look
        removeAllViews()
        orientation = if (wide) HORIZONTAL else VERTICAL
        val p = (36 * dp).toInt()
        setPadding(p, p, p, p)
        val items = listOfNotNull(clock, side).let { if (look.clockRight) it.reversed() else it }
        for ((i, v) in items.withIndex()) {
            val weight = if (v === clock) 1.15f else 1f
            addView(v, (if (wide) LayoutParams(0, -1, weight) else LayoutParams(-1, 0, weight)).apply {
                if (i > 0) if (wide) leftMargin = p else topMargin = p
            })
        }
        clock.translationX = look.clockX * dp
        clock.translationY = look.clockY * dp
        side?.translationX = look.sideX * dp
        side?.translationY = look.sideY * dp
    }

    fun update() {
        clock.update()
        (side as? StandbyMonth)?.update()
    }
}

/** A small live copy of standby on the settings page. The clock and the side can be dragged on it. */
@SuppressLint("ViewConstructor")
class StandbyPreview(context: Context, private val prefs: SharedPreferences) : FrameLayout(context) {
    private val dp = resources.displayMetrics.density
    private val fullW = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
    private val fullH = minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
    private val board = StandbyBoard(context, side())
    private var held: View? = null
    private var tx = 0f
    private var ty = 0f

    // Kept in a field: the settings hold their listeners weakly.
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key.startsWith("standby_")) refresh()
    }

    init {
        background = GradientDrawable().apply {
            setColor(Color.BLACK)
            cornerRadius = 18 * dp
        }
        clipToOutline = true
        contentDescription = tr(R.string.preview_of_standby_drag_the_clock)
        addView(board, LayoutParams(fullW, fullH))
        board.clock.battery = 80
        board.pivotX = 0f
        board.pivotY = 0f
        refresh()
    }

    private fun side(): View? = when (prefs.getString(Prefs.STANDBY_SIDE, Prefs.STANDBY_CALENDAR)) {
        Prefs.STANDBY_NOTHING -> null
        Prefs.STANDBY_WIDGET -> TextView(context).apply {
            text = tr(R.string.your_widget)
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(OneUi.SECONDARY)
            background = GradientDrawable().apply {
                setColor(0x1FFFFFFF)
                cornerRadius = 28 * dp
            }
        }
        else -> StandbyMonth(context)
    }

    private fun refresh() {
        if (held != null) return
        board.arrange(true, StandbyLook(prefs))
        board.update()
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        setMeasuredDimension(width, width * fullH / fullW)
        board.measure(MeasureSpec.makeMeasureSpec(fullW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(fullH, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        board.layout(0, 0, fullW, fullH)
        board.scaleX = width / fullW.toFloat()
        board.scaleY = board.scaleX
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        prefs.registerOnSharedPreferenceChangeListener(changed)
    }

    override fun onDetachedFromWindow() {
        prefs.unregisterOnSharedPreferenceChangeListener(changed)
        super.onDetachedFromWindow()
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val s = board.scaleX.takeIf { it > 0f } ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = e.x / s
                val y = e.y / s
                fun hit(v: View) = x >= v.x && x < v.x + v.width && y >= v.y && y < v.y + v.height
                held = listOfNotNull(board.side, board.clock).firstOrNull { hit(it) } ?: return false
                parent.requestDisallowInterceptTouchEvent(true)
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            MotionEvent.ACTION_MOVE -> held?.let { v ->
                // The middle of each part stays on screen, so nothing can be lost off the edge.
                val hw = v.width / 2f
                val hh = v.height / 2f
                v.translationX = (v.translationX + (e.x - tx) / s).coerceIn(-v.left - hw * 0.5f, fullW - v.left - hw * 1.5f)
                v.translationY = (v.translationY + (e.y - ty) / s).coerceIn(-v.top - hh * 0.5f, fullH - v.top - hh * 1.5f)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> held?.let { v ->
                held = null
                val clock = v === board.clock
                prefs.edit()
                    .putInt(if (clock) Prefs.STANDBY_CLOCK_X else Prefs.STANDBY_SIDE_X, Math.round(v.translationX / dp))
                    .putInt(if (clock) Prefs.STANDBY_CLOCK_Y else Prefs.STANDBY_SIDE_Y, Math.round(v.translationY / dp))
                    .apply()
            }
        }
        tx = e.x
        ty = e.y
        return true
    }
}
