/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.annotation.SuppressLint
import android.app.Dialog
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.RequiresApi

/**
 * Native blur (beta): the phone's own blur behind the notification panel and the control panel.
 *
 * Those panels belong to the phone, so nothing in them can be changed without root. What can be
 * blurred is the app behind them: an empty "display over other apps" window lies above every app
 * and below the panels, and is only there while one of them is open.
 *
 * RenderEffect only blurs what an app draws itself, so the system compositor does it. One UI
 * leaves Android's window blur off, but has its own; [Engine] picks what the phone offers.
 */
object NativeBlur {
    enum class Engine { ANDROID, SAMSUNG, NONE }

    const val STRENGTH = 70
    const val TRANSPARENCY = 20
    /** Android lets touches through to the app under a window like this only up to 80% opacity. */
    const val TRANSPARENCY_MIN = 20
    /** Never fully gone, so the switch always shows what it does. */
    const val TRANSPARENCY_MAX = 90
    private const val RADIUS_DP = 40f

    /** Window blur came with Android 12; below it the setting isn't shown. */
    val possible get() = Build.VERSION.SDK_INT >= 31

    /** Set when the phone refused the blur, for the settings page. */
    @Volatile var failed = false

    /** The settings page, told when there is something new to show. */
    var onChanged: (() -> Unit)? = null

    fun engine(context: Context): Engine = when {
        !possible || failed -> Engine.NONE
        context.getSystemService(WindowManager::class.java).isCrossWindowBlurEnabled -> Engine.ANDROID
        SamsungBlur.available -> Engine.SAMSUNG
        else -> Engine.NONE
    }

    fun radiusPx(strength: Int, density: Float) =
        (strength.coerceIn(0, 100) / 100f * RADIUS_DP * density).toInt().coerceAtLeast(1)

    fun opacity(transparency: Int) = 1f - transparency.coerceIn(TRANSPARENCY_MIN, TRANSPARENCY_MAX) / 100f

    fun allowed(context: Context) = android.provider.Settings.canDrawOverlays(context)

    /** What happened the last time a panel opened, for the settings page. */
    @Volatile var last: String? = null
}

/**
 * One UI's window blur (View.semSetBlurInfo). It isn't in the Android SDK, so everything is looked
 * up by name; newer One UI versions prefix some of the names with "hidden_".
 */
object SamsungBlur {
    private val builder: Class<*>? = runCatching { Class.forName("android.view.SemBlurInfo\$Builder") }.getOrNull()
    private val info: Class<*>? = runCatching { Class.forName("android.view.SemBlurInfo") }.getOrNull()
    private val setter = info?.let { find(View::class.java, "semSetBlurInfo", it) }

    val available get() = builder != null && setter != null

    private fun find(c: Class<*>, name: String, vararg args: Class<*>) =
        listOf(name, "hidden_$name").firstNotNullOfOrNull { n ->
            runCatching { c.getMethod(n, *args) }.getOrNull()
                ?: runCatching { c.getDeclaredMethod(n, *args).apply { isAccessible = true } }.getOrNull()
        }

    /** Blurs what is behind [view]'s window; throws when the phone won't. */
    fun apply(view: View, radius: Int) {
        val b = builder ?: throw IllegalStateException("no SemBlurInfo")
        val int = Int::class.javaPrimitiveType!!
        val mode = runCatching { info!!.getField("BLUR_MODE_WINDOW").getInt(null) }.getOrDefault(0)
        val made = b.getConstructor(int).newInstance(mode)
        val setRadius = find(b, "setRadius", int) ?: find(b, "setBlurRadius", int) ?: throw NoSuchMethodException("setRadius")
        setRadius.invoke(made, radius)
        find(b, "setBackgroundColor", int)?.invoke(made, Color.TRANSPARENT)
        val build = find(b, "build") ?: throw NoSuchMethodException("build")
        setter!!.invoke(view, build.invoke(made))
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
    private var pane: View? = null
    private var shown = false
    // If the event for the panel closing never comes, the blur still can't stay for long.
    private val giveUp = Runnable {
        AodLog.log(service, "blur: closed by the time limit")
        panel.close()
        refresh()
    }
    private val endTest = Runnable {
        testing = false
        refresh()
    }

    /** Shows the blur over whatever is on the screen for a moment, no panel needed. */
    fun test() {
        testing = true
        handler.removeCallbacks(endTest)
        handler.postDelayed(endTest, TEST_MS)
        refresh()
    }

    private val on get() = NativeBlur.possible && Prefs.master(prefs) && prefs.getBoolean(Prefs.BLUR_ON, false)

    fun onWindow(e: AccessibilityEvent) {
        if (!on) return
        val pkg = e.packageName?.toString()
        val text = e.text.joinToString(" ") { it ?: "" }
        val own = pkg == service.packageName && e.className != SetupActivity::class.java.name
        val changed = panel.on(pkg, text, own)
        if (pkg == PanelWatch.SYSTEM_UI) {
            AodLog.log(service, "blur: panel=" + panel.isPanel(pkg, text) + " " + e.className + " " + e.contentChangeTypes + " \"" + text.take(24) + "\"")
        }
        if (changed) {
            if (!panel.open) AodLog.log(service, "blur: closed by " + pkg)
            refresh()
        }
    }

    fun onScreen(screenOn: Boolean) {
        if (!screenOn) panel.close()
        refresh()
    }

    fun refresh() {
        if (Build.VERSION.SDK_INT < 31) return
        if (!on) {
            stop()
            return
        }
        val engine = NativeBlur.engine(service)
        val locked = service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val wanted = (panel.open || testing) && !locked
        if (!wanted || engine == NativeBlur.Engine.NONE || !NativeBlur.allowed(service)) {
            if (wanted && !testing) report(tr(if (engine == NativeBlur.Engine.NONE) R.string.blur_last_no_engine else R.string.blur_last_no_permission))
            hide()
            return
        }
        try {
            show(engine)
        } catch (e: Exception) {
            // Reflection on a phone maker's own API: anything can be missing.
            NativeBlur.failed = true
            CoreLog.error(service, "native blur " + engine, e)
            report(tr(R.string.blur_last_failed, (e.cause ?: e).toString().take(120)))
            hide()
            NativeBlur.onChanged?.invoke()
        }
    }

    private fun report(what: String) {
        NativeBlur.last = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date()) + " · " + what
    }

    @RequiresApi(31)
    private fun show(engine: NativeBlur.Engine) {
        val radius = NativeBlur.radiusPx(prefs.getInt(Prefs.BLUR_STRENGTH, NativeBlur.STRENGTH), dp)
        val opacity = NativeBlur.opacity(prefs.getInt(Prefs.BLUR_TRANSPARENCY, NativeBlur.TRANSPARENCY))
        val d = dialog ?: make().also { dialog = it }
        val w = d.window!!
        // The compositor fades the blur with the window's alpha, so the sharp app shows through.
        w.attributes = w.attributes.apply { alpha = opacity }
        w.setBackgroundBlurRadius(if (engine == NativeBlur.Engine.ANDROID) radius else 0)
        if (!shown) d.show()
        if (engine == NativeBlur.Engine.SAMSUNG) {
            // One UI may ignore that alpha, so the slider also softens the blur itself.
            val r = (radius * opacity / NativeBlur.opacity(0)).toInt().coerceAtLeast(1)
            val v = pane!!
            SamsungBlur.apply(v, r)
            // Again once the window has been laid out: before that, One UI may have nothing to
            // attach the blur to.
            v.post { if (shown) CoreLog.guard(service, "samsung blur") { SamsungBlur.apply(v, r); v.invalidate() } }
        }
        if (!shown) {
            shown = true
            AodLog.log(service, "blur: shown with " + engine)
            if (!testing) report(tr(if (engine == NativeBlur.Engine.SAMSUNG) R.string.blur_last_one_ui else R.string.blur_last_android))
            handler.postDelayed(giveUp, LIMIT_MS)
        }
    }

    @RequiresApi(31)
    private fun make(): Dialog {
        // Not the service as context: its windows all land in the accessibility layer, which is
        // above the panels, and this one has to be below them.
        val d = Dialog(service.applicationContext, android.R.style.Theme_Translucent_NoTitleBar)
        // One step from invisible: a view with nothing to draw is skipped, and its blur with it.
        val v = View(d.context).apply { setBackgroundColor(0x01000000) }
        pane = v
        d.setContentView(v, ViewGroup.LayoutParams(-1, -1))
        d.window!!.apply {
            setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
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
        NativeBlur.onChanged?.invoke()
    }

    fun stop() {
        testing = false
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
