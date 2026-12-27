/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import kotlin.math.hypot

/**
 * The unlock effect, drawn over the stock unlock animation.
 *
 * Why it used to start late: it waited for ACTION_USER_PRESENT, which Android sends once the
 * keyguard is already gone, and only then added its window, so the stock animation showed for a
 * few frames first. Now:
 *  1. When the screen turns on at the lock screen, the effect window is added straight away,
 *     empty and see-through ([arm]). Nothing has to be created at the moment of unlock.
 *  2. While armed it checks every frame whether the keyguard is still locked. That flips the moment
 *     the keyguard starts going away, before the stock animation's first frame and well before
 *     USER_PRESENT. The effect starts on that same frame. USER_PRESENT stays as a backup.
 *  3. The fingerprint vortex keeps a fresh picture of the lock screen (the accessibility service's
 *     own screenshot, kept in memory only, dropped when the screen goes off) and refracts it inside
 *     its glass ball. As in the reference video, the stock unlock animation plays underneath the
 *     vortex. Unlocking straight from AOD there is no fresh picture, so only the light is drawn.
 *
 * The window never takes touches and always removes itself, even if no frame ever arrives.
 */
object UnlockEffect {
    private val handler = Handler(Looper.getMainLooper())
    private var view: EffectView? = null
    private var armedAt = 0L
    private var playing = false
    private var lastPlay = 0L
    private var svcRef: AccessibilityService? = null

    /** Opt-in: a small touch window over the sensor starts the bubble when the finger lands. */
    private var touchView: View? = null
    private var bubbling = false
    /**
     * The two shaders live as long as the service, not per window: the window is added again at
     * every screen on, and a new RuntimeShader per window meant compiling the AGSL on the unlock's
     * first frame, which made that frame late (the stutter right as the vortex should burst out).
     */
    private val unlockVortex = UnlockVortex()
    private val fingerVortex = FingerprintVortex()
    /** Bumped by every start(), so a stale safety finish can't end a newer unlock. */
    private var run = 0
    private var bubbleAnim: ValueAnimator? = null
    private const val TOUCH_SIZE_DP = 84

    /** Last picture of the lock screen, and when it was taken. */
    private var snap: Bitmap? = null
    private var snapBuffer: HardwareBuffer? = null
    private var snapAt = 0L
    /** The lock screen changed since [snap] was taken (a pane opened, the bouncer, …). */
    private var snapStale = true
    private var snapPending = false

    /**
     * Last picture of the home screen, so the unlock vortex can warp the home screen too. Taken a
     * moment after the home screen comes up and every few seconds while it stays up, kept in
     * memory only. Used only if the phone was locked on the home screen (that's where it unlocks to).
     */
    private var homeSnap: Bitmap? = null
    private var homeBuffer: HardwareBuffer? = null
    private var homePending = false
    private var foreground: String? = null
    private var homeAtSleep = false
    /**
     * When Home and when any other app last came to the front (uptime ms). The raw "foreground"
     * package also changed for Samsung's own overlays (AOD, the fingerprint UI, the power menu),
     * which fire window events as the screen goes off: the phone then never counted as locked on
     * Home, so the vortex had no home screen to warp. Only Home and launchable apps count now.
     */
    private var homeSeenAt = 0L
    private var appSeenAt = 0L
    private val launchable = HashMap<String, Boolean>()
    /** The lock screen picture came back blank (a secure lock screen is drawn black in it). */
    private var snapBlank = false
    /** A picture being checked for blankness on [checker]; not recycled until that ends. */
    private var checking: Bitmap? = null
    private val deferred = ArrayList<Pair<Bitmap, HardwareBuffer?>>()
    private val checker = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "BetterUiUnlockCheck").apply { isDaemon = true }
    }
    /**
     * How long a lock screen picture stays usable. Unlocking straight from AOD or a dark screen
     * (the usual way with the fingerprint) gives no time to take a new one, and without one the
     * vortex had nothing to twist: a white swirl over black. The last picture is kept in memory
     * and used if it is this recent; it's twisted at once, so a clock a few minutes old doesn't show.
     */
    private const val LOCK_KEEP_MS = 30 * 60_000L

    /**
     * The user's own wallpaper picture, if they picked one in the Unlock animation page. It is
     * what the lock screen mostly shows, never goes stale (no clock, no notifications) and needs
     * no screenshot, so it's the best thing to twist when no fresh lock screen picture exists.
     */
    @Volatile private var bg: Bitmap? = null
    private var bgVersion = -1L

    fun bgFile(context: Context) = java.io.File(context.filesDir, "vortex_bg.png")

    private fun loadBg(context: Context) {
        val ver = Prefs.get(context).getLong(Prefs.UNLOCK_BG_VERSION, 0L)
        if (ver == bgVersion) return
        bgVersion = ver
        val file = bgFile(context)
        runCatching {
            checker.execute {
                val b = if (ver != 0L && file.exists()) runCatching { android.graphics.BitmapFactory.decodeFile(file.path) }.getOrNull() else null
                handler.post { if (bgVersion == ver && !playing) bg = b }
            }
        }
    }

    /** A picked picture, centre-cropped to the full screen, as the vortex wallpaper. */
    fun importBackground(context: Context, uri: android.net.Uri): Boolean = runCatching {
        val bounds = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val w = minOf(bounds.width(), bounds.height())
        val h = maxOf(bounds.width(), bounds.height())
        val src = android.graphics.ImageDecoder.decodeBitmap(
            android.graphics.ImageDecoder.createSource(context.contentResolver, uri),
        ) { d, _, _ -> d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val s = maxOf(w / src.width.toFloat(), h / src.height.toFloat())
        val m = Matrix().apply {
            setScale(s, s)
            postTranslate((w - src.width * s) / 2f, (h - src.height * s) / 2f)
        }
        Canvas(out).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
        src.recycle()
        val r = SafeImport.write(bgFile(context)) { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        out.recycle()
        if (r != SafeImport.Result.OK) return false
        Prefs.get(context).edit().putLong(Prefs.UNLOCK_BG_VERSION, System.currentTimeMillis()).apply()
        true
    }.getOrDefault(false)

    fun clearBackground(context: Context) {
        runCatching { bgFile(context).delete() }
        Prefs.get(context).edit().putLong(Prefs.UNLOCK_BG_VERSION, 0L).apply()
    }
    private var launcherPkg: String? = null
    private var launcherReadAt = 0L
    private const val HOME_REFRESH_MS = 4_000L

    /** Every frame for this long after the screen turns on, then every [SLOW_POLL_MS]. */
    private const val FAST_POLL_MS = 30_000L
    private const val SLOW_POLL_MS = 100L
    /** A lock screen picture older than this isn't trusted (the clock or notifications moved). */
    private const val SNAP_MAX_AGE_MS = 4_000L
    private const val SNAP_REFRESH_MS = 2_500L

    /** Where the fingerprint sensor sits, as a fraction of the screen height (S23+: about 83 %). */
    fun sensorY(context: Context) = Prefs.get(context).getInt(Prefs.UNLOCK_SENSOR_Y, 83).coerceIn(50, 98) / 100f

    private fun kind(context: Context): String {
        val p = Prefs.get(context)
        if (!Prefs.master(p)) return Prefs.UNLOCK_NONE
        return p.getString(Prefs.UNLOCK_EFFECT, Prefs.UNLOCK_NONE) ?: Prefs.UNLOCK_NONE
    }

    /** The screen came on. If it shows the lock screen, get the effect ready to start instantly. */
    fun arm(svc: AccessibilityService) {
        svcRef = svc
        val kind = kind(svc)
        if (kind == Prefs.UNLOCK_NONE) return
        val km = svc.getSystemService(KeyguardManager::class.java) ?: return
        if (!km.isKeyguardLocked) return
        view?.let { if (it.kind != kind && !playing) detach() }
        if (view == null && !attach(svc, kind)) return
        armedAt = SystemClock.uptimeMillis()
        snapStale = true
        loadBg(svc)
        Choreographer.getInstance().removeFrameCallback(poll)
        Choreographer.getInstance().postFrameCallback(poll)
        if (kind == Prefs.UNLOCK_FINGERPRINT) {
            tellLauncher(svc)
            if (!playing && Prefs.get(svc).getBoolean(Prefs.UNLOCK_TOUCH_BUBBLE, false)) addTouch(svc)
            handler.removeCallbacks(refresh)
            // Let the AOD picture fade out first, or it ends up in the lock screen picture. Without
            // a fullscreen AOD picture there's nothing to wait for: take it at once, so a quick
            // unlock has a fresh lock screen to twist (waiting made only slow unlocks warp).
            val aodOn = (svc as? IslandAccessibilityService)?.aodOverlay?.enabled == true
            val wait = if (aodOn) Prefs.get(svc).getInt(Prefs.AOD_FADE, 450).toLong() + 120L else 40L
            handler.postDelayed(refresh, wait)
            // The first picture can catch the screen still waking up: a second one shortly after
            // (screenshots are limited to about three a second).
            if (!aodOn) handler.postDelayed(secondSnap, 420L)
        }
    }

    /**
     * The vortex ends on a picture of the home screen that fades into the live one. BetterUi
     * Home has its own unlock reveal (icons drop in from the top), and the two together looked
     * broken: the picture showed the icons in place, then they vanished and fell in. This tells
     * the home app that the vortex owns this unlock. It is sent at every screen on while locked,
     * so the home app only trusts a recent one (and nothing sticks if this app is removed).
     */
    private fun tellLauncher(svc: AccessibilityService) {
        val pkg = launcher() ?: return
        runCatching { svc.sendBroadcast(android.content.Intent(ACTION_VORTEX_ARMED).setPackage(pkg)) }
    }

    const val ACTION_VORTEX_ARMED = "app.betterui.action.UNLOCK_VORTEX_ARMED"

    /** The screen went off: drop the window and the lock screen picture. */
    fun disarm() {
        handler.removeCallbacks(homeRefresh)
        homeAtSleep = homeSeenAt != 0L && homeSeenAt >= appSeenAt
        Choreographer.getInstance().removeFrameCallback(poll)
        handler.removeCallbacks(refresh)
        handler.removeCallbacks(secondSnap)
        handler.removeCallbacks(readdTouch)
        removeTouch()
        endBubble()
        if (!playing) detach()
        armedAt = 0L
        // The lock screen picture is kept (see LOCK_KEEP_MS); it only stops counting as fresh.
        snapStale = true
    }

    /** Something on the lock screen changed (a window or pane): re-check and re-take the picture. */
    fun onWindowEvent() {
        if (armedAt == 0L || playing) return
        val svc = svcRef ?: return
        if (svc.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false) {
            start(svc)
            return
        }
        snapStale = true
        handler.removeCallbacks(refresh)
        handler.postDelayed(refresh, 250L)
        // The PIN pad or another pane may now sit over the sensor: get out of its way for a while.
        if (touchView != null) {
            removeTouch()
            handler.removeCallbacks(readdTouch)
            handler.postDelayed(readdTouch, 3_000L)
        }
    }

    private val readdTouch = Runnable {
        val svc = svcRef ?: return@Runnable
        if (armedAt == 0L || playing || bubbling) return@Runnable
        if (svc.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true) return@Runnable
        if (Prefs.get(svc).getBoolean(Prefs.UNLOCK_TOUCH_BUBBLE, false)) addTouch(svc)
    }

    /**
     * A transparent touch window the size of the sensor. Android has no public way for an app to
     * see a finger on the fingerprint sensor, and the accessibility "observe touches" API is for
     * system apps only, so this window catches the finger-down itself. It eats that one touch, so
     * it removes itself on the first touch (the next one goes through) and stays away for a few
     * seconds after anything else appears on the lock screen. The S23+'s ultrasonic sensor scans
     * in hardware and should not depend on the touch reaching the lock screen: test on the phone.
     */
    private fun addTouch(svc: AccessibilityService) {
        if (touchView != null) return
        val dm = svc.resources.displayMetrics
        val size = (TOUCH_SIZE_DP * dm.density).toInt()
        val wm = svc.getSystemService(WindowManager::class.java) ?: return
        val bounds = wm.currentWindowMetrics.bounds
        val v = View(svc)
        v.setOnTouchListener { _, e ->
            // Belt and braces: unlocked, this window has no business here. Go, and let the
            // touch through to what's underneath from the next one on.
            if (svc.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true) {
                if (touchView === v) removeTouch() else runCatching { svc.getSystemService(WindowManager::class.java)?.removeViewImmediate(v) }
                return@setOnTouchListener false
            }
            if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                CoreLog.guard(svc, "unlock bubble") { touchDown(svc) }
            }
            true
        }
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = bounds.width() / 2 - size / 2
            y = (bounds.height() * sensorY(svc)).toInt() - size / 2
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            windowAnimations = 0
        }
        if (runCatching { wm.addView(v, lp) }.isSuccess) {
            touchView = v
            handler.removeCallbacks(touchGuard)
            handler.postDelayed(touchGuard, 400L)
        }
    }

    /**
     * The touch window over the sensor must never outlive the lock screen: it eats every tap in
     * its square, which on Home left a dead spot (keyboard letters near the sensor went missing).
     * While it is up, this checks twice a second and removes it the moment the phone is unlocked,
     * whatever path the unlock took.
     */
    private val touchGuard = object : Runnable {
        override fun run() {
            val v = touchView ?: return
            val km = v.context.getSystemService(KeyguardManager::class.java)
            val pm = v.context.getSystemService(android.os.PowerManager::class.java)
            if (km?.isKeyguardLocked != true || pm?.isInteractive != true) {
                removeTouch()
                return
            }
            handler.postDelayed(this, 500L)
        }
    }

    private fun removeTouch() {
        handler.removeCallbacks(touchGuard)
        val v = touchView ?: return
        touchView = null
        val wm = (svcRef ?: v.context).getSystemService(WindowManager::class.java)
        // Not "if attached": addView is asynchronous, so a window added a moment ago (screen on,
        // then a fast fingerprint unlock) isn't attached yet. Skipping it then orphaned the
        // window over the sensor for good: the dead spot on Home. Always remove.
        val r = runCatching { wm.removeViewImmediate(v) }
        AodLog.log(v.context, "sensor touch window removed" + if (r.isFailure) " (was not added)" else "")
    }

    /**
     * The finger landed on the sensor: the touch bubble starts (the video's sequence for a touch).
     * If the phone unlocks while it runs, the unlock vortex carries on from it; if not (the
     * fingerprint didn't match), the bubble plays out on its own and fades.
     */
    private fun touchDown(svc: AccessibilityService) {
        // Not from inside the touch dispatch of the window being removed.
        handler.post { removeTouch() }
        val v = view ?: return
        if (armedAt == 0L || playing || bubbling) return
        bubbling = true
        applyIntensity(svc)
        v.snapshot = freshSnap()
        v.touch = true
        v.spinOffset = 0f
        v.sensorY = sensorY(svc)
        v.ms = 0f
        v.active = true
        v.invalidate()
        bubbleAnim?.cancel()
        bubbleAnim = ValueAnimator.ofFloat(0f, FingerprintVortex.TOUCH_MS.toFloat()).apply {
            duration = (FingerprintVortex.TOUCH_MS / speed(svc)).toLong().coerceAtLeast(1L)
            interpolator = curve(svc)
            addUpdateListener { v.ms = it.animatedValue as Float; v.invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (cancelled || playing) return
                    endBubble()
                    handler.removeCallbacks(readdTouch)
                    handler.postDelayed(readdTouch, 300L)
                }
            })
            start()
        }
    }

    private fun endBubble() {
        bubbleAnim?.cancel()
        bubbleAnim = null
        if (!bubbling) return
        bubbling = false
        view?.let {
            it.active = false
            it.touch = false
            it.invalidate()
        }
    }

    /** A window of [pkg] came to the front (accessibility window event). */
    fun onForeground(svc: AccessibilityService, pkg: String?) {
        svcRef = svc
        if (pkg == null || pkg == "com.android.systemui" || pkg == svc.packageName) return
        val home = pkg == launcher()
        // Overlays without a launcher entry (AOD, fingerprint UI, keyboards) don't count.
        if (!home && !isApp(svc, pkg)) return
        foreground = pkg
        FrontApp.seen(pkg, home, SystemClock.uptimeMillis())
        removeTouch()
        if (home) homeSeenAt = SystemClock.uptimeMillis() else appSeenAt = SystemClock.uptimeMillis()
        handler.removeCallbacks(homeRefresh)
        if (kind(svc) != Prefs.UNLOCK_FINGERPRINT) {
            dropHome()
            return
        }
        if (home) handler.postDelayed(homeRefresh, 700L)
    }

    /** Whether [pkg] is the home app; null when it isn't an app at all (keyboard, system panel). */
    fun homeOrApp(svc: AccessibilityService, pkg: String?): Boolean? {
        svcRef = svc
        if (pkg == null || pkg == "com.android.systemui") return null
        if (pkg == launcher()) return true
        return if (isApp(svc, pkg)) false else null
    }

    private fun isApp(svc: AccessibilityService, pkg: String): Boolean = launchable.getOrPut(pkg) {
        runCatching { svc.packageManager.getLaunchIntentForPackage(pkg) != null }.getOrDefault(true)
    }

    private val homeRefresh = object : Runnable {
        override fun run() {
            val svc = svcRef ?: return
            if (armedAt != 0L || playing || foreground != launcher()) return
            val km = svc.getSystemService(KeyguardManager::class.java)
            val pm = svc.getSystemService(android.os.PowerManager::class.java)
            if (km?.isKeyguardLocked == true || pm?.isInteractive == false) return
            takeHome(svc)
            handler.postDelayed(this, HOME_REFRESH_MS)
        }
    }

    private fun launcher(): String? {
        val svc = svcRef ?: return null
        val now = SystemClock.uptimeMillis()
        if (launcherPkg == null || now - launcherReadAt > 60_000L) {
            launcherReadAt = now
            launcherPkg = runCatching {
                svc.packageManager.resolveActivity(
                    android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME),
                    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
                )?.activityInfo?.packageName
            }.getOrNull()?.takeIf { it != "android" }
        }
        return launcherPkg
    }

    private fun takeHome(svc: AccessibilityService) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || homePending || snapPending) return
        homePending = true
        val ok = runCatching {
            svc.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                { r -> handler.post(r) },
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        homePending = false
                        val buf = result.hardwareBuffer
                        if (playing || armedAt != 0L || foreground != launcher()) {
                            buf.close()
                            return
                        }
                        val bmp = Bitmap.wrapHardwareBuffer(buf, result.colorSpace)
                        if (bmp == null) {
                            buf.close()
                            return
                        }
                        dropHome()
                        homeSnap = bmp
                        homeBuffer = buf
                    }

                    override fun onFailure(errorCode: Int) {
                        homePending = false
                    }
                },
            )
        }
        if (ok.isFailure) homePending = false
    }

    private fun dropHome() {
        if (playing) return
        homeSnap?.recycle()
        homeBuffer?.close()
        homeSnap = null
        homeBuffer = null
    }

    /** Backup trigger: ACTION_USER_PRESENT. Does nothing if the effect already ran for this unlock. */
    fun play(context: Context) {
        removeTouch()
        if (playing || SystemClock.uptimeMillis() - lastPlay < 2_000L) return
        if (kind(context) == Prefs.UNLOCK_NONE) return
        if (view == null && !attach(context, kind(context))) return
        start(context)
    }

    private val poll = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val svc = svcRef ?: return
            if (armedAt == 0L || playing) return
            val locked = svc.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: true
            if (!locked) {
                start(svc)
                return
            }
            if (SystemClock.uptimeMillis() - armedAt < FAST_POLL_MS) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                Choreographer.getInstance().postFrameCallbackDelayed(this, SLOW_POLL_MS)
            }
        }
    }

    private val secondSnap = Runnable {
        val svc = svcRef ?: return@Runnable
        if (armedAt != 0L && !playing) takeSnap(svc)
    }

    private val refresh = object : Runnable {
        override fun run() {
            val svc = svcRef ?: return
            if (armedAt == 0L || playing) return
            takeSnap(svc)
            handler.postDelayed(this, SNAP_REFRESH_MS)
        }
    }

    private fun takeSnap(svc: AccessibilityService) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || snapPending) return
        snapPending = true
        val ok = runCatching {
            svc.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                { r -> handler.post(r) },
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        snapPending = false
                        val buf = result.hardwareBuffer
                        // The phone was unlocked, or the screen went off, while the picture was taken.
                        if (armedAt == 0L || playing) {
                            buf.close()
                            return
                        }
                        val bmp = Bitmap.wrapHardwareBuffer(buf, result.colorSpace)
                        if (bmp == null) {
                            buf.close()
                            return
                        }
                        dropSnap()
                        snap = bmp
                        snapBuffer = buf
                        snapAt = SystemClock.uptimeMillis()
                        snapStale = false
                        snapBlank = false
                        checkBlank(svc, bmp)
                    }

                    override fun onFailure(errorCode: Int) {
                        snapPending = false
                        AodLog.log(svc, "unlock: lock screen picture failed ($errorCode)")
                    }
                },
            )
        }
        if (ok.isFailure) {
            snapPending = false
            ok.exceptionOrNull()?.let { CoreLog.error(svc, "unlock snapshot", it) }
        }
    }

    private fun dropSnap() {
        // Not while a frame may still draw it.
        if (playing) return
        val b = snap
        val buf = snapBuffer
        snap = null
        snapBuffer = null
        snapStale = true
        if (b == null) return
        if (b === checking) {
            deferred.add(b to buf)
        } else {
            b.recycle()
            buf?.close()
        }
    }

    /**
     * Looks at a few dozen pixels of a new lock screen picture, off the main thread. A lock screen
     * that is drawn as secure comes back black, and twisting that gave the black vortex.
     */
    private fun checkBlank(svc: AccessibilityService, bmp: Bitmap) {
        if (checking != null) return
        checking = bmp
        runCatching {
            checker.execute {
                val blank = runCatching {
                    val sw = bmp.copy(Bitmap.Config.ARGB_8888, false)
                    var max = 0
                    for (iy in 1..9) for (ix in 1..5) {
                        val c = sw.getPixel(sw.width * ix / 6, sw.height * iy / 10)
                        max = maxOf(max, Color.red(c), Color.green(c), Color.blue(c))
                    }
                    sw.recycle()
                    max < 10
                }.getOrDefault(false)
                handler.post {
                    checking = null
                    if (snap === bmp && blank) {
                        snapBlank = true
                        AodLog.log(svc, "unlock: lock screen picture is blank (secure lock screen?), using the home picture")
                    }
                    deferred.forEach { (b, buf) -> b.recycle(); buf?.close() }
                    deferred.clear()
                }
            }
        }.onFailure { checking = null }
    }

    /**
     * What the vortex twists outside its opening: a fresh lock screen picture, else the last one
     * if it's recent, else the home screen picture (the whole screen then unwinds into Home).
     */
    private fun lockPicture(): Bitmap? {
        freshSnap()?.takeIf { !snapBlank }?.let { return it }
        bg?.let { return it }
        val s = snap
        if (s != null && !snapBlank && SystemClock.uptimeMillis() - snapAt < LOCK_KEEP_MS) return s
        return if (homeAtSleep) homeSnap else null
    }

    private fun freshSnap(): Bitmap? {
        val s = snap ?: return null
        if (snapStale || SystemClock.uptimeMillis() - snapAt > SNAP_MAX_AGE_MS) return null
        return s
    }

    private fun attach(context: Context, kind: String): Boolean {
        val v = EffectView(svcRef ?: context, kind)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            // No system window animation: the window must show on the very next frame.
            windowAnimations = 0
        }
        // An accessibility overlay needs the service's own window token: use the service context.
        val wm = (svcRef ?: context).getSystemService(WindowManager::class.java) ?: return false
        if (runCatching { wm.addView(v, lp) }.isFailure) return false
        view = v
        return true
    }

    private fun detach() {
        val v = view ?: return
        view = null
        val wm = (svcRef ?: v.context).getSystemService(WindowManager::class.java)
        // Always remove: a window added a moment ago isn't attached yet (see removeTouch).
        runCatching { wm.removeViewImmediate(v) }
    }

    private fun start(context: Context) {
        removeTouch()
        handler.removeCallbacks(readdTouch)
        val v = view ?: return
        if (playing) return
        playing = true
        lastPlay = SystemClock.uptimeMillis()
        armedAt = 0L
        Choreographer.getInstance().removeFrameCallback(poll)
        handler.removeCallbacks(refresh)
        handler.removeCallbacks(readdTouch)
        removeTouch()
        // Coming from the touch bubble: the unlock vortex picks up at the bubble's current size
        // and spin, so it grows on from it instead of starting over.
        val fromBubble = bubbling && v.touch
        val bubbleMs = v.ms
        bubbleAnim?.cancel()
        bubbleAnim = null
        bubbling = false
        if (!fromBubble) v.snapshot = if (v.kind == Prefs.UNLOCK_FINGERPRINT) lockPicture() else null
        v.sensorY = sensorY(context)
        v.active = true
        val total = durationOf(v.kind)
        var from = 0f
        if (fromBubble) {
            from = UnlockVortex.FROM_BUBBLE_MS
            v.spinOffset = FingerprintVortex.spinAt(true, bubbleMs) - UnlockVortex.spinAt(from)
        } else {
            v.spinOffset = 0f
        }
        v.home = if (v.kind == Prefs.UNLOCK_FINGERPRINT && homeAtSleep) homeSnap else null
        if (v.kind == Prefs.UNLOCK_FINGERPRINT) {
            val lockSrc = when {
                v.snapshot == null -> "none"
                v.snapshot === homeSnap -> "home"
                v.snapshot === bg -> "wallpaper"
                v.snapshot === freshSnap() -> "fresh"
                else -> "kept " + (SystemClock.uptimeMillis() - snapAt) / 1000 + tr(R.string.unit_s)
            }
            AodLog.log(context, "unlock vortex: lock=$lockSrc home=" + (if (v.home != null) "yes" else "no (homeAtSleep=$homeAtSleep)") + " bubble=$fromBubble")
        }
        v.touch = false
        // The first frame goes out with the window already in place: draw it now, not after a tick.
        v.ms = from
        v.invalidate()
        val myRun = ++run
        applyIntensity(context)
        val finish = Runnable {
            if (!playing || run != myRun) return@Runnable
            playing = false
            v.active = false
            v.snapshot = null
            v.touch = false
            v.spinOffset = 0f
            v.home = null
            detach()
            removeTouch()
        }
        ValueAnimator.ofFloat(from, total.toFloat()).apply {
            duration = ((total - from.toLong()) / speed(context)).toLong().coerceAtLeast(1L)
            interpolator = curve(context)
            addUpdateListener { v.ms = it.animatedValue as Float; v.invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) = finish.run()
            })
            start()
        }
        // Safety: gone even if no frame ever arrives.
        handler.postDelayed(finish, (total / speed(context)).toLong() + 500L)
    }

    /** The user's speed for the unlock animations: 0.5 (half speed) to 2 (twice as fast). */
    private fun applyIntensity(context: Context) {
        val i = Prefs.get(context).getInt(Prefs.UNLOCK_INTENSITY, 100).coerceIn(25, 200) / 100f
        val t = Prefs.get(context).getInt(Prefs.UNLOCK_TWIST, 100).coerceIn(0, 300) / 100f
        unlockVortex.intensity = i
        fingerVortex.intensity = i
        unlockVortex.twistAmount = t
        fingerVortex.twistAmount = t
        val tune = VortexTune.read(context)
        unlockVortex.tune = tune
        fingerVortex.tune = tune
    }

    /** The user's easing for the effect's timeline (Linear plays it as designed). */
    private fun curve(context: Context): android.animation.TimeInterpolator = UnlockCurve.of(context)

    /**
     * How much faster than designed the effect plays: the effect's own duration (as designed)
     * over the user's duration for it. The touch bubble follows the fingerprint vortex's.
     */
    private fun speed(context: Context): Float {
        val kind = Prefs.get(context).getString(Prefs.UNLOCK_EFFECT, Prefs.UNLOCK_NONE) ?: Prefs.UNLOCK_NONE
        val base = durationOf(kind)
        return base.toFloat() / durationMs(context, kind, base)
    }

    fun durationOf(kind: String) = when (kind) {
        Prefs.UNLOCK_FINGERPRINT -> UnlockVortex.TOTAL_MS
        else -> 560L
    }

    private class EffectView(context: Context, val kind: String) : View(context) {
        /** Time into the effect, in ms. */
        var ms = 0f
        var active = false
        var snapshot: Bitmap? = null
        var sensorY = 0.83f
        /** Playing the touch bubble (no unlock yet) rather than the unlock vortex. */
        var touch = false
        /** Spin carried over from the touch bubble, so the unlock vortex keeps turning smoothly. */
        var spinOffset = 0f
        /** Picture of the home screen the unlock opens onto, if the phone was locked there. */
        var home: Bitmap? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val ease = PathInterpolator(0.22f, 0.25f, 0f, 1f)
        private val vortex get() = fingerVortex
        private val loc = IntArray(2)
        private var warmed = false

        override fun onDraw(canvas: Canvas) {
            if (!active) {
                // The window goes up at screen on, long before the unlock: use its first frame to
                // compile the shaders and their GPU pipelines (one invisible pixel), so the unlock's
                // first frame is on time.
                if (!warmed && kind == Prefs.UNLOCK_FINGERPRINT) {
                    warmed = true
                    val dp = resources.displayMetrics.density
                    unlockVortex.prewarm(canvas, width.toFloat(), height.toFloat(), dp)
                    if (Prefs.get(context).getBoolean(Prefs.UNLOCK_TOUCH_BUBBLE, false)) {
                        fingerVortex.prewarm(canvas, width.toFloat(), height.toFloat(), dp)
                    }
                }
                return
            }
            val w = width.toFloat()
            val h = height.toFloat()
            val t = ease.getInterpolation((ms / 560f).coerceIn(0f, 1f))
            when (kind) {
                Prefs.UNLOCK_FINGERPRINT -> {
                    getLocationOnScreen(loc)
                    if (touch) {
                        vortex.draw(
                            canvas, w, h, loc[0].toFloat(), loc[1].toFloat(), w / 2f, h * sensorY,
                            true, ms, spinOffset, snapshot, resources.displayMetrics.density,
                        )
                    } else {
                        unlockVortex.draw(
                            canvas, w, h, loc[0].toFloat(), loc[1].toFloat(), w / 2f, h * sensorY,
                            ms, spinOffset, snapshot, home, resources.displayMetrics.density,
                        )
                    }
                }
                // Out of the dark: the home screen brightens in.
                Prefs.UNLOCK_FADE -> {
                    paint.shader = null
                    paint.color = Color.argb(((1f - t) * 255).toInt(), 0, 0, 0)
                    canvas.drawRect(0f, 0f, w, h, paint)
                }
                // Opens from the fingerprint sensor in a growing circle.
                Prefs.UNLOCK_IRIS -> {
                    val cx = w / 2f
                    val cy = h * sensorY
                    val r = hypot(maxOf(cx, w - cx), maxOf(cy, h - cy)) * t
                    path.reset()
                    path.fillType = Path.FillType.EVEN_ODD
                    path.addRect(0f, 0f, w, h, Path.Direction.CW)
                    path.addCircle(cx, cy, r, Path.Direction.CW)
                    paint.shader = null
                    paint.color = Color.BLACK
                    canvas.drawPath(path, paint)
                }
                // A dark curtain lifts off the top, with a soft edge.
                Prefs.UNLOCK_CURTAIN -> {
                    val edge = h * 0.12f
                    val bottom = (h + edge) * (1f - t)
                    paint.shader = null
                    paint.color = Color.BLACK
                    canvas.drawRect(0f, 0f, w, (bottom - edge).coerceAtLeast(0f), paint)
                    paint.shader = android.graphics.LinearGradient(
                        0f, bottom - edge, 0f, bottom, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP,
                    )
                    canvas.drawRect(0f, bottom - edge, w, bottom, paint)
                }
                // A soft light blooms from the sensor and fades away.
                Prefs.UNLOCK_GLOW -> {
                    val cx = w / 2f
                    val cy = h * sensorY
                    val r = (h * (0.25f + 0.9f * t)).coerceAtLeast(1f)
                    val a = ((1f - t) * 150).toInt()
                    paint.shader = RadialGradient(
                        cx, cy, r, intArrayOf(Color.argb(a, 255, 255, 255), Color.argb(a / 3, 255, 255, 255), Color.TRANSPARENT),
                        floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
                    )
                    canvas.drawRect(0f, 0f, w, h, paint)
                }
            }
        }
    }
}

/**
 * The fingerprint vortex, matched frame by frame (30 fps) to the reference video. Two sequences:
 *
 * Touch (the finger lands, no unlock yet; in the video, a fingerprint that didn't match):
 *  - 0-100 ms: a small white whirl blooms over the sensor (about 0.04 → 0.10 of the screen width).
 *  - 100-370 ms: it becomes a thick, bright glass ring (white outside, icy blue inside) around a
 *    whirlpool that sucks the lock screen inwards; it grows to about 0.17 of the width.
 *  - 370-1150 ms: it swells into a large glass ball (about 0.28 of the width) that magnifies and
 *    radially smears what is under it, with a soft pink-white halo, and fades out.
 *
 * Unlock (the keyguard starts going away; the stock unlock animation plays underneath, as in the
 * video, where the clock fades and the home screen icons come in under the swirl):
 *  - 0-110 ms: a big white swirl with two comet-like arms bursts out (0.14 → 0.30 of the width).
 *  - 110-400 ms: it keeps spinning and grows to about 0.36 of the width.
 *  - 400-1300 ms: the arms settle into a glassy pink nebula ball over the sensor that slowly
 *    shrinks a little and fades.
 *
 * The inside of the ball refracts the lock screen picture (twist, lens, radial smear, colour
 * fringes). Without a fresh picture the inside stays see-through and only the light is drawn.
 * AGSL on Android 13+; older versions draw the rim and halo with gradients.
 */
class FingerprintVortex {
    /** The user's intensity: scales the magnification (1 = normal). */
    var intensity = 1f
    /** The user's twist amount: scales how far the swirl turns the picture (1 = normal). */
    var twistAmount = 1f
    /** The user's fine tuning (all 1 = the look as designed). */
    var tune = VortexTune()

    /** One key of a timeline: at [t] ms the value is [v]; values ease between keys. */
    private class K(val t: Float, val v: Float)

    companion object {
        const val TOUCH_MS = 1250L
        const val UNLOCK_MS = 1500L
        /** Kept for the other unlock effects' callers. */
        const val TOTAL_MS = UNLOCK_MS

        // Radius, as a fraction of the screen width.
        private val TOUCH_RAD = arrayOf(K(0f, 0.04f), K(100f, 0.10f), K(370f, 0.17f), K(1000f, 0.28f), K(1250f, 0.29f))
        private val UNLOCK_RAD = arrayOf(K(0f, 0.14f), K(110f, 0.30f), K(400f, 0.36f), K(1000f, 0.33f), K(1500f, 0.31f))
        // Whirlpool twist at the centre, in radians.
        private val TOUCH_TWIST = arrayOf(K(0f, 3.5f), K(370f, 2f), K(1150f, 0.6f))
        private val UNLOCK_TWIST = arrayOf(K(0f, 6f), K(400f, 3f), K(1300f, 1.6f))
        // The bright swirl arms.
        private val TOUCH_ARMS = arrayOf(K(0f, 0.9f), K(130f, 0.6f), K(370f, 0.12f), K(600f, 0f))
        private val UNLOCK_ARMS = arrayOf(K(0f, 1.2f), K(380f, 1.2f), K(800f, 0.4f), K(1500f, 0.2f))
        // The glass ring at the edge of the ball.
        private val TOUCH_RIM = arrayOf(K(0f, 0.5f), K(130f, 0.9f), K(400f, 0.9f), K(800f, 0.55f), K(1150f, 0.35f))
        private val UNLOCK_RIM = arrayOf(K(0f, 0.15f), K(1300f, 0.08f))
        // Soft glow just outside the ball.
        private val TOUCH_HALO = arrayOf(K(0f, 0.35f), K(400f, 0.3f), K(1150f, 0.25f))
        private val UNLOCK_HALO = arrayOf(K(0f, 0.4f), K(400f, 0.35f), K(1300f, 0.25f))
        // Radial smear inside the ball.
        private val TOUCH_ZOOM = arrayOf(K(0f, 0.04f), K(400f, 0.12f), K(1150f, 0.18f))
        private val UNLOCK_ZOOM = arrayOf(K(0f, 0.12f), K(1300f, 0.12f))
        // Touch only: width of the glass ring (fraction of the radius) and the dark whirlpool eye.
        private val TOUCH_RIMW = arrayOf(K(0f, 0.14f), K(370f, 0.12f), K(700f, 0.07f))
        private val TOUCH_HOLE = arrayOf(K(0f, 0f), K(100f, 0.5f), K(370f, 0.5f), K(600f, 0.1f), K(1250f, 0f))
        // Unlock only: how solid the inside of the swirl is (the home screen shows through later).
        private val UNLOCK_BODY = arrayOf(K(0f, 0.85f), K(400f, 0.6f), K(1000f, 0.35f), K(1500f, 0.3f))
        // Overall strength: in within 40 ms, out at the end.
        private val TOUCH_ALPHA = arrayOf(K(0f, 0f), K(40f, 1f), K(800f, 1f), K(1250f, 0f))
        private val UNLOCK_ALPHA = arrayOf(K(0f, 0f), K(40f, 1f), K(800f, 1f), K(1500f, 0f))

        private fun at(keys: Array<K>, t: Float): Float {
            if (t <= keys[0].t) return keys[0].v
            for (i in 1 until keys.size) {
                val b = keys[i]
                if (t <= b.t) {
                    val a = keys[i - 1]
                    val x = ((t - a.t) / (b.t - a.t)).coerceIn(0f, 1f)
                    val e = x * x * (3f - 2f * x)
                    return a.v + (b.v - a.v) * e
                }
            }
            return keys.last().v
        }

        /** Spin angle in radians: fast at first, slowing down (the video's whirl). */
        fun spinAt(touch: Boolean, ms: Float): Float {
            val s = ms / 1000f
            return if (touch) 11f * s - 3.5f * s * s else 12f * s - 3.8f * s * s
        }

        /** Where the unlock timeline has the same size as the touch bubble at [touchMs]. */
        fun unlockTimeFor(touchMs: Float): Float {
            val r = at(TOUCH_RAD, touchMs)
            var t = 0f
            while (t < 400f && at(UNLOCK_RAD, t) < r) t += 5f
            return t
        }

        private const val SOURCE = """
            uniform shader img;
            uniform float2 offset;
            uniform float2 size;
            uniform float2 c;
            uniform float rad;
            uniform float twist;
            uniform float spin;
            uniform float arms;
            uniform float rim;
            uniform float halo;
            uniform float zoom;
            uniform float alpha;
            uniform float hasImg;
            uniform float dp;
            // 0: the touch bubble's hard glass ball; 1: the unlock's soft, wispy nebula.
            uniform float soft;
            uniform float body;
            uniform float rimW;
            uniform float hole;
            uniform float fringe;

            float3 lockAt(float2 p) {
                float2 q = clamp(p, float2(0.0), size - float2(1.0));
                return float3(img.eval(q + offset).rgb);
            }

            half4 main(float2 p) {
                float2 d = p - c;
                float r = max(length(d), 0.001);
                float u = r / rad;
                float ang = atan(d.y, d.x);
                float3 col = float3(0.0);
                float a = 0.0;
                if (u < 1.0) {
                    // A glass ball: the centre is magnified, the edge squeezed.
                    float lensU = u * (0.4 + 0.9 * u * u);
                    float w = 1.0 - u;
                    // The whirlpool: strongest at the centre, turning with the spin.
                    float tw = twist * w * w + spin * 0.35 * w * soft;
                    float sa = sin(tw);
                    float ca = cos(tw);
                    float2 dir = d / r;
                    float2 rd = float2(dir.x * ca - dir.y * sa, dir.x * sa + dir.y * ca);
                    float ch = 4.0 * dp * u * fringe;
                    float3 acc = float3(0.0);
                    // Radial smear: a few samples along the radius, plus colour fringes.
                    for (int i = 0; i < 6; i++) {
                        float rr = rad * lensU * (1.0 - zoom * float(i) / 6.0);
                        acc.r += lockAt(c + rd * (rr + ch)).r;
                        acc.g += lockAt(c + rd * rr).g;
                        acc.b += lockAt(c + rd * max(rr - ch, 0.0)).b;
                    }
                    float3 inside = acc / 6.0;
                    inside = mix(inside, float3(1.0), 0.03 + 0.06 * u * u);
                    // The dark eye of the whirlpool.
                    float hu = u / 0.35;
                    inside *= 1.0 - hole * exp(-hu * hu);
                    // Icy blue just inside the rim.
                    float ibx = (1.0 - u) * 12.0;
                    inside = mix(inside, float3(0.78, 0.88, 1.0), 0.45 * rim * exp(-ibx * ibx));
                    if (hasImg > 0.5) {
                        col = inside;
                        a = mix(1.0, body, soft);
                    } else {
                        col = float3(1.0);
                        a = 0.10 * smoothstep(0.2, 1.0, u);
                    }
                    // The glass ball has a crisp edge; the unlock nebula fades out softly.
                    a *= 1.0 - smoothstep(mix(0.96, 0.55, soft), 1.0, u);
                }
                // Two comet-like arms, spiralling into the centre.
                float lu = log(max(u, 0.02));
                // Touch: two crisp arms. Unlock: three wider arms made of fine wisps.
                float n = mix(2.0, 3.0, soft);
                float arm = 0.5 + 0.5 * sin(n * ang - 7.0 * lu - spin * 2.0);
                arm = mix(pow(arm, 16.0), pow(arm, 5.0) * (0.55 + 0.45 * sin(17.0 * ang - 26.0 * lu - spin * 2.6)), soft);
                float armMask = (1.0 - smoothstep(0.15, mix(1.25, 1.1, soft), u)) * smoothstep(0.0, 0.12, u);
                float A = arms * arm * armMask;
                // The glass ring.
                // The glass ring: thin, and lit from the top left like a real ball (a weaker
                // reflection on the far side).
                float x = (u - 1.0) / rimW;
                float lit = dot(d / r, float2(-0.6, -0.8));
                float R = rim * exp(-x * x) * (0.35 + 0.65 * max(lit, 0.0) + 0.3 * max(-lit, 0.0));
                // The halo, just outside.
                float H = halo * exp(-max(u - 1.0, 0.0) * 6.0) * smoothstep(0.85, 1.0, u);
                float3 glow = float3(1.0, 0.96, 1.0) * (A + R) + float3(1.0, 0.86, 0.95) * H;
                float g = clamp(A + R + 0.7 * H, 0.0, 1.0);
                col = col * a + glow;
                a = a + g * (1.0 - a);
                a = clamp(a, 0.0, 1.0) * alpha;
                col = min(col * alpha, float3(a));
                return half4(half3(col), half(a));
            }
        """
    }

    private var shader: Any? = null
    private var shaderFailed = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()
    private var black: Bitmap? = null
    private var boundSnap: Bitmap? = null

    fun draw(
        canvas: Canvas, w: Float, h: Float, ox: Float, oy: Float, cx: Float, cy: Float,
        touch: Boolean, ms: Float, spinOffset: Float, snap: Bitmap?, dp: Float,
    ) {
        val rad = (if (touch) at(TOUCH_RAD, ms) else at(UNLOCK_RAD, ms)) * w * tune.size
        val twist = (if (touch) at(TOUCH_TWIST, ms) else at(UNLOCK_TWIST, ms)) * twistAmount
        val arms = (if (touch) at(TOUCH_ARMS, ms) else at(UNLOCK_ARMS, ms)) * tune.swirl
        val rim = (if (touch) at(TOUCH_RIM, ms) else at(UNLOCK_RIM, ms)) * tune.rim
        val halo = (if (touch) at(TOUCH_HALO, ms) else at(UNLOCK_HALO, ms)) * tune.halo
        val zoom = (if (touch) at(TOUCH_ZOOM, ms) else at(UNLOCK_ZOOM, ms)) * intensity
        // Carried over from the touch bubble: start at full strength, no second fade-in.
        val alpha = if (!touch && spinOffset != 0f && ms < 40f) 1f else if (touch) at(TOUCH_ALPHA, ms) else at(UNLOCK_ALPHA, ms)
        val spin = spinAt(touch, ms) + spinOffset
        if (rad < 1f || alpha <= 0.002f) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && canvas.isHardwareAccelerated && !shaderFailed) {
            val s = (shader as? RuntimeShader) ?: try {
                RuntimeShader(SOURCE).also { shader = it }
            } catch (e: RuntimeException) {
                shaderFailed = true
                null
            }
            if (s != null && runCatching { bind(s, w, h, ox, oy, cx, cy, rad, twist, spin, arms, rim, halo, zoom, alpha, snap, dp, touch, ms) }.isSuccess) {
                // Only the ball and its halo: the rest of the screen is left alone.
                val reach = rad * 1.8f
                canvas.drawRect(cx - reach, cy - reach, cx + reach, cy + reach, paint)
                return
            }
            if (s != null) shaderFailed = true
        }
        // Older Android: the lock screen picture in the ball, a lit ring and a halo.
        val a = (alpha * 255).toInt()
        if (snap != null) {
            val bs = BitmapShader(snap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            matrix.setTranslate(-ox, -oy)
            bs.setLocalMatrix(matrix)
            paint.shader = bs
            paint.alpha = a
            canvas.drawCircle(cx, cy, rad, paint)
        }
        val outer = rad * 1.4f
        paint.alpha = 255
        paint.shader = RadialGradient(
            cx, cy, outer,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb((a * 0.35f * arms).toInt(), 255, 255, 255),
                Color.argb((a * rim).toInt(), 255, 245, 255),
                Color.argb((a * halo * 0.5f).toInt(), 255, 220, 240),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.35f, 1f / 1.4f, 0.8f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, outer, paint)
    }

    /** Compiles the shader and its GPU pipeline ahead of time by drawing one invisible pixel. */
    fun prewarm(canvas: Canvas, w: Float, h: Float, dp: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !canvas.isHardwareAccelerated || shaderFailed) return
        val s = (shader as? RuntimeShader) ?: try {
            RuntimeShader(SOURCE).also { shader = it }
        } catch (e: RuntimeException) {
            shaderFailed = true
            return
        }
        val ok = runCatching {
            bind(s, w, h, 0f, 0f, w / 2f, h * 0.83f, w * 0.1f, 0f, 0f, 0f, 0f, 0f, 1f, 1f, null, dp, false, 0f)
        }.isSuccess
        if (!ok) {
            shaderFailed = true
            return
        }
        paint.alpha = 1
        canvas.drawRect(0f, 0f, 1f, 1f, paint)
        paint.alpha = 255
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.TIRAMISU)
    private fun bind(
        s: RuntimeShader, w: Float, h: Float, ox: Float, oy: Float, cx: Float, cy: Float, rad: Float, twist: Float, spin: Float,
        arms: Float, rim: Float, halo: Float, zoom: Float, alpha: Float, snap: Bitmap?, dp: Float, touch: Boolean, ms: Float,
    ) {
        val src = snap ?: blackPixel()
        if (boundSnap !== src) {
            s.setInputShader("img", BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
            boundSnap = src
        }
        s.setFloatUniform("offset", ox, oy)
        s.setFloatUniform("size", w, h)
        s.setFloatUniform("c", cx, cy)
        s.setFloatUniform("rad", rad)
        s.setFloatUniform("twist", twist)
        s.setFloatUniform("spin", spin)
        s.setFloatUniform("arms", arms)
        s.setFloatUniform("rim", rim)
        s.setFloatUniform("halo", halo)
        s.setFloatUniform("zoom", zoom)
        s.setFloatUniform("alpha", alpha)
        s.setFloatUniform("hasImg", if (snap != null) 1f else 0f)
        s.setFloatUniform("dp", dp)
        s.setFloatUniform("soft", if (touch) 0f else 1f)
        s.setFloatUniform("body", if (touch) 1f else at(UNLOCK_BODY, ms))
        s.setFloatUniform("rimW", if (touch) at(TOUCH_RIMW, ms) else 0.07f)
        s.setFloatUniform("hole", if (touch) at(TOUCH_HOLE, ms) else 0f)
        s.setFloatUniform("fringe", tune.fringe)
        paint.shader = s
        paint.alpha = 255
    }

    private fun blackPixel(): Bitmap =
        black ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.BLACK); black = it }
}

/**
 * The unlock vortex, full screen. The lock screen (a picture taken a moment before) is sucked into
 * a whirlpool around the fingerprint sensor: it twists and squeezes towards an opening that grows
 * from the sensor past the screen corners. Through the opening comes the home screen (a picture
 * of it from the last time it was on screen), magnified at the glass rim and twisted the other
 * way, untwisting as it settles. A wispy white swirl spins over the sensor the whole time, as in
 * the reference video, and the home picture finally fades into the live home screen.
 *
 * Without a lock screen picture (unlocking straight from AOD) the outside stays live; without a
 * home picture (the phone was locked in an app) the opening shows the live screen. The glass rim
 * and the swirl are always drawn.
 */
class UnlockVortex {
    private class K(val t: Float, val v: Float)

    /** The user's intensity: scales the lens squeeze and magnification, and the colour fringes (1 = normal). */
    var intensity = 1f
    /** The user's twist amount: scales how far the lock and home pictures are turned (1 = normal). */
    var twistAmount = 1f
    /** The user's fine tuning (all 1 = the look as designed). */
    var tune = VortexTune()

    companion object {
        const val TOTAL_MS = 1200L
        /** Where the unlock picks up when it carries on from the touch bubble. */
        const val FROM_BUBBLE_MS = 90f

        // Opening radius, as a fraction of the distance to the farthest screen corner.
        private val R = arrayOf(K(0f, 0f), K(80f, 0.04f), K(350f, 0.5f), K(650f, 1.1f))
        // Glass rim band, as a fraction of the screen width.
        private val BAND = arrayOf(K(0f, 0.10f), K(650f, 0.22f))
        // Twist of the lock screen into the whirlpool, in radians.
        private val LOCK_TWIST = arrayOf(K(0f, 0.2f), K(300f, 1.6f), K(650f, 2.2f))
        // Twist of the home screen coming through, untwisting to nothing.
        private val HOME_TWIST = arrayOf(K(0f, -1.6f), K(400f, -0.9f), K(900f, 0f))
        // The white swirl over the sensor: strength and size (fraction of the screen width).
        private val ARMS = arrayOf(K(0f, 1.5f), K(380f, 1.5f), K(800f, 0.5f), K(1150f, 0f))
        private val SWIRL_R = arrayOf(K(0f, 0.16f), K(110f, 0.32f), K(400f, 0.40f), K(1100f, 0.36f))
        private val RIM = arrayOf(K(0f, 0.9f), K(650f, 0.6f))
        private val HALO = arrayOf(K(0f, 0.5f), K(650f, 0.3f))
        // The home picture hands over to the live home screen at the end.
        private val HOME_A = arrayOf(K(0f, 1f), K(900f, 1f), K(1150f, 0f))

        private fun at(keys: Array<K>, t: Float): Float {
            if (t <= keys[0].t) return keys[0].v
            for (i in 1 until keys.size) {
                val b = keys[i]
                if (t <= b.t) {
                    val a = keys[i - 1]
                    val x = ((t - a.t) / (b.t - a.t)).coerceIn(0f, 1f)
                    return a.v + (b.v - a.v) * x * x * (3f - 2f * x)
                }
            }
            return keys.last().v
        }

        fun spinAt(ms: Float): Float {
            val s = ms / 1000f
            return 12f * s - 3.8f * s * s
        }

        private const val SOURCE = """
            uniform shader lockImg;
            uniform shader homeImg;
            uniform float2 offset;
            uniform float2 size;
            uniform float2 c;
            uniform float R;
            uniform float band;
            uniform float lockTwist;
            uniform float homeTwist;
            uniform float arms;
            uniform float swirlR;
            uniform float rim;
            uniform float halo;
            uniform float homeA;
            uniform float spin;
            uniform float hasLock;
            uniform float hasHome;
            uniform float dp;
            uniform float W;
            uniform float amt;
            uniform float fringe;

            // Mirrored at the screen edges, so the whirlpool pulls in picture, not smeared edges.
            float2 fold(float2 p) {
                float2 q = abs(p);
                return size - abs(size - q);
            }
            half4 lockAt(float2 p) { return lockImg.eval(clamp(fold(p), float2(0.5), size - float2(0.5)) + offset); }
            half4 homeAt(float2 p) { return homeImg.eval(clamp(fold(p), float2(0.5), size - float2(0.5)) + offset); }

            float2 turn(float2 v, float t) {
                float s = sin(t);
                float co = cos(t);
                return float2(v.x * co - v.y * s, v.x * s + v.y * co);
            }

            half4 main(float2 p) {
                float2 d = p - c;
                float r = max(length(d), 0.001);
                float2 u = d / r;
                float ang = atan(d.y, d.x);
                float x = (r - R) / band;

                // Lock screen, outside the opening: squeezed towards the rim and twisted into it.
                float k = exp(-max(x, 0.0) * 1.1);
                float rs = r + band * 0.9 * k * amt;
                float2 lu = turn(u, lockTwist * k + lockTwist * 0.25 * exp(-r / (0.9 * W)));
                float ch = 5.0 * dp * k * amt * fringe;
                float3 lockCol = float3(
                    lockAt(c + lu * (rs + ch)).r,
                    lockAt(c + lu * rs).g,
                    lockAt(c + lu * (rs - ch)).b);

                // Home screen, inside: magnified at the rim like a lens, twisted the other way.
                float kin = exp(min(x, 0.0) * 3.0);
                float rh = r * (1.0 - clamp(0.30 * kin * amt, 0.0, 0.85));
                float2 hu = turn(u, homeTwist * (1.4 - smoothstep(0.0, 1.0, r / max(R, 1.0))));
                float chh = 5.0 * dp * kin * amt * fringe;
                float3 homeCol = float3(
                    homeAt(c + hu * (rh + chh)).r,
                    homeAt(c + hu * rh).g,
                    homeAt(c + hu * max(rh - chh, 0.0)).b);

                float edge = smoothstep(-0.04, 0.04, x);
                // Clear glass: the bent picture only covers the lens around the opening and fades
                // out further away, where the warp is small, so the real screen shows through
                // there instead of an opaque copy of it.
                float lockA = hasLock * (1.0 - smoothstep(1.2, 4.0, x));
                float3 col = mix(homeCol * hasHome, lockCol * lockA, edge);
                float a = mix(homeA * hasHome, lockA, edge);
                col *= a;

                // The glass rim: a thin bright line lit from the top left (a weaker reflection
                // on the far side), icy blue just inside, a pink-white halo outside.
                float lit = dot(u, float2(-0.6, -0.8));
                float xr = x / 0.05;
                float ring = rim * exp(-xr * xr) * (0.25 + 0.65 * max(lit, 0.0) + 0.3 * max(-lit, 0.0));
                float xs = (x + 0.12) / 0.07;
                float icy = rim * 0.6 * exp(-xs * xs);
                float hal = halo * exp(-max(x, 0.0) * 2.5) * smoothstep(-0.05, 0.05, x);

                // The white swirl over the sensor: three arms of fine wisps, and a soft core.
                float su = r / max(swirlR, 1.0);
                float sl = log(max(su, 0.02));
                float a0 = 0.5 + 0.5 * sin(3.0 * ang - 7.0 * sl - spin * 2.0);
                float wisp = a0 * a0 * (0.6 + 0.4 * sin(13.0 * ang - 20.0 * sl - spin * 2.6));
                wisp *= (1.0 - smoothstep(0.15, 1.1, su)) * smoothstep(0.0, 0.12, su) * arms;
                // Clear glass, not paint: the swirl is mostly the picture bending (above); the
                // wisps are only faint specular streaks on it, and there is no white core. With no
                // picture to bend they nearly vanish instead of drawing a white blob over black.
                float pic = max(hasLock, hasHome);
                wisp *= 0.10 + 0.22 * pic;

                col = col * (1.0 - ring) + float3(1.0, 0.98, 1.0) * ring;
                col += float3(0.80, 0.90, 1.0) * icy * 0.35;
                col += float3(1.0, 0.85, 0.95) * hal * 0.15;
                col += float3(1.0, 0.97, 1.0) * wisp;
                a = clamp(a + ring + wisp + 0.12 * hal + 0.25 * icy, 0.0, 1.0);
                col = min(col, float3(a));
                return half4(half3(col), half(a));
            }
        """
    }

    private var shader: Any? = null
    private var shaderFailed = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val matrix = Matrix()
    private var black: Bitmap? = null
    private var boundLock: Bitmap? = null
    private var boundHome: Bitmap? = null

    fun draw(
        canvas: Canvas, w: Float, h: Float, ox: Float, oy: Float, cx: Float, cy: Float,
        ms: Float, spinOffset: Float, lock: Bitmap?, home: Bitmap?, dp: Float,
    ) {
        val far = maxOf(hypot(cx, cy), hypot(w - cx, cy), hypot(cx, h - cy), hypot(w - cx, h - cy))
        val radius = at(R, ms) * far
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && canvas.isHardwareAccelerated && !shaderFailed) {
            val s = (shader as? RuntimeShader) ?: try {
                RuntimeShader(SOURCE).also { shader = it }
            } catch (e: RuntimeException) {
                shaderFailed = true
                null
            }
            if (s != null && runCatching { bind(s, w, h, ox, oy, cx, cy, radius, ms, spinOffset, lock, home, dp) }.isSuccess) {
                canvas.drawRect(0f, 0f, w, h, paint)
                return
            }
            if (s != null) shaderFailed = true
        }
        // Older Android: the lock screen picture with an opening and a lit rim.
        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        path.addRect(0f, 0f, w, h, Path.Direction.CW)
        path.addCircle(cx, cy, radius, Path.Direction.CW)
        if (lock != null) {
            val bs = BitmapShader(lock, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            matrix.setTranslate(-ox, -oy)
            bs.setLocalMatrix(matrix)
            paint.shader = bs
            paint.alpha = 255
            canvas.drawPath(path, paint)
        }
        val band = at(BAND, ms) * w
        val rimR = (radius + band * 0.5f).coerceAtLeast(1f)
        paint.shader = RadialGradient(
            cx, cy, rimR,
            intArrayOf(Color.TRANSPARENT, Color.argb((at(RIM, ms) * 220).toInt(), 255, 245, 255), Color.TRANSPARENT),
            floatArrayOf(((radius - band * 0.3f) / rimR).coerceIn(0f, 0.98f), (radius / rimR).coerceIn(0.01f, 0.99f), 1f),
            Shader.TileMode.CLAMP,
        )
        paint.alpha = 255
        canvas.drawCircle(cx, cy, rimR, paint)
    }

    /** Compiles the shader and its GPU pipeline ahead of time by drawing one invisible pixel. */
    fun prewarm(canvas: Canvas, w: Float, h: Float, dp: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !canvas.isHardwareAccelerated || shaderFailed) return
        val s = (shader as? RuntimeShader) ?: try {
            RuntimeShader(SOURCE).also { shader = it }
        } catch (e: RuntimeException) {
            shaderFailed = true
            return
        }
        // Binding the black pixel also lets go of the last unlock's (recycled) pictures.
        if (runCatching { bind(s, w, h, 0f, 0f, w / 2f, h * 0.83f, 1f, 0f, 0f, null, null, dp) }.isFailure) {
            shaderFailed = true
            return
        }
        paint.alpha = 1
        canvas.drawRect(0f, 0f, 1f, 1f, paint)
        paint.alpha = 255
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.TIRAMISU)
    private fun bind(
        s: RuntimeShader, w: Float, h: Float, ox: Float, oy: Float, cx: Float, cy: Float, radius: Float,
        ms: Float, spinOffset: Float, lock: Bitmap?, home: Bitmap?, dp: Float,
    ) {
        val l = lock ?: blackPixel()
        val hm = home ?: blackPixel()
        if (boundLock !== l) {
            s.setInputShader("lockImg", BitmapShader(l, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
            boundLock = l
        }
        if (boundHome !== hm) {
            s.setInputShader("homeImg", BitmapShader(hm, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
            boundHome = hm
        }
        s.setFloatUniform("offset", ox, oy)
        s.setFloatUniform("size", w, h)
        s.setFloatUniform("c", cx, cy)
        s.setFloatUniform("R", radius)
        s.setFloatUniform("band", (at(BAND, ms) * w * tune.band).coerceAtLeast(1f))
        s.setFloatUniform("lockTwist", at(LOCK_TWIST, ms) * twistAmount)
        s.setFloatUniform("homeTwist", at(HOME_TWIST, ms) * twistAmount)
        s.setFloatUniform("amt", intensity)
        s.setFloatUniform("fringe", tune.fringe)
        s.setFloatUniform("arms", at(ARMS, ms) * tune.swirl)
        s.setFloatUniform("swirlR", at(SWIRL_R, ms) * w * tune.size)
        s.setFloatUniform("rim", at(RIM, ms) * tune.rim)
        s.setFloatUniform("halo", at(HALO, ms) * tune.halo)
        s.setFloatUniform("homeA", at(HOME_A, ms))
        s.setFloatUniform("spin", spinAt(ms) + spinOffset)
        s.setFloatUniform("hasLock", if (lock != null) 1f else 0f)
        s.setFloatUniform("hasHome", if (home != null) 1f else 0f)
        s.setFloatUniform("dp", dp)
        s.setFloatUniform("W", w)
        paint.shader = s
        paint.alpha = 255
    }

    private fun blackPixel(): Bitmap =
        black ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.BLACK); black = it }
}

/** The user's fine tuning of the vortex look, each 1 = as designed. */
class VortexTune(
    val rim: Float = 1f,
    val halo: Float = 1f,
    val swirl: Float = 1f,
    val fringe: Float = 1f,
    val band: Float = 1f,
    val size: Float = 1f,
) {
    companion object {
        fun read(context: Context): VortexTune {
            val p = Prefs.get(context)
            fun pct(key: String, min: Int, max: Int) = p.getInt(key, 100).coerceIn(min, max) / 100f
            return VortexTune(
                rim = pct(Prefs.UNLOCK_RIM, 0, 200),
                halo = pct(Prefs.UNLOCK_HALO, 0, 200),
                swirl = pct(Prefs.UNLOCK_SWIRL, 0, 300),
                fringe = pct(Prefs.UNLOCK_FRINGE, 0, 300),
                band = pct(Prefs.UNLOCK_BAND, 50, 200),
                size = pct(Prefs.UNLOCK_SIZE, 50, 150),
            )
        }
    }
}

/**
 * The user's duration for an unlock effect, in ms. Older builds kept a speed in % instead; that
 * carries over as the starting duration.
 */
fun durationMs(context: Context, kind: String, base: Long): Long {
    val p = Prefs.get(context)
    val legacy = base * 100 / p.getInt(Prefs.UNLOCK_SPEED, 100).coerceIn(50, 200)
    return p.getInt(Prefs.UNLOCK_DURATION_PREFIX + kind, legacy.toInt()).toLong().coerceIn(base / 2, base * 2)
}

/**
 * The easing the unlock effect's timeline plays with. The timeline already has its own shape
 * (keyframes, eased between); this bends time on top of it. Overshoot-style curves would only
 * hold the last frame, so the choices are curves that stay between start and end.
 */
object UnlockCurve {
    const val LINEAR = "linear"
    const val EASE_IN = "ease_in"
    const val EASE_OUT = "ease_out"
    const val EASE_IN_OUT = "ease_in_out"
    const val SNAPPY = "snappy"
    const val GENTLE = "gentle"
    const val CUSTOM = "custom"

    val choices get() = listOf(
        LINEAR to tr(R.string.as_designed_linear),
        EASE_OUT to tr(R.string.ease_out_fast_start),
        EASE_IN to tr(R.string.ease_in_slow_start),
        EASE_IN_OUT to tr(R.string.ease_in_and_out),
        SNAPPY to tr(R.string.snappy),
        GENTLE to tr(R.string.gentle),
        CUSTOM to tr(R.string.custom_curve),
    )

    fun of(context: Context): android.animation.TimeInterpolator {
        val p = Prefs.get(context)
        return when (p.getString(Prefs.UNLOCK_CURVE, LINEAR)) {
            EASE_IN -> PathInterpolator(0.42f, 0f, 1f, 1f)
            EASE_OUT -> PathInterpolator(0f, 0f, 0.58f, 1f)
            EASE_IN_OUT -> PathInterpolator(0.42f, 0f, 0.58f, 1f)
            SNAPPY -> PathInterpolator(0.2f, 0f, 0f, 1f)
            GENTLE -> PathInterpolator(0.4f, 0.1f, 0.3f, 1f)
            CUSTOM -> runCatching {
                fun v(key: String, def: Int) = p.getInt(key, def).coerceIn(0, 100) / 100f
                PathInterpolator(v(Prefs.UNLOCK_CURVE_X1, 25), v(Prefs.UNLOCK_CURVE_Y1, 10), v(Prefs.UNLOCK_CURVE_X2, 25), v(Prefs.UNLOCK_CURVE_Y2, 100))
            }.getOrElse { LinearInterpolator() }
            else -> LinearInterpolator()
        }
    }
}
