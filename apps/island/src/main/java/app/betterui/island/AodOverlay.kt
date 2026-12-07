/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.FrameLayout
import java.io.File
import kotlin.math.max

/**
 * Full-screen AOD image. The island's windows are accessibility overlays, and those stay on screen
 * over Always On Display, which is why the album cover shows there. This puts a picture the user
 * chose in such a window, only while the display is dozing (AOD), never while the phone is in use.
 * The system AOD keeps doing the clock, dimming and refresh rate.
 *
 * Safety, while this is in beta:
 * - The window never takes touches, so even if it were stuck on screen the phone stays usable.
 * - It's removed the moment the display turns on, the phone becomes interactive or is unlocked, and
 *   a check every second while it's shown removes it if any of that was missed.
 * - Emergency stop: press volume down three times quickly; it turns the feature off. A notification
 *   with a Stop button stays while the feature is on, and the settings page has a Stop button.
 */
class AodOverlay(private val service: IslandAccessibilityService) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val dm = service.getSystemService(DisplayManager::class.java)
    private val pm = service.getSystemService(PowerManager::class.java)
    private val km = service.getSystemService(KeyguardManager::class.java)
    private val prefs = Prefs.get(service)
    private val handler = Handler(Looper.getMainLooper())
    private var root: FrameLayout? = null
    /** Pictures fading out after hide(fade = true), until they are removed. */
    private val fading = mutableSetOf<android.view.View>()
    private var image: AodImageView? = null
    private var loadedVersion = -1L
    private var shownAt = 0L
    private val volumePresses = LongArray(3)

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            log("display " + AodLog.state(dm.getDisplay(Display.DEFAULT_DISPLAY)?.state) + " interactive=" + pm.isInteractive)
            update()
        }
    }

    /**
     * Runs every second while the phone isn't in use: shows the picture once the display has
     * settled into AOD (display-state callbacks alone were missed after a wake to the lock screen),
     * takes it down if anything says the phone is in use, and nudges it a little each minute.
     */
    private val check = object : Runnable {
        override fun run() {
            update()
            if (root != null && SystemClock.uptimeMillis() - shownAt > fadeMs() + 200L) settle.run()
            root?.let { r ->
                val step = ((SystemClock.elapsedRealtime() - shownAtReal) / 60_000L).toInt()
                if (!prefs.getBoolean(Prefs.AOD_SHIFT, true)) {
                    r.translationX = 0f
                    r.translationY = 0f
                    return@let
                }
                // Burn-in care: a few pixels, round and round.
                val dp = service.resources.displayMetrics.density
                r.translationX = ((step % 5) - 2) * 1.5f * dp
                r.translationY = (((step / 5) % 5) - 2) * 1.5f * dp
            }
            if (!pm.isInteractive && enabled) handler.postDelayed(this, 1000L)
        }
    }

    /**
     * Keeps the CPU up for a moment after the screen goes off. Straight from an app or the home
     * screen the phone could fall asleep before the display settled into AOD, so the picture
     * only came on after the next wake and sleep. A super wallpaper's AOD part also needs the
     * CPU for its few seconds of video.
     */
    private val wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BetterUi:aod").apply { setReferenceCounted(false) }

    /** The screen went off: start watching for AOD. */
    fun arm() {
        timedOut = false
        if (prefs.getString(Prefs.AOD_LEVEL, Prefs.AOD_MID) == Prefs.AOD_AUTO) readLight()
        log("screen off: enabled=$enabled kind=$kind file=${mediaFile(service).exists()} display=" + AodLog.state(dm.getDisplay(Display.DEFAULT_DISPLAY)?.state))
        if (enabled) runCatching { wake.acquire(4_000L) }
        handler.removeCallbacks(check)
        handler.post(check)
        // The display can take a moment to reach AOD; look again quickly instead of a second later.
        handler.postDelayed({ update() }, 150L)
        handler.postDelayed({ update() }, 500L)
    }

    private val sensors = service.getSystemService(android.hardware.SensorManager::class.java)
    private var lightListener: android.hardware.SensorEventListener? = null

    /**
     * Auto brightness: one reading of the light sensor as the screen goes off picks the level.
     * Once AOD is on the panel keeps its first frame, so the level can't follow the room later;
     * if the reading lands after the picture went up, the picture is put up again at the new level.
     */
    private fun readLight() {
        val sm = sensors ?: return
        val sensor = sm.getDefaultSensor(android.hardware.Sensor.TYPE_LIGHT) ?: return
        lightListener?.let { sm.unregisterListener(it) }
        val l = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(e: android.hardware.SensorEvent) {
                sm.unregisterListener(this)
                if (lightListener === this) lightListener = null
                val a = Prefs.alphaForLux(e.values[0])
                log("light ${e.values[0]} lux -> ${(a * 100).toInt()}%")
                if (a == Prefs.autoAlpha) return
                Prefs.autoAlpha = a
                // Put the picture up again at the new level without a gap: the new window first,
                // the old one only after the new one drew. Taking the old one down first let the
                // stock AOD blink through (the flicker going into AOD with Auto brightness).
                if (root != null) restack()
            }

            override fun onAccuracyChanged(s: android.hardware.Sensor, a: Int) = Unit
        }
        lightListener = l
        sm.registerListener(l, sensor, android.hardware.SensorManager.SENSOR_DELAY_FASTEST, handler)
        // Give up after a moment so the sensor never stays on.
        handler.postDelayed({ if (lightListener === l) { sm.unregisterListener(l); lightListener = null } }, 1500L)
    }

    private fun fadeMs() = prefs.getInt(Prefs.AOD_FADE, 450).coerceIn(0, 3000).toLong()

    /** The fade in ran (or should have): make sure the picture ended at full strength. */
    private val settle = Runnable {
        root?.let { r ->
            val target = Prefs.aodAlpha(prefs)
            if (r.alpha != target) {
                log("fade-in stalled at alpha=${r.alpha}, forced to $target")
                r.animate().cancel()
                r.alpha = target
            }
        }
    }

    val enabled get() = Prefs.master(prefs) && prefs.getBoolean(Prefs.AOD_ENABLED, false) && prefs.getBoolean(Prefs.AOD_ACK, false) && mediaFile(service).exists()

    /** The timeout took the picture down; it stays down until the next screen off. */
    private var timedOut = false
    private var shownAtReal = 0L

    private fun timeoutIntent() = PendingIntent.getBroadcast(
        service, 1, Intent(service, AodTimeoutReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun scheduleTimeout() {
        val am = service.getSystemService(android.app.AlarmManager::class.java) ?: return
        am.cancel(timeoutIntent())
        if (!prefs.getBoolean(Prefs.AOD_TIMEOUT_ON, false)) return
        val ms = prefs.getInt(Prefs.AOD_TIMEOUT, 30).coerceIn(1, 240) * 60_000L
        // An alarm, not a timer: the CPU sleeps during AOD and timers stop with it.
        runCatching { am.setAndAllowWhileIdle(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + ms, timeoutIntent()) }
    }

    private fun cancelTimeout() {
        runCatching { service.getSystemService(android.app.AlarmManager::class.java)?.cancel(timeoutIntent()) }
    }

    /** The timeout alarm fired. */
    fun onTimeout() {
        if (root == null) return
        log("timeout: picture taken off AOD")
        timedOut = true
        hide()
    }

    private val kind get() = prefs.getString(Prefs.AOD_KIND, Prefs.AOD_KIND_IMAGE) ?: Prefs.AOD_KIND_IMAGE
    private val isVideo get() = kind != Prefs.AOD_KIND_IMAGE
    private var video: AodVideoView? = null
    private var shownKey = ""

    fun start() {
        // AOD videos are gone (the system shows no new frames during AOD); fall back to the picture.
        if (kind == Prefs.AOD_KIND_VIDEO) prefs.edit().putString(Prefs.AOD_KIND, Prefs.AOD_KIND_IMAGE).apply()
        dm.registerDisplayListener(displayListener, handler)
        log("service started")
        refresh()
    }

    private fun log(msg: String) = AodLog.log(service, msg)

    /**
     * The super wallpaper is set and the user never picked other AOD media: AOD plays its
     * opening without any extra tap.
     */
    private fun autoLink() {
        if (prefs.getBoolean(Prefs.AOD_USER_PICKED, false) || kind == Prefs.AOD_KIND_SUPER) return
        if (!SuperWallpaperService.videoFile(service).exists()) return
        val active = runCatching {
            android.app.WallpaperManager.getInstance(service).wallpaperInfo?.packageName == service.packageName
        }.getOrDefault(false)
        if (!active) return
        log("auto-linked AOD to the super wallpaper")
        prefs.edit().putString(Prefs.AOD_KIND, Prefs.AOD_KIND_SUPER).apply()
    }

    fun stop() {
        runCatching { dm.unregisterDisplayListener(displayListener) }
        // Nothing may outlive the service: the wake lock, the light sensor, the timeout alarm
        // and any pending check (which could put the overlay back up).
        runCatching { if (wake.isHeld) wake.release() }
        lightListener?.let { l -> runCatching { sensors?.unregisterListener(l) } }
        lightListener = null
        cancelTimeout()
        hide()
        handler.removeCallbacksAndMessages(null)
        // A picture still fading out lost its safety removal with the line above: take it down
        // now, so no full-screen window outlives the service.
        fading.toList().forEach { f ->
            f.animate().cancel()
            runCatching { if (f.isAttachedToWindow) wm.removeViewImmediate(f) }
        }
        fading.clear()
        notify(false)
        decoder.shutdown()
    }

    /** Settings changed: re-evaluate (and reload the picture if it changed). */
    fun refresh() {
        autoLink()
        // Pull the still frame out of the video ahead of time, off the main thread: decoding a
        // video frame takes long enough to stutter the settings screen (and used to run on it).
        if (kind == Prefs.AOD_KIND_SUPER && pm.isInteractive) {
            runCatching { decoder.execute { runCatching { superStill() } } }
        }
        loadedVersion = -1L
        ensureImage()
        root?.let { it.animate().cancel(); it.alpha = Prefs.aodAlpha(prefs) }
        notify(enabled)
        service.setKeyFilter(prefs.getBoolean(Prefs.AOD_ENABLED, false))
        update()
        if (!pm.isInteractive) arm()
    }

    /**
     * AOD is on its way as soon as the phone stops being interactive, while the display isn't
     * fully off. The display state alone settles into "doze" only later (and its callback can be
     * late while the CPU sleeps), which made the picture lag a few seconds after a re-lock.
     */
    private fun inAod(): Boolean {
        if (pm.isInteractive) return false
        val state = dm.getDisplay(Display.DEFAULT_DISPLAY)?.state ?: return false
        return state != Display.STATE_OFF && state != Display.STATE_UNKNOWN
    }

    private var lastDecision = ""

    /** The display state the picture was put up in. */
    private var shownInState = Display.STATE_UNKNOWN

    private fun dozing(s: Int) = s == Display.STATE_DOZE || s == Display.STATE_DOZE_SUSPEND

    fun update() {
        val want = enabled && inAod() && !timedOut
        val state = dm.getDisplay(Display.DEFAULT_DISPLAY)?.state ?: Display.STATE_UNKNOWN
        val decision = "show=$want display=" + AodLog.state(state) + " interactive=" + pm.isInteractive
        if (decision != lastDecision) {
            lastDecision = decision
            log("update: $decision")
        }
        if (!want) {
            hide(fade = true)
            return
        }
        // Put up while the screen was still on (straight from an app or home): the system adds its
        // own AOD window after that and can end up on top of ours. Once AOD is really on, put the
        // picture up again so it's the newest window.
        if (root != null && dozing(state) && !dozing(shownInState)) {
            log("restack: shown in " + AodLog.state(shownInState) + ", now " + AodLog.state(state))
            restack()
            return
        }
        show()
    }

    /**
     * Puts the picture up again as the newest window, without a gap. This used to take the old
     * window down first and then add the new one: for a frame or two nothing of ours was on screen
     * (the stock AOD showed through), and the new window came in at full strength while the old one
     * was still part way through its fade-in. That blink and jump was the flicker going into AOD.
     * Now the new window goes up first and the old one is only removed once the new one has drawn.
     */
    private fun restack() {
        val old = root ?: return show()
        val oldVideo = video
        old.animate().cancel()
        // The new window carries on from where the old one's fade had got to, not from dark.
        val from = old.alpha
        root = null
        image = null
        video = null
        handler.removeCallbacks(settle)
        show(startAlpha = from)
        val fresh = root
        val drop = Runnable {
            oldVideo?.release()
            runCatching { if (old.isAttachedToWindow) wm.removeViewImmediate(old) }
        }
        if (fresh == null) {
            drop.run()
            return
        }
        var done = false
        val once = Runnable {
            if (done) return@Runnable
            done = true
            drop.run()
        }
        // The new window's first frame reached the screen: the old one can go.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { fresh.viewTreeObserver.registerFrameCommitCallback { handler.post(once) } }
        }
        // Frames are scarce in AOD: never keep two pictures for long.
        handler.postDelayed(once, 250L)
    }

    /**
     * Takes the picture down. [fade] (screen on, AOD to lock screen) fades it into the light over
     * a moment; without it (emergency stop) it goes at once. Either way it never takes touches.
     */
    fun hide(fade: Boolean = false) {
        if (pm.isInteractive) {
            timedOut = false
            cancelTimeout()
            handler.removeCallbacks(check)
            runCatching { if (wake.isHeld) wake.release() }
        }
        handler.removeCallbacks(settle)
        val r = root ?: return
        log("hide fade=$fade")
        root = null
        image = null
        val v = video
        video = null
        if (fade && r.isAttachedToWindow) {
            r.animate().cancel()
            val out = fadeMs()
            fading.add(r)
            r.animate().alpha(0f).setDuration(out).withEndAction {
                v?.release()
                fading.remove(r)
                runCatching { wm.removeViewImmediate(r) }
            }.start()
            // Safety: gone even if the animation never runs.
            handler.postDelayed({
                v?.release()
                fading.remove(r)
                runCatching { if (r.isAttachedToWindow) wm.removeViewImmediate(r) }
            }, out + 300L)
            return
        }
        v?.release()
        runCatching { wm.removeViewImmediate(r) }
    }

    private fun show(startAlpha: Float = 0f) {
        val key = kind + prefs.getLong(Prefs.AOD_IMAGE_VERSION, 0L) + "/" + prefs.getLong(Prefs.SUPER_VERSION, 0L) + "/" + prefs.getInt(Prefs.SUPER_AOD, 15)
        if (root != null && key != shownKey) hide()
        if (root != null) {
            ensureImage()
            return
        }
        shownKey = key
        val r = FrameLayout(service)
        r.setBackgroundColor(Color.TRANSPARENT)
        if (kind == Prefs.AOD_KIND_SUPER) {
            // The panel stops taking new frames once AOD is on, so a video would freeze on its first
            // frame. AOD holds the exact frame the lock screen starts from instead; waking plays on.
            val iv = AodImageView(service)
            iv.bitmap = superStill()
            r.addView(iv, FrameLayout.LayoutParams(-1, -1))
            image = iv
        } else if (isVideo) {
            val vv = AodVideoView(service, videoFile(service)) { log(it) }
            r.addView(vv, FrameLayout.LayoutParams(-1, -1))
            video = vv
        } else {
            val iv = AodImageView(service)
            r.addView(iv, FrameLayout.LayoutParams(-1, -1))
            image = iv
        }
        r.alpha = Prefs.aodAlpha(prefs)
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
        }
        // Fades in from dark as AOD comes on.
        val target = r.alpha
        r.alpha = startAlpha.coerceIn(0f, target)
        val added = runCatching { wm.addView(r, lp) }
        shownInState = dm.getDisplay(Display.DEFAULT_DISPLAY)?.state ?: Display.STATE_UNKNOWN
        log("show kind=$kind added=${added.isSuccess} display=" + AodLog.state(shownInState) + (added.exceptionOrNull()?.let { " error=$it" } ?: ""))
        if (added.isFailure) return
        // Once the display is in AOD the panel keeps the first frame it got and ignores later ones,
        // so a fade started there froze at invisible (a 0 ms fade worked). Fade only while the
        // screen is still on; in AOD, appear at full strength in one frame.
        if (shownInState == Display.STATE_ON && fadeMs() > 0 && r.alpha < target) {
            val left = if (target > 0f) (1f - r.alpha / target) else 1f
            r.animate().alpha(target).setDuration((fadeMs() * left).toLong().coerceAtLeast(1L)).start()
        } else {
            r.alpha = target
        }
        root = r
        // Frames can be scarce while the display settles into AOD; never leave it faded out.
        handler.removeCallbacks(settle)
        handler.postDelayed(settle, fadeMs() + 120L)
        loadedVersion = -1L
        ensureImage()
        shownAt = SystemClock.uptimeMillis()
        shownAtReal = SystemClock.elapsedRealtime()
        scheduleTimeout()
        handler.removeCallbacks(check)
        handler.postDelayed(check, 1000L)
    }

    @Volatile private var stillKey = ""
    @Volatile private var still: Bitmap? = null
    private val decoder = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "BetterUiAodStill").apply { isDaemon = true }
    }

    /**
     * The super wallpaper's frame at the AOD point, which is where the lock screen carries on.
     * Runs on the decoder thread ahead of time; show() only finds it ready (or, the first time
     * after a change, waits for it).
     */
    @Synchronized
    private fun superStill(): Bitmap? {
        val key = "" + prefs.getLong(Prefs.SUPER_VERSION, 0L) + "/" + prefs.getInt(Prefs.SUPER_AOD, 15)
        if (key == stillKey && still != null) return still
        val file = SuperWallpaperService.videoFile(service)
        val r = android.media.MediaMetadataRetriever()
        still = runCatching {
            r.setDataSource(file.path)
            val dur = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val split = prefs.getInt(Prefs.SUPER_SPLIT, 50).coerceIn(5, 95) / 100f
            val at = minOf(prefs.getInt(Prefs.SUPER_AOD, 15).coerceIn(0, 90) / 100f, split - 0.03f).coerceAtLeast(0f)
            r.getFrameAtTime((dur * at * 1000f).toLong(), android.media.MediaMetadataRetriever.OPTION_CLOSEST)
        }.getOrNull()
        runCatching { r.release() }
        stillKey = key
        log("AOD still frame " + if (still != null) "${still!!.width}x${still!!.height}" else "failed")
        return still
    }

    private fun ensureImage() {
        val iv = image ?: return
        if (kind == Prefs.AOD_KIND_SUPER) {
            iv.size = prefs.getInt(Prefs.AOD_SIZE, 100) / 100f
            iv.invalidate()
            return
        }
        val version = prefs.getLong(Prefs.AOD_IMAGE_VERSION, 0L)
        if (version != loadedVersion) {
            loadedVersion = version
            iv.bitmap = runCatching { BitmapFactory.decodeFile(imageFile(service).path) }.getOrNull()
        }
        iv.size = prefs.getInt(Prefs.AOD_SIZE, 100) / 100f
        iv.invalidate()
    }

    /** Emergency stop: volume down three times within 1.5 s. Never eats the key. */
    fun onKey(e: KeyEvent): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN || e.action != KeyEvent.ACTION_DOWN || e.repeatCount != 0) return false
        val now = SystemClock.uptimeMillis()
        volumePresses[0] = volumePresses[1]
        volumePresses[1] = volumePresses[2]
        volumePresses[2] = now
        if (volumePresses[0] != 0L && now - volumePresses[0] < 1500L && prefs.getBoolean(Prefs.AOD_ENABLED, false)) {
            emergencyStop(service)
            volumePresses.fill(0L)
        }
        return false
    }

    private fun notify(on: Boolean) {
        val nm = service.getSystemService(NotificationManager::class.java)
        if (!on) {
            nm.cancel(NOTIFICATION_ID)
            return
        }
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Fullscreen AOD (beta)", NotificationManager.IMPORTANCE_MIN))
        val stop = PendingIntent.getBroadcast(
            service, 0, Intent(service, AodStopReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(service, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setContentTitle("Fullscreen AOD is on (beta)")
            .setContentText("Emergency stop: press volume down 3 times, or tap Stop")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, n) }
    }

    companion object {
        private const val CHANNEL = "aod_image"
        private const val NOTIFICATION_ID = 4107

        fun imageFile(context: Context) = File(context.filesDir, "aod_image.png")
        fun videoFile(context: Context) = File(context.filesDir, "aod_video.mp4")

        /** The file for the chosen kind (picture or video). */
        fun mediaFile(context: Context): File = when (Prefs.get(context).getString(Prefs.AOD_KIND, Prefs.AOD_KIND_IMAGE)) {
            Prefs.AOD_KIND_VIDEO -> videoFile(context)
            Prefs.AOD_KIND_SUPER -> SuperWallpaperService.videoFile(context)
            else -> imageFile(context)
        }

        /** A picked picture. Videos aren't taken: the system shows no new frames during AOD. */
        fun importMedia(context: Context, uri: Uri): Boolean {
            val type = context.contentResolver.getType(uri).orEmpty()
            if (type.startsWith("video/")) return false
            if (!importImage(context, uri)) return false
            Prefs.get(context).edit().putString(Prefs.AOD_KIND, Prefs.AOD_KIND_IMAGE).putBoolean(Prefs.AOD_USER_PICKED, true).apply()
            return true
        }

        /** Turns the feature off and takes the picture down at once. */
        fun emergencyStop(context: Context) {
            Prefs.get(context).edit().putBoolean(Prefs.AOD_ENABLED, false).putBoolean(Prefs.AOD_ACK, false).commit()
            IslandAccessibilityService.instance?.aodOverlay?.let {
                it.hide()
                it.refresh()
            }
        }

        /** Copies a picked image, scaled to the screen, as the AOD picture. */
        fun importImage(context: Context, uri: Uri): Boolean = runCatching {
            val dm = context.resources.displayMetrics
            val w = minOf(dm.widthPixels, dm.heightPixels)
            val h = max(dm.widthPixels, dm.heightPixels)
            // ImageDecoder applies the photo's EXIF rotation, so portrait stays portrait.
            val src = android.graphics.ImageDecoder.decodeBitmap(
                android.graphics.ImageDecoder.createSource(context.contentResolver, uri),
            ) { decoder, info, _ ->
                decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                val s = max(w / info.size.width.toFloat(), h / info.size.height.toFloat()).coerceAtMost(1f)
                if (s < 1f) decoder.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
            }
            val r = SafeImport.write(imageFile(context)) { src.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (r != SafeImport.Result.OK) return false
            Prefs.get(context).edit().putLong(Prefs.AOD_IMAGE_VERSION, System.currentTimeMillis()).apply()
            true
        }.getOrDefault(false)
    }
}

/** The AOD timeout alarm. */
class AodTimeoutReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        IslandAccessibilityService.instance?.aodOverlay?.onTimeout()
    }
}

/** The notification's Stop button. */
class AodStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = AodOverlay.emergencyStop(context)
}

/** The AOD picture: fills the screen (or a centred share of its width), keeping its proportions. */
class AodImageView(context: Context) : android.view.View(context) {
    var bitmap: Bitmap? = null
    var size = 1f
    private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val dst = android.graphics.RectF()

    override fun onDraw(canvas: android.graphics.Canvas) {
        val b = bitmap ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        val s = if (size >= 0.999f) max(vw / b.width, vh / b.height) else minOf(vw * size / b.width, vh / b.height)
        val dw = b.width * s
        val dh = b.height * s
        dst.set((vw - dw) / 2f, (vh - dh) / 2f, (vw + dw) / 2f, (vh + dh) / 2f)
        canvas.drawBitmap(b, null, dst, paint)
    }
}

/**
 * An AOD video: muted, centre-cropped to fill the screen. A plain AOD video loops. A super
 * wallpaper's AOD part plays once from the start to [stopAt] (a share of the video) and holds that
 * frame, which is where the lock screen carries on. It plays only while the overlay is up (AOD)
 * and is released the moment the overlay goes, so it costs nothing otherwise.
 */
class AodVideoView(
    context: Context,
    private val file: File,
    private val loop: Boolean = true,
    private val stopAt: Float = -1f,
    private val log: (String) -> Unit = {},
) : android.view.TextureView(context), android.view.TextureView.SurfaceTextureListener {
    private var player: android.media.MediaPlayer? = null
    private var surface: android.view.Surface? = null
    private var stopMs = -1
    /** Frames that reached the screen; tells whether the display takes new frames during AOD. */
    private var frames = 0
    private val watch = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (runCatching { p.isPlaying && p.currentPosition >= stopMs }.getOrDefault(false)) {
                runCatching { p.pause() }
                log("AOD video held at ${runCatching { p.currentPosition }.getOrDefault(-1)} ms after $frames frames")
                return
            }
            if (runCatching { p.isPlaying }.getOrDefault(false)) postDelayed(this, 16L)
        }
    }

    init {
        surfaceTextureListener = this
        isOpaque = false
    }

    override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
        val sf = android.view.Surface(st)
        surface = sf
        player = runCatching {
            android.media.MediaPlayer().apply {
                setOnErrorListener { _, what, extra -> log("AOD video error $what/$extra"); false }
                setDataSource(file.path)
                setSurface(sf)
                isLooping = loop
                setVolume(0f, 0f)
                setOnVideoSizeChangedListener { _, vw, vh -> crop(vw, vh) }
                setOnPreparedListener { p ->
                    if (stopAt < 0f) {
                        p.start()
                        return@setOnPreparedListener
                    }
                    stopMs = (p.duration * stopAt).toInt()
                    log("AOD video ready: ${p.duration} ms, AOD part to $stopMs ms")
                    if (stopMs <= 40) {
                        // No AOD part: just the first frame.
                        p.seekTo(0L, android.media.MediaPlayer.SEEK_CLOSEST)
                    } else {
                        p.start()
                        post(watch)
                    }
                }
                prepareAsync()
            }
        }.getOrNull()
    }

    private fun crop(vw: Int, vh: Int) {
        if (vw <= 0 || vh <= 0 || width == 0 || height == 0) return
        // The surface is stretched to the view; scale back to the video's shape, then cover.
        val sx = width.toFloat() / vw
        val sy = height.toFloat() / vh
        val s = max(sx, sy)
        val m = Matrix()
        m.setScale(vw * s / width, vh * s / height, width / 2f, height / 2f)
        setTransform(m)
    }

    fun release() {
        removeCallbacks(watch)
        if (player != null) log("AOD video released after $frames frames")
        runCatching { player?.release() }
        player = null
        surface?.release()
        surface = null
    }

    override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) = Unit
    override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
        release()
        return true
    }
    override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {
        frames++
    }
}
