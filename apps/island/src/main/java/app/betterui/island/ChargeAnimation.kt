/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import java.io.File

/**
 * Plays a short animation over everything when the charger goes in: a built-in one or the user's
 * own video. Off by default, and while it is off nothing is registered and no window exists.
 *
 * It only plays on a lit screen. In AOD the panel keeps the first frame it gets, so an animation
 * started there would freeze; plugged in with the screen off, it waits for the phone to light up.
 */
class ChargeAnimation(private val service: IslandAccessibilityService) {
    private val prefs = Prefs.get(service)
    private val handler = Handler(Looper.getMainLooper())
    private val wm = service.getSystemService(WindowManager::class.java)
    private val power = service.getSystemService(PowerManager::class.java)
    private var listening = false
    private var view: ChargeView? = null

    /** Plugged in with the screen off: play if it lights up before this. */
    private var waitUntil = 0L
    private var lastStart = -REPEAT_MS

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = CoreLog.guard(service, "charge animation") {
            val now = SystemClock.elapsedRealtime()
            when (i.action) {
                Intent.ACTION_POWER_CONNECTED -> if (power.isInteractive) play() else waitUntil = now + WAIT_MS
                Intent.ACTION_SCREEN_ON -> {
                    if (now < waitUntil) play()
                    waitUntil = 0L
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    waitUntil = 0L
                    view?.finish()
                }
                // Unlocked: the home screen or an app is waiting.
                Intent.ACTION_USER_PRESENT -> view?.finish()
                Intent.ACTION_SCREEN_OFF -> remove()
            }
        }
    }

    /** Settings changed. */
    fun refresh() {
        val want = Prefs.master(prefs) && prefs.getBoolean(Prefs.CHARGE_ON, false)
        if (want == listening) return
        if (want) {
            val f = IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            service.registerReceiver(receiver, f)
            listening = true
        } else {
            stop()
        }
    }

    fun stop() {
        if (listening) runCatching { service.unregisterReceiver(receiver) }
        listening = false
        waitUntil = 0L
        remove()
    }

    private fun play() {
        // A loose cable or a wireless pad connects several times in a row.
        val now = SystemClock.elapsedRealtime()
        if (now - lastStart < REPEAT_MS) return
        // Not over a sideways game or video, a call, or standby, which has its own charging look.
        if (service.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) return
        if (service.getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL) return
        if (StandbyActivity.current != null) return
        lastStart = now
        show()
    }

    /** Plays it now, whatever the charger says (the button in the settings). */
    fun preview() = CoreLog.guard(service, "charge animation") { show() }

    private fun show() {
        remove()
        val video = videoFile(service).takeIf { prefs.getString(Prefs.CHARGE_STYLE, null) == Prefs.CHARGE_VIDEO && it.exists() }
        val v = ChargeView(service, video) { if (view === it) remove() }
        val locked = service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        // A video hides what is under it, so there a tap ends the video instead of pressing
        // something unseen. On the lock screen touches always go through, or it couldn't be unlocked.
        val touchable = video != null && !locked
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
            PixelFormat.TRANSLUCENT,
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            windowAnimations = 0
        }
        wm.addView(v, lp)
        view = v
        // Whatever happens to its frames or its video, it never stays.
        handler.postDelayed(giveUp, (if (video != null) MAX_VIDEO_MS else (v.seconds * 1000).toLong()) + 1_000L)
        AodLog.log(service, "charge: playing ${if (video != null) "video" else "built-in"} locked=$locked")
    }

    private val giveUp = Runnable { remove() }

    private fun remove() {
        handler.removeCallbacks(giveUp)
        val v = view ?: return
        view = null
        v.release()
        runCatching { wm.removeViewImmediate(v) }
    }

    companion object {
        private const val WAIT_MS = 3_000L
        private const val REPEAT_MS = 5_000L

        /** A longer video is cut off here. */
        const val MAX_VIDEO_MS = 10_000L

        /** About ten seconds of a phone's own Full HD video. */
        const val MAX_VIDEO_BYTES = 32L * 1024 * 1024

        fun videoFile(context: Context) = File(context.filesDir, "charge_video.mp4")

        /** Copies the user's video in; it never leaves the phone. Anything that isn't a video is refused first. */
        fun importVideo(context: Context, uri: Uri): SafeImport.Result {
            SafeImport.cleanStale(context)
            val size = SafeImport.sizeOf(context, uri)
            if (size != null && size > MAX_VIDEO_BYTES) return SafeImport.Result.TOO_LARGE
            if (!isVideo(context, uri)) return SafeImport.Result.FAILED
            return SafeImport.copyVideo(context, uri, videoFile(context), MAX_VIDEO_BYTES)
        }

        private fun isVideo(context: Context, uri: Uri): Boolean {
            val r = MediaMetadataRetriever()
            return try {
                r.setDataSource(context, uri)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            } catch (e: RuntimeException) {
                false
            } finally {
                runCatching { r.release() }
            }
        }

        /** The battery level now, 0..1. */
        fun level(context: Context): Float =
            (context.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 50).coerceIn(0, 100) / 100f
    }
}

/** What the overlay window holds: the video (if any) and, over it, the drawn part. */
@SuppressLint("ViewConstructor")
class ChargeView(context: Context, video: File?, private val onDone: (ChargeView) -> Unit) : FrameLayout(context), Choreographer.FrameCallback {
    private val prefs = Prefs.get(context)
    private val scene = ChargeScene(resources.displayMetrics.density).apply {
        style = prefs.getString(Prefs.CHARGE_STYLE, Prefs.CHARGE_LIQUID) ?: Prefs.CHARGE_LIQUID
        color = ChargeScene.color(prefs, style)
        showPercent = prefs.getBoolean(Prefs.CHARGE_PERCENT, true)
        level = ChargeAnimation.level(context)
    }
    private val player = video?.let { f ->
        AodVideoView(context, f, loop = false, log = { AodLog.log(context, "charge: $it") }, onEnd = { finish() })
    }
    private val drawn = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (player == null) scene.draw(canvas, w, h, clock) else if (scene.showPercent) scene.percent(canvas, w / 2f, h * 0.84f, w * 0.13f, 1f)
        }
    }

    /** How long the drawn animation takes. */
    val seconds get() = scene.seconds

    private var from = 0L
    private var clock = 0f
    private var ending = false

    init {
        contentDescription = tr(R.string.charge_animation)
        player?.let { addView(it, LayoutParams(-1, -1)) }
        addView(drawn, LayoutParams(-1, -1))
        if (player != null) {
            alpha = 0f
            setOnClickListener { finish() }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (player != null) {
            animate().alpha(1f).setDuration(300L).start()
            postDelayed(cut, ChargeAnimation.MAX_VIDEO_MS - FADE_MS)
        } else {
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val cut = Runnable { finish() }

    override fun doFrame(now: Long) {
        if (!isAttachedToWindow) return
        if (from == 0L) from = now
        clock = (now - from) / 1e9f
        if (clock >= scene.seconds) {
            onDone(this)
            return
        }
        drawn.invalidate()
        Choreographer.getInstance().postFrameCallback(this)
    }

    /** Fades out and goes, also when it isn't over yet. */
    fun finish() {
        if (ending) return
        ending = true
        animate().alpha(0f).setDuration(FADE_MS).withEndAction { onDone(this) }.start()
    }

    fun release() {
        removeCallbacks(cut)
        animate().cancel()
        Choreographer.getInstance().removeFrameCallback(this)
        player?.release()
    }

    private companion object {
        const val FADE_MS = 350L
    }
}
