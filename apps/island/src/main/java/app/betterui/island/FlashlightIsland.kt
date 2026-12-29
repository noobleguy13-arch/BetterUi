/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.annotation.SuppressLint
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The flashlight card: when the torch turns on (from the quick panel, Quick Settings or a quick
 * action), a black card grows out of the camera punch. A beam fans out of the top of a phone,
 * with a little rainbow at its edges. Slide up or down on the card to change the beam's strength (on
 * phones that allow torch levels); tap the phone to turn the torch off. It folds back into the
 * punch after a few seconds; the torch stays on.
 */
class FlashlightIsland(private val service: IslandAccessibilityService) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val camera = service.getSystemService(CameraManager::class.java)
    private val prefs = Prefs.get(service)
    private val handler = Handler(Looper.getMainLooper())
    private val dp = service.resources.displayMetrics.density
    private var view: CardView? = null
    private var torchOn = false

    /** Whether the torch is on (settled: a brief off while changing strength doesn't count). */
    var isOn = false
        private set

    /**
     * Set while this app itself is turning the torch on at its lowest step, so the callback knows
     * the fade-in is ours. The system tile turns the torch on at full strength before any app
     * hears of it; dimming it to the lowest step and rising again then showed a full-strength
     * flash, a drop and a rise. A torch turned on elsewhere is now left as it is.
     */
    @Volatile private var selfOnAt = 0L

    /** On with a fade-in, or off with a fade-out (quick actions, the card and BetterUI's own Torch tile). */
    fun toggle() {
        val id = torchId ?: return
        if (torchOn) {
            fadeOff()
            return
        }
        if (fade() && maxLevel > 1 && Build.VERSION.SDK_INT >= 33) {
            selfOnAt = SystemClock.uptimeMillis()
            level = 1f / maxLevel
            if (runCatching { camera.turnOnTorchWithStrengthLevel(id, 1) }.isSuccess) return
            selfOnAt = 0L
        }
        runCatching { camera.setTorchMode(id, true) }
    }

    /** Told when [isOn] changes, so the island can show the torch in a side punch. */
    var onTorchChanged: ((Boolean) -> Unit)? = null

    /** The card is on screen, from its first frame until it has folded into the camera. */
    val cardOpen get() = view != null

    /** Told when [cardOpen] changes: the island steps aside meanwhile. */
    var onCard: ((Boolean) -> Unit)? = null

    /** Something else needs the place around the camera. A finger on the card keeps it. */
    fun closeCard() {
        if (view?.dragging != true) view?.close()
    }

    /** Brings the card back while the torch is on (a tap on the punch or the torch side punch). */
    fun openCard() {
        if (torchOn) show()
    }

    private val torchId: String? by lazy {
        runCatching {
            camera.cameraIdList.firstOrNull {
                camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull()
    }

    /** Torch strength levels the phone allows (1 means on/off only). */
    private val maxLevel: Int by lazy {
        val id = torchId ?: return@lazy 1
        if (Build.VERSION.SDK_INT < 33) return@lazy 1
        runCatching { camera.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1 }.getOrDefault(1)
    }

    private var level = 1f

    private val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId != torchId) return
            val was = torchOn
            torchOn = enabled
            view?.kick()
            if (enabled && !was && !ramping && fade() && maxLevel > 1 && Build.VERSION.SDK_INT >= 33) {
                // Turned on (by us at the lowest step, or by the tile at full strength and already
                // dimmed by [fastDim]): rise from the lowest step to the top.
                if (SystemClock.uptimeMillis() - selfOnAt >= 2_000L && !dimmedNow) {
                    runCatching { camera.turnOnTorchWithStrengthLevel(cameraId, 1) }
                }
                dimmedNow = false
                selfOnAt = 0L
                level = 1f / maxLevel
                ramp(1, maxLevel)
            }
            if (!enabled) {
                handler.removeCallbacks(rampTick)
                ramping = false
            }
            if (enabled && !was && Prefs.master(prefs) && prefs.getBoolean(Prefs.EV_FLASHLIGHT, true)) show()
            if (enabled && !isOn) {
                isOn = true
                onTorchChanged?.invoke(true)
            }
            if (!enabled) {
                // Changing the strength makes some phones report the torch as off for a moment
                // before it comes back on. Only close if it is still off a little later, and never
                // in the middle of a drag.
                handler.removeCallbacks(closeIfOff)
                val sinceLevel = SystemClock.uptimeMillis() - lastLevelAt
                handler.postDelayed(closeIfOff, if (sinceLevel < 900L) 900L - sinceLevel + 300L else 300L)
            } else {
                handler.removeCallbacks(closeIfOff)
            }
        }

        override fun onTorchStrengthLevelChanged(cameraId: String, newStrengthLevel: Int) {
            if (cameraId != torchId || maxLevel <= 1) return
            if (view?.dragging != true && !ramping) level = newStrengthLevel / maxLevel.toFloat()
            view?.invalidate()
        }
    }

    @Volatile private var lastLevelAt = 0L

    /**
     * The system tile turns the torch on at full strength; an app only hears of it afterwards. The
     * main callback runs on the busy UI thread, which let the full-strength flash last a visible
     * moment before the fade-in started from the lowest step. This second callback runs on its
     * own urgent thread and only does that one thing: drop a fresh torch to the lowest step at
     * once. Everything else stays on the main thread.
     */
    private val fastThread by lazy {
        android.os.HandlerThread("BetterUiTorch", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    }
    @Volatile private var fastOn = false
    @Volatile private var dimmedNow = false
    private val fastDim = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId != torchId) return
            val was = fastOn
            fastOn = enabled
            if (!enabled || was || ramping || !fade() || maxLevel <= 1 || Build.VERSION.SDK_INT < 33) return
            // A strength change can make the torch report off and on again: not a new turn-on.
            if (SystemClock.uptimeMillis() - lastLevelAt < 900L) return
            if (SystemClock.uptimeMillis() - selfOnAt < 2_000L) return
            if (runCatching { camera.turnOnTorchWithStrengthLevel(cameraId, 1) }.isSuccess) dimmedNow = true
        }
    }

    private val autoClose = Runnable {
        // Never pull the card away from under a finger.
        if (view?.dragging == true) return@Runnable
        view?.close()
    }

    private val closeIfOff = Runnable {
        if (torchOn) return@Runnable
        val wasOn = isOn
        if (isOn) {
            isOn = false
            onTorchChanged?.invoke(false)
        }
        val v = view
        if (v != null && !v.dragging) v.close()
        // Turning it off gets its own pop-up too (tester, 2026-12-06: "no pop up at all when we
        // close the flashlight"). If the card was up it folds into the camera first.
        if (wasOn) handler.postDelayed({ if (!torchOn) service.onTorchOff() }, if (v != null) 420L else 0L)
    }

    fun start() {
        torchId ?: return
        maxLevel
        runCatching { camera.registerTorchCallback(fastDim, android.os.Handler(fastThread.looper)) }
        runCatching { camera.registerTorchCallback(callback, handler) }
    }

    fun stop() {
        runCatching { camera.unregisterTorchCallback(fastDim) }
        runCatching { fastThread.quitSafely() }
        runCatching { camera.unregisterTorchCallback(callback) }
        onCard = null
        view?.let { v -> runCatching { wm.removeViewImmediate(v) } }
        view = null
    }

    private fun gone() {
        if (view == null) return
        view = null
        onCard?.invoke(false)
    }

    private fun show() {
        if (view != null) {
            view?.reopen()
            return
        }
        if (maxLevel > 1 && Build.VERSION.SDK_INT >= 33) {
            torchId?.let { id -> runCatching { level = camera.getTorchStrengthLevel(id) / maxLevel.toFloat() } }
        }
        val (px, py, pr) = service.punchInfo()
        val cardW = (232 * dp).toInt()
        val cardH = (268 * dp).toInt()
        val top = (py - pr - 4 * dp).coerceAtLeast(4 * dp)
        val v = CardView(cardW, cardH, top)
        val screenW = service.resources.displayMetrics.widthPixels
        val lp = WindowManager.LayoutParams(
            cardW,
            (top + cardH).toInt(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (px - cardW / 2f).toInt().coerceIn(0, (screenW - cardW).coerceAtLeast(0))
            y = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }
        v.winX = lp.x
        v.originX = px - lp.x
        v.originY = py
        v.originR = pr
        if (runCatching { wm.addView(v, lp) }.isFailure) return
        view = v
        onCard?.invoke(true)
        handler.removeCallbacks(autoClose)
        handler.postDelayed(autoClose, CLOSE_MS)
    }

    private fun setLevel(f: Float) {
        handler.removeCallbacks(rampTick)
        ramping = false
        // On/off-only torches (Android 12 and older, or no strength control in the camera HAL)
        // stay at full: the beam shouldn't pretend to dim when the hardware can't.
        level = if (maxLevel > 1 && Build.VERSION.SDK_INT >= 33) f.coerceIn(0.05f, 1f) else 1f
        lastLevelAt = SystemClock.uptimeMillis()
        val id = torchId ?: return
        if (maxLevel > 1 && Build.VERSION.SDK_INT >= 33) {
            val l = (level * maxLevel).toInt().coerceIn(1, maxLevel)
            runCatching { camera.turnOnTorchWithStrengthLevel(id, l) }
        }
    }

    // ---- fade in / fade out -----------------------------------------------------------------
    // The torch has only the strength steps the phone reports (5 on a Galaxy S23+), so a fade
    // walks through them quickly; the card's beam fades smoothly on top of that.
    @Volatile private var ramping = false
    private var rampStep = 0
    private var rampTo = 0
    private var rampDone: (() -> Unit)? = null
    private val rampTick = object : Runnable {
        override fun run() {
            val id = torchId ?: return
            // Strength levels exist from Android 13; ramps only start there (see ramp callers).
            if (Build.VERSION.SDK_INT < 33) {
                ramping = false
                return
            }
            if (rampStep == rampTo) {
                ramping = false
                rampDone?.invoke()
                rampDone = null
                return
            }
            rampStep += if (rampTo > rampStep) 1 else -1
            runCatching { camera.turnOnTorchWithStrengthLevel(id, rampStep) }
            // The strength callback is ignored during a ramp, so [level] has to follow here. Left at
            // the lowest step after a fade-in, it made the next fade-out start (and end) there.
            level = rampStep / maxLevel.toFloat()
            handler.postDelayed(this, prefs.getInt(Prefs.FLASH_FADE_MS, 60).coerceIn(20, 200).toLong())
        }
    }

    private fun ramp(from: Int, to: Int, done: (() -> Unit)? = null) {
        handler.removeCallbacks(rampTick)
        if (maxLevel <= 1 || Build.VERSION.SDK_INT < 33 || from == to) {
            ramping = false
            done?.invoke()
            return
        }
        ramping = true
        rampStep = from
        rampTo = to
        rampDone = done
        handler.post(rampTick)
    }

    private fun fade() = prefs.getBoolean(Prefs.FLASH_FADE, true)

    /** Fades the torch down through its steps to the lowest, then turns it off. */
    private fun fadeOff() {
        val id = torchId ?: return
        if (!fade()) {
            runCatching { camera.setTorchMode(id, false) }
            return
        }
        // Start from what the torch is really at, not from what the card last drew.
        val drawn = (level * maxLevel).toInt()
        val now = (if (maxLevel > 1 && Build.VERSION.SDK_INT >= 33) {
            runCatching { camera.getTorchStrengthLevel(id) }.getOrDefault(drawn)
        } else drawn).coerceIn(1, maxLevel)
        ramp(now, 1) {
            level = 1f / maxLevel
            runCatching { camera.setTorchMode(id, false) }
        }
    }

    @SuppressLint("ViewConstructor")
    private inner class CardView(private val cardW: Int, private val cardH: Int, private val top: Float) :
        View(service), Choreographer.FrameCallback {
        var originX = 0f
        var originY = 0f
        var originR = 0f
        var dragging = false
        /** Drawn strength (0 = off), easing towards the torch's. */
        private var disp = 0f
        private val open = Spring(0f, epsilon = 0.002f).apply { tune(0.42f, 0.22f) }
        private var closing = false
        private var last = 0L
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val rect = RectF()
        private val clip = Path()
        private val beam = Path()
        private var downX = 0f
        private var downY = 0f
        private var downLevel = 0f

        // Liquid glass, the same as the control panel and the open pill: one frame of the screen
        // behind the card (screen capture glass), refracted by the panel glass shader.
        private var snap: android.graphics.Bitmap? = null
        private var waiting: (() -> Unit)? = null
        private val snapOwner = Any()
        private val rimShader = GlassShader()
        private val liveGlass = LiveGlass()
        /** Where the island was (card coords) when [snap] was taken; it is in that frame. */
        private val snapSelf = RectF()
        var winX = 0

        private fun markSelf() {
            if (!service.islandRectOnScreen(snapSelf)) {
                snapSelf.setEmpty()
                return
            }
            // The window sits at (winX, 0); it may not be laid out yet when this runs.
            snapSelf.offset(-winX.toFloat(), 0f)
        }

        init {
            open.target = 1f
        }

        private fun wantGlass() = PanelStyle.islandGlass && CaptureHub.running

        private fun grabGlass() {
            if (!wantGlass() || snap != null || waiting != null) return
            CaptureHub.frame?.let { f ->
                markSelf()
                snap = runCatching { f.copy(android.graphics.Bitmap.Config.ARGB_8888, false) }.getOrNull()?.let { PanelGlass.soften(it) }
                if (snap != null) {
                    invalidate()
                    return
                }
            }
            val l = object : () -> Unit {
                override fun invoke() {
                    CaptureHub.removeListener(this)
                    CaptureHub.want(snapOwner, false)
                    if (waiting !== this) return
                    waiting = null
                    val f = CaptureHub.frame ?: return
                    markSelf()
                    snap = runCatching { f.copy(android.graphics.Bitmap.Config.ARGB_8888, false) }.getOrNull()?.let { PanelGlass.soften(it) }
                    invalidate()
                }
            }
            waiting = l
            CaptureHub.addListener(l)
            CaptureHub.want(snapOwner, true)
        }

        override fun onDetachedFromWindow() {
            // Stability (2026-12-06): with the torch on, doFrame re-posts itself forever. When
            // the card was removed from outside (the service reconnecting, stop()) the loop kept
            // running on a detached view at the display's refresh rate until the process died.
            Choreographer.getInstance().removeFrameCallback(this)
            last = 0L
            waiting?.let {
                CaptureHub.removeListener(it)
                CaptureHub.want(snapOwner, false)
            }
            waiting = null
            snap = null
            super.onDetachedFromWindow()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            // A phone plays one vibration at a time: this tick used to cut off the long one of a
            // shake that turned the torch on.
            if (!ShakeSense.buzzing) performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            grabGlass()
            Choreographer.getInstance().postFrameCallback(this)
        }

        /** Runs the frame loop again (the drawn strength fades to the torch's). */
        fun kick() {
            Choreographer.getInstance().removeFrameCallback(this)
            Choreographer.getInstance().postFrameCallback(this)
        }

        fun reopen() {
            closing = false
            // Caught while folding away: it turns around from where it is.
            open.tune(0.42f, 0.22f)
            open.target = 1f
            handler.removeCallbacks(autoClose)
            if (!dragging) handler.postDelayed(autoClose, CLOSE_MS)
            kick()
        }

        fun close() {
            if (closing) return
            closing = true
            // Folds straight into the camera, no wobble around it.
            open.tune(0.32f, 0f)
            open.target = 0f
            handler.removeCallbacks(autoClose)
            kick()
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!isAttachedToWindow) return
            val now = SystemClock.uptimeMillis()
            val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceAtMost(0.05f)
            last = now
            // The drawn strength glides to the torch's, so on, off and every step fade.
            val want = if (torchOn) level else 0f
            disp += (want - disp) * (dt * 14f).coerceAtMost(1f)
            if (kotlin.math.abs(want - disp) < 0.003f) disp = want
            val moving = open.step(dt) or (disp != want)
            invalidate()
            if (closing && open.value <= 0.01f) {
                runCatching { wm.removeViewImmediate(this) }
                if (view === this) gone()
                return
            }
            // Keep drawing while it moves, and while the torch is on for the shimmering beam.
            if (moving || torchOn) Choreographer.getInstance().postFrameCallback(this) else last = 0L
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                close()
                return false
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x
                    downY = e.y
                    downLevel = level
                    dragging = false
                    handler.removeCallbacks(autoClose)
                }
                MotionEvent.ACTION_MOVE -> {
                    // Up for brighter, down for dimmer.
                    val dy = downY - e.y
                    if (!dragging && abs(dy) > 8 * dp) dragging = true
                    if (dragging) {
                        val before = (level * 10).toInt()
                        setLevel(downLevel + dy / (cardH * 0.6f))
                        if ((level * 10).toInt() != before) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging && e.actionMasked == MotionEvent.ACTION_UP) {
                        // Tap on the phone: torch off.
                        if (e.y > top + cardH * 0.62f) {
                            fadeOff()
                            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        }
                    }
                    dragging = false
                    handler.removeCallbacks(autoClose)
                    handler.postDelayed(autoClose, CLOSE_MS)
                }
            }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            val o = open.value.coerceIn(0f, 1.2f)
            if (o <= 0.001f) return
            val w = cardW.toFloat()
            val h = cardH.toFloat()
            // Grows out of the punch: scale about the camera.
            canvas.save()
            val s = 0.12f + 0.88f * o
            canvas.scale(s, s, originX, originY)
            rect.set(0f, top, w, top + h)
            val r = 58f * dp
            clip.reset()
            clip.addRoundRect(rect, r, r, Path.Direction.CW)
            canvas.clipPath(clip)
            // Live glass: the rim bends in the screen around the card, fresh every frame; the
            // middle is the screen from just before the card opened, never sampling where our
            // own island was then (no ghost of it).
            val glass = wantGlass() && snap != null && (
                liveGlass.draw(
                    canvas, this, rect, r, CaptureHub.frame, snap, originX, originY, originR,
                    PanelStyle.refract * 0.5f, PanelStyle.glassDim,
                    stillSelf = snapSelf.takeUnless { it.isEmpty }, stillSelfRadius = snapSelf.height() / 2f,
                ) || PanelGlass.drawBody(canvas, this, rect, r, PanelStyle.refract * 0.5f, PanelStyle.glassDim, from = snap)
            )
            // Over glass the dark body thins out so the screen shows through, like the panel.
            paint.shader = if (glass) {
                LinearGradient(0f, top, 0f, top + h, 0x66060608, 0x99141418.toInt(), Shader.TileMode.CLAMP)
            } else {
                LinearGradient(0f, top, 0f, top + h, 0xFF060608.toInt(), 0xFF141418.toInt(), Shader.TileMode.CLAMP)
            }
            canvas.drawRect(rect, paint)
            paint.shader = null

            val content = CoreUi.seg(o, 0.45f, 1f)
            val cx = w / 2f
            // The back of a phone, rising from the bottom edge: a column of camera lenses at the
            // top left and the LED flash beside them. The light comes out of that flash.
            val phoneW = 84f * dp
            val phoneTop = top + h * 0.64f
            val lensX = cx - phoneW / 2f + 17f * dp
            val lensY0 = phoneTop + 17f * dp
            val lensGap = 19f * dp
            val flashX = lensX + 19f * dp
            val flashY = lensY0
            val lv = disp
            val on = lv > 0.01f

            // Beam: a cone out of the flash that reaches higher and burns brighter with the level,
            // so it moves up and down with the finger.
            if (on && content > 0f) {
                val spread = Math.toRadians(22.0)
                val reach = h * (0.22f + 0.42f * lv)
                val t = SystemClock.uptimeMillis() / 900.0
                for ((i, tint) in intArrayOf(0xFF6FE7FF.toInt(), 0xFFFF6FD8.toInt(), Color.WHITE).withIndex()) {
                    // Two faint coloured cones a hair wider for the rainbow edge, then the white one.
                    val extra = if (i < 2) Math.toRadians(3.0 + i * 2.0) else 0.0
                    val a = (spread + extra).coerceAtMost(Math.PI / 2.2)
                    beam.reset()
                    beam.moveTo(flashX, flashY)
                    beam.lineTo(flashX - (reach * sin(a)).toFloat(), flashY - (reach * cos(a)).toFloat())
                    beam.quadTo(flashX, flashY - reach * 1.08f, flashX + (reach * sin(a)).toFloat(), flashY - (reach * cos(a)).toFloat())
                    beam.close()
                    val alpha = if (i < 2) (60 * content * (0.6f + 0.4f * sin(t + i).toFloat())).toInt() else (200 * content * (0.45f + 0.55f * lv)).toInt()
                    paint.shader = RadialGradient(
                        flashX, flashY, reach,
                        intArrayOf(Color.argb(alpha, Color.red(tint), Color.green(tint), Color.blue(tint)), Color.TRANSPARENT),
                        null, Shader.TileMode.CLAMP,
                    )
                    paint.blendMode = BlendMode.PLUS
                    canvas.drawPath(beam, paint)
                }
                paint.blendMode = null
                // Hot spot at the flash.
                paint.shader = RadialGradient(flashX, flashY, 40f * dp, intArrayOf(Color.argb((230 * content).toInt(), 255, 255, 255), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
                canvas.drawCircle(flashX, flashY, 40f * dp, paint)
                paint.shader = null
            }

            // Strength bar: vertical, along the right edge, filling from the bottom, with a sun
            // on top. It moves the same way as the finger.
            if (content > 0f) {
                val bx = w - 30f * dp
                val by0 = top + h * 0.58f
                val by1 = top + h * 0.2f
                stroke.shader = null
                stroke.strokeWidth = 6f * dp
                stroke.color = Color.argb((70 * content).toInt(), 255, 255, 255)
                canvas.drawLine(bx, by0, bx, by1, stroke)
                if (on) {
                    stroke.color = Color.argb((235 * content).toInt(), 255, 255, 255)
                    canvas.drawLine(bx, by0, bx, by0 + (by1 - by0) * lv.coerceIn(0.02f, 1f), stroke)
                }
                val sx = bx
                val sy = by1 - 16f * dp
                stroke.strokeWidth = 1.4f * dp
                stroke.color = Color.argb((200 * content).toInt(), 255, 255, 255)
                canvas.drawCircle(sx, sy, 3.6f * dp, stroke)
                for (k in 0 until 8) {
                    val a = k * Math.PI / 4
                    canvas.drawLine(
                        sx + (6f * dp * cos(a)).toFloat(), sy + (6f * dp * sin(a)).toFloat(),
                        sx + (8.2f * dp * cos(a)).toFloat(), sy + (8.2f * dp * sin(a)).toFloat(), stroke,
                    )
                }
            }

            // The phone's back: outline, glass, three lenses in a column and the flash.
            if (content > 0f) {
                rect.set(cx - phoneW / 2f, phoneTop, cx + phoneW / 2f, top + h + 40f * dp)
                paint.shader = LinearGradient(0f, phoneTop, 0f, top + h, Color.argb((70 * content).toInt(), 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                canvas.drawRoundRect(rect, 20f * dp, 20f * dp, paint)
                paint.shader = null
                stroke.strokeWidth = 3f * dp
                stroke.shader = null
                stroke.color = Color.argb((255 * content).toInt(), 255, 255, 255)
                canvas.drawRoundRect(rect, 20f * dp, 20f * dp, stroke)
                for (i in 0..2) {
                    val y = lensY0 + i * lensGap
                    val lr = 7.4f * dp
                    paint.color = Color.argb((255 * content).toInt(), 0, 0, 0)
                    canvas.drawCircle(lensX, y, lr, paint)
                    stroke.strokeWidth = 1.6f * dp
                    stroke.color = Color.argb((170 * content).toInt(), 255, 255, 255)
                    canvas.drawCircle(lensX, y, lr, stroke)
                    // Glass of the lens.
                    paint.color = Color.argb((60 * content).toInt(), 120, 150, 255)
                    canvas.drawCircle(lensX, y, lr * 0.45f, paint)
                }
                // LED flash: lit when the torch is on.
                val fr = 3.4f * dp
                paint.color = if (on) Color.argb((255 * content).toInt(), 255, 248, 225) else Color.argb((255 * content).toInt(), 70, 64, 52)
                canvas.drawCircle(flashX, flashY, fr, paint)
                stroke.strokeWidth = 1f * dp
                stroke.color = Color.argb((140 * content).toInt(), 255, 255, 255)
                canvas.drawCircle(flashX, flashY, fr, stroke)
            }
            canvas.restore()
            // Liquid glass rim on the card.
            canvas.save()
            canvas.scale(s, s, originX, originY)
            rect.set(0f, top, w, top + h)
            // Over glass, pure black around the camera so the real hole disappears into it.
            if (wantGlass() && snap != null) {
                canvas.save()
                canvas.clipPath(clip)
                // Solid over the camera, then a long soft fade into the glass.
                val solid = originR + 3f * dp
                val reach = originR + 34f * dp
                paint.shader = RadialGradient(
                    originX, originY, reach,
                    intArrayOf(Color.BLACK, Color.BLACK, Color.argb(150, 0, 0, 0), Color.argb(40, 0, 0, 0), Color.TRANSPARENT),
                    floatArrayOf(0f, solid / reach, (solid / reach + 1f) / 2f - 0.1f, 0.8f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(originX, originY, reach, paint)
                paint.shader = null
                canvas.restore()
            }
            if (wantGlass() && snap != null &&
                rimShader.draw(canvas, rect, r, dp, PanelStyle.rim, PanelStyle.reflect, PanelStyle.shadow, PanelStyle.refract)
            ) {
                canvas.restore()
                return
            }
            stroke.strokeWidth = 1.2f * dp
            stroke.color = Color.WHITE
            stroke.shader = LinearGradient(0f, top, 0f, top + h, Color.argb((90 * min(o, 1f)).toInt(), 255, 255, 255), 0x10FFFFFF, Shader.TileMode.CLAMP)
            rect.inset(0.6f * dp, 0.6f * dp)
            canvas.drawRoundRect(rect, r, r, stroke)
            stroke.shader = null
            canvas.restore()
        }
    }

    private companion object {
        const val CLOSE_MS = 3500L
    }
}
