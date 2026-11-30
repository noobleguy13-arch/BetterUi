/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.lawnchair.glass

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader

/**
 * BetterUi "slight liquid glass": the edge of a glass sheet, drawn over a translucent surface.
 * A thin rim lit from above (bright at the top, nearly gone at the bottom) plus a soft inner
 * highlight along the top edge. CPU-only, no shaders; the frosting itself comes from the surface's
 * own translucency or the system's blur where there is one.
 */
object LiquidGlass {

    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var cachedHeight = -1
    private var cachedDensity = -1f

    /**
     * @param bounds the surface bounds in canvas coordinates
     * @param radius the surface's corner radius in px
     * @param density display density, for the stroke width
     */
    @JvmStatic
    fun drawEdge(canvas: Canvas, bounds: Rect, radius: Float, density: Float) {
        if (bounds.isEmpty) return
        val h = bounds.height()
        if (h != cachedHeight || density != cachedDensity) {
            cachedHeight = h
            cachedDensity = density
            rim.strokeWidth = 1.2f * density
            rim.shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(Color.argb(115, 255, 255, 255), Color.argb(28, 255, 255, 255), Color.argb(46, 255, 255, 255)),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
            sheen.shader = LinearGradient(
                0f, 0f, 0f, 28f * density,
                Color.argb(30, 255, 255, 255), Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
        }
        val inset = rim.strokeWidth / 2f
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        rect.set(0f, 0f, bounds.width().toFloat(), h.toFloat())
        canvas.drawRoundRect(rect, radius, radius, sheen)
        rect.inset(inset, inset)
        canvas.drawRoundRect(rect, radius - inset, radius - inset, rim)
        canvas.restore()
    }
}
