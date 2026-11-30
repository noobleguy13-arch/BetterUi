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
import kotlin.math.hypot

/**
 * BetterUi: a ColorOS-style unlock reveal, played on Home right after the phone is unlocked.
 *
 * Rootless: the keyguard's own dismissal stays stock. BetterUi listens for ACTION_USER_PRESENT
 * (sent the moment the user is in) and, if Home is what's showing, animates its own content:
 * the wallpaper settles from a slight zoom while the icons and widgets fall in from a larger
 * scale, centre first, then outward, each on a soft spring.
 */
class UnlockAnimator(private val launcher: Launcher) {

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) play()
        }
    }

    fun register() {
        ContextCompat.registerReceiver(
            launcher,
            receiver,
            IntentFilter(Intent.ACTION_USER_PRESENT),
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    fun unregister() {
        runCatching { launcher.unregisterReceiver(receiver) }
    }

    fun play() {
        val prefs = Adjust.prefs(launcher)
        if (!prefs.getBoolean(Adjust.KEY_UNLOCK_ANIM, true)) return
        if (!launcher.isStarted || !launcher.isInState(LauncherState.NORMAL)) return
        val speed = Adjust.speedFactor(prefs.getInt(Adjust.KEY_UNLOCK_SPEED, 50))

        val targets = ArrayList<View>()
        val workspace = launcher.workspace
        (workspace.getChildAt(workspace.currentPage) as? com.android.launcher3.CellLayout)
            ?.shortcutsAndWidgets?.let { c -> for (i in 0 until c.childCount) targets += c.getChildAt(i) }
        launcher.hotseat?.shortcutsAndWidgets?.let { c -> for (i in 0 until c.childCount) targets += c.getChildAt(i) }
        launcher.hotseat?.qsb?.let { targets += it }

        val dm = launcher.resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val cy = dm.heightPixels / 2f
        val loc = IntArray(2)
        for (v in targets) {
            v.getLocationOnScreen(loc)
            val vx = loc[0] + v.width / 2f
            val vy = loc[1] + v.height / 2f
            val dist = hypot(vx - cx, vy - cy)
            // Start a little larger and pushed outward, invisible.
            v.alpha = 0f
            v.scaleX = 1.22f
            v.scaleY = 1.22f
            v.translationX = (vx - cx) * 0.12f
            v.translationY = (vy - cy) * 0.12f
            val delay = ((dist / dm.density) * 0.35f / speed).toLong()
            v.postDelayed({
                v.animate().alpha(1f).setDuration((180 / speed).toLong()).start()
                for (p in listOf(DynamicAnimation.SCALE_X, DynamicAnimation.SCALE_Y)) {
                    spring(v, p, 1f, speed)
                }
                spring(v, DynamicAnimation.TRANSLATION_X, 0f, speed)
                spring(v, DynamicAnimation.TRANSLATION_Y, 0f, speed)
            }, delay)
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
}
