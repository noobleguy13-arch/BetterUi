/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package app.lawnchair.icons

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import com.android.launcher3.graphics.ShapeDelegate

/**
 * BetterUi: the One UI 9 icon edge, drawn in code (no Samsung assets).
 *
 * Measured on the APP_DRAWER capture (pixel profiles through the Authenticator icon): the face is
 * flat and, in dark mode, about 10% dimmer than the app's own colours (white reads as 230). Only a
 * very thin band at the edge changes: the bottom ~2.5% of the icon falls about 12% darker, the top
 * edge is barely lit. This draws the dim plus that band, clipped to the icon shape.
 *
 * The rim is rendered once per size/shape/strength into a bitmap and reused, so onDraw only blits.
 * Main thread only.
 */
object IconDepthRenderer {

    private val blitPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** One rim per icon size (Home, Apps and folders use different sizes). */
    private val cache = HashMap<Int, Bitmap>()
    private var cachedShape: ShapeDelegate? = null
    private var cachedIntensity = -1f
    private var cachedDim = false

    /**
     * @param bounds the visible icon area (the shape's bounding box) in canvas coordinates
     * @param intensity 0 turns the effect off and 1 is the full One UI strength
     */
    @JvmStatic
    fun draw(canvas: Canvas, bounds: Rect, shape: ShapeDelegate, intensity: Float, dim: Boolean) {
        if (intensity <= 0f || bounds.isEmpty) return
        val size = bounds.width()
        val strength = intensity.coerceIn(0f, 1f)
        if (shape !== cachedShape || strength != cachedIntensity || dim != cachedDim) {
            cache.clear()
            cachedShape = shape
            cachedIntensity = strength
            cachedDim = dim
        }
        val bitmap = cache.getOrPut(size) { render(size, shape, strength, dim) }
        canvas.drawBitmap(bitmap, bounds.left.toFloat(), bounds.top.toFloat(), blitPaint)
    }

    private fun render(size: Int, shape: ShapeDelegate, strength: Float, dim: Boolean): Bitmap {
        val s = size.toFloat()
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val path = Path().also { shape.addToPath(it, 0f, 0f, s / 2f) }
        canvas.clipPath(path)
        if (dim) canvas.drawColor(argb(0.10f * strength, Color.BLACK))

        // A stroke centred on the edge: after the clip only its inner half shows, i.e. an inset
        // rim. The blur softens its inner side into the flat face.
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = s * 0.05f
            maskFilter = BlurMaskFilter(s * 0.008f, BlurMaskFilter.Blur.NORMAL)
            shader = LinearGradient(
                0f, 0f, 0f, s,
                intArrayOf(
                    argb(0.08f * strength, Color.WHITE),
                    argb(0f, Color.WHITE),
                    argb(0f, Color.BLACK),
                    argb(0.22f * strength, Color.BLACK),
                ),
                floatArrayOf(0f, 0.15f, 0.6f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(path, rim)
        return bitmap
    }

    private fun argb(alpha: Float, color: Int): Int =
        Color.argb((alpha.coerceIn(0f, 1f) * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))
}
