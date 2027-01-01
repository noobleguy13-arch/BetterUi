/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build

/**
 * Camera punch style: the two side punches as drops of the camera hole. They leave and return the
 * way the pill's dots do ([LiquidSplit]), one just after the other: the hole swells, a neck
 * stretches and snaps, the drop jiggles to rest; going back, the hole gulps each of them.
 *
 * With the camera at the top left or right both leave towards the middle of the screen and line up
 * beside it, the outer one first.
 *
 * Shape and motion only. The camera hole itself never gets smaller than the real one.
 */
class Punches(private val dp: Float) {
    class Side(dp: Float) {
        val split = LiquidSplit(dp)
        /** Seconds until it does what [Punches.out] says; below 0 it already does. */
        var wait = -1f
        var inside = true
        val face = FaceSlot()
        /** The way it leaves the camera: -1 left, 1 right. */
        var way = 1f
        /** How far past the first place it goes (px). */
        var further = 0f
    }
    val left = Side(dp)
    val right = Side(dp)
    private var corner = 0
    private val sides = listOf(left, right)
    /** The camera hole, fat with what it is about to let go of or has just swallowed. */
    private val body = Spring(0f, epsilon = 0.004f)
    private var out = false
    private var play = 0.6f
    private var tune: (Spring, Float, Float) -> Unit = { s, r, b -> s.tune(r, b) }

    private var x = 0f
    private var y = 0f
    private var main = 0f
    private var radius = 1f
    private val hole = RectF()
    /** A U-shaped cutout: the hole stays tied to the top edge of the screen. */
    private var hanging = false
    private val neck = Path()

    val isGone get() = !out && sides.all { it.wait < 0f && it.split.amount <= 0.01f }

    fun configure(play: Float, stretch: Float, tune: (Spring, Float, Float) -> Unit) {
        this.play = play
        this.tune = tune
        tune(body, 0.26f, 0.3f + 0.2f * play)
        for (s in sides) {
            s.split.play = play
            // The way is shorter than a dot's, so the neck has to break sooner.
            s.split.stretch = stretch * 0.4f
            s.split.onSnap = { body.velocity -= 5f * play }
            s.split.tune(tune)
            s.face.configure(tune)
        }
    }

    /** The camera hole at ([x], [y]) drawn [main] big, and side punches of [radius] at [distance]. */
    fun place(x: Float, y: Float, main: Float, radius: Float, distance: Float, corner: Int = 0, hanging: Boolean = false) {
        this.hanging = hanging
        this.corner = corner
        left.way = if (corner < 0) 1f else -1f
        right.way = if (corner > 0) -1f else 1f
        this.x = x
        this.y = y
        this.main = main
        this.radius = radius
        for (s in sides) s.split.gap = (distance - main - radius).coerceAtLeast(2f * dp)
        for (s in sides) {
            val far = if ((s === left && corner > 0) || (s === right && corner < 0)) distance else 0f
            if (far != s.further) s.split.place(far, now = true)
            s.further = far
        }
    }

    fun show(on: Boolean) {
        if (on == out) return
        out = on
        val first = if (corner < 0) right else left
        val second = if (first === left) right else left
        if (on) {
            bulge(6f)
            first.wait = WIND_S
            second.wait = WIND_S + STAGGER_S
        } else {
            second.wait = 0f
            first.wait = STAGGER_S
        }
    }

    /** The hole swells for a moment. */
    fun bulge(speed: Float) { body.velocity += speed * play }

    /** Both lean the way a swipe went, and swing back. */
    fun nudge(forward: Boolean) {
        val v = radius * (if (forward) 9f else -9f)
        for (s in sides) {
            s.split.push(v * s.way)
            s.split.poke()
        }
    }

    fun step(dt: Float): Boolean {
        var moving = body.step(dt)
        for (s in sides) {
            if (s.wait >= 0f) {
                s.wait -= dt
                moving = true
                if (s.wait < 0f) {
                    if (out) s.split.release() else s.split.absorb()
                    s.split.tune(tune)
                }
            }
            s.split.follow(x + main, now = true)
            if (s.split.step(dt)) moving = true
            if (s.face.step(dt)) moving = true
            val inside = s.split.isAbsorbed
            if (inside && !s.inside) bulge(9f)
            s.inside = inside
        }
        return moving
    }

    /** Where [s]'s punch is now. */
    fun centre(s: Side) = if (s.way < 0f) 2f * x - s.split.cx else s.split.cx

    fun draw(canvas: Canvas, fill: Paint) {
        hole.set(x - main, y - main, x + main, y + main)
        for (s in sides) {
            s.split.layout(hole, main, radius * 2f, y)
            canvas.save()
            if (s.way < 0f) canvas.scale(-1f, 1f, x, y)
            s.split.draw(canvas, fill)
            canvas.restore()
        }
        val b = body.value.coerceIn(0f, 1f)
        hole.inset(-main * 0.16f * b, -main * 0.09f * b)
        canvas.drawOval(hole, fill)
        if (hanging) {
            CameraHole.neck(neck, x, y, hole.width() / 2f)
            canvas.drawPath(neck, fill)
        }
    }

    private companion object {
        const val WIND_S = 0.05f
        const val STAGGER_S = 0.05f
    }
}

/** What one side punch shows. */
class Face(val kind: Kind, val e: IslandEvent? = null, val art: Bitmap? = null, val action: Int = 0) {
    enum class Kind { EVENT, LENS, ART, METER, ACTION }
    fun same(o: Face) = kind == o.kind && e?.key == o.e?.key && e?.off == o.e?.off && art === o.art && action == o.action
}

/** Melts from one [Face] to the next, instead of cutting. */
class FaceSlot {
    var now: Face? = null
        private set
    private var old: Face? = null
    private val mix = Spring(1f, epsilon = 0.005f)
    /** A download's percent, running after the real one. */
    private val ring = Spring(0f, epsilon = 0.002f)
    private val nodes = if (Build.VERSION.SDK_INT >= 31) List(2) { RenderNode("face") } else emptyList()

    val progress get() = ring.value.coerceIn(0f, 1f)

    fun configure(tune: (Spring, Float, Float) -> Unit) {
        tune(mix, 0.36f, 0.12f)
        tune(ring, 0.5f, 0f)
    }

    /** Returns true when it is something else than before. [cut]: nobody can see it yet. */
    fun set(f: Face, cut: Boolean): Boolean {
        val was = now
        now = f
        val same = was != null && was.same(f)
        if (!same) {
            // Back to what is still leaving: turn around from where it is.
            val back = old?.same(f) == true && !cut
            old = was.takeIf { !cut }
            mix.snapTo(if (cut || was == null) 1f else if (back) (1f - mix.value).coerceIn(0f, 1f) else 0f)
            mix.target = 1f
            if (!back) ring.snapTo(0f)
        }
        ring.target = f.e?.progress?.coerceIn(0f, 1f) ?: 0f
        return !same && !cut
    }

    fun step(dt: Float): Boolean {
        val moving = mix.step(dt) or ring.step(dt)
        if (mix.value >= 0.7f) old = null
        return moving
    }

    /**
     * Draws what is on show around ([x], [y]), at [amount]; [face] gets the canvas and the alpha.
     * The old one shrinks out of focus, the new one grows into it.
     */
    fun draw(canvas: Canvas, x: Float, y: Float, r: Float, amount: Float, face: (Canvas, Face, Float) -> Unit) {
        old?.let { melt(canvas, 0, x, y, r, amount * (1f - CoreUi.seg(mix.value, 0f, 0.6f)), 1f - 0.35f * mix.value.coerceIn(0f, 1f), it, face) }
        now?.let {
            val k = CoreUi.seg(mix.value, 0.2f, 0.95f)
            // A lens is part of the phone: it only ever fades.
            val scale = if (it.kind == Face.Kind.LENS) 1f else 0.6f + 0.4f * mix.value
            melt(canvas, 1, x, y, r, amount * k, scale, it, face)
        }
    }

    private fun melt(canvas: Canvas, i: Int, x: Float, y: Float, r: Float, a: Float, scale: Float, f: Face, face: (Canvas, Face, Float) -> Unit) {
        if (a <= 0.01f) return
        val blur = r * 0.35f * (1f - a)
        canvas.save()
        canvas.scale(scale, scale, x, y)
        if (Build.VERSION.SDK_INT < 31 || !canvas.isHardwareAccelerated || blur < 0.5f) {
            face(canvas, f, a)
        } else {
            val half = r * 2f
            val node = nodes[i]
            node.setPosition(0, 0, (half * 2f).toInt(), (half * 2f).toInt())
            val rc = node.beginRecording()
            rc.translate(half - x, half - y)
            face(rc, f, 1f)
            node.endRecording()
            node.setRenderEffect(RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL))
            node.setAlpha(a)
            canvas.translate(x - half, y - half)
            canvas.drawRenderNode(node)
        }
        canvas.restore()
    }
}
