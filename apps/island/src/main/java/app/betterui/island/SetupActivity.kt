/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.annotation.SuppressLint

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation

/**
 * BetterUI Core's settings, laid out like One UI's Settings app (SETTINGS_UI and
 * HOMESCREEN_SETTINGS_MENU captures): a big centred title, dark rounded cards, blue summaries,
 * One UI switches and sliders, and "‹ Title" sub-pages. Every change applies live.
 */
class SetupActivity : Activity() {

    private val dp get() = resources.displayMetrics.density
    private lateinit var prefs: SharedPreferences
    private lateinit var host: FrameLayout
    /** Pages live here, over the glass backdrop. */
    private lateinit var pages: FrameLayout
    /** The page on show; others in [pages] are on their way out. */
    private var current: View? = null
    private val stack = ArrayList<() -> View>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs.get(this)
        AppTheme.moveToSmoke(prefs)
        AppTheme.load(prefs)
        prefs.registerOnSharedPreferenceChangeListener(themeListener)
        window.statusBarColor = OneUi.BG
        window.navigationBarColor = OneUi.BG
        host = FrameLayout(this).apply {
            setBackgroundColor(OneUi.BG)
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(0, bars.top, 0, 0)
                insets
            }
        }
        backdrop = GlassBackdrop(this)
        host.addView(backdrop, FrameLayout.LayoutParams(-1, -1))
        pages = FrameLayout(this)
        host.addView(pages, FrameLayout.LayoutParams(-1, -1))
        setContentView(host)
        CaptureHub.addStateListener(captureListener)
        NativeBlur.onStopped = captureListener
        // The welcome tour shows on the very first start only.
        open(if (prefs.getBoolean(Prefs.WELCOME_DONE, false)) ::mainPage else ::welcomePage, animate = false)
        if (savedInstanceState == null) {
            // Start-up animation and loading card, then the app's cards rise in.
            pages.alpha = 0f
            lateinit var splash: SplashView
            splash = SplashView(this) {
                host.removeView(splash)
                pages.alpha = 1f
                // After an update, what's new opens once, on top of the main page.
                if (prefs.getBoolean(Prefs.WELCOME_DONE, false) && prefs.getInt(Prefs.CHANGELOG_SEEN, 0) < Changelog.LATEST) {
                    open(::changelogPage)
                } else {
                    current?.let { enter(it, 1) }
                }
            }
            host.addView(splash, FrameLayout.LayoutParams(-1, -1))
        }
    }

    private lateinit var backdrop: GlassBackdrop

    /** Customize changes: re-theme, switch the icon, rebuild the page when the look changes. */
    private val themeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || !key.startsWith("app_")) return@OnSharedPreferenceChangeListener
        AppTheme.load(prefs)
        if (key == Prefs.APP_ACCENT || key == Prefs.APP_ICON_MATCH) {
            val match = prefs.getBoolean(Prefs.APP_ICON_MATCH, true)
            AppTheme.applyIcon(this, if (match) AppTheme.accent.id else "blue")
        }
        backdrop.reload()
        if (key == Prefs.APP_REFRACT || key == Prefs.APP_FROST) {
            AppGlass.changed()
        } else if (stack.isNotEmpty()) {
            show(stack[stack.size - 1], 0)
        }
    }

    /** The capture starts a moment after its prompt closes, when this page has already come back. */
    private val captureListener: () -> Unit = { refreshPage() }

    /** Rebuilds the page on show in place, when something it shows has changed. */
    private fun refreshPage() {
        if (stack.isNotEmpty() && !isDestroyed) show(stack[stack.size - 1], 0)
    }

    override fun onDestroy() {
        CaptureHub.removeStateListener(captureListener)
        if (NativeBlur.onStopped === captureListener) NativeBlur.onStopped = null
        if (Build.VERSION.SDK_INT >= 33 && backRegistered) {
            runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback as android.window.OnBackInvokedCallback) }
        }
        prefs.unregisterOnSharedPreferenceChangeListener(themeListener)
        super.onDestroy()
    }

    /** Cards rise into place one after another. */
    private fun enter(page: View, dir: Int) {
        val list = ((page as? ScrollView)?.getChildAt(0) as? LinearLayout) ?: return
        for (i in 0 until list.childCount) {
            Motion.rise(list.getChildAt(i), i, 28f * dp)
        }
    }

    override fun onPause() {
        super.onPause()
        setCalibrating(false)
        IslandAccessibilityService.instance?.pictures?.editing = null
    }

    private fun setCalibrating(on: Boolean) {
        if (prefs.getBoolean(Prefs.CALIBRATING, false) != on) prefs.edit().putBoolean(Prefs.CALIBRATING, on).apply()
    }

    override fun onResume() {
        super.onResume()
        // Permission states may have changed while the user was in Settings.
        if (stack.isNotEmpty()) show(stack[stack.size - 1], 0)
    }

    /**
     * Back between pages. The app targets SDK 37, so on Android 16 (One UI 8) predictive back is
     * on and onBackPressed is no longer called for the back gesture: the gesture closed the whole
     * app from any sub-page. The platform back callback (Android 13+) handles the gesture now;
     * onBackPressed stays for older versions and the in-app back arrow.
     */
    private val backCallback: Any? by lazy {
        if (Build.VERSION.SDK_INT >= 33) android.window.OnBackInvokedCallback { goBack() } else null
    }

    private var backRegistered = false

    private fun goBack() {
        if (stack.size > 1) {
            stack.removeAt(stack.size - 1)
            show(stack[stack.size - 1], -1)
        }
    }

    /**
     * The callback is only registered while a sub-page is open, so back on the main page keeps
     * the system's own behaviour (and its predictive "back to home" preview).
     */
    private fun syncBack() {
        if (Build.VERSION.SDK_INT < 33) return
        val want = stack.size > 1
        if (want == backRegistered) return
        val cb = backCallback as android.window.OnBackInvokedCallback
        runCatching {
            if (want) {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
            } else {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb)
            }
            backRegistered = want
        }
    }

    // Android 13+ back gestures go through backCallback above; this override serves Android 11-12
    // and the in-app back arrow, so lint's GestureBackNavigation warning is handled.
    @SuppressLint("GestureBackNavigation")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (stack.size > 1) {
            stack.removeAt(stack.size - 1)
            show(stack[stack.size - 1], -1)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun open(page: () -> View, animate: Boolean = true) {
        stack += page
        show(page, if (animate) 1 else 0)
    }

    /** dir: 1 forward, -1 back, 0 in place. One UI pages slide a little and fade. */
    /** Set by [punchPage] while it builds, so the island can show its calibration guide. */
    private var buildingPunchPage = false

    /** Set by [picturePage] while it builds, so that picture shows even without a connection. */
    private var editingPicture: StatusSlot? = null

    private fun show(page: () -> View, dir: Int) {
        syncBack()
        // The page on show, not one still on its way out: opening a second page quickly used to
        // pick the leaving one and leave the page in between stuck underneath.
        val old = current?.takeIf { it.parent === pages }
        buildingPunchPage = false
        editingPicture = null
        val v = page()
        setCalibrating(buildingPunchPage)
        IslandAccessibilityService.instance?.pictures?.editing = editingPicture
        current = v
        // Going back, the page underneath is uncovered; going forward, the new one lands on top.
        pages.addView(v, if (dir < 0) 0 else -1, FrameLayout.LayoutParams(-1, -1))
        if (old != null) {
            if (dir == 0) {
                // Keep the scroll position when refreshing in place.
                val oldScroll = (old as? ScrollView)?.scrollY ?: 0
                (v as? ScrollView)?.post { v.scrollTo(0, oldScroll) }
                pages.removeView(old)
            } else {
                // One path, both ways: sub-pages live to the right, the page below sits a little
                // back and to the left. Back retraces exactly what forward did.
                val over = 96f * dp
                val under = -36f * dp
                val depth = 0.95f
                v.alpha = 0f
                v.translationX = if (dir > 0) over else under
                if (dir < 0) { v.scaleX = depth; v.scaleY = depth }
                Motion.spring(v, DynamicAnimation.ALPHA, 1f, 0.28f)
                Motion.spring(v, DynamicAnimation.TRANSLATION_X, 0f, 0.42f)
                Motion.spring(v, DynamicAnimation.SCALE_X, 1f, 0.42f)
                Motion.spring(v, DynamicAnimation.SCALE_Y, 1f, 0.42f)
                if (dir > 0) enter(v, dir)
                val s = if (dir > 0) depth else 1f
                Motion.spring(old, DynamicAnimation.TRANSLATION_X, if (dir > 0) under else over, 0.42f)
                Motion.spring(old, DynamicAnimation.SCALE_X, s, 0.42f)
                Motion.spring(old, DynamicAnimation.SCALE_Y, s, 0.42f)
                Motion.spring(old, DynamicAnimation.ALPHA, 0f, 0.24f) { pages.removeView(old) }
            }
        }
    }

    // ---- pages -------------------------------------------------------------------------------

    private fun mainPage(): View {
        val list = pageList()
        // One UI's big centred title, about a third of the screen tall.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        header.addView(IslandPreview(this), LinearLayout.LayoutParams(-1, -2))
        header.addView(text("BetterUI Core", 34f, 700, Color.WHITE).apply {
            gravity = Gravity.CENTER
            letterSpacing = -0.02f
        })
        header.addView(text("by SuleTech and S23_hype", 13.5f, 400, 0x99FFFFFF.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(0, px(2f), 0, 0)
        })
        // What it is doing right now: a lit dot and a word, or what is still missing.
        val status = statusLine()
        header.addView(
            text(status, 14f, 500, Color.WHITE).apply {
                gravity = Gravity.CENTER
                setPadding(px(14f), px(7f), px(16f), px(7f))
                background = GradientDrawable().apply {
                    setColor(0x26FFFFFF)
                    cornerRadius = 100 * dp
                }
                val dot = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (status == RUNNING) 0xFF4CD07D.toInt() else 0xFFFFB340.toInt())
                    setSize(px(8f), px(8f))
                }
                setCompoundDrawablesWithIntrinsicBounds(dot, null, null, null)
                compoundDrawablePadding = px(8f)
            },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(14f) },
        )
        list.addView(header, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6f); bottomMargin = px(26f) })

        // Master switch, first thing on the page.
        card(list) {
            switch(it, "BetterUI Core", if (Prefs.master(prefs)) "On. Turn off to pause every feature at once" else "Everything is off. Turn on to bring your settings back", Prefs.MASTER, true) { }
        }
        val missing = permissions().count { !it.second }
        if (missing > 0) {
            card(list) {
                nav(it, "Finish setting up", "$missing permission${if (missing > 1) "s" else ""} still needed", Icons.SHIELD) { open(::permissionsPage) }
            }
        }
        caption(list, "Island")
        card(list) {
            switch(it, "Dynamic punch", "The island around your camera", Prefs.ISLAND_ENABLED, true)
            choice(
                it, "Style", Prefs.ISLAND_STYLE, Prefs.STYLE_PUNCH,
                listOf(Prefs.STYLE_PUNCH to "Camera punches", Prefs.STYLE_PILL to "Pill"),
            )
            if (prefs.getString(Prefs.ISLAND_STYLE, Prefs.STYLE_PUNCH) == Prefs.STYLE_PILL) {
                nav(it, "Pill size and position", if (prefs.getBoolean(Prefs.PILL_ALWAYS, true)) "Always shown · ${prefs.getInt(Prefs.PILL_WIDTH, 104)} dp long" else "Only when something is on") { open(::pillPage) }
                switch(it, "Apps go into the island", "Leave your player or a running stopwatch, and the app pours into the pill", Prefs.ISLAND_POUR, true)
                switch(it, "Split into dots", "Everything else that is going on gets its own dot beside the pill", Prefs.ISLAND_SPLIT, true)
            }
        }
        card(list) {
            nav(it, "Look", "Colours, album art, liquid glass, refraction", Icons.PALETTE) { open(::lookPage) }
            nav(it, "Motion", "Speed ${prefs.getInt(Prefs.ISLAND_SPEED, 50)} · Bounciness ${prefs.getInt(Prefs.ISLAND_BOUNCE, 50)}", Icons.MOTION) { open(::motionPage) }
            nav(it, "Live events", eventsSummary(), Glyphs.BOLT) { open(::eventsPage) }
            nav(it, "Quick actions", "Double tap: " + Actions.label(prefs.getString(Prefs.ACTION_DOUBLE_TAP, Actions.default(Prefs.ACTION_DOUBLE_TAP))!!), Icons.TOUCH) { open(::actionsPage) }
            nav(it, "Torch", "Its own button, the fade and the card", Glyphs.TORCH) { open(::torchPage) }
            nav(it, "Shake actions", shakeLabel(), Icons.SHAKE) { open(::shakePage) }
            nav(it, "Status icons", picturesLabel(), Glyphs.BATTERY) { open(::picturesPage) }
            nav(it, "Companion", if (prefs.getBoolean(Prefs.BUDDY_ON, false)) "On your screen" else "A little friend, anywhere on your screen", Glyphs.HEART) { open(::buddyPage) }
            nav(it, "Camera punch", "Three cameras, calibrate, or make it bigger", Icons.PUNCHES) { open(::punchPage) }
        }
        caption(list, "Screen")
        card(list) {
            nav(it, "Super wallpaper", if (SuperWallpaperService.videoFile(this).exists()) "Your video, lock to home" else "A live wallpaper from your own video", Icons.IMAGE) { open(::superPage) }
            nav(it, "Fullscreen AOD (beta)", if (prefs.getBoolean(Prefs.AOD_ENABLED, false)) "On" else "A picture of yours on Always On Display", Glyphs.MOON) { open(::aodPage) }
            nav(it, "Standby", standbyLabel(), Glyphs.TIMER) { open(::standbyPage) }
            nav(it, "Unlock animation", unlockLabel(), Icons.LOCK_OPEN) { open(::unlockPage) }
        }
        caption(list, "App")
        card(list) {
            nav(it, "Permissions", "${permissions().size - missing} of ${permissions().size} allowed", Icons.SHIELD) { open(::permissionsPage) }
            nav(it, "What's new", Changelog.ALL.first().title, Icons.INFO) { open(::changelogPage) }
            nav(it, "Credits", "The people behind BetterUI Core", Glyphs.HEART) { open(::creditsPage) }
            nav(it, "Customize app", AppTheme.STYLES.first { s -> s.first == AppTheme.style }.second + " · " + AppTheme.accent.name, Icons.BRUSH) { open(::customizePage) }
        }
        card(list) {
            nav(it, "About BetterUI Core", "Version ${runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""} · Open source, GPL-3.0 · No root", Icons.INFO) {
                openLink("https://github.com/noobleguy13-arch/BetterUi")
            }
            nav(it, "Report a problem", "Opens a bug report on GitHub. Attach the log from Fullscreen AOD > Diagnostics", Icons.BUG) {
                openLink("https://github.com/noobleguy13-arch/BetterUi/issues/new")
            }
        }
        followCard(list)
        return scroll(list)
    }

    /** What's new. Seen once it has been opened, so it only comes up by itself after an update. */
    private fun changelogPage(): View {
        prefs.edit().putInt(Prefs.CHANGELOG_SEEN, Changelog.LATEST).apply()
        val list = pageList()
        titleBar(list, "What's new")
        for (e in Changelog.ALL) {
            tip(list, e.title)
            for ((name, items) in listOf("New" to e.added, "Better" to e.better, "Fixed" to e.fixed)) {
                if (items.isEmpty()) continue
                caption(list, name)
                card(list) { c ->
                    for (t in items) {
                        c.addView(text(t, 15.5f, 400, Color.WHITE).apply { setPadding(px(22f), px(13f), px(22f), px(13f)) })
                    }
                }
            }
        }
        card(list) { button(it, "Continue") { onBackPressed() } }
        followCard(list)
        return scroll(list)
    }

    /** Where to find SuleTech, at the bottom of the main page, What's new and Credits. */
    private fun followCard(list: LinearLayout) {
        caption(list, "Follow SuleTech")
        card(list) {
            nav(it, "TikTok", "@s23plus_hype2323", Glyphs.NOTE, value = true) { openLink(Links.TIKTOK) }
            nav(it, "Join Telegram", "t.me/SuleTech23", Icons.SEND, value = true) { openLink(Links.TELEGRAM) }
        }
    }

    private fun openLink(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    private val unlockEffects get() = listOf(
        Prefs.UNLOCK_NONE to "None",
        Prefs.UNLOCK_FINGERPRINT to "Fingerprint vortex",
        Prefs.UNLOCK_FADE to "Fade from dark",
        Prefs.UNLOCK_IRIS to "Iris from the fingerprint",
        Prefs.UNLOCK_CURTAIN to "Curtain lift",
        Prefs.UNLOCK_GLOW to "Glow",
    )

    private fun unlockLabel(): String {
        val k = prefs.getString(Prefs.UNLOCK_EFFECT, Prefs.UNLOCK_NONE) ?: Prefs.UNLOCK_NONE
        return if (k == Prefs.UNLOCK_NONE) "Off" else unlockEffects.firstOrNull { it.first == k }?.second ?: ""
    }

    /**
     * The unlock effects, on a page of their own: they used to sit at the bottom of Super
     * wallpaper, where nobody looked for them. Only the settings the chosen effect uses are shown.
     */
    private fun unlockPage(): View {
        val list = pageList()
        titleBar(list, "Unlock animation")
        val k = prefs.getString(Prefs.UNLOCK_EFFECT, Prefs.UNLOCK_NONE) ?: Prefs.UNLOCK_NONE
        card(list) {
            choice(it, "Effect", Prefs.UNLOCK_EFFECT, Prefs.UNLOCK_NONE, unlockEffects)
        }
        if (k != Prefs.UNLOCK_NONE) {
            caption(list, "Timing")
            card(list) {
                val base = UnlockEffect.durationOf(k)
                slider(
                    it, "Duration", Prefs.UNLOCK_DURATION_PREFIX + k, durationMs(this, k, base).toInt(),
                    (base / 2).toInt(), (base * 2).toInt(), " ms", "Quicker", "Longer",
                )
                choice(it, "Easing", Prefs.UNLOCK_CURVE, UnlockCurve.LINEAR, UnlockCurve.choices)
                if (prefs.getString(Prefs.UNLOCK_CURVE, UnlockCurve.LINEAR) == UnlockCurve.CUSTOM) {
                    slider(it, "Start handle, time", Prefs.UNLOCK_CURVE_X1, 25, 0, 100, "%")
                    slider(it, "Start handle, progress", Prefs.UNLOCK_CURVE_Y1, 10, 0, 100, "%")
                    slider(it, "End handle, time", Prefs.UNLOCK_CURVE_X2, 25, 0, 100, "%")
                    slider(it, "End handle, progress", Prefs.UNLOCK_CURVE_Y2, 100, 0, 100, "%")
                }
            }
            tip(
                list,
                "Easing bends the effect's own timeline: Ease out rushes the start and lingers at the end, Ease in does the opposite. " +
                    "Custom is a cubic-bezier curve, like in CSS: two handles, each a time and a progress.",
            )
        }
        if (k == Prefs.UNLOCK_FINGERPRINT) {
            caption(list, "Look")
            card(list) {
                slider(it, "Intensity", Prefs.UNLOCK_INTENSITY, 100, 25, 200, "%", "Subtle", "Dramatic")
                slider(it, "Twist amount", Prefs.UNLOCK_TWIST, 100, 0, 300, "%", "No twist", "Tight spiral")
                slider(it, "Rim light", Prefs.UNLOCK_RIM, 100, 0, 200, "%", "None", "Bright")
                slider(it, "Halo glow", Prefs.UNLOCK_HALO, 100, 0, 200, "%", "None", "Strong")
                slider(it, "Swirl streaks", Prefs.UNLOCK_SWIRL, 100, 0, 300, "%", "None", "Bold")
                slider(it, "Colour fringe", Prefs.UNLOCK_FRINGE, 100, 0, 300, "%", "Clean", "Prism")
                slider(it, "Glass rim width", Prefs.UNLOCK_BAND, 100, 50, 200, "%", "Thin", "Wide")
                slider(it, "Bubble size", Prefs.UNLOCK_SIZE, 100, 50, 150, "%", "Small", "Large")
            }
        }
        if (k != Prefs.UNLOCK_NONE) {
            card(list) {
                button(it, "Reset to default") {
                    val e = prefs.edit()
                    listOf(
                        Prefs.UNLOCK_SPEED, Prefs.UNLOCK_CURVE, Prefs.UNLOCK_CURVE_X1, Prefs.UNLOCK_CURVE_Y1,
                        Prefs.UNLOCK_CURVE_X2, Prefs.UNLOCK_CURVE_Y2, Prefs.UNLOCK_INTENSITY, Prefs.UNLOCK_TWIST,
                        Prefs.UNLOCK_RIM, Prefs.UNLOCK_HALO, Prefs.UNLOCK_SWIRL, Prefs.UNLOCK_FRINGE,
                        Prefs.UNLOCK_BAND, Prefs.UNLOCK_SIZE,
                    ).forEach { key -> e.remove(key) }
                    unlockEffects.forEach { (kind, _) -> e.remove(Prefs.UNLOCK_DURATION_PREFIX + kind) }
                    e.apply()
                    vibe(1)
                    show(::unlockPage, 0)
                }
            }
        }
        if (k == Prefs.UNLOCK_FINGERPRINT || k == Prefs.UNLOCK_IRIS || k == Prefs.UNLOCK_GLOW) {
            card(list) {
                slider(it, "Fingerprint sensor height", Prefs.UNLOCK_SENSOR_Y, 83, 60, 95, "%", "Higher", "Lower")
                if (k == Prefs.UNLOCK_FINGERPRINT) {
                    switch(
                        it, "Bubble on touch (experimental)",
                        "The bubble starts as the finger lands and shrinks away if it doesn't match. Catches that one touch over the sensor; turn off if unlocking gets worse",
                        Prefs.UNLOCK_TOUCH_BUBBLE, false,
                    )
                }
            }
            if (k == Prefs.UNLOCK_FINGERPRINT) {
                val hasBg = prefs.getLong(Prefs.UNLOCK_BG_VERSION, 0L) != 0L && UnlockEffect.bgFile(this).exists()
                caption(list, "Wallpaper to twist")
                card(list) {
                    button(it, if (hasBg) "Change wallpaper picture" else "Choose your wallpaper picture") {
                        val pick = if (Build.VERSION.SDK_INT >= 33) {
                            Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*")
                        } else {
                            Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                        }
                        runCatching { startActivityForResult(pick, REQUEST_VORTEX_BG) }
                    }
                    if (hasBg) {
                        button(it, "Remove picture") {
                            UnlockEffect.clearBackground(this)
                            show(::unlockPage, 0)
                        }
                    }
                }
                tip(
                    list,
                    "Unlocking straight from AOD leaves no time to take a picture of the lock screen. Pick the same picture " +
                        "your lock screen uses and the vortex always has the real wallpaper to twist. Apps can't read the system wallpaper without extra permissions.",
                )
            }
        }
        tip(
            list,
            "The effect plays on top of the phone's own unlock, from the first frame the lock screen starts going away. " +
                "Needs the accessibility permission. The pictures of your lock screen and home screen that the vortex warps are kept in memory only, never saved.",
        )
        return scroll(list)
    }

    /**
     * First start only: overview, permissions, how to use and credits, each opening in place with
     * step-by-step pictures if the user wants them, then "Let's go".
     */
    private fun welcomePage(): View {
        val list = pageList()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        header.addView(IslandPreview(this), LinearLayout.LayoutParams(-1, -2))
        header.addView(text("Welcome", 32f, 400, Color.WHITE).apply { gravity = Gravity.CENTER })
        header.addView(text(CoreUi.VERSION_LABEL, 14f, 400, OneUi.SECONDARY).apply {
            gravity = Gravity.CENTER
            setPadding(0, px(6f), 0, 0)
        })
        list.addView(header, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(20f); bottomMargin = px(24f) })
        tip(list, "Tap any section for a quick visual guide, or skip straight to the app.")

        expander(list, "Overview", "What BetterUI Core does") { c ->
            c.addView(FrameLayout(this).apply {
                addView(IslandPreview(this@SetupActivity), FrameLayout.LayoutParams(-1, -2))
            })
            step(c, 1, "Dynamic punch", "Your camera hole comes alive: music grows extra punches and a spinning record.")
            step(c, 2, "Live events", "Calls, timers, charging and screen recording show up around the camera.")
            step(c, 3, "Super wallpaper and Fullscreen AOD", "Your own live wallpaper, and your picture on Always On Display.")
            step(c, 4, "No root", "Everything works with normal Android permissions. Open source and never sold.")
        }
        expander(list, "How to give permissions", "Four steps, about a minute") { c ->
            step(c, 1, "Try Accessibility first", "Installed apps, BetterUI Core, tap the switch. Android blocks it with a \"Restricted setting\" message: that's expected. Tap OK. Until you've tried once, the option in step 2 doesn't show.")
            welcomeButton(c, "Open Accessibility") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            step(c, 2, "Allow restricted settings", "Now open App info, tap the ⋮ menu at the top right, then Allow restricted settings. Apps from outside the Play Store need this once.")
            welcomeButton(c, "Open App info") {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            step(c, 3, "Accessibility again", "Back to Installed apps, BetterUI Core, turn it on. It works this time. It lets the island draw over the status bar; it doesn't read your screen.")
            welcomeButton(c, "Open Accessibility") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            step(c, 4, "Notification access", "Lets the island see music, calls and timers. Find BetterUI Core and turn it on.")
            welcomeButton(c, "Open notification access") { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        expander(list, "How to use", "Taps and swipes on the island") { c ->
            step(c, 1, "Tap the camera", "With music playing, a record drops out. Tap it to play or pause, tap the camera again to put it back.")
            step(c, 2, "Swipe across the island", "Right for the next song, left for the previous one.")
            step(c, 3, "Torch and recording", "When something runs, the right punch shows it. For the torch, use BetterUI's own button in the control panel: Torch (fade).")
            step(c, 4, "Make it yours", "Look, Motion, Live events and Quick actions are on the main page. The big switch at the top turns everything off and back on.")
        }
        expander(list, "Make it yours", "Style, colour and liquid glass for this app") { c ->
            appLookRows(c)
        }
        expander(list, "Credits", "Who made this") { c ->
            step(c, 1, "SuleTech", "The whole app, animations and system integrations, with the help of Claude. TikTok @s23plus_hype2323")
            step(c, 2, "S23_hype", "The liquid glass framework, and beta tester. TikTok @s23_hype55")
            c.addView(text("Built on Lawnchair and AOSP Launcher3. Open source under GPL-3.0.", 13.5f, 400, OneUi.SECONDARY).apply {
                setPadding(px(22f), px(4f), px(22f), px(16f))
            })
        }

        // Let's go.
        val go = TextView(this).apply {
            text = "Let's go"
            textSize = 18f
            setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.DEFAULT, 700, false)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(AppTheme.accent.color)
                cornerRadius = 30 * dp
            }
            setPadding(0, px(18f), 0, px(18f))
            isClickable = true
            setOnClickListener {
                prefs.edit().putBoolean(Prefs.WELCOME_DONE, true).putInt(Prefs.CHANGELOG_SEEN, Changelog.LATEST).apply()
                vibe(2)
                stack.clear()
                open(::mainPage)
            }
        }
        list.addView(go, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = px(10f)
            leftMargin = px(12f)
            rightMargin = px(12f)
        })
        return scroll(list)
    }

    private val expanded = HashSet<String>()

    /** A card with a title row; tapping it opens or folds the guide under it. */
    private fun expander(list: LinearLayout, title: String, summary: String, fill: (LinearLayout) -> Unit) {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = AppTheme.card(dp)
            setPadding(0, px(4f), 0, px(4f))
            layoutTransition = android.animation.LayoutTransition().apply {
                enableTransitionType(android.animation.LayoutTransition.CHANGING)
            }
        }
        // Stays open when the page is rebuilt (back from Settings).
        val wasOpen = title in expanded
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (wasOpen) View.VISIBLE else View.GONE
        }
        val arrow = text("›", 24f, 300, OneUi.SECONDARY).apply { rotation = if (wasOpen) 90f else 0f }
        val row = rowBox {
            val open = body.visibility != View.VISIBLE
            if (open) expanded += title else expanded -= title
            body.visibility = if (open) View.VISIBLE else View.GONE
            Motion.spring(arrow, DynamicAnimation.ROTATION, if (open) 90f else 0f, 0.35f, 0.15f)
            if (open) {
                for (i in 0 until body.childCount) {
                    val v = body.getChildAt(i)
                    Motion.rise(v, i, 14f * dp)
                }
            }
        }
        row.addView(titles(title, summary), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(arrow)
        c.addView(row)
        fill(body)
        c.addView(body)
        list.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })
    }

    /** One numbered step: a coloured number badge, a title and a line of explanation. */
    private fun step(c: LinearLayout, n: Int, title: String, body: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(px(22f), px(10f), px(22f), px(10f))
        }
        row.addView(text(n.toString(), 14f, 700, AppTheme.lighten(AppTheme.accent.color, 0.35f)).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(AppTheme.withAlpha(AppTheme.accent.color, 56))
            }
        }, LinearLayout.LayoutParams(px(28f), px(28f)).apply { rightMargin = px(14f); topMargin = px(2f) })
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        t.addView(text(title, 16f, 600, Color.WHITE))
        t.addView(text(body, 14f, 400, OneUi.SECONDARY).apply { setPadding(0, px(3f), 0, 0) })
        row.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        c.addView(row)
    }

    private fun welcomeButton(c: LinearLayout, label: String, onClick: () -> Unit) {
        c.addView(text(label, 15f, 600, OneUi.SUMMARY).apply {
            setPadding(px(64f), px(2f), px(22f), px(12f))
            setOnClickListener { onClick() }
        })
    }

    /** The app's own look: style, colour (and icon), background, liquid glass. */
    private fun customizePage(): View {
        val list = pageList()
        titleBar(list, "Customize app")
        list.addView(FrameLayout(this).apply {
            background = AppTheme.card(dp)
            setPadding(0, px(8f), 0, px(8f))
            addView(IslandPreview(this@SetupActivity), FrameLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })
        card(list) { appLookRows(it) }
        caption(list, "Background")
        card(list) {
            choice(
                it, "Background", Prefs.APP_BG, AppTheme.BG_SMOKE,
                listOf(
                    AppTheme.BG_SMOKE to "Smoke",
                    AppTheme.BG_SILK to "Silk, in your colour",
                    AppTheme.BG_BOKEH to "City bokeh",
                    AppTheme.BG_NIGHT to "Night",
                    AppTheme.BG_AURORA to "Aurora",
                    AppTheme.BG_BLACK to "Black",
                    AppTheme.BG_PICTURE to "Your picture",
                ),
            )
            nav(it, "Choose picture", if (AppTheme.hasPicture(this)) "Tap to change" else "Any photo; it is darkened behind the cards") {
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }
                @Suppress("DEPRECATION")
                runCatching { startActivityForResult(pick, REQUEST_APP_BG) }
            }
        }
        if (AppTheme.glass) {
            caption(list, "Liquid glass")
            card(list) {
                slider(it, "Refraction", Prefs.APP_REFRACT, 60, 0, 100, "%", "Flat", "Deep")
                slider(it, "Frost", Prefs.APP_FROST, 40, 0, 100, "%", "Clear", "Frosted")
            }
            tip(list, "The app's glass bends the app's own background, so it never needs screen capture. Screen capture is only for the island, which sits over other apps.")
        }
        caption(list, "App icon")
        card(list) {
            switch(it, "Match icon to colour", "Your home screen icon takes the colour you pick", Prefs.APP_ICON_MATCH, true)
        }
        tip(list, "Changing the icon can take a few seconds. Some launchers, One UI Home among them, remove the home screen shortcut when the icon changes; add it again from the app drawer.")
        return scroll(list)
    }

    /** Style and colour rows, shared by Customize and the welcome tour. */
    private fun appLookRows(c: LinearLayout) {
        choice(c, "Style", Prefs.APP_STYLE, AppTheme.STYLE_GLASS, AppTheme.STYLES)
        val box = FrameLayout(this).apply { setPadding(px(14f), px(4f), px(14f), px(10f)) }
        val colors = AppTheme.ACCENTS.map { it.color }.toIntArray()
        box.addView(ColorDots(this, colors, AppTheme.accent.color) { picked ->
            val a = AppTheme.ACCENTS.first { it.color == picked }
            prefs.edit().putString(Prefs.APP_ACCENT, a.id).apply()
        }, FrameLayout.LayoutParams(-1, -2))
        c.addView(box)
    }

    private fun aodPage(): View {
        val list = pageList()
        titleBar(list, "Fullscreen AOD (beta)")
        val has = AodOverlay.mediaFile(this).exists()
        card(list) {
            button(it, if (has) "Change picture" else "Choose picture") {
                // Pictures only: the system doesn't draw new frames during AOD, so videos froze.
                val pick = if (Build.VERSION.SDK_INT >= 33) {
                    Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*")
                } else {
                    Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                }
                runCatching { startActivityForResult(pick, REQUEST_AOD_IMAGE) }
            }
        }
        if (has) {
            card(list) {
                aodSwitch(it)
            }
            card(list) {
                choice(
                    it, "Brightness", Prefs.AOD_LEVEL, Prefs.AOD_MID,
                    listOf(Prefs.AOD_AUTO to "Auto, from the light sensor", Prefs.AOD_LOW to "Low, for night", Prefs.AOD_MID to "Medium", Prefs.AOD_HIGH to "High, for indoor light"),
                )
                slider(it, "Size", Prefs.AOD_SIZE, 100, 40, 100, "%", "Room for the clock", "Full screen")
                slider(it, "Fade duration", Prefs.AOD_FADE, 450, 0, 2000, " ms", "Instant", "Slow")
            }
            caption(list, "Burn-in care")
            card(list) {
                switch(it, "Pixel shift", "Moves the picture a few pixels every minute", Prefs.AOD_SHIFT, true)
                switch(it, "Timeout", "Take the picture off AOD after a while; off keeps it until you wake the phone", Prefs.AOD_TIMEOUT_ON, false)
                slider(it, "Turn off after", Prefs.AOD_TIMEOUT, 30, 1, 240, " min", "1 min", "4 h")
            }
        }
        caption(list, "Emergency stop")
        card(list) {
            button(it, "Stop now") {
                AodOverlay.emergencyStop(this)
                android.widget.Toast.makeText(this, "Fullscreen AOD is off", android.widget.Toast.LENGTH_SHORT).show()
                show(::aodPage, 0)
            }
        }
        caption(list, "Diagnostics (beta)")
        card(list) {
            button(it, "Copy diagnostic log") {
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("BetterUi AOD log", AodLog.text(this).ifEmpty { "(empty)" }))
                android.widget.Toast.makeText(this, "Log copied. Paste it into your bug report.", android.widget.Toast.LENGTH_SHORT).show()
            }
            button(it, "Clear log") {
                AodLog.clear(this)
                android.widget.Toast.makeText(this, "Log cleared", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        tip(
            list,
            "If the picture ever stays on top of your screen, tap Stop in its notification or Stop now on this page. " +
                "The picture never takes your touches, and it goes away as soon as the screen turns on. " +
                "Want motion? Use a super wallpaper: AOD shows its frame and the lock screen plays on from there. " +
                "A still picture on AOD can burn into an OLED screen over time, so it moves by a few pixels every minute.",
        )
        return scroll(list)
    }

    private fun picturesLabel(): String {
        val on = StatusSlot.entries.filter { prefs.getBoolean(it.on, false) && StatusOverlay.file(this, it).exists() }
        return when (on.size) {
            0 -> "Your own pictures over battery, Wi-Fi, data and more"
            1 -> "Your picture over " + if (on[0].isOther) "one icon" else on[0].title.replaceFirstChar { c -> if (on[0] == StatusSlot.WIFI) c else c.lowercaseChar() }
            else -> "${on.size} pictures of yours"
        }
    }

    /** One row for each icon; "another one" only offers the next free place. */
    private fun picturesPage(): View {
        val list = pageList()
        titleBar(list, "Status icons")
        fun has(s: StatusSlot) = StatusOverlay.file(this, s).exists()
        card(list) {
            for (s in StatusSlot.entries.filter { s -> !s.isOther || has(s) }) {
                nav(it, s.title, if (!has(s)) "Add a picture" else if (prefs.getBoolean(s.on, false)) "Your picture" else "Off", s.glyph) { open({ picturePage(s) }) }
            }
            StatusSlot.entries.firstOrNull { s -> s.isOther && !has(s) }?.let { s ->
                button(it, "Add one for another icon") { open({ picturePage(s) }) }
            }
        }
        tip(
            list,
            "Each picture has its own place, size, rotation and drain. Android moves the icons when one comes or goes (an alarm, Bluetooth, silent mode), " +
                "and your pictures can't follow. The battery stays in its corner; the others may need the \"Black\" background or a new place.",
        )
        return scroll(list)
    }

    private fun picturePage(slot: StatusSlot): View {
        editingPicture = slot
        val battery = slot == StatusSlot.BATTERY
        val list = pageList()
        titleBar(list, if (battery) "Battery icon" else if (slot.isOther) slot.title else slot.title + " icon")
        val has = StatusOverlay.file(this, slot).exists()
        val hasCharging = battery && StatusOverlay.file(this, slot, true).exists()
        fun overlay() = IslandAccessibilityService.instance?.pictures?.get(slot)
        card(list) {
            if (!isAccessibilityEnabled()) {
                nav(it, "Turn on Accessibility first", "Your picture can't show without it") { open(::permissionsPage) }
            }
            if (has) switch(it, "Show my picture", if (slot.isOther) "Over an icon in the status bar" else "Covers the ${if (battery) "battery" else slot.title} icon in the status bar", slot.on, false)
            nav(it, "Picture", if (has) "Tap to change it" else "Choose one. PNGs with a transparent background work best") { pickPicture(REQUEST_PICTURE + slot.ordinal) }
            if (has && slot.isSignal) switch(it, "Only while connected", "Android hides its icon without a connection, so your picture goes too", slot.connected, true)
            if (battery && has) {
                nav(it, "While charging", if (hasCharging) "Its own picture. Tap to change it" else "The same picture. Tap to choose another") { pickPicture(REQUEST_BATTERY_CHARGING) }
            }
        }
        if (has) {
            caption(list, "Position")
            card(list) {
                val pad = MovePad(this, "Drag here to move your picture")
                it.addView(pad, LinearLayout.LayoutParams(-1, px(150f)).apply { setMargins(px(14f), px(10f), px(14f), px(6f)) })
                val across = slider(it, "Left and right", slot.placeX, slot.x, 0, resources.configuration.screenWidthDp, " dp", "Right edge", "Left edge")
                val down = slider(it, "Up and down", slot.placeY, 0, -24, 60, " dp", "Up", "Down")
                slider(it, "Size", slot.size, 18, 8, 48, " dp", "Small", "Big")
                val turn = slider(it, "Rotate", slot.turn, 0, -180, 180, "°", "Left", "Right")
                button(it, "Turn a quarter") { turn.set(if (turn.value >= 180) -90 else (turn.value + 90).let { d -> if (d > 180) d - 360 else d }) }
                button(it, "Reset position and rotation") {
                    turn.set(0)
                    across.set(slot.x)
                    down.set(0)
                }
                var x = 0f
                var y = 0f
                pad.onStart = {
                    x = across.value.toFloat()
                    y = down.value.toFloat()
                }
                pad.onMove = { dx, dy ->
                    // Kept as distance from the right edge, so moving right makes it smaller.
                    x = (x - dx).coerceIn(across.min.toFloat(), across.max.toFloat())
                    y = (y + dy).coerceIn(down.min.toFloat(), down.max.toFloat())
                    overlay()?.moveTo(x, y)
                }
                pad.onEnd = {
                    across.set(Math.round(x))
                    down.set(Math.round(y))
                    overlay()?.moveEnd()
                }
            }
            card(list) {
                if (slot.isSignal) switch(it, "Drain with the signal", "The picture empties as the signal gets weaker", slot.drain, false) { on -> if (on) overlay()?.playDrain() }
                else switch(it, "Drain with the battery", "The picture empties as the battery goes down", slot.drain, false) { on -> if (on) overlay()?.playDrain() }
                if (prefs.getBoolean(slot.drain, false)) {
                    choice(
                        it, "Direction", slot.from, Prefs.BATTERY_FROM_TOP,
                        listOf(
                            Prefs.BATTERY_FROM_TOP to "Empties from the top down",
                            Prefs.BATTERY_FROM_BOTTOM to "Empties from the bottom up",
                            Prefs.BATTERY_FROM_RIGHT to "Empties from right to left",
                            Prefs.BATTERY_FROM_LEFT to "Empties from left to right",
                        ),
                    ) { overlay()?.playDrain() }
                    button(it, "Show me") { overlay()?.playDrain() }
                }
                choice(
                    it, "Behind the picture", slot.back, Prefs.BATTERY_BACK_NONE,
                    listOf(Prefs.BATTERY_BACK_NONE to "Nothing", Prefs.BATTERY_BACK_BLACK to "Black", Prefs.BATTERY_BACK_WHITE to "White"),
                )
                if (hasCharging) button(it, "Remove the charging picture") {
                    StatusOverlay.clear(this, slot, true)
                    refreshPage()
                }
                button(it, "Remove this picture") {
                    prefs.edit().putBoolean(slot.on, false).apply()
                    StatusOverlay.clear(this, slot, false)
                    refreshPage()
                }
            }
        }
        tip(
            list,
            "Android doesn't let an app change the status bar icons, so your picture sits on top. " +
                "Where a picture is see-through, the icon shows behind it. It hides in landscape, but stays in upright full-screen apps: Android doesn't tell it when the status bar goes away.",
        )
        return scroll(list)
    }

    private fun buddyPage(): View {
        val list = pageList()
        titleBar(list, "Companion")
        val on = prefs.getBoolean(Prefs.BUDDY_ON, false)
        val who = Buddy.who(prefs)
        card(list) {
            if (!isAccessibilityEnabled()) {
                nav(it, "Turn on Accessibility first", "Your companion can't show without it") { open(::permissionsPage) }
            }
            switch(it, "Companion", "A little friend on your screen. It hops while the phone charges and naps when the battery is low", Prefs.BUDDY_ON, false) { }
        }
        caption(list, "Who")
        card(list) {
            it.addView(
                BuddyPicker(this, prefs) { pick ->
                    prefs.edit().putString(Prefs.BUDDY_WHO, pick).putBoolean(Prefs.BUDDY_ON, true).apply()
                    refreshPage()
                },
                LinearLayout.LayoutParams(-1, px(128f)),
            )
            nav(it, "Your own picture", if (who == Buddy.PICTURE) "In use. Tap to change it" else "Use a sticker, a pet or a character of yours") { pickPicture(REQUEST_BUDDY) }
            if (who != Buddy.PICTURE) colors(it, Prefs.BUDDY_COLOR, Buddy.COLORS[0], Buddy.COLORS)
        }
        if (on) {
            caption(list, "Position")
            card(list) {
                val pad = MovePad(this, "Drag here to move your companion", 1.6f)
                it.addView(pad, LinearLayout.LayoutParams(-1, px(190f)).apply { setMargins(px(14f), px(10f), px(14f), px(6f)) })
                val screen = Buddy.screenDp(this)
                val across = slider(it, "Left and right", Prefs.BUDDY_X, Buddy.X, 0, screen.first, " dp", "Left edge", "Right edge")
                val down = slider(it, "Up and down", Prefs.BUDDY_Y, Buddy.Y, 0, screen.second, " dp", "Top", "Bottom")
                slider(it, "Size", Prefs.BUDDY_SIZE, Buddy.SIZE, 16, 160, " dp", "Small", "Big")
                val turn = slider(it, "Rotate", Prefs.BUDDY_TURN, 0, -180, 180, "°", "Left", "Right")
                button(it, "Reset position and rotation") {
                    across.set(Buddy.X)
                    down.set(Buddy.Y)
                    turn.set(0)
                }
                var x = 0f
                var y = 0f
                pad.onStart = {
                    x = across.value.toFloat()
                    y = down.value.toFloat()
                }
                pad.onMove = { dx, dy ->
                    x = (x + dx).coerceIn(across.min.toFloat(), across.max.toFloat())
                    y = (y + dy).coerceIn(down.min.toFloat(), down.max.toFloat())
                    IslandAccessibilityService.instance?.buddy?.moveTo(x, y)
                }
                pad.onEnd = {
                    across.set(Math.round(x))
                    down.set(Math.round(y))
                    IslandAccessibilityService.instance?.buddy?.moveEnd()
                }
            }
            card(list) {
                switch(it, "Moves", "Blinks, looks around and hops now and then. Off keeps it still", Prefs.BUDDY_MOVES, true)
            }
        }
        tip(
            list,
            "Touches go straight through your companion, so it never blocks a button. It hides in landscape, on Always On Display and in standby, but stays in upright full-screen apps.",
        )
        return scroll(list)
    }

    private fun pickPicture(request: Int) {
        val pick = if (Build.VERSION.SDK_INT >= 33) {
            Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*")
        } else {
            Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
        }
        runCatching { startActivityForResult(pick, request) }
    }

    private fun standbyLabel() = when {
        !prefs.getBoolean(Prefs.STANDBY_ON, false) -> "A clock with a calendar or widget, for the bedside or desk"
        else -> standbyWhen.first { it.first == (prefs.getString(Prefs.STANDBY_WHEN, null) ?: Prefs.STANDBY_WHEN_DEFAULT) }.second
    }

    private val standbyWhen get() = listOf(
        Prefs.STANDBY_TILT to "When tilted on its side",
        Prefs.STANDBY_BOTH to "When tilted and charging",
        Prefs.STANDBY_CHARGING to "Whenever it charges",
    )

    private fun widgetName(): String? {
        val id = prefs.getInt(Prefs.STANDBY_WIDGET_ID, 0)
        return runCatching { android.appwidget.AppWidgetManager.getInstance(this).getAppWidgetInfo(id)?.loadLabel(packageManager) }.getOrNull()
    }

    private fun standbyPage(): View {
        val list = pageList()
        titleBar(list, "Standby")
        card(list) {
            switch(it, "Standby", "A dim clock takes over from Always On Display and covers the normal clock. Tap it to close", Prefs.STANDBY_ON, false)
            choice(it, "Show it", Prefs.STANDBY_WHEN, Prefs.STANDBY_WHEN_DEFAULT, standbyWhen)
            if (prefs.getString(Prefs.STANDBY_WHEN, Prefs.STANDBY_WHEN_DEFAULT) == Prefs.STANDBY_TILT) {
                slider(it, "On battery, turn off after", Prefs.STANDBY_BATTERY_MIN, 10, 1, 120, " min")
            }
        }
        caption(list, "Drag the parts to move them")
        list.addView(StandbyPreview(this, prefs), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12f) })
        card(list) {
            button(it, "Try it full screen") { startActivity(Intent(this, StandbyActivity::class.java).putExtra(StandbyActivity.EXTRA_PREVIEW, true)) }
            button(it, "Reset positions") {
                prefs.edit().remove(Prefs.STANDBY_CLOCK_X).remove(Prefs.STANDBY_CLOCK_Y).remove(Prefs.STANDBY_SIDE_X).remove(Prefs.STANDBY_SIDE_Y).apply()
            }
        }
        caption(list, "Clock")
        card(list) {
            choice(it, "Font", Prefs.STANDBY_FONT, "", StandbyLook.FONTS)
            slider(it, "Thickness", Prefs.STANDBY_WEIGHT, 500, 100, 900, "", "Thin", "Bold")
            slider(it, "Size", Prefs.STANDBY_CLOCK_SIZE, 100, 40, 100, "%", "Small", "Big")
            colors(it, Prefs.STANDBY_CLOCK_COLOR, StandbyLook.CLOCK_COLOR, StandbyLook.colors(StandbyLook.CLOCK_COLOR))
        }
        caption(list, "Text")
        card(list) {
            switch(it, "Date", null, Prefs.STANDBY_DATE, true)
            switch(it, "Battery", null, Prefs.STANDBY_BATTERY, true)
            switch(it, "Next alarm", null, Prefs.STANDBY_ALARM, true)
            nav(it, "Your own text", prefs.getString(Prefs.STANDBY_NOTE, "").orEmpty().ifEmpty { "None" }) { editNote() }
            slider(it, "Size", Prefs.STANDBY_TEXT_SIZE, 100, 60, 180, "%", "Small", "Big")
            colors(it, Prefs.STANDBY_TEXT_COLOR, OneUi.SUMMARY, StandbyLook.colors(OneUi.SUMMARY))
        }
        caption(list, "Beside the clock")
        card(list) {
            val side = prefs.getString(Prefs.STANDBY_SIDE, Prefs.STANDBY_CALENDAR)
            choice(
                it, "Show", Prefs.STANDBY_SIDE, Prefs.STANDBY_CALENDAR,
                listOf(Prefs.STANDBY_CALENDAR to "Calendar", Prefs.STANDBY_WIDGET to "A widget of yours", Prefs.STANDBY_NOTHING to "Nothing, only the clock"),
            )
            if (side == Prefs.STANDBY_WIDGET) nav(it, "Widget", widgetName() ?: "None yet. Tap to choose one") { pickWidget() }
            if (side != Prefs.STANDBY_NOTHING) switch(it, "Clock on the right", null, Prefs.STANDBY_SWAP, false)
            if (side == Prefs.STANDBY_CALENDAR) slider(it, "Calendar size", Prefs.STANDBY_MONTH_SIZE, 100, 50, 100, "%", "Small", "Big")
        }
        if (prefs.getString(Prefs.STANDBY_SIDE, Prefs.STANDBY_CALENDAR) == Prefs.STANDBY_CALENDAR) {
            caption(list, "Calendar text colour")
            card(list) { colors(it, Prefs.STANDBY_MONTH_COLOR, Color.WHITE, StandbyLook.colors(Color.WHITE)) }
            caption(list, "Today's colour")
            card(list) { colors(it, Prefs.STANDBY_TODAY_COLOR, OneUi.BLUE, StandbyLook.colors(OneUi.BLUE)) }
        }
        caption(list, "Screen care")
        card(list) {
            switch(it, "Pixel shift", "Moves everything a few pixels each minute, so the clock doesn't burn into the screen", Prefs.STANDBY_SHIFT, true) { }
            if (prefs.getBoolean(Prefs.STANDBY_SHIFT, true)) slider(it, "How far", Prefs.STANDBY_SHIFT_RANGE, PixelShift.RANGE, 2, PixelShift.MAX, " dp", "Barely", "More")
        }
        tip(
            list,
            "Stand the phone on its side with the screen off and standby comes up by itself in a few seconds. It stays on the lock screen " +
                "at the lowest brightness, so the clock keeps running, and goes away when you pick the phone up. " +
                "Watching for the tilt uses some battery; \"When tilted and charging\" uses none off the charger. " +
                "The power button sends it away until you tilt the phone again.",
        )
        return scroll(list)
    }

    private fun editNote() {
        val field = android.widget.EditText(this).apply {
            setText(prefs.getString(Prefs.STANDBY_NOTE, ""))
            setSingleLine()
            filters = arrayOf(android.text.InputFilter.LengthFilter(60))
            setSelection(text.length)
        }
        val box = FrameLayout(this).apply {
            setPadding(px(22f), px(8f), px(22f), 0)
            addView(field)
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Your own text")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit().putString(Prefs.STANDBY_NOTE, field.text.toString().trim()).apply()
                show(stack[stack.size - 1], 0)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private val widgetHost by lazy { android.appwidget.AppWidgetHost(this, StandbyActivity.HOST_ID) }
    /** The id handed to the system's widget picker, until it answers. */
    private var pendingWidget = 0

    /** The system's own picker: it also grants us the right to show the chosen widget. */
    private fun pickWidget() {
        pendingWidget = widgetHost.allocateAppWidgetId()
        val i = Intent(android.appwidget.AppWidgetManager.ACTION_APPWIDGET_PICK)
            .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, pendingWidget)
        runCatching { startActivityForResult(i, REQUEST_WIDGET) }.onFailure {
            widgetHost.deleteAppWidgetId(pendingWidget)
            pendingWidget = 0
            android.widget.Toast.makeText(this, "This phone has no widget picker for apps", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun onWidgetResult(requestCode: Int, ok: Boolean, data: Intent?) {
        val id = data?.getIntExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, 0)?.takeIf { it != 0 } ?: pendingWidget
        if (id == 0) return
        val info = android.appwidget.AppWidgetManager.getInstance(this).getAppWidgetInfo(id)
        if (!ok || info == null) {
            widgetHost.deleteAppWidgetId(id)
            pendingWidget = 0
            return
        }
        if (requestCode == REQUEST_WIDGET && info.configure != null) {
            pendingWidget = id
            // Its own setup screen first. If it can't open, the widget is used as it is.
            val asked = runCatching { widgetHost.startAppWidgetConfigureActivityForResult(this, id, 0, REQUEST_WIDGET_SETUP, null) }
            if (asked.isSuccess) return
        }
        val old = prefs.getInt(Prefs.STANDBY_WIDGET_ID, 0)
        if (old != 0 && old != id) widgetHost.deleteAppWidgetId(old)
        prefs.edit().putInt(Prefs.STANDBY_WIDGET_ID, id).apply()
        pendingWidget = 0
        if (stack.isNotEmpty()) show(stack[stack.size - 1], 0)
    }

    private fun superPage(): View {
        val list = pageList()
        titleBar(list, "Super wallpaper")
        val has = SuperWallpaperService.videoFile(this).exists()
        card(list) {
            button(it, if (has) "Change video" else "Choose video") {
                val pick = Intent(Intent.ACTION_GET_CONTENT).setType("video/*")
                runCatching { startActivityForResult(pick, REQUEST_SUPER_VIDEO) }
            }
        }
        if (has) {
            card(list) {
                slider(it, "AOD frame", Prefs.SUPER_AOD, 15, 0, 60, "%", "First frame", "Later")
                slider(it, "Unlock point", Prefs.SUPER_SPLIT, 50, 5, 95, "%", "Early", "Late")
                switch(it, "Keep playing on the home screen", "The part after the unlock point loops; off holds its last frame", Prefs.SUPER_LOOP, true)
            }
            card(list) {
                button(it, if (SuperWallpaperService.linkedToAod(this)) "Playing on AOD too" else "Use on AOD too") {
                    Thread {
                        val ok = SuperWallpaperService.linkAod(this)
                        runOnUiThread {
                            android.widget.Toast.makeText(this, if (ok) "AOD now starts this wallpaper" else "Couldn't read the video", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }.start()
                }
                button(it, "Set as wallpaper") {
                    val set = Intent(android.app.WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).putExtra(
                        android.app.WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                        android.content.ComponentName(this, SuperWallpaperService::class.java),
                    )
                    runCatching { startActivity(set) }.onFailure {
                        runCatching { startActivity(Intent(android.app.WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)) }
                    }
                }
            }
        }
        // Super wallpaper ports (and any other live wallpaper) the user installed: apply one here.
        val ports = runCatching {
            packageManager.queryIntentServices(Intent(android.service.wallpaper.WallpaperService.SERVICE_INTERFACE), android.content.pm.PackageManager.GET_META_DATA)
        }.getOrDefault(emptyList())
            .filter { it.serviceInfo.packageName != packageName }
            .sortedBy { it.loadLabel(packageManager).toString().lowercase() }
        caption(list, "Installed live wallpapers and ports")
        card(list) { c ->
            if (ports.isEmpty()) {
                nav(c, "None found", "Install a super wallpaper port and it shows up here") {}
            }
            ports.forEach { r ->
                val si = r.serviceInfo
                val app = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(si.packageName, 0)).toString() }.getOrDefault(si.packageName)
                nav(c, r.loadLabel(packageManager).toString(), app) {
                    // Its AOD part goes to the AOD overlay when the port carries one.
                    Thread {
                        val linked = SuperWallpaperService.linkPortAod(this, si.packageName)
                        runOnUiThread {
                            android.widget.Toast.makeText(
                                this,
                                if (linked) "AOD set from this wallpaper" else "This port has no AOD picture of its own; choose one under Fullscreen AOD",
                                android.widget.Toast.LENGTH_LONG,
                            ).show()
                        }
                    }.start()
                    val set = Intent(android.app.WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).putExtra(
                        android.app.WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                        android.content.ComponentName(si.packageName, si.name),
                    )
                    runCatching { startActivity(set) }
                }
            }
        }
        tip(
            list,
            "AOD shows one frame of the video (the AOD frame slider picks it). Turn the screen on and the lock screen carries on from that frame to the unlock point. Unlock and it plays on into the home screen, so AOD, lock and home are one motion. " +
                "The unlock effect plays on top of the system's own unlock animation. " +
                "When you set it, choose Home and lock screens. The video stays on your phone; nothing is uploaded. Ports are their own apps: BetterUi lists and applies them, it doesn't ship any.",
        )
        return scroll(list)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_WIDGET || requestCode == REQUEST_WIDGET_SETUP) {
            onWidgetResult(requestCode, resultCode == RESULT_OK, data)
            return
        }
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val picture = StatusSlot.entries.getOrNull(requestCode - REQUEST_PICTURE)
        if (picture != null || requestCode == REQUEST_BATTERY_CHARGING || requestCode == REQUEST_BUDDY) {
            Thread {
                val ok = if (requestCode == REQUEST_BUDDY) Buddy.import(this, uri) else StatusOverlay.import(this, uri, picture ?: StatusSlot.BATTERY, picture == null)
                runOnUiThread {
                    if (ok) {
                        if (picture != null) prefs.edit().putBoolean(picture.on, true).apply()
                        if (requestCode == REQUEST_BUDDY) prefs.edit().putBoolean(Prefs.BUDDY_ON, true).putString(Prefs.BUDDY_WHO, Buddy.PICTURE).apply()
                    } else {
                        android.widget.Toast.makeText(this, "Couldn't use that picture", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    if (stack.isNotEmpty()) show(stack[stack.size - 1], 0)
                }
            }.start()
            return
        }
        if (requestCode == REQUEST_VORTEX_BG) {
            Thread {
                val ok = UnlockEffect.importBackground(this, uri)
                runOnUiThread {
                    if (!ok) android.widget.Toast.makeText(this, "Couldn't use that picture", android.widget.Toast.LENGTH_SHORT).show()
                    if (stack.isNotEmpty()) show(stack[stack.size - 1], 0)
                }
            }.start()
            return
        }
        if (requestCode == REQUEST_APP_BG) {
            Thread {
                val ok = AppTheme.importPicture(this, uri)
                runOnUiThread {
                    if (ok) {
                        prefs.edit().putString(Prefs.APP_BG, AppTheme.BG_PICTURE).apply()
                        // Same value as before still needs the new picture shown.
                        backdrop.reload()
                    } else {
                        android.widget.Toast.makeText(this, "Couldn't use that picture", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
            return
        }
        if (requestCode == REQUEST_SUPER_VIDEO) {
            Thread {
                val r = SuperWallpaperService.importVideo(this, uri)
                runOnUiThread {
                    if (r == SafeImport.Result.OK) show(::superPage, 0)
                    else android.widget.Toast.makeText(this, SafeImport.message(r, "video"), android.widget.Toast.LENGTH_LONG).show()
                }
            }.start()
            return
        }
        if (requestCode != REQUEST_AOD_IMAGE) return
        Thread {
            val ok = AodOverlay.importMedia(this, uri)
            runOnUiThread {
                if (ok) {
                    if (prefs.getBoolean(Prefs.AOD_ACK, false)) {
                        prefs.edit().putBoolean(Prefs.AOD_ENABLED, true).apply()
                    } else {
                        aodWarnings {
                            prefs.edit().putBoolean(Prefs.AOD_ACK, true).putBoolean(Prefs.AOD_ENABLED, true).apply()
                            show(::aodPage, 0)
                        }
                    }
                    show(::aodPage, 0)
                } else {
                    android.widget.Toast.makeText(this, "Couldn't use that file", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun lookPage(): View {
        val list = pageList()
        titleBar(list, "Look")
        previewCard(list)
        caption(list, "Island colour")
        card(list) {
            colors(it, Prefs.ISLAND_COLOR, Color.BLACK, intArrayOf(Color.BLACK, 0xFF1C1C1E.toInt(), 0xFF0B1A33.toInt(), 0xFF2A0F1C.toInt(), 0xFF0E2416.toInt(), 0xFF2B2B2B.toInt()))
        }
        caption(list, "Accent colour")
        card(list) {
            switch(it, "Album art colours", "The player takes the colours of the cover. Off, it uses the colour below", Prefs.ART_THEME, true)
            colors(it, Prefs.ISLAND_ACCENT, Color.WHITE, intArrayOf(Color.WHITE, 0xFF3E7BF6.toInt(), 0xFF34C759.toInt(), 0xFFFF9F0A.toInt(), 0xFFFF375F.toInt(), 0xFFBF5AF2.toInt()))
        }
        card(list) {
            switch(it, "Show album art", "On the side punch, the record and the pill", Prefs.SHOW_ART, true)
            slider(it, "Record size", Prefs.RECORD_SIZE, 100, 70, 140, "%")
        }
        caption(list, "Open island design")
        card(list) {
            switch(it, "Liquid glass player", "The open island shows the screen behind it, frosted and bent at the edges", Prefs.ISLAND_GLASS, true) { on ->
                // Glass needs the capture, and the capture is only there for the glass.
                if (!on && CaptureHub.running) CaptureService.stop(this)
                if (on && !CaptureHub.running) startGlass()
            }
            if (prefs.getBoolean(Prefs.ISLAND_GLASS, true)) {
                choice(
                    it, "Glass on", Prefs.ISLAND_GLASS_WHERE, Prefs.GLASS_OPEN,
                    listOf(Prefs.GLASS_OPEN to "The open island", Prefs.GLASS_ALWAYS to "Also the small pill: black over the camera, glass towards the sides"),
                )
                choice(
                    it, "Live glass refresh rate", Prefs.GLASS_FPS, "60",
                    listOf("60" to "60 fps (saves battery)", "90" to "90 fps", "120" to "120 fps (needs the screen at 120 Hz)"),
                )
                captureButton(it)
                nav(it, "Glass style", "Blur, refraction, reflection, rim and shadow") { open(::glassStylePage) }
            }
        }
        if (prefs.getBoolean(Prefs.ISLAND_GLASS, true)) glassPreviewCard(list, GlassPreview.Shape.OPEN)
        if (NativeBlur.possible) nativeBlurCard(list)
        tip(
            list,
            "Liquid glass needs Android's screen capture to see what's behind the island, so turning it on opens Android's prompt. " +
                "Android asks each time it starts, shows its recording icon, and stops it when the phone locks; until it runs, the open island is solid black. " +
                "Nothing is saved or sent. The punches and the small pill always stay pure black, so they read as part of the camera.",
        )
        return scroll(list)
    }

    /** The phone's own blur over the whole screen. Turning it on goes through the warnings. */
    private fun nativeBlurCard(list: LinearLayout) {
        caption(list, "Native blur (beta)")
        val on = prefs.getBoolean(Prefs.BLUR_ON, false)
        val engine = NativeBlur.engine(this)
        if (!on && engine == NativeBlur.Engine.NONE) {
            tip(
                list,
                "This phone isn't offering its blur to apps right now. Battery saver and \"Reduce transparency and blur\" (Accessibility settings) switch it off; " +
                    "some phones never allow it.",
            )
            return
        }
        card(list) {
            lateinit var sw: OneUiSwitch
            sw = OneUiSwitch(this).apply {
                setInitial(on)
                onChange = { checked ->
                    if (!checked) {
                        prefs.edit().putBoolean(Prefs.BLUR_ON, false).apply()
                        refreshPage()
                    } else {
                        sw.setInitial(false)
                        if (IslandAccessibilityService.instance == null) {
                            toast("Allow BetterUI Core in Accessibility first: see Permissions on the main page")
                        } else {
                            warnings(BLUR_WARNINGS, "Turn on Native blur") {
                                prefs.edit().putBoolean(Prefs.BLUR_ON, true).apply()
                                refreshPage()
                            }
                        }
                    }
                }
            }
            val row = rowBox { sw.toggle() }
            row.addView(
                titles("Blur the whole screen", when (engine) {
                    NativeBlur.Engine.ANDROID -> "Every app, live, with Android's own blur"
                    NativeBlur.Engine.SAMSUNG -> "Every app, live, with One UI's own blur"
                    NativeBlur.Engine.NONE -> "Paused: the phone has switched its blur off"
                }),
                LinearLayout.LayoutParams(0, -2, 1f),
            )
            row.addView(sw)
            it.addView(row)
            if (on) {
                slider(it, "Blur strength", Prefs.BLUR_STRENGTH, NativeBlur.STRENGTH, 5, 100, "%", "Soft", "Strong")
                slider(it, "Blur transparency", Prefs.BLUR_TRANSPARENCY, NativeBlur.TRANSPARENCY, 0, NativeBlur.TRANSPARENCY_MAX, "%", "Solid", "Clear")
            }
        }
        tip(
            list,
            "Can't see the screen? Press volume up and volume down together, or pull the \"Slide to turn blur off\" slider. " +
                "The slider shows for 15 seconds each time the blur comes on, so locking and unlocking the phone brings it back. " +
                "The lock screen is never blurred. The blur uses more battery.",
        )
    }

    private fun motionPage(): View {
        val list = pageList()
        titleBar(list, "Motion")
        previewCard(list)
        card(list) {
            slider(it, "Speed", Prefs.ISLAND_SPEED, 50, 0, 100, "", "Slow", "Fast")
            slider(it, "Bounciness", Prefs.ISLAND_BOUNCE, 50, 0, 100, "", "Calm", "Jelly")
        }
        caption(list, "Apps")
        card(list) {
            switch(it, "Apps go into the island", "Leave your player or a running stopwatch, and the app pours into the pill", Prefs.ISLAND_POUR, true)
        }
        tip(list, "For this it keeps a picture of that app and of your home screen in memory while you use them. Nothing is saved or sent, and it all goes when the screen turns off.")
        caption(list, "Dots")
        val pill = prefs.getString(Prefs.ISLAND_STYLE, Prefs.STYLE_PUNCH) == Prefs.STYLE_PILL
        card(list) {
            switch(it, "Split into dots", "With more than one thing going on, each of the others snaps off the pill as its own dot", Prefs.ISLAND_SPLIT, true)
            switch(it, "A dot for everything", "Torch, charging, screen recording, new notifications and toggles too, not only music, calls and timers", Prefs.ISLAND_DOT_ALL, true)
            slider(it, "Dot size", Prefs.ISLAND_DOT_SIZE, 100, 45, 100, "%", "Tiny", "Same as the pill")
            slider(it, "Personality", Prefs.ISLAND_SPLIT_PLAY, 70, 0, 100, "", "Calm", "Playful")
            slider(it, "Stretch", Prefs.ISLAND_SPLIT_STRETCH, 65, 0, 100, "", "Snaps early", "Stringy")
            slider(it, "Gap", Prefs.ISLAND_SPLIT_GAP, 7, 3, 16, " dp", "Close", "Far")
            if (pill) button(it, "Show me on the pill") {
                if (IslandAccessibilityService.instance?.demoSplit() != true) {
                    android.widget.Toast.makeText(this, "Turn the island on first", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
        tip(list, if (pill) "Tap a dot to bring it into the pill. Hold it to open its app. As many show as fit before your status icons, two at full size and three when smaller; the rest wait." else "These work in the Pill style. Change Style on the Island page to use it.")
        card(list) {
            slider(it, "Close the record after", Prefs.AUTO_CLOSE, 12, 4, 30, " s")
        }
        return scroll(list)
    }

    private fun eventsPage(): View {
        val list = pageList()
        titleBar(list, "Live events")
        card(list) {
            switch(it, "Music", "Punches or pill while something plays", Prefs.EV_MUSIC, true)
            switch(it, "Notifications", "Pops open with the app's icon, with its buttons", Prefs.EV_NOTIFICATIONS, true)
            switch(it, "Calls", "Answer or decline from the island, then a running clock", Prefs.EV_CALLS, true)
            switch(it, "Timers and stopwatches", "Time left, right next to the camera", Prefs.EV_TIMERS, true)
            switch(it, "Navigation", "Next turn from Maps and other navigation apps", Prefs.EV_NAVIGATION, true)
            switch(it, "Charging", "Battery level when you plug in", Prefs.EV_CHARGING, true)
            switch(it, "Volume", "A level bar while media plays and you change the volume", Prefs.EV_VOLUME, true)
            switch(it, "Live updates and progress", "Downloads, uploads and other progress from apps like Play Store or Telegram", Prefs.EV_PROGRESS, true)
            nav(it, "System events", "Unlock, battery, Wi-Fi, Bluetooth, sound, display, USB and more") { open(::systemEventsPage) }
        }
        card(list) {
            slider(it, "Keep notifications open for", Prefs.EV_DURATION, 4, 2, 8, " s")
        }
        tip(list, "Tap the small pill to open it, tap again to open the app. Long-press goes straight to the app. Silent notifications and Do not disturb are respected.")
        return scroll(list)
    }

    private fun torchPage(): View {
        val list = pageList()
        titleBar(list, "Torch")
        card(list) {
            nav(
                it, "Use BetterUI's own torch button",
                "In your control panel (quick settings), use \"Torch (fade)\" instead of the phone's Flashlight button. " +
                    if (Build.VERSION.SDK_INT >= 33) "Tap to add it" else "Open the panel, tap edit and drag it in",
            ) { addTorchTile() }
            nav(it, "Shake actions", shakeLabel()) { open(::shakePage) }
        }
        card(list) {
            switch(it, "Torch card", "Opens with the beam when the torch turns on. Slide on it to change the strength", Prefs.EV_FLASHLIGHT, true)
        }
        card(list) {
            switch(it, "Fade in and out", "On rises from the lowest strength, off falls back to it", Prefs.FLASH_FADE, true)
            slider(it, "Time per step", Prefs.FLASH_FADE_MS, 60, 20, 200, " ms", "Quick", "Slow")
        }
        tip(list, "The fade works from BetterUI's torch button, shake actions and the card. The phone's own Flashlight button flashes full first and turns off at once; Android doesn't let apps change that.")
        return scroll(list)
    }

    private fun shakeLabel(): String {
        fun action(key: String) = Actions.label(prefs.getString(key, null) ?: Actions.default(key))
        return listOfNotNull(
            if (prefs.getBoolean(Prefs.SHAKE_TORCH, false)) "Chop: " + action(Prefs.SHAKE_CHOP_ACTION) else null,
            if (prefs.getBoolean(Prefs.SHAKE_FLICK, false)) "Flick: " + action(Prefs.SHAKE_FLICK_ACTION) else null,
        ).joinToString(" · ").ifEmpty { "Chop or flick your phone for the torch and more" }
    }

    private fun shakePage(): View {
        val list = pageList()
        titleBar(list, "Shake actions")
        if (!isAccessibilityEnabled()) card(list) {
            nav(it, "Turn on Accessibility first", "You can try the moves here, but they do nothing without it") { open(::permissionsPage) }
        }
        fun demo(card: LinearLayout, g: ShakeSense.Gesture) = card.addView(GestureDemo(this, g), LinearLayout.LayoutParams(-1, -2))
        caption(list, "Chop chop")
        card(list) {
            demo(it, ShakeSense.Gesture.CHOP)
            switch(it, "Chop twice", "Two quick chops, with the phone held like an axe", Prefs.SHAKE_TORCH, false)
            action(it, "What it does", Prefs.SHAKE_CHOP_ACTION)
            again(it, Prefs.SHAKE_CHOP_ACTION)
            slider(it, "Sensitivity", Prefs.SHAKE_CHOP_SENSITIVITY, ShakeSense.sensitivity(prefs, Prefs.SHAKE_CHOP_SENSITIVITY), 0, 100, "", "Hard chops", "Light chops")
        }
        caption(list, "Flick")
        if (ShakeSense.hasGyro(this)) card(list) {
            demo(it, ShakeSense.Gesture.FLICK)
            switch(it, "Flick twice", "Twist your wrist out and back, two times quickly", Prefs.SHAKE_FLICK, false)
            action(it, "What it does", Prefs.SHAKE_FLICK_ACTION)
            again(it, Prefs.SHAKE_FLICK_ACTION)
            slider(it, "Sensitivity", Prefs.SHAKE_FLICK_SENSITIVITY, ShakeSense.sensitivity(prefs, Prefs.SHAKE_FLICK_SENSITIVITY), 0, 100, "", "Hard flicks", "Light flicks")
        } else tip(list, "This phone has no gyroscope, so it can't feel a flick.")
        caption(list, "Both")
        card(list) {
            switch(it, "Vibration", "Long when something turns on or opens, short when it turns off or closes", Prefs.SHAKE_BUZZ, true)
            switch(it, "Also with the screen off", "Only for the torch, and not in a pocket. Uses more battery", Prefs.SHAKE_SCREEN_OFF, false)
        }
        tip(list, "Do the same move again to turn the torch off, or use BetterUI's own torch button in your control panel. Running or a bumpy ride can set these off; choose a harder sensitivity if that happens. Android doesn't let an app fully close another one, so \"Close the app\" goes to the home screen.")
        return scroll(list)
    }

    /** For actions that open an app: whether the same move leaves it again, and how. */
    private fun again(card: LinearLayout, key: String) {
        if (!Actions.opensApp(prefs.getString(key, null) ?: Actions.default(key))) return
        switch(card, "Again to leave", "Do the same move while the app is open to close it or go back", key + Prefs.AGAIN_SUFFIX, true) { }
        if (prefs.getBoolean(key + Prefs.AGAIN_SUFFIX, true)) choice(
            card, "The second time", key + Prefs.AGAIN_HOW_SUFFIX, Prefs.AGAIN_CLOSE,
            listOf(Prefs.AGAIN_CLOSE to "Close the app", Prefs.AGAIN_BACK to "Go back a page"),
        )
    }

    /** Asks Android to put BetterUI's torch button in the control panel (Android 13 and up). */
    private fun addTorchTile() {
        val how = { toast("Open the control panel, tap edit and drag \"Torch (fade)\" in") }
        if (Build.VERSION.SDK_INT < 33) return how()
        runCatching {
            getSystemService(android.app.StatusBarManager::class.java).requestAddTileService(
                ComponentName(this, TorchTileService::class.java), "Torch (fade)",
                android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_torch),
                mainExecutor,
            ) { r ->
                when (r) {
                    android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> toast("Added to your control panel")
                    android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> toast("It's already in your control panel")
                    android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit
                    else -> how()
                }
            }
        }.onFailure { how() }
    }

    private fun toast(t: String) = android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_LONG).show()

    private fun systemEventsPage(): View {
        val list = pageList()
        titleBar(list, "System events")
        var group = ""
        var current: LinearLayout? = null
        for (d in SystemEvents.ALL) {
            if (d.group != group) {
                group = d.group
                caption(list, group)
                card(list) { current = it }
            }
            current?.let { switch(it, d.title, d.summary, Prefs.EV_SYS_PREFIX + d.id, true) }
        }
        tip(list, "Each pops the punches or the pill open for a moment. Nothing here needs root or extra permissions; headphones are seen through the audio system, so Bluetooth permission isn't needed.")
        return scroll(list)
    }

    private fun actionsPage(): View {
        val list = pageList()
        titleBar(list, "Quick actions")
        card(list) {
            action(it, "Tap", Prefs.ACTION_TAP)
            action(it, "Double tap", Prefs.ACTION_DOUBLE_TAP)
            action(it, "Long press", Prefs.ACTION_LONG_PRESS)
            action(it, "Swipe down", Prefs.ACTION_SWIPE_DOWN)
        }
        tip(list, "These work on the camera punch when the island isn't showing anything. While music or an event is in the island, taps control that instead. Any pop-up: pull it down to open it, flick it up or tap outside it to put it away.")
        return scroll(list)
    }

    private fun punchPage(): View {
        buildingPunchPage = true
        val list = pageList()
        titleBar(list, "Camera punch")
        caption(list, "Three cameras")
        card(list) {
            switch(it, "Always show all 3 punches", "With nothing playing they look like a triple camera", Prefs.ALWAYS_PUNCHES, false)
            switch(it, "Camera lens look", "Still, realistic lenses in the side punches when they're idle. Off: plain black", Prefs.LENS_ON, true)
            choice(it, "Lens style", Prefs.LENS_STYLE, Prefs.LENS_MAIN, listOf(Prefs.LENS_MAIN to "Wide", Prefs.LENS_TELE to "Telephoto", Prefs.LENS_SENSOR to "Depth sensor"))
            slider(it, "Lens size", Prefs.LENS_SIZE, 100, 50, 100, "%", "Small", "Fills the punch")
            slider(it, "Lens tint", Prefs.LENS_TINT, 50, 0, 100, "%", "Clear", "Coloured")
            colors(it, Prefs.LENS_COLOR, CameraLens.DEFAULT_COLOR, CameraLens.COLORS)
            switch(it, "Keep the big camera always on", "The middle camera stays bigger than the two beside it", Prefs.BIG_MAIN, false)
        }
        caption(list, "Bigger punch")
        card(list) {
            slider(it, "Size", Prefs.BIG_PUNCH, 0, 0, 40, "", "Real", "Big")
            button(it, "Revert to the real size") {
                prefs.edit().putInt(Prefs.BIG_PUNCH, 0).apply()
                show(stack[stack.size - 1], 0)
            }
        }
        caption(list, "Line up with the camera")
        card(list) {
            slider(it, "Size", Prefs.PUNCH_SCALE, 100, 70, 140, "%")
            slider(it, "Up / down", Prefs.PUNCH_OFFSET_Y, 0, -30, 30, " px")
            button(it, "Revert calibration") {
                prefs.edit().putInt(Prefs.PUNCH_SCALE, 100).putInt(Prefs.PUNCH_OFFSET_Y, 0).apply()
                show(stack[stack.size - 1], 0)
            }
        }
        tip(list, "While this page is open, a green ring shows the edge of the punch BetterUi draws and a red crosshair marks its centre, so you can line it up even on a black background. With a bigger punch, the orange ring is the calibrated camera hole. Changes show right away.")
        return scroll(list)
    }

    /** Pill style: keep it on screen, and its size and position around the camera. */
    private fun pillPage(): View {
        val list = pageList()
        titleBar(list, "Pill")
        previewCard(list)
        card(list) {
            switch(it, "Always show the pill", "It rests around the camera even with nothing playing", Prefs.PILL_ALWAYS, true)
        }
        caption(list, "Size")
        card(list) {
            slider(it, "Length", Prefs.PILL_WIDTH, 104, 60, 200, " dp", "Short", "Long")
            slider(it, "Height", Prefs.PILL_HEIGHT, 100, 80, 140, "%", "Slim", "Tall")
        }
        caption(list, "Position")
        card(list) {
            slider(it, "Left / right", Prefs.PILL_X, 0, -24, 24, " dp")
            slider(it, "Up / down", Prefs.PILL_Y, 0, -10, 10, " dp")
            button(it, "Reset size and position") {
                prefs.edit().putInt(Prefs.PILL_WIDTH, 104).putInt(Prefs.PILL_HEIGHT, 100).putInt(Prefs.PILL_X, 0).putInt(Prefs.PILL_Y, 0).apply()
                show(stack[stack.size - 1], 0)
            }
        }
        tip(list, "Changes show on the real pill right away. Keep the camera inside the pill so it stays hidden; moving it far to one side can uncover the camera hole. The open island always centres under the camera.")
        return scroll(list)
    }

    /** GlassLayer's glass style knobs, shared by the open island, the pill and the flashlight card. */
    private fun glassStylePage(): View {
        val list = pageList()
        titleBar(list, "Glass style")
        glassPreviewCard(list, GlassPreview.Shape.OPEN)
        card(list) {
            // Same knobs as GlassLayer's "Glass style" page, 0 to 200% (100% = its default look).
            slider(it, "Blur", Prefs.GLASS_BLUR, 100, 0, 200, "%")
            slider(it, "Refraction", Prefs.GLASS_REFRACT, 100, 0, 200, "%")
            slider(it, "Reflection", Prefs.GLASS_REFLECT, 100, 0, 200, "%")
            slider(it, "Rim", Prefs.GLASS_RIM, 100, 0, 200, "%")
            slider(it, "Shadow", Prefs.GLASS_SHADOW, 100, 0, 200, "%")
        }
        return scroll(list)
    }

    private fun permissionsPage(): View {
        val list = pageList()
        titleBar(list, "Permissions")
        caption(list, "Needed")
        card(list) {
            nav(it, "Allow restricted settings", "Apps not from the Play Store: first try turning on Accessibility (it says Restricted, tap OK). Then App info, ⋮, Allow restricted settings appears") {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            nav(it, "Notification access", allowed(isListenerEnabled()) + " · music, notifications, calls and timers") {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
            nav(it, "Accessibility", allowed(isAccessibilityEnabled()) + " · lets the island draw over the status bar. It doesn't read your screen.") {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        return scroll(list)
    }

    // ---- state helpers -----------------------------------------------------------------------

    private fun allowed(ok: Boolean) = if (ok) "Allowed" else "Not allowed"

    private fun permissions() = listOf(
        "listener" to isListenerEnabled(),
        "accessibility" to isAccessibilityEnabled(),
    )

    private fun statusLine(): String = when {
        !isAccessibilityEnabled() -> "Turn on Accessibility to start"
        !isListenerEnabled() -> "Allow notification access for music and events"
        !prefs.getBoolean(Prefs.ISLAND_ENABLED, true) -> "The island is off"
        else -> RUNNING
    }

    private fun eventsSummary(): String {
        val names = listOf(
            Prefs.EV_MUSIC to "Music", Prefs.EV_NOTIFICATIONS to "Notifications", Prefs.EV_CALLS to "Calls",
            Prefs.EV_TIMERS to "Timers", Prefs.EV_NAVIGATION to "Navigation", Prefs.EV_CHARGING to "Charging",
        ).filter { prefs.getBoolean(it.first, true) }.map { it.second }
        return if (names.isEmpty()) "Off" else names.joinToString(", ")
    }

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

    // ---- building blocks ---------------------------------------------------------------------

    private fun px(v: Float) = (v * dp).toInt()

    private fun pageList() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(9.6f), 0, px(9.6f), px(32f))
    }

    private fun scroll(list: LinearLayout) = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(list)
    }

    private fun text(t: String, size: Float, weight: Int, color: Int) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        typeface = Typeface.create(Typeface.DEFAULT, weight, false)
    }

    /** "‹  Title" at the top left, like One UI's sub-pages. */
    private fun titleBar(list: LinearLayout, title: String) {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8f), px(18f), px(8f), px(22f))
        }
        bar.addView(text("‹", 34f, 300, Color.WHITE).apply {
            setPadding(px(8f), 0, px(18f), px(4f))
            setOnClickListener { onBackPressed() }
        })
        bar.addView(text(title, 24f, 700, Color.WHITE))
        list.addView(bar)
    }

    private fun caption(list: LinearLayout, t: String) {
        list.addView(text(t, 13.5f, 600, 0x8CFFFFFF.toInt()).apply {
            letterSpacing = 0.02f
            setPadding(px(24f), px(10f), 0, px(8f))
        })
    }

    private fun tip(list: LinearLayout, t: String) {
        list.addView(text(t, 13.5f, 400, OneUi.SECONDARY).apply { setPadding(px(22f), px(4f), px(22f), px(16f)) })
    }

    /** A rounded #171719 card; rows added inside get dividers between them. */
    private fun card(list: LinearLayout, fill: (LinearLayout) -> Unit) {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = AppTheme.card(dp)
            setPadding(0, px(4f), 0, px(4f))
        }
        fill(c)
        // Dividers between rows, inset like One UI.
        var i = 1
        while (i < c.childCount) {
            c.addView(View(this).apply { setBackgroundColor(OneUi.DIVIDER) }, i, LinearLayout.LayoutParams(-1, 1).apply {
                leftMargin = px(22f)
                rightMargin = px(22f)
            })
            i += 2
        }
        list.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })
    }

    private fun rowBox(onClick: (() -> Unit)?) = LinearLayout(this).apply row@{
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(64f)
        setPadding(px(22f), px(14f), px(18f), px(14f))
        if (onClick != null) {
            isClickable = true
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x22FFFFFF),
                null,
                GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = AppTheme.radius * dp },
            )
            setOnClickListener { onClick() }
            pressIn(this)
        }
    }

    /**
     * A small press-in, like glass giving under the finger. It springs, so a tap shorter than the
     * press-in still dips and comes back in one movement.
     */
    private fun pressIn(v: View) {
        v.stateListAnimator = null
        v.setOnTouchListener(PressSpring())
    }

    /** [value]: the second line is the current setting, so it gets the accent; explanations stay grey. */
    private fun titles(title: String, summary: String?, value: Boolean = false): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(title, 17f, 500, Color.WHITE))
        if (!summary.isNullOrEmpty()) {
            addView(text(summary, 14f, 400, if (value) OneUi.SUMMARY else 0xA6FFFFFF.toInt()).apply {
                setPadding(0, px(3f), 0, 0)
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
            })
        }
    }

    private fun nav(card: LinearLayout, title: String, summary: String?, icon: String? = null, value: Boolean = false, onClick: () -> Unit) {
        val row = rowBox(onClick)
        if (icon != null) row.addView(IconTile(this, icon), LinearLayout.LayoutParams(px(36f), px(36f)).apply { rightMargin = px(16f) })
        row.addView(titles(title, summary, value), LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(row)
    }

    /** [then] runs after the change; the page is then rebuilt, for switches that other rows depend on. */
    private fun switch(card: LinearLayout, title: String, summary: String?, key: String, def: Boolean, then: ((Boolean) -> Unit)? = null) {
        val sw = OneUiSwitch(this).apply {
            setInitial(prefs.getBoolean(key, def))
            onChange = { on ->
                prefs.edit().putBoolean(key, on).apply()
                if (then != null) {
                    then(on)
                    // Once the knob has slid over; not if the user has left the page by then.
                    val page = current
                    postDelayed({ if (current === page) refreshPage() }, 260L)
                }
            }
        }
        val row = rowBox { sw.toggle() }
        row.addView(titles(title, summary), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(sw)
        card.addView(row)
    }

    private fun choice(card: LinearLayout, title: String, key: String, def: String, options: List<Pair<String, String>>, then: (() -> Unit)? = null) {
        val current = prefs.getString(key, def) ?: def
        val label = options.firstOrNull { it.first == current }?.second ?: options.first().second
        nav(card, title, label, value = true) {
            val idx = options.indexOfFirst { it.first == current }.coerceAtLeast(0)
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setSingleChoiceItems(options.map { it.second }.toTypedArray(), idx) { d, which ->
                    prefs.edit().putString(key, options[which].first).apply()
                    d.dismiss()
                    show(stack[stack.size - 1], 0)
                    then?.invoke()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun action(card: LinearLayout, title: String, key: String) {
        val current = prefs.getString(key, Actions.default(key)) ?: Actions.NONE
        var label = Actions.label(current)
        if (current == Actions.APP) {
            val pkg = prefs.getString(key + Prefs.ACTION_APP_SUFFIX, null)
            label = pkg?.let { p -> runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(p, 0)).toString() }.getOrNull() } ?: label
        }
        nav(card, title, label) {
            val ids = Actions.ALL
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setSingleChoiceItems(ids.map { Actions.label(it) }.toTypedArray(), ids.indexOf(current).coerceAtLeast(0)) { d, which ->
                    d.dismiss()
                    if (ids[which] == Actions.APP) {
                        pickApp { pkg ->
                            prefs.edit().putString(key, Actions.APP).putString(key + Prefs.ACTION_APP_SUFFIX, pkg).apply()
                            show(stack[stack.size - 1], 0)
                        }
                    } else {
                        prefs.edit().putString(key, ids[which]).apply()
                        show(stack[stack.size - 1], 0)
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun pickApp(onPick: (String) -> Unit) {
        val apps = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Choose an app")
            .setItems(apps.map { it.second }.toTypedArray()) { _, which -> onPick(apps[which].first) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun slider(
        card: LinearLayout,
        title: String,
        key: String,
        def: Int,
        min: Int,
        max: Int,
        unit: String,
        lowLabel: String? = null,
        highLabel: String? = null,
    ): OneUiSlider {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(22f), px(14f), px(18f), px(10f))
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(text(title, 18f, 500, Color.WHITE), LinearLayout.LayoutParams(0, -2, 1f))
        val valueText = text("", 15f, 500, OneUi.SUMMARY)
        head.addView(valueText)
        box.addView(head)
        val s = OneUiSlider(this, min, max)
        s.value = prefs.getInt(key, def)
        fun label(v: Int) {
            valueText.text = if (unit.isEmpty() && lowLabel != null) "$v" else "$v$unit"
        }
        label(s.value)
        s.onChange = {
            label(it)
            prefs.edit().putInt(key, it).apply()
        }
        box.addView(s, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6f) })
        if (lowLabel != null && highLabel != null) {
            val ends = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            ends.addView(text(lowLabel, 13f, 400, OneUi.SECONDARY), LinearLayout.LayoutParams(0, -2, 1f))
            ends.addView(text(highLabel, 13f, 400, OneUi.SECONDARY))
            box.addView(ends)
        }
        card.addView(box)
        return s
    }

    private fun colors(card: LinearLayout, key: String, def: Int, options: IntArray) {
        val box = FrameLayout(this).apply { setPadding(px(14f), px(8f), px(14f), px(8f)) }
        box.addView(ColorDots(this, options, prefs.getInt(key, def)) { prefs.edit().putInt(key, it).apply() }, FrameLayout.LayoutParams(-1, -2))
        card.addView(box)
    }

    /**
     * The AOD on/off switch. Turning it on goes through the warnings first; it stays off if they
     * are cancelled. Turning it off also resets them, so the next time asks again.
     */
    private fun aodSwitch(card: LinearLayout) {
        val on = prefs.getBoolean(Prefs.AOD_ENABLED, false) && prefs.getBoolean(Prefs.AOD_ACK, false)
        lateinit var sw: OneUiSwitch
        sw = OneUiSwitch(this).apply {
            setInitial(on)
            onChange = { checked ->
                if (!checked) {
                    prefs.edit().putBoolean(Prefs.AOD_ENABLED, false).putBoolean(Prefs.AOD_ACK, false).apply()
                } else {
                    sw.setInitial(false)
                    aodWarnings {
                        prefs.edit().putBoolean(Prefs.AOD_ACK, true).putBoolean(Prefs.AOD_ENABLED, true).apply()
                        sw.setInitial(true)
                        sw.checked = true
                    }
                }
            }
        }
        val row = rowBox { sw.toggle() }
        row.addView(titles("Show on Always On Display", "Only while the screen is in AOD, never while you use the phone"), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(sw)
        card.addView(row)
    }

    /** Starts or stops the screen capture that liquid glass (island, pill and flashlight card) sees through. */
    private fun captureButton(card: LinearLayout) {
        if (CaptureHub.running) {
            button(card, "Stop liquid glass") {
                CaptureService.stop(this)
            }
        } else {
            button(card, "Start liquid glass") { startGlass() }
        }
    }

    /** Android's own prompt for the capture; the page follows once it really runs. */
    private fun startGlass() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 3)
        }
        startActivity(Intent(this, CaptureConsentActivity::class.java))
    }

    /** A live island that moves with the current settings. */
    /**
     * Live liquid glass sample with a switch between the surfaces it dresses. It follows the
     * glass sliders as they move and needs no screen capture.
     */
    private fun glassPreviewCard(list: LinearLayout, start: GlassPreview.Shape) {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = AppTheme.card(dp)
            setPadding(px(10f), px(10f), px(10f), px(8f))
        }
        val preview = GlassPreview(this).apply { shape = start }
        c.addView(preview, LinearLayout.LayoutParams(-1, -2))
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, px(10f), 0, 0)
        }
        val views = ArrayList<TextView>()
        fun paint(sel: GlassPreview.Shape) {
            GlassPreview.Shape.values().forEachIndexed { i, s ->
                val on = s == sel
                views[i].setTextColor(if (on) Color.WHITE else OneUi.SECONDARY)
                views[i].background = GradientDrawable().apply {
                    cornerRadius = 18 * dp
                    setColor(if (on) AppTheme.withAlpha(AppTheme.accent.color, 150) else 0x14FFFFFF)
                }
            }
        }
        for (s in GlassPreview.Shape.values()) {
            val v = text(s.label, 13.5f, 600, OneUi.SECONDARY).apply {
                gravity = Gravity.CENTER
                setPadding(0, px(8f), 0, px(8f))
                setOnClickListener {
                    preview.shape = s
                    preview.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    paint(s)
                }
            }
            views += v
            chips.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = px(3f); rightMargin = px(3f) })
        }
        paint(start)
        c.addView(chips)
        list.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })
    }

    private fun previewCard(list: LinearLayout) {
        val c = FrameLayout(this).apply {
            background = AppTheme.card(dp)
            setPadding(0, px(8f), 0, px(8f))
        }
        c.addView(IslandPreview(this), FrameLayout.LayoutParams(-1, -2))
        list.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })
    }

    private fun creditsPage(): View {
        val list = pageList()
        titleBar(list, "Credits")
        caption(list, "Developers")
        card(list) {
            nav(it, "SuleTech", "The whole app, animations and system integrations, with the help of Claude · TikTok @s23plus_hype2323") {
                openLink(Links.TIKTOK)
            }
            nav(it, "S23_hype", "The liquid glass framework, and beta tester · TikTok @s23_hype55") {
                openLink("https://www.tiktok.com/@s23_hype55")
            }
        }
        caption(list, "Built on")
        card(list) {
            nav(it, "Lawnchair and AOSP Launcher3", "The launcher engine (Apache-2.0 / GPL-3.0)") {
                openLink("https://github.com/LawnchairLauncher/lawnchair")
            }
            nav(it, "GlassLayer by DrDisagree (Mahmud0808)", "Liquid glass shader the framework adapts (GPL-3.0)") {
                openLink("https://github.com/Mahmud0808/GlassLayer")
            }
            nav(it, "AndroidLiquidGlass by Kyant", "Liquid glass groundwork (Apache-2.0)") {
                openLink("https://github.com/Kyant0/AndroidLiquidGlass")
            }
        }
        tip(list, CoreUi.VERSION_LABEL + " · Open source under GPL-3.0 · No root · Never sold. Everything you see is drawn by the app; no artwork from any phone maker is included.")
        followCard(list)
        return scroll(list)
    }

    private fun vibe(kind: Int) {
        val v = getSystemService(android.os.Vibrator::class.java) ?: return
        val effect = when (kind) {
            0 -> android.os.VibrationEffect.createWaveform(longArrayOf(0, 60, 80, 60), -1) // warning
            1 -> android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_TICK) // countdown
            else -> android.os.VibrationEffect.createWaveform(longArrayOf(0, 30, 60, 120), -1) // turned on
        }
        runCatching { v.vibrate(effect) }
    }

    /**
     * Burn-in and beta warnings before full AOD turns on. Each one has a countdown before its
     * button works, and a buzz when it appears. [onAccept] runs only after both.
     */
    private fun aodWarnings(onAccept: () -> Unit) = warnings(
        listOf(
            Triple(
                "Screen burn-in",
                "AOD keeps your picture on the screen for hours. On an OLED panel a bright still image can leave a permanent ghost. " +
                    "Use Low or Medium brightness, keep Pixel shift on, and set a timeout if you leave the phone face up overnight.",
                5,
            ),
            Triple(
                "Beta feature",
                "The picture is drawn over Always On Display by an accessibility window. If it ever stays on top of your screen, " +
                    "tap Stop in its notification. It never takes your touches.",
                3,
            ),
        ),
        "Turn on Fullscreen AOD",
        onAccept,
    )

    /** Shows each step (title, text, seconds before its button works), then runs [onAccept]. */
    private fun warnings(steps: List<Triple<String, String, Int>>, turnOn: String, onAccept: () -> Unit) {
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xB3000000.toInt())
            isClickable = true
            alpha = 0f
        }
        host.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        scrim.animate().alpha(1f).setDuration(220).start()
        val handler = android.os.Handler(mainLooper)
        fun close() {
            handler.removeCallbacksAndMessages(null)
            scrim.animate().alpha(0f).setDuration(200).withEndAction { host.removeView(scrim) }.start()
        }
        fun step(i: Int) {
            scrim.removeAllViews()
            val (title, body, secs) = steps[i]
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GlassDrawable(30 * dp, dp, 0xE6151519.toInt())
                setPadding(px(24f), px(24f), px(24f), px(12f))
            }
            box.addView(text("!", 28f, 700, 0xFFFF9F0A.toInt()).apply { gravity = Gravity.CENTER })
            box.addView(text("${i + 1} of ${steps.size}  ·  $title", 20f, 700, Color.WHITE).apply {
                gravity = Gravity.CENTER
                setPadding(0, px(6f), 0, px(12f))
            })
            box.addView(text(body, 15f, 400, OneUi.SECONDARY))
            val ok = text("", 17f, 600, OneUi.SUMMARY).apply {
                gravity = Gravity.CENTER
                setPadding(0, px(18f), 0, px(14f))
            }
            val cancel = text("Cancel", 16f, 500, OneUi.SECONDARY).apply {
                gravity = Gravity.CENTER
                setPadding(0, px(6f), 0, px(10f))
                setOnClickListener { close() }
            }
            box.addView(ok, LinearLayout.LayoutParams(-1, -2))
            box.addView(cancel, LinearLayout.LayoutParams(-1, -2))
            scrim.addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
                leftMargin = px(22f)
                rightMargin = px(22f)
            })
            box.scaleX = 0.9f
            box.scaleY = 0.9f
            box.alpha = 0f
            Motion.spring(box, DynamicAnimation.SCALE_X, 1f, 0.38f, 0.2f)
            Motion.spring(box, DynamicAnimation.SCALE_Y, 1f, 0.38f, 0.2f)
            Motion.spring(box, DynamicAnimation.ALPHA, 1f, 0.25f)
            vibe(0)
            var left = secs
            val tick = object : Runnable {
                override fun run() {
                    if (left > 0) {
                        ok.text = "I understand ($left)"
                        ok.alpha = 0.4f
                        ok.setOnClickListener(null)
                        left--
                        handler.postDelayed(this, 1000L)
                        if (left < secs - 1) vibe(1)
                        return
                    }
                    ok.text = if (i == steps.size - 1) turnOn else "I understand"
                    ok.animate().alpha(1f).setDuration(200).start()
                    ok.setOnClickListener {
                        handler.removeCallbacksAndMessages(null)
                        if (i + 1 < steps.size) {
                            step(i + 1)
                        } else {
                            vibe(2)
                            close()
                            onAccept()
                        }
                    }
                }
            }
            tick.run()
        }
        step(0)
    }

    private fun button(card: LinearLayout, label: String, onClick: () -> Unit) {
        val row = rowBox(onClick)
        row.gravity = Gravity.CENTER
        row.addView(text(label, 17f, 600, OneUi.SUMMARY).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(row)
    }

    private companion object {
        const val RUNNING = "Running"
        const val REQUEST_AOD_IMAGE = 41
        const val REQUEST_SUPER_VIDEO = 42
        const val REQUEST_APP_BG = 43
        const val REQUEST_VORTEX_BG = 44
        const val REQUEST_WIDGET = 45
        /** Plus the place of the icon in StatusSlot. */
        const val REQUEST_PICTURE = 60
        const val REQUEST_BATTERY_CHARGING = 48
        const val REQUEST_BUDDY = 49
        const val REQUEST_WIDGET_SETUP = 46
        val BLUR_WARNINGS = listOf(
            Triple(
                "It covers everything",
                "The blur lies over every app, and text gets harder to read. Start with a low strength and a high transparency. " +
                    "To turn it off at any time, press volume up and volume down together, or pull the \"Slide to turn blur off\" slider that appears with it.",
                5,
            ),
            Triple(
                "Beta feature",
                "The phone has to blur the whole screen again on every frame. That uses more battery, can warm the phone up, and can make games and scrolling stutter. " +
                    "It never takes your touches, and it stays off the lock screen.",
                3,
            ),
        )
    }
}
