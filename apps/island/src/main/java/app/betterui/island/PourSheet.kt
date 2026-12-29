/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.Context
import android.graphics.Bitmap
import java.io.DataInputStream
import java.nio.ByteBuffer

/**
 * How an app flows into the pill, rendered beforehand in Blender (tools/pour-render): the moving
 * sheet, the light and reflections on it, and its shadow on the home screen, frame by frame. The
 * picture on the sheet is always the live one, so nothing here knows any app.
 *
 * Positions are for a 1080 x 2340 screen with the pill at ([PILL_X], [PILL_Y]); [PourView] fits them.
 */
class PourSheet private constructor(
    val cols: Int,
    val rows: Int,
    val frames: Int,
    /** Where each row sits on the picture, 0..1. */
    val v: FloatArray,
    /** Per frame x, y of every point. */
    val points: Array<FloatArray>,
    val light: Array<Bitmap>,
    val shadow: Array<Bitmap>,
) {
    companion object {
        const val W = 1080f
        const val H = 2340f
        const val PILL_X = 540f
        const val PILL_Y = 80f

        /** Takes a moment: not on the main thread. */
        fun load(context: Context): PourSheet = DataInputStream(context.resources.openRawResource(R.raw.pour).buffered(1 shl 16)).use { d ->
            require(d.readInt() == 0x50523031) { "pour.bin" }
            val cols = d.readUnsignedByte()
            val rows = d.readUnsignedByte()
            val n = d.readUnsignedByte()
            val lw = d.readUnsignedShort()
            val lh = d.readUnsignedShort()
            val sw = d.readUnsignedShort()
            val sh = d.readUnsignedShort()
            val v = FloatArray(rows) { d.readFloat() }
            val points = Array(n) { FloatArray(cols * rows * 2) { d.readShort() / 8f } }
            fun plane(w: Int, h: Int) = ByteArray(w * h).also { d.readFully(it) }
            val white = List(n) { plane(lw, lh) }
            val cover = List(n) { plane(lw, lh) }
            val light = Array(n) { i ->
                // Premultiplied, as bitmaps keep them.
                val px = ByteArray(lw * lh * 4)
                for (k in 0 until lw * lh) {
                    px[k * 4] = white[i][k]
                    px[k * 4 + 1] = white[i][k]
                    px[k * 4 + 2] = white[i][k]
                    px[k * 4 + 3] = cover[i][k]
                }
                Bitmap.createBitmap(lw, lh, Bitmap.Config.ARGB_8888).apply {
                    copyPixelsFromBuffer(ByteBuffer.wrap(px))
                    prepareToDraw()
                }
            }
            val shadow = Array(n) {
                val a = plane(sw, sh)
                Bitmap.createBitmap(sw, sh, Bitmap.Config.ALPHA_8).apply {
                    val row = ByteArray(rowBytes * sh)
                    for (y in 0 until sh) a.copyInto(row, y * rowBytes, y * sw, (y + 1) * sw)
                    copyPixelsFromBuffer(ByteBuffer.wrap(row))
                    prepareToDraw()
                }
            }
            PourSheet(cols, rows, n, v, points, light, shadow)
        }
    }
}
