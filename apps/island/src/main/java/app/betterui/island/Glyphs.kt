/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.PathParser

/** Small monochrome glyphs on a 24x24 grid (Material icon outlines, Apache-2.0). */
object Glyphs {
    const val WIFI = "M12,21L23.6,7C23.15,6.66 18.67,3 12,3S0.85,6.66 0.4,7L12,21z"
    const val BLUETOOTH = "M17.71,7.71L12,2h-1v7.59L6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 11,14.41V22h1l5.71,-5.71 -4.3,-4.29 4.3,-4.29zM13,5.83l1.88,1.88L13,9.59V5.83zM14.88,16.29L13,18.17v-3.76l1.88,1.88z"
    const val DATA = "M16,17.01V10h-2v7.01h-3L15,21l4,-3.99h-3zM9,3L5,6.99h3V14h2V6.99h3L9,3z"
    const val AIRPLANE = "M21,16v-2l-8,-5V3.5C13,2.67 12.33,2 11.5,2S10,2.67 10,3.5V9l-8,5v2l8,-2.5V19l-2,1.5V22l3.5,-1 3.5,1v-1.5L13,19v-5.5l8,2.5z"
    const val TORCH = "M6,2h12v5l-3,4v11H9V11L6,7V2zM8,4v2h8V4H8z"
    const val MOON = "M12,3a9,9 0,1 0,9 9c0,-0.46 -0.04,-0.92 -0.1,-1.36a5.389,5.389 0,0 1,-4.4 2.26a5.403,5.403 0,0 1,-3.14 -9.8c-0.44,-0.06 -0.9,-0.1 -1.36,-0.1z"
    const val ROTATE = "M12,4V1L8,5l4,4V6c3.31,0 6,2.69 6,6c0,1.01 -0.25,1.97 -0.7,2.8l1.46,1.46C19.54,15.03 20,13.57 20,12c0,-4.42 -3.58,-8 -8,-8zM12,18c-3.31,0 -6,-2.69 -6,-6c0,-1.01 0.25,-1.97 0.7,-2.8L5.24,7.74C4.46,8.97 4,10.43 4,12c0,4.42 3.58,8 8,8v3l4,-4 -4,-4v3z"
    const val LOCATION = "M12,2C8.13,2 5,5.13 5,9c0,5.25 7,13 7,13s7,-7.75 7,-13c0,-3.87 -3.13,-7 -7,-7zM12,11.5c-1.38,0 -2.5,-1.12 -2.5,-2.5s1.12,-2.5 2.5,-2.5 2.5,1.12 2.5,2.5 -1.12,2.5 -2.5,2.5z"
    const val SUN = "M12,7a5,5 0,1 0,0 10a5,5 0,1 0,0 -10zM11,1h2v3h-2zM11,20h2v3h-2zM1,11h3v2H1zM20,11h3v2h-3z"
    const val VOLUME = "M3,9v6h4l5,5V4L7,9H3zM16.5,12c0,-1.77 -1.02,-3.29 -2.5,-4.03v8.05c1.48,-0.73 2.5,-2.25 2.5,-4.02z"
    const val PLAY = "M8,5v14l11,-7z"
    const val PAUSE = "M6,19h4V5H6v14zM14,5v14h4V5h-4z"
    const val PREV = "M6,6h2v12H6zM9.5,12l8.5,6V6z"
    const val NEXT = "M6,18l8.5,-6L6,6v12zM16,6v12h2V6h-2z"

    private val cache = HashMap<String, Path>()
    private val matrix = Matrix()
    private val tmp = Path()

    /** Draws [data] centred at ([cx], [cy]) with the given [size] in pixels. */
    fun draw(canvas: Canvas, data: String, cx: Float, cy: Float, size: Float, paint: Paint) {
        val path = cache.getOrPut(data) { PathParser.createPathFromPathData(data) }
        val s = size / 24f
        matrix.reset()
        matrix.setScale(s, s)
        matrix.postTranslate(cx - size / 2f, cy - size / 2f)
        tmp.reset()
        path.transform(matrix, tmp)
        canvas.drawPath(tmp, paint)
    }
}
