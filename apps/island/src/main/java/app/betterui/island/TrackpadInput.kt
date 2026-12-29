/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Tells two quick swipes in from the screen's edge from one, and from a touch that only happened to
 * be there. Knows nothing of windows, so it can be tested with plain numbers. All distances in dp.
 */
class EdgeSwipes(private val waitMs: Long = 500L) {
    enum class Result {
        NOTHING,
        /** A first swipe. Wait [waitMs] for the second, then call [expired]. */
        FIRST,
        /** The second one in time: open or close the trackpad. */
        SECOND,
        /** Not a swipe: the app under the edge should get this tap. */
        TAP,
    }

    private var downAt = 0L
    private var inward = 0f
    private var down = 0f
    private var far = 0f
    private var firstAt = NEVER
    /** The first swipe was ours alone, so a Back it may have stood for is still owed. */
    private var owed = false

    fun down(now: Long) {
        downAt = now
        inward = 0f
        down = 0f
        far = 0f
    }

    /** [inward] and [down]: how far the finger is from where it landed. */
    fun move(inward: Float, down: Float) {
        this.inward = inward
        this.down = down
        far = maxOf(far, hypot(inward, down))
    }

    fun up(now: Long): Result {
        if (inward >= SWIPE && inward > abs(down)) return swiped(now, true)
        return if (far < SLOP && now - downAt < TAP_MS) Result.TAP else Result.NOTHING
    }

    /** The system took the finger for its own Back gesture: that is a swipe too, but Back is done. */
    fun cancel(now: Long): Result =
        if (inward >= SLOP && inward > abs(down)) swiped(now, false) else Result.NOTHING

    private fun swiped(now: Long, ours: Boolean): Result {
        // Counted from the end of the first swipe to the start of the second.
        if (firstAt != NEVER && downAt - firstAt <= waitMs) {
            firstAt = NEVER
            owed = false
            return Result.SECOND
        }
        firstAt = now
        owed = ours
        return Result.FIRST
    }

    /** No second swipe came. True if the first one should now act as the phone's own Back swipe. */
    fun expired(): Boolean {
        val back = owed
        firstAt = NEVER
        owed = false
        return back
    }

    private companion object {
        const val NEVER = -1L
        const val SWIPE = 28f
        const val SLOP = 8f
        const val TAP_MS = 300L
    }
}

/**
 * Turns a finger on the pad into what the pointer should do. All distances in dp.
 *
 * Android stops a gesture an app plays as soon as a real finger touches or moves on the screen, so
 * nothing here can act while the finger is down: taps, long presses, drags and scrolls are worked
 * out as it moves and handed over when it lifts.
 */
class PadTouch(private val out: Out) {
    interface Out {
        fun pointer(dx: Float, dy: Float, seconds: Float)
        fun tap()
        /** Held long enough: lifting now is a long press, moving now is a drag. */
        fun grabbed()
        fun longPress()
        /** The pointer has arrived where the drag ends. */
        fun drop(ms: Long)
        fun scroll(dx: Float, dy: Float, ms: Long)
        /** Nothing came of it. */
        fun cancelled()
    }

    private enum class Mode { NONE, TOUCH, MOVE, GRAB, DRAG, SCROLL, DONE }

    private var mode = Mode.NONE
    private var x0 = 0f
    private var y0 = 0f
    private var x = 0f
    private var y = 0f
    private var at = 0L
    private var since = 0L

    fun down(x: Float, y: Float, now: Long, scroll: Boolean) {
        restart(x, y, now)
        mode = if (scroll) Mode.SCROLL else Mode.TOUCH
    }

    private fun restart(x: Float, y: Float, now: Long) {
        x0 = x
        y0 = y
        this.x = x
        this.y = y
        at = now
        since = now
    }

    /** A second finger: both together scroll. */
    fun second(x: Float, y: Float, now: Long) {
        if (mode != Mode.TOUCH && mode != Mode.MOVE) return
        restart(x, y, now)
        mode = Mode.SCROLL
    }

    fun move(x: Float, y: Float, now: Long) {
        val dx = x - this.x
        val dy = y - this.y
        val dt = ((now - at) / 1000f).coerceAtLeast(0.001f)
        when (mode) {
            Mode.TOUCH, Mode.GRAB -> {
                // Up to here it may still be a tap or a press. The pointer then starts from rest.
                if (hypot(x - x0, y - y0) < SLOP) return
                if (mode == Mode.GRAB) since = now
                mode = if (mode == Mode.GRAB) Mode.DRAG else Mode.MOVE
            }
            Mode.MOVE, Mode.DRAG -> out.pointer(dx, dy, dt)
            else -> {}
        }
        this.x = x
        this.y = y
        at = now
    }

    /** Call [HOLD_MS] after [down]. */
    fun held() {
        if (mode != Mode.TOUCH) return
        mode = Mode.GRAB
        out.grabbed()
    }

    fun up(now: Long) {
        val m = mode
        mode = Mode.NONE
        when (m) {
            Mode.TOUCH -> out.tap()
            Mode.GRAB -> out.longPress()
            Mode.DRAG -> out.drop(now - since)
            Mode.SCROLL -> if (hypot(x - x0, y - y0) >= SLOP) out.scroll(x - x0, y - y0, now - since) else out.cancelled()
            else -> out.cancelled()
        }
    }

    /** One of two fingers left: the scroll is over, and what the other one still does is not a tap. */
    fun oneLeft(now: Long) {
        if (mode != Mode.SCROLL) return
        up(now)
        mode = Mode.DONE
    }

    fun cancel() {
        mode = Mode.NONE
        out.cancelled()
    }

    companion object {
        const val HOLD_MS = 380L
        private const val SLOP = 6f
    }
}
