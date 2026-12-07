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
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin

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
 *  3. The fingerprint effect keeps a fresh picture of the lock screen (the accessibility service's
 *     own screenshot, kept in memory only, dropped when the screen goes off). Its first frame
 *     covers the screen with that picture, so the lock screen seems to stay put while a glass
 *     vortex opens from the fingerprint sensor onto the home screen. Unlocking straight from AOD,
 *     there is no fresh picture: it opens from black instead, which is what AOD looks like.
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
    private var bubbleAnim: ValueAnimator? = null
    private var collapseAnim: ValueAnimator? = null
    /** No unlock this long after the finger landed: the touch failed, the bubble collapses. */
    private const val BUBBLE_FAIL_MS = 900L
    private const val TOUCH_SIZE_DP = 84

    /** Last picture of the lock screen, and when it was taken. */
    private var snap: Bitmap? = null
    private var snapBuffer: HardwareBuffer? = null
    private var snapAt = 0L
    /** The lock screen changed since [snap] was taken (a pane opened, the bouncer, …). */
    private var snapStale = true
    private var snapPending = false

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
        Choreographer.getInstance().removeFrameCallback(poll)
        Choreographer.getInstance().postFrameCallback(poll)
        if (kind == Prefs.UNLOCK_FINGERPRINT) {
            if (Prefs.get(svc).getBoolean(Prefs.UNLOCK_TOUCH_BUBBLE, false)) addTouch(svc)
            handler.removeCallbacks(refresh)
            // Let the AOD picture fade out first, or it ends up in the lock screen picture.
            val aodFade = Prefs.get(svc).getInt(Prefs.AOD_FADE, 450).toLong()
            handler.postDelayed(refresh, aodFade + 120L)
        }
    }

    /** The screen went off: drop the window and the lock screen picture. */
    fun disarm() {
        Choreographer.getInstance().removeFrameCallback(poll)
        handler.removeCallbacks(refresh)
        handler.removeCallbacks(readdTouch)
        removeTouch()
        endBubble()
        if (!playing) detach()
        armedAt = 0L
        dropSnap()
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
        if (runCatching { wm.addView(v, lp) }.isSuccess) touchView = v
    }

    private fun removeTouch() {
        val v = touchView ?: return
        touchView = null
        val wm = (svcRef ?: v.context).getSystemService(WindowManager::class.java)
        runCatching { if (v.isAttachedToWindow) wm.removeViewImmediate(v) }
    }

    /** The finger landed on the sensor: bloom the bubble, and wait for the unlock (or not). */
    private fun touchDown(svc: AccessibilityService) {
        // Not from inside the touch dispatch of the window being removed.
        handler.post { removeTouch() }
        val v = view ?: return
        if (armedAt == 0L || playing || bubbling) return
        bubbling = true
        val snapNow = freshSnap()
        v.snapshot = snapNow
        v.lensOnly = true
        v.master = 1f
        v.sensorY = sensorY(svc)
        v.ms = 0f
        v.active = true
        v.invalidate()
        bubbleAnim?.cancel()
        bubbleAnim = ValueAnimator.ofFloat(0f, BUBBLE_FAIL_MS.toFloat()).apply {
            duration = BUBBLE_FAIL_MS
            interpolator = LinearInterpolator()
            // The bubble holds at its bloomed size; only its spin keeps going.
            addUpdateListener {
                val t = it.animatedValue as Float
                v.ms = minOf(t, FingerprintVortex.BUBBLE_HOLD_MS)
                v.spinMs = t
                v.spinOffset = t - v.ms
                v.invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(a: android.animation.Animator) { if (!cancelled) collapse() }
            })
            start()
        }
    }

    /** No unlock came: the touch failed. The bubble shrinks away and the sensor window comes back. */
    private fun collapse() {
        val v = view
        if (!bubbling || v == null) return
        collapseAnim?.cancel()
        collapseAnim = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 220L
            interpolator = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
            addUpdateListener { v.master = it.animatedValue as Float; v.invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (cancelled || playing) return
                    endBubble()
                    handler.removeCallbacks(readdTouch)
                    handler.postDelayed(readdTouch, 400L)
                }
            })
            start()
        }
    }

    private fun endBubble() {
        collapseAnim?.cancel()
        collapseAnim = null
        bubbleAnim?.cancel()
        bubbleAnim = null
        if (!bubbling) return
        bubbling = false
        view?.let {
            it.active = false
            it.master = 1f
            it.lensOnly = false
            it.invalidate()
        }
    }

    /** Backup trigger: ACTION_USER_PRESENT. Does nothing if the effect already ran for this unlock. */
    fun play(context: Context) {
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
        snap?.recycle()
        snapBuffer?.close()
        snap = null
        snapBuffer = null
        snapStale = true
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
        runCatching { if (v.isAttachedToWindow) wm.removeViewImmediate(v) }
    }

    private fun start(context: Context) {
        val v = view ?: return
        if (playing) return
        playing = true
        lastPlay = SystemClock.uptimeMillis()
        armedAt = 0L
        Choreographer.getInstance().removeFrameCallback(poll)
        handler.removeCallbacks(refresh)
        handler.removeCallbacks(readdTouch)
        removeTouch()
        // Coming from the bubble: carry on from it, without blooming again.
        val fromBubble = bubbling
        val spinFrom = v.spinMs
        bubbleAnim?.cancel()
        bubbleAnim = null
        collapseAnim?.cancel()
        collapseAnim = null
        bubbling = false
        v.master = 1f
        if (!fromBubble) v.snapshot = if (v.kind == Prefs.UNLOCK_FINGERPRINT) freshSnap() else null
        // Without a lock screen picture the vortex can't hold the lock screen in place: it stays a
        // ring of light over the stock animation instead of a black flash.
        v.lensOnly = fromBubble && v.snapshot == null
        v.sensorY = sensorY(context)
        v.active = true
        val total = durationOf(v.kind)
        val from = if (fromBubble) FingerprintVortex.OPEN_START_MS else 0f
        v.spinOffset = if (fromBubble) spinFrom - from else 0f
        // The first frame goes out with the window already in place: draw it now, not after a tick.
        v.ms = from
        v.invalidate()
        val finish = Runnable {
            if (!playing) return@Runnable
            playing = false
            v.active = false
            v.snapshot = null
            v.lensOnly = false
            v.spinOffset = 0f
            detach()
            dropSnap()
        }
        ValueAnimator.ofFloat(from, total.toFloat()).apply {
            duration = total - from.toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { v.ms = it.animatedValue as Float; v.invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) = finish.run()
            })
            start()
        }
        // Safety: gone even if no frame ever arrives.
        handler.postDelayed(finish, total + 500L)
    }

    private fun durationOf(kind: String) = when (kind) {
        Prefs.UNLOCK_FINGERPRINT -> FingerprintVortex.TOTAL_MS
        else -> 560L
    }

    private class EffectView(context: Context, val kind: String) : View(context) {
        /** Time into the effect, in ms. */
        var ms = 0f
        var active = false
        var snapshot: Bitmap? = null
        var sensorY = 0.83f
        /** Bubble only: draw the lens around the sensor, leave the rest of the screen alone. */
        var lensOnly = false
        /** Overall strength (the bubble collapsing). */
        var master = 1f
        /** The bubble's own clock, and how far its spin got, so the vortex carries on smoothly. */
        var spinMs = 0f
        var spinOffset = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val ease = PathInterpolator(0.22f, 0.25f, 0f, 1f)
        private val vortex = FingerprintVortex()
        private val loc = IntArray(2)

        override fun onDraw(canvas: Canvas) {
            if (!active) return
            val w = width.toFloat()
            val h = height.toFloat()
            val t = ease.getInterpolation((ms / 560f).coerceIn(0f, 1f))
            when (kind) {
                Prefs.UNLOCK_FINGERPRINT -> {
                    getLocationOnScreen(loc)
                    vortex.draw(
                        canvas, w, h, loc[0].toFloat(), loc[1].toFloat(), w / 2f, h * sensorY, ms, snapshot,
                        resources.displayMetrics.density, lensOnly, master, ms + spinOffset,
                    )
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
 * The fingerprint unlock: a glass vortex blooms at the sensor, twists the lock screen around it,
 * then opens from the sensor outwards onto the home screen, and a soft swirl of light lingers over
 * the sensor for a moment after. Drawn with AGSL on Android 13+; older versions get a plain
 * opening circle with a lit rim.
 *
 * Timeline (ms): 0-70 the bubble blooms; 60-600 the opening grows past the screen corners;
 * 300-900 the lingering swirl on the home screen.
 */
class FingerprintVortex {
    companion object {
        const val TOTAL_MS = 900L
        private const val BLOOM_MS = 60f
        const val OPEN_START_MS = 60f
        /** The bubble stops growing here while it waits for the unlock. */
        const val BUBBLE_HOLD_MS = 60f
        private const val OPEN_MS = 540f
        private const val AFTER_START_MS = 280f

        private const val SOURCE = """
            uniform shader img;
            uniform float2 imgScale;
            uniform float2 offset;
            uniform float2 size;
            uniform float2 c;
            uniform float R;
            uniform float band;
            uniform float twist;
            uniform float spin;
            uniform float glow;
            uniform float cover;
            uniform float after;
            uniform float hasImg;
            uniform float dp;
            uniform float lensOnly;
            uniform float master;

            float3 lockAt(float2 p) {
                if (hasImg < 0.5) return float3(0.0);
                float2 q = clamp(p, float2(0.0), size - float2(1.0));
                return float3(img.eval((q + offset) * imgScale).rgb);
            }

            half4 main(float2 p) {
                float2 d = p - c;
                float r = max(length(d), 0.001);
                float2 dir = d / r;
                float ang = atan(d.y, d.x);
                float x = (r - R) / band;
                // Three spiral arms, wound tighter towards the centre.
                float arms = 0.5 + 0.5 * sin(3.0 * ang + 5.0 * log(r / (24.0 * dp)) - spin);
                float3 col = float3(0.0);
                float a = 0.0;
                if (x >= 0.0) {
                    float k = exp(-x * 2.0);
                    float tw = twist * k;
                    float s = sin(tw);
                    float co = cos(tw);
                    float2 rd = float2(d.x * co - d.y * s, d.x * s + d.y * co);
                    // A lens: pull samples in towards the centre, so the band magnifies.
                    float2 base = c + rd * (1.0 - 0.32 * k);
                    float ca = 5.0 * dp * k;
                    float3 lockCol = float3(lockAt(base + dir * ca).r, lockAt(base).g, lockAt(base - dir * ca).b);
                    lockCol = mix(lockCol, float3(1.0), 0.10 * k * glow);
                    // Bubble only: the lens ends just past its rim, the rest of the screen stays live.
                    float lens = mix(1.0, 1.0 - smoothstep(0.9, 1.6, x), lensOnly);
                    float imgA = (hasImg > 0.5) ? 1.0 : (1.0 - lensOnly);
                    float body = cover * smoothstep(0.0, 0.05, x) * lens * imgA;
                    float rim = exp(-x * x * 40.0);
                    float sx = (x - 1.0) * 5.0;
                    float shell = lensOnly * exp(-sx * sx);
                    float streak = k * arms * arms;
                    float f = (x - 0.08) * 9.0;
                    float gw = glow * cover * lens * (0.85 * rim + 0.35 * streak + 0.9 * shell);
                    float gb = glow * cover * lens * 0.35 * (exp(-f * f) + shell);
                    col = min(lockCol, float3(1.0)) * body + float3(1.0, 0.95, 1.0) * gw + float3(0.35, 0.55, 1.0) * gb;
                    a = body + clamp(gw + 0.6 * gb, 0.0, 1.0) * (1.0 - body);
                }
                // Light over the home screen: a halo just inside the opening, then the lingering swirl.
                float halo = 0.0;
                if (x < 0.0) {
                    float hx = x * 6.0;
                    halo = glow * cover * 0.55 * exp(-hx * hx);
                }
                float aft = after * exp(-r / (70.0 * dp)) * (0.35 + 0.65 * arms);
                float add = clamp(halo + aft, 0.0, 1.0);
                col += float3(add) * (1.0 - a);
                a += add * (1.0 - a);
                a = clamp(a, 0.0, 1.0) * master;
                col = min(col * master, float3(a));
                return half4(half3(col), half(a));
            }
        """
    }

    private var shader: Any? = null
    private var shaderFailed = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val matrix = Matrix()
    private val open = PathInterpolator(0.42f, 0f, 0.15f, 1f)
    private var black: Bitmap? = null
    private var boundSnap: Bitmap? = null

    fun draw(
        canvas: Canvas, w: Float, h: Float, ox: Float, oy: Float, cx: Float, cy: Float, ms: Float, snap: Bitmap?, dp: Float,
        lensOnly: Boolean = false, master: Float = 1f, spinMs: Float = ms,
    ) {
        val far = hypot(maxOf(cx, w - cx), maxOf(cy, h - cy))
        val bloom = (ms / BLOOM_MS).coerceIn(0f, 1f)
        val o = open.getInterpolation(((ms - OPEN_START_MS) / OPEN_MS).coerceIn(0f, 1f))
        val radius = o * far * 1.05f
        // The bubble swells from 30 to 54 dp, then the band widens with the opening.
        val band = dp * (30f + 24f * bloom) + 0.22f * radius
        val glow = smooth(bloom)
        val cover = 1f - smooth(((ms - (OPEN_START_MS + OPEN_MS - 40f)) / 80f).coerceIn(0f, 1f))
        val ap = ((ms - AFTER_START_MS) / (TOTAL_MS - AFTER_START_MS)).coerceIn(0f, 1f)
        val after = 0.6f * sin(PI.toFloat() * ap) * (1f - ap * 0.3f)
        val spin = spinMs / 1000f * 10f
        val twist = 2.8f * (1f - 0.5f * o)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && canvas.isHardwareAccelerated && !shaderFailed) {
            val s = (shader as? RuntimeShader) ?: try {
                RuntimeShader(SOURCE).also { shader = it }
            } catch (e: RuntimeException) {
                shaderFailed = true
                null
            }
            if (s != null) {
                val src = snap ?: blackPixel()
                if (boundSnap !== src) {
                    s.setInputShader("img", BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
                    boundSnap = src
                }
                // The picture is the whole display at its own resolution: screen pixels map 1:1.
                s.setFloatUniform("imgScale", 1f, 1f)
                s.setFloatUniform("offset", ox, oy)
                s.setFloatUniform("size", w, h)
                s.setFloatUniform("c", cx, cy)
                s.setFloatUniform("R", radius)
                s.setFloatUniform("band", band.coerceAtLeast(1f))
                s.setFloatUniform("twist", twist)
                s.setFloatUniform("spin", spin)
                s.setFloatUniform("glow", glow)
                s.setFloatUniform("cover", cover)
                s.setFloatUniform("after", after)
                s.setFloatUniform("hasImg", if (snap != null) 1f else 0f)
                s.setFloatUniform("dp", dp)
                s.setFloatUniform("lensOnly", if (lensOnly) 1f else 0f)
                s.setFloatUniform("master", master.coerceIn(0f, 1f))
                paint.shader = s
                paint.alpha = 255
                canvas.drawRect(0f, 0f, w, h, paint)
                return
            }
        }
        // Older Android: the lock screen (or black) with an opening circle and a lit rim.
        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        path.addRect(0f, 0f, w, h, Path.Direction.CW)
        path.addCircle(cx, cy, radius, Path.Direction.CW)
        val coverA = (cover * master * 255).toInt()
        if (lensOnly) {
            // Bubble only, older Android: no cover, just the lit ring below.
        } else if (snap != null) {
            val bs = BitmapShader(snap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            matrix.setTranslate(-ox, -oy)
            bs.setLocalMatrix(matrix)
            paint.shader = bs
            paint.alpha = coverA
        } else {
            paint.shader = null
            paint.color = Color.argb(coverA, 0, 0, 0)
        }
        if (!lensOnly) canvas.drawPath(path, paint)
        val rimR = (radius + band * 0.5f).coerceAtLeast(1f)
        val ga = (glow * cover * master * 200).toInt()
        paint.alpha = 255
        paint.shader = RadialGradient(
            cx, cy, rimR,
            intArrayOf(Color.TRANSPARENT, Color.argb(ga, 255, 245, 255), Color.TRANSPARENT),
            floatArrayOf(((radius - band * 0.3f) / rimR).coerceIn(0f, 0.98f), (radius / rimR).coerceIn(0.01f, 0.99f), 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, rimR, paint)
        if (after > 0.01f) {
            val ar = 90f * dp
            paint.shader = RadialGradient(cx, cy, ar, Color.argb((after * 200).toInt(), 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, ar, paint)
        }
    }

    private fun blackPixel(): Bitmap =
        black ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.BLACK); black = it }

    private fun smooth(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
