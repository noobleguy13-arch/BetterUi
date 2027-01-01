/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.sin

/**
 * What moves in the parallax wallpaper by itself ("4D", off by default): the picture drifts in
 * depth, and small things float through it, behind what is nearer than they are.
 *
 * It costs battery, so it slows to a stop [AWAKE] seconds after the last tilt or touch, and stays
 * where it stopped. It knows nothing about sensors or screens; whoever draws calls [step].
 */
class ParallaxLife {
    var on = false
        private set
    private var kind = Prefs.PARALLAX_DUST
    private var left = 0f
    /** 0 stands still, 1 is full speed. */
    private var pace = 0f
    private var clock = 0.0

    /** The drift, to be added to the tilt. */
    val x get() = if (on) (0.30 * sin(clock * 0.55)).toFloat() else 0f
    val y get() = if (on) (0.22 * sin(clock * 0.38)).toFloat() else 0f

    /**
     * The camera moves in and out a little, slower than it drifts, and comes in from farther away
     * when the wallpaper shows up. Above 0 is nearer.
     */
    val zoom get() = if (on) (0.028 * sin(clock * 0.31)).toFloat() - ARRIVAL * entry * entry * (3f - 2f * entry) else 0f
    /** 1 as the wallpaper comes up, 0 once the camera is in place. */
    private var entry = 0f
    val arriving get() = entry > 0f

    /** The wallpaper came into view. */
    fun arrive() {
        wake()
        if (on) entry = 1f
    }

    /** Reads the settings; [allowed] is false in battery saver or with the phone's animations off. */
    fun set(p: SharedPreferences, allowed: Boolean) {
        on = allowed && p.getBoolean(Prefs.PARALLAX_LIFE, false)
        kind = p.getString(Prefs.PARALLAX_MOTES, Prefs.PARALLAX_DUST) ?: Prefs.PARALLAX_DUST
        if (!on) {
            pace = 0f
            entry = 0f
        }
    }

    /** Someone is looking: a tilt, a touch, or the wallpaper came up. */
    fun wake() {
        left = AWAKE
    }

    /** [dt] seconds pass; false once everything stands still. */
    fun step(dt: Float): Boolean {
        if (!on) return false
        left = (left - dt).coerceAtLeast(0f)
        pace = (pace + (if (left > 0f) dt else -dt) / EASE).coerceIn(0f, 1f)
        clock += dt * pace
        entry = (entry - dt / ARRIVE_S).coerceAtLeast(0f)
        return pace > 0f || left > 0f
    }

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val spot = RectF()
    private var sprite: Bitmap? = null
    private var spriteOf = ""

    /**
     * Draws what floats on a [w] x [h] screen whose layers have moved by ([tx], [ty]). [clear] says
     * how much of a point of the screen is free of things nearer than a depth, 0..1.
     */
    fun draw(canvas: Canvas, w: Float, h: Float, tx: Float, ty: Float, zoom: Float = 0f, clear: (Float, Float, Float) -> Float) {
        if (!on || kind == Prefs.PARALLAX_NOTHING) return
        val dot = sprite.takeIf { spriteOf == kind } ?: paintDot().also {
            sprite = it
            spriteOf = kind
        }
        val unit = minOf(w, h) / 360f
        // Light adds up; snow and orange sparks would wash out that way.
        paint.blendMode = if (kind == Prefs.PARALLAX_DUST) BlendMode.PLUS else null
        val count = if (kind == Prefs.PARALLAX_SNOW) 70 else 46
        for (i in 0 until count) {
            val z = 0.12f + 0.88f * chance(i, 1)
            // Nearer things pass faster, like from a train.
            val near = 0.45f + 0.9f * z
            val sway = sin(clock * (0.5 + chance(i, 4)) + i).toFloat()
            val fx: Float
            val fy: Float
            when (kind) {
                Prefs.PARALLAX_SNOW -> {
                    fy = wrap(chance(i, 3) + clock * 0.075 * near)
                    fx = wrap(chance(i, 2) + clock * 0.008) + 0.025f * sway
                }
                Prefs.PARALLAX_SPARKS -> {
                    fy = 1f - wrap(chance(i, 3) + clock * 0.10 * near)
                    fx = wrap(chance(i, 2).toDouble()) + 0.035f * sway
                }
                else -> {
                    fy = wrap(chance(i, 3) - clock * 0.012 * near) + 0.02f * sway
                    fx = wrap(chance(i, 2) + clock * 0.016 * near)
                }
            }
            // A little past each edge, so nothing pops in or out in view.
            val x0 = (fx * 1.2f - 0.1f) * w
            val y0 = (fy * 1.2f - 0.1f) * h
            val k = z - Parallax.FOCUS
            // Small things between the layers also come closer with the camera.
            val px = x0 + k * (tx + 2f * zoom * (x0 - w / 2f))
            val py = y0 + k * (ty + 2f * zoom * (y0 - h / 2f))
            val r = unit * when (kind) {
                Prefs.PARALLAX_SNOW -> 2.6f + 9f * z * z
                Prefs.PARALLAX_SPARKS -> 6f + 11f * z * z
                else -> 5f + 17f * z * z
            } * (0.7f + 0.6f * chance(i, 5))
            if (px < -r || px > w + r || py < -r || py > h + r) continue
            val glint = if (kind == Prefs.PARALLAX_SNOW) 1f else 0.6f + 0.4f * sin(clock * (1.0 + 2.0 * chance(i, 6)) + i * 2).toFloat()
            // Big near ones are out of focus: fainter.
            val a = (1f - 0.4f * z) * glint * clear(px, py, z)
            if (a <= 0.01f) continue
            paint.alpha = (a.coerceIn(0f, 1f) * 255).toInt()
            spot.set(px - r, py - r, px + r, py + r)
            canvas.drawBitmap(dot, null, spot, paint)
        }
    }

    private fun paintDot(): Bitmap {
        val s = 64
        val (core, rim) = when (kind) {
            Prefs.PARALLAX_SPARKS -> 0xFFFFF0C0.toInt() to 0xFFFF7A1E.toInt()
            Prefs.PARALLAX_SNOW -> Color.WHITE to 0xFFEAF2FF.toInt()
            else -> 0xFFFFFFFF.toInt() to 0xFFFFE9C4.toInt()
        }
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val half = s / 2f
        // Snow is a soft disc, the others a bright point with a glow.
        val stops = if (kind == Prefs.PARALLAX_SNOW) floatArrayOf(0f, 0.45f, 1f) else floatArrayOf(0f, 0.22f, 1f)
        val mid = if (kind == Prefs.PARALLAX_SNOW) 0xE6000000.toInt() else 0x9C000000.toInt()
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(half, half, half, intArrayOf(core, mid or (rim and 0xFFFFFF), rim and 0xFFFFFF), stops, Shader.TileMode.CLAMP)
        Canvas(b).drawCircle(half, half, half, p)
        return b
    }

    companion object {
        /** Seconds it keeps going after the last tilt or touch, and takes to start and stop. */
        const val AWAKE = 8f
        const val EASE = 1.5f
        /** How far back the camera starts, and how long it takes to come in. */
        const val ARRIVAL = 0.07f
        const val ARRIVE_S = 1.1f

        /** Milliseconds between frames while nothing but this moves: 30 a second. */
        const val PAUSE_MS = 30L

        private fun chance(i: Int, n: Int): Float = abs(sin(i * 12.9898f + n * 78.233f) * 43758.547f) % 1f
        private fun wrap(v: Double): Float = (((v % 1.0) + 1.0) % 1.0).toFloat()
    }
}
