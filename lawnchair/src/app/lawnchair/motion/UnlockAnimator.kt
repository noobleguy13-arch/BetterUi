/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.lawnchair.motion

import android.animation.ValueAnimator
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import app.lawnchair.adjust.Adjust
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState

/**
 * BetterUi: a ColorOS-style unlock reveal, played on Home right after the phone is unlocked.
 *
 * Rootless: the keyguard's own dismissal stays stock. BetterUi listens for ACTION_USER_PRESENT
 * (sent the moment the user is in) and, if Home is what's showing, animates its own content:
 * the wallpaper settles from a slight zoom while the icons and widgets fall in from a larger
 * scale, centre first, then outward, each on a soft spring.
 */
class UnlockAnimator(private val launcher: Launcher) {

    /** When the phone was unlocked (uptime ms), until the reveal has played; 0 = nothing pending. */
    private var pendingAt = 0L

    /**
     * When BetterUI Core last said its fingerprint vortex is set for this unlock (uptime ms). The
     * vortex fades from a picture of Home into the live Home, so icons dropping in on top of that
     * looked broken: Home then stays still and lets the vortex do the unlock.
     */
    private var vortexArmedAt = 0L

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_VORTEX_ARMED) {
                vortexArmedAt = android.os.SystemClock.uptimeMillis()
                return
            }
            if (intent.action == Intent.ACTION_USER_PRESENT) {
                if (android.os.SystemClock.uptimeMillis() - vortexArmedAt < VORTEX_TRUST_MS) return
                pendingAt = android.os.SystemClock.uptimeMillis()
                tryPlay()
            }
        }
    }

    fun register() {
        ContextCompat.registerReceiver(
            launcher,
            receiver,
            IntentFilter(Intent.ACTION_USER_PRESENT).apply { addAction(ACTION_VORTEX_ARMED) },
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    fun unregister() {
        runCatching { launcher.unregisterReceiver(receiver) }
    }

    /**
     * Call from the launcher's onResume. Unlocking often lands before Home is resumed, so the
     * reveal waits for whichever comes last.
     */
    fun onResume() = tryPlay()

    private fun tryPlay() {
        if (pendingAt == 0L) return
        if (android.os.SystemClock.uptimeMillis() - pendingAt > 2500) {
            pendingAt = 0L
            return
        }
        if (!launcher.isStarted || !launcher.hasBeenResumed()) return
        pendingAt = 0L
        launcher.workspace.post { play() }
    }

    /**
     * ColorOS-style unlock: every icon, widget and the search bar is pulled down from above the
     * top of the screen and springs into its place, the top rows first.
     */
    fun play() {
        val prefs = Adjust.prefs(launcher)
        if (!prefs.getBoolean(Adjust.KEY_UNLOCK_ANIM, true)) return
        if (!launcher.isInState(LauncherState.NORMAL)) return
        val speed = Adjust.speedFactor(prefs.getInt(Adjust.KEY_UNLOCK_SPEED, 50))

        val targets = ArrayList<View>()
        val workspace = launcher.workspace
        (workspace.getChildAt(workspace.currentPage) as? com.android.launcher3.CellLayout)
            ?.shortcutsAndWidgets?.let { c -> for (i in 0 until c.childCount) targets += c.getChildAt(i) }
        launcher.hotseat?.qsb?.let { targets += it }
        launcher.hotseat?.shortcutsAndWidgets?.let { c -> for (i in 0 until c.childCount) targets += c.getChildAt(i) }

        val dm = launcher.resources.displayMetrics
        val loc = IntArray(2)
        for (v in targets) {
            v.getLocationOnScreen(loc)
            // From just above the top edge of the screen.
            val from = -(loc[1] + v.height + 24f * dm.density)
            v.translationY = from
            v.scaleX = 0.92f
            v.scaleY = 0.92f
            v.alpha = 1f
            // Top rows leave first; each row ~22ms after the one above, columns a touch apart.
            val delay = ((loc[1] / dm.density) * 0.12f + (loc[0] / dm.density) * 0.03f) / speed
            v.postDelayed({
                SpringAnimation(v, DynamicAnimation.TRANSLATION_Y, 0f).apply {
                    spring = SpringForce(0f).setDampingRatio(0.74f).setStiffness(300f * speed * speed)
                    start()
                }
                for (p in listOf(DynamicAnimation.SCALE_X, DynamicAnimation.SCALE_Y)) {
                    spring(v, p, 1f, speed)
                }
            }, delay.toLong())
        }

        // Wallpaper settles from a slight zoom (public API, Android 11+).
        if (Build.VERSION.SDK_INT >= 30) {
            val token = launcher.window?.decorView?.windowToken ?: return
            val wm = WallpaperManager.getInstance(launcher)
            ValueAnimator.ofFloat(0.6f, 0f).apply {
                duration = (520 / speed).toLong()
                interpolator = DecelerateInterpolator(1.6f)
                addUpdateListener { runCatching { wm.setWallpaperZoomOut(token, it.animatedValue as Float) } }
                start()
            }
        }
    }

    private fun spring(v: View, p: DynamicAnimation.ViewProperty, to: Float, speed: Float) {
        SpringAnimation(v, p, to).apply {
            spring = SpringForce(to).setDampingRatio(0.68f).setStiffness(260f * speed * speed)
            start()
        }
    }

    private companion object {
        /** Sent by BetterUI Core at screen on while its fingerprint vortex is the unlock effect. */
        const val ACTION_VORTEX_ARMED = "app.betterui.action.UNLOCK_VORTEX_ARMED"
        /** Sent at every screen on while locked, so an older one means the vortex is gone. */
        const val VORTEX_TRUST_MS = 10 * 60_000L
    }
}
