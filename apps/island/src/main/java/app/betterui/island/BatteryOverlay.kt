/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.net.Uri
import android.os.BatteryManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import java.io.File

/**
 * The user's own picture over the status bar's battery icon. No app can change that icon or ask
 * where it is, so the picture sits in a small window on top of it, placed with sliders. It never
 * takes touches, and goes away in landscape and with the screen off.
 */
class BatteryOverlay(private val service: IslandAccessibilityService) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val prefs = Prefs.get(service)
    private val dp = service.resources.displayMetrics.density
    private var view: BatteryPicture? = null
    private var normal: Bitmap? = null
    private var charging: Bitmap? = null
    private var version = -1L
    private var level = 100
    private var plugged = false
    private var listening = false
    /** Where a finger is moving it right now (dp, as in the settings), before that is saved. */
    private var moving: PointF? = null

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = CoreLog.guard(service, "battery picture") {
            val was = plugged
            read(i)
            if (was != plugged) refresh() else view?.set(picture(), level, prefs.getBoolean(Prefs.BATTERY_DRAIN, false))
        }
    }

    private fun read(i: Intent) {
        level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    private fun picture() = if (plugged) charging ?: normal else normal

    /** Settings, rotation or the charger changed. */
    fun refresh() {
        val on = Prefs.master(prefs) && prefs.getBoolean(Prefs.BATTERY_ON, false)
        if (!on) {
            stop()
            return
        }
        if (!listening) {
            listening = true
            service.registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { read(it) }
        }
        val v = prefs.getLong(Prefs.BATTERY_VERSION, 0L)
        if (v != version) {
            version = v
            normal = load(service, false)
            charging = load(service, true)
        }
        val pic = picture()
        val portrait = service.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        if (pic == null || !portrait || StandbyActivity.current != null) {
            remove()
            return
        }
        val h = (prefs.getInt(Prefs.BATTERY_SIZE, 18) * dp).toInt().coerceAtLeast(1)
        val w = (h * pic.width / pic.height.toFloat()).toInt().coerceIn(1, (120 * dp).toInt())
        val (_, punchY, _) = service.punchInfo()
        val lp = (view?.layoutParams as? WindowManager.LayoutParams) ?: WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.RIGHT
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }
        lp.width = w
        lp.height = h
        // Measured from the picture's middle, so changing the size keeps it on the icon.
        val x = moving?.x ?: prefs.getInt(Prefs.BATTERY_X, 28).toFloat()
        val y = moving?.y ?: prefs.getInt(Prefs.BATTERY_Y, 0).toFloat()
        lp.x = (x * dp - w / 2f).toInt()
        lp.y = (punchY + y * dp - h / 2f).toInt()
        val cur = view
        if (cur == null) {
            val nv = BatteryPicture(service)
            val added = runCatching { wm.addView(nv, lp) }
            if (added.isFailure) {
                CoreLog.guard(service, "battery picture window") { added.getOrThrow() }
                return
            }
            view = nv
        } else {
            runCatching { wm.updateViewLayout(cur, lp) }
        }
        view?.backing = when (prefs.getString(Prefs.BATTERY_BACK, Prefs.BATTERY_BACK_NONE)) {
            Prefs.BATTERY_BACK_BLACK -> Color.BLACK
            Prefs.BATTERY_BACK_WHITE -> Color.WHITE
            else -> Color.TRANSPARENT
        }
        view?.set(pic, level, prefs.getBoolean(Prefs.BATTERY_DRAIN, false))
    }

    /** Follows a finger on the settings page, without writing settings on every step. */
    fun moveTo(x: Float, y: Float) {
        moving = PointF(x, y)
        refresh()
    }

    /** The finger let go; the settings hold the place from here. */
    fun moveEnd() {
        moving = null
    }

    /** The screen went off or on: nothing of ours stays over AOD. */
    fun onScreen(on: Boolean) {
        if (on) refresh() else remove()
    }

    private fun remove() {
        view?.let { runCatching { wm.removeViewImmediate(it) } }
        view = null
    }

    fun stop() {
        if (listening) runCatching { service.unregisterReceiver(battery) }
        listening = false
        remove()
    }

    companion object {
        fun file(context: Context, charging: Boolean) = File(context.filesDir, if (charging) "battery_charging.png" else "battery.png")

        fun load(context: Context, charging: Boolean): Bitmap? =
            file(context, charging).takeIf { it.exists() }?.let { f -> runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull() }

        /** Copies a picked picture in, small (it is shown at icon size) and with its transparency. */
        fun import(context: Context, uri: Uri, charging: Boolean): Boolean = runCatching {
            val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val s = 320f / maxOf(info.size.width, info.size.height)
                if (s < 1f) d.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
            }
            val ok = SafeImport.write(file(context, charging)) { src.compress(Bitmap.CompressFormat.PNG, 100, it) } == SafeImport.Result.OK
            if (ok) touch(context)
            ok
        }.getOrDefault(false)

        fun clear(context: Context, charging: Boolean) {
            file(context, charging).delete()
            touch(context)
        }

        private fun touch(context: Context) =
            Prefs.get(context).edit().putLong(Prefs.BATTERY_VERSION, System.currentTimeMillis()).apply()
    }
}

/** Draws the picture; with [drain], the part above the battery level is grey and faint. */
class BatteryPicture(context: Context) : View(context) {
    private var bitmap: Bitmap? = null
    private var level = 100
    private var drain = false
    var backing = Color.TRANSPARENT
        set(v) { field = v; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val empty = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
        alpha = 90
    }
    private val dst = RectF()

    fun set(b: Bitmap?, level: Int, drain: Boolean) {
        if (b === bitmap && level == this.level && drain == this.drain) return
        bitmap = b
        this.level = level
        this.drain = drain
        invalidate()
    }

    // Don't hide this by the status bar's insets: Android only tells a window about bars that are
    // above it. This one is above the status bar, so the bar always reads as hidden here, and
    // hiding with it kept the picture invisible for good.

    override fun onDraw(canvas: Canvas) {
        val b = bitmap ?: return
        dst.set(0f, 0f, width.toFloat(), height.toFloat())
        if (backing != Color.TRANSPARENT) canvas.drawColor(backing)
        if (!drain) {
            canvas.drawBitmap(b, null, dst, paint)
            return
        }
        val cut = height * (1f - level.coerceIn(0, 100) / 100f)
        canvas.save()
        canvas.clipRect(0f, 0f, dst.right, cut)
        canvas.drawBitmap(b, null, dst, empty)
        canvas.restore()
        canvas.save()
        canvas.clipRect(0f, cut, dst.right, dst.bottom)
        canvas.drawBitmap(b, null, dst, paint)
        canvas.restore()
    }
}
