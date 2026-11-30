/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.graphics.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * The "gooey" bridge between two circles, so blobs look like liquid drops that merge and pinch
 * off (the classic metaball connector, as in paper.js' metaball example). Plain black fill, no
 * shaders: draw both circles, then this path.
 */
object Metaball {

    /**
     * Writes the bridge between circle 1 and circle 2 into [out] (replacing its contents).
     * @param v how far the bridge spreads along the circles (0.5 is a soft neck)
     * @param maxDistance beyond this centre distance the drop has separated: no bridge
     * @return false when there is no bridge to draw
     */
    fun bridge(
        out: Path,
        x1: Float, y1: Float, r1: Float,
        x2: Float, y2: Float, r2: Float,
        maxDistance: Float,
        v: Float = 0.5f,
        handleSize: Float = 2.4f,
    ): Boolean {
        out.reset()
        if (r1 <= 0.5f || r2 <= 0.5f) return false
        val d = hypot(x2 - x1, y2 - y1)
        if (d > maxDistance || d <= abs(r1 - r2)) return false

        val u1: Float
        val u2: Float
        if (d < r1 + r2) {
            u1 = acos(((r1 * r1 + d * d - r2 * r2) / (2 * r1 * d)).coerceIn(-1f, 1f))
            u2 = acos(((r2 * r2 + d * d - r1 * r1) / (2 * r2 * d)).coerceIn(-1f, 1f))
        } else {
            u1 = 0f
            u2 = 0f
        }
        val pi = PI.toFloat()
        val angleBetween = atan2(y2 - y1, x2 - x1)
        val maxSpread = acos(((r1 - r2) / d).coerceIn(-1f, 1f))

        val a1a = angleBetween + u1 + (maxSpread - u1) * v
        val a1b = angleBetween - u1 - (maxSpread - u1) * v
        val a2a = angleBetween + pi - u2 - (pi - u2 - maxSpread) * v
        val a2b = angleBetween - pi + u2 + (pi - u2 - maxSpread) * v

        val p1ax = x1 + cos(a1a) * r1; val p1ay = y1 + sin(a1a) * r1
        val p1bx = x1 + cos(a1b) * r1; val p1by = y1 + sin(a1b) * r1
        val p2ax = x2 + cos(a2a) * r2; val p2ay = y2 + sin(a2a) * r2
        val p2bx = x2 + cos(a2b) * r2; val p2by = y2 + sin(a2b) * r2

        val totalRadius = r1 + r2
        var d2 = min(v * handleSize, hypot(p2ax - p1ax, p2ay - p1ay) / totalRadius)
        d2 *= min(1f, d * 2f / totalRadius)
        val r1h = r1 * d2
        val r2h = r2 * d2
        val hp = pi / 2f

        out.moveTo(p1ax, p1ay)
        out.cubicTo(
            p1ax + cos(a1a - hp) * r1h, p1ay + sin(a1a - hp) * r1h,
            p2ax + cos(a2a + hp) * r2h, p2ay + sin(a2a + hp) * r2h,
            p2ax, p2ay,
        )
        out.lineTo(p2bx, p2by)
        out.cubicTo(
            p2bx + cos(a2b - hp) * r2h, p2by + sin(a2b - hp) * r2h,
            p1bx + cos(a1b + hp) * r1h, p1by + sin(a1b + hp) * r1h,
            p1bx, p1by,
        )
        out.close()
        return true
    }
}
