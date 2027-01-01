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
import kotlin.math.tanh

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
    private var speedX = 0f
    private var speedY = 0f

    /** The phone turned by [dx] (about its upright axis) and [dy] (about its level axis), in radians, over [dt] seconds. */
    fun turn(dx: Float, dy: Float, dt: Float) {
        if (dt <= 0f) return
        val keep = exp(-dt / RECENTRE)
        // Below this it is the sensor's own noise: a phone on a table must come to rest.
        val still = NOISE * dt
        angleX = ((angleX + if (abs(dx) > still) dx else 0f) * keep).coerceIn(-FAR, FAR)
        angleY = ((angleY + if (abs(dy) > still) dy else 0f) * keep).coerceIn(-FAR, FAR)
        aim()
    }

    /** The home screen moved on by [share] of a page: a push that fades like a tilt does. */
    fun swipe(share: Float) {
        angleX = (angleX - share * RANGE * SWIPE).coerceIn(-FAR, FAR)
        aim()
    }

    /** Runs out softly towards the end of the way, instead of stopping dead there. */
    private fun aim() {
        targetX = tanh(angleX / RANGE)
        // The screen counts down, the phone's axis up.
        targetY = -tanh(angleY / RANGE)
    }

    /** One display frame of [dt] seconds; false once the picture has arrived and needs no more frames. */
    fun step(dt: Float): Boolean {
        // A spring without overshoot: it sets off and arrives softly, where a plain average jerked
        // into motion. Small steps keep it the same at 60 and 120 frames a second.
        var left = dt
        while (left > 0f) {
            val d = minOf(left, 0.004f)
            speedX += (STIFF * (targetX - x) - DAMP * speedX) * d
            speedY += (STIFF * (targetY - y) - DAMP * speedY) * d
            x += speedX * d
            y += speedY * d
            left -= d
        }
        if (!moving) {
            x = targetX
            y = targetY
            speedX = 0f
            speedY = 0f
            return false
        }
        return true
    }

    /** A real tilt, not the shake of a hand holding the phone. */
    val tilting get() = abs(targetX - x) > TILTED || abs(targetY - y) > TILTED

    /** Is the picture visibly away from where it should be? */
    val moving get() = abs(targetX - x) > ARRIVED || abs(targetY - y) > ARRIVED || abs(speedX) > SETTLED || abs(speedY) > SETTLED

    fun reset() {
        angleX = 0f; angleY = 0f
        targetX = 0f; targetY = 0f
        x = 0f; y = 0f
        speedX = 0f; speedY = 0f
    }

    private companion object {
        /** Radians (about 17 degrees) for the full way. */
        const val RANGE = 0.27f
        /** Past this the angle isn't counted, so that turning back shows at once. */
        const val FAR = RANGE * 1.5f
        /** Seconds until a new way of holding the phone counts as the middle. */
        const val RECENTRE = 5f
        const val STIFF = 420f
        const val DAMP = 41f
        const val SETTLED = 0.02f
        /** How much of the full way one page of the home screen counts for. */
        const val SWIPE = 0.8f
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

    /** Without its pull back to the middle a push from a swipe would stay. */
    val running get() = active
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
    /** How much a near part darkens what is behind it, and how soft the background gets (0-100). */
    const val SHADOW = 30
    const val BLUR = 15
    /** The most the camera moves in or out, as a share of the distance (see [ParallaxLife.zoom]). */
    const val MAX_ZOOM = 0.10f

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

    /** The background alone, out of focus; made when it is first wanted. */
    private val soft by lazy { back?.let { blurred(it) } }
    private var zoom = 0f
    private var midX = 0f
    private var midY = 0f

    /**
     * ([x], [y]) is the tilt, -1..1 each way; [strength] 0..100; [life] floats between the layers.
     * [zoom] moves the camera in (or out, below 0), so near parts grow faster than far ones.
     */
    fun draw(
        canvas: Canvas, w: Float, h: Float, x: Float, y: Float, strength: Int, life: ParallaxLife? = null,
        zoom: Float = 0f, shadow: Int = Parallax.SHADOW, blur: Int = Parallax.BLUR,
    ) {
        val share = strength.coerceIn(0, 100) / 100f
        val travel = minOf(w, h) * Parallax.MAX_TRAVEL * share
        this.zoom = if (deep) zoom.coerceIn(-Parallax.MAX_ZOOM, Parallax.MAX_ZOOM) * (share / 0.6f).coerceAtMost(1f) else 0f
        midX = w / 2f
        midY = h / 2f
        // The far parts spread outwards as the camera comes in, so they need a little room as well.
        place(at, picture.width, picture.height, w, h, travel * (1f - Parallax.FOCUS) + max(w, h) / 2f * Parallax.MAX_ZOOM * Parallax.FOCUS * share)
        val tx = x.coerceIn(-1f, 1f) * travel
        val ty = y.coerceIn(-1f, 1f) * travel
        when {
            !deep -> {
                at.offset(tx * (1f - Parallax.FOCUS), ty * (1f - Parallax.FOCUS))
                canvas.drawBitmap(picture, null, at, paint)
            }
            Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated -> shade(canvas, w, h, tx, ty, travel, shadow / 100f, blur / 100f)
            else -> bend(canvas, tx, ty)
        }
        life?.draw(canvas, w, h, tx, ty, this.zoom) { px, py, z -> clear(px, py, z, tx, ty, w * 0.006f) }
    }

    /** Shrinks it well below what the eye can sharpen again, smoothly both ways. */
    private fun blurred(b: Bitmap): Bitmap {
        var s = b
        val w = max(8, b.width / 5)
        val h = max(8, b.height / 5)
        while (s.width > w * 2) s = Bitmap.createScaledBitmap(s, s.width / 2, s.height / 2, true)
        s = Bitmap.createScaledBitmap(s, w, h, true).copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(w * h)
        s.getPixels(px, 0, w, 0, 0, w, h)
        val out = IntArray(px.size)
        fun pass(from: IntArray, to: IntArray, dx: Int, dy: Int) {
            for (y in 0 until h) for (x in 0 until w) {
                var r = 0
                var g = 0
                var u = 0
                for (k in -3..3) {
                    val c = from[(y + k * dy).coerceIn(0, h - 1) * w + (x + k * dx).coerceIn(0, w - 1)]
                    val m = WEIGHTS[abs(k)]
                    r += (c shr 16 and 255) * m
                    g += (c shr 8 and 255) * m
                    u += (c and 255) * m
                }
                to[y * w + x] = (0xFF shl 24) or (r / 64 shl 16) or (g / 64 shl 8) or (u / 64)
            }
        }
        pass(px, out, 1, 0)
        pass(out, px, 0, 1)
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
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
                val k = at - Parallax.FOCUS
                val c = ((x - this.at.left - k * (tx + zoom * (x - midX))) / this.at.width() * m.width).toInt().coerceIn(0, m.width - 1)
                val r = ((y - this.at.top - k * (ty + zoom * (y - midY))) / this.at.height() * m.height).toInt().coerceIn(0, m.height - 1)
                if ((d[r * m.width + c].toInt() and 255) / 255f >= at) return 0f
                at -= 0.06f
            }
            return 1f
        }
        return (free(px, py) + free(px - step, py) + free(px + step, py) + free(px, py - step) + free(px, py + step)) / 5f
    }

    @RequiresApi(33)
    private fun shade(canvas: Canvas, w: Float, h: Float, tx: Float, ty: Float, travel: Float, shadow: Float, blur: Float) {
        val s = shader as? RuntimeShader ?: RuntimeShader(SHADER).also {
            fun input(b: Bitmap) = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
            it.setInputShader("picture", input(picture))
            it.setInputShader("back", input(back!!))
            // Numbers, not colours: no colour management on a wide-colour screen.
            it.setInputBuffer("maps", input(maps!!))
            it.setFloatUniform("k", maps.width / picture.width.toFloat(), maps.height / picture.height.toFloat())
            it.setFloatUniform("kb", back.width / picture.width.toFloat(), back.height / picture.height.toFloat())
            val far = soft!!
            it.setInputShader("soft", input(far))
            it.setFloatUniform("ks", far.width / picture.width.toFloat(), far.height / picture.height.toFloat())
            shader = it
        }
        val per = picture.width / at.width()
        s.setFloatUniform("origin", at.left, at.top)
        s.setFloatUniform("per", per)
        s.setFloatUniform("move", tx * per, ty * per)
        s.setFloatUniform("zoom", zoom)
        s.setFloatUniform("mid", (midX - at.left) * per, (midY - at.top) * per)
        // The light stands still above the phone, so the shadow slides as the phone tilts under it.
        val long = minOf(w, h) * 0.035f * (0.4f + 0.6f * travel / (minOf(w, h) * Parallax.MAX_TRAVEL))
        s.setFloatUniform("light", (tx * 0.35f - long * 0.35f) * per, (ty * 0.35f - long) * per)
        s.setFloatUniform("shadow", shadow)
        s.setFloatUniform("blur", blur)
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
            val x = at.left + at.width() * (i % (COLS + 1)) / COLS
            val y = at.top + at.height() * (i / (COLS + 1)) / ROWS
            v[i * 2] = x + d * (tx + zoom * (x - midX))
            v[i * 2 + 1] = y + d * (ty + zoom * (y - midY))
        }
        canvas.drawBitmapMesh(picture, COLS, ROWS, v, 0, null, 0, paint)
    }

    companion object {
        private const val COLS = 48
        private const val ROWS = 96
        /** A bell, 64 in all. */
        private val WEIGHTS = intArrayOf(20, 15, 6, 1)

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
            uniform shader soft;
            uniform shader maps;
            uniform float2 origin;
            uniform float per;
            uniform float2 move;
            uniform float zoom;
            uniform float2 mid;
            uniform float2 light;
            uniform float shadow;
            uniform float blur;
            uniform float2 k;
            uniform float2 kb;
            uniform float2 ks;
            const float STEPS = 20.0;
            const float FOCUS = ${Parallax.FOCUS};

            // Where in the picture a look at q arrives at depth z: tilted, and with the camera in or out.
            float2 spot(float2 q, float z) { return q - (z - FOCUS) * (move + zoom * (q - mid)); }

            // The highest the map gets [r] of its points around s.
            float around(float2 s, float r) {
                float2 e = r / k;
                return max(
                    max(maps.eval((s + float2(e.x, 0.0)) * k).r, maps.eval((s - float2(e.x, 0.0)) * k).r),
                    max(maps.eval((s + float2(0.0, e.y)) * k).r, maps.eval((s - float2(0.0, e.y)) * k).r));
            }

            float3 look(float2 q) {
                float z = 0.0;
                // True at the side of something nearer, which the picture shows nothing of.
                float side = 0.0;
                float rim = 0.0;
                for (int i = 0; i <= 20; i++) {
                    float at = 1.0 - float(i) / STEPS;
                    if (maps.eval(spot(q, at) * k).r >= at) {
                        // It lies somewhere in the last step: halve that until it can't be seen,
                        // so slopes are smooth and not in terraces.
                        float near = min(at + 1.0 / STEPS, 1.0);
                        float far = at;
                        for (int n = 0; n < 5; n++) {
                            float half_ = 0.5 * (near + far);
                            if (maps.eval(spot(q, half_) * k).r >= half_) far = half_; else near = half_;
                        }
                        z = far;
                        // On the soft rim of something nearer the map still climbs. Cut there, the
                        // outline is the map's own, as smooth as that is.
                        float2 on = spot(q, z);
                        float here = maps.eval(on * k).r;
                        float up = around(on, 1.5);
                        // Nothing has moved apart yet by less than the rim is wide: it stays whole.
                        float apart = length(move + zoom * (q - mid)) * (max(up, here) - maps.eval(on * k).g) * k.x;
                        if (up - here > 0.05 || here - z > 0.06) {
                            side = smoothstep(0.7, 2.5, apart);
                            rim = 1.0 - side;
                        }
                        break;
                    }
                }
                float2 s = spot(q, z);
                float3 c = picture.eval(s).rgb;
                if (side > 0.0) {
                    float top = z;
                    z = 0.0;
                    // What is next behind it: a part the picture does show, or else the filled-in back.
                    float shown = 0.0;
                    for (int i = 1; i <= 20; i++) {
                        float at = top * (1.0 - float(i) / STEPS);
                        float2 on = spot(q, at);
                        float3 m = maps.eval(on * k).rgb;
                        // Not the rim of the near part itself, which would leave thin lines.
                        if (m.r >= at && m.r - at < 1.3 * top / STEPS + 0.01 && around(on, 3.5) - m.r < 0.04) { z = at; shown = 1.0; break; }
                        if (m.g >= at) { z = at; break; }
                    }
                    s = spot(q, z);
                    c = mix(c, mix(picture.eval(s).rgb, back.eval(s * kb).rgb, maps.eval(s * k).b * (1.0 - shown)), side);
                }
                // The far end goes out of focus. It comes from the background alone, so nothing of
                // what stands in front bleeds into it.
                float away = smoothstep(FOCUS + 0.10, 0.0, z) * blur;
                if (away > 0.004) c = mix(c, soft.eval(s * ks).rgb, min(away * 1.6, 1.0));
                // Whatever stands close in front, towards the light, takes some of it away. It is
                // looked for where it is drawn now, so the shadow goes along with it. The sky is
                // too far off to catch one.
                float catches = shadow * (1.0 - rim) * smoothstep(0.03, 0.22, z);
                if (catches > 0.0) {
                    float dark = 0.0;
                    for (int i = 1; i <= 6; i++) {
                        float t = float(i) / 6.0;
                        float over = z + 0.10 + 0.35 * t;
                        dark += smoothstep(-0.08, 0.06, maps.eval(spot(q + light * t, over) * k).r - over) * (1.25 - t);
                    }
                    c *= 1.0 - catches * min(dark / 2.4, 1.0) * 0.8;
                }
                return c;
            }

            half4 main(float2 p) {
                float2 q = (p - origin) * per;
                float3 c = look(q);
                // At an outline one look per pixel leaves steps; there, three more are averaged in.
                float2 e = 2.0 / k;
                float2 f = spot(q, 0.55);
                float a = maps.eval((f + float2(e.x, 0.0)) * k).r;
                float b = maps.eval((f - float2(e.x, 0.0)) * k).r;
                float u = maps.eval((f + float2(0.0, e.y)) * k).r;
                float d = maps.eval((f - float2(0.0, e.y)) * k).r;
                if (max(abs(a - b), abs(u - d)) > 0.05 || max(maps.eval(spot(q, 1.0) * k).r, a) - min(maps.eval(spot(q, 0.0) * k).r, b) > 0.12) {
                    float2 o = float2(0.375, 0.125) * per;
                    c = 0.25 * (c + look(q + o) + look(q + float2(-o.y, o.x)) + look(q - o));
                }
                return half4(half3(c), 1.0);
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
        private var shadow = Parallax.SHADOW
        private var blur = Parallax.BLUR
        private var swipes = true
        private var posted = false
        private var lastFrame = 0L

        @Volatile private var colors: WallpaperColors? = null

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            setOffsetNotificationsEnabled(true)
            registerReceiver(saver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), null, worker)
        }

        private var page = Float.NaN

        /** Swiping between home pages pushes the picture along, where the home app reports it. */
        override fun onOffsetsChanged(x: Float, y: Float, xStep: Float, yStep: Float, xPixels: Int, yPixels: Int) {
            val was = page
            page = x
            if (was.isNaN() || x == was || xStep <= 0f || xStep > 1f || isPreview) return
            val pages = ((x - was) / xStep).coerceIn(-1f, 1f)
            worker.post {
                if (!shown || !swipes || !sensor.running) return@post
                tilt.swipe(pages * way)
                life.wake()
                frame()
            }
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
            life.arrive()
            if (life.on) frame()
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
            shadow = prefs.getInt(Prefs.PARALLAX_SHADOW, Parallax.SHADOW)
            blur = prefs.getInt(Prefs.PARALLAX_BLUR, Parallax.BLUR)
            swipes = prefs.getBoolean(Prefs.PARALLAX_PAGES, true)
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
            if (tilting || life.arriving) Choreographer.getInstance().postFrameCallback(this)
            else if (living) Choreographer.getInstance().postFrameCallbackDelayed(this, ParallaxLife.PAUSE_MS)
        }

        private fun paint() = synchronized(lock) {
            val holder = surface ?: return@synchronized
            val s = scene ?: return@synchronized
            if (w <= 0 || h <= 0) return@synchronized
            val canvas = runCatching { holder.lockHardwareCanvas() }.getOrNull() ?: return@synchronized
            try {
                s.draw(canvas, w.toFloat(), h.toFloat(), tilt.x * way + life.x, tilt.y * way + life.y, strength, life, life.zoom, shadow, blur)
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
            life.arrive()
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
        if (tilting || life.arriving) Choreographer.getInstance().postFrameCallback(this)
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
        s.draw(canvas, w, h, tilt.x * way + life.x, tilt.y * way + life.y, prefs.getInt(Prefs.PARALLAX_STRENGTH, Parallax.STRENGTH), life,
            life.zoom, prefs.getInt(Prefs.PARALLAX_SHADOW, Parallax.SHADOW), prefs.getInt(Prefs.PARALLAX_BLUR, Parallax.BLUR))
        canvas.restore()
    }
}
