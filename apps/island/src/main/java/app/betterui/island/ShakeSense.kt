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
import android.os.Build
import android.os.Handler
import android.os.Looper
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

    /**
     * Starts, stops or retunes. With [asleep] it uses sensors that wake the processor; returns
     * false when one of them doesn't exist, and the caller has to keep the phone awake itself.
     */
    fun listen(chops: Boolean, flicks: Boolean, asleep: Boolean = false): Boolean {
        val s = prefs.getInt(Prefs.SHAKE_SENSITIVITY, 50)
        chop.threshold = ShakeDetector.thresholdFor(s)
        flick.threshold = FlickDetector.thresholdFor(s)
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
        sensors.unregisterListener(listener)
        active = emptyList()
    }

    companion object {
        /** 50 samples a second: a chop's peaks last about 60 ms. */
        private const val SAMPLE_US = 20_000
        private const val BUZZ_MS = 400L

        fun hasGyro(context: Context) =
            context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null

        /** One long buzz, clearly not a notification or a key press: the gesture worked. */
        fun buzz(context: Context) {
            if (!Prefs.get(context).getBoolean(Prefs.SHAKE_BUZZ, true)) return
            val v = context.getSystemService(Vibrator::class.java) ?: return
            val e = VibrationEffect.createOneShot(BUZZ_MS, VibrationEffect.DEFAULT_AMPLITUDE)
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    v.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ACCESSIBILITY))
                } else v.vibrate(e)
            }
        }
    }
}
