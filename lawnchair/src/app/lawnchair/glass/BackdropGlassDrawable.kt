/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Live liquid glass over the launcher's own content. The refraction (lens bend with chromatic
 * dispersion and saturation) is GlassLayer's (LiquidGlassShader.kt by DrDisagree / Mahmud0808,
 * GPL-3.0; it builds on Kyant's Apache-2.0 AndroidLiquidGlass). GlassLayer gets its backdrop
 * from a root screen capture; here the backdrop is a view of our own (the app list), recorded
 * into a RenderNode each time it moves, so no capture and no root are needed. See NOTICE.md.
 */
package app.lawnchair.glass

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi

/**
 * A capsule of liquid glass for [host]'s background: whatever [source] shows behind it is
 * frosted lightly and bent like a water droplet, strongest at the rim, with colour fringes;
 * then a dark tint for readability and GlassLayer's lit rim on top.
 */
@RequiresApi(33)
class BackdropGlassDrawable(
    private val host: View,
    private val source: () -> View?,
    private val tint: Int = 0x8C141414.toInt(),
) : Drawable(), ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {

    private val density = host.resources.displayMetrics.density
    private val node = RenderNode("BetterUiGlass")
    private val shader = RuntimeShader(SOURCE)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = GlassShader()
    private val rect = RectF()
    private val hostLoc = IntArray(2)
    private val srcLoc = IntArray(2)
    private var lastSrcX = Int.MIN_VALUE
    private var lastSrcY = Int.MIN_VALUE
    private var lastScroll = Int.MIN_VALUE
    private var recorded = false

    init {
        host.addOnAttachStateChangeListener(this)
        if (host.isAttachedToWindow) onViewAttachedToWindow(host)
    }

    override fun onViewAttachedToWindow(v: View) {
        v.viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onViewDetachedFromWindow(v: View) {
        v.viewTreeObserver.removeOnPreDrawListener(this)
    }

    /** Re-records the backdrop when the content behind the pill moved. */
    override fun onPreDraw(): Boolean {
        if (!host.isShown || host.width == 0) return true
        val src = source() ?: return true
        if (!src.isShown) return true
        src.getLocationInWindow(srcLoc)
        val scroll = (src as? androidx.recyclerview.widget.RecyclerView)?.computeVerticalScrollOffset() ?: src.scrollY
        if (recorded && srcLoc[0] == lastSrcX && srcLoc[1] == lastSrcY && scroll == lastScroll) return true
        lastSrcX = srcLoc[0]
        lastSrcY = srcLoc[1]
        lastScroll = scroll
        record(src)
        invalidateSelf()
        return true
    }

    private fun record(src: View) {
        val w = host.width
        val h = host.height
        host.getLocationInWindow(hostLoc)
        node.setPosition(0, 0, w, h)
        val c = node.beginRecording(w, h)
        c.translate((srcLoc[0] - hostLoc[0]).toFloat(), (srcLoc[1] - hostLoc[1]).toFloat())
        src.draw(c)
        node.endRecording()
        val r = minOf(w, h) / 2f
        shader.setFloatUniform("size", w.toFloat(), h.toFloat())
        shader.setFloatUniform("radius", r)
        // The whole capsule is the lens: bending reaches half its height, like a droplet.
        val edge = minOf(w, h) * 0.5f
        shader.setFloatUniform("edge", edge)
        shader.setFloatUniform("refraction", edge * 0.9f)
        shader.setFloatUniform("dispersion", 0.08f)
        shader.setFloatUniform("saturation", 1.2f)
        val blur = 3f * density
        node.setRenderEffect(
            RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(shader, "image"),
                RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP),
            ),
        )
        recorded = true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        rect.set(b)
        val r = rect.height() / 2f
        if (recorded && canvas.isHardwareAccelerated) canvas.drawRenderNode(node)
        fill.color = tint
        canvas.drawRoundRect(rect, r, r, fill)
        rim.draw(canvas, rect, r, density, 1.4f, 1f)
    }

    override fun setAlpha(alpha: Int) {
        fill.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        const val SOURCE = """
            uniform shader image;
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

            float shape(float2 p) {
                float2 far = size - p;
                float d = corner(p, radius);
                d = max(d, corner(float2(far.x, p.y), radius));
                d = max(d, corner(far, radius));
                return max(d, corner(float2(p.x, far.y), radius));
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
                float2 offset = -normal * refraction * bend;
                half4 c;
                c.r = image.eval(coord + offset * (1.0 + dispersion)).r;
                c.g = image.eval(coord + offset).g;
                c.b = image.eval(coord + offset * (1.0 - dispersion)).b;
                c.a = image.eval(coord + offset).a;
                half luma = dot(c.rgb, half3(0.2126, 0.7152, 0.0722));
                c.rgb = clamp(mix(half3(luma), c.rgb, half(saturation)), 0.0, 1.0);
                c.rgb = min(c.rgb, half3(c.a));
                half a = half(clamp(0.5 - d, 0.0, 1.0));
                return c * a;
            }
        """
    }
}
