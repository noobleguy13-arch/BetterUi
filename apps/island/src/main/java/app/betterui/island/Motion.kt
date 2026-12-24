/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.animation.ValueAnimator
import android.view.MotionEvent
import android.view.View
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.util.WeakHashMap

/**
 * One motion language for the island and the app.
 *
 * A spring is described the way designers talk about it: [response] is how long it feels (seconds),
 * [bounce] how much it overshoots (0 none, 0.15 brisk, 0.3 clearly bouncy; past 0.4 it looks
 * exaggerated on interface elements). Taps and automatic changes stay at 0-0.3; only motion that
 * a finger threw gets more, because then the overshoot is the finger's own momentum.
 *
 * Every animation starts from where things are now, at the speed they are moving now, so anything
 * can be interrupted or reversed half way without a jump.
 */
object Motion {
    fun stiffness(response: Float): Float {
        val w = (2.0 * Math.PI / response.coerceAtLeast(0.05f)).toFloat()
        return w * w
    }

    fun dampingRatio(bounce: Float): Float = (1f - bounce).coerceIn(0.1f, 1f)

    private val running = WeakHashMap<View, HashMap<DynamicAnimation.ViewProperty, SpringAnimation>>()

    /** Springs [prop] of [v] to [to], carrying on from its current value and speed. */
    fun spring(
        v: View,
        prop: DynamicAnimation.ViewProperty,
        to: Float,
        response: Float = 0.4f,
        bounce: Float = 0f,
        onEnd: (() -> Unit)? = null,
    ) {
        // "Remove animations" in the phone's accessibility settings.
        if (!ValueAnimator.areAnimatorsEnabled()) {
            stop(v, prop)
            prop.setValue(v, to)
            onEnd?.invoke()
            return
        }
        val a = running.getOrPut(v) { HashMap() }.getOrPut(prop) { SpringAnimation(v, prop) }
        val force = a.spring ?: SpringForce().also { a.spring = it }
        force.stiffness = stiffness(response)
        force.dampingRatio = dampingRatio(bounce)
        if (onEnd != null) {
            lateinit var l: DynamicAnimation.OnAnimationEndListener
            l = DynamicAnimation.OnAnimationEndListener { _, canceled, _, _ ->
                a.removeEndListener(l)
                if (!canceled) onEnd()
            }
            a.addEndListener(l)
        }
        a.animateToFinalPosition(to)
    }

    private fun stop(v: View, prop: DynamicAnimation.ViewProperty) {
        running[v]?.get(prop)?.cancel()
    }

    /** Fades and slides the view up into place, [index] places into a cascade. */
    fun rise(v: View, index: Int, distance: Float) {
        v.alpha = 0f
        v.translationY = distance
        // Only what fits on a screen cascades: on a long page the last cards used to arrive late.
        v.postDelayed({
            spring(v, DynamicAnimation.ALPHA, 1f, 0.35f)
            spring(v, DynamicAnimation.TRANSLATION_Y, 0f, 0.5f, 0.12f)
        }, 22L * index.coerceAtMost(9))
    }
}

/**
 * Dips a view under the finger and springs it back. Only listens; clicks and ripples stay the
 * view's own. A finger that starts scrolling cancels it.
 */
class PressSpring : View.OnTouchListener {
    private var v: View? = null
    // The same short wait the platform uses inside a list, so scrolling past doesn't dip every row.
    private val press = Runnable { v?.let { to(it, 0.97f, 0.2f, 0f) } }

    private fun to(v: View, s: Float, response: Float, bounce: Float) {
        Motion.spring(v, DynamicAnimation.SCALE_X, s, response, bounce)
        Motion.spring(v, DynamicAnimation.SCALE_Y, s, response, bounce)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                this.v = v
                v.postDelayed(press, 50L)
            }
            MotionEvent.ACTION_UP -> {
                // A quick tap: dip now, then let go.
                if (v.handler?.hasCallbacks(press) == true) {
                    v.removeCallbacks(press)
                    press.run()
                    v.postDelayed({ to(v, 1f, 0.38f, 0.3f) }, 70L)
                } else {
                    to(v, 1f, 0.38f, 0.3f)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                v.removeCallbacks(press)
                to(v, 1f, 0.38f, 0f)
            }
        }
        return false
    }
}
