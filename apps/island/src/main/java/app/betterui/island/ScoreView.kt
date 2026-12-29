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
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.log2

/**
 * Shows what the motor plays around now: the tune as a line, higher for faster, and the beats as
 * bars under it. Drag it to go to another place in the song.
 */
@SuppressLint("ViewConstructor")
class ScoreView(context: Context, private val music: MusicHaptics) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path()
    private val accent = AppTheme.accent.color
    /** A place under the finger, in ms, while it drags. */
    private var dragged = -1f
    private var downX = 0f
    private var downAt = 0f

    init {
        contentDescription = tr(R.string.mh_view)
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (120 * dp).toInt())

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downAt = music.position.toFloat() }
            MotionEvent.ACTION_MOVE -> if (dragged >= 0f || abs(e.x - downX) > 8 * dp) {
                parent.requestDisallowInterceptTouchEvent(true)
                dragged = (downAt - (e.x - downX) / width * SPAN).coerceIn(0f, music.length.toFloat())
                invalidate()
            }
            MotionEvent.ACTION_UP -> if (dragged >= 0f) { music.seek(dragged.toLong()); dragged = -1f; invalidate() }
            MotionEvent.ACTION_CANCEL -> { dragged = -1f; invalidate() }
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        val score = music.score ?: return
        val player = music.player ?: return
        val now = if (dragged >= 0f) dragged else music.position.toFloat()
        val stepMs = SongScore.HOP * 1000f / SongScore.RATE
        val each = width / (SPAN / stepMs)
        val mid = width / 2f
        val here = now / stepMs
        val first = (here - mid / each).toInt() - 1
        val last = (here + mid / each).toInt() + 1
        val floor = height - 14 * dp
        val tall = height - 44 * dp
        fun x(s: Int) = mid + (s - here) * each

        paint.style = Paint.Style.FILL
        for (s in first..last) {
            val b = score.beat.getOrElse(s) { 0f }
            if (b <= 0f) continue
            paint.color = AppTheme.withAlpha(Color.WHITE, if (s <= here) 220 else 90)
            c.drawRoundRect(x(s) - 1.5f * dp, floor - 14 * dp * b, x(s) + 1.5f * dp, floor, 1.5f * dp, 1.5f * dp, paint)
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3.5f * dp
        path.rewind()
        var before = 0f
        for (s in first..last) {
            val f = player.motorPitch(s)
            if (f > 0f) {
                val y = 14 * dp + tall * (1f - (log2(f / 60f) / log2(400f / 60f)).coerceIn(0f, 1f))
                // A line within a note, a gap between two.
                if (before > 0f && abs(log2(f / before)) < 0.04f) path.lineTo(x(s), y) else path.moveTo(x(s), y)
            }
            before = f
        }
        // What has been played in colour, the rest still grey.
        c.save(); c.clipRect(0f, 0f, mid, height.toFloat())
        paint.color = accent
        c.drawPath(path, paint)
        c.restore(); c.save(); c.clipRect(mid, 0f, width.toFloat(), height.toFloat())
        paint.color = AppTheme.withAlpha(Color.WHITE, 90)
        c.drawPath(path, paint)
        c.restore()
        paint.strokeWidth = 1.5f * dp
        paint.color = AppTheme.withAlpha(Color.WHITE, 160)
        c.drawLine(mid, 6 * dp, mid, height - 6 * dp, paint)
        if (music.state == MusicHaptics.State.PLAYING) postInvalidateOnAnimation()
    }

    private companion object {
        /** Milliseconds across the view. */
        const val SPAN = 5000f
    }
}
