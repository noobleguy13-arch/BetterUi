/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import java.util.Random

/**
 * Smoke, the app's default background: soft folds in greys and black, out of focus. Modelled on a
 * picture SuleTech chose, but drawn here, so it fits any screen and ships no image of anyone's.
 * It is all blur, so it is painted once at a small size and scaled up.
 */
object SmokeScene {
    private const val W = 270
    private const val H = 600
    private var made: Bitmap? = null

    fun bitmap(): Bitmap = made ?: paint().also { made = it }

    private fun paint(): Bitmap {
        val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val path = Path()
        fun x(v: Float) = v * W
        fun y(v: Float) = v * H
        /** A filled shape in one grey, its edge [blur] pixels soft. */
        fun shape(grey: Int, blur: Float, alpha: Int = 255, build: Path.() -> Unit) {
            path.reset()
            path.build()
            p.color = Color.argb(alpha, grey, grey, grey)
            p.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
            c.drawPath(path, p)
        }
        fun oval(grey: Int, blur: Float, cx: Float, cy: Float, rx: Float, ry: Float, alpha: Int = 255) =
            shape(grey, blur, alpha) { addOval(x(cx - rx), y(cy - ry), x(cx + rx), y(cy + ry), Path.Direction.CW) }

        c.drawColor(Color.rgb(30, 30, 31))
        // The dark middle everything sinks into.
        shape(4, 34f) {
            moveTo(x(0.12f), y(0.24f)); lineTo(x(0.62f), y(0.30f)); lineTo(x(1.05f), y(0.26f))
            lineTo(x(1.02f), y(0.56f)); lineTo(x(0.62f), y(0.68f)); lineTo(x(0.40f), y(0.60f)); close()
        }
        shape(9, 26f) {
            moveTo(x(0.14f), y(0.22f)); lineTo(x(0.48f), y(0.26f)); lineTo(x(0.60f), y(0.72f))
            lineTo(x(0.48f), y(0.80f)); lineTo(x(0.22f), y(0.56f)); close()
        }
        // The lit fold, brightest high up and gone by the middle.
        oval(36, 26f, 0.60f, 0.24f, 0.20f, 0.17f)
        oval(66, 20f, 0.63f, 0.15f, 0.17f, 0.115f)
        oval(88, 24f, 0.63f, 0.145f, 0.09f, 0.06f)
        // The black hook in front of it.
        shape(0, 13f) {
            moveTo(x(0.10f), y(0.07f))
            cubicTo(x(0.22f), y(-0.005f), x(0.54f), y(0.02f), x(0.51f), y(0.12f))
            cubicTo(x(0.49f), y(0.20f), x(0.38f), y(0.24f), x(0.24f), y(0.29f))
            cubicTo(x(0.14f), y(0.31f), x(0.20f), y(0.22f), x(0.13f), y(0.17f))
            cubicTo(x(0.07f), y(0.13f), x(0.05f), y(0.10f), x(0.10f), y(0.07f)); close()
        }
        // Light coming in from the left edge.
        oval(58, 24f, -0.04f, 0.35f, 0.07f, 0.09f)
        // The black stroke falling from the right into the middle.
        shape(0, 15f) {
            moveTo(x(0.84f), y(0.27f))
            cubicTo(x(0.98f), y(0.24f), x(1.02f), y(0.32f), x(0.92f), y(0.42f))
            cubicTo(x(0.84f), y(0.52f), x(0.66f), y(0.58f), x(0.48f), y(0.60f))
            cubicTo(x(0.40f), y(0.60f), x(0.44f), y(0.54f), x(0.56f), y(0.49f))
            cubicTo(x(0.74f), y(0.42f), x(0.74f), y(0.31f), x(0.84f), y(0.27f)); close()
        }
        // The dome at the lower right, then the sheet at the left with the one crisp edge.
        shape(29, 9f) {
            moveTo(x(0.56f), y(0.76f))
            cubicTo(x(0.56f), y(0.575f), x(0.76f), y(0.55f), x(0.98f), y(0.655f))
            lineTo(x(1.2f), y(1.1f)); lineTo(x(0.3f), y(1.1f)); close()
        }
        // The sheet comes up out of the dark: only its right side has an edge.
        p.shader = LinearGradient(0f, y(0.47f), 0f, y(0.66f), Color.TRANSPARENT, Color.rgb(38, 38, 38), Shader.TileMode.CLAMP)
        shape(38, 4f) {
            moveTo(x(-0.2f), y(0.40f)); lineTo(x(0.16f), y(0.44f))
            cubicTo(x(0.20f), y(0.52f), x(0.26f), y(0.56f), x(0.33f), y(0.60f))
            cubicTo(x(0.42f), y(0.67f), x(0.46f), y(0.72f), x(0.50f), y(0.79f))
            lineTo(x(0.42f), y(0.86f)); lineTo(x(-0.2f), y(0.90f)); close()
        }
        p.shader = null
        oval(30, 26f, 0.52f, 0.82f, 0.16f, 0.06f)
        oval(38, 24f, 0.08f, 0.70f, 0.18f, 0.07f)
        // Two shadows at the foot, and a little light under the left one.
        oval(2, 22f, 0.21f, 0.855f, 0.21f, 0.055f)
        oval(2, 24f, 1.00f, 0.89f, 0.15f, 0.10f)
        oval(40, 18f, 0.18f, 1.00f, 0.24f, 0.018f)

        // A grain of one step, so the slow greys don't show as bands.
        val px = IntArray(W * H)
        b.getPixels(px, 0, W, 0, 0, W, H)
        val r = Random(5)
        for (i in px.indices) {
            val v = ((px[i] and 0xFF) + r.nextInt(3) - 1).coerceIn(0, 255)
            px[i] = Color.rgb(v, v, v)
        }
        b.setPixels(px, 0, W, 0, 0, W, H)
        return b
    }
}
