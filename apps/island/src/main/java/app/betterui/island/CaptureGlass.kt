/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * See-through glass for the pill. GlassLayer (GPL-3.0, DrDisagree / Mahmud0808) refracts a live
 * capture of the screen behind the glass; it gets that capture with root. BetterUi stays
 * rootless, so it uses Android's own screen capture (MediaProjection) instead: the user agrees
 * in the system dialog, and Android shows its recording indicator while it runs. See NOTICE.md.
 */
package app.betterui.island

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager

/** Holds the running screen capture and its latest frame (top part of the screen, scaled down). */
object CaptureHub {
    /**
     * Capture scale: the full screen. Frames are handed to the GPU as they are (a hardware
     * bitmap over the capture's own buffer), so nothing is copied and nothing is pixelated.
     */
    const val SCALE = 1f
    /** Frames kept open while they may still be drawn (the newest first). */
    private const val HELD = 2

    @Volatile var frame: Bitmap? = null
        private set
    /** Screen width the current capture was made for, to skip frames after a rotation. */
    @Volatile var screenWidth = 0
        private set
    private val owners = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Any, Boolean>())

    /** True while anyone draws from the capture; frames are only published then. */
    val wanted get() = owners.isNotEmpty()

    /** [owner] needs live frames (or no longer does). */
    fun want(owner: Any, on: Boolean) {
        if (on) owners.add(owner) else owners.remove(owner)
    }

    val running get() = projection != null

    /**
     * Live glass refresh cap (frames a second). Android sends a capture frame each time the screen
     * changes, at most at the display's refresh rate (120 on a 120 Hz panel), so higher only helps
     * while the phone runs at that rate.
     */
    @Volatile var maxFps = 60
    private var lastPost = 0L

    private val listeners = mutableSetOf<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    // Touched from the main thread and the capture thread; [lock] serializes resize and stop.
    private val lock = Any()
    @Volatile private var thread: HandlerThread? = null
    @Volatile private var projection: MediaProjection? = null
    @Volatile private var display: VirtualDisplay? = null
    @Volatile private var reader: ImageReader? = null
    private val held = ArrayDeque<android.media.Image>()
    var onStopped: (() -> Unit)? = null

    /** Told, on the main thread, when the capture has really started or stopped. */
    private val stateListeners = mutableSetOf<() -> Unit>()
    fun addStateListener(l: () -> Unit) = stateListeners.add(l)
    fun removeStateListener(l: () -> Unit) = stateListeners.remove(l)
    private fun stateChanged() {
        main.post { stateListeners.toList().forEach { it() } }
    }

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)

    private var dpi = 0
    private var displayListener: DisplayManager.DisplayListener? = null
    private var displayManager: DisplayManager? = null

    /**
     * Starts capturing with [mp]. A capture already running is replaced quietly: its owner isn't
     * told it stopped (that used to stop the service that was just starting the new one), and the
     * old projection's late onStop can't tear down the new one (callbacks check identity).
     */
    fun start(context: Context, mp: MediaProjection) {
        stop(notify = false)
        val app = context.applicationContext
        val wm = context.getSystemService(WindowManager::class.java)
        val bounds = wm.maximumWindowMetrics.bounds
        val w = (bounds.width() * SCALE).toInt().coerceAtLeast(1)
        val h = (bounds.height() * SCALE).toInt().coerceAtLeast(1)
        val t = HandlerThread("BetterUiGlass").apply { start() }
        val handler = Handler(t.looper)
        thread = t
        projection = mp
        screenWidth = bounds.width()
        dpi = context.resources.displayMetrics.densityDpi
        // Android 14+ requires the callback before the virtual display is made.
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                main.post { if (projection === mp) stop() }
            }

            // Android 14+: the captured content changed size (rotation, fold, resolution switch).
            override fun onCapturedContentResize(width: Int, height: Int) {
                handler.post { if (projection === mp) resize(mp, width, height) }
            }
        }, handler)
        val r = newReader(w, h, handler)
        reader = r
        display = try {
            mp.createVirtualDisplay(
                "BetterUiGlass", w, h, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler,
            )
        } catch (e: RuntimeException) {
            // SecurityException on a reused or expired token, IllegalStateException without the
            // callback: give up cleanly; the island falls back to smoked glass.
            stop()
            null
        }
        if (display == null) return
        // Older Android sends no resize callback, and some OEM builds skip it for full-screen
        // capture: follow the default display's size too. resize() ignores no-op changes.
        val dm = app.getSystemService(DisplayManager::class.java)
        val l = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != android.view.Display.DEFAULT_DISPLAY || projection !== mp) return
                val b = runCatching { wm.maximumWindowMetrics.bounds }.getOrNull() ?: return
                resize(mp, b.width(), b.height())
            }
        }
        runCatching { dm.registerDisplayListener(l, handler) }
        displayManager = dm
        displayListener = l
        stateChanged()
    }

    private fun newReader(w: Int, h: Int, handler: Handler): ImageReader {
        val r = ImageReader.newInstance(
            w, h, PixelFormat.RGBA_8888, HELD + 2,
            android.hardware.HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or android.hardware.HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        r.setOnImageAvailableListener({ ir ->
            // A frame from a reader that was swapped out by a resize is dropped.
            if (ir !== reader) {
                runCatching { ir.acquireLatestImage()?.close() }
                return@setOnImageAvailableListener
            }
            val img = try { ir.acquireLatestImage() } catch (e: IllegalStateException) { null } ?: return@setOnImageAvailableListener
            // The newest frame is always kept, even when nobody draws from it right now: Android
            // only sends a frame when the screen changes, so on a still screen glass that waited
            // for the next one stayed dark until something moved (a tap).
            val bmp = try {
                img.hardwareBuffer?.use { hb -> Bitmap.wrapHardwareBuffer(hb, android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)) }
            } catch (e: RuntimeException) {
                null
            }
            if (bmp == null) {
                img.close()
                return@setOnImageAvailableListener
            }
            // Keep the newest frames' buffers out of the capture's hands while they may still be
            // on screen; the oldest goes back.
            synchronized(held) {
                held.addFirst(img)
                while (held.size > HELD) runCatching { held.removeLast().close() }
            }
            frame = bmp
            if (wanted) {
                val now = android.os.SystemClock.uptimeMillis()
                // A little slack so a 120 Hz screen isn't cut to 60 by frame timing jitter.
                if (now - lastPost >= 1000L / maxFps.coerceAtLeast(1) - 2L) {
                    lastPost = now
                    main.post { listeners.toList().forEach { it() } }
                }
            }
        }, handler)
        return r
    }

    /**
     * Follows a new screen size (rotation, resolution change): a reader of the new size behind
     * the same virtual display. Runs on the capture thread, so it can't race the frame listener.
     */
    private fun resize(mp: MediaProjection, width: Int, height: Int) {
        synchronized(lock) { resizeLocked(mp, width, height) }
    }

    private fun resizeLocked(mp: MediaProjection, width: Int, height: Int) {
        if (projection !== mp) return
        val vd = display ?: return
        val old = reader ?: return
        val w = (width * SCALE).toInt().coerceAtLeast(1)
        val h = (height * SCALE).toInt().coerceAtLeast(1)
        if (w == old.width && h == old.height) return
        val handler = Handler(thread?.looper ?: return)
        val r = try { newReader(w, h, handler) } catch (e: RuntimeException) { return }
        try {
            vd.surface = r.surface
            vd.resize(w, h, dpi)
        } catch (e: RuntimeException) {
            r.close()
            return
        }
        reader = r
        screenWidth = width
        // Frames of the old size would land in the wrong place: drop them, then the old reader.
        frame = null
        synchronized(held) {
            held.forEach { runCatching { it.close() } }
            held.clear()
        }
        runCatching { old.close() }
        main.post { listeners.toList().forEach { it() } }
    }

    /** Stops the capture. [notify] = false when a new capture replaces it right away. */
    fun stop(notify: Boolean = true) {
        val was = synchronized(lock) { teardown() }
        if (was && notify) {
            onStopped?.invoke()
            listeners.toList().forEach { it() }
            stateChanged()
        }
    }

    private fun teardown(): Boolean {
        val was = projection != null
        displayListener?.let { l -> runCatching { displayManager?.unregisterDisplayListener(l) } }
        displayListener = null
        displayManager = null
        // Clear first so callbacks of the projection being stopped see it isn't current.
        val mp = projection
        projection = null
        display?.release()
        display = null
        synchronized(held) {
            held.forEach { runCatching { it.close() } }
            held.clear()
        }
        reader?.close()
        reader = null
        runCatching { mp?.stop() }
        thread?.quitSafely()
        thread = null
        frame = null
        return was
    }
}

/** Asks for screen capture consent in the system dialog, then starts [CaptureService]. */
class CaptureConsentActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            // Whole screen: the glass needs whatever is behind it, not one app.
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST && resultCode == RESULT_OK && data != null) {
            startForegroundService(
                Intent(this, CaptureService::class.java)
                    .putExtra(CaptureService.EXTRA_CODE, resultCode)
                    .putExtra(CaptureService.EXTRA_DATA, data),
            )
        }
        finish()
    }

    private companion object {
        const val REQUEST = 7
    }
}

/** Keeps the screen capture alive (Android requires a foreground service for it). */
class CaptureService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            CaptureHub.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA)
        }
        // Android 14+: the service must be in the foreground before the projection is created.
        try {
            startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } catch (e: RuntimeException) {
            // No valid consent behind this start (e.g. a restart after the token was used).
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // A consent token works once (Android 14+): a redelivered or repeated start throws.
        val mp = try {
            data?.let { getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, it) }
        } catch (e: RuntimeException) {
            null
        }
        if (mp == null) {
            // Keep a capture that's already running; otherwise there's nothing to do.
            if (!CaptureHub.running) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        // start() replaces a running capture quietly, so the handler below only ever fires for
        // the capture it belongs to.
        CaptureHub.start(this, mp)
        CaptureHub.onStopped = {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        if (!CaptureHub.running) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        CaptureHub.onStopped = null
        CaptureHub.stop()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "See-through glass", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_island)
            .setContentTitle("See-through glass is on")
            .setContentText("The island reads the screen to bend it through the glass. Nothing is saved or sent.")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "app.betterui.island.STOP_CAPTURE"
        private const val CHANNEL = "glass"
        private const val ID = 41

        fun stop(context: Context) {
            context.startService(Intent(context, CaptureService::class.java).setAction(ACTION_STOP))
        }
    }
}

/**
 * GlassLayer's refraction pass (LiquidGlassShader.kt, GPL-3.0) on a rounded shape, fed by the
 * screen capture. GlassLayer samples the screen under the glass; our own pill is in the capture,
 * so this samples just outside the edge instead and folds it into the rim band: what's around
 * the pill bends into its edge, with GlassLayer's chromatic dispersion and saturation.
 */
class RefractShader {
    private var shader: RuntimeShader? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()

    fun draw(canvas: Canvas, rect: RectF, radius: Float, density: Float, frame: Bitmap, screenX: Float, screenY: Float, strength: Float): Boolean {
        if (Build.VERSION.SDK_INT < 33 || !canvas.isHardwareAccelerated) return false
        val s = shader ?: try {
            RuntimeShader(SOURCE).also { shader = it }
        } catch (e: RuntimeException) {
            return false
        }
        val image = BitmapShader(frame, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        // Local (view) coords to capture pixels: (coord + screen offset) * SCALE.
        matrix.setScale(1f / CaptureHub.SCALE, 1f / CaptureHub.SCALE)
        matrix.postTranslate(-screenX, -screenY)
        image.setLocalMatrix(matrix)
        val w = rect.width()
        val h = rect.height()
        val r = radius.coerceIn(0f, minOf(w, h) / 2f)
        val edge = (minOf(w, h) * 0.18f).coerceIn(4f * density, 18f * density) * (0.6f + strength)
        s.setInputShader("image", image)
        s.setFloatUniform("origin", rect.left, rect.top)
        s.setFloatUniform("size", w, h)
        s.setFloatUniform("radius", r)
        s.setFloatUniform("edge", edge)
        s.setFloatUniform("refraction", edge * (0.8f + strength))
        s.setFloatUniform("dispersion", 0.06f)
        s.setFloatUniform("saturation", 1.15f)
        s.setFloatUniform("opacity", (0.55f + 0.45f * strength).coerceAtMost(1f))
        paint.shader = s
        canvas.drawRoundRect(rect, r, r, paint)
        paint.shader = null
        return true
    }

    private companion object {
        const val SOURCE = """
            uniform shader image;
            uniform float2 origin;
            uniform float2 size;
            uniform float radius;
            uniform float edge;
            uniform float refraction;
            uniform float dispersion;
            uniform float saturation;
            uniform float opacity;

            float corner(float2 a, float r) {
                float2 q = r - a;
                float k = max(min(edge * 0.5, r), 1.0);
                float h = clamp(0.5 + 0.5 * (q.y - q.x) / k, 0.0, 1.0);
                float inside = mix(q.x, q.y, h) + k * h * (1.0 - h);
                return length(max(q, 0.0)) + min(inside, 0.0) - r;
            }

            float shape(float2 coord) {
                float2 p = coord - origin;
                float2 far = size - p;
                float d = corner(p, radius);
                d = max(d, corner(float2(far.x, p.y), radius));
                d = max(d, corner(far, radius));
                return max(d, corner(float2(p.x, far.y), radius));
            }

            half4 main(float2 coord) {
                float d = shape(coord);
                if (d > 0.5) return half4(0.0);
                float band = clamp(1.0 + d / max(edge, 1.0), 0.0, 1.0);
                float bend = band * band * band;
                if (bend < 0.003) return half4(0.0);
                float2 e = float2(1.0, 0.0);
                float2 normal = float2(
                    shape(coord + e.xy) - shape(coord - e.xy),
                    shape(coord + e.yx) - shape(coord - e.yx)
                );
                normal = normal / max(length(normal), 0.0001);
                // Step out past the edge (our own pill is in the capture), further the nearer
                // the rim, so the outside folds into the band like light through a lens edge.
                float2 offset = normal * (-d + 2.0 + refraction * bend);
                half4 color;
                color.r = image.eval(coord + offset * (1.0 + dispersion)).r;
                color.g = image.eval(coord + offset).g;
                color.b = image.eval(coord + offset * (1.0 - dispersion)).b;
                color.a = 1.0;
                half luma = dot(color.rgb, half3(0.2126, 0.7152, 0.0722));
                color.rgb = clamp(mix(half3(luma), color.rgb, half(saturation)), 0.0, 1.0);
                half a = half(clamp(pow(bend, 0.6) * opacity, 0.0, 1.0));
                return half4(color.rgb * a, a);
            }
        """
    }
}
