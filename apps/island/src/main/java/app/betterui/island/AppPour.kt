/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Choreographer
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Going home from an app that has something in the island (the player, a running stopwatch): the
 * app itself pours into the pill. Rootless, so the phone's own close animation still runs; an
 * overlay covers it with two pictures, the app's and one of the home screen, and hands over to the
 * live home screen as the app lands.
 *
 * The pictures come from the accessibility screenshot API and stay in memory. The app's, only
 * taken of apps that can pour, goes when the screen turns off; the one of the home screen stays
 * until the next, or the first app left after an unlock could never pour.
 *
 * Whenever it doesn't run, the phone's own log (AOD page) has a "pour:" line with the reason.
 */
class AppPour(
    private val svc: AccessibilityService,
    private val params: () -> WindowManager.LayoutParams,
    /** What the island holds for a package ([PillLayer] id), or null. */
    private val ownedBy: (String) -> String?,
    private val pill: () -> PillLayer?,
    /** Whether anything at all is in the island. */
    private val busy: () -> Boolean,
    /** Pill style, island on, portrait. */
    private val ready: () -> Boolean,
) {
    private val prefs = Prefs.get(svc)
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private var front: String? = null
    private var frontIsHome = false
    private var app: Bitmap? = null
    private var appPkg: String? = null
    private var home: Home? = null
    /** Taps and swipes on the home screen since [home] was taken, and since it came up. */
    private var homeTouches = 0
    private var touchesHere = 0
    private var touchWatch: View? = null
    /** The app just left, in case it only posts its stopwatch once it is in the background. */
    private var left: String? = null
    private var leftAt = 0L
    private var view: PourView? = null
    private var pending = false
    private var askedAt = 0L
    /**
     * The newest picture, not trusted yet: one taken while an app opens or closes shows it half
     * way, and the window event that says so only comes afterwards.
     */
    private var fresh: (() -> Unit)? = null
    private val settle = Runnable {
        fresh?.invoke()
        fresh = null
    }
    /** The home screen: the [sharp] picture, a [soft] one, and a [tiny] one to compare. */
    private class Home(val sharp: Bitmap, val soft: Bitmap?, val tiny: Bitmap)
    private val worker = Executors.newSingleThreadExecutor()

    private val on get() = prefs.getBoolean(Prefs.ISLAND_POUR, true) && ready()

    /** Apps seen with something in the island: worth a picture before their event is up. */
    private fun known() = prefs.getStringSet(Prefs.ISLAND_POUR_APPS, null).orEmpty()

    /** [at]: when the window event happened (uptime). */
    fun seen(pkg: String, isHome: Boolean, at: Long) {
        if (pkg == front) return
        fresh = null
        handler.removeCallbacks(settle)
        touchesHere = 0
        val was = front
        val wasHome = frontIsHome
        front = pkg
        frontIsHome = isHome
        handler.removeCallbacks(shoot)
        if (!isHome) finish()
        if (!on) {
            drop()
            watchTouches(false)
            return
        }
        if (isHome && was != null && !wasHome) {
            left = was
            leftAt = at
            tryPour()
            if (left != null && (ownedBy(was) != null || was in known())) log("waiting for $was to show up in the island")
        }
        watchTouches(isHome || ownedBy(pkg) != null || pkg in known())
        handler.postDelayed(shoot, SETTLE_MS)
    }

    /**
     * A finger came down somewhere. Leaving an app starts with one, so a picture taken before it
     * is a good one, however new; and what is on the home screen may be about to change.
     */
    private fun touched() {
        fresh?.invoke()
        fresh = null
        handler.removeCallbacks(settle)
        if (!frontIsHome) return
        homeTouches++
        touchesHere++
        handler.removeCallbacks(shoot)
        handler.postDelayed(shoot, STILL_MS)
    }

    /** One see-through pixel that hears of touches elsewhere (that they happen, not where). */
    @SuppressLint("ClickableViewAccessibility")
    private fun watchTouches(want: Boolean) {
        val v = touchWatch
        if (want == (v != null)) return
        if (v != null) {
            touchWatch = null
            runCatching { wm.removeView(v) }
            return
        }
        val w = View(svc)
        w.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) touched()
            false
        }
        val p = params().apply {
            width = 1
            height = 1
            flags = (flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()) or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        }
        if (runCatching { wm.addView(w, p) }.isSuccess) touchWatch = w
    }

    private fun log(what: String) = AodLog.log(svc, "pour: $what")

    /** What the island holds changed. */
    fun ownersChanged() {
        val pkg = front ?: return
        if (!on) return
        if (frontIsHome) {
            tryPour()
            if (busy() && !handler.hasCallbacks(shoot)) handler.postDelayed(shoot, SETTLE_MS)
        } else if (ownedBy(pkg) != null) {
            if (pkg !in known()) prefs.edit().putStringSet(Prefs.ISLAND_POUR_APPS, known() + pkg).apply()
            watchTouches(true)
            if (!handler.hasCallbacks(shoot)) handler.post(shoot)
        }
    }

    private fun tryPour() {
        val pkg = left ?: return
        val late = SystemClock.uptimeMillis() - leftAt
        val id = ownedBy(pkg)
        if (late > LATE_MS) {
            left = null
            if (id != null) log("skipped $pkg, the news came $late ms late")
            return
        }
        if (id == null) return
        // Without both pictures the phone's own animation would show next to this one.
        val shot = app?.takeIf { appPkg == pkg && !it.isRecycled }
        val behind = home
        if (shot == null || behind == null) {
            left = null
            log("skipped $pkg, no picture of the ${if (shot == null) "app" else "home screen"} yet")
            return
        }
        left = null
        val target = pill() ?: return
        if (svc.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false) return
        finish()
        // One touch opened the app. After more, the picture may be of another page: only its colours, then.
        val clear = homeTouches < 2
        val v = PourView(svc, shot, if (clear) behind.sharp else behind.soft, target, late / 1000f) { finish() }
        if (runCatching { wm.addView(v, params()) }.isFailure) {
            log("the window was refused")
            return
        }
        log("$pkg, $late ms after it was left" + if (clear) "" else ", soft home screen")
        view = v
        target.expect(id)
        // Whatever happens to the frames, this window must not stay.
        handler.postDelayed(guard, GUARD_MS)
    }

    private val guard = Runnable { finish() }

    private fun finish() {
        val v = view ?: return
        view = null
        handler.removeCallbacks(guard)
        v.stop()
        pill()?.arrive()
        runCatching { wm.removeViewImmediate(v) }
    }

    /** Takes the picture of what is in front, and again every few seconds while it can change. */
    private val shoot: Runnable = object : Runnable {
        override fun run() {
            val pkg = front ?: return
            if (!on || svc.getSystemService(PowerManager::class.java)?.isInteractive != true) return
            // An app nobody expects anything from: no picture, and nothing to wake up for.
            if (!frontIsHome && ownedBy(pkg) == null && pkg !in known()) return
            if (view == null) take(pkg)
            // With nothing in the island, one picture of the home screen will do.
            if (!frontIsHome || busy()) handler.postDelayed(this, REFRESH_MS)
        }
    }

    private fun again(ms: Long) {
        handler.removeCallbacks(shoot)
        handler.postDelayed(shoot, ms)
    }

    private fun take(pkg: String) {
        // An answer that never came must not be the end of it.
        if (pending && SystemClock.uptimeMillis() - askedAt < 3_000L) return
        if (svc.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false) return
        // An open card would be in the picture.
        if (pill()?.isOpen == true) return
        pending = true
        askedAt = SystemClock.uptimeMillis()
        val home = frontIsHome
        val ok = runCatching {
            svc.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                worker,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val buf = result.hardwareBuffer
                        val shot = Bitmap.wrapHardwareBuffer(buf, result.colorSpace)
                        buf.close()
                        val page = if (home && shot != null) runCatching { read(shot) }.getOrNull() else null
                        handler.post {
                            pending = false
                            // Something else came up while it was taken: not a picture of [pkg].
                            if (shot == null || front != pkg || view != null) return@post
                            fresh = {
                                if (!home) {
                                    app = shot
                                    appPkg = pkg
                                } else if (page != null) keep(page)
                            }
                            handler.removeCallbacks(settle)
                            handler.postDelayed(settle, TRUST_MS)
                        }
                    }
                    override fun onFailure(errorCode: Int) {
                        handler.post {
                            pending = false
                            // Too soon after another one (the unlock effect takes them too).
                            if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) again(RETRY_MS)
                            else log("no picture of $pkg, error $errorCode")
                        }
                    }
                },
            )
        }.isSuccess
        if (!ok) pending = false
    }

    /**
     * A new picture of the home screen. One with a folder or the app drawer open is no use, since
     * those are gone on the way back; they cover or blur the dock, which all pages share.
     */
    private fun keep(new: Home) {
        val old = home
        if (touchesHere == 0 || old == null || sameDock(old.tiny, new.tiny)) home = new
        homeTouches = 0
    }

    private fun sameDock(a: Bitmap, b: Bitmap): Boolean {
        if (a.width != b.width || a.height != b.height) return false
        var sum = 0
        var n = 0
        for (y in a.height * 86 / 100 until a.height * 94 / 100) for (x in 0 until a.width) {
            val p = a.getPixel(x, y)
            val q = b.getPixel(x, y)
            sum += abs(Color.red(p) - Color.red(q)) + abs(Color.green(p) - Color.green(q)) + abs(Color.blue(p) - Color.blue(q))
            n += 3
        }
        return n == 0 || sum / n < 10
    }

    /**
     * With a small, soft copy for when the page may have changed since: a sharp picture of the
     * wrong one would give itself away.
     */
    private fun read(shot: Bitmap): Home? {
        var b = shot.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        // By halves, so every pixel counts.
        while (b.width > 24) b = Bitmap.createScaledBitmap(b, b.width / 2, (b.height / 2).coerceAtLeast(1), true)
        val tiny = b
        // Back up in small steps, or the few pixels left would show as squares.
        repeat(3) { b = Bitmap.createScaledBitmap(b, b.width * 2, b.height * 2, true) }
        return Home(shot, b, tiny)
    }

    private fun drop(homeToo: Boolean = true) {
        fresh = null
        handler.removeCallbacks(settle)
        app = null
        appPkg = null
        if (homeToo) home = null
    }

    fun screenOff() {
        handler.removeCallbacks(shoot)
        finish()
        drop(homeToo = false)
        watchTouches(false)
        left = null
    }

    /**
     * Unlocked, often straight back into the app from before: no window event says so, so [front]
     * is remembered, and it needs a new picture.
     */
    fun unlocked() {
        val pkg = front ?: return
        if (!on) return
        touchesHere = 0
        watchTouches(frontIsHome || ownedBy(pkg) != null || pkg in known())
        again(SETTLE_MS)
    }

    /** Also back from landscape (a full-screen video), where no pictures are taken. */
    fun rotated() {
        finish()
        drop(homeToo = false)
        again(SETTLE_MS)
    }

    fun stop() {
        screenOff()
        drop()
        handler.removeCallbacksAndMessages(null)
        worker.shutdown()
    }

    private companion object {
        /** The window has finished opening by then. */
        const val SETTLE_MS = 700L
        const val REFRESH_MS = 3_000L
        /** How late the news may come. After that the app would jump back up just to leave again. */
        const val LATE_MS = 400L
        /** After the last touch the home screen has come to rest. */
        const val STILL_MS = 600L
        const val RETRY_MS = 450L
        /** Longer than it takes to swipe an app away. */
        const val TRUST_MS = 600L
        const val GUARD_MS = 1_200L
    }
}

/** The app's picture on its way into the pill, over a picture of the home screen. */
@SuppressLint("ViewConstructor")
class PourView(
    context: Context,
    private val app: Bitmap,
    private val home: Bitmap?,
    private val pill: PillLayer,
    /** How long the phone's own animation has been running (s). */
    late: Float = 0f,
    private val onDone: () -> Unit,
) : View(context) {
    private val dp = resources.displayMetrics.density
    private val bmp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val to = RectF()
    private val card = RectF()
    private val shape = Path()
    private val island = Path()
    private val m = Matrix()
    private val skin = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        shader = BitmapShader(app, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }
    private val src = Rect()
    /** The top of the app's picture, with the status bar and our own island in it, is left out. */
    private val skip = run {
        pill.bounds(to)
        to.bottom + 6f * dp
    }
    private val dst = RectF()
    private val loc = IntArray(2)

    /** Late news: further along already, or the app would grow again first. */
    private var t = (late * 0.4f).coerceIn(0f, 0.12f)
    private val from = t
    private var last = 0L
    private var landed = false
    private var arrived = false
    private val tick: Choreographer.FrameCallback = Choreographer.FrameCallback { now ->
        val dt = if (last == 0L) 1f / 120f else ((now - last) / 1e9f).coerceIn(0f, 1f / 20f)
        last = now
        if (step(dt)) next()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Build.VERSION.SDK_INT >= 35) requestedFrameRate = REQUESTED_FRAME_RATE_CATEGORY_HIGH
        next()
    }

    private fun next() = Choreographer.getInstance().postFrameCallback(tick)

    fun stop() = Choreographer.getInstance().removeFrameCallback(tick)

    /** Advances by [dt] seconds; false once it is over. */
    fun step(dt: Float): Boolean {
        t += dt * pill.pace
        // The pill already shows what came in while the last of the app melts into it.
        if (!arrived && t >= LAND_S * 0.72f) {
            arrived = true
            pill.arrive()
        }
        if (t >= LAND_S) landed = true
        invalidate()
        if (t < LAND_S + FADE_S) return true
        onDone()
        return false
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        getLocationOnScreen(loc)
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
        pill.bounds(to)
        // The live island (its window is below this one) shows through its own outline.
        island.reset()
        pill.outline(island)
        canvas.clipOutPath(island)

        val gone = ((t - LAND_S + 0.06f) / FADE_S).coerceIn(0f, 1f)
        if (home != null && gone < 1f) {
            // Not over the status bar: the picture's clock may be old.
            bmp.alpha = (255 * (1f - gone) * CoreUi.seg(t, from, from + 0.05f)).toInt()
            val bar = to.bottom.coerceAtMost(h * 0.1f) + 2f * dp
            src.set(0, (bar / h * home.height).toInt(), home.width, home.height)
            dst.set(0f, bar, w, h)
            // It settles back into place, sharp, and lies exactly over the live one when it fades.
            val near = 1f - CoreUi.seg(t, from, LAND_S)
            val k = 1f + 0.05f * near * near
            canvas.save()
            canvas.clipRect(dst)
            canvas.scale(k, k, w / 2f, h / 2f)
            canvas.drawBitmap(home, src, dst, bmp)
            canvas.restore()
        }
        if (landed) return

        // The sides and the bottom don't move together: the bottom hurries up, so the tall window
        // goes square first, then melts around the pill (reference video, frame by frame).
        val p = (t / LAND_S).coerceIn(0f, 1f)
        val side = ease(p)
        // By now the finger and the phone's own animation have it part of the way already.
        val cw = lerp(w * START, to.width() * 0.8f, side)
        val cx = lerp(w / 2f, to.centerX(), side)
        val top = lerp(maxOf(h * 0.07f, to.centerY()), to.centerY(), ease(CoreUi.seg(p, 0f, 0.55f)))
        val bottom = lerp(h * 0.9f, to.bottom + 4f * dp, ease(CoreUi.seg(p, 0f, 0.95f)))
        // Never past the end of the picture, which is a little short without its top.
        val end = top + (app.height - skip) * cw / app.width
        card.set(cx - cw / 2f, top, cx + cw / 2f, bottom.coerceIn(top + 1f, maxOf(end, top + 1f)))
        val r = minOf(lerp(36f * dp, 48f * dp, CoreUi.seg(p, 0f, 0.4f)), card.width() / 2f, card.height() / 2f)
        shape.reset()
        shape.addRoundRect(card, r, r, Path.Direction.CW)

        // Sharp all the way (it used to go out of focus, which only looked blurred). It darkens to
        // the island's black and is see-through only for the last bit, while it slips under it.
        val gonePart = CoreUi.seg(p, 0.72f, 1f)
        val alpha = CoreUi.seg(t, from, from + 0.05f) * (1f - gonePart * gonePart)
        val s = card.width() / app.width
        m.setScale(s, s)
        m.postTranslate(card.left, card.top - skip * s)
        skin.shader.setLocalMatrix(m)
        skin.alpha = (255 * alpha).toInt()
        canvas.drawPath(shape, skin)
        val f = pill.fill
        shade.color = Color.argb((255 * 0.85f * CoreUi.seg(p, 0.45f, 0.95f) * alpha).toInt(), Color.red(f), Color.green(f), Color.blue(f))
        canvas.drawPath(shape, shade)
    }

    private fun lerp(a: Float, b: Float, k: Float) = a + (b - a) * k

    /** Already moving when it starts, quickest just past the middle, and still moving when it lands. */
    private fun ease(x: Float): Float {
        val s = x * x * (3f - 2f * x)
        return 0.2f * x + 0.45f * s + 0.35f * x * x
    }

    private companion object {
        /** Reference video: gone into the island in 8 frames at 30 fps, plus the start. */
        const val LAND_S = 0.32f
        const val FADE_S = 0.2f
        const val START = 0.82f
    }
}
