/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * The refraction follows GlassLayer (LiquidGlassShader.kt by DrDisagree / Mahmud0808, GPL-3.0,
 * built on Kyant's Apache-2.0 AndroidLiquidGlass). See NOTICE.md.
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

/**
 * Live liquid glass for the expanded island, drawn from the running screen capture every frame.
 *
 * The capture also records our own window, so the glass can't look straight down through itself
 * (each frame would show the last one, darker and more bent). Instead the rim bends in the live
 * screen from just outside the glass, the way a thick lens pulls in its surroundings, and the
 * middle shows the screen as it was when the island opened, a little darker. The camera area stays
 * black, like the island's own pill.
 */
class LiveGlass {
    private var shader: RuntimeShader? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val liveMatrix = Matrix()
    private val stillMatrix = Matrix()
    private val loc = IntArray(2)

    /** False (nothing drawn) without AGSL, a hardware canvas or a live frame. */
    fun draw(
        canvas: Canvas, host: View, rect: RectF, radius: Float,
        live: Bitmap?, still: Bitmap?, cameraX: Float, cameraY: Float, cameraR: Float,
        refraction: Float, dim: Float,
        /** 0..1: how far the glass reaches in from the rim; 1 makes the whole shape rim glass. */
        fullRim: Float = 0f,
        /**
         * Where our own overlay was on screen when [still] was taken (local coords), or null.
         * The middle never samples inside it, so the island doesn't show itself (no ghost).
         */
        stillSelf: RectF? = null,
        stillSelfRadius: Float = 0f,
    ): Boolean {
        if (live == null || Build.VERSION.SDK_INT < 33 || !canvas.isHardwareAccelerated) return false
        val s = shader ?: try {
            RuntimeShader(SOURCE).also { shader = it }
        } catch (e: RuntimeException) {
            return false
        }
        host.getLocationOnScreen(loc)
        val screenW = CaptureHub.screenWidth.takeIf { it > 0 } ?: host.resources.displayMetrics.widthPixels
        fun map(b: Bitmap, m: Matrix): BitmapShader {
            val k = b.width.toFloat() / screenW
            // Capture pixels -> local coords.
            m.setScale(1f / k, 1f / k)
            m.postTranslate(-loc[0].toFloat(), -loc[1].toFloat())
            return BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
                setLocalMatrix(m)
            }
        }
        val density = host.resources.displayMetrics.density
        val r = radius.coerceIn(0f, minOf(rect.width(), rect.height()) / 2f)
        val normalEdge = (minOf(rect.width(), rect.height()) * 0.22f).coerceIn(6f * density, 26f * density)
        val edge = normalEdge + (minOf(rect.width(), rect.height()) / 2f - normalEdge).coerceAtLeast(0f) * fullRim.coerceIn(0f, 1f)
        s.setInputShader("live", map(live, liveMatrix))
        s.setInputShader("still", if (still != null) map(still, stillMatrix) else map(live, stillMatrix))
        s.setFloatUniform("hasStill", if (still != null) 1f else 0f)
        s.setFloatUniform("origin", rect.left, rect.top)
        s.setFloatUniform("size", rect.width(), rect.height())
        s.setFloatUniform("radius", r)
        s.setFloatUniform("edge", edge)
        s.setFloatUniform("reach", 1.2f + 1.4f * refraction)
        // Capped so the bend never folds back on itself (a mirrored ghost along the rim).
        s.setFloatUniform("refraction", minOf(edge * (0.4f + 0.8f * refraction), edge / PanelGlass.BAND_PER_PULL))
        s.setFloatUniform("dispersion", 0.08f)
        s.setFloatUniform("dim", dim.coerceIn(0f, 1f))
        s.setFloatUniform("camera", cameraX, cameraY, cameraR.coerceAtLeast(0.5f))
        // Out past the glass's own shadow and glow, which the capture records too.
        val margin = 12f * density
        s.setFloatUniform("margin", margin)
        if (stillSelf != null && !stillSelf.isEmpty) {
            s.setFloatUniform("oldRect", stillSelf.left, stillSelf.top, stillSelf.right, stillSelf.bottom)
            s.setFloatUniform("oldRadius", stillSelfRadius.coerceIn(0f, minOf(stillSelf.width(), stillSelf.height()) / 2f))
        } else {
            s.setFloatUniform("oldRect", 0f, 0f, 0f, 0f)
            s.setFloatUniform("oldRadius", 0f)
        }
        paint.shader = s
        canvas.drawRoundRect(rect, r, r, paint)
        paint.shader = null
        return true
    }

    private companion object {
        const val SOURCE = """
            uniform shader live;
            uniform shader still;
            uniform float hasStill;
            uniform float2 origin;
            uniform float2 size;
            uniform float radius;
            uniform float edge;
            uniform float reach;
            uniform float refraction;
            uniform float dispersion;
            uniform float dim;
            uniform float3 camera;
            uniform float margin;
            uniform float4 oldRect;
            uniform float oldRadius;

            // Signed distance to the rounded rect where our overlay was in the still frame.
            float oldShape(float2 p) {
                float2 c = (oldRect.xy + oldRect.zw) * 0.5;
                float2 hs = (oldRect.zw - oldRect.xy) * 0.5;
                float2 q = abs(p - c) - hs + oldRadius;
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - oldRadius;
            }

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

                // Rim: the live screen just outside the glass, pulled in. Depth into the glass
                // maps to distance out from it, so the surroundings wrap around the edge.
                float depth = max(-d, 0.0);
                float2 out = coord + normal * (margin + depth * reach);
                half3 rim;
                rim.r = live.eval(out + normal * depth * dispersion * 4.0).r;
                rim.g = live.eval(out).g;
                rim.b = live.eval(out - normal * depth * dispersion * 4.0).b;

                // Middle: the screen as the island opened, bent inwards towards the rim.
                float2 inward = coord - normal * refraction * bend;
                // The still frame has our own overlay in it where it was then: step out of it.
                if (oldRect.z > oldRect.x) {
                    float od = oldShape(inward);
                    if (od < margin) {
                        float2 g = float2(
                            oldShape(inward + e.xy) - oldShape(inward - e.xy),
                            oldShape(inward + e.yx) - oldShape(inward - e.yx)
                        );
                        g = g / max(length(g), 0.0001);
                        inward += g * (margin - od);
                    }
                }
                half3 mid = hasStill > 0.5 ? still.eval(inward).rgb : half3(0.0);

                half w = half(smoothstep(0.0, 1.0, band));
                half3 c = mix(mid, rim, w);
                c = c * half(1.0 - dim * (1.0 - 0.6 * float(w)));

                // The camera stays black, fading out softly around it.
                float cd = length(coord - camera.xy);
                half k = half(1.0 - smoothstep(camera.z * 1.1, camera.z * 3.4, cd));
                c = mix(c, half3(0.0), k);

                half a = half(clamp(0.5 - d, 0.0, 1.0));
                return half4(c * a, a);
            }
        """
    }
}
