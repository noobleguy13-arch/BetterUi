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

    private val wallMatrix = Matrix()
    private val loc = IntArray(2)

    /**
     * [view] is the icon's view: its place on screen says which part of the wallpaper is behind
     * the icon. The wallpaper is BetterUi's own (see BetterWallpaper); without it the glass only
     * bends the icon's own artwork.
     */
    @JvmStatic
    fun draw(canvas: Canvas, view: android.view.View, icon: Bitmap, iconBounds: Rect, visible: Rect, level: Float, density: Float, shape: com.android.launcher3.graphics.ShapeDelegate? = null): Boolean {
        if (Build.VERSION.SDK_INT < 33 || !canvas.isHardwareAccelerated || level <= 0f) return false
        if (iconBounds.isEmpty || visible.isEmpty) return false
        val s = shader ?: try {
            RuntimeShader(SOURCE).also { shader = it }
        } catch (e: RuntimeException) {
            return false
        }
        val image = BitmapShader(icon, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        image.filterMode = BitmapShader.FILTER_MODE_LINEAR
        matrix.setRectToRect(
            RectF(0f, 0f, icon.width.toFloat(), icon.height.toFloat()),
            RectF(iconBounds),
            Matrix.ScaleToFit.FILL,
        )
        image.setLocalMatrix(matrix)
        val wall = app.lawnchair.wallpaper.BetterWallpaper.bitmap(view.context)
        val behind = if (wall != null) {
            // Where this icon sits on the screen once its page is settled: pages are a screen
            // wide, so the x is taken modulo the screen width. The display list then stays right
            // while pages scroll.
            view.getLocationOnScreen(loc)
            val screenW = view.resources.displayMetrics.widthPixels.coerceAtLeast(1)
            val x = ((loc[0] % screenW) + screenW) % screenW
            val k = wall.width.toFloat() / minOf(screenW, view.resources.displayMetrics.heightPixels).coerceAtLeast(1)
            wallMatrix.setTranslate(x.toFloat(), loc[1].toFloat())
            wallMatrix.postScale(k, k)
            // Local coords -> wallpaper pixels is the inverse of what the shader's matrix maps.
            val inv = Matrix()
            wallMatrix.invert(inv)
            BitmapShader(wall, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
                setLocalMatrix(inv)
            }
        } else {
            null
        }
        rect.set(visible)
        val size = minOf(rect.width(), rect.height())
        val radius = size * CORNER
        val edge = size * (0.18f + 0.10f * level)
        s.setInputShader("image", image)
        s.setInputShader("wall", behind ?: image)
        s.setFloatUniform("origin", rect.left, rect.top)
        s.setFloatUniform("size", rect.width(), rect.height())
        s.setFloatUniform("radius", radius)
        s.setFloatUniform("edge", edge)
        s.setFloatUniform("refraction", edge * (0.15f + 0.25f * level))
        // The wallpaper bends harder than the artwork: that's what reads as a glass droplet.
        s.setFloatUniform("wallRefraction", edge * (0.9f + 0.9f * level))
        s.setFloatUniform("magnify", 0.10f + 0.12f * level)
        s.setFloatUniform("dispersion", 0.02f + 0.03f * level)
        s.setFloatUniform("saturation", 1.15f)
        s.setFloatUniform("clarity", if (behind != null) 0.30f + 0.40f * level else 0f)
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
        uniform shader wall;
        uniform float2 origin;
        uniform float2 size;
        uniform float radius;
        uniform float edge;
        uniform float refraction;
        uniform float wallRefraction;
        uniform float magnify;
        uniform float dispersion;
        uniform float saturation;
        uniform float clarity;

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
            if (d > 0.5) return half4(0.0);
            float band = clamp(1.0 + d / max(edge, 1.0), 0.0, 1.0);
            float bend = band * band * band;
            float2 e = float2(1.0, 0.0);
            float2 normal = float2(
                shape(coord + e.xy) - shape(coord - e.xy),
                shape(coord + e.yx) - shape(coord - e.yx)
            );
            normal = normal / max(length(normal), 0.0001);

            // The artwork, gently bent at the rim.
            float2 io = -normal * refraction * bend;
            half4 art = image.eval(coord + io);

            // The wallpaper behind, through a lens: magnified towards the middle and pulled in
            // hard at the rim, with the colours split apart there (GlassLayer's dispersion).
            float2 center = origin + size * 0.5;
            float2 lens = center + (coord - center) * (1.0 - magnify);
            float2 wo = -normal * wallRefraction * bend;
            half3 back;
            back.r = wall.eval(lens + wo * (1.0 + dispersion)).r;
            back.g = wall.eval(lens + wo).g;
            back.b = wall.eval(lens + wo * (1.0 - dispersion)).b;
            half luma = dot(back, half3(0.2126, 0.7152, 0.0722));
            back = clamp(mix(half3(luma), back, half(saturation)), 0.0, 1.0);
            back = clamp(back * 1.06 + 0.03, 0.0, 1.0);

            // See-through: clearer towards the rim, where real glass shows the most.
            half t = half(clamp(clarity * (0.55 + 0.6 * band), 0.0, 1.0));
            half3 c = mix(art.rgb, back, t + (1.0 - t) * (1.0 - art.a));
            half a = half(clamp(0.5 - d, 0.0, 1.0));
            if (clarity <= 0.0) {
                // No wallpaper: only the rim of the artwork, as before.
                half ra = half(clamp(bend * 1.6, 0.0, 1.0)) * art.a;
                return half4(art.rgb * ra, ra);
            }
            return half4(c * a, a);
        }
    """
}
