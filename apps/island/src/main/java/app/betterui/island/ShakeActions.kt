/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

/**
 * Shake actions: two quick chops, or two quick wrist flicks, each run what the user chose (the
 * torch unless changed). The sensors only run while one is on, and with the screen off only if the
 * user asked for that too; then only the torch works, everything else needs the screen.
 */
class ShakeActions(private val service: IslandAccessibilityService) {
    private val power = service.getSystemService(PowerManager::class.java)
    private val prefs = Prefs.get(service)
    private val handler = Handler(Looper.getMainLooper())
    private val pocket = PocketCheck(service.getSystemService(SensorManager::class.java), handler)
    private val sense = ShakeSense(service) { onHit(it) }
    private var wake: PowerManager.WakeLock? = null

    /** Starts, stops or retunes the sensors for the settings and the screen as they are now. */
    fun refresh() {
        val screenOn = power.isInteractive
        val run = Prefs.master(prefs) && (screenOn || prefs.getBoolean(Prefs.SHAKE_SCREEN_OFF, false))
        fun on(key: String, action: String) = run && prefs.getBoolean(key, false) && (screenOn || Actions.get(service, action) == Actions.TORCH)
        val chops = on(Prefs.SHAKE_TORCH, Prefs.SHAKE_CHOP_ACTION)
        val flicks = on(Prefs.SHAKE_FLICK, Prefs.SHAKE_FLICK_ACTION)
        if (!chops && !flicks) {
            stop()
            return
        }
        val wakes = sense.listen(chops, flicks, asleep = !screenOn)
        hold(!screenOn && !wakes)
    }

    fun stop() {
        sense.stop()
        pocket.cancel()
        hold(false)
    }

    @android.annotation.SuppressLint("WakelockTimeout")
    private fun hold(on: Boolean) {
        if (on) {
            if (wake == null) {
                wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BetterUI:shake").apply { setReferenceCounted(false) }
            }
            wake?.acquire()
        } else {
            wake?.let { if (it.isHeld) it.release() }
        }
    }

    private fun onHit(g: ShakeSense.Gesture) {
        val key = if (g == ShakeSense.Gesture.CHOP) Prefs.SHAKE_CHOP_ACTION else Prefs.SHAKE_FLICK_ACTION
        // Turning the torch off always works. Turning it on with the screen off first makes sure
        // the phone isn't in a pocket, where the light would burn unseen.
        if (power.isInteractive || service.flashlight?.isOn == true) fire(key) else pocket.ifClear { fire(key) }
    }

    private fun fire(key: String) = CoreLog.guard(service, "shake action") {
        when (Actions.run(service, key, service.media, again = true)) {
            Actions.Result.ON -> ShakeSense.buzz(service, on = true)
            Actions.Result.OFF -> ShakeSense.buzz(service, on = false)
            else -> Unit
        }
    }
}
