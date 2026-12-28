/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.Dialog
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.ImageView
import androidx.annotation.RequiresApi

/**
 * Native blur (beta): blur behind the notification panel and the control panel.
 *
 * Those panels belong to the phone, so nothing in them can be changed without root. What can be
 * blurred is the app behind them: a "display over other apps" window lies above every app and
 * below the panels, and is only there while one of them is open.
 *
 * Android's window blur does that live, but One UI leaves it off. One UI's own (semSetBlurInfo)
 * showed nothing from an app's window on the S23+, twice, and never says so. So where Android's
 * isn't there, the window shows a picture of the app that Core took and blurs itself.
 *
 * One UI's panels already blur and darken all that is behind them (screenshot, S23+), so a blur
 * alone looks the same with and without ours. Light and colour do come through: hence [glow].
 */
object NativeBlur {
    enum class Engine { ANDROID, PICTURE }

    const val STRENGTH = 70
    const val TRANSPARENCY = 20
    const val GLOW = 60
    const val TINT = 0
    /** Android lets touches through to the app under a window like this only up to 80% opacity. */
    const val TRANSPARENCY_MIN = 20
    /** Never fully gone, so the switch always shows what it does. */
    const val TRANSPARENCY_MAX = 90
    private const val RADIUS_DP = 40f

    /** Window blur and RenderEffect came with Android 12; below it the setting isn't shown. */
    val possible get() = Build.VERSION.SDK_INT >= 31

    /** The settings page, told when there is something new to show. */
    var onChanged: (() -> Unit)? = null

    @RequiresApi(31)
    fun engine(context: Context): Engine {
        // Whatever One UI answers here, its window blur has never been seen to work for an app.
        val samsung = Build.MANUFACTURER.equals("samsung", ignoreCase = true)
        return if (!samsung && context.getSystemService(WindowManager::class.java).isCrossWindowBlurEnabled) Engine.ANDROID else Engine.PICTURE
    }

    fun radiusPx(strength: Int, density: Float) =
        (strength.coerceIn(0, 100) / 100f * RADIUS_DP * density).toInt().coerceAtLeast(1)

    /** Brighter and more colourful, to make up for the dark layer the panels put over it. */
    fun glow(percent: Int): ColorMatrix {
        val g = percent.coerceIn(0, 100) / 100f
        val light = 1f + 0.8f * g
        return ColorMatrix().apply {
            setSaturation(1f + 1.2f * g)
            postConcat(ColorMatrix().apply { setScale(light, light, light, 1f) })
        }
    }

    fun opacity(transparency: Int) = 1f - transparency.coerceIn(TRANSPARENCY_MIN, TRANSPARENCY_MAX) / 100f

    fun allowed(context: Context) = android.provider.Settings.canDrawOverlays(context)

    /** What happened the last time a panel opened, for the settings page. */
    @Volatile var last: String? = null
}

/**
 * A picture of the app in front, for the blur behind a panel. It has to be there before the panel
 * is: once a panel opens, it would be in the picture. So one is taken when an app has settled and
 * after each scroll, and only trusted when no panel came right after it. Kept in memory, small.
 */
@RequiresApi(31)
class AppPicture(private val service: AccessibilityService, private val covered: () -> Boolean) {
    private val handler = Handler(Looper.getMainLooper())
    private var front: String? = null
    private var pending = false
    private var askedAt = 0L
    private var fresh: Bitmap? = null

    var picture: Bitmap? = null
        private set

    private val shoot = Runnable { shoot() }
    private val settle = Runnable {
        if (covered()) return@Runnable
        fresh?.let { picture = it }
        fresh = null
    }

    /** A window of an app has the focus. */
    fun seen(pkg: String) {
        if (pkg != front) {
            front = pkg
            picture = null
        }
        doubt()
        again(SETTLE_MS)
    }

    fun scrolled(pkg: String?) {
        if (pkg == null || pkg != front || covered()) return
        again(maxOf(SCROLL_MS, askedAt + GAP_MS - SystemClock.uptimeMillis()))
    }

    /** Something came up: what was just taken may already show it. */
    fun doubt() {
        fresh = null
        handler.removeCallbacks(settle)
        handler.removeCallbacks(shoot)
    }

    fun clear() {
        doubt()
        picture = null
        front = null
    }

    private fun again(ms: Long) {
        handler.removeCallbacks(shoot)
        handler.postDelayed(shoot, ms)
    }

    private fun shoot() {
        // An answer that never came must not be the end of it.
        if (pending && SystemClock.uptimeMillis() - askedAt < 3_000L) return again(RETRY_MS)
        if (covered()) return
        val pkg = front
        pending = true
        take { b, error ->
            pending = false
            when {
                pkg != front || covered() -> {}
                b != null -> {
                    fresh = b
                    handler.removeCallbacks(settle)
                    handler.postDelayed(settle, TRUST_MS)
                }
                error == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> again(RETRY_MS)
                else -> AodLog.log(service, "blur: no picture of $pkg, error $error")
            }
        }
    }

    /** One picture, now. [done] runs on the main thread with it, or with Android's error code. */
    fun take(done: (Bitmap?, Int) -> Unit) {
        askedAt = SystemClock.uptimeMillis()
        try {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                WORKER,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val b = runCatching {
                            result.hardwareBuffer.use { buf ->
                                // Half size is plenty under a blur, and a quarter of the memory.
                                val full = Bitmap.wrapHardwareBuffer(buf, result.colorSpace)!!.copy(Bitmap.Config.ARGB_8888, false)
                                Bitmap.createScaledBitmap(full, full.width / 2, full.height / 2, true)
                            }
                        }.getOrNull()
                        handler.post { done(b, 0) }
                    }

                    override fun onFailure(errorCode: Int) {
                        handler.post { done(null, errorCode) }
                    }
                },
            )
        } catch (e: Exception) {
            CoreLog.error(service, "blur picture", e)
            handler.post { done(null, -1) }
        }
    }

    private companion object {
        val WORKER: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor()
        /** Past the phone's own opening animation, and the app flowing into the island. */
        const val SETTLE_MS = 900L
        const val SCROLL_MS = 400L
        /** At most this often while somebody scrolls. */
        const val GAP_MS = 2_000L
        const val RETRY_MS = 450L
        /** Panels only say that they opened once they are most of the way down. */
        const val TRUST_MS = 600L
    }
}

/**
 * Whether the notification or control panel is open, from window events alone. A panel is only
 * believed when the event carries its name: the volume bar and other small windows come from the
 * same place, and a wrong guess would blur an app nobody pulled a panel over.
 */
class PanelWatch(names: Collection<String>, private val keyboards: () -> Set<String>) {
    private val names = (names + KNOWN).map { it.trim(' ', '.').lowercase() }.filter { it.length > 3 }.toSet()

    var open = false
        private set

    fun isPanel(pkg: String?, text: String) =
        pkg == SYSTEM_UI && text.trim(' ', '.').lowercase().let { t -> names.any { t.startsWith(it) } }

    /** Returns true when [open] changed. [own]: a window of ours that isn't an app page. */
    fun on(pkg: String?, text: String, own: Boolean): Boolean {
        val was = open
        when {
            isPanel(pkg, text) -> open = true
            // Replying in a notification brings the keyboard up over the open panel.
            pkg == null || pkg == SYSTEM_UI || own || pkg in keyboards() -> {}
            // An app has the focus again.
            else -> open = false
        }
        return open != was
    }

    /** An app's own window, not the phone's, a keyboard's or one of our overlays. */
    fun isApp(pkg: String, own: Boolean) = pkg != SYSTEM_UI && !own && pkg !in keyboards()

    fun close() {
        open = false
    }

    companion object {
        const val SYSTEM_UI = "com.android.systemui"
        private val KNOWN = listOf("Notification shade", "Notification panel", "Quick settings", "Quick panel")

        /** The panels' names in the phone's language, as its own system app has them. */
        fun names(context: Context): List<String> = runCatching {
            val c = context.createPackageContext(SYSTEM_UI, 0)
            listOf("accessibility_desc_notification_shade", "accessibility_desc_quick_settings", "accessibility_desc_qs_notification_shade")
                .mapNotNull { n ->
                    @SuppressLint("DiscouragedApi")
                    val id = c.resources.getIdentifier(n, "string", SYSTEM_UI)
                    if (id == 0) null else c.getString(id)
                }
        }.getOrDefault(emptyList())
    }
}

/** Shows the blur window while a panel is open, on an unlocked screen. */
class NativeBlurOverlay(private val service: IslandAccessibilityService) {
    private val prefs = Prefs.get(service)
    private val dp = service.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val panel = PanelWatch(PanelWatch.names(service)) {
        runCatching {
            service.getSystemService(android.view.inputmethod.InputMethodManager::class.java).inputMethodList.map { it.packageName }.toSet()
        }.getOrDefault(emptySet())
    }
    private var testing = false
    private var dialog: Dialog? = null
    private var pane: ImageView? = null
    private var testPicture: Bitmap? = null
    private val app: AppPicture? = if (NativeBlur.possible) {
        AppPicture(service) { panel.open || testing || shown || service.getSystemService(KeyguardManager::class.java).isKeyguardLocked }
    } else null
    private var shown = false
    // If the event for the panel closing never comes, the blur still can't stay for long.
    private val giveUp = Runnable {
        AodLog.log(service, "blur: closed by the time limit")
        panel.close()
        refresh()
    }
    private val endTest = Runnable {
        testing = false
        testPicture = null
        refresh()
    }

    /**
     * Shows the blur over whatever is on the screen for a moment, no panel needed. [said] is
     * always told what came of it: a test that shows nothing and says nothing is no test.
     */
    fun test(said: (String) -> Unit) {
        if (Build.VERSION.SDK_INT < 31 || testing) return
        if (!NativeBlur.allowed(service)) return said(tr(R.string.blur_test_no_permission))
        testing = true
        if (NativeBlur.engine(service) == NativeBlur.Engine.ANDROID) return showTest(said)
        shoot(said, again = true)
    }

    @RequiresApi(31)
    private fun shoot(said: (String) -> Unit, again: Boolean) {
        app!!.take { b, error ->
            when {
                !testing -> {}
                b != null -> {
                    testPicture = b
                    showTest(said)
                }
                // Too soon after one of our others.
                again && error == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                    handler.postDelayed({ if (testing) shoot(said, again = false) }, 500)
                else -> {
                    testing = false
                    said(tr(R.string.blur_test_no_picture, error))
                }
            }
        }
    }

    @RequiresApi(31)
    private fun showTest(said: (String) -> Unit) {
        handler.removeCallbacks(endTest)
        handler.postDelayed(endTest, TEST_MS)
        val problem = refresh()
        said(problem ?: tr(R.string.blur_test_showing))
    }

    private val on get() = NativeBlur.possible && Prefs.master(prefs) && prefs.getBoolean(Prefs.BLUR_ON, false)

    fun onWindow(e: AccessibilityEvent) {
        if (!on) return
        val pkg = e.packageName?.toString()
        val text = e.text.joinToString(" ") { it ?: "" }
        val own = pkg == service.packageName && e.className != SetupActivity::class.java.name
        val changed = panel.on(pkg, text, own)
        if (panel.open) app?.doubt() else if (pkg != null && panel.isApp(pkg, own)) app?.seen(pkg)
        if (pkg == PanelWatch.SYSTEM_UI) {
            AodLog.log(service, "blur: panel=" + panel.isPanel(pkg, text) + " " + e.className + " " + e.contentChangeTypes + " \"" + text.take(24) + "\"")
        }
        if (changed) {
            if (!panel.open) AodLog.log(service, "blur: closed by " + pkg)
            refresh()
        }
    }

    fun onScroll(e: AccessibilityEvent) {
        if (on) app?.scrolled(e.packageName?.toString())
    }

    fun onScreen(screenOn: Boolean) {
        if (!screenOn) {
            panel.close()
            app?.doubt()
        }
        refresh()
    }

    /** Shows or hides the blur. Returns why it can't be shown when it should be. */
    fun refresh(): String? {
        if (Build.VERSION.SDK_INT < 31) return null
        if (!on) {
            stop()
            return null
        }
        val locked = service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (!(panel.open || testing) || locked) {
            hide()
            return null
        }
        val engine = NativeBlur.engine(service)
        val screen = service.resources.displayMetrics
        val picture = (testPicture ?: app?.picture)
            // Taken before the phone was turned: no use.
            ?.takeIf { (it.width > it.height) == (screen.widthPixels > screen.heightPixels) }
        val problem = when {
            !NativeBlur.allowed(service) -> tr(R.string.blur_last_no_permission)
            engine == NativeBlur.Engine.PICTURE && picture == null -> tr(R.string.blur_last_no_picture)
            else -> try {
                show(engine, picture)
                null
            } catch (e: Exception) {
                CoreLog.error(service, "native blur " + engine, e)
                tr(R.string.blur_last_failed, (e.cause ?: e).toString().take(120))
            }
        }
        if (problem != null) {
            AodLog.log(service, "blur: not shown, " + problem)
            if (!testing) report(problem)
            hide()
        }
        return problem
    }

    private fun report(what: String) {
        NativeBlur.last = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date()) + " · " + what
    }

    @RequiresApi(31)
    private fun show(engine: NativeBlur.Engine, picture: Bitmap?) {
        val radius = NativeBlur.radiusPx(prefs.getInt(Prefs.BLUR_STRENGTH, NativeBlur.STRENGTH), dp)
        val opacity = NativeBlur.opacity(prefs.getInt(Prefs.BLUR_TRANSPARENCY, NativeBlur.TRANSPARENCY))
        val d = dialog ?: make().also { dialog = it }
        val w = d.window!!
        // The sharp app shows through by as much as the window is see-through.
        w.attributes = w.attributes.apply { alpha = opacity }
        val live = engine == NativeBlur.Engine.ANDROID
        w.setBackgroundBlurRadius(if (live) radius else 0)
        pane!!.apply {
            setImageBitmap(if (live) null else picture)
            foreground = ColorDrawable(Color.argb(prefs.getInt(Prefs.BLUR_TINT, NativeBlur.TINT).coerceIn(0, 100) * 255 / 100, 0, 0, 0))
            val glow = ColorMatrixColorFilter(NativeBlur.glow(prefs.getInt(Prefs.BLUR_GLOW, NativeBlur.GLOW)))
            setRenderEffect(
                if (live) null
                else RenderEffect.createColorFilterEffect(glow, RenderEffect.createBlurEffect(radius.toFloat(), radius.toFloat(), Shader.TileMode.CLAMP)),
            )
        }
        if (!shown) {
            d.show()
            shown = true
            AodLog.log(service, "blur: shown with " + engine)
            if (!testing) report(tr(if (live) R.string.blur_last_android else R.string.blur_last_picture))
            handler.postDelayed(giveUp, LIMIT_MS)
        }
    }

    @RequiresApi(31)
    private fun make(): Dialog {
        // Not the service as context: its windows all land in the accessibility layer, which is
        // above the panels, and this one has to be below them.
        val d = Dialog(service.applicationContext, android.R.style.Theme_Translucent_NoTitleBar)
        val v = ImageView(d.context).apply { scaleType = ImageView.ScaleType.FIT_XY }
        pane = v
        d.setContentView(v, ViewGroup.LayoutParams(-1, -1))
        d.window!!.apply {
            setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    // RenderEffect does nothing without it.
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            )
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDecorFitsSystemWindows(false)
            // A plain fade, in and out.
            setWindowAnimations(android.R.style.Animation_Toast)
            setLayout(-1, -1)
            attributes = attributes.apply {
                title = "BetterUI blur"
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
            }
        }
        return d
    }

    private fun hide() {
        handler.removeCallbacks(giveUp)
        if (!shown) return
        shown = false
        dialog?.hide()
        pane?.setImageDrawable(null)
        NativeBlur.onChanged?.invoke()
    }

    fun stop() {
        testing = false
        testPicture = null
        app?.clear()
        handler.removeCallbacks(endTest)
        hide()
        panel.close()
        dialog?.let { runCatching { it.dismiss() } }
        dialog = null
        pane = null
    }

    private companion object {
        const val LIMIT_MS = 30_000L
        const val TEST_MS = 4_000L
    }
}
