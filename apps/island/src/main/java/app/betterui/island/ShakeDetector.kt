/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

/**
 * Recognises a double chop in the phone's own acceleration (gravity removed, m/s^2).
 *
 * One chop is a hard push and a hard stop: two peaks in opposite directions. Two quick chops are
 * four alternating peaks within [WINDOW_MS]. A bump or a drop gives one or two, steps are too
 * soft and too slow, so asking for the alternation keeps those out better than plain strength.
 */
class ShakeDetector(var threshold: Float = 18f) {
    private val times = LongArray(PEAKS)
    private var count = 0
    private var dx = 0f
    private var dy = 0f
    private var dz = 0f
    private var quietUntil = Long.MIN_VALUE

    /** Feeds one sample; true when it completes a double chop. */
    fun add(x: Float, y: Float, z: Float, ms: Long): Boolean {
        if (ms < quietUntil) return false
        val m = kotlin.math.sqrt(x * x + y * y + z * z)
        if (m < threshold) return false
        if (count > 0 && ms - times[count - 1] > GAP_MS) count = 0
        // Opposite to the last peak (more than about 115 degrees apart), or it is the same push.
        if (count > 0 && (x * dx + y * dy + z * dz) / m > -0.42f) return false
        if (count == PEAKS) shift()
        times[count++] = ms
        dx = x / m
        dy = y / m
        dz = z / m
        if (count < PEAKS || ms - times[0] > WINDOW_MS) return false
        count = 0
        quietUntil = ms + QUIET_MS
        return true
    }

    /** Another gesture was just recognised: ignore the tail of that movement. */
    fun hush(ms: Long) {
        count = 0
        quietUntil = ms + QUIET_MS
    }

    fun reset() {
        count = 0
    }

    private fun shift() {
        for (i in 1 until PEAKS) times[i - 1] = times[i]
        count = PEAKS - 1
    }

    companion object {
        private const val PEAKS = 4
        private const val GAP_MS = 350L
        private const val WINDOW_MS = 900L
        /** After a hit, the tail of the same shake must not switch it straight back. */
        private const val QUIET_MS = 1200L

        /** 0 (hard shake) to 100 (light shake); 50 is 18 m/s^2, a bit under 2 g. */
        fun thresholdFor(sensitivity: Int): Float = 26f - 16f * sensitivity.coerceIn(0, 100) / 100f
    }
}
