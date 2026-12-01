/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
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

/**
 * BetterUi Island's settings, laid out like One UI's Settings app (SETTINGS_UI and
 * HOMESCREEN_SETTINGS_MENU captures): a big centred title, dark rounded cards, blue summaries,
 * One UI switches and sliders, and "‹ Title" sub-pages. Every change applies live.
 */
class SetupActivity : Activity() {

    private val dp get() = resources.displayMetrics.density
    private lateinit var prefs: SharedPreferences
    private lateinit var host: FrameLayout
    private val stack = ArrayList<() -> View>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs.get(this)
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
        setContentView(host)
        open(::mainPage, animate = false)
    }

    override fun onPause() {
        super.onPause()
        setCalibrating(false)
    }

    private fun setCalibrating(on: Boolean) {
        if (prefs.getBoolean(Prefs.CALIBRATING, false) != on) prefs.edit().putBoolean(Prefs.CALIBRATING, on).apply()
    }

    override fun onResume() {
        super.onResume()
        // Permission states may have changed while the user was in Settings.
        if (stack.isNotEmpty()) show(stack[stack.size - 1], 0)
    }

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

    private fun show(page: () -> View, dir: Int) {
        val old = if (host.childCount > 0) host.getChildAt(0) else null
        buildingPunchPage = false
        val v = page()
        setCalibrating(buildingPunchPage)
        host.addView(v, FrameLayout.LayoutParams(-1, -1))
        if (old != null) {
            if (dir == 0) {
                // Keep the scroll position when refreshing in place.
                val oldScroll = (old as? ScrollView)?.scrollY ?: 0
                (v as? ScrollView)?.post { v.scrollTo(0, oldScroll) }
                host.removeView(old)
            } else {
                v.alpha = 0f
                v.translationX = dir * 60f * dp
                v.animate().alpha(1f).translationX(0f).setDuration(300).setInterpolator(OneUi.EASE).start()
                old.animate().alpha(0f).translationX(-dir * 60f * dp).setDuration(220).setInterpolator(OneUi.EASE)
                    .withEndAction { host.removeView(old) }.start()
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
        header.addView(text("BetterUi Island", 32f, 400, Color.WHITE).apply { gravity = Gravity.CENTER })
        header.addView(text(statusLine(), 15f, 400, OneUi.SECONDARY).apply {
            gravity = Gravity.CENTER
            setPadding(0, (8 * dp).toInt(), 0, 0)
        })
        list.addView(header, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.28f).toInt()))

        val missing = permissions().count { !it.second }
        if (missing > 0) {
            card(list) {
                nav(it, "Finish setting up", "$missing permission${if (missing > 1) "s" else ""} still needed") { open(::permissionsPage) }
            }
        }
        card(list) {
            switch(it, "Dynamic punch", "The island around your camera", Prefs.ISLAND_ENABLED, true)
            choice(
                it, "Style", Prefs.ISLAND_STYLE, Prefs.STYLE_PUNCH,
                listOf(Prefs.STYLE_PUNCH to "Huawei camera punches", Prefs.STYLE_PILL to "Apple pill"),
            )
        }
        card(list) {
            nav(it, "Look", "Colours, album art, liquid glass, refraction") { open(::lookPage) }
            nav(it, "Motion", "Speed ${prefs.getInt(Prefs.ISLAND_SPEED, 50)} · Bounciness ${prefs.getInt(Prefs.ISLAND_BOUNCE, 50)}") { open(::motionPage) }
            nav(it, "Live events", eventsSummary()) { open(::eventsPage) }
            nav(it, "Quick actions", "Double tap: " + Actions.label(prefs.getString(Prefs.ACTION_DOUBLE_TAP, Actions.default(Prefs.ACTION_DOUBLE_TAP))!!)) { open(::actionsPage) }
            nav(it, "Camera punch", "Calibrate, or make it look bigger") { open(::punchPage) }
        }
        card(list) {
            nav(it, "Quick panel and notifications", panelSummary()) { open(::panelPage) }
        }
        card(list) {
            nav(it, "Super wallpaper", if (SuperWallpaperService.videoFile(this).exists()) "Your video, lock to home" else "A live wallpaper from your own video") { open(::superPage) }
            nav(it, "AOD image (beta)", if (prefs.getBoolean(Prefs.AOD_ENABLED, false)) "On" else "A picture of yours on Always On Display") { open(::aodPage) }
        }
        card(list) {
            nav(it, "Permissions", "${permissions().size - missing} of ${permissions().size} allowed") { open(::permissionsPage) }
            nav(it, "About BetterUi Island", "Version ${runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""} · Open source, GPL-3.0 · No root") {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/noobleguy13-arch/BetterUi")))
            }
        }
        return scroll(list)
    }

    private fun aodPage(): View {
        val list = pageList()
        titleBar(list, "AOD image (beta)")
        val has = AodOverlay.mediaFile(this).exists()
        card(list) {
            button(it, if (has) "Change picture or video" else "Choose picture or video") {
                // The system photo picker offers both pictures and videos.
                val pick = if (Build.VERSION.SDK_INT >= 33) {
                    Intent(android.provider.MediaStore.ACTION_PICK_IMAGES)
                } else {
                    Intent(Intent.ACTION_GET_CONTENT).setType("*/*")
                        .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                }
                runCatching { startActivityForResult(pick, REQUEST_AOD_IMAGE) }
            }
        }
        if (has) {
            card(list) {
                switch(it, "Show on Always On Display", "Only while the screen is in AOD, never while you use the phone", Prefs.AOD_ENABLED, false)
            }
            card(list) {
                choice(
                    it, "Brightness", Prefs.AOD_LEVEL, Prefs.AOD_MID,
                    listOf(Prefs.AOD_LOW to "Low, for night", Prefs.AOD_MID to "Medium", Prefs.AOD_HIGH to "High, for indoor light"),
                )
                slider(it, "Size", Prefs.AOD_SIZE, 100, 40, 100, "%", "Room for the clock", "Full screen")
                slider(it, "Fade duration", Prefs.AOD_FADE, 450, 0, 2000, " ms", "Instant", "Slow")
            }
        }
        caption(list, "Emergency stop")
        card(list) {
            button(it, "Stop now") {
                AodOverlay.emergencyStop(this)
                android.widget.Toast.makeText(this, "AOD image is off", android.widget.Toast.LENGTH_SHORT).show()
                show(::aodPage, 0)
            }
        }
        caption(list, "Diagnostics (beta)")
        card(list) {
            button(it, "Copy diagnostic log") {
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("BetterUi AOD log", AodLog.text(this).ifEmpty { "(empty)" }))
                android.widget.Toast.makeText(this, "Log copied. Paste it in the chat.", android.widget.Toast.LENGTH_SHORT).show()
            }
            button(it, "Clear log") {
                AodLog.clear(this)
                android.widget.Toast.makeText(this, "Log cleared", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        tip(
            list,
            "If the picture ever stays on top of your screen, press volume down three times quickly. " +
                "It turns this off at once. The picture never takes your touches, and it goes away as soon as the screen turns on. " +
                "Videos play muted and on a loop, only while AOD is showing; they use more battery than a picture. " +
                "A still picture on AOD can burn into an OLED screen over time, so it moves by a few pixels every minute.",
        )
        return scroll(list)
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
                slider(it, "AOD part ends at", Prefs.SUPER_AOD, 15, 0, 60, "%", "First frame", "Later")
                slider(it, "Unlock point", Prefs.SUPER_SPLIT, 50, 5, 95, "%", "Early", "Late")
                switch(it, "Keep playing on the home screen", "The part after the unlock point loops; off holds its last frame", Prefs.SUPER_LOOP, true)
            }
            card(list) {
                button(it, if (SuperWallpaperService.linkedToAod(this)) "Playing on AOD too" else "Use on AOD too") {
                    Thread {
                        val ok = SuperWallpaperService.linkAod(this)
                        runOnUiThread {
                            android.widget.Toast.makeText(this, if (ok) "AOD now plays this wallpaper's opening" else "Couldn't read the video", android.widget.Toast.LENGTH_SHORT).show()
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
        caption(list, "Unlock effect")
        card(list) {
            choice(
                it, "Effect", Prefs.UNLOCK_EFFECT, Prefs.UNLOCK_NONE,
                listOf(
                    Prefs.UNLOCK_NONE to "None",
                    Prefs.UNLOCK_FADE to "Fade from dark",
                    Prefs.UNLOCK_IRIS to "Iris from the fingerprint",
                    Prefs.UNLOCK_CURTAIN to "Curtain lift",
                    Prefs.UNLOCK_GLOW to "Glow",
                ),
            )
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
                                if (linked) "AOD set from this wallpaper" else "This port has no AOD picture of its own; choose one under AOD image",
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
            "AOD plays the video's opening and holds where it ends. Turn the screen on and the lock screen carries on from that frame to the unlock point. Unlock and it plays on into the home screen, so AOD, lock and home are one motion. " +
                "The unlock effect plays on top of the system's own unlock animation. " +
                "When you set it, choose Home and lock screens. The video stays on your phone; nothing is uploaded. Ports are their own apps: BetterUi lists and applies them, it doesn't ship any.",
        )
        return scroll(list)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == REQUEST_SUPER_VIDEO) {
            Thread {
                val ok = SuperWallpaperService.importVideo(this, uri)
                runOnUiThread {
                    if (ok) show(::superPage, 0)
                    else android.widget.Toast.makeText(this, "Couldn't use that video", android.widget.Toast.LENGTH_SHORT).show()
                }
            }.start()
            return
        }
        if (requestCode != REQUEST_AOD_IMAGE) return
        Thread {
            val ok = AodOverlay.importMedia(this, uri)
            runOnUiThread {
                if (ok) {
                    prefs.edit().putBoolean(Prefs.AOD_ENABLED, true).apply()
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
        caption(list, "Island colour")
        card(list) {
            colors(it, Prefs.ISLAND_COLOR, Color.BLACK, intArrayOf(Color.BLACK, 0xFF1C1C1E.toInt(), 0xFF0B1A33.toInt(), 0xFF2A0F1C.toInt(), 0xFF0E2416.toInt(), 0xFF2B2B2B.toInt()))
        }
        caption(list, "Accent colour")
        card(list) {
            switch(it, "Match the album art", "Meter and progress take the cover's colour", Prefs.ACCENT_FROM_ART, false)
            colors(it, Prefs.ISLAND_ACCENT, Color.WHITE, intArrayOf(Color.WHITE, 0xFF3E7BF6.toInt(), 0xFF34C759.toInt(), 0xFFFF9F0A.toInt(), 0xFFFF375F.toInt(), 0xFFBF5AF2.toInt()))
        }
        card(list) {
            switch(it, "Show album art", "On the side punch, the record and the pill", Prefs.SHOW_ART, true)
            slider(it, "Record size", Prefs.RECORD_SIZE, 100, 70, 140, "%")
        }
        tip(list, "The pill and the punches are always pure black, so they read as part of the camera. Liquid glass lives on the control panel.")
        return scroll(list)
    }

    private fun motionPage(): View {
        val list = pageList()
        titleBar(list, "Motion")
        card(list) {
            slider(it, "Speed", Prefs.ISLAND_SPEED, 50, 0, 100, "", "Slow", "Fast")
            slider(it, "Bounciness", Prefs.ISLAND_BOUNCE, 50, 0, 100, "", "Calm", "Jelly")
        }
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
        }
        card(list) {
            slider(it, "Keep notifications open for", Prefs.EV_DURATION, 4, 2, 8, " s")
        }
        tip(list, "Tap the small pill to open it, tap again to open the app. Long-press goes straight to the app. Silent notifications and Do not disturb are respected.")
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
        tip(list, "These work on the camera punch when the island isn't showing anything. While music or an event is in the island, taps control that instead.")
        return scroll(list)
    }

    private fun punchPage(): View {
        buildingPunchPage = true
        val list = pageList()
        titleBar(list, "Camera punch")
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

    private fun panelPage(): View {
        val list = pageList()
        titleBar(list, "Quick panel")
        // (also holds the notification shade's switch)
        card(list) {
            switch(it, "Quick panel", "Swipe down from the top right", Prefs.PANEL_ENABLED, true)
            slider(it, "Pull-down area", Prefs.PANEL_TRIGGER_WIDTH, 40, 20, 60, "% of the top edge")
        }
        caption(list, "Animation")
        card(list) {
            choice(
                it, "Style", Prefs.PANEL_ANIM, Prefs.ANIM_COLOROS,
                listOf(
                    Prefs.ANIM_COLOROS to "ColorOS (rows drop in, follows your finger)",
                    Prefs.ANIM_ONEUI to "One UI (fades in together)",
                    Prefs.ANIM_POUR to "Pour (liquid from the corner)",
                ),
            )
            switch(it, "Follow your finger", "The panel tracks the swipe, then springs open", Prefs.PANEL_FOLLOW, true)
            slider(it, "Speed", Prefs.PANEL_SPEED, 50, 0, 100, "", "Slow", "Fast")
            slider(it, "Bounciness", Prefs.PANEL_BOUNCE, 50, 0, 100, "", "Calm", "Jelly")
        }
        caption(list, "Background")
        card(list) {
            choice(
                it, "Behind the panel", Prefs.PANEL_BACKDROP, Prefs.BACKDROP_GLASS,
                listOf(
                    Prefs.BACKDROP_GLASS to "Liquid glass (see-through, uses screen capture)",
                    Prefs.BACKDROP_BLUR to "Blur (Android's window blur)",
                    Prefs.BACKDROP_SOLID to "Solid colour (easiest to read)",
                ),
            )
            val mode = prefs.getString(Prefs.PANEL_BACKDROP, Prefs.BACKDROP_GLASS)
            if (mode == Prefs.BACKDROP_SOLID || mode == Prefs.BACKDROP_GLASS) {
                colors(it, Prefs.PANEL_SOLID_COLOR, 0xFF0E0E10.toInt(), intArrayOf(0xFF0E0E10.toInt(), 0xFF000000.toInt(), 0xFF1C1C1E.toInt(), 0xFF0B1A33.toInt(), 0xFF1E1426.toInt(), 0xFF10221A.toInt()))
            }
            if (mode == Prefs.BACKDROP_GLASS) {
                if (CaptureHub.running) {
                    button(it, "Stop liquid glass") {
                        CaptureService.stop(this)
                        it.postDelayed({ show(stack[stack.size - 1], 0) }, 300)
                    }
                } else {
                    button(it, "Start liquid glass") {
                        if (Build.VERSION.SDK_INT >= 33 &&
                            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                        ) {
                            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 3)
                        }
                        startActivity(Intent(this, CaptureConsentActivity::class.java))
                    }
                }
            }
        }
        tip(
            list,
            "Liquid glass: when the panel opens, it takes one picture of the screen behind it and shows it frosted, " +
                "darkened and bent through the glass edges. It needs Android's screen capture: Android asks each time " +
                "it starts and shows its recording icon. Nothing is saved or sent. Until it's started (or after Android " +
                "stops it, e.g. when the phone locks), the panel uses the solid colour above.",
        )
        caption(list, "Glass style")
        card(list) {
            // Same knobs as GlassLayer's "Glass style" page, 0 to 200% (100% = its default look).
            slider(it, "Blur", Prefs.GLASS_BLUR, 100, 0, 200, "%")
            slider(it, "Refraction", Prefs.GLASS_REFRACT, 100, 0, 200, "%")
            slider(it, "Reflection", Prefs.GLASS_REFLECT, 100, 0, 200, "%")
            slider(it, "Rim", Prefs.GLASS_RIM, 100, 0, 200, "%")
            slider(it, "Shadow", Prefs.GLASS_SHADOW, 100, 0, 200, "%")
        }
        caption(list, "Blur and dim")
        card(list) {
            slider(it, "Background blur", Prefs.PANEL_BLUR, 50, 0, 100, "%")
            slider(it, "Background dim", Prefs.PANEL_DIM, 40, 0, 100, "%")
            slider(it, "Glass darkness", Prefs.PANEL_GLASS, 15, 0, 100, "%")
            slider(it, "Refraction", Prefs.PANEL_REFRACTION, 50, 0, 100, "%")
        }
        caption(list, "Notification shade")
        card(list) {
            switch(it, "Notification shade", "Swipe down from the top left, left of the camera. Same animation and background as the panel.", Prefs.SHADE_ENABLED, true)
        }
        card(list) {
            button(it, "Try the quick panel") { IslandAccessibilityService.instance?.showPanel() ?: needAccessibility() }
            button(it, "Try the notification shade") { IslandAccessibilityService.instance?.showShade() ?: needAccessibility() }
        }
        return scroll(list)
    }

    private fun permissionsPage(): View {
        val list = pageList()
        titleBar(list, "Permissions")
        caption(list, "Needed")
        card(list) {
            nav(it, "Allow restricted settings", "Only for apps not from the Play Store: App info, ⋮, Allow restricted settings") {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            nav(it, "Notification access", allowed(isListenerEnabled()) + " · music, notifications, calls and timers") {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
            nav(it, "Accessibility", allowed(isAccessibilityEnabled()) + " · lets the island draw over the status bar. It doesn't read your screen.") {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        caption(list, "Optional")
        card(list) {
            nav(it, "Modify system settings", allowed(Settings.System.canWrite(this)) + " · brightness and auto-rotate in the panel") {
                startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
            }
            nav(it, "Do not disturb access", allowed(getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted) + " · the Do not disturb tile") {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            }
        }
        return scroll(list)
    }

    // ---- state helpers -----------------------------------------------------------------------

    private fun allowed(ok: Boolean) = if (ok) "Allowed" else "Not allowed"

    private fun permissions() = listOf(
        "listener" to isListenerEnabled(),
        "accessibility" to isAccessibilityEnabled(),
        "write" to Settings.System.canWrite(this),
        "dnd" to getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted,
    )

    private fun statusLine(): String = when {
        !isAccessibilityEnabled() -> "Turn on Accessibility to start"
        !isListenerEnabled() -> "Allow notification access for music and events"
        !prefs.getBoolean(Prefs.ISLAND_ENABLED, true) -> "The island is off"
        else -> "Running"
    }

    private fun eventsSummary(): String {
        val names = listOf(
            Prefs.EV_MUSIC to "Music", Prefs.EV_NOTIFICATIONS to "Notifications", Prefs.EV_CALLS to "Calls",
            Prefs.EV_TIMERS to "Timers", Prefs.EV_NAVIGATION to "Navigation", Prefs.EV_CHARGING to "Charging",
        ).filter { prefs.getBoolean(it.first, true) }.map { it.second }
        return if (names.isEmpty()) "Off" else names.joinToString(", ")
    }

    private fun panelSummary(): String {
        if (!prefs.getBoolean(Prefs.PANEL_ENABLED, true)) return "Off"
        return when (prefs.getString(Prefs.PANEL_ANIM, Prefs.ANIM_COLOROS)) {
            Prefs.ANIM_ONEUI -> "One UI animation"
            Prefs.ANIM_POUR -> "Pour animation"
            else -> "ColorOS animation"
        }
    }

    private fun needAccessibility() {
        android.widget.Toast.makeText(this, "Turn on BetterUi Island in Accessibility first", android.widget.Toast.LENGTH_SHORT).show()
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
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
        list.addView(text(t, 14f, 600, OneUi.SUMMARY).apply { setPadding(px(22f), px(6f), 0, px(8f)) })
    }

    private fun tip(list: LinearLayout, t: String) {
        list.addView(text(t, 13.5f, 400, OneUi.SECONDARY).apply { setPadding(px(22f), px(4f), px(22f), px(16f)) })
    }

    /** A rounded #171719 card; rows added inside get dividers between them. */
    private fun card(list: LinearLayout, fill: (LinearLayout) -> Unit) {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 26 * dp
                setColor(OneUi.CARD)
            }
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

    private fun rowBox(onClick: (() -> Unit)?) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(64f)
        setPadding(px(22f), px(14f), px(18f), px(14f))
        if (onClick != null) {
            isClickable = true
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x22FFFFFF),
                null,
                GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 26 * dp },
            )
            setOnClickListener { onClick() }
        }
    }

    private fun titles(title: String, summary: String?): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(title, 18f, 500, Color.WHITE))
        if (!summary.isNullOrEmpty()) {
            addView(text(summary, 14.5f, 400, OneUi.SUMMARY).apply {
                setPadding(0, px(3f), 0, 0)
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
            })
        }
    }

    private fun nav(card: LinearLayout, title: String, summary: String?, onClick: () -> Unit) {
        val row = rowBox(onClick)
        row.addView(titles(title, summary), LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(row)
    }

    private fun switch(card: LinearLayout, title: String, summary: String?, key: String, def: Boolean) {
        val sw = OneUiSwitch(this).apply {
            setInitial(prefs.getBoolean(key, def))
            onChange = { prefs.edit().putBoolean(key, it).apply() }
        }
        val row = rowBox { sw.toggle() }
        row.addView(titles(title, summary), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(sw)
        card.addView(row)
    }

    private fun choice(card: LinearLayout, title: String, key: String, def: String, options: List<Pair<String, String>>) {
        val current = prefs.getString(key, def) ?: def
        val label = options.firstOrNull { it.first == current }?.second ?: options.first().second
        nav(card, title, label) {
            val idx = options.indexOfFirst { it.first == current }.coerceAtLeast(0)
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setSingleChoiceItems(options.map { it.second }.toTypedArray(), idx) { d, which ->
                    prefs.edit().putString(key, options[which].first).apply()
                    d.dismiss()
                    show(stack[stack.size - 1], 0)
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
    ) {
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
    }

    private fun colors(card: LinearLayout, key: String, def: Int, options: IntArray) {
        val box = FrameLayout(this).apply { setPadding(px(14f), px(8f), px(14f), px(8f)) }
        box.addView(ColorDots(this, options, prefs.getInt(key, def)) { prefs.edit().putInt(key, it).apply() }, FrameLayout.LayoutParams(-1, -2))
        card.addView(box)
    }

    private fun button(card: LinearLayout, label: String, onClick: () -> Unit) {
        val row = rowBox(onClick)
        row.gravity = Gravity.CENTER
        row.addView(text(label, 17f, 600, OneUi.SUMMARY).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(row)
    }

    private companion object {
        const val REQUEST_AOD_IMAGE = 41
        const val REQUEST_SUPER_VIDEO = 42
    }
}
