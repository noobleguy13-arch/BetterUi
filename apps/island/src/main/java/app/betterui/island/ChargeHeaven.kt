/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Heaven: light wakes in the charging port, rises through mist as a pillar with rays around it, and
 * opens at the top of the screen, with golden motes floating up in it. The light itself is always a
 * warm white; the chosen colour is in the haze around it.
 */
class ChargeHeaven(private val density: Float) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shader: Any? = null
    private val path = Path()

    private fun alpha(c: Int, a: Float) = Color.argb((a.coerceIn(0f, 1f) * 255).toInt(), Color.red(c), Color.green(c), Color.blue(c))

    /** How far up the light is [t] seconds in: slow out of the port, then steady; past 1 it is at the top. */
    private fun front(t: Float): Float {
        val p = (t / CLIMB).coerceIn(0f, 1f)
        return p * p * (3f - 2f * p) * 1.25f
    }

    /** [quiet]: room for the battery level in the middle, so it can be read against the light. */
    fun draw(canvas: Canvas, w: Float, h: Float, t: Float, env: Float, color: Int, quiet: Boolean) {
        val up = front(t)
        if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated) shade(canvas, w, h, t, env, color, up, quiet) else plain(canvas, w, h, env, color, up)
        motes(canvas, w, h, t, env, up)
    }

    @RequiresApi(33)
    private fun shade(canvas: Canvas, w: Float, h: Float, t: Float, env: Float, color: Int, up: Float, quiet: Boolean) {
        val s = shader as? RuntimeShader ?: RuntimeShader(SHADER).also { shader = it }
        s.setFloatUniform("size", w, h)
        s.setFloatUniform("time", t)
        s.setFloatUniform("up", up)
        s.setFloatUniform("env", env)
        s.setFloatUniform("quiet", if (quiet) 0.74f else 0f)
        s.setFloatUniform("tint", Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f)
        paint.shader = s
        paint.alpha = 255
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
    }

    /** Without shaders (before Android 13): a fan of soft rays from the port. */
    private fun plain(canvas: Canvas, w: Float, h: Float, env: Float, color: Int, up: Float) {
        val top = h - h * up.coerceAtMost(1f)
        paint.style = Paint.Style.FILL
        paint.alpha = 255
        for (i in 0 until RAYS) {
            val a = (i - (RAYS - 1) / 2f) / RAYS
            val wide = w * (0.05f + 0.05f * chance(i, 5))
            path.rewind()
            path.moveTo(w / 2f - w * 0.012f, h)
            path.lineTo(w / 2f + a * w * 1.3f - wide, top)
            path.lineTo(w / 2f + a * w * 1.3f + wide, top)
            path.lineTo(w / 2f + w * 0.012f, h)
            path.close()
            val strength = env * (0.34f - 0.4f * abs(a))
            paint.shader = LinearGradient(0f, h, 0f, top, intArrayOf(alpha(GOLD, strength), alpha(color, strength * 0.5f), alpha(color, 0f)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            canvas.drawPath(path, paint)
        }
        val r = w * 0.75f
        paint.shader = RadialGradient(w / 2f, h, r, intArrayOf(alpha(GOLD, env), alpha(color, 0.35f * env), alpha(color, 0f)), floatArrayOf(0f, 0.3f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(w / 2f, h, r, paint)
        val open = ((up - 0.8f) / 0.45f).coerceIn(0f, 1f)
        if (open > 0f) {
            paint.shader = RadialGradient(w / 2f, 0f, w, intArrayOf(alpha(GOLD, 0.8f * open * env), alpha(color, 0f)), null, Shader.TileMode.CLAMP)
            canvas.drawCircle(w / 2f, 0f, w, paint)
        }
        paint.shader = null
    }

    private fun motes(canvas: Canvas, w: Float, h: Float, t: Float, env: Float, up: Float) {
        paint.style = Paint.Style.FILL
        for (i in 0 until MOTES) {
            val born = chance(i, 1) * 2.6f
            val age = t - 0.25f - born
            if (age <= 0f) continue
            val life = 1.5f + 1.4f * chance(i, 2)
            val p = age / life
            if (p >= 1f) continue
            // They come out of the pillar and drift apart as they rise.
            val from = chance(i, 3) * 0.75f
            val y = from + (0.18f + 0.4f * chance(i, 4)) * (1f - (1f - p) * (1f - p))
            if (y > up) continue
            val side = chance(i, 6) * 2f - 1f
            val x = 0.5f + side * (0.05f + 0.42f * y * (0.4f + p)) + 0.012f * sin(t * 2f + i)
            val twinkle = 0.65f + 0.35f * sin(t * (5f + 5f * chance(i, 7)) + i)
            val a = env * sin(p * PI.toFloat()) * twinkle
            val r = density * (0.9f + 1.9f * chance(i, 8))
            paint.color = alpha(GOLD, a * 0.13f)
            canvas.drawCircle(x * w, h - y * h, r * 4.2f, paint)
            paint.color = alpha(GOLD, a * 0.22f)
            canvas.drawCircle(x * w, h - y * h, r * 2.1f, paint)
            paint.color = alpha(0xFFFFFDF5.toInt(), a)
            canvas.drawCircle(x * w, h - y * h, r, paint)
        }
    }

    companion object {
        /** Gold first: this style has a colour of its own, as the green of the others makes it look like a laser. */
        val COLORS = intArrayOf(
            0xFFFFBE6B.toInt(), 0xFFFF9F7A.toInt(), 0xFFFF8FB1.toInt(), 0xFFB99BFF.toInt(),
            0xFF7FB4FF.toInt(), 0xFF7FE3C4.toInt(), 0xFFE8EBF0.toInt(),
        )

        /** Longer than the other styles, so the light has time to rise. */
        const val SECONDS = 4.6f
        private const val CLIMB = 2.3f
        private const val RAYS = 9
        private const val MOTES = 70
        private const val GOLD = 0xFFFFE9BE.toInt()

        private fun chance(i: Int, n: Int): Float = abs(sin(i * 12.9898f + n * 78.233f) * 43758.547f) % 1f

        const val SHADER = """
            uniform float2 size;
            uniform float time;
            uniform float up;
            uniform float env;
            uniform float quiet;
            uniform float3 tint;

            float hash(float2 p) {
                p = fract(p * float2(0.1031, 0.1030));
                p += dot(p, p.yx + 33.33);
                return fract((p.x + p.y) * p.x);
            }
            float noise(float2 p) {
                float2 i = floor(p);
                float2 f = fract(p);
                f = f * f * (3.0 - 2.0 * f);
                return mix(mix(hash(i), hash(i + float2(1, 0)), f.x), mix(hash(i + float2(0, 1)), hash(i + float2(1, 1)), f.x), f.y);
            }
            float mist(float2 p) { return noise(p) * 0.55 + noise(p * 2.1 + 7.0) * 0.3 + noise(p * 4.3 + 3.0) * 0.15; }

            half4 main(float2 at) {
                // Across from the middle and up from the port, both in screen widths.
                float2 p = float2(at.x - size.x * 0.5, size.y - at.y) / size.x;
                float tall = size.y / size.x;
                float y = p.y / tall;
                // Rounded in the middle, or the falloffs meet there in a crease.
                float side = sqrt(p.x * p.x + 0.0012) - 0.0346;

                float cloud = mist(float2(p.x * 2.6, p.y * 1.5 - time * 0.42) + 11.0);
                // The light arrives with a soft, uneven edge, first in the middle.
                float edge = up - y - side * 0.16 + (cloud - 0.5) * 0.12;
                float lit = smoothstep(0.0, 0.26, edge);

                // The pillar.
                float wide = 0.016 + 0.05 * y;
                float core = exp(-p.x * p.x / (wide * wide));
                float soft = exp(-side / (0.07 + 0.17 * y));
                float pillar = core * (0.95 - 0.35 * y) + soft * 0.5;

                // Rays that fan out of a point below the screen and slowly turn.
                float angle = p.x / (p.y + 0.34);
                float rays = noise(float2(angle * 11.0 + time * 0.22 + 40.0, time * 0.25)) * 0.6 + noise(float2(angle * 27.0 - time * 0.35 + 90.0, 5.0 + time * 0.35)) * 0.4;
                rays = smoothstep(0.3, 0.95, rays) * exp(-angle * angle * 2.6) * (1.0 - 0.35 * y);

                float haze = smoothstep(0.32, 0.8, cloud) * exp(-side * 1.9) * 0.42;

                // The port itself, and the sky opening once the light is there.
                float2 q = float2(p.x, p.y * 1.5);
                float port = exp(-dot(q, q) * 26.0) * smoothstep(0.0, 0.12, up) * (1.15 - 0.4 * smoothstep(0.5, 1.2, up));
                float open = smoothstep(0.82, 1.25, up);
                float2 s = float2(p.x * 0.8, (tall - p.y) * 1.25);
                float sky = open * (exp(-dot(s, s) * 6.0) * 1.1 + exp(-length(s) * 2.6) * 0.8 * cloud);
                // Where the light is just arriving it is brightest.
                float d = edge - 0.09;
                float crest = exp(-d * d * 190.0) * soft * 0.6 * (1.0 - open);

                float white = pillar * lit + port + sky + crest;
                float colour = (rays * 1.05 + haze + soft * 0.4) * lit + port * 0.4 + sky * 0.6;
                float2 mid = float2(p.x, p.y - tall * 0.54) / float2(0.27, 0.23);
                float room = 1.0 - quiet * exp(-dot(mid, mid) * 1.1);

                float3 warm = float3(1.0, 0.89, 0.68);
                float3 c = (warm * white + tint * colour) * room;
                // Bright light goes to white instead of being cut off.
                c = 1.0 - exp(-c * 1.35);
                c += (hash(at + time) - 0.5) / 255.0;
                c = clamp(c, 0.0, 1.0) * env;
                return half4(half3(c), half(max(c.r, max(c.g, c.b)) * 0.8));
            }
        """
    }
}
