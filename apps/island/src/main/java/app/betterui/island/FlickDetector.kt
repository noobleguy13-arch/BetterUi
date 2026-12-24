/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import kotlin.math.abs

/**
 * Recognises two quick wrist flicks: the phone twisted around its long side and back, twice, from
 * the gyroscope (rad/s). That is three fast turns in alternating directions; the last way back is
 * often lazy, so it isn't asked for. Picking up or turning the phone is slower or around another axis.
 */
class FlickDetector(var threshold: Float = 7f) {
    private var count = 0
    private var sign = 0
    private var first = 0L
    private var last = 0L
    private var quietUntil = Long.MIN_VALUE

    /** Feeds one sample; true when it completes the second flick. */
    fun add(x: Float, y: Float, z: Float, ms: Long): Boolean {
        if (ms < quietUntil) return false
        if (abs(y) < threshold || abs(y) < 1.3f * maxOf(abs(x), abs(z))) return false
        if (count > 0 && (ms - last > GAP_MS || ms - first > WINDOW_MS)) count = 0
        val s = if (y > 0) 1 else -1
        if (count > 0 && s == sign) {
            last = ms
            return false
        }
        if (count == 0) first = ms
        count++
        sign = s
        last = ms
        if (count < TURNS) return false
        hush(ms)
        return true
    }

    /** A flick is under way: its jolts must not pass for a chop. */
    fun busy(ms: Long) = ms < quietUntil || (count >= 2 && ms - last < GAP_MS)

    fun hush(ms: Long) {
        count = 0
        quietUntil = ms + QUIET_MS
    }

    fun reset() {
        count = 0
    }

    companion object {
        private const val TURNS = 3
        private const val GAP_MS = 350L
        private const val WINDOW_MS = 1000L
        private const val QUIET_MS = 1200L

        /** 0 (hard flick) to 100 (light flick); 50 is 7 rad/s, about 400 degrees a second. */
        fun thresholdFor(sensitivity: Int): Float = 10f - 6f * sensitivity.coerceIn(0, 100) / 100f
    }
}
