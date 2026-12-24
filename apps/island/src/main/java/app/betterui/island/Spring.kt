/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A damped spring stepped by the frame loop. Low damping ratios give the "jiggly" overshoot.
 * [epsilon] is the rest threshold in the value's own units.
 */
class Spring(
    var value: Float,
    var stiffness: Float = 420f,
    var dampingRatio: Float = 0.55f,
    private val epsilon: Float = 0.5f,
) {
    var target: Float = value
    var velocity: Float = 0f

    val isAtRest: Boolean get() = value == target && velocity == 0f

    /** Sets the feel as [Motion] describes it; keeps the current value and speed. */
    fun tune(response: Float, bounce: Float) {
        stiffness = Motion.stiffness(response)
        dampingRatio = Motion.dampingRatio(bounce)
    }

    fun snapTo(v: Float) {
        value = v
        target = v
        velocity = 0f
    }

    /** Advances by [dt] seconds. Returns true while the spring is still moving. */
    fun step(dt: Float): Boolean {
        if (isAtRest) return false
        val damping = 2f * dampingRatio * sqrt(stiffness)
        var left = dt
        while (left > 0f) {
            val h = min(left, 1f / 240f)
            val accel = -stiffness * (value - target) - damping * velocity
            velocity += accel * h
            value += velocity * h
            left -= h
        }
        if (abs(value - target) < epsilon && abs(velocity) < epsilon * 10f) {
            value = target
            velocity = 0f
            return false
        }
        return true
    }
}
