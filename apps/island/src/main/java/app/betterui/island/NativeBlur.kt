/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.annotation.SuppressLint
import android.app.Dialog
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.annotation.RequiresApi
import java.util.function.Consumer

/**
 * Native blur (beta): the phone's own blur over the whole screen, live.
 *
 * RenderEffect only blurs what an app draws itself, never the apps underneath, so this asks the
 * system compositor instead, through one empty window that lets every touch through. One UI leaves
 * Android's window blur off, but has its own; [Engine] picks what the phone offers.
 */
object NativeBlur {
    enum class Engine { ANDROID, SAMSUNG, NONE }

    const val STRENGTH = 30
    const val TRANSPARENCY = 50
    /** Never fully solid or fully gone, so the switch always shows what it does. */
    const val TRANSPARENCY_MAX = 90
    private const val RADIUS_DP = 40f

    /** Window blur came with Android 12; below it the setting isn't shown. */
    val possible get() = Build.VERSION.SDK_INT >= 31

    /** Set when the phone refused the blur, for the settings page. */
    @Volatile var failed = false

    /** The settings page, told when the blur was turned off from outside it. */
    var onStopped: (() -> Unit)? = null

    fun engine(context: Context): Engine = when {
        !possible || failed -> Engine.NONE
        context.getSystemService(WindowManager::class.java).isCrossWindowBlurEnabled -> Engine.ANDROID
        SamsungBlur.available -> Engine.SAMSUNG
        else -> Engine.NONE
    }

    fun radiusPx(strength: Int, density: Float) =
        (strength.coerceIn(0, 100) / 100f * RADIUS_DP * density).toInt().coerceAtLeast(1)

    fun opacity(transparency: Int) = 1f - transparency.coerceIn(0, TRANSPARENCY_MAX) / 100f

    /** The off slider and the volume buttons. Works whatever the screen looks like. */
    fun turnOff(context: Context) {
        Prefs.get(context).edit().putBoolean(Prefs.BLUR_ON, false).apply()
        // Now, not after the settings debounce.
        IslandAccessibilityService.instance?.blur?.refresh()
        android.widget.Toast.makeText(context, tr(R.string.blur_is_off), android.widget.Toast.LENGTH_SHORT).show()
        onStopped?.invoke()
    }
}

/** Both volume buttons held down together. The keys still do their normal job. */
class BothVolumeKeys {
    private var up = false
    private var down = false

    /** True once, when the second of the two goes down. */
    fun on(code: Int, action: Int): Boolean {
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        val both = up && down
        val pressed = action == KeyEvent.ACTION_DOWN
        if (code == KeyEvent.KEYCODE_VOLUME_UP) up = pressed else down = pressed
        return !both && up && down
    }

    fun reset() {
        up = false
        down = false
    }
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
 * Keeps the blur window. It exists only while the setting is on, is hidden with the screen off and
 * on the lock screen (so a PIN can always be typed), and sits under the island's own windows.
 */
class NativeBlurOverlay(private val service: IslandAccessibilityService) {
    private val prefs = Prefs.get(service)
    private val wm = service.getSystemService(WindowManager::class.java)
    private val dp = service.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private var dialog: Dialog? = null
    private var pane: View? = null
    private var off: OffSlider? = null
    private var shown = false
    private var screenOn = service.getSystemService(PowerManager::class.java).isInteractive
    private val keys = BothVolumeKeys()
    private var watching = false
    // Battery saver and the like switch Android's blur off and on.
    private val systemBlur: Consumer<Boolean>? = if (NativeBlur.possible) Consumer { refresh() } else null
    private val hideOff = Runnable { removeOff() }

    fun refresh() {
        if (Build.VERSION.SDK_INT < 31) return
        if (!Prefs.master(prefs) || !prefs.getBoolean(Prefs.BLUR_ON, false)) {
            stop()
            return
        }
        if (!watching) {
            watching = true
            wm.addCrossWindowBlurEnabledListener(systemBlur!!)
            service.watchKeys(true)
        }
        val engine = NativeBlur.engine(service)
        val locked = service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (engine == NativeBlur.Engine.NONE || !screenOn || locked) {
            hide()
            return
        }
        try {
            show(engine)
        } catch (e: Exception) {
            // Reflection on a phone maker's own API: anything can be missing.
            NativeBlur.failed = true
            CoreLog.error(service, "native blur " + engine, e)
            hide()
            NativeBlur.onStopped?.invoke()
        }
    }

    @RequiresApi(31)
    private fun show(engine: NativeBlur.Engine) {
        val radius = NativeBlur.radiusPx(prefs.getInt(Prefs.BLUR_STRENGTH, NativeBlur.STRENGTH), dp)
        val opacity = NativeBlur.opacity(prefs.getInt(Prefs.BLUR_TRANSPARENCY, NativeBlur.TRANSPARENCY))
        val fresh = dialog == null
        val d = dialog ?: make().also { dialog = it }
        val w = d.window!!
        // The compositor fades the blur with the window's alpha, so the sharp screen shows through.
        w.attributes = w.attributes.apply { alpha = opacity }
        w.setBackgroundBlurRadius(if (engine == NativeBlur.Engine.ANDROID) radius else 0)
        if (!shown) d.show()
        if (engine == NativeBlur.Engine.SAMSUNG) {
            // One UI may ignore that alpha, so the slider also softens the blur itself.
            SamsungBlur.apply(pane!!, (radius * opacity).toInt().coerceAtLeast(1))
        }
        if (fresh) service.raiseWindows()
        if (!shown) {
            shown = true
            showOff()
        }
    }

    @RequiresApi(31)
    private fun make(): Dialog {
        val d = Dialog(service, android.R.style.Theme_Translucent_NoTitleBar)
        val v = View(service)
        pane = v
        d.setContentView(v, ViewGroup.LayoutParams(-1, -1))
        d.window!!.apply {
            setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            )
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDecorFitsSystemWindows(false)
            setWindowAnimations(0)
            setLayout(-1, -1)
            attributes = attributes.apply {
                title = "BetterUI blur"
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
            }
        }
        return d
    }

    fun onScreen(on: Boolean) {
        screenOn = on
        keys.reset()
        refresh()
    }

    /** Never swallows a key, so the volume buttons keep working. */
    fun onKey(e: KeyEvent) {
        if (dialog != null && keys.on(e.keyCode, e.action)) {
            handler.post { NativeBlur.turnOff(service) }
        }
    }

    /** The slider comes with the blur every time it appears, sharp and on top, for a while. */
    private fun showOff() {
        removeOff()
        val v = OffSlider(service, held = { held ->
            handler.removeCallbacks(hideOff)
            if (!held) handler.postDelayed(hideOff, OFF_MS)
        }) { NativeBlur.turnOff(service) }
        val lp = WindowManager.LayoutParams(
            (264 * dp).toInt(), (60 * dp).toInt(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (72 * dp).toInt()
        }
        wm.addView(v, lp)
        off = v
        handler.postDelayed(hideOff, OFF_MS)
    }

    private fun removeOff() {
        handler.removeCallbacks(hideOff)
        off?.let { runCatching { wm.removeViewImmediate(it) } }
        off = null
    }

    private fun hide() {
        removeOff()
        shown = false
        dialog?.hide()
    }

    fun stop() {
        removeOff()
        shown = false
        dialog?.let { runCatching { it.dismiss() } }
        dialog = null
        pane = null
        keys.reset()
        if (watching && Build.VERSION.SDK_INT >= 31) {
            watching = false
            runCatching { wm.removeCrossWindowBlurEnabledListener(systemBlur!!) }
            service.watchKeys(false)
        }
    }

    private companion object {
        const val OFF_MS = 15_000L
    }
}

/** "Slide to turn blur off": a knob to pull across, so a stray tap does nothing. */
@SuppressLint("ViewConstructor")
class OffSlider(context: Context, private val held: (Boolean) -> Unit, private val onOff: () -> Unit) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 15f * dp
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private var pos = 0f
    private var grab = 0f
    private var dragging = false
    private var done = false
    private val travel get() = (width - height).toFloat().coerceAtLeast(1f)

    init {
        contentDescription = tr(R.string.blur_turn_off)
        isClickable = true
    }

    /** Screen readers can't pull a knob; their double tap ends up here. */
    override fun performClick(): Boolean {
        super.performClick()
        finish()
        return true
    }

    private fun finish() {
        if (done) return
        done = true
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        // Not from inside this view's own touch handling: it removes the window.
        post(onOff)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                held(true)
                dragging = e.x < pos * travel + height * 1.3f
                grab = e.x - pos * travel
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                pos = ((e.x - grab) / travel).coerceIn(0f, 1f)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                held(false)
                if (dragging && e.actionMasked == MotionEvent.ACTION_UP && pos > 0.8f) {
                    finish()
                } else {
                    pos = 0f
                    invalidate()
                }
                dragging = false
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        paint.color = 0xF2151519.toInt()
        canvas.drawRoundRect(0f, 0f, width.toFloat(), h, h / 2f, h / 2f, paint)
        label.alpha = (255 * (1f - pos)).toInt()
        canvas.drawText(tr(R.string.blur_slide_off), (width + h) / 2f - 6f * dp, h / 2f - (label.ascent() + label.descent()) / 2f, label)
        paint.color = Color.WHITE
        val cx = h / 2f + pos * travel
        canvas.drawCircle(cx, h / 2f, h / 2f - 6f * dp, paint)
        paint.color = 0xFF151519.toInt()
        paint.strokeWidth = 2.5f * dp
        paint.strokeCap = Paint.Cap.ROUND
        val a = 6f * dp
        canvas.drawLine(cx - a / 2f, h / 2f - a, cx + a / 2f, h / 2f, paint)
        canvas.drawLine(cx + a / 2f, h / 2f, cx - a / 2f, h / 2f + a, paint)
    }
}
