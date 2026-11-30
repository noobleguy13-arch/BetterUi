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
import android.transition.ChangeBounds
import android.transition.TransitionManager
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
    private var tiles: List<TileView> = emptyList()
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
            dimAmount = 0.3f
            // A light frosted backdrop where the device supports cross-window blur.
            if (Build.VERSION.SDK_INT >= 31) {
                flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                blurBehindRadius = (28 * dp).toInt()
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

        // Sections, top to bottom.
        for (i in 0 until c.childCount) {
            val child = c.getChildAt(i)
            child.alpha = 0f
            child.translationY = -18 * dp * (i + 1)
            handler.postDelayed({
                child.animate().alpha(1f).setDuration(140).start()
                spring(child, DynamicAnimation.TRANSLATION_Y, 0f, 0.5f, 300f)
            }, 30L * i)
        }

        // Tiles, ordered by distance from the top-right corner: the liquid reaches them in turn.
        for (t in tiles) {
            val dist = (COLUMNS - 1 - t.column) + t.row
            t.scaleX = 0.4f
            t.scaleY = 0.4f
            t.pivotX = t.width.toFloat()
            t.pivotY = 0f
            handler.postDelayed({
                spring(t, DynamicAnimation.SCALE_X, 1f, 0.42f, 420f)
                spring(t, DynamicAnimation.SCALE_Y, 1f, 0.38f, 380f)
            }, 40L + 32L * dist)
        }
    }

    // ---- content -----------------------------------------------------------------------------

    private fun glassCard(radius: Float = 26f): GradientDrawable = GradientDrawable().apply {
        cornerRadius = radius * dp
        setColor(0x33FFFFFF)
        setStroke((1 * dp).toInt().coerceAtLeast(1), 0x2EFFFFFF)
    }

    private fun text(size: Float, bold: Boolean = false, alpha: Int = 255) = TextView(ctx).apply {
        textSize = size
        setTextColor((alpha shl 24) or 0xFFFFFF)
        if (bold) typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 600, false)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun buildContent(): LinearLayout {
        val c = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val top = wm.currentWindowMetrics.windowInsets.getInsets(WindowInsets.Type.statusBars()).top
            setPadding((16 * dp).toInt(), top + (12 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
            clipChildren = false
            clipToPadding = false
        }
        val gap = (12 * dp).toInt()

        // Clock.
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding((6 * dp).toInt(), 0, (6 * dp).toInt(), 0)
        }
        header.addView(text(34f, bold = true).apply { text = DateFormat.getTimeFormat(ctx).format(Date()) })
        header.addView(
            text(14f, alpha = 200).apply {
                text = DateFormat.format("EEE, MMM d", Date())
                setPadding((10 * dp).toInt(), 0, 0, (6 * dp).toInt())
            },
        )
        c.addView(header)

        // Tiles.
        val grid = TileGrid(ctx, COLUMNS, (10 * dp).toInt())
        tiles = tileSpecs().map { spec ->
            TileView(ctx, spec).also { tile ->
                tile.wide = Prefs.get(ctx).getBoolean(Prefs.WIDE_TILE_PREFIX + spec.id, spec.id == "wifi" || spec.id == "bluetooth")
                tile.setOnClickListener {
                    spec.onClick()
                    refreshTiles()
                }
                tile.setOnLongClickListener {
                    // Resize: 1x1 <-> 2x1, animated.
                    tile.wide = !tile.wide
                    Prefs.get(ctx).edit().putBoolean(Prefs.WIDE_TILE_PREFIX + spec.id, tile.wide).apply()
                    TransitionManager.beginDelayedTransition(grid, ChangeBounds().setDuration(260))
                    grid.requestLayout()
                    true
                }
                grid.addView(tile)
            }
        }
        refreshTiles()
        c.addView(grid, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap })

        // Sliders.
        val audio = ctx.getSystemService(AudioManager::class.java)
        val brightness = SliderView(ctx, Glyphs.SUN, getter = {
            Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
        }, setter = { v ->
            if (Settings.System.canWrite(ctx)) {
                Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, (v * 254).toInt() + 1)
                true
            } else {
                openWriteSettings()
                false
            }
        })
        val volume = SliderView(ctx, Glyphs.VOLUME, getter = {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            audio.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat()
        }, setter = { v ->
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v * max), 0)
            true
        })
        c.addView(brightness, LinearLayout.LayoutParams(-1, (56 * dp).toInt()).apply { topMargin = gap })
        c.addView(volume, LinearLayout.LayoutParams(-1, (56 * dp).toInt()).apply { topMargin = (10 * dp).toInt() })

        // Media.
        val ms = FrameLayout(ctx)
        mediaSlot = ms
        c.addView(ms, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap })
        bindMedia()

        // Notifications.
        val ns = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        notificationSlot = ns
        c.addView(ns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap })
        bindNotifications()
        return c
    }

    private fun bindMedia() {
        val slot = mediaSlot ?: return
        slot.removeAllViews()
        if (media.controller == null) {
            slot.visibility = View.GONE
            return
        }
        slot.visibility = View.VISIBLE
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = glassCard()
            val p = (12 * dp).toInt()
            setPadding(p, p, p, p)
        }
        val art = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = 14 * dp; setColor(0x33000000) }
            media.art?.let { setImageBitmap(it) }
        }
        row.addView(art, LinearLayout.LayoutParams((52 * dp).toInt(), (52 * dp).toInt()))
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * dp).toInt(), 0, (8 * dp).toInt(), 0)
        }
        col.addView(text(15f, bold = true).apply { text = media.title ?: "" })
        col.addView(text(13f, alpha = 190).apply { text = media.artist ?: "" })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        val size = (40 * dp).toInt()
        row.addView(GlyphButton(ctx, Glyphs.PREV) { media.previous() }, LinearLayout.LayoutParams(size, size))
        row.addView(
            GlyphButton(ctx, if (media.isPlaying) Glyphs.PAUSE else Glyphs.PLAY) { media.playPause() },
            LinearLayout.LayoutParams(size, size),
        )
        row.addView(GlyphButton(ctx, Glyphs.NEXT) { media.next() }, LinearLayout.LayoutParams(size, size))
        slot.addView(row)
    }

    private fun bindNotifications() {
        val slot = notificationSlot ?: return
        slot.removeAllViews()
        val items = MediaListenerService.currentNotifications()
            .filter { it.packageName != ctx.packageName && !it.isOngoing }
            .filter { it.notification.extras.getCharSequence(Notification.EXTRA_TITLE) != null }
            .sortedByDescending { it.postTime }
            .take(8)
        if (MediaListenerService.instance == null) {
            slot.addView(text(13f, alpha = 170).apply { text = "Allow notification access in BetterUi Island to see notifications here." ; maxLines = 3 })
            return
        }
        if (items.isEmpty()) return
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((6 * dp).toInt(), 0, (6 * dp).toInt(), (6 * dp).toInt())
        }
        head.addView(text(14f, bold = true).apply { text = "Notifications" }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(
            text(14f, alpha = 210).apply {
                text = "Clear"
                setOnClickListener {
                    runCatching { MediaListenerService.instance?.cancelAllNotifications() }
                }
            },
        )
        slot.addView(head)
        for (sbn in items) {
            val n = sbn.notification
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                background = glassCard(22f)
                val p = (12 * dp).toInt()
                setPadding(p, p, p, p)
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
            card.addView(icon, LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()).apply { topMargin = (2 * dp).toInt() })
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((10 * dp).toInt(), 0, 0, 0)
            }
            col.addView(text(14f, bold = true).apply { text = n.extras.getCharSequence(Notification.EXTRA_TITLE) })
            n.extras.getCharSequence(Notification.EXTRA_TEXT)?.let { body ->
                col.addView(text(13f, alpha = 200).apply { text = body; maxLines = 2 })
            }
            card.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            slot.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (8 * dp).toInt() })
        }
    }

    // ---- tiles -------------------------------------------------------------------------------

    private fun refreshTiles() = tiles.forEach { it.refresh() }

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
            TileSpec("airplane", "Airplane", Glyphs.AIRPLANE, {
                Settings.Global.getInt(ctx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
            }) {
                startAndClose(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS))
            },
            TileSpec("torch", "Torch", Glyphs.TORCH, { torchOn }) {
                torchId?.let { id -> runCatching { camera.setTorchMode(id, !torchOn) } }
            },
            TileSpec("dnd", "Do not disturb", Glyphs.MOON, {
                nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
            }) {
                if (nm.isNotificationPolicyAccessGranted) {
                    val on = nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
                    nm.setInterruptionFilter(
                        if (on) NotificationManager.INTERRUPTION_FILTER_ALL else NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                    )
                } else {
                    startAndClose(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                }
            },
            TileSpec("rotate", "Auto rotate", Glyphs.ROTATE, {
                Settings.System.getInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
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
