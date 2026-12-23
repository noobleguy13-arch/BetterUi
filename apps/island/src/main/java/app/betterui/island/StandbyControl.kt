/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.view.WindowManager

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
     * The user sent standby away with the power button. It stays away until something says
     * otherwise: the phone tilted again, the charger, or an unlock.
     */
    private var dismissed = false

    /** It ran out its time on battery: only the charger or an unlock brings it back. */
    private var timedOut = false

    /** Black over everything (lock screen and AOD clock too) while standby comes up. */
    private var cover: View? = null
    private val uncoverLater = Runnable { uncover() }

    private val mode get() = prefs.getString(Prefs.STANDBY_WHEN, Prefs.STANDBY_WHEN_DEFAULT) ?: Prefs.STANDBY_WHEN_DEFAULT
    private val on get() = Prefs.master(prefs) && prefs.getBoolean(Prefs.STANDBY_ON, false)
    private val needsTilt get() = mode != Prefs.STANDBY_CHARGING
    private val needsPower get() = mode != Prefs.STANDBY_TILT

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = CoreLog.guard(service, "standby") {
            when (i.action) {
                Intent.ACTION_POWER_CONNECTED -> { plugged = true; allow() }
                Intent.ACTION_POWER_DISCONNECTED -> { plugged = false; allow() }
                Intent.ACTION_USER_PRESENT -> allow()
                Intent.ACTION_SCREEN_OFF -> StandbyActivity.current?.let {
                    // Not when it was leaving by itself: then nobody sent it away.
                    if (!it.preview && !it.leaving) dismissed = true
                    it.closeNow()
                }
            }
            refresh()
        }
    }

    private val listener = object : SensorEventListener {
        override fun onAccuracyChanged(s: Sensor, accuracy: Int) = Unit
        override fun onSensorChanged(e: SensorEvent) {
            if (!tilt.add(e.values[0], e.values[1], e.values[2])) return
            AodLog.log(service, "standby: tilted=${tilt.propped}")
            // Taken off its side: the next tilt counts again, even after the power button.
            if (!tilt.propped) dismissed = false
            evaluate()
        }
    }

    private fun allow() {
        dismissed = false
        timedOut = false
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
        uncover()
        if (StandbyActivity.current?.preview == false) StandbyActivity.current?.leave()
    }

    /** The phone is being used: unlocked and lit, with something other than standby on screen. */
    private fun inUse() = power.isInteractive && !keyguard.isKeyguardLocked && StandbyActivity.current == null

    /** Settings, charger or screen changed. */
    fun refresh() {
        sense(on && needsTilt && !timedOut && (!needsPower || plugged) && !inUse())
        handler.removeCallbacks(evaluateLater)
        // Give a screen that just went off a moment, so a quick re-wake isn't raced. Unplugged,
        // the processor could fall asleep inside that moment.
        if (on && !timedOut && !power.isInteractive) runCatching { wake.takeIf { !it.isHeld }?.acquire(4_000L) }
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
        // Readings may arrive in one-second batches, so the phone wakes once a second, not five times.
        if (sensors.registerListener(listener, s, SensorManager.SENSOR_DELAY_NORMAL, if (wakeUp != null) 1_000_000 else 0, handler)) {
            active = s
            if (wakeUp == null) holdForSensor()
        }
    }

    @android.annotation.SuppressLint("WakelockTimeout")
    private fun holdForSensor() {
        runCatching { wake.acquire() }
    }

    private fun wanted() = on && !dismissed && !timedOut && (!needsPower || plugged) && (!needsTilt || tilt.propped)

    private fun evaluate() = CoreLog.guard(service, "standby") {
        val showing = StandbyActivity.current
        if (showing != null) {
            if (!showing.preview && !wanted()) showing.leave(toAod = true)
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
        // The processor must not fall asleep between here and the screen coming on.
        if (!wake.isHeld) runCatching { wake.acquire(4_000L) }
        cover()
        runCatching {
            service.startActivity(
                Intent(service, StandbyActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
            )
        }.onFailure {
            AodLog.log(service, "standby: couldn't start: $it")
            uncover()
        }
    }

    /**
     * Hides the normal clock at once, before standby itself is ready: this window is above the lock
     * screen and AOD. Never takes touches, and goes away by itself if standby doesn't come.
     */
    private fun cover() {
        if (cover != null) return
        val wm = service.getSystemService(WindowManager::class.java)
        val v = View(service).apply { setBackgroundColor(Color.BLACK) }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE,
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            // The screen comes on already dim, not at the lock screen's brightness.
            screenBrightness = prefs.getInt(Prefs.STANDBY_BRIGHTNESS, Prefs.STANDBY_BRIGHTNESS_DEFAULT).coerceIn(1, 100) / 100f
        }
        if (runCatching { wm.addView(v, lp) }.isFailure) return
        cover = v
        handler.postDelayed(uncoverLater, 2_500L)
    }

    /** Standby is on screen (or isn't coming): takes the cover off. */
    fun uncover() {
        handler.removeCallbacks(uncoverLater)
        cover?.let { v -> runCatching { service.getSystemService(WindowManager::class.java).removeViewImmediate(v) } }
        cover = null
    }

    /** Turns the screen off, back to AOD. Only from the lock screen, so it never locks a phone in use. */
    fun sleep(): Boolean = power.isInteractive && keyguard.isKeyguardLocked &&
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)

    /** Standby closed itself (battery timeout). */
    fun onTimedOut() {
        timedOut = true
        refresh()
    }
}
