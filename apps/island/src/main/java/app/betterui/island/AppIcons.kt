/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Extra 24-unit icon paths for the settings rows (Material-style shapes, filled). */
object Icons {
    const val PALETTE = "M12,3c-4.97,0 -9,4.03 -9,9s4.03,9 9,9c0.83,0 1.5,-0.67 1.5,-1.5 0,-0.39 -0.15,-0.74 -0.39,-1.01 -0.23,-0.26 -0.38,-0.61 -0.38,-0.99 0,-0.83 0.67,-1.5 1.5,-1.5H16c2.76,0 5,-2.24 5,-5 0,-4.42 -4.03,-8 -9,-8zM6.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S5.67,9 6.5,9 8,9.67 8,10.5 7.33,12 6.5,12zM9.5,8C8.67,8 8,7.33 8,6.5S8.67,5 9.5,5s1.5,0.67 1.5,1.5S10.33,8 9.5,8zM14.5,8c-0.83,0 -1.5,-0.67 -1.5,-1.5S13.67,5 14.5,5s1.5,0.67 1.5,1.5S15.33,8 14.5,8zM17.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S16.67,9 17.5,9s1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5z"
    const val SHIELD = "M12,1L3,5v6c0,5.55 3.84,10.74 9,12 5.16,-1.26 9,-6.45 9,-12V5l-9,-4z"
    const val INFO = "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM13,17h-2v-6h2v6zM13,9h-2V7h2v2z"
    const val IMAGE = "M21,19V5c0,-1.1 -0.9,-2 -2,-2H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2zM8.5,13.5l2.5,3.01L14.5,12l4.5,6H5l3.5,-4.5z"
    const val TUNE = "M3,17v2h6v-2H3zM3,5v2h10V5H3zM13,21v-2h8v-2h-8v-2h-2v6h2zM7,9v2H3v2h4v2h2V9H7zM21,13v-2H11v2h10zM15,9h2V7h4V5h-4V3h-2v6z"
    const val TOUCH = "M12,8a4,4 0,1 0,0 8a4,4 0,1 0,0 -8zM12,2a10,10 0,1 0,0 20a10,10 0,1 0,0 -20zM12,20a8,8 0,1 1,0 -16a8,8 0,1 1,0 16z"
    const val PUNCHES = "M12,9a3,3 0,1 0,0 6a3,3 0,1 0,0 -6zM5,10a2,2 0,1 0,0 4a2,2 0,1 0,0 -4zM19,10a2,2 0,1 0,0 4a2,2 0,1 0,0 -4z"
    const val BRUSH = "M7,14c-1.66,0 -3,1.34 -3,3 0,1.31 -1.16,2 -2,2 0.92,1.22 2.49,2 4,2 2.21,0 4,-1.79 4,-4 0,-1.66 -1.34,-3 -3,-3zM20.71,4.63l-1.34,-1.34c-0.39,-0.39 -1.02,-0.39 -1.41,0L9,12.25 11.75,15l8.96,-8.96c0.39,-0.39 0.39,-1.02 0,-1.41z"
    const val MOTION = "M4,18l8.5,-6L4,6v12zM13,6v12l8.5,-6L13,6z"
}

/**
 * A settings-row icon: one glyph on a soft tile in the accent colour. The tile's shape follows the
 * app style (circle for Material and glass, rounded square for One UI and BetterUI).
 */
@SuppressLint("ViewConstructor")
class IconTile(context: Context, private val glyph: String) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val accent = AppTheme.accent.color
        paint.color = AppTheme.withAlpha(accent, 52)
        rect.set(0f, 0f, w, h)
        val r = when (AppTheme.style) {
            AppTheme.STYLE_ONEUI, AppTheme.STYLE_OWN -> w * 0.3f
            else -> w / 2f
        }
        canvas.drawRoundRect(rect, r, r, paint)
        paint.color = AppTheme.lighten(accent, 0.35f)
        Glyphs.draw(canvas, glyph, w / 2f, h / 2f, w * 0.56f, paint)
    }
}
