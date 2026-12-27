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
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Choreographer
import android.view.Display
import android.view.View
import android.view.WindowManager
import java.util.concurrent.Executors

/**
 * Going home from an app that has something in the island (the player, a running stopwatch): the
 * app itself pours into the pill. Rootless, so the phone's own close animation still runs; an
 * overlay covers it with two pictures, the app's and a very soft one of the home screen, and hands
 * over to the live home screen as the app lands.
 *
 * The pictures come from the accessibility screenshot API. They stay in memory, only for apps
 * that can pour, and go when the screen turns off.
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
    private var home: Bitmap? = null
    /** The app just left, in case it only posts its stopwatch once it is in the background. */
    private var left: String? = null
    private var leftAt = 0L
    private var view: PourView? = null
    private var pending = false
    /**
     * The newest picture, not trusted yet: one taken while an app opens or closes shows it half
     * way, and the window event that says so only comes afterwards.
     */
    private var fresh: (() -> Unit)? = null
    private val settle = Runnable {
        fresh?.invoke()
        fresh = null
    }
    private val worker = Executors.newSingleThreadExecutor()

    private val on get() = prefs.getBoolean(Prefs.ISLAND_POUR, true) && ready()

    /** Apps seen with something in the island: worth a picture before their event is up. */
    private fun known() = prefs.getStringSet(Prefs.ISLAND_POUR_APPS, null).orEmpty()

    /** [at]: when the window event happened (uptime). */
    fun seen(pkg: String, isHome: Boolean, at: Long) {
        if (pkg == front) return
        fresh = null
        handler.removeCallbacks(settle)
        val was = front
        val wasHome = frontIsHome
        front = pkg
        frontIsHome = isHome
        handler.removeCallbacks(shoot)
        if (!isHome) finish()
        if (!on) {
            drop()
            return
        }
        if (isHome && was != null && !wasHome) {
            left = was
            leftAt = at
            tryPour()
        }
        handler.postDelayed(shoot, SETTLE_MS)
    }

    /** What the island holds changed. */
    fun ownersChanged() {
        val pkg = front ?: return
        if (!on) return
        if (frontIsHome) {
            tryPour()
            if (busy() && !handler.hasCallbacks(shoot)) handler.postDelayed(shoot, SETTLE_MS)
        } else if (ownedBy(pkg) != null) {
            if (pkg !in known()) prefs.edit().putStringSet(Prefs.ISLAND_POUR_APPS, known() + pkg).apply()
            if (!handler.hasCallbacks(shoot)) handler.post(shoot)
        }
    }

    private fun tryPour() {
        val pkg = left ?: return
        if (SystemClock.uptimeMillis() - leftAt > LATE_MS) {
            left = null
            return
        }
        val id = ownedBy(pkg) ?: return
        // Without both pictures the phone's own animation would show next to this one.
        val shot = app?.takeIf { appPkg == pkg && !it.isRecycled } ?: return
        val behind = home ?: return
        left = null
        val target = pill() ?: return
        if (svc.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false) return
        finish()
        val v = PourView(svc, shot, behind, target) { finish() }
        if (runCatching { wm.addView(v, params()) }.isFailure) return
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

    private fun take(pkg: String) {
        if (pending || svc.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false) return
        // An open card would be in the picture.
        if (pill()?.isOpen == true) return
        pending = true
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
                        val soft = if (home && shot != null) runCatching { soften(shot) }.getOrNull() else null
                        handler.post {
                            pending = false
                            // Something else came up while it was taken: not a picture of [pkg].
                            if (shot == null || front != pkg || view != null) return@post
                            fresh = {
                                if (!home) {
                                    app = shot
                                    appPkg = pkg
                                } else if (soft != null) this@AppPour.home = soft
                            }
                            handler.removeCallbacks(settle)
                            handler.postDelayed(settle, TRUST_MS)
                        }
                    }
                    // Too soon after another one, or a protected screen: the next round tries again.
                    override fun onFailure(errorCode: Int) { handler.post { pending = false } }
                },
            )
        }.isSuccess
        if (!ok) pending = false
    }

    /**
     * The home screen as a small, soft picture. It only has to hide the phone's own animation in
     * the right colours; a sharp one gave itself away whenever the page had changed since.
     */
    private fun soften(shot: Bitmap): Bitmap? {
        var b = shot.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        // By halves, so every pixel counts.
        while (b.width > 24) b = Bitmap.createScaledBitmap(b, b.width / 2, (b.height / 2).coerceAtLeast(1), true)
        // Back up in small steps, or the few pixels left would show as squares.
        repeat(3) { b = Bitmap.createScaledBitmap(b, b.width * 2, b.height * 2, true) }
        return b
    }

    private fun drop() {
        fresh = null
        handler.removeCallbacks(settle)
        app = null
        appPkg = null
        home = null
    }

    fun screenOff() {
        handler.removeCallbacks(shoot)
        finish()
        drop()
        front = null
        left = null
    }

    fun rotated() {
        finish()
        drop()
    }

    fun stop() {
        screenOff()
        handler.removeCallbacksAndMessages(null)
        worker.shutdown()
    }

    private companion object {
        /** The window has finished opening by then. */
        const val SETTLE_MS = 700L
        const val REFRESH_MS = 3_000L
        /** How late the news may come. After that the app would jump back up just to leave again. */
        const val LATE_MS = 250L
        /** Longer than it takes to swipe an app away. */
        const val TRUST_MS = 600L
        const val GUARD_MS = 1_200L
    }
}

/** The app's picture on its way into the pill, over a soft picture of the home screen. */
@SuppressLint("ViewConstructor")
class PourView(
    context: Context,
    private val app: Bitmap,
    private val home: Bitmap?,
    private val pill: PillLayer,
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
    private val src = Rect()
    /** The top of the app's picture, with the status bar and our own island in it, is left out. */
    private val skip = run {
        pill.bounds(to)
        to.bottom + 6f * dp
    }
    private val dst = RectF()
    private val node = if (Build.VERSION.SDK_INT >= 31) RenderNode("pour") else null
    private val loc = IntArray(2)

    private var t = 0f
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
            bmp.alpha = (255 * (1f - gone) * CoreUi.seg(t, 0f, 0.05f)).toInt()
            val bar = to.bottom.coerceAtMost(h * 0.1f) + 2f * dp
            src.set(0, (bar / h * home.height).toInt(), home.width, home.height)
            dst.set(0f, bar, w, h)
            canvas.drawBitmap(home, src, dst, bmp)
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

        // Out of focus and see-through towards the end, edges and all, so nothing has to stop.
        val out = CoreUi.seg(p, 0.2f, 0.95f)
        val gonePart = CoreUi.seg(p, 0.55f, 1f)
        picture(canvas, 20f * dp * out * out, CoreUi.seg(t, 0f, 0.06f) * (1f - gonePart * gonePart), 0.55f * CoreUi.seg(p, 0.35f, 0.85f))
    }

    /** The app, as wide as the card and cut off at its bottom edge, [dark]ening towards the island. */
    private fun picture(canvas: Canvas, blur: Float, alpha: Float, dark: Float) {
        val s = card.width() / app.width
        m.setScale(s, s)
        m.postTranslate(card.left, card.top - skip * s)
        val f = pill.fill
        if (node == null || !canvas.isHardwareAccelerated || Build.VERSION.SDK_INT < 31) {
            canvas.save()
            canvas.clipPath(shape)
            bmp.alpha = (255 * alpha).toInt()
            canvas.drawBitmap(app, m, bmp)
            shade.color = Color.argb((255 * dark * alpha).toInt(), Color.red(f), Color.green(f), Color.blue(f))
            canvas.drawPath(shape, shade)
            canvas.restore()
            return
        }
        // Half size and only as big as the card: a full-screen blur every frame drops frames.
        val k = 0.5f
        val pad = blur * 2f + 2f * dp
        node.setPosition(0, 0, ((card.width() + pad * 2f) * k).toInt() + 1, ((card.height() + pad * 2f) * k).toInt() + 1)
        val rc = node.beginRecording()
        rc.scale(k, k)
        rc.translate(pad - card.left, pad - card.top)
        rc.clipPath(shape)
        bmp.alpha = 255
        rc.drawBitmap(app, m, bmp)
        shade.color = Color.argb((255 * dark).toInt(), Color.red(f), Color.green(f), Color.blue(f))
        rc.drawPath(shape, shade)
        node.endRecording()
        node.setRenderEffect(if (blur < 0.5f) null else RenderEffect.createBlurEffect(blur * k, blur * k, Shader.TileMode.DECAL))
        node.alpha = alpha
        canvas.save()
        canvas.translate(card.left - pad, card.top - pad)
        canvas.scale(1f / k, 1f / k)
        canvas.drawRenderNode(node)
        canvas.restore()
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
