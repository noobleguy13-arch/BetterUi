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
import android.graphics.ComposeShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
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
    /** When [app] was taken, and when the app in front came up. */
    private var appAt = 0L
    private var visitAt = 0L
    private var homePkg: String? = null
    /** A picture that was meant to be of the home screen and looks nothing like the one before it. */
    private var doubt: Home? = null
    private var doubtAt = 0L
    /** The last finger that came down, and the last word from the app already in front. */
    private var touchAt = 0L
    private var wordAt = 0L
    private var home: Home? = null
    /** Taps and swipes on the home screen since [home] was taken, and since it came up. */
    private var homeTouches = 0
    private var touchesHere = 0
    private var touchWatch: View? = null
    /** The app just left, in case it only posts its stopwatch once it is in the background. */
    private var left: String? = null
    private var leftAt = 0L
    /** When the visit to [left] began: [visitAt] is about the home screen by the time it pours. */
    private var leftSince = 0L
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

    /** The rendered motion and light, from the first time it may be needed. */
    @Volatile private var sheet: PourSheet? = null
    private var sheetAsked = false
    private fun loadSheet() {
        if (sheetAsked) return
        sheetAsked = true
        worker.execute { CoreLog.guard(svc, "app pour sheet") { sheet = PourSheet.load(svc) } }
    }

    private val on get() = prefs.getBoolean(Prefs.ISLAND_POUR, true) && ready()

    /** Apps seen with something in the island: worth a picture before their event is up. */
    private fun known() = prefs.getStringSet(Prefs.ISLAND_POUR_APPS, null).orEmpty()
    private fun expected(pkg: String) = pkg in known() && PourApps.may(svc, prefs, pkg)

    /** [at]: when the window event happened (uptime). */
    fun seen(pkg: String, isHome: Boolean, at: Long) {
        val now = SystemClock.uptimeMillis()
        if (pkg == front) {
            // Another screen of the app, or it came back and nothing said that it had gone.
            if (!isHome && on && now - wordAt > REFRESH_MS) {
                fresh = null
                handler.removeCallbacks(settle)
                again(SETTLE_MS)
            }
            wordAt = now
            return
        }
        wordAt = now
        val since = visitAt
        visitAt = now
        if (isHome) homePkg = pkg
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
            leftSince = since
            tryPour()
            if (left != null && (ownedBy(was) != null || expected(was))) log("waiting for $was to show up in the island")
            else if (was in known() && !PourApps.may(svc, prefs, was)) log("skipped $was, it is switched off in Which apps")
        }
        loadSheet()
        watchTouches(isHome || ownedBy(pkg) != null || expected(pkg))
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
        touchAt = SystemClock.uptimeMillis()
        if (!frontIsHome) {
            // This may be the swipe home, so no picture until it is clear where it went; but not
            // put off for ever while someone scrolls.
            if (handler.hasCallbacks(shoot) && touchAt - maxOf(askedAt, visitAt) < if (appAt < visitAt) FIRST_MS else 2 * REFRESH_MS) again(maxOf(AWAY_MS, askedAt + REFRESH_MS - touchAt))
            return
        }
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
            // The one from last time may show something else than what was just on the screen.
            ?.takeIf { appAt >= leftSince }
        val behind = home
        if (shot == null || behind == null) {
            left = null
            log("skipped $pkg, no picture of the ${if (shot == null) "app since it opened" else "home screen"} yet")
            return
        }
        // Whatever went wrong before: the home screen must never pour into the island.
        if (Looks.home(tinyOf(shot), behind.tiny)) {
            left = null
            app = null
            log("skipped $pkg, its picture shows the home screen")
            return
        }
        left = null
        val target = pill() ?: return
        val flow = sheet ?: return log("skipped $pkg, still loading")
        if (svc.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false) return
        finish()
        // One touch opened the app. After more, the picture may be of another page: only its colours, then.
        val clear = homeTouches < 2
        val v = PourView(svc, shot, flow, if (clear) behind.sharp else behind.soft, target, late / 1000f) { finish() }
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
            if (!frontIsHome && ownedBy(pkg) == null && !expected(pkg)) return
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
        val ok = runCatching {
            svc.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                worker,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val buf = result.hardwareBuffer
                        val shot = Bitmap.wrapHardwareBuffer(buf, result.colorSpace)
                        buf.close()
                        val look = if (shot != null) runCatching { read(shot) }.getOrNull() else null
                        handler.post {
                            pending = false
                            if (look != null) taken(look, pkg)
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

    /** A picture came in, asked for at [askedAt] with [pkg] in front as far as anyone said. */
    private fun taken(look: Home, pkg: String) {
        // Something else came up while it was taken: not a picture of [pkg].
        if (front != pkg || view != null) return
        val at = askedAt
        val known = home
        if (!frontIsHome && known != null && Looks.home(look.tiny, known.tiny)) {
            // In and out so fast that the phone never said it went home. This is no picture of the
            // app: it once was taken for one, and the home screen poured into the island.
            log("$pkg is not in front any more, its picture shows the home screen")
            front = homePkg ?: return
            frontIsHome = true
            visitAt = SystemClock.uptimeMillis()
            left = null
            touchesHere = 0
        }
        val isHome = frontIsHome
        fresh = {
            if (!isHome) {
                app = look.sharp
                appTiny = look.tiny
                appPkg = pkg
                appAt = at
            } else keep(look)
        }
        handler.removeCallbacks(settle)
        // Taken before the finger that is on its way home now: a good one.
        if (!isHome && touchAt > at + SHOT_MS) settle.run() else handler.postDelayed(settle, TRUST_MS)
    }

    private var appTiny: Bitmap? = null
    private fun tinyOf(shot: Bitmap): Bitmap? = appTiny.takeIf { shot === app }

    /**
     * A new picture of the home screen. One with a folder or the app drawer open is no use, since
     * those are gone on the way back; they cover or blur the dock, which all pages share.
     */
    private fun keep(new: Home) {
        val old = home
        // One that differs may also be an app that came up unnoticed, so it takes two alike, from
        // two visits (after a new wallpaper, say), to replace the one before.
        val sure = old == null || Looks.sameDock(old.tiny, new.tiny) ||
            doubtAt != visitAt && doubt?.let { Looks.sameDock(it.tiny, new.tiny) } == true
        doubt = if (sure) null else new
        doubtAt = visitAt
        if (!sure) return
        home = new
        homeTouches = 0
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
        appTiny = null
        appPkg = null
        if (homeToo) {
            home = null
            doubt = null
        }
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
        watchTouches(frontIsHome || ownedBy(pkg) != null || expected(pkg))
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
        /** After a touch in an app: by then a swipe home has got there. */
        const val AWAY_MS = 1_100L
        /** How long touches may put off the first picture of a visit: without one it can't pour. */
        const val FIRST_MS = 1_200L
        /** Asking for a picture until it is taken. */
        const val SHOT_MS = 60L
        /** How late the news may come. After that the app would jump back up just to leave again. */
        const val LATE_MS = 400L
        /** After the last touch the home screen has come to rest. */
        const val STILL_MS = 600L
        const val RETRY_MS = 450L
        /** Longer than it takes to swipe an app away. */
        const val TRUST_MS = 600L
        const val GUARD_MS = 2_000L
    }
}

/** Compares pictures of the screen shrunk to a few pixels (see [AppPour]). */
internal object Looks {
    /** The part every home page shares, about the same on both. */
    fun sameDock(a: Bitmap, b: Bitmap): Boolean {
        var sum = 0
        var n = 0
        val fits = dock(a, b) { p, q ->
            sum += apart(p, q)
            n += 3
        }
        return fits && (n == 0 || sum / n < 10)
    }

    /**
     * Whether [shot] shows the home screen [home] is of, on any page. Most of the dock has to
     * match, as an icon may be on its way back into it; with no icons there, the whole screen.
     */
    fun home(shot: Bitmap?, home: Bitmap): Boolean {
        if (shot == null) return false
        var low = 255
        var high = 0
        val fits = dock(home, home) { p, _ ->
            val l = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
            low = minOf(low, l)
            high = maxOf(high, l)
        }
        if (!fits) return false
        var alike = 0
        var n = 0
        val count = { p: Int, q: Int ->
            if (apart(p, q) < 75) alike++
            n++
            Unit
        }
        if (high - low > 40) return dock(shot, home, count) && alike > n * 0.8f
        return cells(shot, home, 0.05f, 0.95f, count) && alike > n * 0.95f
    }

    private fun apart(p: Int, q: Int) =
        abs(Color.red(p) - Color.red(q)) + abs(Color.green(p) - Color.green(q)) + abs(Color.blue(p) - Color.blue(q))

    private inline fun dock(a: Bitmap, b: Bitmap, each: (Int, Int) -> Unit) = cells(a, b, 0.86f, 0.94f, each)

    private inline fun cells(a: Bitmap, b: Bitmap, from: Float, to: Float, each: (Int, Int) -> Unit): Boolean {
        if (a.width != b.width || a.height != b.height) return false
        for (y in (a.height * from).toInt() until (a.height * to).toInt()) for (x in 0 until a.width) each(a.getPixel(x, y), b.getPixel(x, y))
        return true
    }
}

/**
 * The app's picture on its way into the pill, over a picture of the home screen: a sheet of liquid
 * that the pill draws in from the top. Its motion, light and shadow are rendered ([PourSheet]).
 */
@SuppressLint("ViewConstructor")
class PourView(
    context: Context,
    private val app: Bitmap,
    private val sheet: PourSheet,
    private val home: Bitmap?,
    private val pill: PillLayer,
    /** How long the phone's own animation has been running (s). */
    late: Float = 0f,
    private val onDone: () -> Unit,
) : View(context) {
    private val dp = resources.displayMetrics.density
    private val bmp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val to = RectF()
    private val island = Path()
    private val src = Rect()
    /** The top of the app's picture, with the status bar and our own island in it, is left out. */
    private val skip = run {
        pill.bounds(to)
        to.bottom + 6f * dp
    }
    private val dst = RectF()

    private val verts = FloatArray(sheet.cols * sheet.rows * 2)
    /** The points on the picture (its pixels). */
    private val texs = FloatArray(verts.size).also {
        for (y in 0 until sheet.rows) for (x in 0 until sheet.cols) {
            val i = (y * sheet.cols + x) * 2
            it[i] = app.width * x / (sheet.cols - 1f)
            it[i + 1] = skip + (app.height - skip) * sheet.v[y]
        }
    }
    private val triangles = ShortArray((sheet.cols - 1) * (sheet.rows - 1) * 6).also {
        var n = 0
        for (y in 0 until sheet.rows - 1) for (x in 0 until sheet.cols - 1) {
            val a = y * sheet.cols + x
            val b = a + sheet.cols
            for (i in intArrayOf(a, a + 1, b, a + 1, b + 1, b)) it[n++] = i.toShort()
        }
    }
    private val picture = BitmapShader(app, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    /** Round corners and soft edges, so the sheet has no steps along its outline. */
    private val edge = run {
        val w = app.width / 2
        val h = ((app.height - skip) / 2f).toInt()
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val r = 24f * dp
        Canvas(b).drawRoundRect(1.5f, 1.5f, w - 1.5f, h - 1.5f, r, r, Paint(Paint.ANTI_ALIAS_FLAG))
        fit(b)
    }
    /** The picture with each frame's light on it. */
    private val skins = arrayOfNulls<Shader>(sheet.frames)
    private fun skin(i: Int) = skins[i] ?: ComposeShader(
        ComposeShader(picture, fit(sheet.light[i]), PorterDuff.Mode.SRC_OVER), edge, PorterDuff.Mode.DST_IN,
    ).also { skins[i] = it }

    /** [b] stretched over the part of the picture that shows. */
    private fun fit(b: Bitmap) = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        filterMode = BitmapShader.FILTER_MODE_LINEAR
        setLocalMatrix(Matrix().apply {
            setScale(app.width.toFloat() / b.width, (app.height - skip) / b.height)
            postTranslate(0f, skip)
        })
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint(Paint.FILTER_BITMAP_FLAG).apply { color = Color.BLACK }
    private val loc = IntArray(2)
    private val leaning = FloatArray((SHADOW_ROWS + 1) * 4)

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
        if (!arrived && t >= LAND_S * 0.8f) {
            arrived = true
            pill.arrive()
        }
        if (!landed && t >= LAND_S) {
            landed = true
            pill.gulp()
        }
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

        val p = (t / LAND_S).coerceIn(0f, 1f) * (sheet.frames - 1)
        val i = p.toInt().coerceAtMost(sheet.frames - 2)
        val k = p - i
        val a = sheet.points[i]
        val b = sheet.points[i + 1]
        val sx = w / PourSheet.W
        val sy = h / PourSheet.H
        // The nearer to the pill, the more it goes where this pill really is. Sideways only once it
        // reaches in: until then the pill may still be off centre, taking its dots back.
        val dx = (to.centerX() - PourSheet.PILL_X * sx) * CoreUi.seg(p / (sheet.frames - 1), 0.12f, 0.4f)
        val dy = to.centerY() - PourSheet.PILL_Y * sy
        var n = 0
        while (n < verts.size) {
            val x = a[n] + (b[n] - a[n]) * k
            val y = a[n + 1] + (b[n + 1] - a[n + 1]) * k
            val near = 1f - ((y - PourSheet.PILL_Y) / 900f).coerceIn(0f, 1f)
            verts[n] = x * sx + dx * near
            verts[n + 1] = y * sy + dy * near
            n += 2
        }
        val seen = CoreUi.seg(t, from, from + 0.05f)
        val now = if (k < 0.5f) i else i + 1
        shade.alpha = (255 * 0.42f * seen).toInt()
        dst.set(0f, 0f, w, h)
        canvas.save()
        canvas.clipRect(0f, to.bottom.coerceAtMost(h * 0.1f), w, h)
        if (abs(dx) < 24f * dp) canvas.drawBitmap(sheet.shadow[now], null, dst, shade) else {
            // The pill is in a corner: the shadow leans over with the sheet.
            for (row in 0..SHADOW_ROWS) {
                val y = h * row / SHADOW_ROWS
                val lean = dx * (1f - ((y / sy - PourSheet.PILL_Y) / 900f).coerceIn(0f, 1f))
                for (side in 0..1) {
                    val i2 = (row * 2 + side) * 2
                    leaning[i2] = side * w + lean
                    leaning[i2 + 1] = y
                }
            }
            canvas.drawBitmapMesh(sheet.shadow[now], 1, SHADOW_ROWS, leaning, 0, null, 0, shade)
        }
        canvas.restore()
        ink.shader = skin(now)
        ink.alpha = (255 * seen).toInt()
        canvas.drawVertices(Canvas.VertexMode.TRIANGLES, verts.size, verts, 0, texs, 0, null, 0, triangles, 0, triangles.size, ink)
    }

    private companion object {
        /** Long enough to see it flow, short enough to be done with the phone's own animation. */
        const val LAND_S = 0.46f
        const val FADE_S = 0.2f
        const val SHADOW_ROWS = 24
    }
}
