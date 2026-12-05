/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.lawnchair.wallpaper

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * The wallpaper BetterUi owns. Android doesn't let a launcher read the system wallpaper without
 * "All files access", so BetterUi sets the wallpaper itself (its own default, or a photo the user
 * picks from the home screen menu) and keeps a copy. The liquid glass reads that copy, which is
 * exactly what the system draws behind the home screen: it's made at the screen's own size, so a
 * screen pixel is a wallpaper pixel.
 *
 * When the wallpaper is changed somewhere else, the copy no longer matches and [bitmap] is null,
 * so the glass falls back to its finish without refraction.
 */
object BetterWallpaper {
    private const val FILE = "betterui_wallpaper.png"
    private const val PREFS = "betterui_wallpaper"
    private const val KEY_ID = "id"
    private const val KEY_INIT = "init_v1"

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var cached: Bitmap? = null
    @Volatile private var checkedAt = 0L
    private var loading = false

    /** Called whenever the wallpaper BetterUi owns changes (main thread). */
    var onChanged: (() -> Unit)? = null

    private fun screen(context: Context): Pair<Int, Int> {
        val b = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        // Portrait size, whatever the current rotation.
        return minOf(b.width(), b.height()) to max(b.width(), b.height())
    }

    /**
     * The wallpaper as the system shows it, at screen size, or null when the current wallpaper
     * isn't BetterUi's (or isn't loaded yet; a load starts and [onChanged] fires when it's ready).
     */
    @JvmStatic
    fun bitmap(context: Context): Bitmap? {
        val app = context.applicationContext
        val now = android.os.SystemClock.uptimeMillis()
        if (now - checkedAt > 2000L) {
            checkedAt = now
            if (!isOurs(app)) {
                cached = null
                return null
            }
        }
        cached?.let { return it }
        load(app)
        return null
    }

    private fun isOurs(context: Context): Boolean {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_ID, -1)
        if (stored == -1 || !File(context.filesDir, FILE).exists()) return false
        val current = runCatching {
            WallpaperManager.getInstance(context).getWallpaperId(WallpaperManager.FLAG_SYSTEM)
        }.getOrNull() ?: return true
        return current == stored
    }

    private fun load(context: Context) {
        if (loading) return
        loading = true
        io.execute {
            val b = runCatching {
                BitmapFactory.decodeFile(File(context.filesDir, FILE).path, BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.HARDWARE
                })
            }.getOrNull()
            main.post {
                loading = false
                cached = b
                if (b != null) onChanged?.invoke()
            }
        }
    }

    /** First run: BetterUi's own wallpaper goes on, so the glass has something to bend. */
    @JvmStatic
    fun ensureDefault(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_INIT, false)) return
        prefs.edit().putBoolean(KEY_INIT, true).apply()
        useDefault(app)
    }

    @JvmStatic
    fun useDefault(context: Context, done: ((Boolean) -> Unit)? = null) {
        val app = context.applicationContext
        val (w, h) = screen(app)
        io.execute { finish(app, runCatching { apply(app, makeDefault(w, h)) }.getOrDefault(false), done) }
    }

    /** A photo the user picked: cropped to fill the screen, then set and kept. */
    @JvmStatic
    fun usePhoto(context: Context, uri: Uri, done: ((Boolean) -> Unit)? = null) {
        val app = context.applicationContext
        val (w, h) = screen(app)
        io.execute {
            val ok = runCatching {
                val src = app.contentResolver.openInputStream(uri).use { input ->
                    // Decode near screen size: a 50 MP photo would not fit in memory.
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    app.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= w && bounds.outHeight / (sample * 2) >= h) sample *= 2
                    BitmapFactory.decodeStream(input, null, BitmapFactory.Options().apply { inSampleSize = sample })
                } ?: return@runCatching false
                apply(app, centerCrop(src, w, h))
            }.getOrDefault(false)
            finish(app, ok, done)
        }
    }

    private fun finish(context: Context, ok: Boolean, done: ((Boolean) -> Unit)?) {
        main.post {
            if (ok) {
                cached = null
                checkedAt = 0L
                load(context)
            }
            done?.invoke(ok)
        }
    }

    private fun apply(context: Context, bitmap: Bitmap): Boolean {
        // Own temp file, then one rename: a failed or overlapping write never leaves a broken file.
        val target = File(context.filesDir, FILE)
        val tmp = File.createTempFile("$FILE.", ".part", context.filesDir)
        try {
            tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) return false
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        val wm = WallpaperManager.getInstance(context)
        val id = wm.setBitmap(bitmap, null, true, WallpaperManager.FLAG_SYSTEM)
        val stored = if (id > 0) id else runCatching { wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM) }.getOrDefault(0)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_ID, stored).apply()
        return true
    }

    private fun centerCrop(src: Bitmap, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val s = max(w / src.width.toFloat(), h / src.height.toFloat())
        val m = Matrix().apply {
            setScale(s, s)
            postTranslate((w - src.width * s) / 2f, (h - src.height * s) / 2f)
        }
        Canvas(out).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return out
    }

    /**
     * BetterUi's own wallpaper, drawn at runtime (no image ships with the app): a deep blue to
     * violet field with soft light pools, a few tall capsules and fine diagonal lines. The lines
     * and edges are there on purpose, so the glass has detail to bend.
     */
    fun makeDefault(w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        p.shader = LinearGradient(0f, 0f, w * 0.35f, h.toFloat(),
            intArrayOf(0xFF2B4C7E.toInt(), 0xFF27355F.toInt(), 0xFF1B1D3A.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        fun glow(cx: Float, cy: Float, r: Float, color: Int) {
            p.shader = RadialGradient(cx, cy, r, color, color and 0x00FFFFFF, Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, r, p)
        }
        glow(w * 0.15f, h * 0.18f, w * 0.9f, 0x806FA8DC.toInt())
        glow(w * 0.95f, h * 0.55f, w * 0.85f, 0x707A5CC7)
        glow(w * 0.3f, h * 0.95f, w * 0.9f, 0x60464D9E)
        glow(w * 0.7f, h * 0.08f, w * 0.5f, 0x40B9C6F2)
        // Fine diagonal lines across the upper left, catching the light.
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = w / 540f
        for (i in 0 until 26) {
            val x = -w * 0.2f + i * w * 0.028f
            p.color = Color.argb(28 + (i % 3) * 10, 220, 230, 255)
            c.drawLine(x, 0f, x + w * 0.42f, h * 0.42f, p)
        }
        p.style = Paint.Style.FILL
        // Tall capsules, like light through a window.
        fun capsule(l: Float, t: Float, cw: Float, ch: Float, top: Int, bottom: Int) {
            p.shader = LinearGradient(0f, t, 0f, t + ch, top, bottom, Shader.TileMode.CLAMP)
            c.drawRoundRect(RectF(l, t, l + cw, t + ch), cw / 2f, cw / 2f, p)
        }
        capsule(w * 0.64f, -h * 0.08f, w * 0.27f, h * 0.36f, 0xFFB9B6EC.toInt(), 0xFF9C9AD8.toInt())
        capsule(w * 0.06f, h * 0.30f, w * 0.22f, h * 0.30f, 0x996C9BD0.toInt(), 0x334E6FB0)
        capsule(w * 0.80f, h * 0.62f, w * 0.30f, h * 0.30f, 0x667C6BC9, 0x224A3F8C)
        p.shader = null
        return out
    }
}
