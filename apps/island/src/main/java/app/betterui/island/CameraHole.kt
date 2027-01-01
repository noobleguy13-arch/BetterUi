/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.SharedPreferences
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Region
import android.os.Build
import android.view.WindowMetrics
import kotlin.math.max
import kotlin.math.min

/**
 * The front camera's opening in the screen: a round hole, or a U that hangs from the top edge (also
 * called a teardrop or waterdrop notch). Its circle is where the lens is; for a U, that is the
 * round end at the bottom, not the middle of the whole cutout.
 */
class CameraHole(val x: Float, val y: Float, val r: Float, val u: Boolean) {
    companion object {
        /** The cutout at the top of this screen, or null without one. */
        fun of(metrics: WindowMetrics, prefs: SharedPreferences): CameraHole? {
            val cutout = metrics.windowInsets.displayCutout ?: return null
            val rect = cutout.boundingRectTop.takeIf { !it.isEmpty } ?: return null
            val path = if (Build.VERSION.SDK_INT >= 31) cutout.cutoutPath else null
            return find(RectF(rect), path, prefs.getString(Prefs.PUNCH_SHAPE, Prefs.SHAPE_AUTO) ?: Prefs.SHAPE_AUTO)
        }

        /**
         * [box] is the area Android keeps clear, [path] the exact outline where the phone gives one.
         * Many phones with a round hole report a box, or even a rectangle as the outline, that
         * reaches up to the edge. So only an outline that is round at the bottom counts as a U by
         * itself; anything else stays a round hole unless the user says otherwise.
         */
        fun find(box: RectF, path: Path?, shape: String): CameraHole {
            val round = CameraHole(box.centerX(), box.centerY(), min(box.width(), box.height()) / 2f, false)
            if (shape == Prefs.SHAPE_ROUND) return round
            lens(box, path)?.let { return it }
            if (shape != Prefs.SHAPE_U) return round
            // No outline to go by: the lens fills the lower end of the box.
            return CameraHole(box.centerX(), box.bottom - round.r, round.r, true)
        }

        /** The round end of a U-shaped outline inside [box]; null when it isn't one. */
        private fun lens(box: RectF, path: Path?): CameraHole? {
            if (path == null || path.isEmpty) return null
            val around = android.graphics.Rect()
            box.roundOut(around)
            val area = Region()
            if (!area.setPath(path, Region(around))) return null
            val b = area.bounds
            // It has to hang from the edge of the screen.
            if (b.top > 1 || b.height() < 8) return null

            /** Left and right end of the outline in row [y]; empty when nothing of it is there. */
            val row = Region()
            fun span(y: Int): android.graphics.Rect {
                row.set(b.left, y, b.right, y + 1)
                row.op(area, Region.Op.INTERSECT)
                return row.bounds
            }
            // Going up from the bottom, the row through the middle of a round end is as wide as
            // twice the way up. A wide notch or a rectangle never gets there, or has no curve.
            val last = b.bottom - 1
            for (up in 3..b.height()) {
                val s = span(b.bottom - up)
                if (s.isEmpty) return null
                if (s.width() > 2 * up) continue
                val low = span(last)
                if (low.width() > s.width() * 0.6f) return null
                return CameraHole(s.exactCenterX(), b.bottom - s.width() / 2f, s.width() / 2f, true)
            }
            return null
        }

        /**
         * The neck that ties a hole of half-width [half] around ([x], [y]) to the screen's top edge
         * at [top], with the two soft curves such a cutout has where it meets the edge.
         */
        fun neck(out: Path, x: Float, y: Float, half: Float, top: Float = 0f) {
            out.rewind()
            if (y <= top) return
            val f = min(half * 0.5f, max(0f, y - top) * 0.7f)
            out.moveTo(x - half - f, top - 1f)
            out.lineTo(x - half - f, top)
            out.cubicTo(x - half - f * 0.35f, top, x - half, top + f * 0.35f, x - half, top + f)
            out.lineTo(x - half, y)
            out.lineTo(x + half, y)
            out.lineTo(x + half, top + f)
            out.cubicTo(x + half, top + f * 0.35f, x + half + f * 0.35f, top, x + half + f, top)
            out.lineTo(x + half + f, top - 1f)
            out.close()
        }
    }
}
