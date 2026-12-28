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
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One dot breaking off the pill like a drop of liquid: its right end pulls back and leaves a
 * round bubble beside it, [size] of the pill's height across. The pill can shed a few of them;
 * each has its own [LiquidSplit] and sits further out by its place in the row ([place]).
 *
 * Timed against a reference video, frame by frame at 30 fps (H is the pill's height):
 * - the pill gives up about 1.2 H and the bubble settles where its end cap was, so the pair is as
 *   wide as the pill was;
 * - the bubble is about 1.2 times wider than tall as the neck snaps, some 0.15 s in;
 * - the gap peaks around 0.24 H and rests a little under that, 0.4 s in;
 * - going back in takes about 0.2 s, without any bounce.
 *
 * That is [play] at 0. Above it the pill acts it out: its end swells before it lets go, the snap
 * flicks a droplet that the bubble catches, things wobble longer, and a swapped bubble travels
 * through the pill as a gulp.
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
    /** The pill's end, fat with the drop it is about to let go of (or has just swallowed). */
    private val swell = Spring(0f, epsilon = 0.004f)
    /** The droplet from the broken neck and the gulp through the pill: 0..1 on their way, else 1. */
    private var drop = 1f
    private var gulp = 1f
    private var detached = false

    /** Settings: how far the neck stretches before it breaks (0..1), and the gap left (px). */
    var stretch = 0.5f
    var gap = 7f * dp
    /** 0 as measured, 1 as playful as it gets. */
    var play = 0.6f
    /** The dot's width as a part of the pill's height. */
    var size = 1f
    /** How far the dots nearer to the pill push this one out (px). */
    private val shift = Spring(0f, epsilon = 0.3f)
    /**
     * The pill's end as this dot feels it. A free dot follows it a moment late, the further out
     * the later, so a pull at the pill runs down the row like a wave.
     */
    private val anchor = Spring(0f, epsilon = 0.3f)
    /** Its place in the row, 0 next to the pill. */
    var rank = 0
    /** The dot's sideways speed over the usual way out, as [out] would have it. */
    private var pace = 0f
    /** It leaves through the pill's left end instead (camera at the top right). All of it is mirrored. */
    var flip = false
    /** +1 when out is to the right, -1 when it is to the left. */
    val way get() = if (flip) -1f else 1f
    private val mirrored = RectF()
    private fun seen(pill: RectF) = if (flip) mirrored.apply { set(-pill.right, pill.top, -pill.left, pill.bottom) } else pill
    /** The neck just broke. */
    var onSnap: (() -> Unit)? = null

    /** The bubble as last laid out (screen coordinates). */
    val cx get() = ix * way
    private var ix = 0f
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
    val isAbsorbed get() = out.target == 0f && out.value < 0.14f

    /** [scale] sets response and bounce on a spring under the user's Speed and Bounciness. */
    fun tune(scale: (Spring, Float, Float) -> Unit) {
        if (isOut) scale(out, 0.32f, 0.36f + 0.1f * play) else scale(out, 0.27f, 0f)
        scale(cut, 0.24f, 0.04f)
        scale(wobble, 0.24f + 0.05f * play, 0.62f + 0.13f * play)
        scale(swell, 0.2f, 0.35f)
        scale(tips, 0.15f, 0f)
        scale(shift, 0.3f + 0.05f * rank, 0.2f + 0.14f * play)
        scale(anchor, 0.15f + 0.06f * rank, 0.2f + 0.2f * play)
    }

    /** The room one dot and its gap take, beside a resting pill of [height]. */
    fun pitch(height: Float) = height * size + gap
    /** Moves it to [px] from the first place in the row; [now] for one that is still inside. */
    fun place(px: Float, now: Boolean = false) {
        if (now) shift.snapTo(px)
        shift.target = px
    }

    /** The pill's end ([way] times its x) is at [px] now; [now] when nothing is out to lag behind it. */
    fun follow(px: Float, now: Boolean) {
        if (now) anchor.snapTo(px) else anchor.target = px
    }

    fun release() {
        out.target = 1f
        swell.target = 0f
    }
    /** Winds up: the end swells just before [release]. */
    fun windUp() { swell.target = 1f }
    fun relax() { swell.target = 0f }
    /** Swallowed: the end bulges once, or with [through] the lump runs along the whole pill. */
    fun swallow(through: Boolean) {
        if (through && play > 0f) gulp = 0f else swell.velocity += 14f
    }
    /** A finger on the bubble: it squishes. */
    fun poke() { wobble.velocity += 5f * play }
    /** Shoves it sideways (px/s); it swings back. */
    fun push(v: Float) { shift.velocity += v }
    fun absorb() { out.target = 0f }
    fun cutTo(v: Float) { cut.target = v }

    fun step(dt: Float): Boolean {
        val flying = drop < 1f || gulp < 1f
        if (drop < 1f) {
            drop = (drop + dt / DROP_S).coerceAtMost(1f)
            // Caught: the bubble feels it.
            if (drop == 1f) wobble.velocity += 2.2f * play
        }
        if (gulp < 1f) gulp = (gulp + dt / GULP_S).coerceAtMost(1f)
        return out.step(dt) or cut.step(dt) or wobble.step(dt) or tips.step(dt) or swell.step(dt) or shift.step(dt) or anchor.step(dt) or flying
    }

    /** How far the bubble still has to roll, in turns of its travel; the icon rolls with it. */
    val roll get() = (1f - out.value) * play
    /** The icon lags behind the bubble's motion (px). */
    val lag get() = way * (-pace * 0.32f * dp * play).coerceIn(-3.5f * dp, 3.5f * dp)

    /** Pulls the pill's right end in ([PillLayer] mirrors it back afterwards). [height] is the resting pill's height. */
    fun trim(pill: RectF, height: Float) {
        pill.right -= cut.value * pitch(height)
    }

    /** Places the bubble against the (trimmed) pill [body] with [corner]s and breaks or rejoins the neck. */
    fun layout(body: RectF, corner: Float, height: Float, y: Float = body.top + height / 2f) {
        val pill = seen(body)
        // The neck grows from the pill's round end, or from a card's corner while one opens.
        capR = corner
        capX = pill.right - capR
        capY = pill.top + capR
        val rest = height * size / 2f
        cy = y
        val t = out.value.coerceAtLeast(0f)
        val span = pitch(height)
        val late = ((anchor.value - pill.right) * CoreUi.seg(t, 0.5f, 1f)).coerceIn(-gap * 0.6f, 14f * dp)
        ix = pill.right - rest + t * (span + shift.value) + late
        pace = out.velocity + (shift.velocity + anchor.velocity * 0.6f) / span
        r = rest * (0.72f + 0.28f * CoreUi.seg(t, 0f, 0.8f))
        free = hypot(ix - capX, cy - capY) - capR - r
        if (isOut) {
            // At rest it is always free, however long the neck was allowed to get.
            if (!detached && (free > neck || (t > 0.96f && abs(out.velocity) < 0.6f))) {
                detached = true
                tips.snapTo(1f)
                tips.target = 0f
                wobble.velocity -= 3.2f * (0.5f + stretch) * (1f + 0.9f * play)
                if (play > 0f) drop = 0f
                onSnap?.invoke()
            }
        } else if (free < neck * 0.7f) {
            detached = false
        }
    }

    private val neck get() = gap * (0.45f + stretch)
    private val path = Path()
    private val oval = RectF()

    /** The pill's own bulges, under it: the wind-up at its end and the gulp running through. */
    fun drawBody(canvas: Canvas, body: RectF, fill: Paint) = facing(canvas) { bulges(canvas, seen(body), fill) }

    private inline fun facing(canvas: Canvas, draw: () -> Unit) {
        if (!flip) return draw()
        canvas.save()
        canvas.scale(-1f, 1f)
        draw()
        canvas.restore()
    }

    private fun bulges(canvas: Canvas, pill: RectF, fill: Paint) {
        val half = pill.height() / 2f
        val y = pill.centerY()
        val s = swell.value * play
        if (s > 0.01f) {
            val k = half * (1f + 0.17f * s)
            val x = pill.right - half + 1.5f * dp * s
            // The flat edges rise into the round end without a corner.
            path.reset()
            // On a short pill it starts at the other round end, not past it.
            val start = maxOf(x - half * 2.4f, pill.left + half)
            path.moveTo(start, y - half)
            path.cubicTo(x - half * 1.4f, y - half, x - half * 0.9f, y - k, x, y - k)
            path.arcTo(x - k, y - k, x + k, y + k, -90f, 180f, false)
            path.cubicTo(x - half * 0.9f, y + k, x - half * 1.4f, y + half, start, y + half)
            path.close()
            canvas.drawPath(path, fill)
        }
        if (gulp < 1f) {
            val e = gulp * gulp * (3f - 2f * gulp)
            val x = pill.right - half + (pill.left + half - (pill.right - half)) * e
            val fat = sin(Math.PI.toFloat() * gulp) * play
            val ry = half * (1f + 0.22f * fat)
            // A soft hill on both edges, never past the pill's own ends.
            val l = maxOf(x - half * 2f, pill.left + half)
            val r = minOf(x + half * 2f, pill.right - half)
            path.reset()
            path.moveTo(l, y - half)
            path.cubicTo((l + x) / 2f, y - half, (l + x) / 2f, y - ry, x, y - ry)
            path.cubicTo((r + x) / 2f, y - ry, (r + x) / 2f, y - half, r, y - half)
            path.lineTo(r, y + half)
            path.cubicTo((r + x) / 2f, y + half, (r + x) / 2f, y + ry, x, y + ry)
            path.cubicTo((l + x) / 2f, y + ry, (l + x) / 2f, y + half, l, y + half)
            path.close()
            canvas.drawPath(path, fill)
        }
    }

    /** Neck and bubble. Drawn before the pill, which covers what is still inside it. */
    fun draw(canvas: Canvas, fill: Paint) = facing(canvas) { drop(canvas, fill) }

    private fun drop(canvas: Canvas, fill: Paint) {
        if (r < 0.5f || out.value <= 0.01f) return
        val speed = (abs(pace) * 0.022f * (0.4f + 1.2f * stretch)).coerceAtMost(0.24f)
        val sx = 1f + speed + wobble.value
        val sy = 1f - speed * 0.45f - wobble.value * 0.8f
        val rn = r * minOf(sx, sy, 1f)
        if (!detached) {
            // Thick while they still touch, down to a thread just before it breaks.
            val near = (free / neck).coerceIn(0f, 1f)
            val v = 0.55f - 0.43f * near
            if (Metaball.bridge(path, capX, capY, capR, ix, cy, rn, Float.MAX_VALUE, v, HANDLE)) canvas.drawPath(path, fill)
        } else if (tips.value > 0.02f) {
            tip(canvas, fill, capX, capY, capR, 1f)
            tip(canvas, fill, ix, cy, r * sx, -1f)
        }
        if (detached && drop < 1f) {
            // Out of the middle of the neck, down in a small arc, and into the bubble.
            val from = (capX + capR + ix - r) / 2f
            val e = drop * drop
            val x = from + (ix - r * 0.55f - from) * e
            val y = cy + r * (0.95f * sin(Math.PI.toFloat() * drop * 0.86f))
            canvas.drawCircle(x, y, (1.4f + 1.5f * play) * dp * (1f - 0.35f * drop), fill)
        }
        oval.set(ix - r * sx, cy - r * sy, ix + r * sx, cy + r * sy)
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

    /** Adds the bubble's outline to [path]. */
    fun outline(path: Path) {
        if (out.value > 0.05f) path.addCircle(cx, cy, r * 0.92f, Path.Direction.CW)
    }

    /** True for a touch on the bubble while it is out. */
    fun hit(x: Float, y: Float): Boolean =
        isOut && out.value > 0.5f && x * way > ix - r - gap / 2f - dp && x * way < ix + r + 10f * dp && abs(y - cy) < r + 14f * dp

    private companion object {
        const val DROP_S = 0.26f
        const val GULP_S = 0.3f
        /** Keeps the two sides of a thin neck from crossing (see [Metaball.bridge]). */
        const val HANDLE = 1.5f
    }
}
