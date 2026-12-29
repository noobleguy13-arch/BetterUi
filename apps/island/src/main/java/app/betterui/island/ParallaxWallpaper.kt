/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.service.wallpaper.WallpaperService
import android.view.Choreographer
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.View
import androidx.annotation.RequiresApi
import java.io.File
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.exp
import kotlin.math.max

/**
 * Turns the phone's movement into where the picture sits: -1..1 across and down. However the
 * phone is held becomes the middle after a few seconds, so it works in bed as well as at a desk.
 */
class TiltParallax {
    /** Where the picture should be, and where it is on its way there. */
    var targetX = 0f
        private set
    var targetY = 0f
        private set
    var x = 0f
        private set
    var y = 0f
        private set
    private var angleX = 0f
    private var angleY = 0f

    /** The phone turned by [dx] (about its upright axis) and [dy] (about its level axis), in radians, over [dt] seconds. */
    fun turn(dx: Float, dy: Float, dt: Float) {
        if (dt <= 0f) return
        val keep = exp(-dt / RECENTRE)
        // Below this it is the sensor's own noise: a phone on a table must come to rest.
        val still = NOISE * dt
        angleX = ((angleX + if (abs(dx) > still) dx else 0f) * keep).coerceIn(-RANGE, RANGE)
        angleY = ((angleY + if (abs(dy) > still) dy else 0f) * keep).coerceIn(-RANGE, RANGE)
        targetX = angleX / RANGE
        // The screen counts down, the phone's axis up.
        targetY = -angleY / RANGE
    }

    /** One display frame of [dt] seconds; false once the picture has arrived and needs no more frames. */
    fun step(dt: Float): Boolean {
        val k = 1f - exp(-dt / SMOOTH)
        x += (targetX - x) * k
        y += (targetY - y) * k
        if (!moving) {
            x = targetX
            y = targetY
            return false
        }
        return true
    }

    /** A real tilt, not the shake of a hand holding the phone. */
    val tilting get() = abs(targetX - x) > TILTED || abs(targetY - y) > TILTED

    /** Is the picture visibly away from where it should be? */
    val moving get() = abs(targetX - x) > ARRIVED || abs(targetY - y) > ARRIVED

    fun reset() {
        angleX = 0f; angleY = 0f
        targetX = 0f; targetY = 0f
        x = 0f; y = 0f
    }

    private companion object {
        /** Radians (about 17 degrees) for the full way. */
        const val RANGE = 0.30f
        /** Seconds until a new way of holding the phone counts as the middle. */
        const val RECENTRE = 5f
        const val SMOOTH = 0.07f
        const val NOISE = 0.012f
        const val ARRIVED = 0.002f
        const val TILTED = 0.04f
    }
}

/** Feeds a [TiltParallax] from the gyroscope, or from gravity on phones without one. */
class ParallaxSensor(context: Context, private val handler: Handler, private val tilt: TiltParallax, private val onMove: () -> Unit) {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = sensors?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        ?: sensors?.getDefaultSensor(Sensor.TYPE_GRAVITY)
        ?: sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private var active = false
    private var last = 0L
    private var wasX = 0f
    private var wasY = 0f

    /** How the display is turned (Surface.ROTATION_*): the sensor's axes don't turn with it. */
    @Volatile var rotation = Surface.ROTATION_0

    private val listener = object : SensorEventListener {
        override fun onAccuracyChanged(s: Sensor, accuracy: Int) = Unit
        override fun onSensorChanged(e: SensorEvent) {
            val dt = if (last == 0L) 0f else ((e.timestamp - last) / 1e9f).coerceAtMost(0.1f)
            val first = last == 0L
            last = e.timestamp
            val across: Float
            val down: Float
            if (e.sensor.type == Sensor.TYPE_GYROSCOPE) {
                across = e.values[1] * dt
                down = e.values[0] * dt
            } else {
                // Gravity's share along each axis says how far that side is raised.
                val ax = -asin((e.values[0] / SensorManager.GRAVITY_EARTH).coerceIn(-1f, 1f))
                val ay = asin((e.values[1] / SensorManager.GRAVITY_EARTH).coerceIn(-1f, 1f))
                across = if (first) 0f else ax - wasX
                down = if (first) 0f else ay - wasY
                wasX = ax
                wasY = ay
            }
            when (rotation) {
                Surface.ROTATION_90 -> tilt.turn(down, -across, dt)
                Surface.ROTATION_180 -> tilt.turn(-across, -down, dt)
                Surface.ROTATION_270 -> tilt.turn(-down, across, dt)
                else -> tilt.turn(across, down, dt)
            }
            if (tilt.moving) onMove()
        }
    }

    fun start() {
        if (active || sensor == null) return
        last = 0L
        active = sensors.registerListener(listener, sensor, SAMPLE_US, handler)
    }

    fun stop() {
        if (active) sensors.unregisterListener(listener)
        active = false
    }

    companion object {
        /** 60 a second; the frames in between are smoothed. */
        private const val SAMPLE_US = 16_667
    }
}

/** The user's picture: its files, and picking a new one. */
object Parallax {
    /** How far the nearest and the farthest part move apart at full strength, as a share of the screen's width. */
    const val MAX_TRAVEL = 0.18f
    /** The depth that stays where it is: nearer parts move with the tilt, farther ones against it. */
    const val FOCUS = 0.35f
    const val STRENGTH = 60

    /** Each picture has its own set of files, so a half-written or older one is never mixed in. */
    fun picture(context: Context, v: Long = version(context)) = File(context.filesDir, "parallax_$v.jpg")
    fun maps(context: Context, v: Long = version(context)) = File(context.filesDir, "parallax_${v}_depth.png")
    fun back(context: Context, v: Long = version(context)) = File(context.filesDir, "parallax_${v}_back.png")

    private fun marksFile(context: Context, v: Long = version(context)) = File(context.filesDir, "parallax_${v}_marks.png")

    /** What the user set as foreground and background, [w] x [h], or null. */
    fun marks(context: Context, w: Int, h: Int): ByteArray? {
        val b = marksFile(context).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) } ?: return null
        if (b.width != w || b.height != h) return null
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        return ByteArray(px.size) { (px[it] and 255).toByte() }
    }

    fun hasMarks(context: Context) = marksFile(context).exists()

    /** The current picture; 0 when none was picked. */
    fun version(context: Context) = Prefs.get(context).getLong(Prefs.PARALLAX_VERSION, 0L)

    enum class Result { OK, FLAT, FAILED }

    /** Copies a picked picture in, no bigger than needed, and works out its depth. Takes a second or two. */
    fun import(context: Context, uri: Uri): Result {
        val b = context.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        val grow = 1f + 2f * MAX_TRAVEL * (1f - FOCUS)
        val w = minOf(b.width(), b.height()) * grow
        val h = max(b.width(), b.height()) + minOf(b.width(), b.height()) * (grow - 1f)
        val v = System.currentTimeMillis()
        val src = runCatching {
            // ImageDecoder applies the photo's EXIF rotation, so portrait stays portrait.
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                d.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                val s = max(w / info.size.width, h / info.size.height)
                if (s < 1f) d.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
            }
        }.getOrNull() ?: return Result.FAILED
        if (!save(picture(context, v), src, Bitmap.CompressFormat.JPEG)) return Result.FAILED
        return finish(context, v, src, null)
    }

    /** Works the depth of the current picture out again, with things the user set as near or far; null for none. */
    fun mark(context: Context, marks: ByteArray?): Result {
        val src = BitmapFactory.decodeFile(picture(context).path) ?: return Result.FAILED
        val v = System.currentTimeMillis()
        val set = marks?.takeIf { m -> m.any { it != 0.toByte() } }
        if (SafeImport.write(picture(context, v)) { o -> picture(context).inputStream().use { it.copyTo(o) } } != SafeImport.Result.OK) return Result.FAILED
        if (set != null) {
            val b = Bitmap.createBitmap(IntArray(set.size) { (0xFF shl 24) or set[it].toInt() }, PictureDepth.WIDTH, PictureDepth.height(src), Bitmap.Config.ARGB_8888)
            if (!save(marksFile(context, v), b, Bitmap.CompressFormat.PNG)) {
                sweep(context, version(context))
                return Result.FAILED
            }
        }
        return finish(context, v, src, set, true)
    }

    private fun save(f: File, b: Bitmap, kind: Bitmap.CompressFormat) = SafeImport.write(f) { b.compress(kind, 94, it) } == SafeImport.Result.OK

    /** Leaves only the files of picture [v]. */
    private fun sweep(context: Context, v: Long) {
        context.filesDir.listFiles { f -> f.name.startsWith("parallax_") && !f.name.startsWith("parallax_$v") }?.forEach { it.delete() }
    }

    /** The depth of picture [v], then on with it; [orKeep]: without depth, the old one stays. */
    private fun finish(context: Context, v: Long, src: Bitmap, marks: ByteArray?, orKeep: Boolean = false): Result {
        val deep = try {
            val m = PictureDepth.of(context, src, marks)
            save(back(context, v), m.backBitmap(), Bitmap.CompressFormat.PNG) && save(maps(context, v), m.bitmap(), Bitmap.CompressFormat.PNG)
        } catch (e: RuntimeException) {
            CoreLog.error(context, "picture depth", e)
            false
        } catch (e: java.io.IOException) {
            CoreLog.error(context, "picture depth", e)
            false
        } catch (e: LinkageError) {
            // No native library for this phone's processor.
            CoreLog.error(context, "picture depth", e)
            false
        }
        if (!deep && orKeep) {
            sweep(context, version(context))
            return Result.FAILED
        }
        Prefs.get(context).edit().putLong(Prefs.PARALLAX_VERSION, v).apply()
        sweep(context, v)
        return if (deep) Result.OK else Result.FLAT
    }

    fun component(context: Context) = ComponentName(context, ParallaxWallpaperService::class.java)

    /** Is it the phone's wallpaper now? */
    fun inUse(context: Context) = runCatching {
        WallpaperManager.getInstance(context).wallpaperInfo?.component == component(context)
    }.getOrDefault(false)
}

/**
 * Draws the picture so that near and far parts move by different amounts. For every point of the
 * screen the shader looks along the tilt, from the front to the back, for the first part of the
 * picture that has moved there; where a near part has moved away, it shows the filled-in back.
 */
class ParallaxScene(val picture: Bitmap, private val maps: Bitmap?, private val back: Bitmap?) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val at = RectF()
    private var shader: Any? = null
    private var mesh: FloatArray? = null
    private var meshDepth: FloatArray? = null

    /** Is there depth, or does the picture move as one? */
    val deep get() = maps != null && back != null

    /** ([x], [y]) is the tilt, -1..1 each way; [strength] 0..100; [life] floats between the layers. */
    fun draw(canvas: Canvas, w: Float, h: Float, x: Float, y: Float, strength: Int, life: ParallaxLife? = null) {
        val travel = minOf(w, h) * Parallax.MAX_TRAVEL * strength.coerceIn(0, 100) / 100f
        place(at, picture.width, picture.height, w, h, travel * (1f - Parallax.FOCUS))
        val tx = x.coerceIn(-1f, 1f) * travel
        val ty = y.coerceIn(-1f, 1f) * travel
        when {
            !deep -> {
                at.offset(tx * (1f - Parallax.FOCUS), ty * (1f - Parallax.FOCUS))
                canvas.drawBitmap(picture, null, at, paint)
            }
            Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated -> shade(canvas, w, h, tx, ty)
            else -> bend(canvas, tx, ty)
        }
        life?.draw(canvas, w, h, tx, ty) { px, py, z -> clear(px, py, z, tx, ty, w * 0.006f) }
    }

    private val depths by lazy {
        maps?.let { m ->
            val px = IntArray(m.width * m.height)
            m.getPixels(px, 0, m.width, 0, 0, m.width, m.height)
            ByteArray(px.size) { (px[it] shr 16).toByte() }
        }
    }

    /** How much around a point of the screen, five looks [step] apart, has nothing nearer than [z] on it. */
    private fun clear(px: Float, py: Float, z: Float, tx: Float, ty: Float, step: Float): Float {
        val d = depths ?: return 1f
        val m = maps!!
        fun free(x: Float, y: Float): Float {
            // The same look from front to back as the shader takes, down to z.
            var at = 1f
            while (at > z) {
                val c = ((x - this.at.left - (at - Parallax.FOCUS) * tx) / this.at.width() * m.width).toInt().coerceIn(0, m.width - 1)
                val r = ((y - this.at.top - (at - Parallax.FOCUS) * ty) / this.at.height() * m.height).toInt().coerceIn(0, m.height - 1)
                if ((d[r * m.width + c].toInt() and 255) / 255f >= at) return 0f
                at -= 0.06f
            }
            return 1f
        }
        return (free(px, py) + free(px - step, py) + free(px + step, py) + free(px, py - step) + free(px, py + step)) / 5f
    }

    @RequiresApi(33)
    private fun shade(canvas: Canvas, w: Float, h: Float, tx: Float, ty: Float) {
        val s = shader as? RuntimeShader ?: RuntimeShader(SHADER).also {
            fun input(b: Bitmap) = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
            it.setInputShader("picture", input(picture))
            it.setInputShader("back", input(back!!))
            // Numbers, not colours: no colour management on a wide-colour screen.
            it.setInputBuffer("maps", input(maps!!))
            it.setFloatUniform("k", maps.width / picture.width.toFloat(), maps.height / picture.height.toFloat())
            it.setFloatUniform("kb", back.width / picture.width.toFloat(), back.height / picture.height.toFloat())
            shader = it
        }
        val per = picture.width / at.width()
        s.setFloatUniform("origin", at.left, at.top)
        s.setFloatUniform("per", per)
        s.setFloatUniform("move", tx * per, ty * per)
        // Set again each time: a Paint keeps the uniforms it was given.
        paint.shader = s
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
    }

    /** Before Android 13 there are no such shaders: the picture is stretched like cloth instead. */
    private fun bend(canvas: Canvas, tx: Float, ty: Float) {
        val depth = meshDepth ?: FloatArray((COLS + 1) * (ROWS + 1)).also {
            for (r in 0..ROWS) for (c in 0..COLS) {
                val px = maps!!.getPixel((c * (maps.width - 1)) / COLS, (r * (maps.height - 1)) / ROWS)
                it[r * (COLS + 1) + c] = (px shr 16 and 255) / 255f
            }
            meshDepth = it
        }
        val v = mesh ?: FloatArray(depth.size * 2).also { mesh = it }
        for (i in depth.indices) {
            val d = depth[i] - Parallax.FOCUS
            v[i * 2] = at.left + at.width() * (i % (COLS + 1)) / COLS + d * tx
            v[i * 2 + 1] = at.top + at.height() * (i / (COLS + 1)) / ROWS + d * ty
        }
        canvas.drawBitmapMesh(picture, COLS, ROWS, v, 0, null, 0, paint)
    }

    companion object {
        private const val COLS = 48
        private const val ROWS = 96

        /** The user's picture, or Smoke until there is one. */
        fun load(context: Context): ParallaxScene {
            fun read(f: File) = f.takeIf { it.exists() }?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() }
            val v = Parallax.version(context)
            val p = read(Parallax.picture(context, v)) ?: return ParallaxScene(SmokeScene.bitmap(), null, null)
            return ParallaxScene(p, read(Parallax.maps(context, v)), read(Parallax.back(context, v)))
        }

        /** Covers a [w] x [h] screen with a [bw] x [bh] picture and [room] to spare on every side, so no edge ever shows. */
        fun place(out: RectF, bw: Int, bh: Int, w: Float, h: Float, room: Float) {
            val s = max((w + 2f * room) / bw, (h + 2f * room) / bh)
            val dw = bw * s
            val dh = bh * s
            out.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
        }

        const val SHADER = """
            uniform shader picture;
            uniform shader back;
            uniform shader maps;
            uniform float2 origin;
            uniform float per;
            uniform float2 move;
            uniform float2 k;
            uniform float2 kb;
            const float STEPS = 20.0;
            const float FOCUS = ${Parallax.FOCUS};

            float2 spot(float2 q, float z) { return q - (z - FOCUS) * move; }

            half4 main(float2 p) {
                float2 q = (p - origin) * per;
                float z = 0.0;
                float before = maps.eval(spot(q, 1.0) * k).r;
                float before2 = before;
                // 0: nothing yet, 1: on a surface, 2: at the side of something nearer.
                float found = 0.0;
                for (int i = 0; i <= 20; i++) {
                    float at = 1.0 - float(i) / STEPS;
                    float d = maps.eval(spot(q, at) * k).r;
                    if (d >= at) {
                        bool side = d - at > 1.6 / STEPS || d - min(before, before2) > 0.07;
                        found = side ? 2.0 : 1.0;
                        z = side ? at : d;
                        break;
                    }
                    before2 = before;
                    before = d;
                }
                if (found < 1.5) {
                    // The slope at the foot of something nearer that has moved off: its stretched rim, not the background.
                    float2 on = spot(q, z);
                    float2 texel = normalize(move + 1e-4) / k.x;
                    float up = max(maps.eval((on + texel * 1.5) * k).r, maps.eval((on + texel * 3.0) * k).r);
                    float3 here = maps.eval(on * k).rgb;
                    // Only where its foot stands on that background, not on another part of the same thing.
                    float foot = maps.eval((on - texel * 3.0) * k).r;
                    if (here.b > 0.5 && up - here.r > 0.05 && up - here.g > 0.2 && foot - here.g < 0.1) found = 2.0;
                }
                if (found < 1.5) return half4(picture.eval(spot(q, z)).rgb, 1.0);
                float top = z;
                z = 0.0;
                for (int i = 0; i <= 20; i++) {
                    float at = top * (1.0 - float(i) / STEPS);
                    if (maps.eval(spot(q, at) * k).g >= at) { z = at; break; }
                }
                float2 s = spot(q, z);
                half hole = maps.eval(s * k).b;
                return half4(mix(picture.eval(s).rgb, back.eval(s * kb).rgb, hole), 1.0);
            }
        """
    }
}

/**
 * A live wallpaper from one picture of the user's, in depth: near and far parts move apart as the
 * phone tilts, like looking through a window. An ordinary Android live wallpaper: no accessibility, no overlay. It draws only
 * while it can be seen and something moves, on its own thread, so the island never waits for it.
 */
class ParallaxWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = ParallaxEngine()

    private inner class ParallaxEngine : Engine(), Choreographer.FrameCallback {
        private val prefs = Prefs.get(this@ParallaxWallpaperService)
        private val thread = HandlerThread("BetterUiParallax").apply { start() }
        private val worker = Handler(thread.looper)
        private val main = Handler(Looper.getMainLooper())
        private val tilt = TiltParallax()
        private val life = ParallaxLife()
        private val sensor = ParallaxSensor(this@ParallaxWallpaperService, worker, tilt) {
            if (tilt.tilting) life.wake()
            frame()
        }
        private var shown = false

        /** Battery saver went on or off. */
        private val saver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (shown) begin()
            }
        }

        /** Guards the surface: it must not be drawn on once Android has taken it back. */
        private val lock = Any()
        private var surface: SurfaceHolder? = null
        private var w = 0
        private var h = 0

        // Everything below is only touched on the worker thread.
        private var scene: ParallaxScene? = null
        private var version = -1L
        private var strength = Parallax.STRENGTH
        private var way = 1f
        private var posted = false
        private var lastFrame = 0L

        @Volatile private var colors: WallpaperColors? = null

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            setOffsetNotificationsEnabled(false)
            registerReceiver(saver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), null, worker)
        }

        /** The home screen passes touches on; they only keep the picture moving. */
        override fun onTouchEvent(event: MotionEvent) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) worker.post { stir() }
        }

        private fun stir() {
            if (!shown || !life.on) return
            life.wake()
            frame()
        }

        /** In view: listens and moves, unless battery saver wants a still picture. */
        private fun begin() {
            val saving = getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
            life.set(prefs, !saving && ValueAnimator.areAnimatorsEnabled())
            val touches = life.on
            main.post { runCatching { setTouchEventsEnabled(touches) } }
            if (saving) sensor.stop() else sensor.start()
            stir()
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            synchronized(lock) {
                surface = holder
                w = width
                h = height
            }
            val turned = displayContext?.display?.rotation ?: Surface.ROTATION_0
            worker.post {
                sensor.rotation = turned
                load()
                paint()
            }
        }

        /** Android waits for this before it calls the surface drawn, so there is no black flash. */
        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(holder)
            val done = java.util.concurrent.CountDownLatch(1)
            if (worker.post { load(); paint(); done.countDown() }) done.await(400L, java.util.concurrent.TimeUnit.MILLISECONDS)
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            synchronized(lock) { surface = null }
            super.onSurfaceDestroyed(holder)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            worker.post {
                if (visible) {
                    load()
                    shown = true
                    begin()
                    paint()
                } else {
                    shown = false
                    sensor.stop()
                    Choreographer.getInstance().removeFrameCallback(this)
                    posted = false
                }
            }
        }

        override fun onDestroy() {
            runCatching { unregisterReceiver(saver) }
            worker.post {
                sensor.stop()
                Choreographer.getInstance().removeFrameCallback(this)
            }
            thread.quitSafely()
            super.onDestroy()
        }

        override fun onComputeColors(): WallpaperColors? = colors

        /** Settings and, when it changed, the picture. */
        private fun load() {
            strength = prefs.getInt(Prefs.PARALLAX_STRENGTH, Parallax.STRENGTH)
            way = if (prefs.getBoolean(Prefs.PARALLAX_FLIP, false)) -1f else 1f
            val now = prefs.getLong(Prefs.PARALLAX_VERSION, 0L)
            if (now == version && scene != null) return
            version = now
            val s = ParallaxScene.load(this@ParallaxWallpaperService)
            scene = s
            colors = runCatching { WallpaperColors.fromBitmap(s.picture) }.getOrNull()
            main.post { runCatching { notifyColorsChanged() } }
        }

        private fun frame() {
            if (posted) return
            posted = true
            lastFrame = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }

        override fun doFrame(now: Long) {
            val dt = if (lastFrame == 0L) 1f / 60f else ((now - lastFrame) / 1e9f).coerceIn(0.001f, 0.05f)
            lastFrame = now
            val tilting = tilt.step(dt)
            val living = life.step(dt)
            paint()
            posted = tilting || living
            if (tilting) Choreographer.getInstance().postFrameCallback(this)
            else if (living) Choreographer.getInstance().postFrameCallbackDelayed(this, ParallaxLife.PAUSE_MS)
        }

        private fun paint() = synchronized(lock) {
            val holder = surface ?: return@synchronized
            val s = scene ?: return@synchronized
            if (w <= 0 || h <= 0) return@synchronized
            val canvas = runCatching { holder.lockHardwareCanvas() }.getOrNull() ?: return@synchronized
            try {
                s.draw(canvas, w.toFloat(), h.toFloat(), tilt.x * way + life.x, tilt.y * way + life.y, strength, life)
            } finally {
                runCatching { holder.unlockCanvasAndPost(canvas) }
            }
        }
    }
}

/** The picture in the shape of a phone on the settings page; it moves with the phone, like the wallpaper. */
@SuppressLint("ViewConstructor")
class ParallaxPreview(context: Context) : View(context), Choreographer.FrameCallback {
    private val dp = resources.displayMetrics.density
    private val prefs = Prefs.get(context)
    private val tilt = TiltParallax()
    private val life = ParallaxLife()
    private val sensor = ParallaxSensor(context, Handler(Looper.getMainLooper()), tilt) {
        if (tilt.tilting) life.wake()
        frame()
    }
    private val clip = Path()
    private var scene: ParallaxScene? = null
    private var posted = false
    private var running = false
    private var last = 0L

    init {
        contentDescription = tr(R.string.parallax_preview)
        Thread {
            val s = ParallaxScene.load(context)
            post {
                scene = s
                invalidate()
            }
        }.start()
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (250 * dp).toInt())

    override fun onVisibilityAggregated(visible: Boolean) {
        super.onVisibilityAggregated(visible)
        if (visible == running) return
        running = visible
        if (visible) {
            sensor.rotation = display?.rotation ?: Surface.ROTATION_0
            sensor.start()
            life.set(prefs, context.getSystemService(PowerManager::class.java)?.isPowerSaveMode != true && ValueAnimator.areAnimatorsEnabled())
            life.wake()
            if (life.on) frame()
        } else {
            sensor.stop()
            Choreographer.getInstance().removeFrameCallback(this)
            posted = false
        }
    }

    private fun frame() {
        if (posted || !running) return
        posted = true
        last = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(now: Long) {
        val dt = if (last == 0L) 1f / 60f else ((now - last) / 1e9f).coerceIn(0.001f, 0.05f)
        last = now
        val tilting = tilt.step(dt)
        val living = life.step(dt)
        posted = tilting || living
        invalidate()
        if (tilting) Choreographer.getInstance().postFrameCallback(this)
        else if (living) Choreographer.getInstance().postFrameCallbackDelayed(this, ParallaxLife.PAUSE_MS)
    }

    override fun onDraw(canvas: Canvas) {
        val s = scene ?: return
        val h = height - 24f * dp
        val w = h * 0.47f
        canvas.save()
        canvas.translate((width - w) / 2f, 12f * dp)
        clip.rewind()
        clip.addRoundRect(0f, 0f, w, h, 20f * dp, 20f * dp, Path.Direction.CW)
        canvas.clipPath(clip)
        val way = if (prefs.getBoolean(Prefs.PARALLAX_FLIP, false)) -1f else 1f
        s.draw(canvas, w, h, tilt.x * way + life.x, tilt.y * way + life.y, prefs.getInt(Prefs.PARALLAX_STRENGTH, Parallax.STRENGTH), life)
        canvas.restore()
    }
}
