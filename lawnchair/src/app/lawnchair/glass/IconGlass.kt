/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Liquid glass app icons. The refraction pass is GlassLayer's (LiquidGlassShader.kt by
 * DrDisagree / Mahmud0808, GPL-3.0; it builds on Kyant's Apache-2.0 AndroidLiquidGlass). Here the
 * "backdrop" is the icon's own artwork, so no screen capture is needed. See NOTICE.md.
 */
package app.lawnchair.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build

/**
 * Turns an icon into a glass lens: its artwork bends and splits into colour fringes towards the
 * edge (GlassLayer's refraction with dispersion), then GlassLayer's lit rim and reflection go on
 * top. Drawn on the GPU while the icon draws; returns false where AGSL can't run.
 */
object IconGlass {
    private var shader: RuntimeShader? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()
    private val rect = RectF()
    private val clip = android.graphics.Path()
    private val overlay = GlassShader()

    /** The One UI squircle ("Sammy") matches a rounded box with ~24% corners and smooth (G2) joins. */
    private const val CORNER = 0.24f

    @JvmStatic
    fun draw(canvas: Canvas, icon: Bitmap, iconBounds: Rect, visible: Rect, level: Float, density: Float, shape: com.android.launcher3.graphics.ShapeDelegate? = null): Boolean {
        if (Build.VERSION.SDK_INT < 33 || !canvas.isHardwareAccelerated || level <= 0f) return false
        if (iconBounds.isEmpty || visible.isEmpty) return false
        val s = shader ?: try {
            RuntimeShader(SOURCE).also { shader = it }
        } catch (e: RuntimeException) {
            return false
        }
        val image = BitmapShader(icon, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        matrix.setRectToRect(
            RectF(0f, 0f, icon.width.toFloat(), icon.height.toFloat()),
            RectF(iconBounds),
            Matrix.ScaleToFit.FILL,
        )
        image.setLocalMatrix(matrix)
        rect.set(visible)
        val size = minOf(rect.width(), rect.height())
        val radius = size * CORNER
        val edge = size * (0.16f + 0.10f * level)
        s.setInputShader("image", image)
        s.setFloatUniform("origin", rect.left, rect.top)
        s.setFloatUniform("size", rect.width(), rect.height())
        s.setFloatUniform("radius", radius)
        s.setFloatUniform("edge", edge)
        // Gentle: a strong bend duplicated the icon's edge on device.
        s.setFloatUniform("refraction", edge * (0.15f + 0.25f * level))
        s.setFloatUniform("dispersion", 0.015f + 0.02f * level)
        s.setFloatUniform("saturation", 1.15f)
        // Clip to the real icon shape, so nothing spills past the squircle's corners.
        val save = canvas.save()
        if (shape != null) {
            clip.reset()
            shape.addToPath(clip, rect.left, rect.top, rect.width() / 2f)
            canvas.clipPath(clip)
        }
        paint.shader = s
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
        overlay.draw(canvas, rect, radius, density, 0.5f + 0.8f * level, 0.4f + 0.5f * level)
        canvas.restoreToCount(save)
        return true
    }

    private const val SOURCE = """
        uniform shader image;
        uniform float2 origin;
        uniform float2 size;
        uniform float radius;
        uniform float edge;
        uniform float refraction;
        uniform float dispersion;
        uniform float saturation;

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
            float d = shape(coord);
            if (d > 0.0) return half4(0.0);
            float band = clamp(1.0 + d / max(edge, 1.0), 0.0, 1.0);
            float bend = band * band * band;
            if (bend < 0.003) return half4(0.0);
            float2 e = float2(1.0, 0.0);
            float2 normal = float2(
                shape(coord + e.xy) - shape(coord - e.xy),
                shape(coord + e.yx) - shape(coord - e.yx)
            );
            normal = normal / max(length(normal), 0.0001);
            // GlassLayer: look inwards near the rim, so the artwork bends like through a lens.
            float2 offset = -normal * refraction * bend;
            half4 color;
            color.r = image.eval(coord + offset * (1.0 + dispersion)).r;
            color.g = image.eval(coord + offset).g;
            color.b = image.eval(coord + offset * (1.0 - dispersion)).b;
            color.a = image.eval(coord + offset).a;
            half luma = dot(color.rgb, half3(0.2126, 0.7152, 0.0722));
            color.rgb = clamp(mix(half3(luma), color.rgb, half(saturation)), 0.0, 1.0);
            half a = half(clamp(bend * 1.6, 0.0, 1.0)) * color.a;
            return half4(color.rgb * a, a);
        }
    """
}
