/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * The pill breaking in two like a drop of liquid: with two things going on, its right end pulls
 * back and leaves a round bubble, as tall as the pill, where the end used to be.
 *
 * Timed against a reference video, frame by frame at 30 fps (H is the pill's height):
 * - the pill gives up about 1.2 H and the bubble settles where its end cap was, so the pair is as
 *   wide as the pill was;
 * - the bubble is about 1.2 times wider than tall as the neck snaps, some 0.15 s in;
 * - the gap peaks around 0.24 H and rests a little under that, 0.4 s in;
 * - going back in takes about 0.2 s, without any bounce.
 *
 * Only shape and motion live here; [PillLayer] decides what each half shows.
 */
class LiquidSplit(private val dp: Float) {
    /** 0 inside the pill, 1 at rest beside it. Overshoots a little on the way out. */
    private val out = Spring(0f, epsilon = 0.002f)
    /** How much of its right end the pill has given up, 0..1. */
    private val cut = Spring(0f, epsilon = 0.002f)
    /** The bubble's jelly wobble after it snaps free: + is wide, - is tall. */
    private val wobble = Spring(0f, epsilon = 0.002f)
    /** The two drawn-out tips left by the broken neck, 1 at the snap and 0 once pulled in. */
    private val tips = Spring(0f, epsilon = 0.01f)
    private var detached = false

    /** Settings: how far the neck stretches before it breaks (0..1), and the gap left (px). */
    var stretch = 0.5f
    var gap = 7f * dp

    /** The bubble as last laid out (screen coordinates). */
    var cx = 0f
        private set
    var cy = 0f
        private set
    var r = 0f
        private set
    private var capX = 0f
    private var capY = 0f
    private var capR = 0f
    /** Clear space between the two, negative while they overlap. */
    private var free = 0f

    val amount get() = out.value.coerceIn(0f, 1f)
    val cutAmount get() = cut.value.coerceIn(0f, 1f)
    val isOut get() = out.target == 1f
    val isAbsorbed get() = out.target == 0f && out.value < 0.06f

    /** [scale] sets response and bounce on a spring under the user's Speed and Bounciness. */
    fun tune(scale: (Spring, Float, Float) -> Unit) {
        if (isOut) scale(out, 0.32f, 0.36f) else scale(out, 0.27f, 0f)
        scale(cut, 0.24f, 0.04f)
        scale(wobble, 0.24f, 0.62f)
        scale(tips, 0.15f, 0f)
    }

    fun release() { out.target = 1f }
    fun absorb() { out.target = 0f }
    fun cutTo(v: Float) { cut.target = v }

    fun step(dt: Float): Boolean = out.step(dt) or cut.step(dt) or wobble.step(dt) or tips.step(dt)

    /** Pulls the pill's right end in. [height] is the resting pill's height. */
    fun trim(pill: RectF, height: Float) {
        pill.right -= cut.value * (height + gap)
    }

    /** Places the bubble against the (trimmed) [pill] with [corner]s and breaks or rejoins the neck. */
    fun layout(pill: RectF, corner: Float, height: Float) {
        // The neck grows from the pill's round end, or from a card's corner while one opens.
        capR = corner
        capX = pill.right - capR
        capY = pill.top + capR
        val rest = height / 2f
        cy = pill.top + rest
        val t = out.value.coerceAtLeast(0f)
        cx = pill.right - rest + t * (height + gap)
        r = rest * (0.72f + 0.28f * CoreUi.seg(t, 0f, 0.8f))
        free = hypot(cx - capX, cy - capY) - capR - r
        if (isOut) {
            // At rest it is always free, however long the neck was allowed to get.
            if (!detached && (free > neck || (t > 0.96f && abs(out.velocity) < 0.6f))) {
                detached = true
                tips.snapTo(1f)
                tips.target = 0f
                wobble.velocity -= 3.2f * (0.5f + stretch)
            }
        } else if (free < neck * 0.7f) {
            detached = false
        }
    }

    private val neck get() = gap * (0.45f + stretch)
    private val path = Path()
    private val oval = RectF()

    /** Neck and bubble. Drawn before the pill, which covers what is still inside it. */
    fun draw(canvas: Canvas, fill: Paint) {
        if (r < 0.5f || out.value <= 0.01f) return
        val speed = (abs(out.velocity) * 0.022f * (0.4f + 1.2f * stretch)).coerceAtMost(0.24f)
        val sx = 1f + speed + wobble.value
        val sy = 1f - speed * 0.45f - wobble.value * 0.8f
        val rn = r * minOf(sx, sy, 1f)
        if (!detached) {
            // Thick while they still touch, down to a thread just before it breaks.
            val near = (free / neck).coerceIn(0f, 1f)
            val v = 0.55f - 0.43f * near
            if (Metaball.bridge(path, capX, capY, capR, cx, cy, rn, Float.MAX_VALUE, v, HANDLE)) canvas.drawPath(path, fill)
        } else if (tips.value > 0.02f) {
            tip(canvas, fill, capX, capY, capR, 1f)
            tip(canvas, fill, cx, cy, r * sx, -1f)
        }
        oval.set(cx - r * sx, cy - r * sy, cx + r * sx, cy + r * sy)
        canvas.drawOval(oval, fill)
    }

    /** What is left of the broken neck on one side: a soft point that sinks back in. */
    private fun tip(canvas: Canvas, fill: Paint, x: Float, y: Float, radius: Float, way: Float) {
        val k = tips.value
        val edge = x + way * radius
        val half = radius * 0.42f * k
        // Where the circle is at that height, so the point flows out of its curve.
        val from = x + way * sqrt(radius * radius - half * half)
        path.reset()
        path.moveTo(from, y - half)
        path.quadTo(edge, y - half * 0.18f, edge + way * neck * 0.55f * k, y)
        path.quadTo(edge, y + half * 0.18f, from, y + half)
        path.close()
        canvas.drawPath(path, fill)
    }

    /** True for a touch on the bubble while it is out. */
    fun hit(x: Float, y: Float): Boolean =
        isOut && out.value > 0.5f && x > cx - r - gap / 2f && x < cx + r + 10f * dp && abs(y - cy) < r + 12f * dp

    private companion object {
        /** Keeps the two sides of a thin neck from crossing (see [Metaball.bridge]). */
        const val HANDLE = 1.5f
    }
}
