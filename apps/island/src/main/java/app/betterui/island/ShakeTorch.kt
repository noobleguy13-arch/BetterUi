/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.Build

/**
 * Shake for flashlight: two quick chops switch the torch, with its fade. The motion sensor only
 * runs while the feature is on, and with the screen off only if the user asked for that too.
 */
class ShakeTorch(private val service: IslandAccessibilityService) {
    private val sensors = service.getSystemService(SensorManager::class.java)
    private val power = service.getSystemService(PowerManager::class.java)
    private val prefs = Prefs.get(service)
    private val handler = Handler(Looper.getMainLooper())
    private val detector = ShakeDetector()
    private var active: Sensor? = null
    private var wake: PowerManager.WakeLock? = null

    // Low-passed gravity, for phones where only the raw accelerometer can be used.
    private val gravity = FloatArray(3)
    private var gravityReady = false

    private val listener = object : SensorEventListener {
        override fun onAccuracyChanged(s: Sensor, accuracy: Int) = Unit
        override fun onSensorChanged(e: SensorEvent) {
            var x = e.values[0]
            var y = e.values[1]
            var z = e.values[2]
            if (e.sensor.type == Sensor.TYPE_ACCELEROMETER) {
                if (!gravityReady) {
                    gravity[0] = x; gravity[1] = y; gravity[2] = z
                    gravityReady = true
                }
                for (i in 0..2) gravity[i] += (e.values[i] - gravity[i]) * 0.04f
                x -= gravity[0]; y -= gravity[1]; z -= gravity[2]
            }
            if (detector.add(x, y, z, e.timestamp / 1_000_000L)) onShake()
        }
    }

    /** Starts, stops or retunes the sensor for the settings and the screen as they are now. */
    fun refresh() {
        val on = Prefs.master(prefs) && prefs.getBoolean(Prefs.SHAKE_TORCH, false)
        val screenOn = power.isInteractive
        val offToo = prefs.getBoolean(Prefs.SHAKE_SCREEN_OFF, false)
        detector.threshold = ShakeDetector.thresholdFor(prefs.getInt(Prefs.SHAKE_SENSITIVITY, 50))
        if (!on || (!screenOn && !offToo)) {
            stop()
            return
        }
        // With the screen off the processor sleeps and an ordinary sensor goes quiet. A wake-up
        // sensor delivers anyway; without one, a wake lock keeps the ordinary one going.
        val wakeUp = if (screenOn) null else sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true)
        val want = wakeUp
            ?: sensors.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            ?: return
        hold(!screenOn && wakeUp == null)
        if (want == active) return
        sensors.unregisterListener(listener)
        detector.reset()
        gravityReady = false
        active = if (sensors.registerListener(listener, want, SAMPLE_US, handler)) want else null
        if (active == null) hold(false)
    }

    fun stop() {
        sensors.unregisterListener(listener)
        active = null
        handler.removeCallbacks(giveUp)
        endPocketCheck()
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

    private fun onShake() {
        val light = service.flashlight ?: return
        // Turning off always works. Turning on with the screen off first makes sure the phone
        // isn't in a pocket, where the light would burn unseen.
        if (light.isOn || power.isInteractive) fire() else pocketCheck()
    }

    private fun fire() {
        CoreLog.guard(service, "shake torch") {
            service.flashlight?.toggle()
            buzz()
        }
    }

    private var pocket: SensorEventListener? = null
    private val giveUp = Runnable {
        // No answer from the proximity sensor: don't refuse the light over it.
        endPocketCheck()
        fire()
    }

    private fun pocketCheck() {
        if (pocket != null) return
        val prox = sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY) ?: return fire()
        val l = object : SensorEventListener {
            override fun onAccuracyChanged(s: Sensor, accuracy: Int) = Unit
            override fun onSensorChanged(e: SensorEvent) {
                if (pocket !== this) return
                handler.removeCallbacks(giveUp)
                endPocketCheck()
                val near = e.values[0] < minOf(prox.maximumRange, 5f)
                if (!near) fire()
            }
        }
        pocket = l
        handler.postDelayed(giveUp, 400L)
        sensors.registerListener(l, prox, SensorManager.SENSOR_DELAY_FASTEST, handler)
    }

    private fun endPocketCheck() {
        pocket?.let { sensors.unregisterListener(it) }
        pocket = null
    }

    private fun buzz() {
        val v = service.getSystemService(Vibrator::class.java) ?: return
        val e = VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                v.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_HARDWARE_FEEDBACK))
            } else v.vibrate(e)
        }
    }

    private companion object {
        /** 50 samples a second: a chop's peaks last about 60 ms. */
        const val SAMPLE_US = 20_000
    }
}
