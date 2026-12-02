/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * See-through liquid glass for the control panel. The refraction (inward lens bend with
 * chromatic dispersion and saturation) is GlassLayer's (LiquidGlassShader.kt by DrDisagree /
 * Mahmud0808, GPL-3.0). GlassLayer refracts a live root screen capture; BetterUi takes one frame
 * of Android's own screen capture just before the panel opens, so the panel never sees itself.
 */
package app.betterui.island

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View
import java.lang.ref.WeakReference

object PanelGlass {
    /** The screen as it was just before the panel opened (capture scale), or null. */
    var snapshot: Bitmap? = null
        private set
    /** [snapshot], shrunk so linear sampling reads as a smooth, heavy frost (the glass body). */
    private var soft: Bitmap? = null
    private var waiting: (() -> Unit)? = null
    private val views = ArrayList<WeakReference<View>>()

    /**
     * Grabs one frame of the running screen capture, then calls [onReady] on the main thread.
     * Does nothing (snapshot stays null) when see-through glass isn't running.
     */
    fun capture(onReady: () -> Unit) {
        clear()
        if (!CaptureHub.running) return
        // The newest frame is the screen as it is now (Android sends none while it's still), and
        // the panel isn't drawn yet: use it at once instead of waiting for the screen to change.
        CaptureHub.frame?.let { f ->
            snapshot = runCatching { f.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
            soft = snapshot?.let { soften(it) }
            if (snapshot != null) {
                onReady()
                return
            }
        }
        val listener = object : () -> Unit {
            override fun invoke() {
                CaptureHub.removeListener(this)
                CaptureHub.want(PanelGlass, false)
                if (waiting !== onReady) return
                waiting = null
                snapshot = CaptureHub.frame?.let { runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() }
                soft = snapshot?.let { soften(it) }
                if (snapshot != null) onReady()
            }
        }
        waiting = onReady
        CaptureHub.addListener(listener)
        CaptureHub.want(PanelGlass, true)
    }

    fun clear() {
        waiting = null
        snapshot = null
        soft = null
        views.clear()
    }

    /** Cards register here so they can be redrawn as the panel moves or scrolls. */
    fun track(v: View) {
        if (views.none { it.get() === v }) views += WeakReference(v)
    }

    fun invalidateAll() {
        views.removeAll { it.get() == null }
        views.forEach { it.get()?.invalidate() }
    }

    private var shader: RuntimeShader? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()
    private val loc = IntArray(2)

    /**
     * Draws the glass body of a card: the screen behind it, frosted and bent at the edges.
     * Returns false (draws nothing) when there's no snapshot or AGSL isn't available.
     */
    /**
     * Shrinks a capture frame 4x in two bilinear halvings. Sampled back up with linear filtering
     * it is a smooth blur, so the frosted taps below read as one soft body instead of ghosts.
     */
    fun soften(b: Bitmap): Bitmap? = runCatching {
        val half = Bitmap.createScaledBitmap(b, (b.width / 2).coerceAtLeast(1), (b.height / 2).coerceAtLeast(1), true)
        Bitmap.createScaledBitmap(half, (b.width / 4).coerceAtLeast(1), (b.height / 4).coerceAtLeast(1), true)
    }.getOrNull()

    fun drawBody(canvas: Canvas, host: View, rect: RectF, radius: Float, refraction: Float, dimAlpha: Float, from: Bitmap? = soft, frost: Float = PanelStyle.blur): Boolean {
        val snap = from ?: return false
        if (Build.VERSION.SDK_INT < 33 || !canvas.isHardwareAccelerated) return false
        val s = shader ?: try {
            RuntimeShader(SOURCE).also { shader = it }
        } catch (e: RuntimeException) {
            return false
        }
        if (from === soft) track(host)
        host.getLocationOnScreen(loc)
        val image = BitmapShader(snap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        image.filterMode = BitmapShader.FILTER_MODE_LINEAR
        // Local coords to snapshot pixels: (coord + host position on screen) * scale, where the
        // scale is the capture's, shrunk again by however much [soften] took off.
        val full = CaptureHub.screenWidth.takeIf { it > 0 } ?: host.resources.displayMetrics.widthPixels
        val scale = snap.width.toFloat() / full
        matrix.setScale(1f / scale, 1f / scale)
        matrix.postTranslate(-loc[0].toFloat(), -loc[1].toFloat())
        image.setLocalMatrix(matrix)
        val density = host.resources.displayMetrics.density
        val r = radius.coerceIn(0f, minOf(rect.width(), rect.height()) / 2f)
        val baseEdge = (minOf(rect.width(), rect.height()) * 0.18f).coerceAtMost(28f * density)
        // The bend must never pull a point past the one inside it, or the rim shows a mirrored
        // second copy of what is behind (the "ghost"). With the cubic falloff that holds while the
        // pull stays under a third of the band, so a stronger pull gets a wider band instead.
        val pull = baseEdge * (0.5f + 1.2f * refraction)
        val edge = maxOf(baseEdge, pull * BAND_PER_PULL).coerceAtMost(minOf(rect.width(), rect.height()) / 2f).coerceAtLeast(1f)
        s.setInputShader("image", image)
        s.setFloatUniform("origin", rect.left, rect.top)
        s.setFloatUniform("size", rect.width(), rect.height())
        s.setFloatUniform("radius", r)
        s.setFloatUniform("edge", edge)
        s.setFloatUniform("refraction", minOf(pull, edge / BAND_PER_PULL))
        s.setFloatUniform("dispersion", 0.06f)
        s.setFloatUniform("saturation", 1.15f)
        s.setFloatUniform("frost", 14f * density * frost)
        s.setFloatUniform("dim", dimAlpha.coerceIn(0f, 1f))
        paint.shader = s
        canvas.drawRoundRect(rect, r, r, paint)
        paint.shader = null
        return true
    }

    /** Band width per unit of pull that keeps the cubic bend free of folds (needs > 3). */
    const val BAND_PER_PULL = 3.3f

    private const val SOURCE = """
        uniform shader image;
        uniform float2 origin;
        uniform float2 size;
        uniform float radius;
        uniform float edge;
        uniform float refraction;
        uniform float dispersion;
        uniform float saturation;
        uniform float frost;
        uniform float dim;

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

        // Frosted sample: 13 taps in two rings.
        half3 frosted(float2 p) {
            half3 c = image.eval(p).rgb * 0.2;
            for (int i = 0; i < 6; i++) {
                float a = float(i) * 1.0472;
                float2 o = float2(cos(a), sin(a));
                c += image.eval(p + o * frost * 0.5).rgb * 0.0667;
                c += image.eval(p + o.yx * float2(1.0, -1.0) * frost).rgb * 0.0667;
            }
            return c;
        }

        half4 main(float2 coord) {
            float d = shape(coord);
            if (d > 0.5) return half4(0.0);
            float2 e = float2(1.0, 0.0);
            float2 normal = float2(
                shape(coord + e.xy) - shape(coord - e.xy),
                shape(coord + e.yx) - shape(coord - e.yx)
            );
            normal = normal / max(length(normal), 0.0001);
            float band = clamp(1.0 + d / max(edge, 1.0), 0.0, 1.0);
            float bend = band * band * band;
            // GlassLayer: the lens pulls the view inwards near its rim, splitting the colours.
            float2 offset = -normal * refraction * bend;
            float2 p = coord + offset;
            half3 c = frosted(p);
            // Colour fringes at the rim: shift red and blue apart by the dispersion.
            c.r += (image.eval(coord + offset * (1.0 + dispersion)).r - image.eval(p).r) * half(bend);
            c.b += (image.eval(coord + offset * (1.0 - dispersion)).b - image.eval(p).b) * half(bend);
            c = clamp(c, 0.0, 1.0);
            half luma = dot(c, half3(0.2126, 0.7152, 0.0722));
            c = clamp(mix(half3(luma), c, half(saturation)), 0.0, 1.0);
            c = mix(c, half3(0.0), half(dim));
            half a = half(clamp(0.5 - d, 0.0, 1.0));
            return half4(c * a, a);
        }
    """
}
