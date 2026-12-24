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
    /** A paper plane. */
    const val SEND = "M2,21L23,12 2,3v7l15,2 -15,2z"
    /** Four rising bars. */
    const val SIGNAL = "M3,16h3v5H3zM8,12h3v9H8zM13,8h3v13h-3zM18,3h3v18h-3z"
    const val PALETTE = "M12,3c-4.97,0 -9,4.03 -9,9s4.03,9 9,9c0.83,0 1.5,-0.67 1.5,-1.5 0,-0.39 -0.15,-0.74 -0.39,-1.01 -0.23,-0.26 -0.38,-0.61 -0.38,-0.99 0,-0.83 0.67,-1.5 1.5,-1.5H16c2.76,0 5,-2.24 5,-5 0,-4.42 -4.03,-8 -9,-8zM6.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S5.67,9 6.5,9 8,9.67 8,10.5 7.33,12 6.5,12zM9.5,8C8.67,8 8,7.33 8,6.5S8.67,5 9.5,5s1.5,0.67 1.5,1.5S10.33,8 9.5,8zM14.5,8c-0.83,0 -1.5,-0.67 -1.5,-1.5S13.67,5 14.5,5s1.5,0.67 1.5,1.5S15.33,8 14.5,8zM17.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S16.67,9 17.5,9s1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5z"
    const val SHIELD = "M12,1L3,5v6c0,5.55 3.84,10.74 9,12 5.16,-1.26 9,-6.45 9,-12V5l-9,-4z"
    const val INFO = "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM13,17h-2v-6h2v6zM13,9h-2V7h2v2z"
    const val IMAGE = "M21,19V5c0,-1.1 -0.9,-2 -2,-2H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2zM8.5,13.5l2.5,3.01L14.5,12l4.5,6H5l3.5,-4.5z"
    const val TUNE = "M3,17v2h6v-2H3zM3,5v2h10V5H3zM13,21v-2h8v-2h-8v-2h-2v6h2zM7,9v2H3v2h4v2h2V9H7zM21,13v-2H11v2h10zM15,9h2V7h4V5h-4V3h-2v6z"
    const val TOUCH = "M12,8a4,4 0,1 0,0 8a4,4 0,1 0,0 -8zM12,2a10,10 0,1 0,0 20a10,10 0,1 0,0 -20zM12,20a8,8 0,1 1,0 -16a8,8 0,1 1,0 16z"
    const val PUNCHES = "M12,9a3,3 0,1 0,0 6a3,3 0,1 0,0 -6zM5,10a2,2 0,1 0,0 4a2,2 0,1 0,0 -4zM19,10a2,2 0,1 0,0 4a2,2 0,1 0,0 -4z"
    const val BRUSH = "M7,14c-1.66,0 -3,1.34 -3,3 0,1.31 -1.16,2 -2,2 0.92,1.22 2.49,2 4,2 2.21,0 4,-1.79 4,-4 0,-1.66 -1.34,-3 -3,-3zM20.71,4.63l-1.34,-1.34c-0.39,-0.39 -1.02,-0.39 -1.41,0L9,12.25 11.75,15l8.96,-8.96c0.39,-0.39 0.39,-1.02 0,-1.41z"
    /** A phone with a wave on each side. */
    const val SHAKE = "M8,4h8a1.5,1.5 0,0 1,1.5 1.5v13a1.5,1.5 0,0 1,-1.5 1.5H8a1.5,1.5 0,0 1,-1.5 -1.5v-13A1.5,1.5 0,0 1,8 4zM3,8h1.8v8H3zM0.2,10h1.6v4H0.2zM19.2,8H21v8h-1.8zM22.2,10h1.6v4h-1.6z"
    const val MOTION = "M4,18l8.5,-6L4,6v12zM13,6v12l8.5,-6L13,6z"
    const val LOCK_OPEN = "M18,8h-1V6c0,-2.76 -2.24,-5 -5,-5S7,3.24 7,6h2c0,-1.66 1.34,-3 3,-3s3,1.34 3,3v2H6c-1.1,0 -2,0.9 -2,2v10c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V10c0,-1.1 -0.9,-2 -2,-2zM12,17c-1.1,0 -2,-0.9 -2,-2s0.9,-2 2,-2 2,0.9 2,2 -0.9,2 -2,2z"
    const val BUG = "M20,8h-2.81c-0.45,-0.78 -1.07,-1.45 -1.82,-1.96L17,4.41 15.59,3l-2.17,2.17C12.96,5.06 12.49,5 12,5c-0.49,0 -0.96,0.06 -1.41,0.17L8.41,3 7,4.41l1.62,1.63C7.88,6.55 7.26,7.22 6.81,8H4v2h2.09c-0.05,0.33 -0.09,0.66 -0.09,1v1H4v2h2v1c0,0.34 0.04,0.67 0.09,1H4v2h2.81c1.04,1.79 2.97,3 5.19,3s4.15,-1.21 5.19,-3H20v-2h-2.09c0.05,-0.33 0.09,-0.66 0.09,-1v-1h2v-2h-2v-1c0,-0.34 -0.04,-0.67 -0.09,-1H20V8zM14,16h-4v-2h4v2zM14,12h-4v-2h4v2z"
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
        paint.color = accent
        rect.set(0f, 0f, w, h)
        val r = when (AppTheme.style) {
            AppTheme.STYLE_MATERIAL -> w / 2f
            else -> w * 0.34f
        }
        canvas.drawRoundRect(rect, r, r, paint)
        paint.color = android.graphics.Color.WHITE
        Glyphs.draw(canvas, glyph, w / 2f, h / 2f, w * 0.54f, paint)
    }
}
