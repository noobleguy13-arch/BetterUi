/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.lawnchair.adjust

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** BetterUi Adjust, laid out like One UI's app-open tuning screen. */
class AdjustActivity : Activity() {

    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Adjust.prefs(this)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (14 * dp).toInt()
            setPadding(p, p, p, p)
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(0xFF010101.toInt())
            addView(list)
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(0, bars.top, 0, bars.bottom)
                insets
            }
        }
        setContentView(scroll)

        list.addView(text("‹  App open animation tuning", 22f, 700).apply {
            setPadding((6 * dp).toInt(), (8 * dp).toInt(), 0, (16 * dp).toInt())
            setOnClickListener { finish() }
        })

        // On / off.
        val onCard = card()
        @Suppress("DEPRECATION")
        val onSwitch = Switch(this).apply {
            text = "On"
            textSize = 18f
            setTextColor(0xFF5B9BFF.toInt())
            typeface = Typeface.create(Typeface.DEFAULT, 700, false)
            isChecked = prefs.getBoolean(Adjust.KEY_TUNED, true)
        }
        onCard.addView(onSwitch)
        list.addView(onCard)

        // Speed.
        val speedCard = card()
        speedCard.addView(text("Speed", 18f, 700))
        speedCard.addView(text("What speed do you want?", 14f, 400, 0x99FFFFFF.toInt()))
        val speedLabel = text("", 24f, 700).apply { gravity = Gravity.CENTER }
        val gauge = SpeedGaugeView(this).apply {
            value = prefs.getInt(Adjust.KEY_SPEED, 50)
        }
        fun label(v: Int) {
            speedLabel.text = "Speed : $v  (${Adjust.DURATIONS[Adjust.speedBucket(v)]} ms)"
        }
        label(gauge.value)
        gauge.onChange = {
            label(it)
            prefs.edit().putInt(Adjust.KEY_SPEED, it).apply()
        }
        speedCard.addView(gauge, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * dp).toInt() })
        speedCard.addView(speedLabel, LinearLayout.LayoutParams(-1, -2))
        list.addView(speedCard)

        // Curve.
        val curveCard = card()
        curveCard.addView(text("Interpolator", 18f, 700))
        curveCard.addView(text("How the app window moves as it opens.", 14f, 400, 0x99FFFFFF.toInt()))
        val group = RadioGroup(this)
        listOf(
            Adjust.CURVE_ONEUI to "One UI (the app grows out of the icon)",
            Adjust.CURVE_SMOOTH to "Smooth",
            Adjust.CURVE_BOUNCY to "Bouncy (overshoots, then settles)",
            Adjust.CURVE_SNAPPY to "Snappy (fast start)",
            Adjust.CURVE_IOS to "iOS pull and warp (stretches out of the icon)",
        ).forEach { (id, name) ->
            group.addView(RadioButton(this).apply {
                this.id = View.generateViewId()
                tag = id
                text = name
                textSize = 16f
                setTextColor(Color.WHITE)
                isChecked = prefs.getInt(Adjust.KEY_CURVE, Adjust.CURVE_ONEUI) == id
                setPadding(0, (10 * dp).toInt(), 0, (10 * dp).toInt())
            })
        }
        group.setOnCheckedChangeListener { g, checked ->
            val id = g.findViewById<View>(checked)?.tag as? Int ?: return@setOnCheckedChangeListener
            prefs.edit().putInt(Adjust.KEY_CURVE, id).apply()
        }
        curveCard.addView(group)
        list.addView(curveCard)

        @Suppress("DEPRECATION")
        val squeeze = Switch(this).apply {
            text = "Squeeze the icon on tap"
            textSize = 16f
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean(Adjust.KEY_ICON_SQUEEZE, true)
            setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean(Adjust.KEY_ICON_SQUEEZE, c).apply() }
        }
        curveCard.addView(squeeze)

        // Liquid glass on Home.
        val glassCard = card()
        @Suppress("DEPRECATION")
        val glassIcons = Switch(this).apply {
            text = "Liquid glass icons"
            textSize = 17f
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean(Adjust.KEY_GLASS_ICONS, false)
            setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean(Adjust.KEY_GLASS_ICONS, c).apply() }
        }
        glassCard.addView(glassIcons)
        glassCard.addView(text("Every app icon gets a curved glass cap: a highlight at the top left and a lit rim.", 13f, 400, 0x99FFFFFF.toInt()))
        glassCard.addView(text("Strength", 15f, 600).apply { setPadding(0, (12 * dp).toInt(), 0, 0) })
        glassCard.addView(android.widget.SeekBar(this).apply {
            max = 100
            progress = prefs.getInt(Adjust.KEY_GLASS_LEVEL, 50)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar, v: Int, user: Boolean) {
                    if (user) prefs.edit().putInt(Adjust.KEY_GLASS_LEVEL, v).apply()
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar) = Unit
                override fun onStopTrackingTouch(sb: android.widget.SeekBar) = Unit
            })
        })
        @Suppress("DEPRECATION")
        val glassDock = Switch(this).apply {
            text = "Glass dock"
            textSize = 17f
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean(Adjust.KEY_GLASS_DOCK, false)
            setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean(Adjust.KEY_GLASS_DOCK, c).apply() }
            setPadding(0, (10 * dp).toInt(), 0, 0)
        }
        glassCard.addView(glassDock)
        glassCard.addView(text("A glass platter behind the dock icons. Folders and the Apps search bar always have the glass edge.", 13f, 400, 0x99FFFFFF.toInt()))
        list.addView(text("Liquid glass", 14f, 600, 0x99FFFFFF.toInt()).apply { setPadding((8 * dp).toInt(), (8 * dp).toInt(), 0, (6 * dp).toInt()) })
        list.addView(glassCard)

        // Unlock reveal.
        val unlockCard = card()
        @Suppress("DEPRECATION")
        val unlock = Switch(this).apply {
            text = "Unlock animation (ColorOS style)"
            textSize = 17f
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean(Adjust.KEY_UNLOCK_ANIM, true)
            setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean(Adjust.KEY_UNLOCK_ANIM, c).apply() }
        }
        unlockCard.addView(unlock)
        unlockCard.addView(text("When you unlock straight to Home, the wallpaper settles and the icons fall into place from the centre outward.", 13f, 400, 0x99FFFFFF.toInt()))
        val unlockSpeed = android.widget.SeekBar(this).apply {
            max = 100
            progress = prefs.getInt(Adjust.KEY_UNLOCK_SPEED, 50)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar, v: Int, user: Boolean) {
                    if (user) prefs.edit().putInt(Adjust.KEY_UNLOCK_SPEED, v).apply()
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar) = Unit
                override fun onStopTrackingTouch(sb: android.widget.SeekBar) = Unit
            })
        }
        unlockCard.addView(text("Speed", 15f, 600).apply { setPadding(0, (12 * dp).toInt(), 0, 0) })
        unlockCard.addView(unlockSpeed)
        list.addView(unlockCard)

        // Refresh rate.
        val hzCard = card()
        @Suppress("DEPRECATION")
        val hz = Switch(this).apply {
            text = "Keep Home at ${Adjust.maxRefreshRate(this@AdjustActivity)} Hz"
            textSize = 17f
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean(Adjust.KEY_HIGH_REFRESH, true)
            setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean(Adjust.KEY_HIGH_REFRESH, c).apply() }
        }
        hzCard.addView(hz)
        hzCard.addView(text("Asks for the display's highest refresh rate while Home, Apps and folders are showing. Your phone's Motion smoothness setting still has the final say.", 13f, 400, 0x99FFFFFF.toInt()))
        list.addView(hzCard)

        fun syncEnabled(on: Boolean) {
            speedCard.alpha = if (on) 1f else 0.4f
            curveCard.alpha = if (on) 1f else 0.4f
            gauge.isEnabled = on
            for (i in 0 until group.childCount) group.getChildAt(i).isEnabled = on
        }
        syncEnabled(onSwitch.isChecked)
        onSwitch.setOnCheckedChangeListener { _, c ->
            prefs.edit().putBoolean(Adjust.KEY_TUNED, c).apply()
            syncEnabled(c)
        }

        list.addView(text("Tips", 14f, 600, 0x99FFFFFF.toInt()).apply { setPadding((8 * dp).toInt(), (8 * dp).toInt(), 0, (6 * dp).toInt()) })
        val tips = card(0xFF0E1A2B.toInt())
        tips.addView(text("Without root, Android only lets a launcher pick the app-open animation, not draw it frame by frame. So BetterUi picks a matching built-in one for your speed, curve and where the icon is. App close, the lock screen itself and rotation stay stock; the unlock animation plays on Home right after the lock screen goes away. The iOS style stretches the window (height lags width) because a true rubber-band warp of another app's window needs root.", 14f, 500, 0xFF5B9BFF.toInt()))
        list.addView(tips)
    }

    private fun card(color: Int = 0xFF171719.toInt()) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = 26 * dp
            setColor(color)
        }
        val p = (18 * dp).toInt()
        setPadding(p, p, p, p)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (12 * dp).toInt() }
    }

    private fun text(t: String, size: Float, weight: Int, color: Int = Color.WHITE) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        typeface = Typeface.create(Typeface.DEFAULT, weight, false)
    }
}
