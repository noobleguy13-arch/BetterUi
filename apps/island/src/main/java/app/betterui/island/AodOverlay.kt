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
    private var image: AodImageView? = null
    private var loadedVersion = -1L
    private var shownAt = 0L
    private val volumePresses = LongArray(3)

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) update()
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
            root?.let { r ->
                val step = ((SystemClock.uptimeMillis() - shownAt) / 60_000L).toInt()
                // Burn-in care: a few pixels, round and round.
                val dp = service.resources.displayMetrics.density
                r.translationX = ((step % 5) - 2) * 1.5f * dp
                r.translationY = (((step / 5) % 5) - 2) * 1.5f * dp
            }
            if (!pm.isInteractive && enabled) handler.postDelayed(this, 1000L)
        }
    }

    /** The screen went off: start watching for AOD. */
    fun arm() {
        handler.removeCallbacks(check)
        handler.post(check)
    }

    val enabled get() = prefs.getBoolean(Prefs.AOD_ENABLED, false) && mediaFile(service).exists()

    private val isVideo get() = prefs.getString(Prefs.AOD_KIND, Prefs.AOD_KIND_IMAGE) == Prefs.AOD_KIND_VIDEO
    private var video: AodVideoView? = null
    private var shownKey = ""

    fun start() {
        dm.registerDisplayListener(displayListener, handler)
        refresh()
    }

    fun stop() {
        dm.unregisterDisplayListener(displayListener)
        hide()
        notify(false)
    }

    /** Settings changed: re-evaluate (and reload the picture if it changed). */
    fun refresh() {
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

    fun update() {
        if (enabled && inAod()) show() else hide(fade = true)
    }

    /**
     * Takes the picture down. [fade] (screen on, AOD to lock screen) fades it into the light over
     * a moment; without it (emergency stop) it goes at once. Either way it never takes touches.
     */
    fun hide(fade: Boolean = false) {
        if (pm.isInteractive) handler.removeCallbacks(check)
        val r = root ?: return
        root = null
        image = null
        val v = video
        video = null
        if (fade && r.isAttachedToWindow) {
            r.animate().cancel()
            r.animate().alpha(0f).setDuration(FADE_OUT_MS).withEndAction {
                v?.release()
                runCatching { wm.removeViewImmediate(r) }
            }.start()
            // Safety: gone even if the animation never runs.
            handler.postDelayed({
                v?.release()
                runCatching { if (r.isAttachedToWindow) wm.removeViewImmediate(r) }
            }, FADE_OUT_MS + 300L)
            return
        }
        v?.release()
        runCatching { wm.removeViewImmediate(r) }
    }

    private fun show() {
        val key = (if (isVideo) "v" else "i") + prefs.getLong(Prefs.AOD_IMAGE_VERSION, 0L)
        if (root != null && key != shownKey) hide()
        if (root != null) {
            ensureImage()
            return
        }
        shownKey = key
        val r = FrameLayout(service)
        r.setBackgroundColor(Color.TRANSPARENT)
        if (isVideo) {
            val vv = AodVideoView(service, videoFile(service))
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
        r.alpha = 0f
        if (runCatching { wm.addView(r, lp) }.isFailure) return
        r.animate().alpha(target).setDuration(FADE_IN_MS).start()
        root = r
        loadedVersion = -1L
        ensureImage()
        shownAt = SystemClock.uptimeMillis()
        handler.removeCallbacks(check)
        handler.postDelayed(check, 1000L)
    }

    private fun ensureImage() {
        val iv = image ?: return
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
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "AOD image (beta)", NotificationManager.IMPORTANCE_MIN))
        val stop = PendingIntent.getBroadcast(
            service, 0, Intent(service, AodStopReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(service, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setContentTitle("AOD image is on (beta)")
            .setContentText("Emergency stop: press volume down 3 times, or tap Stop")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, n) }
    }

    companion object {
        private const val CHANNEL = "aod_image"
        private const val NOTIFICATION_ID = 4107
        private const val FADE_IN_MS = 450L
        private const val FADE_OUT_MS = 280L

        fun imageFile(context: Context) = File(context.filesDir, "aod_image.png")
        fun videoFile(context: Context) = File(context.filesDir, "aod_video.mp4")

        /** The file for the chosen kind (picture or video). */
        fun mediaFile(context: Context): File =
            if (Prefs.get(context).getString(Prefs.AOD_KIND, Prefs.AOD_KIND_IMAGE) == Prefs.AOD_KIND_VIDEO) videoFile(context) else imageFile(context)

        /** A picked picture or video; videos are copied as they are. */
        fun importMedia(context: Context, uri: Uri): Boolean {
            val type = context.contentResolver.getType(uri).orEmpty()
            if (!type.startsWith("video/")) {
                if (!importImage(context, uri)) return false
                Prefs.get(context).edit().putString(Prefs.AOD_KIND, Prefs.AOD_KIND_IMAGE).apply()
                return true
            }
            val ok = runCatching {
                val tmp = File(context.filesDir, "aod_video.tmp")
                context.contentResolver.openInputStream(uri)!!.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                tmp.renameTo(videoFile(context))
            }.getOrDefault(false)
            if (ok) {
                Prefs.get(context).edit()
                    .putString(Prefs.AOD_KIND, Prefs.AOD_KIND_VIDEO)
                    .putLong(Prefs.AOD_IMAGE_VERSION, System.currentTimeMillis())
                    .apply()
            }
            return ok
        }

        /** Turns the feature off and takes the picture down at once. */
        fun emergencyStop(context: Context) {
            Prefs.get(context).edit().putBoolean(Prefs.AOD_ENABLED, false).commit()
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
            imageFile(context).outputStream().use { src.compress(Bitmap.CompressFormat.PNG, 100, it) }
            Prefs.get(context).edit().putLong(Prefs.AOD_IMAGE_VERSION, System.currentTimeMillis()).apply()
            true
        }.getOrDefault(false)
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
 * An AOD video: muted, looping, centre-cropped to fill the screen. It plays only while the
 * overlay is up (AOD) and is released the moment the overlay goes, so it costs nothing otherwise.
 */
class AodVideoView(context: Context, private val file: File) : android.view.TextureView(context), android.view.TextureView.SurfaceTextureListener {
    private var player: android.media.MediaPlayer? = null
    private var surface: android.view.Surface? = null

    init {
        surfaceTextureListener = this
        isOpaque = false
    }

    override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
        val sf = android.view.Surface(st)
        surface = sf
        player = runCatching {
            android.media.MediaPlayer().apply {
                setDataSource(file.path)
                setSurface(sf)
                isLooping = true
                setVolume(0f, 0f)
                setOnVideoSizeChangedListener { _, vw, vh -> crop(vw, vh) }
                setOnPreparedListener { it.start() }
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
    override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) = Unit
}
