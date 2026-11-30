/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.util.Date

/**
 * The BetterUi control panel. Opens from the top-right corner and "pours" in: the sheet springs out
 * of the corner, then each tile drops in after it, ordered by distance from the corner, with a
 * low-damping spring so everything wobbles into place (ColorOS-style).
 *
 * Rootless limits: Wi-Fi, mobile data, Bluetooth, airplane mode and location can only open the
 * system panel or page. Torch, Do not disturb, auto-rotate, brightness and volume work directly
 * (the last three need the matching permission, which Setup asks for).
 */
class ControlPanel(private val service: AccessibilityService, private val media: MediaWatcher) {

    private val ctx: Context = service
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val dp = ctx.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())

    private var root: PanelRoot? = null
    private var content: LinearLayout? = null
    private var mediaSlot: FrameLayout? = null
    private var notificationSlot: LinearLayout? = null
    private var closing = false

    private val camera = ctx.getSystemService(CameraManager::class.java)
    private val torchId: String? by lazy {
        runCatching {
            camera.cameraIdList.firstOrNull {
                camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull()
    }
    private var torchOn = false
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchId) {
                torchOn = enabled
                refreshTiles()
            }
        }
    }
    private val notificationsChanged: () -> Unit = { bindNotifications() }

    val isShowing get() = root != null

    // ---- show / hide -------------------------------------------------------------------------

    fun show() {
        if (root != null) return
        closing = false
        val r = PanelRoot(ctx) { hide() }
        val c = buildContent()
        r.addView(c, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        r.content = c
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            dimAmount = 0.4f
            // A light frosted backdrop where the device supports cross-window blur.
            if (Build.VERSION.SDK_INT >= 31) {
                flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                blurBehindRadius = (48 * dp).toInt()
            }
        }
        wm.addView(r, lp)
        root = r
        content = c
        torchId?.let { runCatching { camera.registerTorchCallback(torchCallback, handler) } }
        Hub.onNotificationsChanged(notificationsChanged)
        c.alpha = 0f
        c.post { pourIn(c) }
    }

    fun hide() {
        val r = root ?: return
        val c = content ?: return
        if (closing) return
        closing = true
        c.animate().cancel()
        c.pivotX = c.width.toFloat()
        c.pivotY = 0f
        c.animate()
            .scaleX(0.35f).scaleY(0.35f).alpha(0f)
            .translationX(24 * dp).translationY(-24 * dp)
            .setDuration(190)
            .setInterpolator(AccelerateInterpolator(1.6f))
            .withEndAction { removeNow(r) }
            .start()
    }

    fun hideNow() {
        root?.let { removeNow(it) }
    }

    private fun removeNow(r: View) {
        runCatching { wm.removeView(r) }
        torchId?.let { runCatching { camera.unregisterTorchCallback(torchCallback) } }
        Hub.remove(notificationsChanged)
        root = null
        content = null
        closing = false
    }

    fun onMediaChanged() {
        if (root != null) bindMedia()
    }

    // ---- the pour ----------------------------------------------------------------------------

    private fun spring(view: View, prop: DynamicAnimation.ViewProperty, to: Float, damping: Float, stiffness: Float) {
        SpringAnimation(view, prop, to).apply {
            spring = SpringForce(to).setDampingRatio(damping).setStiffness(stiffness)
            start()
        }
    }

    private fun pourIn(c: LinearLayout) {
        c.pivotX = c.width.toFloat()
        c.pivotY = 0f
        c.scaleX = 0.3f
        c.scaleY = 0.2f
        c.translationX = 30 * dp
        c.translationY = -30 * dp
        c.alpha = 1f
        spring(c, DynamicAnimation.SCALE_X, 1f, 0.62f, 380f)
        spring(c, DynamicAnimation.SCALE_Y, 1f, 0.48f, 320f) // stretches a bit more: the "pour"
        spring(c, DynamicAnimation.TRANSLATION_X, 0f, 0.7f, 420f)
        spring(c, DynamicAnimation.TRANSLATION_Y, 0f, 0.55f, 380f)

        // Every tile and card follows, ordered by its distance from the top-right corner: the
        // liquid reaches it in turn and it wobbles into place.
        val corner = IntArray(2)
        c.getLocationOnScreen(corner)
        val cornerX = corner[0] + c.width.toFloat()
        val cornerY = corner[1].toFloat()
        val loc = IntArray(2)
        for (v in pourViews) {
            v.getLocationOnScreen(loc)
            val dist = kotlin.math.hypot(cornerX - (loc[0] + v.width), loc[1] - cornerY)
            v.alpha = 0f
            v.scaleX = 0.5f
            v.scaleY = 0.5f
            v.pivotX = v.width.toFloat()
            v.pivotY = 0f
            handler.postDelayed({
                v.animate().alpha(1f).setDuration(120).start()
                spring(v, DynamicAnimation.SCALE_X, 1f, 0.42f, 420f)
                spring(v, DynamicAnimation.SCALE_Y, 1f, 0.36f, 360f)
            }, 30L + (dist / (3.2f * dp)).toLong())
        }
    }

    // ---- content (One UI 9 quick panel layout, from the CONTROL_PANEL capture) ---------------

    private val pourViews = mutableListOf<View>()
    private val refreshables = mutableListOf<Refreshable>()

    private fun px(v: Float) = (v * dp).toInt()

    private fun text(size: Float, weight: Int = 400, alpha: Int = 255) = TextView(ctx).apply {
        textSize = size
        setTextColor((alpha shl 24) or 0xFFFFFF)
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, weight, false)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun <T : View> T.pour(): T = also { pourViews += it }

    private fun buildContent(): LinearLayout {
        pourViews.clear()
        refreshables.clear()
        val c = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val top = wm.currentWindowMetrics.windowInsets.getInsets(WindowInsets.Type.statusBars()).top
            setPadding(px(16f), top + px(14f), px(16f), px(16f))
            clipChildren = false
            clipToPadding = false
        }
        val gap = px(12f)
        val colGap = px(18f)

        // Header: 10:01 Sun 29 Nov ......... edit, power, settings
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6f), 0, 0, px(4f))
        }
        header.addView(text(30f, 700).apply { text = DateFormat.getTimeFormat(ctx).format(Date()) })
        header.addView(
            text(17f, 600).apply {
                text = DateFormat.format("EEE d MMM", Date())
                setPadding(px(8f), px(6f), 0, 0)
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        val hb = px(44f)
        header.addView(GlyphButton(ctx, Glyphs.EDIT) {
            android.widget.Toast.makeText(ctx, "Long-press a tile to make it smaller or bigger", android.widget.Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(hb, hb))
        header.addView(GlyphButton(ctx, Glyphs.POWER) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)
            hide()
        }, LinearLayout.LayoutParams(hb, hb))
        header.addView(GlyphButton(ctx, Glyphs.SETTINGS) {
            startAndClose(Intent(Settings.ACTION_SETTINGS))
        }, LinearLayout.LayoutParams(hb, hb))
        c.addView(header)

        val specs = tileSpecs()
        fun spec(id: String) = specs.first { it.id == id }

        // Two columns.
        val columns = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
        }
        val left = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
        }
        val ms = FrameLayout(ctx).pour()
        mediaSlot = ms
        left.addView(ms, LinearLayout.LayoutParams(-1, px(155f)))
        bindMedia()
        for (id in listOf("dnd", "torch", "rotate")) {
            val tile = PillTile(ctx, spec(id)).pour()
            tile.compact = Prefs.get(ctx).getBoolean(Prefs.WIDE_TILE_PREFIX + id + "_compact", false)
            tile.setOnLongClickListener {
                tile.compact = !tile.compact
                Prefs.get(ctx).edit().putBoolean(Prefs.WIDE_TILE_PREFIX + id + "_compact", tile.compact).apply()
                tile.jiggle()
                tile.invalidate()
                true
            }
            refreshables += tile
            left.addView(tile, LinearLayout.LayoutParams(-1, px(72f)).apply { topMargin = gap })
        }
        columns.addView(left, LinearLayout.LayoutParams(0, -2, 1f))

        val right = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
        }
        val circle = px(65f)
        for (row in listOf(listOf("bluetooth", "sound"), listOf("wifi", "data"))) {
            val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (id in row) {
                val cell = FrameLayout(ctx)
                val tile = CircleTile(ctx, spec(id), small = false).pour()
                refreshables += tile
                cell.addView(tile, FrameLayout.LayoutParams(circle, circle, Gravity.CENTER))
                r.addView(cell, LinearLayout.LayoutParams(0, circle, 1f))
            }
            right.addView(r, LinearLayout.LayoutParams(-1, -2).apply { if (row[0] == "wifi") topMargin = gap })
        }
        val sliders = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val audio = ctx.getSystemService(AudioManager::class.java)
        val brightness = VerticalSlider(ctx, Glyphs.SUN, 0xFFFF7A1A.toInt(), getter = {
            Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
        }, setter = { v ->
            if (Settings.System.canWrite(ctx)) {
                Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, (v * 254).toInt() + 1)
                true
            } else {
                openWriteSettings()
                false
            }
        }).pour()
        val volume = VerticalSlider(ctx, Glyphs.NOTE, ON_GLYPH, getter = {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            audio.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat()
        }, setter = { v ->
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v * max), 0)
            true
        }).pour()
        refreshables += brightness
        refreshables += volume
        val sliderH = px(155f + 3 * 72f + 3 * 12f) - 2 * circle - 2 * gap
        for (s in listOf(brightness, volume)) {
            val cell = FrameLayout(ctx)
            cell.addView(s, FrameLayout.LayoutParams(px(67f), sliderH, Gravity.CENTER))
            sliders.addView(cell, LinearLayout.LayoutParams(0, sliderH, 1f))
        }
        right.addView(sliders, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap })
        columns.addView(right, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = colGap })
        c.addView(columns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })

        // The card of small toggles.
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = glass(ctx, 34f)
            setPadding(px(10f), px(16f), px(10f), px(16f))
            clipChildren = false
        }.pour()
        val small = px(43f)
        listOf(listOf("airplane", "location", "hotspot", "nfc"), listOf("saver", "cast", "dark", "datasaver")).forEachIndexed { i, row ->
            val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (id in row) {
                val cell = FrameLayout(ctx)
                val tile = CircleTile(ctx, spec(id), small = true)
                refreshables += tile
                cell.addView(tile, FrameLayout.LayoutParams(small, small, Gravity.CENTER))
                r.addView(cell, LinearLayout.LayoutParams(0, small, 1f))
            }
            card.addView(r, LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = px(20f) })
        }
        c.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap })

        // Notifications.
        val ns = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        notificationSlot = ns
        c.addView(ns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap })
        bindNotifications()

        refreshTiles()
        return c
    }

    private fun bindMedia() {
        val slot = mediaSlot ?: return
        slot.removeAllViews()
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = glass(ctx, 36f)
            setPadding(px(18f), px(16f), px(18f), px(12f))
            setOnClickListener {
                media.controller?.sessionActivity?.let { IslandAccessibilityService.sendAllowingStart(ctx, it) }
                hide()
            }
        }
        val hasMedia = media.controller != null
        box.addView(text(15f, 600).apply { text = if (hasMedia) media.title ?: "" else "No media" })
        box.addView(text(13f, 400, 180).apply { text = if (hasMedia) media.artist ?: "" else "" })
        val controls = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val b = px(48f)
        controls.addView(GlyphButton(ctx, Glyphs.PREV, 28f) { media.previous() }, LinearLayout.LayoutParams(b, b))
        controls.addView(
            GlyphButton(ctx, if (media.isPlaying) Glyphs.PAUSE else Glyphs.PLAY, 30f) { media.playPause() },
            LinearLayout.LayoutParams(b, b).apply { leftMargin = px(10f); rightMargin = px(10f) },
        )
        controls.addView(GlyphButton(ctx, Glyphs.NEXT, 28f) { media.next() }, LinearLayout.LayoutParams(b, b))
        box.addView(controls, LinearLayout.LayoutParams(-1, 0, 1f))
        slot.addView(box, FrameLayout.LayoutParams(-1, -1))
    }

    private fun bindNotifications() {
        val slot = notificationSlot ?: return
        slot.removeAllViews()
        if (MediaListenerService.instance == null) {
            slot.addView(text(13f, 400, 170).apply { text = "Allow notification access in BetterUi Island to see notifications here."; maxLines = 3 })
            return
        }
        val items = MediaListenerService.currentNotifications()
            .filter { it.packageName != ctx.packageName && !it.isOngoing }
            .filter { it.notification.extras.getCharSequence(Notification.EXTRA_TITLE) != null }
            .sortedByDescending { it.postTime }
            .take(8)
        if (items.isEmpty()) return
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6f), 0, px(6f), px(6f))
        }
        head.addView(text(14f, 600).apply { text = "Notifications" }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(
            text(14f, 600, 210).apply {
                text = "Clear"
                setOnClickListener { runCatching { MediaListenerService.instance?.cancelAllNotifications() } }
            },
        )
        slot.addView(head)
        for (sbn in items) {
            val n = sbn.notification
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                background = glass(ctx, 26f)
                setPadding(px(14f), px(12f), px(14f), px(12f))
                setOnClickListener {
                    n.contentIntent?.let { IslandAccessibilityService.sendAllowingStart(ctx, it) }
                    if ((n.flags and Notification.FLAG_AUTO_CANCEL) != 0) {
                        runCatching { MediaListenerService.instance?.cancelNotification(sbn.key) }
                    }
                    hide()
                }
            }
            val icon = ImageView(ctx).apply {
                runCatching { setImageIcon(n.smallIcon) }
                setColorFilter(0xFFFFFFFF.toInt())
            }
            card.addView(icon, LinearLayout.LayoutParams(px(20f), px(20f)).apply { topMargin = px(2f) })
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(10f), 0, 0, 0)
            }
            col.addView(text(14f, 600).apply { text = n.extras.getCharSequence(Notification.EXTRA_TITLE) })
            n.extras.getCharSequence(Notification.EXTRA_TEXT)?.let { body ->
                col.addView(text(13f, 400, 200).apply { text = body; maxLines = 2 })
            }
            card.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            slot.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8f) })
        }
    }

    // ---- tiles -------------------------------------------------------------------------------

    private fun refreshTiles() = refreshables.forEach { it.refresh() }

    private fun startAndClose(intent: Intent) {
        try {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: RuntimeException) {
            return
        }
        hide()
    }

    private fun openWriteSettings() = startAndClose(
        Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + ctx.packageName)),
    )

    private fun tileSpecs(): List<TileSpec> {
        val wifi = ctx.getSystemService(WifiManager::class.java)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val lm = ctx.getSystemService(LocationManager::class.java)
        val bt = ctx.getSystemService(BluetoothManager::class.java)
        val audio = ctx.getSystemService(AudioManager::class.java)
        val ui = ctx.getSystemService(android.app.UiModeManager::class.java)
        val power = ctx.getSystemService(android.os.PowerManager::class.java)
        val nfc = runCatching { android.nfc.NfcAdapter.getDefaultAdapter(ctx) }.getOrNull()
        fun dndOn() = nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
        return listOf(
            TileSpec("wifi", "Wi-Fi", Glyphs.WIFI, { runCatching { wifi.isWifiEnabled }.getOrDefault(false) }) {
                startAndClose(Intent(Settings.Panel.ACTION_WIFI))
            },
            TileSpec("bluetooth", "Bluetooth", Glyphs.BLUETOOTH, {
                try { bt.adapter?.isEnabled == true } catch (e: SecurityException) { false }
            }) {
                startAndClose(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            },
            TileSpec("data", "Mobile data", Glyphs.DATA, {
                cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
            }) {
                startAndClose(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
            },
            TileSpec("sound", "Sound", Glyphs.MUTE, { audio.ringerMode != AudioManager.RINGER_MODE_NORMAL }) {
                // Sound <-> vibrate works without extra access; silent needs DND access.
                runCatching {
                    audio.ringerMode = if (audio.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
                        AudioManager.RINGER_MODE_VIBRATE
                    } else {
                        AudioManager.RINGER_MODE_NORMAL
                    }
                }
            },
            TileSpec("airplane", "Airplane mode", Glyphs.AIRPLANE, {
                Settings.Global.getInt(ctx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
            }) {
                startAndClose(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS))
            },
            TileSpec("torch", "Torch", Glyphs.TORCH, { torchOn }) {
                torchId?.let { id -> runCatching { camera.setTorchMode(id, !torchOn) } }
            },
            TileSpec("dnd", "Do not disturb", Glyphs.MOON, { dndOn() }, subtitle = { if (dndOn()) "On" else null }) {
                if (nm.isNotificationPolicyAccessGranted) {
                    nm.setInterruptionFilter(
                        if (dndOn()) NotificationManager.INTERRUPTION_FILTER_ALL else NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                    )
                } else {
                    startAndClose(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                }
            },
            TileSpec("rotate", "Auto rotate", Glyphs.ROTATE, {
                Settings.System.getInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
            }, subtitle = {
                if (Settings.System.getInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1) null else "Portrait"
            }) {
                if (Settings.System.canWrite(ctx)) {
                    val on = Settings.System.getInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
                    Settings.System.putInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (on) 0 else 1)
                } else {
                    openWriteSettings()
                }
            },
            TileSpec("location", "Location", Glyphs.LOCATION, { lm.isLocationEnabled }) {
                startAndClose(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            },
            TileSpec("hotspot", "Hotspot", Glyphs.HOTSPOT, { false }) {
                startAndClose(Intent(Settings.ACTION_WIRELESS_SETTINGS))
            },
            TileSpec("nfc", "NFC", Glyphs.NFC, { nfc?.isEnabled == true }) {
                startAndClose(Intent(Settings.ACTION_NFC_SETTINGS))
            },
            TileSpec("saver", "Power saving", Glyphs.BATTERY, { power.isPowerSaveMode }) {
                startAndClose(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
            },
            TileSpec("cast", "Smart View", Glyphs.CAST, { false }) {
                startAndClose(Intent(Settings.ACTION_CAST_SETTINGS))
            },
            TileSpec("dark", "Dark mode", Glyphs.MOON, { ui.nightMode == android.app.UiModeManager.MODE_NIGHT_YES }) {
                startAndClose(Intent(Settings.ACTION_DISPLAY_SETTINGS))
            },
            TileSpec("datasaver", "Data saver", Glyphs.DATA, {
                cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
            }) {
                startAndClose(Intent(Settings.ACTION_DATA_ROAMING_SETTINGS))
            },
        )
    }

    /** Full-screen root: a tap outside the content, a swipe up, or Back closes the panel. */
    @SuppressLint("ViewConstructor")
    private class PanelRoot(context: Context, private val onClose: () -> Unit) : FrameLayout(context) {
        var content: View? = null
        private var downY = 0f
        private val slop = 60 * context.resources.displayMetrics.density

        init {
            isFocusableInTouchMode = true
            clipChildren = false
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            requestFocus()
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP) onClose()
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> downY = ev.y
                MotionEvent.ACTION_MOVE -> if (downY - ev.y > slop) return true
            }
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> downY = event.y
                MotionEvent.ACTION_MOVE -> if (downY - event.y > slop) onClose()
                MotionEvent.ACTION_UP -> {
                    val c = content
                    if (c == null || event.y > c.bottom) onClose()
                }
            }
            return true
        }
    }

    companion object {
        const val COLUMNS = 4
    }
}
