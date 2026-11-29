/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package app.lawnchair.icons

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import com.android.launcher3.graphics.ShapeDelegate

/**
 * BetterUi: draws a soft "depth" finish over an app icon, in the spirit of One UI 9's icons. The
 * finish is a lit top rim, a shaded bottom rim and a faint vertical sheen, all clipped to the
 * icon shape. It's drawn in code and uses no Samsung assets.
 *
 * Main thread only: views call it from onDraw, and it caches its path and shaders between calls.
 */
object IconDepthRenderer {

    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()
    private var cachedSize = -1
    private var cachedShape: ShapeDelegate? = null

    /**
     * @param bounds the visible icon area (the shape's bounding box) in canvas coordinates
     * @param intensity 0 turns the effect off and 1 is the strongest
     */
    @JvmStatic
    fun draw(canvas: Canvas, bounds: Rect, shape: ShapeDelegate, intensity: Float) {
        if (intensity <= 0f || bounds.isEmpty) return
        val size = bounds.width()
        if (size != cachedSize || shape !== cachedShape) {
            rebuild(size, shape)
        }
        val alpha = (255 * intensity.coerceIn(0f, 1f)).toInt()
        sheenPaint.alpha = alpha
        rimPaint.alpha = alpha

        val save = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.clipPath(path)
        canvas.drawPath(path, sheenPaint)
        // The stroke is centred on the edge, so after clipping only its inner half shows: an inset rim.
        canvas.drawPath(path, rimPaint)
        canvas.restoreToCount(save)
    }

    private fun rebuild(size: Int, shape: ShapeDelegate) {
        val s = size.toFloat()
        path.reset()
        shape.addToPath(path, 0f, 0f, s / 2f)

        sheenPaint.shader = LinearGradient(
            0f, 0f, 0f, s,
            intArrayOf(argb(0.16f, Color.WHITE), argb(0f, Color.WHITE), argb(0f, Color.BLACK), argb(0.12f, Color.BLACK)),
            floatArrayOf(0f, 0.45f, 0.6f, 1f),
            Shader.TileMode.CLAMP,
        )
        rimPaint.strokeWidth = s * 0.07f
        rimPaint.shader = LinearGradient(
            0f, 0f, 0f, s,
            intArrayOf(argb(0.5f, Color.WHITE), argb(0f, Color.WHITE), argb(0f, Color.BLACK), argb(0.32f, Color.BLACK)),
            floatArrayOf(0f, 0.3f, 0.7f, 1f),
            Shader.TileMode.CLAMP,
        )
        cachedSize = size
        cachedShape = shape
    }

    private fun argb(alpha: Float, color: Int): Int =
        Color.argb((alpha * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))
}
