/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.Context
import android.content.SharedPreferences
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator

/** Listens for chops and flicks. The service acts on them; the settings page only shows them. */
class ShakeSense(private val context: Context, private val onHit: (Gesture) -> Unit) {
    enum class Gesture { CHOP, FLICK }

    private val sensors = context.getSystemService(SensorManager::class.java)
    private val prefs = Prefs.get(context)
    private val handler = Handler(Looper.getMainLooper())
    private val chop = ShakeDetector()
    private val flick = FlickDetector()
    private var active = emptyList<Sensor>()

    // Low-passed gravity, for phones where only the raw accelerometer can be used.
    private val gravity = FloatArray(3)
    private var gravityReady = false

    private val listener = object : SensorEventListener {
        override fun onAccuracyChanged(s: Sensor, accuracy: Int) = Unit
        override fun onSensorChanged(e: SensorEvent) {
            val ms = e.timestamp / 1_000_000L
            var x = e.values[0]
            var y = e.values[1]
            var z = e.values[2]
            if (e.sensor.type == Sensor.TYPE_GYROSCOPE) {
                if (flick.add(x, y, z, ms)) {
                    chop.hush(ms)
                    onHit(Gesture.FLICK)
                }
                return
            }
            if (e.sensor.type == Sensor.TYPE_ACCELEROMETER) {
                if (!gravityReady) {
                    gravity[0] = x; gravity[1] = y; gravity[2] = z
                    gravityReady = true
                }
                for (i in 0..2) gravity[i] += (e.values[i] - gravity[i]) * 0.04f
                x -= gravity[0]; y -= gravity[1]; z -= gravity[2]
            }
            if (chop.add(x, y, z, ms) && !flick.busy(ms)) {
                flick.hush(ms)
                onHit(Gesture.CHOP)
            }
        }
    }

    // The sliders sit on the same page as the moves, so they count while you try them.
    private val tuner = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> tune() }

    private fun tune() {
        chop.threshold = ShakeDetector.thresholdFor(sensitivity(prefs, Prefs.SHAKE_CHOP_SENSITIVITY))
        flick.threshold = FlickDetector.thresholdFor(sensitivity(prefs, Prefs.SHAKE_FLICK_SENSITIVITY))
    }

    /**
     * Starts, stops or retunes. With [asleep] it uses sensors that wake the processor; returns
     * false when one of them doesn't exist, and the caller has to keep the phone awake itself.
     */
    fun listen(chops: Boolean, flicks: Boolean, asleep: Boolean = false): Boolean {
        tune()
        prefs.registerOnSharedPreferenceChangeListener(tuner)
        var wakes = true
        val want = buildList {
            if (chops) {
                val w = if (asleep) sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true) else null
                if (w == null) wakes = false
                (w ?: sensors.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER))?.let { add(it) }
            }
            if (flicks) {
                val w = if (asleep) sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE, true) else null
                if (w == null) wakes = false
                (w ?: sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE))?.let { add(it) }
            }
        }
        if (want != active) {
            sensors.unregisterListener(listener)
            chop.reset()
            flick.reset()
            gravityReady = false
            active = want.filter { sensors.registerListener(listener, it, SAMPLE_US, handler) }
        }
        return wakes || active.isEmpty()
    }

    fun stop() {
        prefs.unregisterOnSharedPreferenceChangeListener(tuner)
        sensors.unregisterListener(listener)
        active = emptyList()
    }

    companion object {
        /** 50 samples a second: a chop's peaks last about 60 ms. */
        private const val SAMPLE_US = 20_000
        private const val LONG_MS = 400L
        private const val SHORT_MS = 110L

        /** Each move has its own; until it is set, the one they shared before. */
        fun sensitivity(p: SharedPreferences, key: String) = p.getInt(key, p.getInt(Prefs.SHAKE_SENSITIVITY, 50))

        fun hasGyro(context: Context) =
            context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null

        private var buzzUntil = 0L

        /** A shake's vibration is playing: small ticks of our own would cut it off. */
        val buzzing get() = SystemClock.uptimeMillis() < buzzUntil

        /** One long buzz when something turned on or opened, a short one when it turned off or closed. */
        fun buzz(context: Context, on: Boolean = true) {
            if (!Prefs.get(context).getBoolean(Prefs.SHAKE_BUZZ, true)) return
            val v = context.getSystemService(Vibrator::class.java) ?: return
            val ms = if (on) LONG_MS else SHORT_MS
            val e = VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
            buzzUntil = SystemClock.uptimeMillis() + ms
            // As an alarm: the only kind that also plays with the screen off, in battery saver and
            // from the background, and that a tick from another app doesn't replace. The user asked
            // for this one and has a switch for it.
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    v.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(e, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
                }
            }
        }
    }
}
