/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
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
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.annotation.TargetApi
import androidx.annotation.StringRes
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/**
 * The status bar icons the user can put a picture over. The battery's settings keep the names they
 * had when it was the only one.
 */
enum class StatusSlot(val prefix: String, @param:StringRes private val titleRes: Int, val glyph: String, val x: Int) {
    BATTERY("battery_", R.string.battery, Glyphs.BATTERY, 28),
    WIFI("pic_wifi_", R.string.wi_fi, Glyphs.WIFI, 76),
    DATA("pic_data_", R.string.mobile_data, Icons.SIGNAL, 56),
    OTHER1("pic_other1_", R.string.another_one, Icons.IMAGE, 100),
    OTHER2("pic_other2_", R.string.one_more, Icons.IMAGE, 124),
    OTHER3("pic_other3_", R.string.and_another, Icons.IMAGE, 148);

    val title get() = tr(titleRes)
    val on get() = prefix + "on"
    val version get() = prefix + "version"
    val size get() = prefix + "size"
    val placeX get() = prefix + "x"
    val placeY get() = prefix + "y"
    val turn get() = prefix + "turn"
    val drain get() = prefix + "drain"
    val from get() = prefix + "from"
    val back get() = prefix + "back"
    /** Hide the picture while its icon isn't there either (Wi-Fi and data). */
    val connected get() = prefix + "connected"
    val isSignal get() = this == WIFI || this == DATA
    val isOther get() = this == OTHER1 || this == OTHER2 || this == OTHER3
}

/** All the user's pictures over the status bar, and what they need to know: battery and signal. */
class StatusPictures(private val service: IslandAccessibilityService) {
    private val prefs = Prefs.get(service)
    private val handler = Handler(Looper.getMainLooper())
    private val signal = SignalWatch(service, handler) { CoreLog.guard(service, "status pictures") { refresh() } }
    private val all = StatusSlot.entries.associateWith { StatusOverlay(service, it, signal) }

    /** The one whose settings page is open: it shows even while it would be hidden. */
    var editing: StatusSlot? = null
        set(v) {
            if (field == v) return
            field = v
            refresh()
        }

    operator fun get(slot: StatusSlot): StatusOverlay = all.getValue(slot)

    fun refresh() {
        val on = Prefs.master(prefs)
        signal.listen(on && prefs.getBoolean(StatusSlot.WIFI.on, false), on && prefs.getBoolean(StatusSlot.DATA.on, false))
        for ((slot, o) in all) o.refresh(editing == slot)
    }

    /** The screen went off or on: nothing of ours stays over AOD. */
    fun onScreen(on: Boolean) {
        if (on) refresh() else all.values.forEach { it.remove() }
    }

    fun stop() {
        signal.listen(wifi = false, data = false)
        all.values.forEach { it.stop() }
    }
}

/** Whether Wi-Fi and mobile data are up, and how strong they are (0-100). Needs no extra permission. */
class SignalWatch(context: Context, private val handler: Handler, private val onChange: () -> Unit) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val tm = context.getSystemService(TelephonyManager::class.java)
    private val wifiNets = HashSet<Network>()
    private val dataNets = HashSet<Network>()
    private var wifiCb: ConnectivityManager.NetworkCallback? = null
    private var dataCb: ConnectivityManager.NetworkCallback? = null
    private var bars: Any? = null
    var wifiLevel = 100
        private set
    var dataLevel = 100
        private set
    val wifiUp get() = wifiNets.isNotEmpty()
    val dataUp get() = dataNets.isNotEmpty()

    fun listen(wifi: Boolean, data: Boolean) {
        if (wifi != (wifiCb != null)) {
            wifiCb = if (wifi) watch(NetworkCapabilities.TRANSPORT_WIFI, wifiNets) else unwatch(wifiCb, wifiNets)
        }
        if (data != (dataCb != null)) {
            dataCb = if (data) watch(NetworkCapabilities.TRANSPORT_CELLULAR, dataNets) else unwatch(dataCb, dataNets)
            bars(data)
        }
    }

    private fun watch(transport: Int, nets: HashSet<Network>): ConnectivityManager.NetworkCallback? {
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                if (nets.add(n)) onChange()
            }
            override fun onLost(n: Network) {
                if (nets.remove(n)) onChange()
            }
            override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) {
                if (transport != NetworkCapabilities.TRANSPORT_WIFI) return
                val l = wifiLevel(c.signalStrength)
                if (l != wifiLevel) {
                    wifiLevel = l
                    onChange()
                }
            }
        }
        val ask = NetworkRequest.Builder().addTransportType(transport).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        return cb.takeIf { runCatching { cm.registerNetworkCallback(ask, cb, handler) }.isSuccess }
    }

    private fun unwatch(cb: ConnectivityManager.NetworkCallback?, nets: HashSet<Network>): ConnectivityManager.NetworkCallback? {
        cb?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        nets.clear()
        return null
    }

    private fun bars(on: Boolean) {
        if (Build.VERSION.SDK_INT < 31) return
        runCatching {
            (bars as? TelephonyCallback)?.let { tm.unregisterTelephonyCallback(it) }
            bars = null
            if (on) {
                val cb = Bars()
                tm.registerTelephonyCallback({ handler.post(it) }, cb)
                bars = cb
            }
        }
    }

    @TargetApi(31)
    private inner class Bars : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
        override fun onSignalStrengthsChanged(s: SignalStrength) {
            val l = s.level.coerceIn(0, 4) * 25
            if (l != dataLevel) {
                dataLevel = l
                onChange()
            }
        }
    }

    companion object {
        /** From dBm: -55 and better is full, -90 is nearly gone. Quarters, like the icon's arcs. */
        fun wifiLevel(dbm: Int): Int =
            if (dbm == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED) 100 else ceil((dbm + 90) / 35f * 4f).toInt().coerceIn(0, 4) * 25
    }
}

/**
 * The user's own picture over one status bar icon. No app can change those icons or ask where they
 * are, so the picture sits in a small window on top, placed by hand. It never takes touches, and
 * goes away in landscape and with the screen off.
 */
class StatusOverlay(private val service: IslandAccessibilityService, private val slot: StatusSlot, private val signal: SignalWatch) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val prefs = Prefs.get(service)
    private val dp = service.resources.displayMetrics.density
    private var view: StatusPicture? = null
    private var normal: Bitmap? = null
    private var charging: Bitmap? = null
    private var version = -1L
    private var charge = 100
    private var plugged = false
    private var listening = false
    /** Where a finger is moving it right now (dp, as in the settings), before that is saved. */
    private var moving: PointF? = null

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = CoreLog.guard(service, "status picture") {
            val was = plugged
            read(i)
            if (was != plugged) refresh(shown) else draw()
        }
    }

    private val level get() = when (slot) {
        StatusSlot.WIFI -> if (signal.wifiUp) signal.wifiLevel else 0
        StatusSlot.DATA -> if (signal.dataUp) signal.dataLevel else 0
        else -> charge
    }

    /** Its page is open. */
    private var shown = false

    private fun read(i: Intent) {
        charge = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    /** Hands the view everything it draws. */
    private fun draw() {
        view?.set(
            picture(), demo ?: level, prefs.getBoolean(slot.drain, false),
            prefs.getString(slot.from, null) ?: Prefs.BATTERY_FROM_TOP,
            prefs.getInt(slot.turn, 0).toFloat(),
        )
    }

    /** The level shown while [playDrain] runs. */
    private var demo: Int? = null
    private var demoAnim: ValueAnimator? = null

    /** Runs the picture from full to empty once and back to the real level, to show the direction. */
    fun playDrain() {
        demoAnim?.cancel()
        if (view == null || !ValueAnimator.areAnimatorsEnabled()) return
        demoAnim = ValueAnimator.ofInt(100, 0, level).apply {
            duration = 2200L
            addUpdateListener {
                demo = it.animatedValue as Int
                draw()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    demo = null
                    draw()
                }
            })
            start()
        }
    }

    private fun picture() = if (plugged) charging ?: normal else normal

    /** Settings, rotation or the charger changed. */
    fun refresh(editing: Boolean) {
        shown = editing
        val on = Prefs.master(prefs) && prefs.getBoolean(slot.on, false)
        if (!on) {
            stop()
            return
        }
        if (!slot.isSignal && !listening) {
            listening = true
            service.registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { read(it) }
        }
        val v = prefs.getLong(slot.version, 0L)
        if (v != version) {
            version = v
            normal = load(service, slot, false)
            charging = load(service, slot, true)
        }
        val pic = picture()
        val portrait = service.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        val gone = !editing && slot.isSignal && prefs.getBoolean(slot.connected, true) &&
            !(if (slot == StatusSlot.WIFI) signal.wifiUp else signal.dataUp)
        if (pic == null || gone || !portrait || StandbyActivity.current != null) {
            remove()
            return
        }
        val h = (prefs.getInt(slot.size, 18) * dp).toInt().coerceAtLeast(1)
        val w = (h * pic.width / pic.height.toFloat()).toInt().coerceIn(1, (120 * dp).toInt())
        // Turned, the picture needs a window as big as the box around it.
        val (boxW, boxH) = StatusPicture.box(w, h, prefs.getInt(slot.turn, 0).toFloat())
        val (_, punchY, _) = service.punchInfo()
        val lp = (view?.layoutParams as? WindowManager.LayoutParams) ?: WindowManager.LayoutParams(
            boxW, boxH,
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
        lp.width = boxW
        lp.height = boxH
        // Measured from the picture's middle, so changing the size keeps it on the icon.
        val x = moving?.x ?: prefs.getInt(slot.placeX, slot.x).toFloat()
        val y = moving?.y ?: prefs.getInt(slot.placeY, 0).toFloat()
        lp.x = (x * dp - boxW / 2f).toInt()
        lp.y = (punchY + y * dp - boxH / 2f).toInt()
        val cur = view
        if (cur == null) {
            val nv = StatusPicture(service)
            val added = runCatching { wm.addView(nv, lp) }
            if (added.isFailure) {
                CoreLog.guard(service, "status picture window") { added.getOrThrow() }
                return
            }
            view = nv
        } else {
            runCatching { wm.updateViewLayout(cur, lp) }
        }
        view?.backing = when (prefs.getString(slot.back, Prefs.BATTERY_BACK_NONE)) {
            Prefs.BATTERY_BACK_BLACK -> Color.BLACK
            Prefs.BATTERY_BACK_WHITE -> Color.WHITE
            else -> Color.TRANSPARENT
        }
        view?.size(w, h)
        draw()
    }

    /** Follows a finger on the settings page, without writing settings on every step. */
    fun moveTo(x: Float, y: Float) {
        moving = PointF(x, y)
        refresh(shown)
    }

    /** The finger let go; the settings hold the place from here. */
    fun moveEnd() {
        moving = null
    }

    fun remove() {
        demoAnim?.cancel()
        view?.let { runCatching { wm.removeViewImmediate(it) } }
        view = null
    }

    fun stop() {
        if (listening) runCatching { service.unregisterReceiver(battery) }
        listening = false
        remove()
    }

    companion object {
        /** Only the battery has a second one, for while it charges. */
        fun file(context: Context, slot: StatusSlot, charging: Boolean = false) = File(
            context.filesDir,
            when {
                slot != StatusSlot.BATTERY -> slot.prefix + "picture.png"
                charging -> "battery_charging.png"
                else -> "battery.png"
            },
        )

        fun load(context: Context, slot: StatusSlot, charging: Boolean): Bitmap? =
            if (charging && slot != StatusSlot.BATTERY) null
            else file(context, slot, charging).takeIf { it.exists() }?.let { f -> runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull() }

        /** Copies a picked picture in, small (it is shown at icon size) and with its transparency. */
        fun import(context: Context, uri: Uri, slot: StatusSlot, charging: Boolean): Boolean =
            importPicture(context, uri, file(context, slot, charging), 320f).also { if (it) touch(context, slot) }

        fun importPicture(context: Context, uri: Uri, to: File, longest: Float): Boolean = runCatching {
            val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val s = longest / maxOf(info.size.width, info.size.height)
                if (s < 1f) d.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
            }
            SafeImport.write(to) { src.compress(Bitmap.CompressFormat.PNG, 100, it) } == SafeImport.Result.OK
        }.getOrDefault(false)

        fun clear(context: Context, slot: StatusSlot, charging: Boolean) {
            file(context, slot, charging).delete()
            touch(context, slot)
        }

        private fun touch(context: Context, slot: StatusSlot) =
            Prefs.get(context).edit().putLong(slot.version, System.currentTimeMillis()).apply()
    }
}

/**
 * Draws the picture, turned; with [drain], the part the battery has used is grey and faint. The
 * edge between the two stays straight on the screen however the picture is turned, so "from the
 * right" always means the right of the screen.
 */
class StatusPicture(context: Context) : View(context) {
    private var bitmap: Bitmap? = null
    private var level = 100
    private var drain = false
    private var from = Prefs.BATTERY_FROM_TOP
    private var turn = 0f
    private var picW = 0
    private var picH = 0
    var backing = Color.TRANSPARENT
        set(v) { field = v; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val back = Paint(Paint.ANTI_ALIAS_FLAG)
    private val empty = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
        alpha = 90
    }
    private val dst = RectF()
    private val full = RectF()
    private val used = RectF()

    fun set(b: Bitmap?, level: Int, drain: Boolean, from: String = Prefs.BATTERY_FROM_TOP, turn: Float = 0f) {
        if (b === bitmap && level == this.level && drain == this.drain && from == this.from && turn == this.turn) return
        bitmap = b
        this.level = level
        this.drain = drain
        this.from = from
        this.turn = turn
        invalidate()
    }

    /** The picture's own size before it is turned, in pixels. */
    fun size(w: Int, h: Int) {
        if (w == picW && h == picH) return
        picW = w
        picH = h
        invalidate()
    }

    // Don't hide this by the status bar's insets: Android only tells a window about bars that are
    // above it. This one is above the status bar, so the bar always reads as hidden here, and
    // hiding with it kept the picture invisible for good.

    override fun onDraw(canvas: Canvas) {
        val b = bitmap ?: return
        val w = if (picW > 0) picW else width
        val h = if (picH > 0) picH else height
        val cx = width / 2f
        val cy = height / 2f
        dst.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        if (backing != Color.TRANSPARENT) {
            back.color = backing
            canvas.save()
            canvas.rotate(turn, cx, cy)
            canvas.drawRect(dst, back)
            canvas.restore()
        }
        full.set(0f, 0f, width.toFloat(), height.toFloat())
        if (!drain) {
            part(canvas, b, full, paint)
            return
        }
        val gone = 1f - level.coerceIn(0, 100) / 100f
        used.set(full)
        when (from) {
            Prefs.BATTERY_FROM_BOTTOM -> { used.top = full.bottom * (1f - gone); full.bottom = used.top }
            Prefs.BATTERY_FROM_LEFT -> { used.right = full.right * gone; full.left = used.right }
            Prefs.BATTERY_FROM_RIGHT -> { used.left = full.right * (1f - gone); full.right = used.left }
            else -> { used.bottom = full.bottom * gone; full.top = used.bottom }
        }
        part(canvas, b, used, empty)
        part(canvas, b, full, paint)
    }

    private fun part(canvas: Canvas, b: Bitmap, clip: RectF, p: Paint) {
        if (clip.isEmpty) return
        canvas.save()
        canvas.clipRect(clip)
        canvas.rotate(turn, width / 2f, height / 2f)
        canvas.drawBitmap(b, null, dst, p)
        canvas.restore()
    }

    companion object {
        /** Width and height of the upright box around a [w] by [h] picture turned by [turn] degrees. */
        fun box(w: Int, h: Int, turn: Float): Pair<Int, Int> {
            val a = Math.toRadians(turn.toDouble())
            val c = abs(cos(a))
            val s = abs(sin(a))
            // A hair off, so a quarter turn doesn't round up to an extra pixel.
            return ceil(w * c + h * s - 0.01).toInt().coerceAtLeast(1) to ceil(w * s + h * c - 0.01).toInt().coerceAtLeast(1)
        }
    }
}
