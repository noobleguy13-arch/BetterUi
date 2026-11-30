/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.lawnchair.glass

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View

/**
 * BetterUi: a liquid glass platter behind the dock icons (optional; One UI itself has none).
 * A light translucent sheet with the lit glass rim, wrapped around the icon row only, not the
 * gesture bar area below it.
 */
class GlassPlatter(context: Context, private val host: View) : Drawable() {
    private val dp = context.resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2EFFFFFF }
    private val rect = RectF()
    private val edge = Rect()
    private val shader = GlassShader()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val side = 10f * dp
        val top = b.top + host.paddingTop - 8f * dp
        val bottom = b.bottom - host.paddingBottom + 8f * dp
        if (bottom <= top) return
        rect.set(b.left + side, top.coerceAtLeast(b.top.toFloat()), b.right - side, bottom.coerceAtMost(b.bottom.toFloat()))
        val radius = rect.height() / 2.6f
        canvas.drawRoundRect(rect, radius, radius, fill)
        // GPU glass (AGSL, adapted from GlassLayer); the CPU rim is the fallback.
        if (shader.draw(canvas, rect, radius, dp, 1.1f)) return
        rect.roundOut(edge)
        LiquidGlass.drawEdge(canvas, edge, radius, dp)
    }

    override fun setAlpha(alpha: Int) {
        fill.alpha = alpha * 0x2E / 255
    }

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
