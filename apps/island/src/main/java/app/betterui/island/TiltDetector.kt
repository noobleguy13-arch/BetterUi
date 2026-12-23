/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Tells from gravity whether the phone stands on its side, propped up and still (true), or is
 * upright, flat or being handled (false). It takes a moment of stillness to say yes and a clear
 * change to say no, so a nudge on the table doesn't flip it.
 */
class TiltDetector {
    var propped = false
        private set
    private var yes = 0
    private var no = 0
    private var lx = 0f
    private var ly = 0f
    private var lz = 0f

    /** Feeds one gravity sample (about five a second). Returns true when [propped] changed. */
    fun add(x: Float, y: Float, z: Float): Boolean {
        val g = sqrt(x * x + y * y + z * z).coerceAtLeast(0.1f)
        val still = abs(x - lx) + abs(y - ly) + abs(z - lz) < 0.9f
        lx = x; ly = y; lz = z
        val side = abs(x) / g
        val flat = abs(z) / g
        if (!propped) {
            yes = if (still && side > 0.64f && flat < 0.77f && abs(y) / g < 0.35f) yes + 1 else 0
            if (yes >= 8) {
                propped = true
                no = 0
                return true
            }
        } else {
            no = if (side < 0.5f) no + 1 else 0
            if (no >= 4) {
                propped = false
                yes = 0
                return true
            }
        }
        return false
    }

    fun reset() {
        propped = false
        yes = 0
        no = 0
    }
}
