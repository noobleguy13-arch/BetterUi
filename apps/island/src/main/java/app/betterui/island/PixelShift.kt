/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import kotlin.math.PI
import kotlin.math.sin

/**
 * Where standby sits in a given minute, so no pixel stays lit in one place all night. The two
 * directions run at different speeds, so the path covers the whole square before it repeats, in
 * small steps and never with a jump. It follows the wall clock, so each time starts elsewhere.
 */
object PixelShift {
    const val RANGE = 8
    const val MAX = 12
    private const val ACROSS = 29
    private const val DOWN = 23

    /** The offset in dp at [minute], at most [range] (itself held to [MAX]) in each direction. */
    fun at(minute: Long, range: Int): Pair<Float, Float> {
        val r = range.coerceIn(0, MAX)
        fun wave(period: Int) = r * sin(2.0 * PI * (minute % period) / period).toFloat()
        return wave(ACROSS) to wave(DOWN)
    }
}
