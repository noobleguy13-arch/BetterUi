/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlin.math.abs

/**
 * Hosts the island as accessibility overlays. Rootless: an enabled
 * accessibility service may draw TYPE_ACCESSIBILITY_OVERLAY windows above the status bar.
 *
 * The island uses two windows: a large one that only draws (never takes touches) and a small,
 * invisible one sized to whatever can be tapped right now, so the rest of the screen stays usable.
 */
class IslandAccessibilityService : AccessibilityService() {

    private lateinit var wm: WindowManager
    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())
    private val dp get() = resources.displayMetrics.density

    lateinit var media: MediaWatcher
        private set
    private var island: IslandView? = null
    private var touchView: View? = null
    private val touchRect = Rect()

    private var live: LiveEvents? = null
    private var system: SystemEvents? = null

    /**
     * Keeps the island's windows healthy over time: after the screen turns on or the phone is
     * unlocked, and every half minute, it re-reads the cutout, re-adds any window the system
     * dropped, and puts the touch window back on top.
     */
    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val svc = this@IslandAccessibilityService
            CoreLog.guard(svc, "shake") { shake?.refresh() }
            CoreLog.guard(svc, "status pictures") { pictures?.onScreen(i.action != Intent.ACTION_SCREEN_OFF) }
            CoreLog.guard(svc, "companion") { buddy?.onScreen(i.action != Intent.ACTION_SCREEN_OFF) }
            if (i.action == Intent.ACTION_SCREEN_OFF) {
                FrontApp.screenOff()
                CoreLog.guard(svc, "app pour") { pour?.screenOff() }
                CoreLog.guard(svc, "unlock disarm") { UnlockEffect.disarm() }
                CoreLog.guard(svc, "aod arm") { aodOverlay?.arm() }
                return
            }
            // At the lock screen: have the unlock effect ready, so it starts on the unlock's first frame.
            if (i.action == Intent.ACTION_SCREEN_ON) CoreLog.guard(svc, "unlock arm") { UnlockEffect.arm(svc) }
            // The phone is in use: the AOD picture must be gone, whatever the display reports.
            CoreLog.guard(svc, "aod hide") { aodOverlay?.hide(fade = true) }
            if (i.action == Intent.ACTION_USER_PRESENT) CoreLog.guard(svc, "app pour") { pour?.unlocked() }
            if (i.action == Intent.ACTION_USER_PRESENT) CoreLog.guard(svc, "unlock effect") { UnlockEffect.play(svc) }
            heal()
        }
    }
    private val watchdog = object : Runnable {
        override fun run() {
            heal()
            handler.postDelayed(this, WATCHDOG_MS)
        }
    }

    private fun heal() = CoreLog.guard(this, "heal") { healNow() }

    private fun healNow() {
        val v = island
        if (v != null && !v.isAttachedToWindow) {
            runCatching { wm.addView(v, overlayParams(WindowManager.LayoutParams.MATCH_PARENT, (230 * dp).toInt(), false)) }
        }
        val t = touchView
        if (t != null && !t.isAttachedToWindow) {
            runCatching { wm.addView(t, overlayParams(1, 1, false)) }
        }
        updateGeometry()
        updateIsland()
        updateTouchWindow()
    }
    private val punchRect = Rect()

    private val recheck = Runnable { updateIsland() }
    private val autoClose = Runnable {
        island?.close()
        island?.pill?.collapse()
    }
    private val listenerConnected: () -> Unit = {
        if (media.start()) updateIsland()
        live?.refresh()
    }
    /**
     * Settings changes, coalesced. A slider in the settings writes a value on every step of the
     * drag, and each write used to run the whole chain below at once: re-read every island
     * setting, re-scan all notifications, re-post the AOD notification, change the service info
     * over Binder and check files on disk, dozens of times a second, in the same process as the
     * settings screen (the jank testers felt while dragging). Now one pass runs per burst, and the
     * AOD part only when an AOD setting changed.
     */
    private val changed = HashSet<SettingsPart>()
    private var styleChanged = false
    private val applyPrefs = Runnable {
        val parts = HashSet(changed)
        val style = styleChanged
        changed.clear()
        styleChanged = false
        if (!connected) return@Runnable
        if (SettingsPart.AOD in parts) CoreLog.guard(this, "aod refresh") { aodOverlay?.refresh() }
        if (SettingsPart.SHAKE in parts) CoreLog.guard(this, "shake") { shake?.refresh() }
        if (SettingsPart.STANDBY in parts) CoreLog.guard(this, "standby") { standby?.refresh() }
        if (SettingsPart.PICTURES in parts) CoreLog.guard(this, "status pictures") { pictures?.refresh() }
        if (SettingsPart.COMPANION in parts) CoreLog.guard(this, "companion") { buddy?.refresh() }
        if (SettingsPart.CHARGE in parts) CoreLog.guard(this, "charge animation") { chargeAnim?.refresh() }
        CoreLog.guard(this, "settings") {
            island?.applyConfig(prefs)
            if (style) routeLive()
            tuneEvents()
            if (SettingsPart.EVENTS in parts) live?.refresh()
            updateGeometry()
            updateIsland()
            updateTouchWindow()
        }
    }
    /** A new wallpaper: the island's accent follows it, if it is set to. */
    private val wallpaperColors = android.app.WallpaperManager.OnColorsChangedListener { _, which ->
        if (which and android.app.WallpaperManager.FLAG_SYSTEM != 0 && prefs.getBoolean(Prefs.ISLAND_ACCENT_AUTO, false)) {
            CoreLog.guard(this, "wallpaper colours") { island?.applyConfig(prefs) }
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        changed += SettingsPart.of(key)
        if (key == null || key == Prefs.ISLAND_STYLE) styleChanged = true
        handler.removeCallbacks(applyPrefs)
        handler.postDelayed(applyPrefs, PREFS_DEBOUNCE_MS)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        // Android can connect a service again without destroying it (the user toggles it, or the
        // system rebinds after a crash elsewhere): drop the previous windows, receivers and
        // listeners first, or they'd be added twice and leak.
        if (connected) teardown()
        connected = true
        instance = this
        wm = getSystemService(WindowManager::class.java)
        prefs = Prefs.get(this)
        media = MediaWatcher(this) { updateIsland() }
        // Stability (2026-12-06): each part starts on its own. Before, one exception anywhere in
        // here (a window the system refused, a camera service that isn't there, an OEM receiver
        // quirk) crashed the whole service, and after repeated crashes Android can turn
        // the accessibility service off, so the island "just disappears". Now that part is
        // skipped, logged to the on-phone log, and the rest keeps working.
        CoreLog.guard(this, "island windows") { addIslandWindows() }
        island?.applyConfig(prefs)
        island?.pill?.onContentChanged = { updateIsland() }
        island?.onGlanceEnd = { updateIsland() }
        pour = AppPour(
            this,
            params = { overlayParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, false).apply { windowAnimations = 0 } },
            ownedBy = { pkg ->
                val pill = island?.pill
                // A notification key is user|package|id|tag|uid.
                val own = lastLive.filter { it.key.split('|').getOrNull(1) == pkg }
                val music = pill?.musicId?.takeIf { pill.hasMusic && media.controller?.packageName == pkg }
                // Also the ones that may not go in: the settings list them first.
                val seen = prefs.getStringSet(Prefs.ISLAND_POUR_APPS, null).orEmpty()
                if ((own.isNotEmpty() || music != null) && pkg !in seen) prefs.edit().putStringSet(Prefs.ISLAND_POUR_APPS, seen + pkg).apply()
                own.firstOrNull { PourApps.mayWith(this, prefs, pkg, it.kind) }?.key
                    ?: music?.takeIf { PourApps.mayWith(this, prefs, pkg, null) }
            },
            pill = { island?.pill },
            busy = { lastLive.isNotEmpty() || island?.pill?.hasMusic == true },
            ready = {
                Prefs.master(prefs) && prefs.getBoolean(Prefs.ISLAND_ENABLED, true) && isPortrait() && flashlight?.cardOpen != true &&
                    Prefs.oneBody(prefs)
            },
        )
        tuneEvents()
        CoreLog.guard(this, "live events") {
            live = LiveEvents(
                this,
                onLive = { lastLive = it; routeLive() },
                onFlash = { e ->
                    if (e.kind == IslandEvent.Kind.NOTIFICATION) {
                        note = e
                        handler.removeCallbacks(dropNote)
                        handler.postDelayed(dropNote, NOTE_MS)
                    }
                    flashEvent(e)
                    updateIsland()
                    if (!ShakeSense.buzzing) island?.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                },
                onCharge = { charge = it; updateIsland() },
                onGone = { if (note?.key == it) dropNote.run() },
            ).also { it.start() }
        }
        CoreLog.guard(this, "system events") {
            system = SystemEvents(this) { e ->
                flashEvent(e)
                if (!ShakeSense.buzzing) island?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }.also { it.start() }
        }
        updateGeometry()
        val mediaOn = runCatching { media.start() }.getOrDefault(false)
        if (!mediaOn) Hub.onListenerConnected(listenerConnected)
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        runCatching { android.app.WallpaperManager.getInstance(this).addOnColorsChangedListener(wallpaperColors, handler) }
        updateIsland()
        CoreLog.guard(this, "screen receiver") {
            val screen = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, screen, Context.RECEIVER_EXPORTED) else registerReceiver(screenReceiver, screen)
        }
        handler.postDelayed(watchdog, WATCHDOG_MS)
        CoreLog.guard(this, "aod") { aodOverlay = AodOverlay(this).also { it.start() } }
        CoreLog.guard(this, "flashlight") {
            flashlight = FlashlightIsland(this).also {
                it.onTorchChanged = { updateIsland() }
                it.onCard = { updateIsland() }
                it.start()
            }
        }
        CoreLog.guard(this, "shake") { shake = ShakeActions(this).also { it.refresh() } }
        CoreLog.guard(this, "standby") { standby = StandbyControl(this).also { it.start() } }
        CoreLog.guard(this, "status pictures") { pictures = StatusPictures(this).also { it.refresh() } }
        CoreLog.guard(this, "companion") { buddy = BuddyOverlay(this).also { it.refresh() } }
        CoreLog.guard(this, "charge animation") { chargeAnim = ChargeAnimation(this).also { it.refresh() } }
        Hub.onPosted(recPosted)
        Hub.onRemoved(recRemoved)
    }

    private var pour: AppPour? = null

    /**
     * Window events are normally held back 200 ms and merged. The pour has to start with the
     * phone's own close animation, so it asks for them at once.
     */
    private fun tuneEvents() {
        val want = if (prefs.getBoolean(Prefs.ISLAND_POUR, true) && Prefs.oneBody(prefs)) 0L else 200L
        val info = serviceInfo ?: return
        if (info.notificationTimeout == want) return
        info.notificationTimeout = want
        serviceInfo = info
    }

    /** The screen recorder's ongoing notification, while a recording runs. */
    private var recording: android.service.notification.StatusBarNotification? = null

    private fun isScreenRecording(sbn: android.service.notification.StatusBarNotification) = ScreenRecord.matches(sbn)

    private val recPosted: (android.service.notification.StatusBarNotification) -> Unit = { sbn ->
        if (isScreenRecording(sbn)) {
            recording = sbn
            updateIsland()
        }
    }
    private val recRemoved: (android.service.notification.StatusBarNotification) -> Unit = { sbn ->
        if (recording?.key == sbn.key) {
            recording = null
            updateIsland()
        }
    }

    private var shake: ShakeActions? = null


    var pictures: StatusPictures? = null
        private set

    /** The little companion on the screen. */
    var buddy: BuddyOverlay? = null
        private set

    /** The animation when the charger goes in. */
    var chargeAnim: ChargeAnimation? = null
        private set

    /** Shows and hides the standby screen. */
    var standby: StandbyControl? = null
        private set

    var flashlight: FlashlightIsland? = null
        private set

    /** The camera punch's centre and radius on screen, for things that grow out of it. */
    private val islandLoc = IntArray(2)

    /** Where the island (pill and side punches) is on screen; false when it isn't shown. */
    fun islandRectOnScreen(out: android.graphics.RectF): Boolean {
        val v = island ?: return false
        if (!v.isAttachedToWindow) return false
        v.pill.bounds(out)
        val around = android.graphics.RectF()
        v.around(around)
        if (out.width() <= 0f || out.height() <= 0f) out.set(around) else out.union(around)
        v.getLocationOnScreen(islandLoc)
        out.offset(islandLoc[0].toFloat(), islandLoc[1].toFloat())
        return true
    }

    fun punchInfo(): Triple<Float, Float, Float> {
        val v = island ?: return Triple(resources.displayMetrics.widthPixels / 2f, 14 * dp, 11 * dp)
        return Triple(v.punchX, v.punchY, v.visualR)
    }

    /** Full-screen AOD picture (beta). */
    var aodOverlay: AodOverlay? = null
        private set

    /** True between onServiceConnected and teardown. */
    private var connected = false

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        teardown()
        super.onDestroy()
    }

    /** Undoes onServiceConnected; safe to call more than once. */
    private fun teardown() {
        if (!connected) return
        connected = false
        changed.clear()
        runCatching { pour?.stop() }
        pour = null
        // Each step on its own: one failing must not leave the rest (windows, receivers) behind.
        runCatching { aodOverlay?.stop() }
        aodOverlay = null
        runCatching { standby?.stop() }
        standby = null
        runCatching { pictures?.stop() }
        pictures = null
        runCatching { buddy?.stop() }
        buddy = null
        runCatching { chargeAnim?.stop() }
        chargeAnim = null
        runCatching { shake?.stop() }
        shake = null
        runCatching { flashlight?.stop() }
        flashlight = null
        runCatching { unregisterReceiver(screenReceiver) }
        runCatching { UnlockEffect.disarm() }
        handler.removeCallbacksAndMessages(null)
        runCatching { live?.stop() }
        live = null
        runCatching { system?.stop() }
        system = null
        Hub.remove(listenerConnected)
        Hub.removePosted(recPosted)
        Hub.removeRemoved(recRemoved)
        if (::prefs.isInitialized) prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        runCatching { android.app.WallpaperManager.getInstance(this).removeOnColorsChangedListener(wallpaperColors) }
        if (::media.isInitialized) runCatching { media.stop() }
        listOfNotNull(island, touchView).forEach { runCatching { wm.removeView(it) } }
        island = null
        touchView = null
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CoreLog.guard(this, "unlock window event") {
                // Our own pages count as an app here, our overlays don't.
                if (event.packageName == packageName && event.className == SetupActivity::class.java.name) {
                    FrontApp.seen(packageName, false, android.os.SystemClock.uptimeMillis())
                }
                UnlockEffect.onForeground(this, event.packageName?.toString())
                UnlockEffect.onWindowEvent()
            }
            CoreLog.guard(this, "app pour") {
                val pkg = event.packageName?.toString()
                val recents = event.className?.contains("recents", ignoreCase = true) == true ||
                    event.text.any { it?.contains("recent", ignoreCase = true) == true }
                // Our own overlays send these too; only the settings page is an app.
                if (!recents && (pkg != packageName || event.className == SetupActivity::class.java.name)) {
                    UnlockEffect.homeOrApp(this, pkg)?.let { pour?.seen(pkg!!, it, event.eventTime) }
                }
            }
        }
    }
    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!connected) return
        CoreLog.guard(this, "rotation") {
            updateGeometry()
            updateIsland()
            // The touch window has to follow too: after a rotation it could stay where the
            // island was and swallow taps meant for the app (landscape games, video players).
            updateTouchWindow()
        }
        CoreLog.guard(this, "app pour") { pour?.rotated() }
        CoreLog.guard(this, "status pictures") { pictures?.refresh() }
        CoreLog.guard(this, "companion") { buddy?.refresh() }
    }

    // ---- windows -----------------------------------------------------------------------------

    private fun overlayParams(width: Int, height: Int, touchable: Boolean) =
        WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }

    @SuppressLint("ClickableViewAccessibility")
    private fun addIslandWindows() {
        val view = IslandView(this, media)
        view.onTargetsChanged = { updateTouchWindow() }
        wm.addView(view, overlayParams(WindowManager.LayoutParams.MATCH_PARENT, (230 * dp).toInt(), false))
        island = view

        val touch = View(this)
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            private fun doubleTapSet() = Actions.get(this@IslandAccessibilityService, Prefs.ACTION_DOUBLE_TAP) != Actions.NONE
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                // Without a double-tap action, taps don't need to wait for a possible second tap.
                if (!doubleTapSet()) onIslandTap(e.rawX, e.rawY)
                return true
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (doubleTapSet()) onIslandTap(e.rawX, e.rawY)
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (hitPunch(e.rawX, e.rawY) && doubleTapSet()) {
                    touchView?.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    Actions.run(this@IslandAccessibilityService, Prefs.ACTION_DOUBLE_TAP, media)
                }
                return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (vy > 600 * dp && vy > abs(vx)) {
                    Actions.run(this@IslandAccessibilityService, Prefs.ACTION_SWIPE_DOWN, media)
                    return true
                }
                // Sideways swipe on the island: right is the next song, left the previous one.
                if (abs(vx) > 450 * dp && abs(vx) > abs(vy) * 1.2f && media.controller != null) {
                    val forward = vx > 0
                    if (forward) media.next() else media.previous()
                    island?.nudge(forward)
                    touchView?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    return true
                }
                return false
            }
            override fun onLongPress(e: MotionEvent) = onIslandLongPress(e.rawX, e.rawY)
        })
        touch.setOnTouchListener { _, e ->
            if (scrubTouch(e)) return@setOnTouchListener true
            // With the record out, a touch anywhere else on the screen puts it away (the touch
            // still reaches whatever is under it).
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                island?.takeIf { it.isDiscOpen }?.close()
                // An open pop-up folds back too (tester: "every time any pop up opens, I can't
                // close it"). The touch still reaches the app underneath.
                island?.pill?.collapse()
                true
            } else if (island?.pill?.drag(e, touchSlop) == true) {
                // The finger is pulling the pill: it follows, so no tap or long press.
                if (!dragCancelled) {
                    dragCancelled = true
                    val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                    detector.onTouchEvent(cancel)
                    cancel.recycle()
                }
                if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                    dragCancelled = false
                    handler.removeCallbacks(autoClose)
                }
                true
            } else {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) dragCancelled = false
                detector.onTouchEvent(e)
            }
        }
        wm.addView(touch, overlayParams(1, 1, false).apply {
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        })
        touchView = touch
    }

    private var scrubbing = false
    private var dragCancelled = false
    private val touchSlop by lazy { android.view.ViewConfiguration.get(this).scaledTouchSlop.toFloat() }
    private var scrubLast = 0f
    private val clearScrub = Runnable { island?.scrub = -1f }

    /**
     * Sliding a finger around the record's rim scrubs the song, like a seek bar bent into a
     * circle: the ring follows the finger and the song jumps there on release (media session
     * seek, so any player that allows seeking works).
     */
    private fun scrubTouch(e: MotionEvent): Boolean {
        val view = island ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val f = view.rimFraction(e.rawX, e.rawY)
                scrubbing = f != null && media.duration() > 0L
                if (!scrubbing) return false
                handler.removeCallbacks(clearScrub)
                handler.removeCallbacks(autoClose)
                scrubLast = f!!
                view.scrub = f
                touchView?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scrubbing) return false
                val raw = view.rimFraction(e.rawX, e.rawY) ?: run {
                    // Off the band: keep following the angle, so a loose finger still works.
                    val dx = e.rawX - view.discCenterX
                    val dy = e.rawY - view.discCenterY
                    ((((kotlin.math.atan2(dx.toDouble(), (-dy).toDouble())) / (2 * Math.PI)) + 1.0) % 1.0).toFloat()
                }
                // No wrapping past the top: it stops at the start or the end.
                val f = if (abs(raw - scrubLast) > 0.5f) (if (scrubLast > 0.5f) 1f else 0f) else raw
                if ((f * 20).toInt() != (scrubLast * 20).toInt()) touchView?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                scrubLast = f
                view.scrub = f
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!scrubbing) return false
                scrubbing = false
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    media.seekTo(scrubLast)
                    touchView?.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                }
                // Hold the new spot briefly while the player catches up.
                handler.postDelayed(clearScrub, if (e.actionMasked == MotionEvent.ACTION_UP) 700L else 0L)
                handler.postDelayed(autoClose, autoCloseMs())
                return true
            }
        }
        return scrubbing
    }

    private fun updateTouchWindow() {
        val view = touchView ?: return
        val isl = island ?: return
        isl.touchRect(touchRect)
        if (!Prefs.master(prefs)) touchRect.setEmpty()
        if (Prefs.master(prefs) && quickActionsOn() && fits()) {
            val pad = 14 * dp
            punchRect.set(
                (isl.punchX - isl.visualR - pad).toInt(), 0,
                (isl.punchX + isl.visualR + pad).toInt(), (isl.punchY + isl.visualR + pad).toInt(),
            )
            if (touchRect.isEmpty) touchRect.set(punchRect) else touchRect.union(punchRect)
        }
        val lp = view.layoutParams as WindowManager.LayoutParams
        if (touchRect.isEmpty) {
            lp.width = 1
            lp.height = 1
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            lp.x = touchRect.left
            lp.y = touchRect.top
            lp.width = touchRect.width()
            lp.height = touchRect.height()
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        runCatching { wm.updateViewLayout(view, lp) }
    }

    // ---- island ------------------------------------------------------------------------------

    private fun isPortrait(): Boolean {
        val b = wm.currentWindowMetrics.bounds
        return resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE && b.height() > b.width()
    }

    /** The island needs an upright screen, except the notch on a tablet: those mostly lie sideways. */
    private fun fits() = isPortrait() ||
        Prefs.notch(prefs) && prefs.getBoolean(Prefs.NOTCH_LANDSCAPE, true) && resources.configuration.smallestScreenWidthDp >= 600

    /** An open notch can be taller than the window the other styles need. */
    private fun fitWindow(view: IslandView) {
        val lp = view.layoutParams as? WindowManager.LayoutParams ?: return
        val want = ((if (view.hangs) 360 else 230) * dp).toInt()
        if (lp.height == want) return
        lp.height = want
        runCatching { wm.updateViewLayout(view, lp) }
    }

    private fun updateGeometry() {
        val view = island ?: return
        val metrics = wm.currentWindowMetrics
        // A notch sits in the middle; a camera in a corner is no part of it.
        val notch = Prefs.notch(prefs)
        val hole = CameraHole.of(metrics, prefs)?.takeIf { !(notch && IslandView.cornerOf(it.x, metrics.bounds.width()) != 0) }
        view.hasCamera = hole != null
        val scale = prefs.getInt(Prefs.PUNCH_SCALE, 100) / 100f
        val offset = prefs.getInt(Prefs.PUNCH_OFFSET_Y, 0).toFloat()
        val sideways = prefs.getInt(Prefs.PUNCH_OFFSET_X, 0).toFloat()
        val width = metrics.bounds.width()
        view.portrait = fits()
        view.corner = if (notch || !prefs.getBoolean(Prefs.PUNCH_CORNER, false)) 0 else when (prefs.getString(Prefs.PUNCH_CORNER_SIDE, Prefs.CORNER_AUTO)) {
            Prefs.CORNER_LEFT -> -1
            Prefs.CORNER_RIGHT -> 1
            else -> if (hole == null) 0 else IslandView.cornerOf(hole.x, width)
        }
        view.uShape = hole?.u ?: (!notch && prefs.getString(Prefs.PUNCH_SHAPE, Prefs.SHAPE_AUTO) == Prefs.SHAPE_U)
        if (hole != null) {
            view.punchX = hole.x + sideways
            view.punchY = hole.y + offset
            view.punchR = hole.r * scale
        } else {
            view.punchX = sideways + when (view.corner) {
                -1 -> 30 * dp
                1 -> width - 30 * dp
                else -> width / 2f
            }
            view.punchY = 14 * dp + offset
            view.punchR = 11 * dp * scale
        }
        fitWindow(view)
        view.onGeometryChanged()
    }

    private fun updateIsland() {
        val view = island ?: return
        handler.removeCallbacks(recheck)
        val hasMusic = media.controller != null
        val recent = SystemClock.uptimeMillis() - media.lastPlayingAt < LINGER_MS
        val master = Prefs.master(prefs)
        view.visibility = if (master) View.VISIBLE else View.GONE
        if (!master && CaptureHub.running) CaptureService.stop(this)
        val enabled = master && prefs.getBoolean(Prefs.ISLAND_ENABLED, true) && fits()
        // The flashlight card opens around the camera: pill and punches make room for it.
        val covered = flashlight?.cardOpen == true
        view.pill.covered = covered
        val show = enabled && prefs.getBoolean(Prefs.EV_MUSIC, true) && hasMusic && (media.isPlaying || recent)
        // Something running besides music: it takes the right punch.
        val action = when {
            recording != null -> IslandView.ACTION_RECORD
            flashlight?.isOn == true && prefs.getBoolean(Prefs.EV_FLASHLIGHT, true) -> IslandView.ACTION_TORCH
            else -> IslandView.ACTION_NONE
        }
        val actionShow = enabled && action != IslandView.ACTION_NONE
        val musicPlaying = show && media.isPlaying
        // Setting: all three punches always out; with nothing going on they look like cameras.
        val always = enabled && prefs.getBoolean(Prefs.ALWAYS_PUNCHES, false)
        view.setSides(
            when {
                // A running action (torch, recording) always takes the right punch, even over
                // the visualizer; it goes back to the visualizer when the action ends.
                actionShow -> IslandView.Sides.ACTION
                musicPlaying -> IslandView.Sides.MUSIC
                show -> IslandView.Sides.MUSIC
                else -> IslandView.Sides.IDLE
            },
            action,
        )
        val pillStyle = Prefs.oneBody(prefs)
        if (pillStyle) {
            // Pill and notch styles: music lives in the pill, which can rest around the camera all the time.
            view.setActive(false)
            view.pill.restPill = enabled && prefs.getBoolean(if (Prefs.notch(prefs)) Prefs.NOTCH_ALWAYS else Prefs.PILL_ALWAYS, true)
            view.pill.setMusicLive(show)
            view.pill.setExtras(if (enabled && prefs.getBoolean(Prefs.ISLAND_DOT_ALL, true)) extras() else emptyList())
            view.clearGlance()
        } else {
            // Camera punch style: the punches carry music; an event in the pill takes over for a moment.
            view.pill.setMusicLive(false)
            view.pill.setExtras(emptyList())
            view.pill.restPill = false
            view.setActive(!covered && (show || actionShow || always || view.glance != null || view.liveGlance != null) && !view.pill.hasEvent)
        }
        if (!enabled) {
            view.pill.setLives(emptyList())
            view.setLiveGlance(null)
        }
        if (show && !media.isPlaying) {
            handler.postDelayed(recheck, LINGER_MS - (SystemClock.uptimeMillis() - media.lastPlayingAt) + 100)
        }
        view.kick()
        pour?.ownersChanged()
    }

    private var lastLive: List<IslandEvent> = emptyList()

    private var charge: IslandEvent? = null
    /** The last notification, for a minute or until it is read. */
    private var note: IslandEvent? = null
    private val dropNote: Runnable = Runnable {
        note = null
        updateIsland()
    }
    private val openTorch: () -> Unit = { flashlight?.openCard() }

    /** Pill style: what is simply on or just came in. It gets a dot of its own beside the pill. */
    private fun extras(): List<IslandEvent> = buildList {
        if (flashlight?.isOn == true && prefs.getBoolean(Prefs.EV_FLASHLIGHT, true)) {
            add(IslandEvent("torch", IslandEvent.Kind.SYSTEM, null, 0xFFFFD60A.toInt(), tr(R.string.torch), null, shortText = tr(R.string.on), glyph = Symbols.FLASHLIGHT_ON, open = openTorch))
        }
        recording?.let {
            add(IslandEvent("recording", IslandEvent.Kind.SYSTEM, null, 0xFFFF453A.toInt(), tr(R.string.screen_recording), null, glyph = Glyphs.RECORD, contentIntent = it.notification.contentIntent))
        }
        charge?.let { add(it) }
        note?.let { add(it) }
    }

    /**
     * Live events (downloads, calls, timers, navigation): in camera punch style they stay in the
     * punches, never as a pill around them; in pill style they live in the pill, which sheds
     * a dot for each further one.
     */
    private fun routeLive() {
        val view = island ?: return
        val punch = !Prefs.oneBody(prefs)
        val e = lastLive
        if (punch) {
            view.pill.setLives(emptyList())
            view.setLiveGlance(e.firstOrNull())
        } else {
            view.setLiveGlance(null)
            view.pill.setLives(e)
        }
        updateIsland()
    }

    /**
     * Camera punch style: a system event or the charger shows in the punches (icon left, state
     * right), never as a pill wrapped around them. Notifications still open as a card, since
     * they carry text and buttons the punches can't hold. Pill style: everything in the pill.
     */
    private fun flashEvent(e: IslandEvent) {
        val view = island ?: return
        // A call or a message must not wait behind the flashlight card.
        flashlight?.closeCard()
        val punch = !Prefs.oneBody(prefs)
        if (punch && (e.kind == IslandEvent.Kind.SYSTEM || e.kind == IslandEvent.Kind.CHARGING)) {
            view.showGlance(e, prefs.getInt(Prefs.EV_DURATION, 4).coerceAtLeast(1) * 1000L)
            updateIsland()
        } else {
            view.clearGlance()
            view.pill.flash(e)
        }
    }

    private fun quickActionsOn() = listOf(Prefs.ACTION_TAP, Prefs.ACTION_DOUBLE_TAP, Prefs.ACTION_LONG_PRESS, Prefs.ACTION_SWIPE_DOWN)
        .any { Actions.get(this, it) != Actions.NONE }

    private fun hitPunch(x: Float, y: Float): Boolean {
        val v = island ?: return false
        return kotlin.math.hypot(x - v.punchX, y - v.punchY) < v.visualR + 22 * dp
    }

    private fun autoCloseMs() = prefs.getInt(Prefs.AUTO_CLOSE, 12) * 1000L

    private fun onIslandTap(x: Float, y: Float) {
        val view = island ?: return
        touchView?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        if (view.pill.tap(x, y)) {
            handler.removeCallbacks(autoClose)
            handler.postDelayed(autoClose, autoCloseMs())
            return
        }
        if (view.phase == IslandView.Phase.HIDDEN) {
            if (hitPunch(x, y)) {
                // Torch on: the tap brings the flashlight card back.
                if (flashlight?.isOn == true) flashlight?.openCard() else Actions.run(this, Prefs.ACTION_TAP, media)
            }
            return
        }
        val actionSides = view.sides == IslandView.Sides.ACTION
        val idleSides = view.sides == IslandView.Sides.IDLE
        when {
            view.hitDisc(x, y) -> {
                media.playPause()
                view.pulse()
            }
            view.hitMain(x, y) -> when {
                media.controller != null -> view.toggleDisc()
                flashlight?.isOn == true -> flashlight?.openCard()
                else -> Actions.run(this, Prefs.ACTION_TAP, media)
            }
            view.hitLeft(x, y) && idleSides -> Unit
            view.hitRight(x, y) && idleSides -> Unit
            view.hitLeft(x, y) -> if (actionSides) media.playPause() else media.previous()
            view.hitRight(x, y) -> if (actionSides) openAction(view.action) else media.next()
            view.isDiscOpen -> view.close()
        }
        handler.removeCallbacks(autoClose)
        if (view.isDiscOpen) handler.postDelayed(autoClose, autoCloseMs())
    }

    /** The settings page's "Show me": false when there is no pill to show it on. */
    fun demoSplit(): Boolean {
        val pill = island?.pill?.takeIf { Prefs.master(prefs) && prefs.getBoolean(Prefs.ISLAND_ENABLED, true) && fits() } ?: return false
        pill.demoSplit()
        return true
    }

    /** The torch turned off: the island says so, like it does for the other toggles. */
    fun onTorchOff() {
        if (!Prefs.master(prefs)) return
        system?.torchOff()
    }

    /** Opens what the right punch shows: the flashlight card, or the screen recorder. */
    private fun openAction(what: Int) {
        when (what) {
            IslandView.ACTION_TORCH -> flashlight?.openCard()
            IslandView.ACTION_RECORD -> recording?.notification?.contentIntent?.let { sendAllowingStart(this, it) }
        }
    }

    private fun onIslandLongPress(x: Float, y: Float) {
        val view = island ?: return
        if (view.pill.longPress(x, y)) return
        if (view.phase == IslandView.Phase.HIDDEN) {
            if (hitPunch(x, y) && Actions.run(this, Prefs.ACTION_LONG_PRESS, media)) {
                touchView?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
            return
        }
        if (view.hitDisc(x, y) || view.hitMain(x, y)) {
            touchView?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            media.controller?.sessionActivity?.let { sendAllowingStart(this, it) }
            view.close()
        }
    }

    companion object {
        /** The running service, for the settings screen's "Try it". Main thread only. */
        @Volatile
        var instance: IslandAccessibilityService? = null
            private set

        private const val LINGER_MS = 8_000L
        /** How long an unread notification keeps its dot. */
        private const val NOTE_MS = 60_000L
        private const val WATCHDOG_MS = 30_000L
        /** Settings writes closer together than this are applied as one. */
        private const val PREFS_DEBOUNCE_MS = 48L

        /** Sends another app's PendingIntent, letting it start its activity from here. */
        fun sendAllowingStart(context: Context, pi: PendingIntent) {
            val options = if (Build.VERSION.SDK_INT >= 34) {
                @Suppress("DEPRECATION")
                ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    .toBundle()
            } else {
                null
            }
            try {
                pi.send(context, 0, null, null, null, null, options)
            } catch (e: PendingIntent.CanceledException) {
                // The app withdrew it; nothing to open.
                AodLog.log(context, "island: ${pi.creatorPackage} withdrew what the tap opens")
            }
        }
    }
}
