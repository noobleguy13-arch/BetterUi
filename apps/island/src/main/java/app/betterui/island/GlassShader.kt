/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * The shape distance field, edge band and lighting model below are adapted from GlassLayer
 * (LiquidGlassShader.kt by DrDisagree / Mahmud0808, GPL-3.0, https://github.com/Mahmud0808/GlassLayer),
 * which builds on AndroidLiquidGlass by Kyant (Apache-2.0, https://github.com/Kyant0/AndroidLiquidGlass).
 * Only the overlay (rim, reflection and shadow) pass is used. GlassLayer's backdrop refraction needs
 * root screen capture and is not part of BetterUi, which stays rootless. See NOTICE.md.
 */
package app.betterui.island

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.os.Build
import kotlin.math.sqrt

/**
 * Liquid glass lighting on a rounded shape, drawn on the GPU with AGSL: a rim lit from the top
 * left, a curved reflection band just inside the edge and a soft shade on the far side. Draws
 * nothing and returns false below Android 13 or on a software canvas, so callers can fall back
 * to their own drawing.
 */
class GlassShader {
    private var shader: Any? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * [strength] scales the rim and reflection (1 = GlassLayer's default look), [bend] scales the
     * width of the curved band (the "refraction" setting in BetterUi).
     */
    fun draw(canvas: Canvas, rect: RectF, radius: Float, density: Float, strength: Float, bend: Float = 1f): Boolean =
        draw(canvas, rect, radius, density, strength, strength, strength, bend)

    /** GlassLayer's separate style knobs: [rim], [reflection] and [shadow] (1 = its default). */
    fun draw(canvas: Canvas, rect: RectF, radius: Float, density: Float, rim: Float, reflection: Float, shadow: Float, bend: Float): Boolean {
        val strength = maxOf(rim, reflection, shadow)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !canvas.isHardwareAccelerated) return false
        if (rect.width() < 1f || rect.height() < 1f || strength <= 0f) return true
        val s = (shader as? RuntimeShader) ?: try {
            RuntimeShader(SOURCE).also { shader = it }
        } catch (e: RuntimeException) {
            return false
        }
        val w = rect.width()
        val h = rect.height()
        val r = radius.coerceIn(0f, minOf(w, h) / 2f)
        val base = (minOf(w, h) * REFRACTION_RATIO).coerceAtMost(MAX_EDGE_DP * density)
        val edge = (base * (0.5f + bend.coerceIn(0f, 2f))).coerceAtLeast(1f)
        s.setFloatUniform("origin", rect.left, rect.top)
        s.setFloatUniform("size", w, h)
        s.setFloatUniform("radius", r)
        s.setFloatUniform("edge", edge)
        s.setFloatUniform("rimWidth", (RIM_WIDTH_DP * density).coerceAtLeast(1f))
        s.setFloatUniform("rim", rim)
        s.setFloatUniform("reflection", reflection)
        s.setFloatUniform("shadow", shadow)
        s.setFloatUniform("lightDir", LIGHT_X, LIGHT_Y)
        paint.shader = s
        canvas.drawRoundRect(rect, r, r, paint)
        paint.shader = null
        return true
    }

    companion object {
        private const val REFRACTION_RATIO = 0.18f
        private const val MAX_EDGE_DP = 16f
        private const val RIM_WIDTH_DP = 1f

        // GlassLayer's default light: from the top left, (-0.5, -0.85) normalised.
        private val LIGHT_X = -0.5f / sqrt(0.5f * 0.5f + 0.85f * 0.85f)
        private val LIGHT_Y = -0.85f / sqrt(0.5f * 0.5f + 0.85f * 0.85f)

        private const val SOURCE = """
            uniform float2 origin;
            uniform float2 size;
            uniform float radius;
            uniform float edge;
            uniform float rimWidth;
            uniform float rim;
            uniform float reflection;
            uniform float shadow;
            uniform float2 lightDir;

            float corner(float2 a, float r) {
                float2 q = r - a;
                float k = max(min(edge * 0.5, r), 1.0);
                float h = clamp(0.5 + 0.5 * (q.y - q.x) / k, 0.0, 1.0);
                float inside = mix(q.x, q.y, h) + k * h * (1.0 - h);
                return length(max(q, 0.0)) + min(inside, 0.0) - r;
            }

            float shape(float2 coord) {
                float2 p = coord - origin;
                float2 far = size - p;
                float d = corner(p, radius);
                d = max(d, corner(float2(far.x, p.y), radius));
                d = max(d, corner(far, radius));
                return max(d, corner(float2(p.x, far.y), radius));
            }

            half4 main(float2 coord) {
                float2 e = float2(1.0, 0.0);
                float d = shape(coord);
                if (d > 0.5) return half4(0.0);
                float2 normal = float2(
                    shape(coord + e.xy) - shape(coord - e.xy),
                    shape(coord + e.yx) - shape(coord - e.yx)
                );
                normal = normal / max(length(normal), 0.0001);

                float band = clamp(1.0 + d / max(edge, 1.0), 0.0, 1.0);
                float bend = band * band * band;
                float rimBand = smoothstep(-rimWidth, 0.0, d) * (1.0 - smoothstep(0.0, 0.5, d));
                float light = clamp(dot(normal, lightDir), 0.0, 1.0);
                // Light that crosses the glass catches the far edge too, more faintly.
                float back = clamp(dot(normal, -lightDir), 0.0, 1.0) * 0.45;
                float shade = clamp(dot(normal, normalize(float2(0.5, 0.85))), 0.0, 1.0);

                half highlight = half(clamp(
                    rim * rimBand * (0.18 + 0.5 * light + 0.3 * back)
                    + reflection * bend * 0.12 * (light + back), 0.0, 1.0));
                half darken = half(clamp(shadow * bend * 0.06 * shade, 0.0, 1.0));
                return half4(highlight, highlight, highlight, clamp(highlight + darken, 0.0, 1.0));
            }
        """
    }
}
