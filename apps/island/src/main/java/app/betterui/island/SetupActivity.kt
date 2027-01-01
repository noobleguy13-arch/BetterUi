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
 * BetterUI Core's settings, laid out like a phone's own Settings app: a big centred title, dark rounded cards, blue summaries,
 * switches and sliders of its own, and "‹ Title" sub-pages. Every change applies live.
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
    /** How far down each page under the open one was scrolled, to go back to that place. */
    private val places = ArrayList<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs.get(this)
        AppTheme.moveToSmoke(prefs)
        AppTheme.load(this)
        prefs.registerOnSharedPreferenceChangeListener(themeListener)
        window.statusBarColor = Kit.BG
        window.navigationBarColor = Kit.BG
        host = FrameLayout(this).apply {
            setBackgroundColor(Kit.BG)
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
        runCatching { android.app.WallpaperManager.getInstance(this).addOnColorsChangedListener(wallpaperColors, android.os.Handler(mainLooper)) }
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
        AppTheme.load(this)
        if (key == Prefs.APP_ACCENT || key == Prefs.APP_ACCENT_AUTO || key == Prefs.APP_ICON_MATCH) {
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

    /** A new wallpaper while the app is open: its colour moves over at once. */
    private val wallpaperColors = android.app.WallpaperManager.OnColorsChangedListener { _, _ -> followWallpaper() }

    private fun followWallpaper() {
        if (isDestroyed || !prefs.getBoolean(Prefs.APP_ACCENT_AUTO, false)) return
        val was = AppTheme.accent.color
        AppTheme.load(this)
        if (AppTheme.accent.color == was) return
        backdrop.reload()
        refreshPage()
    }

    /** The capture starts a moment after its prompt closes, when this page has already come back. */
    private val captureListener: () -> Unit = { refreshPage() }

    /** Rebuilds the page on show in place, when something it shows has changed. */
    private fun refreshPage() {
        if (stack.isNotEmpty() && !isDestroyed) show(stack[stack.size - 1], 0)
    }

    /** Only the language comes here (see the manifest): the page on show is rebuilt in it. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        Lang.reload()
        refreshPage()
    }

    override fun onStop() {
        super.onStop()
        music?.pause()
    }

    override fun onDestroy() {
        music?.let { it.onChange = {}; it.stop() }
        CaptureHub.removeStateListener(captureListener)
        runCatching { android.app.WallpaperManager.getInstance(this).removeOnColorsChangedListener(wallpaperColors) }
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
        followWallpaper()
        // Permission states may have changed while the user was in Settings.
        if (stack.isNotEmpty()) show(stack[stack.size - 1], 0)
    }

    /**
     * Back between pages. The app targets SDK 37, so on Android 16 predictive back is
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
            show(stack[stack.size - 1], -1, places.removeAt(places.size - 1))
        }
    }

    /** Back to the main page from any depth, at its top. */
    private fun goHome() {
        while (stack.size > 2) {
            stack.removeAt(stack.size - 1)
            places.removeAt(places.size - 1)
        }
        if (places.isNotEmpty()) places[0] = 0
        goBack()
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
            goBack()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun open(page: () -> View, animate: Boolean = true) {
        if (stack.isNotEmpty()) places += (current as? ScrollView)?.scrollY ?: 0
        stack += page
        show(page, if (animate) 1 else 0)
    }

    /** dir: 1 forward, -1 back, 0 in place. Pages slide a little and fade. */
    /** Set by [punchPage] while it builds, so the island can show its calibration guide. */
    private var buildingPunchPage = false

    /** Set by [musicPage] while it builds. */
    private var buildingMusicPage = false

    /** Set by [picturePage] while it builds, so that picture shows even without a connection. */
    private var editingPicture: StatusSlot? = null

    private fun show(page: () -> View, dir: Int, place: Int = 0) {
        syncBack()
        // The page on show, not one still on its way out: opening a second page quickly used to
        // pick the leaving one and leave the page in between stuck underneath.
        val old = current?.takeIf { it.parent === pages }
        buildingPunchPage = false
        buildingMusicPage = false
        editingPicture = null
        val v = page()
        // Its controls are gone with the page, so the music goes too.
        if (!buildingMusicPage) music?.pause()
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
                // As soon as it has a size, so it never shows at the top first.
                if (place > 0) v.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(p: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                        p.removeOnLayoutChangeListener(this)
                        p.scrollTo(0, place)
                    }
                })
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
        // A big centred title, about a third of the screen tall.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        header.addView(IslandPreview(this), LinearLayout.LayoutParams(-1, -2))
        header.addView(text("BetterUI Core", 34f, 700, Color.WHITE).apply {
            gravity = Gravity.CENTER
            letterSpacing = -0.02f
        })
        header.addView(text(tr(R.string.by_suletech_and_s23_hype), 13.5f, 400, 0x99FFFFFF.toInt()).apply {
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
            switch(it, "BetterUI Core", if (Prefs.master(prefs)) tr(R.string.on_turn_off_to_pause_every) else tr(R.string.everything_is_off_turn_on_to), Prefs.MASTER, true) { }
        }
        val missing = permissions().count { !it.second }
        if (missing > 0) {
            card(list) {
                nav(it, tr(R.string.finish_setting_up), Lang.plural(R.plurals.permissions_needed, missing), Icons.SHIELD) { open(::permissionsPage) }
            }
        }
        for (part in groups()) card(list) { c ->
            for (g in part) nav(c, g.title, g.contents, g.icon, state = g.only?.state) { g.only?.open?.invoke() ?: open({ groupPage(g.title) }) }
        }
        followCard(list)
        return scroll(list)
    }

    /**
     * A page inside a group. [contents] says what is on it; [state] is how it is set now, if that
     * can be said in a word or two.
     */
    private class Item(val title: String, val contents: String, val icon: String, val state: String? = null, val open: () -> Unit)

    /**
     * An area: a row of the main page. Its small text names every page in it, so the two can't
     * disagree. A feature with a single page is an area by itself ([only]) and opens at once.
     */
    private class Group(val title: String, val icon: String, val parts: List<Pair<String?, List<Item>>>, first: List<String> = emptyList(), val only: Item? = null) {
        val contents = only?.contents ?: (first + parts.flatMap { it.second }.map { it.title }).joinToString(", ")
    }

    private fun area(i: Item) = Group(i.title, i.icon, emptyList(), only = i)

    private fun page(title: Int, contents: Int, icon: String, state: String? = null, page: () -> View) =
        Item(tr(title), tr(contents), icon, state) { open(page) }

    /** Everything in the app, sorted: one list for each card of the main page. */
    private fun groups(): List<List<Group>> {
        val pill = Prefs.oneBody(prefs)
        // The two that need the Pill or Notch style say so instead of On.
        fun pillOnly(key: String) = if (pill) onOff(prefs.getBoolean(key, true)) else tr(R.string.pill_style_only)
        val island = Group(
            tr(R.string.island), Icons.PUNCHES,
            listOf(
                tr(R.string.how_it_looks) to listOfNotNull(
                    if (Prefs.notch(prefs)) page(
                        R.string.notch_size, R.string.in_notch, Icons.TUNE,
                        if (prefs.getBoolean(Prefs.NOTCH_ALWAYS, true)) tr(R.string.notch_size_now, prefs.getInt(Prefs.NOTCH_WIDTH, Prefs.NOTCH_WIDTH_DEFAULT), prefs.getInt(Prefs.NOTCH_HEIGHT, Prefs.NOTCH_HEIGHT_DEFAULT)) else tr(R.string.only_when_something_is_on), ::notchPage,
                    ) else if (pill) page(
                        R.string.pill_size_and_position, R.string.in_pill, Icons.TUNE,
                        if (prefs.getBoolean(Prefs.PILL_ALWAYS, true)) tr(R.string.always_shown_dp_long, prefs.getInt(Prefs.PILL_WIDTH, 104)) else tr(R.string.only_when_something_is_on), ::pillPage,
                    ) else null,
                    page(R.string.look, R.string.in_look, Icons.PALETTE, page = ::lookPage),
                    page(R.string.motion, R.string.in_motion, Icons.MOTION, tr(R.string.speed_bounciness, prefs.getInt(Prefs.ISLAND_SPEED, 50), prefs.getInt(Prefs.ISLAND_BOUNCE, 50)), ::motionPage),
                    page(R.string.camera_punch, R.string.in_camera_punch, Icons.PUNCHES, page = ::punchPage),
                ),
                tr(R.string.what_it_shows) to listOf(
                    page(R.string.live_events, R.string.in_live_events, Glyphs.BOLT, eventsState(), ::eventsPage),
                    page(R.string.apps_into_the_island, R.string.in_apps_into_the_island, Glyphs.DOWNLOAD, pillOnly(Prefs.ISLAND_POUR), ::pourPage),
                    page(R.string.dots, R.string.in_dots, Icons.SPLIT, pillOnly(Prefs.ISLAND_SPLIT), ::dotsPage),
                ),
                tr(R.string.what_your_touch_does) to listOf(
                    page(R.string.quick_actions, R.string.in_quick_actions, Icons.TOUCH, tr(R.string.double_tap, Actions.label(prefs.getString(Prefs.ACTION_DOUBLE_TAP, Actions.default(Prefs.ACTION_DOUBLE_TAP))!!)), ::actionsPage),
                ),
            ),
            listOf(tr(R.string.style)),
        )
        val screen = Group(
            tr(R.string.screen), Icons.IMAGE,
            listOf(
                null to listOf(
                    page(R.string.aod_title, R.string.in_aod, Glyphs.MOON, onOff(prefs.getBoolean(Prefs.AOD_ENABLED, false)), ::aodPage),
                    page(R.string.super_wallpaper, R.string.in_super_wallpaper, Icons.IMAGE, if (SuperWallpaperService.videoFile(this).exists()) tr(R.string.your_video_lock_to_home) else null, ::superPage),
                    page(R.string.parallax_wallpaper, R.string.in_parallax, Icons.LAYERS, onOff(Parallax.inUse(this)), ::parallaxPage),
                    page(R.string.standby, R.string.in_standby, Glyphs.TIMER, standbyLabel(), ::standbyPage),
                ),
            ),
        )
        val animations = Group(
            tr(R.string.animations), Icons.MOTION,
            listOf(
                null to listOf(
                    page(R.string.unlock_animation, R.string.in_unlock, Icons.LOCK_OPEN, unlockLabel(), ::unlockPage),
                    page(R.string.charge_animation, R.string.in_charge, Symbols.BATTERY_CHARGING_FULL, chargeLabel(), ::chargePage),
                ),
            ),
        )
        val haptic = area(page(R.string.mh_title, R.string.in_music, Glyphs.VIBRATE, page = ::musicPage))
        val torch = area(page(R.string.torch, R.string.in_torch, Glyphs.TORCH, page = ::torchPage))
        val shake = area(page(R.string.shake_actions, R.string.in_shake, Icons.SHAKE, shakeLabel(), ::shakePage))
        val icons = area(page(R.string.status_icons, R.string.in_status_icons, Glyphs.BATTERY, picturesLabel(), ::picturesPage))
        val companion = area(page(R.string.companion, R.string.in_companion, Glyphs.HEART, onOff(prefs.getBoolean(Prefs.BUDDY_ON, false)), ::buddyPage))
        val trackpad = area(page(R.string.trackpad, R.string.in_trackpad, Icons.TRACKPAD, trackpadLabel(), ::trackpadPage))
        val app = Group(
            tr(R.string.this_app), Icons.BRUSH,
            listOf(
                null to listOf(
                    page(R.string.customize_app, R.string.in_customize, Icons.BRUSH, AppTheme.STYLES.first { s -> s.first == AppTheme.style }.second + " · " + AppTheme.accent.name, ::customizePage),
                    page(R.string.permissions, R.string.in_permissions, Icons.SHIELD, tr(R.string.of_allowed, permissions().count { it.second }, permissions().size), ::permissionsPage),
                ),
            ),
            if (Lang.available().size > 1) listOf(tr(R.string.language)) else emptyList(),
        )
        val help = Group(
            tr(R.string.help_and_about), Icons.INFO,
            listOf(
                tr(R.string.help) to listOf(
                    page(R.string.whats_new, R.string.in_whats_new, Icons.INFO, page = ::changelogPage),
                    Item(tr(R.string.report_a_problem), tr(R.string.opens_a_bug_report_on_github), Icons.BUG) { openLink("https://github.com/noobleguy13-arch/BetterUi/issues/new") },
                    page(R.string.diagnostic_log, R.string.in_diagnostic_log, Glyphs.EDIT, page = ::logPage),
                ),
                tr(R.string.about) to listOf(
                    page(R.string.privacy_policy, R.string.in_privacy, Icons.SHIELD, page = ::privacyPage),
                    page(R.string.credits, R.string.the_people_behind_betterui_core, Glyphs.HEART, page = ::creditsPage),
                    Item(tr(R.string.about_betterui_core), tr(R.string.version_open_source_gpl_3_0, runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""), Icons.INFO) { openLink("https://github.com/noobleguy13-arch/BetterUi") },
                ),
            ),
        )
        return listOf(listOf(island), listOf(screen, animations), listOf(haptic), listOf(torch, shake, trackpad), listOf(icons, companion), listOf(app, help))
    }

    /** One group, opened: its pages, each with what is in it and how it is set. Read again each time it shows. */
    private fun groupPage(title: String): View {
        val g = groups().flatten().firstOrNull { it.title == title }
        // Only after a language change, when the title it was opened by is gone.
            ?: return mainPage()
        val list = pageList()
        titleBar(list, g.title)
        if (title == tr(R.string.island)) {
            previewCard(list)
            card(list) {
                switch(it, tr(R.string.dynamic_punch), tr(R.string.the_island_around_your_camera), Prefs.ISLAND_ENABLED, true)
                choice(
                    it, tr(R.string.style), Prefs.ISLAND_STYLE, Prefs.STYLE_PUNCH,
                    listOf(Prefs.STYLE_PUNCH to tr(R.string.camera_punches), Prefs.STYLE_PILL to tr(R.string.pill), Prefs.STYLE_NOTCH to tr(R.string.notch_for_tablets)),
                )
            }
        }
        if (title == tr(R.string.this_app) && Lang.available().size > 1) card(list) { languageRow(it) }
        for ((name, items) in g.parts) {
            if (name != null) caption(list, name)
            card(list) { c -> for (i in items) nav(c, i.title, i.contents, i.icon, state = i.state, onClick = i.open) }
        }
        return scroll(list)
    }

    private fun onOff(on: Boolean) = if (on) tr(R.string.on) else tr(R.string.off)

    /** The log that bug reports need. It covers the whole app, not only Fullscreen AOD. */
    private fun logPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.diagnostic_log))
        card(list) {
            button(it, tr(R.string.copy_diagnostic_log)) {
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("BetterUi AOD log", AodLog.text(this).ifEmpty { tr(R.string.empty) }))
                android.widget.Toast.makeText(this, tr(R.string.log_copied_paste_it_into_your), android.widget.Toast.LENGTH_SHORT).show()
            }
            button(it, tr(R.string.clear_log)) {
                AodLog.clear(this)
                android.widget.Toast.makeText(this, tr(R.string.log_cleared), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        tip(list, tr(R.string.diagnostic_log_about))
        return scroll(list)
    }

    /** What's new in this version, and only that. Seen once it has been opened, so it comes up by itself once. */
    private fun changelogPage(): View {
        prefs.edit().putInt(Prefs.CHANGELOG_SEEN, Changelog.LATEST).apply()
        val list = pageList()
        titleBar(list, tr(R.string.whats_new))
        caption(list, Changelog.ALL.first().title)
        updateNotes(list, Changelog.ALL.first())
        card(list) { button(it, tr(R.string.continue_label)) { onBackPressed() } }
        card(list) {
            nav(it, tr(R.string.earlier_updates), Changelog.ALL.drop(1).take(3).joinToString(", ") { u -> u.title }, Glyphs.REWIND) { open(::earlierPage) }
        }
        followCard(list)
        return scroll(list)
    }

    /** The updates before this one, each with its pictures and what it brought in small text. */
    private fun earlierPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.earlier_updates))
        card(list) {
            for (u in Changelog.ALL.drop(1)) {
                val names = u.notes.map { n -> tr(n.title) }
                val more = names.size - 5
                val text = names.take(5).joinToString(", ") + if (more > 0) " " + tr(R.string.and_more, more) else ""
                val row = rowBox { open({ updatePage(u) }) }
                row.setPadding(px(14f), px(12f), px(14f), px(12f))
                row.addView(FeatureShot(this, u.notes.map { n -> n.shot }, 54f), LinearLayout.LayoutParams(px(98f), -2).apply { rightMargin = px(14f) })
                row.addView(titles(u.title, text), LinearLayout.LayoutParams(0, -2, 1f))
                it.addView(row)
            }
        }
        return scroll(list)
    }

    private fun updatePage(u: Changelog.Update): View {
        val list = pageList()
        titleBar(list, u.title)
        updateNotes(list, u)
        return scroll(list)
    }

    /** A card for each note: a moving picture of it, what it is, and a tap away its setting. */
    private fun updateNotes(list: LinearLayout, u: Changelog.Update) {
        tip(list, tr(R.string.tap_one_to_open_it))
        for (n in u.notes) {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = AppTheme.card(dp)
                setPadding(px(10f), px(10f), px(10f), px(16f))
                isClickable = true
                foreground = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(0x22FFFFFF), null,
                    GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = AppTheme.radius * dp },
                )
                setOnClickListener { goTo(n.dest) }
                pressIn(this)
            }
            c.addView(FeatureShot(this, n.shot), LinearLayout.LayoutParams(-1, -2))
            val new = n.kind == Changelog.Kind.NEW
            c.addView(text(tr(n.kind.label), 12f, 600, Color.WHITE).apply {
                setPadding(px(10f), px(3f), px(10f), px(3f))
                background = GradientDrawable().apply {
                    setColor(if (new) AppTheme.accent.color else 0x26FFFFFF)
                    cornerRadius = 20 * dp
                }
            }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(px(12f), px(14f), 0, 0) })
            c.addView(text(tr(n.title), 18f, 600, Color.WHITE).apply { setPadding(px(12f), px(8f), px(12f), 0) })
            c.addView(text(tr(n.text), 14f, 400, 0xA6FFFFFF.toInt()).apply { setPadding(px(12f), px(4f), px(12f), 0) })
            c.addView(text(tr(R.string.open_page, tr(n.dest.title)), 14f, 500, Kit.SUMMARY).apply { setPadding(px(12f), px(10f), px(12f), 0) })
            list.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })
        }
    }

    private fun goTo(d: Changelog.Dest) = when (d) {
        Changelog.Dest.HOME -> goHome()
        Changelog.Dest.EARLIER -> open(::earlierPage)
        Changelog.Dest.LOG -> open(::logPage)
        Changelog.Dest.ISLAND -> open({ groupPage(tr(R.string.island)) })
        Changelog.Dest.LOOK -> open(::lookPage)
        Changelog.Dest.MOTION -> open(::motionPage)
        Changelog.Dest.PUNCH -> open(::punchPage)
        Changelog.Dest.EVENTS -> open(::eventsPage)
        Changelog.Dest.POUR -> open(::pourPage)
        Changelog.Dest.POUR_APPS -> open(::pourAppsPage)
        Changelog.Dest.DOTS -> open(::dotsPage)
        Changelog.Dest.PARALLAX -> open(::parallaxPage)
        Changelog.Dest.CHARGE -> open(::chargePage)
        Changelog.Dest.AOD -> open(::aodPage)
        Changelog.Dest.STANDBY -> open(::standbyPage)
        Changelog.Dest.STATUS -> open(::picturesPage)
        Changelog.Dest.BUDDY -> open(::buddyPage)
        Changelog.Dest.TORCH -> open(::torchPage)
        Changelog.Dest.SHAKE -> open(::shakePage)
        Changelog.Dest.MUSIC -> open(::musicPage)
        Changelog.Dest.TRACKPAD -> open(::trackpadPage)
        Changelog.Dest.CUSTOMIZE -> open(::customizePage)
        Changelog.Dest.CREDITS -> open(::creditsPage)
        Changelog.Dest.PRIVACY -> open(::privacyPage)
    }

    /** A moving picture of what a page is about, at its top. */
    private fun shotCard(list: LinearLayout, shot: Shot) {
        list.addView(FeatureShot(this, shot), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })
    }

    /** Where to find SuleTech, at the bottom of the main page, What's new and Credits. */
    private fun followCard(list: LinearLayout) {
        caption(list, tr(R.string.follow_suletech))
        card(list) {
            nav(it, "TikTok", "@s23plus_hype2323", Glyphs.NOTE, value = true) { openLink(Links.TIKTOK) }
        }
    }

    private fun openLink(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    private val unlockEffects get() = listOf(
        Prefs.UNLOCK_NONE to tr(R.string.none),
        Prefs.UNLOCK_FINGERPRINT to tr(R.string.fingerprint_vortex),
        Prefs.UNLOCK_FADE to tr(R.string.fade_from_dark),
        Prefs.UNLOCK_IRIS to tr(R.string.iris_from_the_fingerprint),
        Prefs.UNLOCK_CURTAIN to tr(R.string.curtain_lift),
        Prefs.UNLOCK_GLOW to tr(R.string.glow),
    )

    private fun unlockLabel(): String {
        val k = prefs.getString(Prefs.UNLOCK_EFFECT, Prefs.UNLOCK_NONE) ?: Prefs.UNLOCK_NONE
        return if (k == Prefs.UNLOCK_NONE) tr(R.string.off) else unlockEffects.firstOrNull { it.first == k }?.second ?: ""
    }

    /**
     * The unlock effects, on a page of their own: they used to sit at the bottom of Super
     * wallpaper, where nobody looked for them. Only the settings the chosen effect uses are shown.
     */
    private fun unlockPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.unlock_animation))
        shotCard(list, Shot.UNLOCK)
        val k = prefs.getString(Prefs.UNLOCK_EFFECT, Prefs.UNLOCK_NONE) ?: Prefs.UNLOCK_NONE
        card(list) {
            choice(it, tr(R.string.effect), Prefs.UNLOCK_EFFECT, Prefs.UNLOCK_NONE, unlockEffects)
        }
        if (k != Prefs.UNLOCK_NONE) {
            caption(list, tr(R.string.timing))
            card(list) {
                val base = UnlockEffect.durationOf(k)
                slider(
                    it, tr(R.string.duration), Prefs.UNLOCK_DURATION_PREFIX + k, durationMs(this, k, base).toInt(),
                    (base / 2).toInt(), (base * 2).toInt(), tr(R.string.unit_ms), tr(R.string.quicker), tr(R.string.longer),
                )
                choice(it, tr(R.string.easing), Prefs.UNLOCK_CURVE, UnlockCurve.LINEAR, UnlockCurve.choices)
                if (prefs.getString(Prefs.UNLOCK_CURVE, UnlockCurve.LINEAR) == UnlockCurve.CUSTOM) {
                    slider(it, tr(R.string.start_handle_time), Prefs.UNLOCK_CURVE_X1, 25, 0, 100, "%")
                    slider(it, tr(R.string.start_handle_progress), Prefs.UNLOCK_CURVE_Y1, 10, 0, 100, "%")
                    slider(it, tr(R.string.end_handle_time), Prefs.UNLOCK_CURVE_X2, 25, 0, 100, "%")
                    slider(it, tr(R.string.end_handle_progress), Prefs.UNLOCK_CURVE_Y2, 100, 0, 100, "%")
                }
            }
            tip(
                list,
                tr(R.string.easing_bends_the_effects_own_timeline),
            )
        }
        if (k == Prefs.UNLOCK_FINGERPRINT) {
            caption(list, tr(R.string.look))
            card(list) {
                slider(it, tr(R.string.intensity), Prefs.UNLOCK_INTENSITY, 100, 25, 200, "%", tr(R.string.subtle), tr(R.string.dramatic))
                slider(it, tr(R.string.twist_amount), Prefs.UNLOCK_TWIST, 100, 0, 300, "%", tr(R.string.no_twist), tr(R.string.tight_spiral))
                slider(it, tr(R.string.rim_light), Prefs.UNLOCK_RIM, 100, 0, 200, "%", tr(R.string.none), tr(R.string.bright))
                slider(it, tr(R.string.halo_glow), Prefs.UNLOCK_HALO, 100, 0, 200, "%", tr(R.string.none), tr(R.string.strong))
                slider(it, tr(R.string.swirl_streaks), Prefs.UNLOCK_SWIRL, 100, 0, 300, "%", tr(R.string.none), tr(R.string.bold))
                slider(it, tr(R.string.colour_fringe), Prefs.UNLOCK_FRINGE, 100, 0, 300, "%", tr(R.string.clean), tr(R.string.prism))
                slider(it, tr(R.string.glass_rim_width), Prefs.UNLOCK_BAND, 100, 50, 200, "%", tr(R.string.thin), tr(R.string.wide))
                slider(it, tr(R.string.bubble_size), Prefs.UNLOCK_SIZE, 100, 50, 150, "%", tr(R.string.small), tr(R.string.large))
            }
        }
        if (k != Prefs.UNLOCK_NONE) {
            card(list) {
                button(it, tr(R.string.reset_to_default)) {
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
                slider(it, tr(R.string.fingerprint_sensor_height), Prefs.UNLOCK_SENSOR_Y, 83, 60, 95, "%", tr(R.string.higher), tr(R.string.lower))
                if (k == Prefs.UNLOCK_FINGERPRINT) {
                    switch(
                        it, tr(R.string.bubble_on_touch_experimental),
                        tr(R.string.the_bubble_starts_as_the_finger),
                        Prefs.UNLOCK_TOUCH_BUBBLE, false,
                    )
                }
            }
            if (k == Prefs.UNLOCK_FINGERPRINT) {
                val hasBg = prefs.getLong(Prefs.UNLOCK_BG_VERSION, 0L) != 0L && UnlockEffect.bgFile(this).exists()
                caption(list, tr(R.string.wallpaper_to_twist))
                card(list) {
                    button(it, if (hasBg) tr(R.string.change_wallpaper_picture) else tr(R.string.choose_your_wallpaper_picture)) {
                        val pick = if (Build.VERSION.SDK_INT >= 33) {
                            Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*")
                        } else {
                            Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                        }
                        runCatching { startActivityForResult(pick, REQUEST_VORTEX_BG) }
                    }
                    if (hasBg) {
                        button(it, tr(R.string.remove_picture)) {
                            UnlockEffect.clearBackground(this)
                            show(::unlockPage, 0)
                        }
                    }
                }
                tip(
                    list,
                    tr(R.string.unlocking_straight_from_aod_leaves_no),
                )
            }
        }
        tip(
            list,
            tr(R.string.the_effect_plays_on_top_of),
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
        header.addView(text(tr(R.string.welcome), 32f, 400, Color.WHITE).apply { gravity = Gravity.CENTER })
        header.addView(text(CoreUi.VERSION_LABEL, 14f, 400, Kit.SECONDARY).apply {
            gravity = Gravity.CENTER
            setPadding(0, px(6f), 0, 0)
        })
        list.addView(header, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(20f); bottomMargin = px(24f) })
        if (Lang.available().size > 1) card(list) { languageRow(it) }
        tip(list, tr(R.string.tap_any_section_for_a_quick))

        expander(list, tr(R.string.overview), tr(R.string.what_betterui_core_does)) { c ->
            c.addView(FrameLayout(this).apply {
                addView(IslandPreview(this@SetupActivity), FrameLayout.LayoutParams(-1, -2))
            })
            step(c, 1, tr(R.string.dynamic_punch), tr(R.string.your_camera_hole_comes_alive_music))
            step(c, 2, tr(R.string.live_events), tr(R.string.calls_timers_charging_and_screen_recording))
            step(c, 3, tr(R.string.super_wallpaper_and_fullscreen_aod), tr(R.string.your_own_live_wallpaper_and_your))
            step(c, 4, tr(R.string.no_root), tr(R.string.everything_works_with_normal_android_permissions))
        }
        expander(list, tr(R.string.how_to_give_permissions), tr(if (fromStore) R.string.two_steps else R.string.four_steps_about_a_minute)) { c ->
            if (fromStore) {
                step(c, 1, tr(R.string.accessibility), tr(R.string.back_to_installed_apps_betterui_core))
                welcomeButton(c, tr(R.string.open_accessibility)) { askAccessibility() }
            } else {
                step(c, 1, tr(R.string.try_accessibility_first), tr(R.string.installed_apps_betterui_core_tap_the))
                welcomeButton(c, tr(R.string.open_accessibility)) { askAccessibility() }
                step(c, 2, tr(R.string.allow_restricted_settings), tr(R.string.now_open_app_info_tap_the))
                welcomeButton(c, tr(R.string.open_app_info)) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
                step(c, 3, tr(R.string.accessibility_again), tr(R.string.back_to_installed_apps_betterui_core))
                welcomeButton(c, tr(R.string.open_accessibility)) { askAccessibility() }
            }
            step(c, if (fromStore) 2 else 4, tr(R.string.notification_access), tr(R.string.lets_the_island_see_music_calls))
            welcomeButton(c, tr(R.string.open_notification_access)) { askNotifications() }
        }
        expander(list, tr(R.string.how_to_use), tr(R.string.taps_and_swipes_on_the_island)) { c ->
            step(c, 1, tr(R.string.tap_the_camera), tr(R.string.with_music_playing_a_record_drops))
            step(c, 2, tr(R.string.swipe_across_the_island), tr(R.string.right_for_the_next_song_left))
            step(c, 3, tr(R.string.torch_and_recording), tr(R.string.when_something_runs_the_right_punch))
            step(c, 4, tr(R.string.make_it_yours), tr(R.string.look_motion_live_events_and_quick))
        }
        expander(list, tr(R.string.make_it_yours), tr(R.string.style_colour_and_liquid_glass_for)) { c ->
            appLookRows(c)
        }
        expander(list, tr(R.string.credits), tr(R.string.who_made_this)) { c ->
            step(c, 1, "SuleTech", tr(R.string.the_whole_app_animations_and_system))
            step(c, 2, "S23_hype", tr(R.string.the_liquid_glass_framework_and_beta))
            welcomeButton(c, tr(R.string.licences)) { open(::licencesPage) }
        }

        card(list) { nav(it, tr(R.string.privacy_policy), tr(R.string.in_privacy), Icons.SHIELD) { open(::privacyPage) } }

        // Let's go.
        val go = TextView(this).apply {
            text = tr(R.string.lets_go)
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
                places.clear()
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
        val arrow = text("›", 24f, 300, Kit.SECONDARY).apply { rotation = if (wasOpen) 90f else 0f }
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
        t.addView(text(body, 14f, 400, Kit.SECONDARY).apply { setPadding(0, px(3f), 0, 0) })
        row.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        c.addView(row)
    }

    private fun welcomeButton(c: LinearLayout, label: String, onClick: () -> Unit) {
        c.addView(text(label, 15f, 600, Kit.SUMMARY).apply {
            setPadding(px(64f), px(2f), px(22f), px(12f))
            setOnClickListener { onClick() }
        })
    }

    /** The app's own look: style, colour (and icon), background, fluid glass. */
    private fun customizePage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.customize_app))
        list.addView(FrameLayout(this).apply {
            background = AppTheme.card(dp)
            setPadding(0, px(8f), 0, px(8f))
            addView(IslandPreview(this@SetupActivity), FrameLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })
        card(list) { appLookRows(it) }
        caption(list, tr(R.string.background))
        card(list) {
            choice(
                it, tr(R.string.background), Prefs.APP_BG, AppTheme.BG_SMOKE,
                listOf(
                    AppTheme.BG_SMOKE to tr(R.string.smoke),
                    AppTheme.BG_SILK to tr(R.string.silk_in_your_colour),
                    AppTheme.BG_BOKEH to tr(R.string.city_bokeh),
                    AppTheme.BG_NIGHT to tr(R.string.night),
                    AppTheme.BG_AURORA to tr(R.string.aurora),
                    AppTheme.BG_BLACK to tr(R.string.black),
                    AppTheme.BG_PICTURE to tr(R.string.your_picture),
                ),
            )
            nav(it, tr(R.string.choose_picture), if (AppTheme.hasPicture(this)) tr(R.string.tap_to_change) else tr(R.string.any_photo_it_is_darkened_behind)) {
                val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }
                @Suppress("DEPRECATION")
                runCatching { startActivityForResult(pick, REQUEST_APP_BG) }
            }
        }
        if (AppTheme.glass) {
            caption(list, tr(R.string.liquid_glass))
            card(list) {
                slider(it, tr(R.string.refraction), Prefs.APP_REFRACT, 60, 0, 100, "%", tr(R.string.flat), tr(R.string.deep))
                slider(it, tr(R.string.frost), Prefs.APP_FROST, 40, 0, 100, "%", tr(R.string.clear), tr(R.string.frosted))
            }
            tip(list, tr(R.string.the_apps_glass_bends_the_apps))
        }
        caption(list, tr(R.string.app_icon))
        card(list) {
            switch(it, tr(R.string.match_icon_to_colour), tr(R.string.your_home_screen_icon_takes_the), Prefs.APP_ICON_MATCH, true)
        }
        tip(list, tr(R.string.auto_colour_icon))
        tip(list, tr(R.string.changing_the_icon_can_take_a))
        return scroll(list)
    }

    /** Style and colour rows, shared by Customize and the welcome tour. */
    private fun appLookRows(c: LinearLayout) {
        nav(c, tr(R.string.style), AppTheme.STYLES.first { it.first == AppTheme.style }.second, value = true) {
            val styles = AppTheme.STYLES
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(tr(R.string.style))
                .setSingleChoiceItems(styles.map { it.second }.toTypedArray(), styles.indexOfFirst { it.first == AppTheme.style }) { d, which ->
                    d.dismiss()
                    prefs.edit().putString(Prefs.APP_STYLE, styles[which].first).apply()
                }
                .setNegativeButton(tr(R.string.cancel), null)
                .show()
        }
        switch(c, tr(R.string.auto_colour), tr(R.string.auto_colour_about), Prefs.APP_ACCENT_AUTO, false)
        if (prefs.getBoolean(Prefs.APP_ACCENT_AUTO, false)) return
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
        titleBar(list, tr(R.string.aod_title))
        shotCard(list, Shot.AOD)
        val has = AodOverlay.mediaFile(this).exists()
        card(list) {
            button(it, if (has) tr(R.string.change_picture) else tr(R.string.choose_picture)) {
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
                    it, tr(R.string.brightness), Prefs.AOD_LEVEL, Prefs.AOD_MID,
                    listOf(Prefs.AOD_AUTO to tr(R.string.auto_from_the_light_sensor), Prefs.AOD_LOW to tr(R.string.low_for_night), Prefs.AOD_MID to tr(R.string.medium), Prefs.AOD_HIGH to tr(R.string.high_for_indoor_light)),
                )
                slider(it, tr(R.string.size), Prefs.AOD_SIZE, 100, 40, 100, "%", tr(R.string.room_for_the_clock), tr(R.string.full_screen))
                slider(it, tr(R.string.fade_duration), Prefs.AOD_FADE, 450, 0, 2000, tr(R.string.unit_ms), tr(R.string.instant), tr(R.string.slow))
            }
            caption(list, tr(R.string.burn_in_care))
            card(list) {
                switch(it, tr(R.string.pixel_shift), tr(R.string.moves_the_picture_a_few_pixels), Prefs.AOD_SHIFT, true)
                switch(it, tr(R.string.timeout), tr(R.string.take_the_picture_off_aod_after), Prefs.AOD_TIMEOUT_ON, false)
                slider(it, tr(R.string.turn_off_after), Prefs.AOD_TIMEOUT, 30, 1, 240, tr(R.string.unit_min), tr(R.string.n1_min), tr(R.string.n4_h))
            }
        }
        caption(list, tr(R.string.emergency_stop))
        card(list) {
            button(it, tr(R.string.stop_now)) {
                AodOverlay.emergencyStop(this)
                android.widget.Toast.makeText(this, tr(R.string.fullscreen_aod_is_off), android.widget.Toast.LENGTH_SHORT).show()
                show(::aodPage, 0)
            }
        }
        tip(
            list,
            tr(R.string.if_the_picture_ever_stays_on),
        )
        return scroll(list)
    }

    private fun picturesLabel(): String {
        val on = StatusSlot.entries.filter { prefs.getBoolean(it.on, false) && StatusOverlay.file(this, it).exists() }
        return when (on.size) {
            0 -> tr(R.string.off)
            1 -> if (on[0].isOther) tr(R.string.your_picture_over_one_icon) else tr(R.string.your_picture_over, on[0].title.replaceFirstChar { c -> if (on[0] == StatusSlot.WIFI) c else c.lowercaseChar() })
            else -> Lang.plural(R.plurals.pictures_of_yours, on.size)
        }
    }

    /** One row for each icon; "another one" only offers the next free place. */
    private fun picturesPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.status_icons))
        shotCard(list, Shot.STATUS)
        fun has(s: StatusSlot) = StatusOverlay.file(this, s).exists()
        card(list) {
            for (s in StatusSlot.entries.filter { s -> !s.isOther || has(s) }) {
                nav(it, s.title, if (!has(s)) tr(R.string.add_a_picture) else if (prefs.getBoolean(s.on, false)) tr(R.string.your_picture) else tr(R.string.off), s.glyph) { open({ picturePage(s) }) }
            }
            StatusSlot.entries.firstOrNull { s -> s.isOther && !has(s) }?.let { s ->
                button(it, tr(R.string.add_one_for_another_icon)) { open({ picturePage(s) }) }
            }
        }
        tip(
            list,
            tr(R.string.each_picture_has_its_own_place),
        )
        return scroll(list)
    }

    private fun picturePage(slot: StatusSlot): View {
        editingPicture = slot
        val battery = slot == StatusSlot.BATTERY
        val list = pageList()
        titleBar(list, if (battery) tr(R.string.battery_icon) else if (slot.isOther) slot.title else tr(R.string.icon, slot.title))
        val has = StatusOverlay.file(this, slot).exists()
        val hasCharging = battery && StatusOverlay.file(this, slot, true).exists()
        fun overlay() = IslandAccessibilityService.instance?.pictures?.get(slot)
        card(list) {
            if (!isAccessibilityEnabled()) {
                nav(it, tr(R.string.turn_on_accessibility_first), tr(R.string.your_picture_cant_show_without_it)) { open(::permissionsPage) }
            }
            if (has) switch(it, tr(R.string.show_my_picture), if (slot.isOther) tr(R.string.over_an_icon_in_the_status) else if (battery) tr(R.string.covers_the_battery_icon_in_the) else tr(R.string.covers_the_icon_in_the_status, slot.title), slot.on, false)
            nav(it, tr(R.string.picture), if (has) tr(R.string.tap_to_change_it) else tr(R.string.choose_one_pngs_with_a_transparent)) { pickPicture(REQUEST_PICTURE + slot.ordinal) }
            if (has && slot.isSignal) switch(it, tr(R.string.only_while_connected), tr(R.string.android_hides_its_icon_without_a), slot.connected, true)
            if (battery && has) {
                nav(it, tr(R.string.while_charging), if (hasCharging) tr(R.string.its_own_picture_tap_to_change) else tr(R.string.the_same_picture_tap_to_choose)) { pickPicture(REQUEST_BATTERY_CHARGING) }
            }
        }
        if (has) {
            caption(list, tr(R.string.position))
            card(list) {
                val pad = MovePad(this, tr(R.string.drag_here_to_move_your_picture))
                it.addView(pad, LinearLayout.LayoutParams(-1, px(150f)).apply { setMargins(px(14f), px(10f), px(14f), px(6f)) })
                val across = slider(it, tr(R.string.left_and_right), slot.placeX, slot.x, 0, resources.configuration.screenWidthDp, tr(R.string.unit_dp), tr(R.string.right_edge), tr(R.string.left_edge))
                val down = slider(it, tr(R.string.up_and_down), slot.placeY, 0, -24, 60, tr(R.string.unit_dp), tr(R.string.up), tr(R.string.down))
                slider(it, tr(R.string.size), slot.size, 18, 8, 48, tr(R.string.unit_dp), tr(R.string.small), tr(R.string.big))
                val turn = slider(it, tr(R.string.rotate), slot.turn, 0, -180, 180, "°", tr(R.string.left), tr(R.string.right))
                button(it, tr(R.string.turn_a_quarter)) { turn.set(if (turn.value >= 180) -90 else (turn.value + 90).let { d -> if (d > 180) d - 360 else d }) }
                button(it, tr(R.string.reset_position_and_rotation)) {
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
                if (slot.isSignal) switch(it, tr(R.string.drain_with_the_signal), tr(R.string.the_picture_empties_as_the_signal), slot.drain, false) { on -> if (on) overlay()?.playDrain() }
                else switch(it, tr(R.string.drain_with_the_battery), tr(R.string.the_picture_empties_as_the_battery), slot.drain, false) { on -> if (on) overlay()?.playDrain() }
                if (prefs.getBoolean(slot.drain, false)) {
                    choice(
                        it, tr(R.string.direction), slot.from, Prefs.BATTERY_FROM_TOP,
                        listOf(
                            Prefs.BATTERY_FROM_TOP to tr(R.string.empties_from_the_top_down),
                            Prefs.BATTERY_FROM_BOTTOM to tr(R.string.empties_from_the_bottom_up),
                            Prefs.BATTERY_FROM_RIGHT to tr(R.string.empties_from_right_to_left),
                            Prefs.BATTERY_FROM_LEFT to tr(R.string.empties_from_left_to_right),
                        ),
                    ) { overlay()?.playDrain() }
                    button(it, tr(R.string.show_me)) { overlay()?.playDrain() }
                }
                choice(
                    it, tr(R.string.behind_the_picture), slot.back, Prefs.BATTERY_BACK_NONE,
                    listOf(Prefs.BATTERY_BACK_NONE to tr(R.string.nothing), Prefs.BATTERY_BACK_BLACK to tr(R.string.black), Prefs.BATTERY_BACK_WHITE to tr(R.string.white)),
                )
                if (hasCharging) button(it, tr(R.string.remove_the_charging_picture)) {
                    StatusOverlay.clear(this, slot, true)
                    refreshPage()
                }
                button(it, tr(R.string.remove_this_picture)) {
                    prefs.edit().putBoolean(slot.on, false).apply()
                    StatusOverlay.clear(this, slot, false)
                    refreshPage()
                }
            }
        }
        tip(
            list,
            tr(R.string.android_doesnt_let_an_app_change),
        )
        return scroll(list)
    }

    private fun buddyPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.companion))
        val on = prefs.getBoolean(Prefs.BUDDY_ON, false)
        val who = Buddy.who(prefs)
        card(list) {
            if (!isAccessibilityEnabled()) {
                nav(it, tr(R.string.turn_on_accessibility_first), tr(R.string.your_companion_cant_show_without_it)) { open(::permissionsPage) }
            }
            switch(it, tr(R.string.companion), tr(R.string.a_little_friend_on_your_screen), Prefs.BUDDY_ON, false) { }
        }
        caption(list, tr(R.string.who))
        card(list) {
            it.addView(
                BuddyPicker(this, prefs) { pick ->
                    prefs.edit().putString(Prefs.BUDDY_WHO, pick).putBoolean(Prefs.BUDDY_ON, true).apply()
                    refreshPage()
                },
                LinearLayout.LayoutParams(-1, px(128f)),
            )
            nav(it, tr(R.string.your_own_picture), if (who == Buddy.PICTURE) tr(R.string.in_use_tap_to_change_it) else tr(R.string.use_a_sticker_a_pet_or)) { pickPicture(REQUEST_BUDDY) }
            if (who != Buddy.PICTURE) colors(it, Prefs.BUDDY_COLOR, Buddy.COLORS[0], Buddy.COLORS)
        }
        if (on) {
            caption(list, tr(R.string.position))
            card(list) {
                val pad = MovePad(this, tr(R.string.drag_here_to_move_your_companion), 1.6f)
                it.addView(pad, LinearLayout.LayoutParams(-1, px(190f)).apply { setMargins(px(14f), px(10f), px(14f), px(6f)) })
                val screen = Buddy.screenDp(this)
                val across = slider(it, tr(R.string.left_and_right), Prefs.BUDDY_X, Buddy.X, 0, screen.first, tr(R.string.unit_dp), tr(R.string.left_edge), tr(R.string.right_edge))
                val down = slider(it, tr(R.string.up_and_down), Prefs.BUDDY_Y, Buddy.Y, 0, screen.second, tr(R.string.unit_dp), tr(R.string.top), tr(R.string.bottom))
                slider(it, tr(R.string.size), Prefs.BUDDY_SIZE, Buddy.SIZE, 16, 160, tr(R.string.unit_dp), tr(R.string.small), tr(R.string.big))
                val turn = slider(it, tr(R.string.rotate), Prefs.BUDDY_TURN, 0, -180, 180, "°", tr(R.string.left), tr(R.string.right))
                button(it, tr(R.string.reset_position_and_rotation)) {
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
                switch(it, tr(R.string.moves), tr(R.string.blinks_looks_around_and_hops_now), Prefs.BUDDY_MOVES, true)
            }
        }
        tip(
            list,
            tr(R.string.touches_go_straight_through_your_companion),
        )
        return scroll(list)
    }

    private var music: MusicHaptics? = null
    private var songCard: SongCard? = null
    private var songVolume: KitSlider? = null
    /** Says so, and offers a way out, when the phone is too quiet for the strength asked for. */
    private var quietHint: TextView? = null
    /** What the page was built for: no song, a file that can't be played, or a player. */
    private var musicKind = 0

    private fun kindOf(m: MusicHaptics) = when {
        m.state == MusicHaptics.State.EMPTY -> 0
        m.state == MusicHaptics.State.FAILED -> 1
        else -> 2
    }

    private fun haptics() = music ?: MusicHaptics(this).also { m ->
        music = m
        m.onChange = {
            if (buildingMusicPage && kindOf(m) != musicKind) refreshPage() else songCard?.sync()
            syncQuiet()
        }
    }

    /** The slider in even steps for the ear, not for the wave. */
    private fun songGain(v: Int) = (v / 100f) * (v / 100f)

    /** The settings as they are, given to the player. Every music page starts with this. */
    private fun musicReady(): MusicHaptics {
        buildingMusicPage = true
        songCard = null
        songVolume = null
        quietHint = null
        val m = haptics()
        musicKind = kindOf(m)
        m.strength = prefs.getInt(Prefs.MUSIC_STRENGTH, 60) / 100f
        m.melody = prefs.getInt(Prefs.MUSIC_MELODY, 100) / 100f
        m.rhythm = prefs.getInt(Prefs.MUSIC_RHYTHM, 60) / 100f
        m.volume = songGain(prefs.getInt(Prefs.MUSIC_VOLUME, 50))
        m.delay = prefs.getInt(Prefs.MUSIC_DELAY, 0)
        m.hold = prefs.getBoolean(Prefs.MUSIC_HOLD, true)
        m.followTune = prefs.getString(Prefs.MUSIC_MODE, Prefs.MUSIC_TUNE) != Prefs.MUSIC_SONG
        return m
    }

    private fun live(s: KitSlider, set: (Int) -> Unit): KitSlider {
        val save = s.onChange
        s.onChange = { v -> save?.invoke(v); set(v) }
        return s
    }

    private fun syncQuiet() {
        val quiet = music?.tooQuiet == true
        quietHint?.visibility = if (quiet) View.VISIBLE else View.GONE
    }

    /** Plays a song through the motor. */
    private fun musicPage(): View {
        val m = musicReady()
        val list = pageList()
        titleBar(list, tr(R.string.mh_title))
        if (musicKind == 2) {
            val c = SongCard(this, m)
            songCard = c
            list.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })
        } else {
            shotCard(list, Shot.MUSIC)
            tip(list, tr(if (musicKind == 1) R.string.mh_failed else R.string.mh_intro))
        }
        val from = LinearLayout(this).apply { setPadding(0, 0, 0, px(14f)) }
        fun pill(t: String, main: Boolean, tap: () -> Unit) {
            val accent = AppTheme.accent.color
            val v = text(t, 15.5f, 600, if (main && Color.luminance(accent) > 0.4f) 0xFF101012.toInt() else Color.WHITE).apply {
                gravity = Gravity.CENTER
                minHeight = px(52f)
                background = GradientDrawable().apply {
                    cornerRadius = 26 * dp
                    setColor(if (main) accent else 0x24FFFFFF)
                }
                setOnClickListener { tap() }
                pressIn(this)
            }
            from.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = px(4f); rightMargin = px(4f) })
        }
        pill(tr(if (musicKind == 2) R.string.mh_another else R.string.mh_choose), musicKind != 2) {
            @Suppress("DEPRECATION")
            runCatching { startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("audio/*"), REQUEST_SONG) }
        }
        pill(tr(R.string.mh_test_tune), false) { m.loadTestTune(tr(R.string.mh_test_tune)) }
        list.addView(from)

        card(list) {
            val s = live(slider(it, tr(R.string.mh_strength), Prefs.MUSIC_STRENGTH, 60, 0, 100, "%", tr(R.string.mh_soft), tr(R.string.mh_hard))) { v ->
                m.strength = v / 100f
                syncQuiet()
            }
            quietHint = text(tr(R.string.mh_quiet), 14f, 500, Kit.SUMMARY).apply {
                setPadding(0, px(12f), 0, px(8f))
                setOnClickListener {
                    val v = Math.round(kotlin.math.sqrt(m.makeRoom()) * 100)
                    songVolume?.set(v)
                    syncQuiet()
                }
            }
            (s.parent as LinearLayout).addView(quietHint)
            songVolume = live(slider(it, tr(R.string.mh_volume), Prefs.MUSIC_VOLUME, 50, 0, 100, "%")) { v -> m.volume = songGain(v) }
        }
        syncQuiet()

        caption(list, tr(R.string.mh_mode))
        list.addView(feelChips(m), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })
        card(list) {
            nav(it, tr(R.string.mh_fine), tr(R.string.mh_fine_about), Icons.TUNE) { open(::musicFinePage) }
            nav(it, tr(R.string.mh_motor), tr(R.string.mh_motor_about), Glyphs.VIBRATE) { open(::motorPage) }
        }
        tip(list, tr(R.string.mh_tip))
        return scroll(list)
    }

    /** What the motor follows: three mixes of tune and beat, or everything. */
    private fun feelChips(m: MusicHaptics): View {
        val mixes = listOf(R.string.mh_mix_tune to (100 to 0), R.string.mh_mix_both to (100 to 60), R.string.mh_mix_beat to (0 to 100), R.string.mh_mix_all to null)
        val box = LinearLayout(this)
        val views = ArrayList<TextView>()
        fun paint() {
            val now = if (!m.followTune) null else Math.round(m.melody * 100) to Math.round(m.rhythm * 100)
            for ((i, x) in mixes.withIndex()) {
                val on = x.second == now
                views[i].isSelected = on
                views[i].setTextColor(if (on) Color.WHITE else 0xB3FFFFFF.toInt())
                views[i].background = GradientDrawable().apply {
                    cornerRadius = 22 * dp
                    setColor(if (on) AppTheme.withAlpha(AppTheme.accent.color, 150) else 0x1AFFFFFF)
                }
            }
        }
        for ((name, mix) in mixes) {
            val v = text(tr(name), 14f, 600, Color.WHITE).apply {
                gravity = Gravity.CENTER
                minHeight = px(48f)
                setOnClickListener {
                    performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    val e = prefs.edit().putString(Prefs.MUSIC_MODE, if (mix == null) Prefs.MUSIC_SONG else Prefs.MUSIC_TUNE)
                    if (mix != null) {
                        e.putInt(Prefs.MUSIC_MELODY, mix.first).putInt(Prefs.MUSIC_RHYTHM, mix.second)
                        m.melody = mix.first / 100f
                        m.rhythm = mix.second / 100f
                    }
                    e.apply()
                    m.followTune = mix != null
                    paint()
                    songCard?.sync()
                }
                pressIn(this)
            }
            views += v
            box.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = px(3f); rightMargin = px(3f) })
        }
        paint()
        return box
    }

    /** The mix by hand, the timing, and the way round for phones that do it differently. */
    private fun musicFinePage(): View {
        val m = musicReady()
        val list = pageList()
        titleBar(list, tr(R.string.mh_fine))
        caption(list, tr(R.string.mh_mix))
        card(list) {
            fun tune() {
                if (m.followTune) return
                m.followTune = true
                prefs.edit().putString(Prefs.MUSIC_MODE, Prefs.MUSIC_TUNE).apply()
            }
            live(slider(it, tr(R.string.mh_melody), Prefs.MUSIC_MELODY, 100, 0, 100, "%")) { v -> m.melody = v / 100f; tune() }
            live(slider(it, tr(R.string.mh_rhythm), Prefs.MUSIC_RHYTHM, 60, 0, 100, "%")) { v -> m.rhythm = v / 100f; tune() }
        }
        tip(list, tr(R.string.mh_mix_tip))
        card(list) {
            live(slider(it, tr(R.string.mh_delay), Prefs.MUSIC_DELAY, 0, -200, 200, " ms", tr(R.string.mh_earlier), tr(R.string.mh_later))) { v -> m.delay = v }
        }
        tip(list, tr(R.string.mh_delay_tip))
        card(list) {
            switch(it, tr(R.string.mh_hold), tr(R.string.mh_hold_about), Prefs.MUSIC_HOLD, true) { on -> m.hold = on }
        }
        return scroll(list)
    }

    /** What this phone's motor can do, and a tone to try it with. */
    private fun motorPage(): View {
        val m = musicReady()
        val list = pageList()
        titleBar(list, tr(R.string.mh_motor))
        card(list) {
            nav(it, tr(R.string.mh_sweep), tr(R.string.mh_sweep_about), Icons.MOTION) {
                m.loadSweep(tr(R.string.mh_sweep))
                // The player is on the page this one came from.
                goBack()
            }
        }
        caption(list, tr(R.string.mh_phone))
        card(list) { c ->
            for (f in MusicHaptics.facts(this)) {
                val row = rowBox(null)
                row.addView(titles(tr(f.title), null), LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(text(f.value, 15f, 600, if (f.good == false) Kit.SECONDARY else Kit.SUMMARY))
                c.addView(row)
            }
            button(c, tr(R.string.mh_copy)) {
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("BetterUI motor", MusicHaptics.report(this)))
                android.widget.Toast.makeText(this, tr(R.string.mh_copied), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        tip(list, tr(R.string.mh_phone_tip))
        return scroll(list)
    }

    /**
     * While a song plays here, the volume keys turn the song up and down and leave the vibration
     * alone. At the song's loudest they go on with the phone's own volume.
     */
    override fun onKeyDown(code: Int, e: android.view.KeyEvent): Boolean {
        val m = music
        val up = code == android.view.KeyEvent.KEYCODE_VOLUME_UP
        if ((up || code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) && buildingMusicPage && m != null && m.hold && !m.tone &&
            m.state == MusicHaptics.State.PLAYING && m.way == MusicHaptics.Way.EFFECT
        ) {
            val now = prefs.getInt(Prefs.MUSIC_VOLUME, 50)
            if (!(up && now >= 100)) {
                val v = (now + if (up) 5 else -5).coerceIn(0, 100)
                val s = songVolume
                if (s != null) s.set(v) else { prefs.edit().putInt(Prefs.MUSIC_VOLUME, v).apply(); m.volume = songGain(v) }
                return true
            }
        }
        val done = super.onKeyDown(code, e)
        songCard?.postDelayed({ syncQuiet() }, 300L)
        return done
    }

    private fun trackpadLabel() = when {
        !prefs.getBoolean(Prefs.PAD_ON, false) -> tr(R.string.off)
        !Trackpad.allowed(this) -> tr(R.string.pad_needs_permission)
        else -> tr(R.string.on)
    }

    private fun trackpadPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.trackpad))
        shotCard(list, Shot.TRACKPAD)
        val on = prefs.getBoolean(Prefs.PAD_ON, false)
        val allowed = Trackpad.allowed(this)
        card(list) {
            switch(it, tr(R.string.trackpad), tr(R.string.pad_what), Prefs.PAD_ON, false) { now -> if (now && !Trackpad.allowed(this)) askTrackpad() }
            if (on && !allowed) nav(it, tr(R.string.pad_allow), tr(R.string.pad_allow_why)) { askTrackpad() }
            if (on && allowed) button(it, tr(R.string.pad_try)) { TrackpadService.instance?.toggle() }
        }
        tip(list, tr(R.string.pad_open))
        if (on) {
            caption(list, tr(R.string.pad_edge))
            card(list) {
                choice(
                    it, tr(R.string.pad_side), Prefs.PAD_SIDE, Trackpad.BOTH,
                    listOf(Trackpad.BOTH to tr(R.string.pad_both), Trackpad.LEFT to tr(R.string.left), Trackpad.RIGHT to tr(R.string.right)),
                )
                slider(it, tr(R.string.up_and_down), Prefs.PAD_ZONE, Trackpad.ZONE_AT, 0, 100, "%", tr(R.string.top), tr(R.string.bottom))
            }
            caption(list, tr(R.string.pad_itself))
            card(list) {
                val screen = Buddy.screenDp(this)
                val w = slider(it, tr(R.string.pad_width), Prefs.PAD_WIDTH, Trackpad.defaultWidth(this), Trackpad.MIN_WIDTH, Trackpad.maxWidth(screen.first), tr(R.string.unit_dp), tr(R.string.small), tr(R.string.big))
                val h = slider(it, tr(R.string.pad_height), Prefs.PAD_HEIGHT, Trackpad.defaultHeight(this), Trackpad.MIN_HEIGHT, Trackpad.maxHeight(screen.second), tr(R.string.unit_dp), tr(R.string.small), tr(R.string.big))
                val speed = slider(it, tr(R.string.pad_speed), Prefs.PAD_SPEED, 50, 0, 100, "%", tr(R.string.pad_slow), tr(R.string.pad_fast))
                button(it, tr(R.string.pad_reset)) {
                    w.set(Trackpad.defaultWidth(this))
                    h.set(Trackpad.defaultHeight(this))
                    speed.set(50)
                    prefs.edit().remove(Prefs.PAD_WIDTH).remove(Prefs.PAD_HEIGHT).remove(Prefs.PAD_SPEED).remove(Prefs.PAD_INSET).remove(Prefs.PAD_Y).apply()
                }
            }
        }
        caption(list, tr(R.string.pad_how))
        card(list) {
            for ((t, s) in listOf(
                R.string.pad_how_point to R.string.pad_how_point_text,
                R.string.pad_how_hold to R.string.pad_how_hold_text,
                R.string.pad_how_scroll to R.string.pad_how_scroll_text,
                R.string.pad_how_frame to R.string.pad_how_frame_text,
            )) it.addView(rowBox(null).apply { addView(titles(tr(t), tr(s)), LinearLayout.LayoutParams(0, -2, 1f)) })
        }
        tip(list, tr(R.string.pad_limits))
        return scroll(list)
    }

    /** What the permission is for, and a clear yes, before Android's own screen for it. */
    private fun askTrackpad() {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(tr(R.string.pad_allow))
            .setMessage(tr(R.string.pad_consent))
            .setPositiveButton(tr(R.string.pad_agree)) { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .setNegativeButton(tr(R.string.cancel), null)
            .show()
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
        !prefs.getBoolean(Prefs.STANDBY_ON, false) -> tr(R.string.off)
        else -> standbyWhen.first { it.first == (prefs.getString(Prefs.STANDBY_WHEN, null) ?: Prefs.STANDBY_WHEN_DEFAULT) }.second
    }

    private val standbyWhen get() = listOf(
        Prefs.STANDBY_TILT to tr(R.string.when_tilted_on_its_side),
        Prefs.STANDBY_BOTH to tr(R.string.when_tilted_and_charging),
        Prefs.STANDBY_CHARGING to tr(R.string.whenever_it_charges),
    )

    private fun widgetName(): String? {
        val id = prefs.getInt(Prefs.STANDBY_WIDGET_ID, 0)
        return runCatching { android.appwidget.AppWidgetManager.getInstance(this).getAppWidgetInfo(id)?.loadLabel(packageManager) }.getOrNull()
    }

    private fun standbyPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.standby))
        card(list) {
            switch(it, tr(R.string.standby), tr(R.string.a_dim_clock_takes_over_from), Prefs.STANDBY_ON, false)
            choice(it, tr(R.string.show_it), Prefs.STANDBY_WHEN, Prefs.STANDBY_WHEN_DEFAULT, standbyWhen)
            if (prefs.getString(Prefs.STANDBY_WHEN, Prefs.STANDBY_WHEN_DEFAULT) == Prefs.STANDBY_TILT) {
                slider(it, tr(R.string.on_battery_turn_off_after), Prefs.STANDBY_BATTERY_MIN, 10, 1, 120, tr(R.string.unit_min))
            }
        }
        caption(list, tr(R.string.drag_the_parts_to_move_them))
        list.addView(StandbyPreview(this, prefs), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12f) })
        card(list) {
            button(it, tr(R.string.try_it_full_screen)) { startActivity(Intent(this, StandbyActivity::class.java).putExtra(StandbyActivity.EXTRA_PREVIEW, true)) }
            button(it, tr(R.string.reset_positions)) {
                prefs.edit().remove(Prefs.STANDBY_CLOCK_X).remove(Prefs.STANDBY_CLOCK_Y).remove(Prefs.STANDBY_SIDE_X).remove(Prefs.STANDBY_SIDE_Y).apply()
            }
        }
        caption(list, tr(R.string.clock))
        card(list) {
            choice(it, tr(R.string.font), Prefs.STANDBY_FONT, "", StandbyLook.FONTS)
            slider(it, tr(R.string.thickness), Prefs.STANDBY_WEIGHT, 500, 100, 900, "", tr(R.string.thin), tr(R.string.font_bold))
            slider(it, tr(R.string.size), Prefs.STANDBY_CLOCK_SIZE, 100, 40, 100, "%", tr(R.string.small), tr(R.string.big))
            colors(it, Prefs.STANDBY_CLOCK_COLOR, StandbyLook.CLOCK_COLOR, StandbyLook.colors(StandbyLook.CLOCK_COLOR))
        }
        caption(list, tr(R.string.text))
        card(list) {
            switch(it, tr(R.string.date), null, Prefs.STANDBY_DATE, true)
            switch(it, tr(R.string.battery), null, Prefs.STANDBY_BATTERY, true)
            switch(it, tr(R.string.next_alarm), null, Prefs.STANDBY_ALARM, true)
            nav(it, tr(R.string.your_own_text), prefs.getString(Prefs.STANDBY_NOTE, "").orEmpty().ifEmpty { tr(R.string.none) }) { editNote() }
            slider(it, tr(R.string.size), Prefs.STANDBY_TEXT_SIZE, 100, 60, 180, "%", tr(R.string.small), tr(R.string.big))
            colors(it, Prefs.STANDBY_TEXT_COLOR, Kit.SUMMARY, StandbyLook.colors(Kit.SUMMARY))
        }
        caption(list, tr(R.string.beside_the_clock))
        card(list) {
            val side = prefs.getString(Prefs.STANDBY_SIDE, Prefs.STANDBY_CALENDAR)
            choice(
                it, tr(R.string.show), Prefs.STANDBY_SIDE, Prefs.STANDBY_CALENDAR,
                listOf(Prefs.STANDBY_CALENDAR to tr(R.string.calendar), Prefs.STANDBY_WIDGET to tr(R.string.a_widget_of_yours), Prefs.STANDBY_NOTHING to tr(R.string.nothing_only_the_clock)),
            )
            if (side == Prefs.STANDBY_WIDGET) nav(it, tr(R.string.widget), widgetName() ?: tr(R.string.none_yet_tap_to_choose_one)) { pickWidget() }
            if (side != Prefs.STANDBY_NOTHING) switch(it, tr(R.string.clock_on_the_right), null, Prefs.STANDBY_SWAP, false)
            if (side == Prefs.STANDBY_CALENDAR) slider(it, tr(R.string.calendar_size), Prefs.STANDBY_MONTH_SIZE, 100, 50, 100, "%", tr(R.string.small), tr(R.string.big))
        }
        if (prefs.getString(Prefs.STANDBY_SIDE, Prefs.STANDBY_CALENDAR) == Prefs.STANDBY_CALENDAR) {
            caption(list, tr(R.string.calendar_text_colour))
            card(list) { colors(it, Prefs.STANDBY_MONTH_COLOR, Color.WHITE, StandbyLook.colors(Color.WHITE)) }
            caption(list, tr(R.string.todays_colour))
            card(list) { colors(it, Prefs.STANDBY_TODAY_COLOR, Kit.BLUE, StandbyLook.colors(Kit.BLUE)) }
        }
        caption(list, tr(R.string.screen_care))
        card(list) {
            switch(it, tr(R.string.pixel_shift), tr(R.string.moves_everything_a_few_pixels_each), Prefs.STANDBY_SHIFT, true) { }
            if (prefs.getBoolean(Prefs.STANDBY_SHIFT, true)) slider(it, tr(R.string.how_far), Prefs.STANDBY_SHIFT_RANGE, PixelShift.RANGE, 2, PixelShift.MAX, tr(R.string.unit_dp), tr(R.string.barely), tr(R.string.more))
        }
        tip(
            list,
            tr(R.string.stand_the_phone_on_its_side),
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
            .setTitle(tr(R.string.your_own_text))
            .setView(box)
            .setPositiveButton(tr(R.string.save)) { _, _ ->
                prefs.edit().putString(Prefs.STANDBY_NOTE, field.text.toString().trim()).apply()
                show(stack[stack.size - 1], 0)
            }
            .setNegativeButton(tr(R.string.cancel), null)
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
            android.widget.Toast.makeText(this, tr(R.string.this_phone_has_no_widget_picker), android.widget.Toast.LENGTH_LONG).show()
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

    private fun chargeStyles() = buildList {
        add(Prefs.CHARGE_LIQUID to tr(R.string.charge_liquid))
        add(Prefs.CHARGE_HEAVEN to tr(R.string.charge_heaven))
        add(Prefs.CHARGE_ENERGY to tr(R.string.charge_energy))
        add(Prefs.CHARGE_EDGE to tr(R.string.charge_edge))
        if (ChargeAnimation.videoFile(this@SetupActivity).exists()) add(Prefs.CHARGE_VIDEO to tr(R.string.charge_your_video))
    }

    private fun chargeLabel(): String {
        if (!prefs.getBoolean(Prefs.CHARGE_ON, false)) return tr(R.string.off)
        val s = prefs.getString(Prefs.CHARGE_STYLE, Prefs.CHARGE_LIQUID)
        return chargeStyles().let { all -> all.firstOrNull { it.first == s } ?: all.first() }.second
    }

    private fun chargePage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.charge_animation))
        val own = ChargeAnimation.videoFile(this).exists()
        val style = prefs.getString(Prefs.CHARGE_STYLE, null)
        val video = own && style == Prefs.CHARGE_VIDEO
        card(list) {
            if (!isAccessibilityEnabled()) {
                nav(it, tr(R.string.turn_on_accessibility_first), tr(R.string.charge_needs_accessibility)) { open(::permissionsPage) }
            }
            switch(it, tr(R.string.charge_animation), tr(R.string.charge_switch_about), Prefs.CHARGE_ON, false)
        }
        card(list) {
            if (!video) it.addView(ChargePreview(this), LinearLayout.LayoutParams(-1, -2))
            choice(it, tr(R.string.style), Prefs.CHARGE_STYLE, Prefs.CHARGE_LIQUID, chargeStyles())
            if (!video) ChargeScene.colors(style).let { c -> colors(it, ChargeScene.colorKey(style), c[0], c) }
            switch(it, tr(R.string.charge_percent), null, Prefs.CHARGE_PERCENT, true)
            if (IslandAccessibilityService.instance != null) {
                button(it, tr(R.string.charge_play_now)) { IslandAccessibilityService.instance?.chargeAnim?.preview() }
            }
        }
        caption(list, tr(R.string.charge_your_video))
        card(list) {
            button(it, if (own) tr(R.string.change_video) else tr(R.string.choose_video)) {
                runCatching { startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("video/*"), REQUEST_CHARGE_VIDEO) }
            }
            if (own) {
                button(it, tr(R.string.charge_remove_video)) {
                    ChargeAnimation.videoFile(this).delete()
                    if (video) prefs.edit().remove(Prefs.CHARGE_STYLE).apply()
                    refreshPage()
                }
            }
        }
        tip(list, tr(R.string.charge_tip, ChargeAnimation.MAX_VIDEO_MS / 1000, ChargeAnimation.MAX_VIDEO_BYTES / (1024 * 1024)))
        return scroll(list)
    }

    /** A picked picture is being read; it takes a second or two. */
    private var parallaxBusy = false

    private fun parallaxPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.parallax_wallpaper))
        val has = Parallax.picture(this).exists()
        // With a picture picked, the page shows that one instead.
        if (!has) shotCard(list, Shot.PARALLAX)
        card(list) {
            if (has) it.addView(ParallaxPreview(this), LinearLayout.LayoutParams(-1, -2))
            if (parallaxBusy) {
                nav(it, tr(R.string.parallax_working), tr(R.string.parallax_working_about)) {}
            } else {
                button(it, if (has) tr(R.string.change_picture) else tr(R.string.choose_picture)) { pickPicture(REQUEST_PARALLAX) }
            }
        }
        if (has) {
            if (!parallaxBusy) card(list) {
                nav(it, tr(R.string.objects), tr(if (Parallax.hasMarks(this)) R.string.objects_set else R.string.objects_about)) { open(::objectsPage) }
            }
            card(list) {
                slider(it, tr(R.string.parallax_strength), Prefs.PARALLAX_STRENGTH, Parallax.STRENGTH, 0, 100, "%", tr(R.string.parallax_calm), tr(R.string.parallax_wild))
                if (Build.VERSION.SDK_INT >= 33) {
                    slider(it, tr(R.string.parallax_shadow), Prefs.PARALLAX_SHADOW, Parallax.SHADOW, 0, 100, "%", tr(R.string.parallax_none), tr(R.string.parallax_strong))
                    slider(it, tr(R.string.parallax_blur), Prefs.PARALLAX_BLUR, Parallax.BLUR, 0, 100, "%", tr(R.string.parallax_none), tr(R.string.parallax_strong))
                }
                switch(it, tr(R.string.parallax_pages), tr(R.string.parallax_pages_about), Prefs.PARALLAX_PAGES, true)
                switch(it, tr(R.string.parallax_flip), tr(R.string.parallax_flip_about), Prefs.PARALLAX_FLIP, false)
            }
            card(list) {
                // Rebuilt after the change, so the preview starts or stops with it.
                switch(it, tr(R.string.parallax_life), tr(R.string.parallax_life_about), Prefs.PARALLAX_LIFE, false) { }
                if (prefs.getBoolean(Prefs.PARALLAX_LIFE, false)) {
                    choice(
                        it, tr(R.string.parallax_motes), Prefs.PARALLAX_MOTES, Prefs.PARALLAX_DUST,
                        listOf(
                            Prefs.PARALLAX_DUST to tr(R.string.parallax_dust), Prefs.PARALLAX_SNOW to tr(R.string.parallax_snow),
                            Prefs.PARALLAX_SPARKS to tr(R.string.charge_energy), Prefs.PARALLAX_NOTHING to tr(R.string.none),
                        ),
                    )
                }
            }
            card(list) {
                button(it, tr(R.string.set_as_wallpaper)) {
                    val set = Intent(android.app.WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
                        .putExtra(android.app.WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, Parallax.component(this))
                    runCatching { startActivity(set) }.onFailure {
                        runCatching { startActivity(Intent(android.app.WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)) }
                    }
                }
            }
        }
        tip(list, tr(R.string.parallax_tip))
        return scroll(list)
    }

    /** Tap things in the picture and say whether they are in front or part of the background. */
    private fun objectsPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.objects))
        if (parallaxBusy) {
            card(list) { nav(it, tr(R.string.parallax_working), tr(R.string.parallax_working_about)) {} }
            return scroll(list)
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val picker = ObjectPicker(this) { some -> actions.visibility = if (some) View.VISIBLE else View.GONE }
        fun apply(marks: ByteArray?) {
            if (parallaxBusy) return
            parallaxBusy = true
            refreshPage()
            Thread {
                val r = Parallax.mark(this, marks)
                runOnUiThread {
                    parallaxBusy = false
                    if (r != Parallax.Result.OK) android.widget.Toast.makeText(this, tr(R.string.objects_failed), android.widget.Toast.LENGTH_LONG).show()
                    refreshPage()
                }
            }.start()
        }
        card(list) { it.addView(picker, LinearLayout.LayoutParams(-1, -2)) }
        card(actions) {
            nav(it, tr(R.string.objects_near), tr(R.string.objects_near_about)) { apply(picker.marked(PictureDepth.NEAR)) }
            nav(it, tr(R.string.objects_far), tr(R.string.objects_far_about)) { apply(picker.marked(PictureDepth.FAR)) }
            nav(it, tr(R.string.objects_auto), tr(R.string.objects_auto_about)) { apply(picker.marked(0)) }
        }
        list.addView(actions, LinearLayout.LayoutParams(-1, -2))
        card(list) { it.addView(ParallaxPreview(this), LinearLayout.LayoutParams(-1, -2)) }
        if (Parallax.hasMarks(this)) card(list) { button(it, tr(R.string.objects_reset)) { apply(null) } }
        tip(list, tr(R.string.objects_tip))
        return scroll(list)
    }

    private fun superPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.super_wallpaper))
        shotCard(list, Shot.SUPER)
        val has = SuperWallpaperService.videoFile(this).exists()
        card(list) {
            button(it, if (has) tr(R.string.change_video) else tr(R.string.choose_video)) {
                val pick = Intent(Intent.ACTION_GET_CONTENT).setType("video/*")
                runCatching { startActivityForResult(pick, REQUEST_SUPER_VIDEO) }
            }
        }
        if (has) {
            card(list) {
                slider(it, tr(R.string.aod_frame), Prefs.SUPER_AOD, 15, 0, 60, "%", tr(R.string.first_frame), tr(R.string.later))
                slider(it, tr(R.string.unlock_point), Prefs.SUPER_SPLIT, 50, 5, 95, "%", tr(R.string.early), tr(R.string.late))
                switch(it, tr(R.string.keep_playing_on_the_home_screen), tr(R.string.the_part_after_the_unlock_point), Prefs.SUPER_LOOP, true)
            }
            card(list) {
                button(it, if (SuperWallpaperService.linkedToAod(this)) tr(R.string.playing_on_aod_too) else tr(R.string.use_on_aod_too)) {
                    Thread {
                        val ok = SuperWallpaperService.linkAod(this)
                        runOnUiThread {
                            android.widget.Toast.makeText(this, if (ok) tr(R.string.aod_now_starts_this_wallpaper) else tr(R.string.couldnt_read_the_video), android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }.start()
                }
                button(it, tr(R.string.set_as_wallpaper)) {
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
        caption(list, tr(R.string.installed_live_wallpapers_and_ports))
        card(list) { c ->
            if (ports.isEmpty()) {
                nav(c, tr(R.string.none_found), tr(R.string.install_a_super_wallpaper_port_and)) {}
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
                                if (linked) tr(R.string.aod_set_from_this_wallpaper) else tr(R.string.this_port_has_no_aod_picture),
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
            tr(R.string.aod_shows_one_frame_of_the),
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
                        android.widget.Toast.makeText(this, tr(R.string.couldnt_use_that_picture), android.widget.Toast.LENGTH_SHORT).show()
                    }
                    if (stack.isNotEmpty()) show(stack[stack.size - 1], 0)
                }
            }.start()
            return
        }
        if (requestCode == REQUEST_SONG) {
            haptics().load(uri)
            return
        }
        if (requestCode == REQUEST_PARALLAX) {
            parallaxBusy = true
            Thread {
                val r = Parallax.import(this, uri)
                runOnUiThread {
                    parallaxBusy = false
                    val say = when (r) {
                        Parallax.Result.OK -> null
                        Parallax.Result.FLAT -> R.string.parallax_no_depth
                        Parallax.Result.FAILED -> R.string.couldnt_use_that_picture
                    }
                    if (say != null) android.widget.Toast.makeText(this, tr(say), android.widget.Toast.LENGTH_LONG).show()
                    refreshPage()
                }
            }.start()
            return
        }
        if (requestCode == REQUEST_CHARGE_VIDEO) {
            Thread {
                val r = ChargeAnimation.importVideo(this, uri)
                runOnUiThread {
                    if (r == SafeImport.Result.OK) prefs.edit().putBoolean(Prefs.CHARGE_ON, true).putString(Prefs.CHARGE_STYLE, Prefs.CHARGE_VIDEO).apply()
                    else android.widget.Toast.makeText(this, SafeImport.message(r, ChargeAnimation.MAX_VIDEO_BYTES), android.widget.Toast.LENGTH_LONG).show()
                    refreshPage()
                }
            }.start()
            return
        }
        if (requestCode == REQUEST_VORTEX_BG) {
            Thread {
                val ok = UnlockEffect.importBackground(this, uri)
                runOnUiThread {
                    if (!ok) android.widget.Toast.makeText(this, tr(R.string.couldnt_use_that_picture), android.widget.Toast.LENGTH_SHORT).show()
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
                        android.widget.Toast.makeText(this, tr(R.string.couldnt_use_that_picture), android.widget.Toast.LENGTH_SHORT).show()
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
                    else android.widget.Toast.makeText(this, SafeImport.message(r), android.widget.Toast.LENGTH_LONG).show()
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
                    android.widget.Toast.makeText(this, tr(R.string.couldnt_use_that_file), android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun lookPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.look))
        previewCard(list)
        caption(list, tr(R.string.island_colour))
        card(list) {
            colors(it, Prefs.ISLAND_COLOR, Color.BLACK, intArrayOf(Color.BLACK, 0xFF1C1C1E.toInt(), 0xFF0B1A33.toInt(), 0xFF2A0F1C.toInt(), 0xFF0E2416.toInt(), 0xFF2B2B2B.toInt()))
        }
        caption(list, tr(R.string.accent_colour))
        card(list) {
            switch(it, tr(R.string.album_art_colours), tr(R.string.the_player_takes_the_colours_of_2), Prefs.ART_THEME, true)
            switch(it, tr(R.string.auto_accent), tr(R.string.auto_accent_about), Prefs.ISLAND_ACCENT_AUTO, false) { }
            if (!prefs.getBoolean(Prefs.ISLAND_ACCENT_AUTO, false)) colors(it, Prefs.ISLAND_ACCENT, Color.WHITE, intArrayOf(Color.WHITE, 0xFF3E7BF6.toInt(), 0xFF34C759.toInt(), 0xFFFF9F0A.toInt(), 0xFFFF375F.toInt(), 0xFFBF5AF2.toInt()))
        }
        card(list) {
            switch(it, tr(R.string.show_album_art), tr(R.string.on_the_side_punch_the_record), Prefs.SHOW_ART, true)
            slider(it, tr(R.string.record_size), Prefs.RECORD_SIZE, 100, 70, 140, "%")
        }
        caption(list, tr(R.string.open_island_design))
        card(list) {
            switch(it, tr(R.string.liquid_glass_player), tr(R.string.the_open_island_shows_the_screen), Prefs.ISLAND_GLASS, true) { on ->
                // Glass needs the capture, and the capture is only there for the glass.
                if (!on && CaptureHub.running) CaptureService.stop(this)
                if (on && !CaptureHub.running) startGlass()
            }
            if (prefs.getBoolean(Prefs.ISLAND_GLASS, true)) {
                choice(
                    it, tr(R.string.glass_on), Prefs.ISLAND_GLASS_WHERE, Prefs.GLASS_OPEN,
                    listOf(Prefs.GLASS_OPEN to tr(R.string.the_open_island), Prefs.GLASS_ALWAYS to tr(R.string.also_the_small_pill_black_over)),
                )
                choice(
                    it, tr(R.string.live_glass_refresh_rate), Prefs.GLASS_FPS, "60",
                    listOf("60" to tr(R.string.n60_fps_saves_battery), "90" to tr(R.string.n90_fps), "120" to tr(R.string.n120_fps_needs_the_screen_at)),
                )
                captureButton(it)
                nav(it, tr(R.string.glass_style), tr(R.string.blur_refraction_reflection_rim_and_shadow)) { open(::glassStylePage) }
            }
        }
        if (prefs.getBoolean(Prefs.ISLAND_GLASS, true)) glassPreviewCard(list, GlassPreview.Shape.OPEN)
        tip(
            list,
            tr(R.string.liquid_glass_needs_androids_screen_capture),
        )
        return scroll(list)
    }

    /** Which apps go into the island: the ones seen there first, then all the others. */
    private fun pourAppsPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.which_apps))
        tip(list, tr(R.string.which_apps_tip))
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.addView(rows, LinearLayout.LayoutParams(-1, -2))
        card(list) {
            button(it, tr(R.string.back_to_the_usual_choice)) {
                PourApps.reset(prefs)
                show(stack[stack.size - 1], 0)
            }
        }
        class App(val pkg: String, val name: String, val icon: android.graphics.drawable.Drawable?, val on: Boolean)
        // Names and icons of every app take a moment to read.
        Thread {
            val apps = runCatching {
                packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                    .distinctBy { it.activityInfo.packageName }
                    .filter { it.activityInfo.packageName != packageName }
                    .map { r ->
                        val pkg = r.activityInfo.packageName
                        App(pkg, r.loadLabel(packageManager).toString(), runCatching { r.loadIcon(packageManager) }.getOrNull(), PourApps.may(this, prefs, pkg))
                    }
                    .sortedBy { it.name.lowercase() }
            }.getOrDefault(emptyList())
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val seen = prefs.getStringSet(Prefs.ISLAND_POUR_APPS, null).orEmpty()
                val (first, rest) = apps.partition { it.pkg in seen }
                for ((title, part) in listOf(R.string.seen_in_the_island to first, R.string.all_other_apps to rest)) {
                    if (part.isEmpty()) continue
                    caption(rows, tr(title))
                    card(rows) { c ->
                        for (a in part) {
                            val sw = KitSwitch(this).apply {
                                setInitial(a.on)
                                onChange = { on -> PourApps.choose(prefs, a.pkg, on) }
                            }
                            val row = rowBox { sw.toggle() }
                            row.addView(android.widget.ImageView(this).apply { setImageDrawable(a.icon) }, LinearLayout.LayoutParams(px(36f), px(36f)).apply { rightMargin = px(16f) })
                            row.addView(titles(a.name, null), LinearLayout.LayoutParams(0, -2, 1f))
                            row.addView(sw)
                            c.addView(row)
                        }
                    }
                }
            }
        }.start()
        return scroll(list)
    }

    private fun motionPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.motion))
        previewCard(list)
        card(list) {
            slider(it, tr(R.string.speed), Prefs.ISLAND_SPEED, 50, 0, 100, "", tr(R.string.slow), tr(R.string.fast))
            slider(it, tr(R.string.bounciness), Prefs.ISLAND_BOUNCE, 50, 0, 100, "", tr(R.string.calm), tr(R.string.jelly))
        }
        card(list) {
            slider(it, tr(R.string.close_the_record_after), Prefs.AUTO_CLOSE, 12, 4, 30, tr(R.string.unit_s))
        }
        return scroll(list)
    }

    /** Leaving an app sends it into the pill: whether, and which apps. */
    private fun pourPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.apps_into_the_island))
        shotCard(list, Shot.POUR)
        card(list) {
            switch(it, tr(R.string.apps_go_into_the_island), tr(R.string.leave_your_player_or_a_running), Prefs.ISLAND_POUR, true)
            nav(it, tr(R.string.which_apps), tr(R.string.which_apps_about)) { open(::pourAppsPage) }
        }
        tip(list, tr(R.string.for_this_it_keeps_a_picture))
        if (!Prefs.oneBody(prefs)) tip(list, tr(R.string.these_work_in_the_pill_style))
        return scroll(list)
    }

    /** Everything else that is going on, as dots beside the pill. */
    private fun dotsPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.dots))
        shotCard(list, Shot.DOTS)
        val pill = Prefs.oneBody(prefs)
        card(list) {
            switch(it, tr(R.string.split_like_liquid), tr(R.string.with_more_than_one_thing_going), Prefs.ISLAND_SPLIT, true)
            switch(it, tr(R.string.a_dot_for_everything), tr(R.string.torch_charging_screen_recording_new_notifications), Prefs.ISLAND_DOT_ALL, true)
            slider(it, tr(R.string.dot_size), Prefs.ISLAND_DOT_SIZE, 100, 45, 100, "%", tr(R.string.tiny), tr(R.string.like_the_pill))
            slider(it, tr(R.string.personality), Prefs.ISLAND_SPLIT_PLAY, 70, 0, 100, "", tr(R.string.calm), tr(R.string.playful))
            slider(it, tr(R.string.stretch), Prefs.ISLAND_SPLIT_STRETCH, 65, 0, 100, "", tr(R.string.snaps_early), tr(R.string.stringy))
            slider(it, tr(R.string.gap), Prefs.ISLAND_SPLIT_GAP, 7, 3, 16, tr(R.string.unit_dp), tr(R.string.close), tr(R.string.far))
            if (pill) button(it, tr(R.string.show_me_on_the_pill)) {
                if (IslandAccessibilityService.instance?.demoSplit() != true) {
                    android.widget.Toast.makeText(this, tr(R.string.turn_the_island_on_first), android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
        tip(list, if (pill) tr(R.string.tap_a_dot_to_bring_it) else tr(R.string.these_work_in_the_pill_style))
        return scroll(list)
    }

    private fun eventsPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.live_events))
        shotCard(list, Shot.EVENTS)
        caption(list, tr(R.string.ev_media))
        card(list) {
            switch(it, tr(R.string.music), tr(R.string.punches_or_pill_while_something_plays), Prefs.EV_MUSIC, true)
            switch(it, tr(R.string.volume), tr(R.string.a_level_bar_while_media_plays), Prefs.EV_VOLUME, true)
        }
        caption(list, tr(R.string.ev_messages))
        card(list) {
            switch(it, tr(R.string.notifications), tr(R.string.pops_open_with_the_apps_icon), Prefs.EV_NOTIFICATIONS, true)
            slider(it, tr(R.string.keep_notifications_open_for), Prefs.EV_DURATION, 4, 2, 8, tr(R.string.unit_s))
            switch(it, tr(R.string.calls), tr(R.string.answer_or_decline_from_the_island), Prefs.EV_CALLS, true)
        }
        caption(list, tr(R.string.ev_running))
        card(list) {
            switch(it, tr(R.string.timers_and_stopwatches), tr(R.string.time_left_right_next_to_the), Prefs.EV_TIMERS, true)
            switch(it, tr(R.string.navigation), tr(R.string.next_turn_from_maps_and_other), Prefs.EV_NAVIGATION, true)
            switch(it, tr(R.string.live_updates_and_progress), tr(R.string.downloads_uploads_and_other_progress_from), Prefs.EV_PROGRESS, true)
        }
        caption(list, tr(R.string.ev_phone))
        card(list) {
            switch(it, tr(R.string.charging), tr(R.string.battery_level_when_you_plug_in), Prefs.EV_CHARGING, true)
            nav(it, tr(R.string.system_events), tr(R.string.unlock_battery_wi_fi_bluetooth_sound)) { open(::systemEventsPage) }
        }
        tip(list, tr(R.string.tap_the_small_pill_to_open))
        return scroll(list)
    }

    private fun torchPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.torch))
        shotCard(list, Shot.TORCH)
        card(list) {
            nav(
                it, tr(R.string.use_betteruis_own_torch_button),
                if (Build.VERSION.SDK_INT >= 33) tr(R.string.in_your_control_panel_quick_settings)
                else tr(R.string.in_your_control_panel_quick_settings_2),
            ) { addTorchTile() }
            nav(it, tr(R.string.shake_actions), tr(R.string.in_shake), state = shakeLabel()) { open(::shakePage) }
        }
        card(list) {
            switch(it, tr(R.string.torch_card), tr(R.string.opens_with_the_beam_when_the), Prefs.EV_FLASHLIGHT, true)
        }
        card(list) {
            switch(it, tr(R.string.fade_in_and_out), tr(R.string.on_rises_from_the_lowest_strength), Prefs.FLASH_FADE, true)
            slider(it, tr(R.string.time_per_step), Prefs.FLASH_FADE_MS, 60, 20, 200, tr(R.string.unit_ms), tr(R.string.quick), tr(R.string.slow))
        }
        tip(list, tr(R.string.the_fade_works_from_betteruis_torch))
        return scroll(list)
    }

    private fun shakeLabel(): String {
        fun action(key: String) = Actions.label(prefs.getString(key, null) ?: Actions.default(key))
        return listOfNotNull(
            if (prefs.getBoolean(Prefs.SHAKE_TORCH, false)) tr(R.string.chop, action(Prefs.SHAKE_CHOP_ACTION)) else null,
            if (prefs.getBoolean(Prefs.SHAKE_FLICK, false)) tr(R.string.flick, action(Prefs.SHAKE_FLICK_ACTION)) else null,
        ).joinToString(" · ").ifEmpty { tr(R.string.off) }
    }

    private fun shakePage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.shake_actions))
        if (!isAccessibilityEnabled()) card(list) {
            nav(it, tr(R.string.turn_on_accessibility_first), tr(R.string.you_can_try_the_moves_here)) { open(::permissionsPage) }
        }
        fun demo(card: LinearLayout, g: ShakeSense.Gesture) = card.addView(GestureDemo(this, g), LinearLayout.LayoutParams(-1, -2))
        caption(list, tr(R.string.chop_chop))
        card(list) {
            demo(it, ShakeSense.Gesture.CHOP)
            switch(it, tr(R.string.chop_twice), tr(R.string.two_quick_chops_with_the_phone), Prefs.SHAKE_TORCH, false)
            action(it, tr(R.string.what_it_does), Prefs.SHAKE_CHOP_ACTION)
            again(it, Prefs.SHAKE_CHOP_ACTION)
            slider(it, tr(R.string.sensitivity), Prefs.SHAKE_CHOP_SENSITIVITY, ShakeSense.sensitivity(prefs, Prefs.SHAKE_CHOP_SENSITIVITY), 0, 100, "", tr(R.string.hard_chops), tr(R.string.light_chops))
        }
        caption(list, tr(R.string.flick_2))
        if (ShakeSense.hasGyro(this)) card(list) {
            demo(it, ShakeSense.Gesture.FLICK)
            switch(it, tr(R.string.flick_twice), tr(R.string.twist_your_wrist_out_and_back), Prefs.SHAKE_FLICK, false)
            action(it, tr(R.string.what_it_does), Prefs.SHAKE_FLICK_ACTION)
            again(it, Prefs.SHAKE_FLICK_ACTION)
            slider(it, tr(R.string.sensitivity), Prefs.SHAKE_FLICK_SENSITIVITY, ShakeSense.sensitivity(prefs, Prefs.SHAKE_FLICK_SENSITIVITY), 0, 100, "", tr(R.string.hard_flicks), tr(R.string.light_flicks))
        } else tip(list, tr(R.string.this_phone_has_no_gyroscope_so))
        caption(list, tr(R.string.both))
        card(list) {
            switch(it, tr(R.string.vibration), tr(R.string.long_when_something_turns_on_or), Prefs.SHAKE_BUZZ, true)
            switch(it, tr(R.string.also_with_the_screen_off), tr(R.string.only_for_the_torch_and_not), Prefs.SHAKE_SCREEN_OFF, false)
        }
        tip(list, tr(R.string.do_the_same_move_again_to))
        return scroll(list)
    }

    /** For actions that open an app: whether the same move leaves it again, and how. */
    private fun again(card: LinearLayout, key: String) {
        if (!Actions.opensApp(prefs.getString(key, null) ?: Actions.default(key))) return
        switch(card, tr(R.string.again_to_leave), tr(R.string.do_the_same_move_while_the), key + Prefs.AGAIN_SUFFIX, true) { }
        if (prefs.getBoolean(key + Prefs.AGAIN_SUFFIX, true)) choice(
            card, tr(R.string.the_second_time), key + Prefs.AGAIN_HOW_SUFFIX, Prefs.AGAIN_CLOSE,
            listOf(Prefs.AGAIN_CLOSE to tr(R.string.close_the_app), Prefs.AGAIN_BACK to tr(R.string.go_back_a_page)),
        )
    }

    /** Asks Android to put BetterUI's torch button in the control panel (Android 13 and up). */
    private fun addTorchTile() {
        val how = { toast(tr(R.string.open_the_control_panel_tap_edit)) }
        if (Build.VERSION.SDK_INT < 33) return how()
        runCatching {
            getSystemService(android.app.StatusBarManager::class.java).requestAddTileService(
                ComponentName(this, TorchTileService::class.java), tr(R.string.torch_fade),
                android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_torch),
                mainExecutor,
            ) { r ->
                when (r) {
                    android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> toast(tr(R.string.added_to_your_control_panel))
                    android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> toast(tr(R.string.its_already_in_your_control_panel))
                    android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit
                    else -> how()
                }
            }
        }.onFailure { how() }
    }

    private fun toast(t: String) = android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_LONG).show()

    private fun systemEventsPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.system_events))
        var group = 0
        var current: LinearLayout? = null
        for (d in SystemEvents.ALL) {
            if (d.group != group) {
                group = d.group
                caption(list, tr(group))
                card(list) { current = it }
            }
            current?.let { switch(it, d.title, d.summary, Prefs.EV_SYS_PREFIX + d.id, true) }
        }
        tip(list, tr(R.string.each_pops_the_punches_or_the))
        return scroll(list)
    }

    private fun actionsPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.quick_actions))
        shotCard(list, Shot.TOUCH)
        card(list) {
            action(it, tr(R.string.tap), Prefs.ACTION_TAP)
            action(it, tr(R.string.double_tap_2), Prefs.ACTION_DOUBLE_TAP)
            action(it, tr(R.string.long_press), Prefs.ACTION_LONG_PRESS)
            action(it, tr(R.string.swipe_down), Prefs.ACTION_SWIPE_DOWN)
        }
        tip(list, tr(R.string.these_work_on_the_camera_punch))
        return scroll(list)
    }

    private fun punchPage(): View {
        buildingPunchPage = true
        val list = pageList()
        titleBar(list, tr(R.string.camera_punch))
        shotCard(list, Shot.PUNCHES)
        caption(list, tr(R.string.camera_position))
        card(list) {
            val metrics = windowManager.currentWindowMetrics
            val found = CameraHole.of(metrics, prefs)
            val shapes = listOf(Prefs.SHAPE_AUTO to tr(R.string.find_it), Prefs.SHAPE_ROUND to tr(R.string.shape_round), Prefs.SHAPE_U to tr(R.string.shape_u))
            choice(it, tr(R.string.camera_shape), Prefs.PUNCH_SHAPE, Prefs.SHAPE_AUTO, if (found == null) shapes else
                listOf(Prefs.SHAPE_AUTO to tr(R.string.find_it) + if (prefs.getString(Prefs.PUNCH_SHAPE, Prefs.SHAPE_AUTO) != Prefs.SHAPE_AUTO) "" else " · " + tr(if (found.u) R.string.shape_found_u else R.string.shape_found_round)) + shapes.drop(1))
            val hole = found?.let { h -> IslandView.cornerOf(h.x, metrics.bounds.width()) }
            val about = if (hole == -1) R.string.your_camera_is_top_left else if (hole == 1) R.string.your_camera_is_top_right else R.string.corner_camera_about
            switch(it, tr(R.string.corner_camera), tr(about), Prefs.PUNCH_CORNER, false)
            choice(it, tr(R.string.where_it_is), Prefs.PUNCH_CORNER_SIDE, Prefs.CORNER_AUTO, listOf(Prefs.CORNER_AUTO to tr(R.string.find_it), Prefs.CORNER_LEFT to tr(R.string.top_left), Prefs.CORNER_RIGHT to tr(R.string.top_right)))
        }
        tip(list, tr(R.string.shape_about))
        caption(list, tr(R.string.three_cameras))
        card(list) {
            switch(it, tr(R.string.always_show_all_3_punches), tr(R.string.with_nothing_playing_they_look_like), Prefs.ALWAYS_PUNCHES, false)
            switch(it, tr(R.string.camera_lens_look), tr(R.string.still_realistic_lenses_in_the_side), Prefs.LENS_ON, true)
            choice(it, tr(R.string.lens_style), Prefs.LENS_STYLE, Prefs.LENS_MAIN, listOf(Prefs.LENS_MAIN to tr(R.string.lens_wide), Prefs.LENS_TELE to tr(R.string.telephoto), Prefs.LENS_SENSOR to tr(R.string.depth_sensor)))
            slider(it, tr(R.string.lens_size), Prefs.LENS_SIZE, 100, 50, 100, "%", tr(R.string.small), tr(R.string.fills_the_punch))
            slider(it, tr(R.string.lens_tint), Prefs.LENS_TINT, 50, 0, 100, "%", tr(R.string.clear), tr(R.string.coloured))
            colors(it, Prefs.LENS_COLOR, CameraLens.DEFAULT_COLOR, CameraLens.COLORS)
            switch(it, tr(R.string.keep_the_big_camera_always_on), tr(R.string.the_middle_camera_stays_bigger_than), Prefs.BIG_MAIN, false)
        }
        caption(list, tr(R.string.bigger_punch))
        card(list) {
            slider(it, tr(R.string.size), Prefs.BIG_PUNCH, 0, 0, 40, "", tr(R.string.real), tr(R.string.big))
            button(it, tr(R.string.revert_to_the_real_size)) {
                prefs.edit().putInt(Prefs.BIG_PUNCH, 0).apply()
                show(stack[stack.size - 1], 0)
            }
        }
        caption(list, tr(R.string.line_up_with_the_camera))
        card(list) {
            slider(it, tr(R.string.size), Prefs.PUNCH_SCALE, 100, 70, 140, "%")
            slider(it, tr(R.string.left_right), Prefs.PUNCH_OFFSET_X, 0, -60, 60, tr(R.string.unit_px))
            slider(it, tr(R.string.up_down), Prefs.PUNCH_OFFSET_Y, 0, -30, 30, tr(R.string.unit_px))
            button(it, tr(R.string.revert_calibration)) {
                prefs.edit().putInt(Prefs.PUNCH_SCALE, 100).putInt(Prefs.PUNCH_OFFSET_Y, 0).putInt(Prefs.PUNCH_OFFSET_X, 0).apply()
                show(stack[stack.size - 1], 0)
            }
        }
        tip(list, tr(R.string.while_this_page_is_open_a))
        return scroll(list)
    }

    /** Pill style: keep it on screen, and its size and position around the camera. */
    private fun pillPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.pill))
        previewCard(list)
        card(list) {
            switch(it, tr(R.string.always_show_the_pill), tr(R.string.it_rests_around_the_camera_even), Prefs.PILL_ALWAYS, true)
        }
        caption(list, tr(R.string.size))
        card(list) {
            slider(it, tr(R.string.length), Prefs.PILL_WIDTH, 104, 60, 200, tr(R.string.unit_dp), tr(R.string.short_label), tr(R.string.long_label))
            slider(it, tr(R.string.height), Prefs.PILL_HEIGHT, 100, 80, 140, "%", tr(R.string.slim), tr(R.string.tall))
        }
        caption(list, tr(R.string.position))
        card(list) {
            slider(it, tr(R.string.left_right), Prefs.PILL_X, 0, -24, 24, tr(R.string.unit_dp))
            slider(it, tr(R.string.up_down), Prefs.PILL_Y, 0, -10, 10, tr(R.string.unit_dp))
            button(it, tr(R.string.reset_size_and_position)) {
                prefs.edit().putInt(Prefs.PILL_WIDTH, 104).putInt(Prefs.PILL_HEIGHT, 100).putInt(Prefs.PILL_X, 0).putInt(Prefs.PILL_Y, 0).apply()
                show(stack[stack.size - 1], 0)
            }
        }
        tip(list, tr(R.string.changes_show_on_the_real_pill))
        return scroll(list)
    }

    /** Notch style: keep it on screen, its size and corners. */
    private fun notchPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.notch))
        tip(list, tr(R.string.notch_recommended))
        previewCard(list)
        card(list) {
            switch(it, tr(R.string.always_show_the_notch), tr(R.string.always_show_the_notch_about), Prefs.NOTCH_ALWAYS, true)
            if (resources.configuration.smallestScreenWidthDp >= 600) switch(it, tr(R.string.notch_sideways), tr(R.string.notch_sideways_about), Prefs.NOTCH_LANDSCAPE, true)
        }
        caption(list, tr(R.string.size))
        card(list) {
            slider(it, tr(R.string.width), Prefs.NOTCH_WIDTH, Prefs.NOTCH_WIDTH_DEFAULT, 100, 360, tr(R.string.unit_dp), tr(R.string.narrow), tr(R.string.wide))
            slider(it, tr(R.string.height), Prefs.NOTCH_HEIGHT, Prefs.NOTCH_HEIGHT_DEFAULT, 24, 64, tr(R.string.unit_dp), tr(R.string.slim), tr(R.string.tall))
            slider(it, tr(R.string.corners), Prefs.NOTCH_ROUND, 50, 0, 100, "%", tr(R.string.square), tr(R.string.round))
            button(it, tr(R.string.reset_size)) {
                prefs.edit().remove(Prefs.NOTCH_WIDTH).remove(Prefs.NOTCH_HEIGHT).remove(Prefs.NOTCH_ROUND).apply()
                show(stack[stack.size - 1], 0)
            }
        }
        tip(list, tr(R.string.notch_size_tip))
        return scroll(list)
    }

    /** GlassLayer's glass style knobs, shared by the open island, the pill and the flashlight card. */
    private fun glassStylePage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.glass_style))
        glassPreviewCard(list, GlassPreview.Shape.OPEN)
        card(list) {
            // Same knobs as GlassLayer's "Glass style" page, 0 to 200% (100% = its default look).
            slider(it, tr(R.string.blur), Prefs.GLASS_BLUR, 100, 0, 200, "%")
            slider(it, tr(R.string.refraction), Prefs.GLASS_REFRACT, 100, 0, 200, "%")
            slider(it, tr(R.string.reflection), Prefs.GLASS_REFLECT, 100, 0, 200, "%")
            slider(it, tr(R.string.rim), Prefs.GLASS_RIM, 100, 0, 200, "%")
            slider(it, tr(R.string.shadow), Prefs.GLASS_SHADOW, 100, 0, 200, "%")
        }
        return scroll(list)
    }

    private fun permissionsPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.permissions))
        caption(list, tr(R.string.needed))
        card(list) {
            if (!fromStore) nav(it, tr(R.string.allow_restricted_settings), tr(R.string.apps_not_from_the_play_store)) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            nav(it, tr(R.string.notification_access), tr(R.string.music_notifications_calls_and_timers, allowed(isListenerEnabled()))) {
                if (isListenerEnabled()) openSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) else askNotifications()
            }
            nav(it, tr(R.string.accessibility), tr(R.string.lets_the_island_draw_over_the, allowed(isAccessibilityEnabled()))) {
                if (isAccessibilityEnabled()) openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) else askAccessibility()
            }
        }
        card(list) { nav(it, tr(R.string.privacy_policy), tr(R.string.in_privacy), Icons.SHIELD) { open(::privacyPage) } }
        return scroll(list)
    }

    /** Installed by an app store; only then Android doesn't hold back accessibility ("restricted settings"). */
    private val fromStore by lazy {
        runCatching { packageManager.getInstallSourceInfo(packageName).installingPackageName }.getOrNull() == "com.android.vending"
    }

    private fun openSettings(action: String) {
        runCatching { startActivity(Intent(action)) }
    }

    /** Says what a special access is used for, and goes on to Android's page for it only after a yes. */
    private fun ask(title: Int, body: Int, action: String) {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(tr(title))
            .setMessage(tr(body))
            .setPositiveButton(tr(R.string.agree_continue)) { _, _ -> openSettings(action) }
            .setNegativeButton(tr(R.string.not_now), null)
            .setNeutralButton(tr(R.string.privacy_policy)) { _, _ -> open(::privacyPage) }
            .show()
    }

    private fun askAccessibility() = ask(R.string.acc_allow, R.string.acc_consent, Settings.ACTION_ACCESSIBILITY_SETTINGS)

    private fun askNotifications() = ask(R.string.notif_allow, R.string.notif_consent, Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

    /** The whole policy, readable offline. The same text as PRIVACY.md. */
    private fun privacyPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.privacy_policy))
        shotCard(list, Shot.PRIVACY)
        tip(list, tr(R.string.pp_date))
        tip(list, tr(R.string.pp_intro))
        for ((title, body) in listOf(
            R.string.pp_short_t to R.string.pp_short,
            R.string.pp_accessibility_t to R.string.pp_accessibility,
            R.string.pp_trackpad_t to R.string.pp_trackpad,
            R.string.pp_notifications_t to R.string.pp_notifications,
            R.string.pp_wifi_t to R.string.pp_wifi,
            R.string.pp_network_t to R.string.pp_network,
            R.string.pp_audio_t to R.string.pp_audio,
            R.string.pp_vibrate_t to R.string.pp_vibrate,
            R.string.pp_wake_t to R.string.pp_wake,
            R.string.pp_capture_t to R.string.pp_capture,
            R.string.pp_post_t to R.string.pp_post,
            R.string.pp_apps_t to R.string.pp_apps,
            R.string.pp_sensors_t to R.string.pp_sensors,
            R.string.pp_files_t to R.string.pp_files,
            R.string.pp_log_t to R.string.pp_log,
            R.string.pp_links_t to R.string.pp_links,
            R.string.pp_keep_t to R.string.pp_keep,
            R.string.pp_children_t to R.string.pp_children,
            R.string.pp_changes_t to R.string.pp_changes,
            R.string.pp_contact_t to R.string.pp_contact,
        )) card(list) { c ->
            c.addView(text(tr(title), 17f, 600, Color.WHITE).apply { setPadding(px(22f), px(14f), px(22f), px(4f)) })
            c.addView(text(tr(body), 14.5f, 400, 0xB3FFFFFF.toInt()).apply {
                setPadding(px(22f), 0, px(22f), px(14f))
                setLineSpacing(0f, 1.12f)
            })
        }
        return scroll(list)
    }

    // ---- state helpers -----------------------------------------------------------------------

    private fun allowed(ok: Boolean) = if (ok) tr(R.string.allowed) else tr(R.string.not_allowed)

    private fun permissions() = listOf(
        "listener" to isListenerEnabled(),
        "accessibility" to isAccessibilityEnabled(),
    )

    private fun statusLine(): String = when {
        !isAccessibilityEnabled() -> tr(R.string.turn_on_accessibility_to_start)
        !isListenerEnabled() -> tr(R.string.allow_notification_access_for_music_and)
        !prefs.getBoolean(Prefs.ISLAND_ENABLED, true) -> tr(R.string.the_island_is_off)
        else -> RUNNING
    }

    /** How many of the switches on the Live events page are on. */
    private fun eventsState(): String {
        val keys = listOf(
            Prefs.EV_MUSIC, Prefs.EV_VOLUME, Prefs.EV_NOTIFICATIONS, Prefs.EV_CALLS,
            Prefs.EV_TIMERS, Prefs.EV_NAVIGATION, Prefs.EV_PROGRESS, Prefs.EV_CHARGING,
        )
        val on = keys.count { prefs.getBoolean(it, true) }
        return if (on == 0) tr(R.string.off) else tr(R.string.of_on, on, keys.size)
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
        // On a tablet the rows keep a width that reads well, in the middle of the screen.
        val side = px(9.6f).coerceAtLeast((px(resources.configuration.screenWidthDp.toFloat()) - px(WIDEST)) / 2)
        setPadding(side, 0, side, px(32f))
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

    /** "‹  Title" at the top left, as in the phone's own settings. */
    private fun titleBar(list: LinearLayout, title: String) {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(2f), px(14f), px(8f), px(18f))
        }
        bar.addView(text("‹", 34f, 300, Color.WHITE).apply {
            gravity = Gravity.CENTER
            minWidth = px(48f)
            minHeight = px(48f)
            setPadding(0, 0, px(6f), px(4f))
            contentDescription = tr(R.string.back)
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
        list.addView(text(t, 13.5f, 400, Kit.SECONDARY).apply { setPadding(px(22f), px(4f), px(22f), px(16f)) })
    }

    /** A rounded #171719 card; rows added inside get dividers between them. */
    private fun card(list: LinearLayout, fill: (LinearLayout) -> Unit) {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = AppTheme.card(dp)
            setPadding(0, px(4f), 0, px(4f))
        }
        fill(c)
        // Dividers between rows, inset.
        var i = 1
        while (i < c.childCount) {
            c.addView(View(this).apply { setBackgroundColor(Kit.DIVIDER) }, i, LinearLayout.LayoutParams(-1, 1).apply {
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

    /**
     * [value]: the second line is the current setting, so it gets the accent; explanations stay
     * grey. [state]: the current setting on a line of its own, under an explanation.
     */
    private fun titles(title: String, summary: String?, value: Boolean = false, state: String? = null): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(title, 17f, 500, Color.WHITE))
        if (!summary.isNullOrEmpty()) {
            addView(text(summary, 14f, 400, if (value) Kit.SUMMARY else 0xA6FFFFFF.toInt()).apply {
                setPadding(0, px(3f), 0, 0)
                // Room for languages that run longer than English.
                maxLines = 7
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        if (state != null) addView(text(state, 14f, 500, Kit.SUMMARY).apply { setPadding(0, px(3f), 0, 0) })
    }

    private fun nav(card: LinearLayout, title: String, summary: String?, icon: String? = null, value: Boolean = false, state: String? = null, onClick: () -> Unit) {
        val row = rowBox(onClick)
        if (icon != null) row.addView(IconTile(this, icon), LinearLayout.LayoutParams(px(36f), px(36f)).apply { rightMargin = px(16f) })
        row.addView(titles(title, summary, value, state), LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(row)
    }

    /** [then] runs after the change; the page is then rebuilt, for switches that other rows depend on. */
    private fun switch(card: LinearLayout, title: String, summary: String?, key: String, def: Boolean, then: ((Boolean) -> Unit)? = null) {
        val sw = KitSwitch(this).apply {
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
                .setNegativeButton(tr(R.string.cancel), null)
                .show()
        }
    }

    /** The app's language: the phone's, or one of those in locales_config.xml. */
    private fun languageRow(card: LinearLayout) {
        val current = Lang.current()
        val options = listOf(Lang.SYSTEM to tr(R.string.same_as_the_phone)) + Lang.available()
        // The system may keep a region too, like ru-RU, where the list only says ru.
        val language = java.util.Locale.forLanguageTag(current).language
        val idx = options.indexOfFirst { it.first == current }.takeIf { it >= 0 }
            ?: options.indexOfFirst { it.first == language }.coerceAtLeast(0)
        nav(card, tr(R.string.language), options[idx].second, Icons.GLOBE, value = true) {
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(tr(R.string.language))
                .setSingleChoiceItems(options.map { it.second }.toTypedArray(), idx) { d, which ->
                    d.dismiss()
                    Lang.set(options[which].first)
                    refreshPage()
                }
                .setNegativeButton(tr(R.string.cancel), null)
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
                .setNegativeButton(tr(R.string.cancel), null)
                .show()
        }
    }

    private fun pickApp(onPick: (String) -> Unit) {
        val apps = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(tr(R.string.choose_an_app))
            .setItems(apps.map { it.second }.toTypedArray()) { _, which -> onPick(apps[which].first) }
            .setNegativeButton(tr(R.string.cancel), null)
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
    ): KitSlider {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(22f), px(14f), px(18f), px(10f))
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(text(title, 18f, 500, Color.WHITE), LinearLayout.LayoutParams(0, -2, 1f))
        val valueText = text("", 15f, 500, Kit.SUMMARY)
        head.addView(valueText)
        box.addView(head)
        val s = KitSlider(this, min, max)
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
            ends.addView(text(lowLabel, 13f, 400, Kit.SECONDARY), LinearLayout.LayoutParams(0, -2, 1f))
            ends.addView(text(highLabel, 13f, 400, Kit.SECONDARY))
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
        lateinit var sw: KitSwitch
        sw = KitSwitch(this).apply {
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
        row.addView(titles(tr(R.string.show_on_always_on_display), tr(R.string.only_while_the_screen_is_in)), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(sw)
        card.addView(row)
    }

    /** Starts or stops the screen capture that fluid glass (island, pill and flashlight card) sees through. */
    private fun captureButton(card: LinearLayout) {
        if (CaptureHub.running) {
            button(card, tr(R.string.stop_liquid_glass)) {
                CaptureService.stop(this)
            }
        } else {
            button(card, tr(R.string.start_liquid_glass)) { startGlass() }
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
     * Live fluid glass sample with a switch between the surfaces it dresses. It follows the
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
                views[i].setTextColor(if (on) Color.WHITE else Kit.SECONDARY)
                views[i].background = GradientDrawable().apply {
                    cornerRadius = 18 * dp
                    setColor(if (on) AppTheme.withAlpha(AppTheme.accent.color, 150) else 0x14FFFFFF)
                }
            }
        }
        for (s in GlassPreview.Shape.values()) {
            val v = text(s.label, 13.5f, 600, Kit.SECONDARY).apply {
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

    /** The free software in the app. Its licences ask for these names, so they stay. */
    private fun licencesPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.licences))
        tip(list, tr(R.string.licences_about))
        caption(list, tr(R.string.built_on))
        card(list) {
            nav(it, tr(R.string.lawnchair_and_aosp_launcher3), tr(R.string.the_launcher_engine_apache_2_0)) {
                openLink("https://github.com/LawnchairLauncher/lawnchair")
            }
            nav(it, tr(R.string.glasslayer_by_drdisagree_mahmud0808), tr(R.string.liquid_glass_shader_the_framework_adapts)) {
                openLink("https://github.com/Mahmud0808/GlassLayer")
            }
            nav(it, tr(R.string.androidliquidglass_by_kyant), tr(R.string.liquid_glass_groundwork_apache_2_0)) {
                openLink("https://github.com/Kyant0/AndroidLiquidGlass")
            }
            nav(it, tr(R.string.midas_by_intel), tr(R.string.midas_about)) {
                openLink("https://github.com/isl-org/MiDaS")
            }
            nav(it, tr(R.string.magic_touch), tr(R.string.magic_touch_about)) {
                openLink("https://github.com/google-ai-edge/mediapipe")
            }
            nav(it, tr(R.string.material_symbols), tr(R.string.material_symbols_about)) {
                openLink("https://github.com/google/material-design-icons")
            }
            nav(it, tr(R.string.litert), tr(R.string.litert_about)) {
                openLink("https://github.com/google-ai-edge/LiteRT")
            }
        }
        return scroll(list)
    }

    private fun creditsPage(): View {
        val list = pageList()
        titleBar(list, tr(R.string.credits))
        caption(list, tr(R.string.developers))
        card(list) {
            nav(it, "SuleTech", tr(R.string.the_whole_app_animations_and_system_2)) {
                openLink(Links.TIKTOK)
            }
            nav(it, "S23_hype", tr(R.string.the_liquid_glass_framework_and_beta_2)) {
                openLink("https://www.tiktok.com/@s23_hype55")
            }
        }
        card(list) { nav(it, tr(R.string.licences), tr(R.string.in_licences), Icons.INFO) { open(::licencesPage) } }
        tip(list, tr(R.string.open_source_under_gpl_3_0, CoreUi.VERSION_LABEL))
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
                tr(R.string.screen_burn_in),
                tr(R.string.aod_keeps_your_picture_on_the),
                5,
            ),
            Triple(
                tr(R.string.beta_feature),
                tr(R.string.the_picture_is_drawn_over_always),
                3,
            ),
        ),
        tr(R.string.turn_on_fullscreen_aod),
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
            box.addView(text(tr(R.string.of, i + 1, steps.size, title), 20f, 700, Color.WHITE).apply {
                gravity = Gravity.CENTER
                setPadding(0, px(6f), 0, px(12f))
            })
            box.addView(text(body, 15f, 400, Kit.SECONDARY))
            val ok = text("", 17f, 600, Kit.SUMMARY).apply {
                gravity = Gravity.CENTER
                setPadding(0, px(18f), 0, px(14f))
            }
            val cancel = text(tr(R.string.cancel), 16f, 500, Kit.SECONDARY).apply {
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
                        ok.text = tr(R.string.i_understand, left)
                        ok.alpha = 0.4f
                        ok.setOnClickListener(null)
                        left--
                        handler.postDelayed(this, 1000L)
                        if (left < secs - 1) vibe(1)
                        return
                    }
                    ok.text = if (i == steps.size - 1) turnOn else tr(R.string.i_understand_2)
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
        row.addView(text(label, 17f, 600, Kit.SUMMARY).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(row)
    }

    private companion object {
        val RUNNING get() = tr(R.string.running)
        /** The most a page is wide, in dp. */
        const val WIDEST = 680f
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
        const val REQUEST_CHARGE_VIDEO = 50
        const val REQUEST_PARALLAX = 51
        const val REQUEST_SONG = 52
    }
}
