/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler

/** Asks the proximity sensor once whether something covers the phone (a pocket, a bag). */
class PocketCheck(private val sensors: SensorManager, private val handler: Handler) {
    private var running: SensorEventListener? = null
    private var giveUp: Runnable? = null

    /** Runs [clear] unless the phone is covered. No sensor, or no answer in time, counts as clear. */
    fun ifClear(clear: () -> Unit) {
        if (running != null) return
        val prox = sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY) ?: return clear()
        val l = object : SensorEventListener {
            override fun onAccuracyChanged(s: Sensor, accuracy: Int) = Unit
            override fun onSensorChanged(e: SensorEvent) {
                if (running !== this) return
                cancel()
                if (e.values[0] >= minOf(prox.maximumRange, 5f)) clear()
            }
        }
        running = l
        giveUp = Runnable {
            cancel()
            clear()
        }.also { handler.postDelayed(it, 400L) }
        sensors.registerListener(l, prox, SensorManager.SENSOR_DELAY_FASTEST, handler)
    }

    fun cancel() {
        giveUp?.let { handler.removeCallbacks(it) }
        giveUp = null
        running?.let { sensors.unregisterListener(it) }
        running = null
    }
}
