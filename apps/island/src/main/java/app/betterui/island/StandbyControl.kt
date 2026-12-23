/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

/**
 * Decides when the standby screen ([StandbyActivity]) comes and goes.
 *
 * Standby is a dim screen that is really on, not a picture in AOD: once AOD is on, the panel keeps
 * the first frame it gets, so a clock drawn there would stop. That is also why it is meant for
 * the charger; on battery it switches itself off after a while.
 */
class StandbyControl(private val service: IslandAccessibilityService) {
    private val power = service.getSystemService(PowerManager::class.java)
    private val keyguard = service.getSystemService(KeyguardManager::class.java)
    private val audio = service.getSystemService(AudioManager::class.java)
    private val sensors = service.getSystemService(SensorManager::class.java)
    private val prefs = Prefs.get(service)
    private val handler = Handler(Looper.getMainLooper())
    private val pocket = PocketCheck(sensors, handler)
    private val tilt = TiltDetector()
    private var active: Sensor? = null
    private val wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BetterUI:standby").apply { setReferenceCounted(false) }
    private var plugged = false
    private var started = false

    /**
     * The user sent standby away with the power button (or it timed out on battery). It stays away
     * until something says otherwise: the charger, or the phone being unlocked.
     */
    private var dismissed = false

    private val mode get() = prefs.getString(Prefs.STANDBY_WHEN, Prefs.STANDBY_BOTH) ?: Prefs.STANDBY_BOTH
    private val on get() = Prefs.master(prefs) && prefs.getBoolean(Prefs.STANDBY_ON, false)
    private val needsTilt get() = mode != Prefs.STANDBY_CHARGING
    private val needsPower get() = mode != Prefs.STANDBY_TILT

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = CoreLog.guard(service, "standby") {
            when (i.action) {
                Intent.ACTION_POWER_CONNECTED -> { plugged = true; dismissed = false }
                Intent.ACTION_POWER_DISCONNECTED -> { plugged = false; dismissed = false }
                Intent.ACTION_USER_PRESENT -> dismissed = false
                Intent.ACTION_SCREEN_OFF -> if (StandbyActivity.current?.preview == false) {
                    dismissed = true
                    StandbyActivity.current?.leave()
                }
            }
            refresh()
        }
    }

    private val listener = object : SensorEventListener {
        override fun onAccuracyChanged(s: Sensor, accuracy: Int) = Unit
        override fun onSensorChanged(e: SensorEvent) {
            if (tilt.add(e.values[0], e.values[1], e.values[2])) evaluate()
        }
    }

    private val evaluateLater = Runnable { evaluate() }

    fun start() {
        plugged = service.getSystemService(BatteryManager::class.java)?.isCharging == true ||
            (service.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        service.registerReceiver(receiver, f)
        started = true
        refresh()
    }

    fun stop() {
        if (started) runCatching { service.unregisterReceiver(receiver) }
        started = false
        handler.removeCallbacksAndMessages(null)
        pocket.cancel()
        sense(false)
        if (StandbyActivity.current?.preview == false) StandbyActivity.current?.leave()
    }

    /** The phone is being used: unlocked and lit, with something other than standby on screen. */
    private fun inUse() = power.isInteractive && !keyguard.isKeyguardLocked && StandbyActivity.current == null

    /** Settings, charger or screen changed. */
    fun refresh() {
        sense(on && needsTilt && !dismissed && (!needsPower || plugged) && !inUse())
        handler.removeCallbacks(evaluateLater)
        // Give a screen that just went off a moment, so a quick re-wake isn't raced. Unplugged,
        // the processor could fall asleep inside that moment.
        if (on && !dismissed && !power.isInteractive) runCatching { wake.takeIf { !it.isHeld }?.acquire(4_000L) }
        handler.postDelayed(evaluateLater, 1_200L)
    }

    private fun sense(want: Boolean) {
        if (!want) {
            if (active != null) sensors.unregisterListener(listener)
            active = null
            tilt.reset()
            runCatching { if (wake.isHeld) wake.release() }
            return
        }
        if (active != null) return
        // A wake-up sensor delivers while the phone sleeps; without one the processor stays up.
        val wakeUp = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true)
        val s = wakeUp ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        if (sensors.registerListener(listener, s, SensorManager.SENSOR_DELAY_NORMAL, handler)) {
            active = s
            if (wakeUp == null) holdForSensor()
        }
    }

    @android.annotation.SuppressLint("WakelockTimeout")
    private fun holdForSensor() {
        runCatching { wake.acquire() }
    }

    private fun wanted() = on && !dismissed && (!needsPower || plugged) && (!needsTilt || tilt.propped)

    private fun evaluate() = CoreLog.guard(service, "standby") {
        val showing = StandbyActivity.current
        if (showing != null) {
            if (!showing.preview && !wanted()) showing.leave()
            return@guard
        }
        if (!wanted() || inUse()) return@guard
        // On the lit lock screen only the tilt counts as asking for it.
        if (power.isInteractive && !needsTilt) return@guard
        if (audio.mode != AudioManager.MODE_NORMAL) return@guard
        if (plugged) launch() else pocket.ifClear { if (wanted() && !inUse()) launch() }
    }

    private fun launch() {
        AodLog.log(service, "standby: start mode=$mode plugged=$plugged")
        runCatching {
            service.startActivity(
                Intent(service, StandbyActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
            )
        }.onFailure { AodLog.log(service, "standby: couldn't start: $it") }
    }

    /** Standby closed itself (battery timeout). */
    fun onTimedOut() {
        dismissed = true
        refresh()
    }
}
