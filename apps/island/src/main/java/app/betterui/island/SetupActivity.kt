/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.app.Activity
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/** Walks through the permissions the island and the panel need, plus a few settings. */
class SetupActivity : Activity() {

    private lateinit var list: LinearLayout
    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (20 * dp).toInt()
            setPadding(p, (48 * dp).toInt(), p, p)
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(list)
        })
    }

    override fun onResume() {
        super.onResume()
        build()
    }

    private fun build() {
        list.removeAllViews()
        title("BetterUi Island")
        body("A music-only island around your camera cutout, and a control panel you pull down from the top-right corner. No root.")

        section("1. Allow restricted settings")
        body("Android blocks the two switches below for apps installed outside the Play Store. Open App info, tap ⋮ (top right), then \"Allow restricted settings\". Skip this if the switches below already work.")
        button("Open App info") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }

        section("2. Notification access " + check(isListenerEnabled()))
        body("Lets the island see what music is playing, and lets the panel show your notifications.")
        button("Open notification access") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        section("3. Accessibility " + check(isAccessibilityEnabled()))
        body("Lets BetterUi Island draw above the status bar. It doesn't read your screen.")
        button("Open accessibility settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        section("4. Panel extras (optional)")
        body("Brightness and auto-rotate need \"Modify system settings\". The Do not disturb tile needs DND access.")
        button("Modify system settings " + check(Settings.System.canWrite(this))) {
            startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
        }
        button("Do not disturb access " + check(getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted)) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }

        val prefs = Prefs.get(this)
        section("Island")
        toggle("Show the music island", prefs.getBoolean(Prefs.ISLAND_ENABLED, true)) {
            prefs.edit().putBoolean(Prefs.ISLAND_ENABLED, it).apply()
        }
        body("Line the black circle up with your camera hole if it's off.")
        slider("Size", 70, 140, prefs.getInt(Prefs.PUNCH_SCALE, 100)) {
            prefs.edit().putInt(Prefs.PUNCH_SCALE, it).apply()
        }
        slider("Up / down", -30, 30, prefs.getInt(Prefs.PUNCH_OFFSET_Y, 0)) {
            prefs.edit().putInt(Prefs.PUNCH_OFFSET_Y, it).apply()
        }

        section("Control panel")
        toggle("Pull down from the top-right corner", prefs.getBoolean(Prefs.PANEL_ENABLED, true)) {
            prefs.edit().putBoolean(Prefs.PANEL_ENABLED, it).apply()
        }
        slider("Corner width (% of screen)", 20, 60, prefs.getInt(Prefs.PANEL_TRIGGER_WIDTH, 40)) {
            prefs.edit().putInt(Prefs.PANEL_TRIGGER_WIDTH, it).apply()
        }
        body("Long-press a tile to make it wide or small.")
    }

    private fun check(ok: Boolean) = if (ok) "✓" else "✗"

    private fun isListenerEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        val me = ComponentName(this, MediaListenerService::class.java)
        return flat.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, IslandAccessibilityService::class.java)
        return flat.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun title(t: String) = list.addView(TextView(this).apply {
        text = t
        textSize = 30f
        setTextColor(Color.WHITE)
        typeface = Typeface.create(Typeface.DEFAULT, 700, false)
    })

    private fun section(t: String) = list.addView(TextView(this).apply {
        text = t
        textSize = 17f
        setTextColor(Color.WHITE)
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        setPadding(0, (24 * dp).toInt(), 0, (4 * dp).toInt())
    })

    private fun body(t: String) = list.addView(TextView(this).apply {
        text = t
        textSize = 14f
        setTextColor(0xB3FFFFFF.toInt())
        setPadding(0, (2 * dp).toInt(), 0, (6 * dp).toInt())
    })

    private fun button(t: String, onClick: () -> Unit) = list.addView(
        Button(this).apply {
            text = t
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 24 * dp
                setColor(0x26FFFFFF)
            }
            setOnClickListener { onClick() }
        },
        LinearLayout.LayoutParams(-1, (48 * dp).toInt()).apply { topMargin = (6 * dp).toInt() },
    )

    @Suppress("DEPRECATION")
    private fun toggle(t: String, value: Boolean, onChange: (Boolean) -> Unit) = list.addView(Switch(this).apply {
        text = t
        textSize = 15f
        setTextColor(Color.WHITE)
        isChecked = value
        setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
        setOnCheckedChangeListener { _, c -> onChange(c) }
    })

    private fun slider(t: String, min: Int, max: Int, value: Int, onChange: (Int) -> Unit) {
        val label = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            text = "$t: $value"
            setPadding(0, (8 * dp).toInt(), 0, 0)
        }
        list.addView(label)
        list.addView(SeekBar(this).apply {
            this.max = max - min
            progress = value - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    label.text = "$t: ${p + min}"
                    if (fromUser) onChange(p + min)
                }
                override fun onStartTrackingTouch(s: SeekBar?) = Unit
                override fun onStopTrackingTouch(s: SeekBar?) = Unit
            })
        })
        list.gravity = Gravity.START
        list.visibility = View.VISIBLE
    }
}
