/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.dynamicanimation.animation.DynamicAnimation
import kotlin.math.hypot

/** The one-handed trackpad's settings: its size (dp), speed, and where on the edge it is called. */
object Trackpad {
    const val BOTH = "both"
    const val LEFT = "left"
    const val RIGHT = "right"

    const val MIN_WIDTH = 130
    const val MIN_HEIGHT = 110
    /** How much of the edge listens. Android lets an app keep at most this much from its Back swipe. */
    const val ZONE = 200f
    const val ZONE_AT = 60
    const val INSET = 26
    const val Y = 600

    fun tablet(context: Context) = context.resources.configuration.smallestScreenWidthDp >= 600

    /** A phone gets a much smaller one. */
    fun defaultWidth(context: Context) = if (tablet(context)) 300 else 176
    fun defaultHeight(context: Context) = if (tablet(context)) 230 else 150

    fun width(context: Context, p: SharedPreferences) = p.getInt(Prefs.PAD_WIDTH, defaultWidth(context))
    fun height(context: Context, p: SharedPreferences) = p.getInt(Prefs.PAD_HEIGHT, defaultHeight(context))

    /** Room for a pad this size and no more, on the screen as it is held now. */
    fun maxWidth(screenDp: Int) = (screenDp - 2 * INSET).coerceIn(MIN_WIDTH, 640)
    fun maxHeight(screenDp: Int) = (screenDp * 6 / 10).coerceIn(MIN_HEIGHT, 520)

    fun allowed(context: Context): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(context, TrackpadService::class.java)
        return flat.split(':').any { ComponentName.unflattenFromString(it) == me }
    }
}

/**
 * The one-handed trackpad: a small pad at the edge of the screen that moves a pointer over all of it.
 *
 * A service of its own, apart from the island's, because playing touches is a permission of its own:
 * Android fixes it per service, asks for it on that service's screen, and passes every touch through
 * an extra step while such a service is on. Only people who want the trackpad should have that.
 *
 * It reads nothing: no window content, no text, no events.
 */
class TrackpadService : AccessibilityService() {
    private lateinit var wm: WindowManager
    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())
    private val dp get() = resources.displayMetrics.density
    private val screen = Rect()

    private var connected = false
    private val edges = ArrayList<EdgeView>()
    private var pad: PadView? = null
    private var cursor: CursorView? = null
    private var x = 0f
    private var y = 0f
    /** The way the pointer went since it grabbed something. */
    private var trail: Path? = null
    /** Which side of the screen the pad sits on. */
    private var left = false

    val isOpen get() = pad != null

    private val apply = Runnable { CoreLog.guard(this, "trackpad settings") { refresh() } }
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key.startsWith("pad_") || key == Prefs.MASTER || key == Prefs.APP_ACCENT) {
            if (key == Prefs.PAD_ZONE || key == Prefs.PAD_SIDE) showEdge = true
            handler.removeCallbacks(apply)
            handler.postDelayed(apply, 30L)
        }
    }
    private var showEdge = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = CoreLog.guard(this@TrackpadService, "trackpad screen") {
            if (i.action == Intent.ACTION_SCREEN_OFF) stop() else refresh()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        connected = true
        wm = getSystemService(WindowManager::class.java)
        prefs = Prefs.get(this)
        AppTheme.load(prefs)
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        registerReceiver(
            screenReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
        )
        CoreLog.guard(this, "trackpad start") { refresh() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        shutDown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutDown()
        super.onDestroy()
    }

    private fun shutDown() {
        if (!connected) return
        connected = false
        if (instance === this) instance = null
        handler.removeCallbacksAndMessages(null)
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        runCatching { unregisterReceiver(screenReceiver) }
        stop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!connected) return
        CoreLog.guard(this, "trackpad turn") {
            // Keep the pointer over the same part of the screen when that turns or unfolds.
            val fx = if (screen.width() > 0) x / screen.width() else 0.5f
            val fy = if (screen.height() > 0) y / screen.height() else 0.5f
            trail = null
            screen.set(wm.maximumWindowMetrics.bounds)
            x = fx * screen.width()
            y = fy * screen.height()
            refresh()
        }
    }

    /** Puts everything where the settings say, or takes it away. */
    fun refresh() {
        if (!connected) return
        val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (!Prefs.master(prefs) || !prefs.getBoolean(Prefs.PAD_ON, false) || locked) {
            stop()
            return
        }
        screen.set(wm.maximumWindowMetrics.bounds)
        placeEdges()
        pad?.let {
            place(it)
            it.invalidate()
            moveCursor(0f, 0f)
        }
    }

    private fun stop() {
        handler.removeCallbacks(backLater)
        handler.removeCallbacks(restore)
        swipes.expired()
        solid(true)
        for (e in edges) remove(e)
        edges.clear()
        pad?.let { remove(it) }
        pad = null
        cursor?.let { remove(it) }
        cursor = null
        trail = null
    }

    private fun remove(v: View) {
        runCatching { wm.removeViewImmediate(v) }
    }

    private fun params(w: Int, h: Int, touch: Boolean) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            (if (touch) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
        title = "BetterUI trackpad"
    }

    // ---- the edge ----------------------------------------------------------------------------

    private val swipes = EdgeSwipes(WAIT_MS)
    private val backLater = Runnable {
        // One swipe only: with swipe navigation this part of the edge still goes back.
        if (swipes.expired() && swipeNavigation()) performGlobalAction(GLOBAL_ACTION_BACK)
    }

    @SuppressLint("DiscouragedApi")
    private fun swipeNavigation(): Boolean = runCatching {
        val r = Resources.getSystem()
        r.getInteger(r.getIdentifier("config_navBarInteractionMode", "integer", "android")) >= 2
    }.getOrDefault(false)

    private fun placeEdges() {
        val side = prefs.getString(Prefs.PAD_SIDE, Trackpad.BOTH)
        val want = listOfNotNull(true.takeIf { side != Trackpad.RIGHT }, false.takeIf { side != Trackpad.LEFT })
        edges.removeAll { e -> (e.left !in want).also { if (it) remove(e) } }
        val h = (Trackpad.ZONE * dp).toInt().coerceAtMost(screen.height())
        val w = (EDGE * dp).toInt()
        for (l in want) {
            val e = edges.firstOrNull { it.left == l } ?: EdgeView(this, l, ::onEdge).also { edges += it }
            val lp = e.layoutParams as? WindowManager.LayoutParams ?: params(w, h, true)
            lp.width = w
            lp.height = h
            lp.x = if (l) 0 else screen.width() - w
            lp.y = (screen.height() - h) * prefs.getInt(Prefs.PAD_ZONE, Trackpad.ZONE_AT).coerceIn(0, 100) / 100
            show(e, lp)
            if (showEdge) e.flash()
        }
        showEdge = false
    }

    private fun show(v: View, lp: WindowManager.LayoutParams) {
        if (v.isAttachedToWindow) wm.updateViewLayout(v, lp) else if (v.parent == null) wm.addView(v, lp)
    }

    private fun onEdge(e: EdgeView, ev: MotionEvent) {
        val now = ev.eventTime
        val result = when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // The second swipe may end after the wait is over; it only has to start in time.
                handler.removeCallbacks(backLater)
                e.x0 = ev.rawX
                e.y0 = ev.rawY
                swipes.down(now)
                return
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val across = (ev.rawX - e.x0) / dp
                swipes.move(if (e.left) across else -across, (ev.rawY - e.y0) / dp)
                if (ev.actionMasked == MotionEvent.ACTION_MOVE) return
                swipes.up(now)
            }
            MotionEvent.ACTION_CANCEL -> swipes.cancel(now)
            else -> return
        }
        when (result) {
            EdgeSwipes.Result.FIRST -> {
                e.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                handler.postDelayed(backLater, WAIT_MS)
            }
            EdgeSwipes.Result.SECOND -> {
                e.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                if (isOpen) close() else open(e.left)
            }
            else -> {
                // A first swipe followed by something else was a Back after all.
                backLater.run()
                if (result == EdgeSwipes.Result.TAP) tapAt(e.x0, e.y0)
            }
        }
    }

    // ---- the pad -----------------------------------------------------------------------------

    fun open(onLeft: Boolean = prefs.getString(Prefs.PAD_SIDE, Trackpad.BOTH) == Trackpad.LEFT) {
        if (isOpen || !connected || edges.isEmpty()) return
        screen.set(wm.maximumWindowMetrics.bounds)
        left = onLeft
        x = screen.width() / 2f
        // Above the middle, clear of the pad on a phone.
        y = screen.height() * 0.35f
        val c = CursorView(this)
        val p = PadView(this, padOut)
        cursor = c
        pad = p
        try {
            val side = (CursorView.SIDE * dp).toInt()
            wm.addView(c, params(side, side, false).also { aim(it, side) })
            place(p)
        } catch (t: RuntimeException) {
            cursor = null
            pad = null
            remove(c)
            remove(p)
            throw t
        }
        p.appear()
    }

    fun close() {
        val p = pad ?: return
        pad = null
        trail = null
        cursor?.let { remove(it) }
        cursor = null
        // It must not hold the touches under it while it fades.
        (p.layoutParams as? WindowManager.LayoutParams)?.let {
            it.flags = it.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            runCatching { wm.updateViewLayout(p, it) }
        }
        p.disappear { remove(p) }
    }

    fun toggle() = if (isOpen) close() else open()

    private fun place(p: PadView) {
        val sw = (screen.width() / dp).toInt()
        val sh = (screen.height() / dp).toInt()
        val w = (Trackpad.width(this, prefs).coerceIn(Trackpad.MIN_WIDTH, Trackpad.maxWidth(sw)) * dp).toInt()
        val h = (Trackpad.height(this, prefs).coerceIn(Trackpad.MIN_HEIGHT, Trackpad.maxHeight(sh)) * dp).toInt()
        val lp = p.layoutParams as? WindowManager.LayoutParams ?: params(w, h, true)
        val inset = (prefs.getInt(Prefs.PAD_INSET, Trackpad.INSET) * dp).toInt().coerceIn(0, (screen.width() - w).coerceAtLeast(0))
        lp.width = w
        lp.height = h
        lp.x = if (left) inset else screen.width() - w - inset
        lp.y = ((screen.height() - h) * (prefs.getInt(Prefs.PAD_Y, Trackpad.Y) / 1000f)).toInt()
        p.left = left
        show(p, lp)
    }

    private val padOut = object : PadView.Out {
        private var bx = 0
        private var by = 0
        private var bw = 0
        private var bh = 0

        override fun closed() = close()

        override fun frame(what: PadView.Frame, dx: Float, dy: Float) {
            val p = pad ?: return
            val lp = p.layoutParams as WindowManager.LayoutParams
            when (what) {
                PadView.Frame.START -> {
                    bx = lp.x
                    by = lp.y
                    bw = lp.width
                    bh = lp.height
                }
                PadView.Frame.MOVE -> {
                    lp.x = (bx + dx).toInt().coerceIn(0, (screen.width() - lp.width).coerceAtLeast(0))
                    lp.y = (by + dy).toInt().coerceIn(0, (screen.height() - lp.height).coerceAtLeast(0))
                    wm.updateViewLayout(p, lp)
                }
                PadView.Frame.SIZE -> {
                    // The corner towards the middle is pulled; the side at the screen's edge stays.
                    val maxW = minOf(Trackpad.maxWidth((screen.width() / dp).toInt()) * dp, (if (left) screen.width() - bx else bx + bw).toFloat())
                    val maxH = minOf(Trackpad.maxHeight((screen.height() / dp).toInt()) * dp, (screen.height() - by).toFloat())
                    val minW = Trackpad.MIN_WIDTH * dp
                    val minH = Trackpad.MIN_HEIGHT * dp
                    lp.width = (bw + if (left) dx else -dx).coerceIn(minW, maxOf(minW, maxW)).toInt()
                    lp.height = (bh + dy).coerceIn(minH, maxOf(minH, maxH)).toInt()
                    lp.x = if (left) bx else bx + bw - lp.width
                    wm.updateViewLayout(p, lp)
                }
                PadView.Frame.END -> {
                    // Past the middle it belongs to the other side, and its buttons swap over.
                    left = lp.x + lp.width / 2 < screen.width() / 2
                    val free = (screen.height() - lp.height).coerceAtLeast(1)
                    prefs.edit()
                        .putInt(Prefs.PAD_INSET, ((if (left) lp.x else screen.width() - lp.x - lp.width) / dp).toInt())
                        .putInt(Prefs.PAD_Y, (lp.y * 1000 / free).coerceIn(0, 1000))
                        .apply {
                            // Only a size the finger chose, or a pad that was merely moved would lose its default.
                            if (lp.width != bw || lp.height != bh) {
                                putInt(Prefs.PAD_WIDTH, Math.round(lp.width / dp))
                                putInt(Prefs.PAD_HEIGHT, Math.round(lp.height / dp))
                            }
                        }
                        .apply()
                }
            }
        }

        override fun pointer(dx: Float, dy: Float, seconds: Float) {
            // The whole pad is about half the screen, whatever the size of either; a flick goes further.
            val surface = (pad?.surfaceWidth ?: return).coerceAtLeast(1f)
            val speed = hypot(dx, dy) / seconds
            val gain = (screen.width() / surface * 0.5f).coerceIn(0.8f, 4f) *
                Prefs.speed(prefs, Prefs.PAD_SPEED) * (1f + (speed / 900f).coerceAtMost(1f) * 1.2f)
            moveCursor(dx * dp * gain, dy * dp * gain)
            trail?.lineTo(x, y)
        }

        override fun tap() {
            cursor?.press()
            tapAt(x, y)
        }

        override fun grabbed() {
            pad?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            cursor?.hold(true)
            trail = Path().apply { moveTo(x, y) }
        }

        override fun longPress() {
            cursor?.hold(false)
            trail = null
            play(point(x, y), HOLD)
        }

        override fun drop(ms: Long) {
            cursor?.hold(false)
            val way = trail ?: return
            trail = null
            // Hold where it was grabbed, then go the same way at the same pace.
            val start = floatArrayOf(0f, 0f)
            android.graphics.PathMeasure(way, false).let { if (it.length < 1f) return longPress() else it.getPosTan(0f, start, null) }
            play(point(start[0], start[1]), HOLD, way, ms.coerceIn(200L, 4000L))
        }

        override fun scroll(dx: Float, dy: Float, ms: Long) {
            cursor?.press()
            // Pages move with the finger, as they do under one, only further.
            val m = 40f * dp
            val sx = x.coerceIn(m, screen.width() - m)
            val sy = y.coerceIn(m, screen.height() - m)
            val k = SCROLL * dp
            val ex = (sx + dx * k).coerceIn(m, screen.width() - m)
            val ey = (sy + dy * k).coerceIn(m, screen.height() - m)
            if (hypot(ex - sx, ey - sy) < 1f) return
            play(Path().apply { moveTo(sx, sy); lineTo(ex, ey) }, ms.coerceIn(90L, 600L))
        }

        override fun cancelled() {
            cursor?.hold(false)
            trail = null
        }
    }

    private fun aim(lp: WindowManager.LayoutParams, side: Int) {
        lp.x = (x - side / 2f).toInt()
        lp.y = (y - side / 2f).toInt()
    }

    private fun moveCursor(dx: Float, dy: Float) {
        x = (x + dx).coerceIn(1f, screen.width() - 2f)
        y = (y + dy).coerceIn(1f, screen.height() - 2f)
        val c = cursor ?: return
        val lp = c.layoutParams as? WindowManager.LayoutParams ?: return
        aim(lp, lp.width)
        wm.updateViewLayout(c, lp)
    }

    // ---- playing touches ---------------------------------------------------------------------

    private fun point(x: Float, y: Float) = Path().apply { moveTo(x, y) }

    private fun tapAt(x: Float, y: Float) = play(point(x, y), TAP_MS)

    /** Plays [path] as one finger; with [then], the finger stays down and goes on along that. */
    private fun play(path: Path, ms: Long, then: Path? = null, thenMs: Long = 0L) {
        val stroke = GestureDescription.StrokeDescription(path, 0L, ms, then != null)
        val start = floatArrayOf(0f, 0f)
        val m = android.graphics.PathMeasure(path, false)
        if (m.length > 0f) m.getPosTan(0f, start, null) else {
            // A single point has no length to measure; any line on from it starts there.
            val line = Path(path).apply { rLineTo(1f, 0f) }
            android.graphics.PathMeasure(line, false).getPosTan(0f, start, null)
        }
        // Where the finger lands decides who gets it. Under one of our own windows, that one steps
        // aside for a moment, so what is beneath the pad can be reached too.
        val covered = (edges + listOfNotNull(pad)).any { v ->
            val lp = v.layoutParams as? WindowManager.LayoutParams ?: return@any false
            start[0] >= lp.x && start[0] < lp.x + lp.width && start[1] >= lp.y && start[1] < lp.y + lp.height
        }
        val go = Runnable {
            CoreLog.guard(this, "trackpad touch") {
                val sent = dispatch(stroke) { done ->
                    if (then == null || !done) solid(true) else {
                        val rest = stroke.continueStroke(then, 0L, thenMs, false)
                        if (!dispatch(rest) { solid(true) }) solid(true)
                    }
                }
                if (!sent) solid(true)
            }
        }
        if (!covered) go.run() else {
            solid(false)
            handler.postDelayed(go, ASIDE_MS)
            // Whatever happens to the gesture, the pad takes touches again.
            handler.removeCallbacks(restore)
            handler.postDelayed(restore, ASIDE_MS + ms + thenMs + 400L)
        }
    }

    private fun dispatch(s: GestureDescription.StrokeDescription, end: (Boolean) -> Unit): Boolean =
        dispatchGesture(
            GestureDescription.Builder().addStroke(s).build(),
            object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) = CoreLog.guard(this@TrackpadService, "trackpad touch") { end(true) }
                override fun onCancelled(g: GestureDescription?) = CoreLog.guard(this@TrackpadService, "trackpad touch") { end(false) }
            },
            handler,
        )

    private var aside = false
    private val restore = Runnable { solid(true) }

    /** Whether the pad and the edges take touches. */
    private fun solid(on: Boolean) {
        if (aside == !on) return
        aside = !on
        for (v in edges + listOfNotNull(pad)) {
            val lp = v.layoutParams as? WindowManager.LayoutParams ?: continue
            val f = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            lp.flags = if (on) lp.flags and f.inv() else lp.flags or f
            runCatching { wm.updateViewLayout(v, lp) }
        }
    }

    companion object {
        /** Set while the service runs, for the settings page. */
        var instance: TrackpadService? = null
            private set

        private const val WAIT_MS = 500L
        private const val EDGE = 16f
        private const val TAP_MS = 50L
        /** Three frames, for the window manager to hear that a window lets touches through. */
        private const val ASIDE_MS = 50L
        private const val SCROLL = 3.2f
        private val HOLD get() = ViewConfiguration.getLongPressTimeout() + 200L
    }
}

/** The strip at the edge that waits for the two swipes. Nothing to see, except right after it is moved. */
@SuppressLint("ViewConstructor")
class EdgeView(context: Context, val left: Boolean, private val onTouch: (EdgeView, MotionEvent) -> Unit) : View(context) {
    var x0 = 0f
    var y0 = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lit = false
    private val dim = Runnable {
        lit = false
        invalidate()
    }

    fun flash() {
        lit = true
        invalidate()
        removeCallbacks(dim)
        postDelayed(dim, 1200L)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // Keeps the system's own Back swipe off this strip; one swipe here still goes back.
        systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        CoreLog.guard(context, "trackpad edge") { onTouch(this, event) }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        if (!lit) return
        paint.color = AppTheme.accent.color
        paint.alpha = 170
        val w = width * 0.5f
        val x = if (left) 0f else width - w
        canvas.drawRoundRect(x, 0f, x + w, height.toFloat(), w / 2f, w / 2f, paint)
    }
}

/**
 * The pad: a bar on top to move it by, with a close button; the surface; a strip along the side
 * nearest the edge that scrolls; and a corner towards the middle to resize it by.
 */
@SuppressLint("ViewConstructor")
class PadView(context: Context, private val out: Out) : View(context) {
    enum class Frame { START, MOVE, SIZE, END }

    interface Out : PadTouch.Out {
        fun closed()
        /** The bar or the corner is being dragged; [dx] and [dy] in pixels since [Frame.START]. */
        fun frame(what: Frame, dx: Float, dy: Float)
    }

    private enum class Part { CLOSE, BAR, CORNER, SCROLL, SURFACE }

    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val path = Path()
    private val touch = PadTouch(out)
    private var part: Part? = null
    private var x0 = 0f
    private var y0 = 0f

    /** On the left half of the screen: the scroll strip and the close button go to the left. */
    var left = false
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    val surfaceWidth get() = width - STRIP * dp

    private val hold = Runnable { touch.held() }

    init { contentDescription = tr(R.string.trackpad) }

    fun appear() {
        alpha = 0f
        scaleX = 0.92f
        scaleY = 0.92f
        Motion.spring(this, DynamicAnimation.ALPHA, 1f, 0.25f)
        Motion.spring(this, DynamicAnimation.SCALE_X, 1f, 0.35f)
        Motion.spring(this, DynamicAnimation.SCALE_Y, 1f, 0.35f)
    }

    fun disappear(end: () -> Unit) = Motion.spring(this, DynamicAnimation.ALPHA, 0f, 0.2f, onEnd = end)

    private fun partAt(x: Float, y: Float): Part {
        val fromEdge = if (left) x else width - x
        val fromMiddle = width - fromEdge
        return when {
            y < BAR * dp -> if (fromEdge < CLOSE * dp) Part.CLOSE else Part.BAR
            fromMiddle < CORNER * dp && height - y < CORNER * dp -> Part.CORNER
            fromEdge < STRIP * dp -> Part.SCROLL
            else -> Part.SURFACE
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        CoreLog.guard(context, "trackpad pad") { handle(event) }
        return true
    }

    private fun handle(e: MotionEvent) {
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            part = partAt(e.x, e.y)
            x0 = e.rawX
            y0 = e.rawY
            invalidate()
        }
        when (part) {
            Part.CLOSE -> when (action) {
                MotionEvent.ACTION_UP -> if (partAt(e.x, e.y) == Part.CLOSE) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    out.closed()
                }
            }
            Part.BAR, Part.CORNER -> {
                val dx = e.rawX - x0
                val dy = e.rawY - y0
                when (action) {
                    MotionEvent.ACTION_DOWN -> out.frame(Frame.START, 0f, 0f)
                    MotionEvent.ACTION_MOVE -> out.frame(if (part == Part.BAR) Frame.MOVE else Frame.SIZE, dx, dy)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> out.frame(Frame.END, dx, dy)
                }
            }
            Part.SCROLL, Part.SURFACE -> pointer(e, action)
            null -> {}
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            part = null
            invalidate()
        }
    }

    private fun pointer(e: MotionEvent, action: Int) {
        val now = e.eventTime
        val x = e.x / dp
        val y = e.y / dp
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                touch.down(x, y, now, scroll = part == Part.SCROLL)
                postDelayed(hold, PadTouch.HOLD_MS)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(hold)
                touch.second(x, y, now)
            }
            MotionEvent.ACTION_MOVE -> {
                // Every point the screen saw, so a drag keeps its curve.
                for (i in 0 until e.historySize) touch.move(e.getHistoricalX(i) / dp, e.getHistoricalY(i) / dp, e.getHistoricalEventTime(i))
                touch.move(x, y, now)
            }
            MotionEvent.ACTION_POINTER_UP -> touch.oneLeft(now)
            MotionEvent.ACTION_UP -> {
                removeCallbacks(hold)
                touch.up(now)
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                touch.cancel()
            }
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hold)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = 24f * dp
        paint.style = Paint.Style.FILL
        paint.color = 0xEB1B1B1F.toInt()
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp
        paint.color = 0x38FFFFFF
        rect.inset(dp / 2f, dp / 2f)
        canvas.drawRoundRect(rect, r, r, paint)

        // The surface, a shade lighter, so it is clear where the pointer listens.
        val gap = 6f * dp
        val strip = STRIP * dp
        val top = BAR * dp
        paint.style = Paint.Style.FILL
        paint.color = if (part == Part.SURFACE) 0x24FFFFFF else 0x14FFFFFF
        rect.set(if (left) strip else gap, top, if (left) w - gap else w - strip, h - gap)
        canvas.drawRoundRect(rect, 18f * dp, 18f * dp, paint)

        // The bar's handle.
        paint.color = if (part == Part.BAR) AppTheme.accent.color else 0x66FFFFFF
        rect.set(w / 2f - 16f * dp, top / 2f - 2f * dp, w / 2f + 16f * dp, top / 2f + 2f * dp)
        canvas.drawRoundRect(rect, 2f * dp, 2f * dp, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = 2f * dp

        // Close.
        paint.color = if (part == Part.CLOSE) AppTheme.accent.color else 0xB3FFFFFF.toInt()
        val cx = if (left) 21f * dp else w - 21f * dp
        val cy = top / 2f + 2f * dp
        val a = 5f * dp
        canvas.drawLine(cx - a, cy - a, cx + a, cy + a, paint)
        canvas.drawLine(cx - a, cy + a, cx + a, cy - a, paint)

        // Scroll: an arrow each way with a line between them.
        paint.color = if (part == Part.SCROLL) AppTheme.accent.color else 0x80FFFFFF.toInt()
        val sx = if (left) strip / 2f else w - strip / 2f
        val y1 = top + 14f * dp
        val y2 = h - gap - 14f * dp
        canvas.drawLine(sx, y1 + 10f * dp, sx, y2 - 10f * dp, paint)
        path.rewind()
        path.moveTo(sx - 5f * dp, y1 + 5f * dp)
        path.lineTo(sx, y1)
        path.lineTo(sx + 5f * dp, y1 + 5f * dp)
        path.moveTo(sx - 5f * dp, y2 - 5f * dp)
        path.lineTo(sx, y2)
        path.lineTo(sx + 5f * dp, y2 - 5f * dp)
        canvas.drawPath(path, paint)

        // The corner to pull.
        paint.color = if (part == Part.CORNER) AppTheme.accent.color else 0x99FFFFFF.toInt()
        val s = if (left) 1f else -1f
        val gx = (if (left) w else 0f) - s * 14f * dp
        val gy = h - 14f * dp
        for (i in 1..2) canvas.drawLine(gx - s * 7f * i * dp, gy, gx, gy - 7f * i * dp, paint)
    }

    private companion object {
        const val BAR = 32f
        const val CLOSE = 44f
        const val STRIP = 34f
        const val CORNER = 38f
    }
}

/** The pointer. Its tip is the middle of the view; a ring shows a press, and stays for a hold. */
class CursorView(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arrow = Path().apply {
        moveTo(0f, 0f)
        lineTo(0f, 19f)
        lineTo(4.6f, 14.8f)
        lineTo(7.6f, 21.6f)
        lineTo(10.8f, 20.2f)
        lineTo(7.8f, 13.6f)
        lineTo(14f, 13.4f)
        close()
    }
    private var held = false
    private var pressedAt = 0L

    fun press() {
        pressedAt = SystemClock.uptimeMillis()
        invalidate()
    }

    fun hold(on: Boolean) {
        if (held && !on) press()
        held = on
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(dp, dp)
        val t = (SystemClock.uptimeMillis() - pressedAt) / 280f
        if (held || t < 1f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f
            paint.color = AppTheme.accent.color
            paint.alpha = if (held) 255 else (255 * (1f - t)).toInt()
            canvas.drawCircle(0f, 0f, if (held) 14f else 8f + 16f * CoreUi.ease(t), paint)
            if (!held) postInvalidateOnAnimation()
        }
        // Dark round white, so it shows on any page.
        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = 3f
        paint.color = 0xD9000000.toInt()
        canvas.drawPath(arrow, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawPath(arrow, paint)
    }

    companion object {
        const val SIDE = 56f
    }
}
