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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.util.Date
import kotlin.math.hypot

/**
 * The BetterUi quick panel, laid out 1:1 on One UI 9's (CONTROL_PANEL capture, measured in dp),
 * pulled down from the top-right part of the status bar.
 *
 * Open animations (Settings > Quick panel > Animation):
 * - ColorOS (default): the panel follows the finger. As it comes down, the backdrop blurs and dims
 *   in step, and the rows drop in from above one after another, top row first, growing from 88%
 *   to full size. Let go and it springs open (or back closed), overshooting a little.
 * - One UI: everything fades and settles in together with the blur, no stagger.
 * - Pour: the older BetterUi "liquid from the corner" effect.
 *
 * Rootless limits: Wi-Fi, mobile data, Bluetooth, airplane mode and location can only open the
 * system panel or page. Torch, Do not disturb, auto-rotate, brightness and volume work directly
 * (the last three need the matching permission, which the app asks for).
 */
class ControlPanel(
    private val service: AccessibilityService,
    private val media: MediaWatcher,
    /** The quick panel (top right) or the notification shade (top left). */
    private val kind: Kind = Kind.QUICK,
) {
    enum class Kind { QUICK, NOTIFICATIONS }


    private val ctx: Context = service
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val dp = ctx.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val prefs = Prefs.get(ctx)

    private var root: PanelRoot? = null
    private var content: LinearLayout? = null
    private var mediaSlot: FrameLayout? = null
    private var notificationSlot: LinearLayout? = null
    private var closing = false

    // ---- open progress (0 closed, 1 open, a little over 1 while it overshoots) ---------------

    private val holder = FloatValueHolder(0f)
    private var anim: SpringAnimation? = null
    private var progress = 0f
    private var dragging = false
    private var lastBlur = -1
    private var lastDim = -1f

    private val style get() = prefs.getString(Prefs.PANEL_ANIM, Prefs.ANIM_COLOROS) ?: Prefs.ANIM_COLOROS
    private val maxBlurPx get() = (prefs.getInt(Prefs.PANEL_BLUR, 50) / 100f * 96f * dp).toInt()
    private val maxDim get() = prefs.getInt(Prefs.PANEL_DIM, 40) / 100f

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

    /** Opens without a finger (quick action, or "follow the finger" off). */
    fun show() {
        if (root != null && !closing) return
        // Reopened mid-close: stop the closing animation, or its end would remove the panel.
        content?.animate()?.cancel()
        anim?.cancel()
        attach()
        if (style == Prefs.ANIM_POUR) {
            content?.let { c -> c.alpha = 0f; c.post { pourIn(c) } }
            setBackdrop(1f)
        } else {
            animateTo(1f)
        }
    }

    /** A finger started pulling down from the trigger strip. */
    fun beginDrag() {
        if (style == Prefs.ANIM_POUR) {
            show()
            return
        }
        attach()
        dragging = true
        anim?.cancel()
    }

    /** [dy] is how far the finger has travelled since it went down, in px. */
    fun dragTo(dy: Float) {
        if (!dragging) return
        val travel = ctx.resources.displayMetrics.heightPixels * TRAVEL
        var p = (dy / travel).coerceAtLeast(0f)
        if (p > 1f) p = 1f + (p - 1f) * 0.22f // rubber band past fully open
        setProgress(p)
    }

    fun endDrag(velocityY: Float, cancelled: Boolean) {
        if (!dragging) return
        dragging = false
        // A light pull is enough, like the system shade: only a clear flick back up cancels.
        val open = !cancelled && (progress > 0.08f || velocityY > 250 * dp) && velocityY > -400 * dp
        animateTo(if (open) 1f else 0f, velocityY / (ctx.resources.displayMetrics.heightPixels * TRAVEL))
    }

    fun hide() {
        val r = root ?: return
        if (closing) return
        closing = true
        if (style == Prefs.ANIM_POUR) {
            val c = content ?: return removeNow(r)
            c.animate().cancel()
            c.pivotX = c.width.toFloat()
            c.pivotY = 0f
            c.animate()
                .scaleX(0.35f).scaleY(0.35f).alpha(0f)
                .translationX(24 * dp).translationY(-24 * dp)
                .setDuration((190 / Prefs.speed(prefs, Prefs.PANEL_SPEED)).toLong())
                .setInterpolator(android.view.animation.AccelerateInterpolator(1.6f))
                .withEndAction { removeNow(r) }
                .start()
            return
        }
        animateTo(0f)
    }

    fun hideNow() {
        root?.let { removeNow(it) }
    }

    private fun attach() {
        closing = false
        if (root != null) return
        PanelStyle.apply(prefs)
        val r = PanelRoot(ctx) { hide() }
        val c = if (kind == Kind.NOTIFICATIONS) buildShade() else buildContent()
        // Scrolls inside the panel, so a drag never falls through to the system shade.
        val sc = android.widget.ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipChildren = false
            clipToPadding = false
            addView(c)
        }
        // See-through glass: the screen as it was just before opening, frosted, behind everything.
        val back = android.widget.ImageView(ctx).apply {
            scaleType = android.widget.ImageView.ScaleType.FIT_XY
            alpha = 0f
        }
        r.addView(back, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        glassBack = back
        if (backdropMode() == Prefs.BACKDROP_GLASS) {
            PanelGlass.capture {
                val snap = PanelGlass.snapshot ?: return@capture
                back.setImageBitmap(snap)
                if (Build.VERSION.SDK_INT >= 31) {
                    val blur = (14f * dp * PanelStyle.blur).coerceAtLeast(0.5f)
                    back.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.CLAMP))
                }
                lastBlur = -1
                setBackdrop(progress)
                PanelGlass.invalidateAll()
            }
        }
        sc.setOnScrollChangeListener { _, _, _, _, _ -> PanelGlass.invalidateAll() }
        r.addView(sc, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        r.content = sc
        if (kind == Kind.NOTIFICATIONS) {
            // One UI's "Notification settings" pill, bottom left.
            val pill = text(16f, 700).apply {
                text = "Notification settings"
                gravity = Gravity.CENTER
                setPadding(px(22f), 0, px(22f), 0)
                background = glass(ctx, 24f)
                setOnClickListener { startAndClose(Intent("android.settings.NOTIFICATION_SETTINGS")) }
            }
            val nav = wm.currentWindowMetrics.windowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom
            r.addView(row(pill, 1f), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(46f), Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = px(16f)
                bottomMargin = nav + px(22f)
            })
        }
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
            dimAmount = 0f
            // Frosted backdrop where the phone supports cross-window blur (Galaxy phones do).
            if (Build.VERSION.SDK_INT >= 31) {
                flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                blurBehindRadius = 0
            }
        }
        wm.addView(r, lp)
        root = r
        content = c
        lastBlur = -1
        lastDim = -1f
        torchId?.let { runCatching { camera.registerTorchCallback(torchCallback, handler) } }
        Hub.onNotificationsChanged(notificationsChanged)
        setProgress(0f)
    }

    private fun removeNow(r: View) {
        anim?.cancel()
        PanelGlass.clear()
        glassBack = null
        runCatching { wm.removeView(r) }
        torchId?.let { runCatching { camera.unregisterTorchCallback(torchCallback) } }
        Hub.remove(notificationsChanged)
        root = null
        content = null
        closing = false
        dragging = false
        progress = 0f
    }

    fun onMediaChanged() {
        if (root != null) bindMedia()
    }

    // ---- the open animation ------------------------------------------------------------------

    private fun animateTo(target: Float, velocity: Float = 0f) {
        anim?.cancel()
        holder.value = progress
        val speed = Prefs.speed(prefs, Prefs.PANEL_SPEED)
        val a = SpringAnimation(holder).apply {
            spring = SpringForce(target)
                .setStiffness(260f * speed * speed)
                .setDampingRatio(if (target == 0f) 1f else Prefs.damping(prefs, Prefs.PANEL_BOUNCE, 0.72f))
            setStartVelocity(velocity)
            minimumVisibleChange = 0.001f
            addUpdateListener { _, v, _ -> setProgress(v) }
            addEndListener { _, canceled, _, _ ->
                if (canceled) return@addEndListener
                if (target == 0f) root?.let { removeNow(it) } else closing = false
            }
        }
        anim = a
        a.start()
    }

    private fun setProgress(p: Float) {
        progress = p
        val c = content ?: return
        setBackdrop(p)
        PanelGlass.invalidateAll()
        val h = ctx.resources.displayMetrics.heightPixels.toFloat()
        when (style) {
            Prefs.ANIM_ONEUI -> {
                c.alpha = p.coerceIn(0f, 1f)
                val s = 0.94f + 0.06f * p
                c.pivotX = c.width / 2f
                c.pivotY = 0f
                c.scaleX = s
                c.scaleY = s
                c.translationY = (1f - p) * -24f * dp
                for (v in rows) resetRow(v)
            }
            else -> {
                // ColorOS: each row has its own window of the progress, top rows first.
                c.alpha = 1f
                c.scaleX = 1f
                c.scaleY = 1f
                c.translationY = 0f
                for (v in rows) {
                    val frac = ((v.tag as? Float) ?: 0f)
                    val start = frac * 0.38f
                    val local = ((p - start) / 0.62f).let { if (p >= 1f) 1f + (p - 1f) else it }.coerceIn(0f, 1.3f)
                    v.alpha = (local * 1.7f).coerceIn(0f, 1f)
                    val s = 0.88f + 0.12f * local
                    v.pivotX = v.width / 2f
                    v.pivotY = 0f
                    v.scaleX = s
                    v.scaleY = s
                    v.translationY = (1f - local.coerceAtMost(1f)) * -(56f * dp + frac * h * 0.12f)
                }
            }
        }
    }

    private fun resetRow(v: View) {
        v.alpha = 1f
        v.scaleX = 1f
        v.scaleY = 1f
        v.translationY = 0f
    }

    private var glassBack: android.widget.ImageView? = null

    private fun backdropMode() = prefs.getString(Prefs.PANEL_BACKDROP, Prefs.BACKDROP_GLASS) ?: Prefs.BACKDROP_GLASS

    private fun setBackdrop(p: Float) {
        val r = root ?: return
        val lp = r.layoutParams as? WindowManager.LayoutParams ?: return
        val q = p.coerceIn(0f, 1f)
        val mode = backdropMode()
        val glassReady = mode == Prefs.BACKDROP_GLASS && PanelGlass.snapshot != null
        glassBack?.let { b ->
            b.alpha = if (glassReady) q else 0f
            if (glassReady) b.setColorFilter(android.graphics.Color.argb((255 * maxDim.coerceAtLeast(0.35f)).toInt(), 0, 0, 0), android.graphics.PorterDuff.Mode.SRC_ATOP)
        }
        // Glass that isn't running yet falls back to a solid colour, the most readable.
        val solid = mode == Prefs.BACKDROP_SOLID || (mode == Prefs.BACKDROP_GLASS && !glassReady)
        if (glassReady) r.setBackgroundColor(0)
        if (solid) {
            // A solid colour behind everything: nothing from the app below shows through.
            val color = prefs.getInt(Prefs.PANEL_SOLID_COLOR, 0xFF0E0E10.toInt())
            r.setBackgroundColor(android.graphics.Color.argb((255 * q).toInt(), android.graphics.Color.red(color), android.graphics.Color.green(color), android.graphics.Color.blue(color)))
        }
        val blur = if (solid || glassReady) 0 else (maxBlurPx * q).toInt()
        val dim = if (solid || glassReady) 0f else maxDim * q
        // Only touch the window when the values really change, to keep the drag smooth.
        if (kotlin.math.abs(blur - lastBlur) < 3 && kotlin.math.abs(dim - lastDim) < 0.02f && q in 0.01f..0.99f) return
        lastBlur = blur
        lastDim = dim
        lp.dimAmount = dim
        if (Build.VERSION.SDK_INT >= 31) lp.blurBehindRadius = blur
        runCatching { wm.updateViewLayout(r, lp) }
    }

    // ---- the pour (old style) ----------------------------------------------------------------

    private fun spring(view: View, prop: DynamicAnimation.ViewProperty, to: Float, damping: Float, stiffness: Float) {
        val speed = Prefs.speed(prefs, Prefs.PANEL_SPEED)
        SpringAnimation(view, prop, to).apply {
            spring = SpringForce(to)
                .setDampingRatio(Prefs.damping(prefs, Prefs.PANEL_BOUNCE, damping))
                .setStiffness(stiffness * speed * speed)
            start()
        }
    }

    private fun pourIn(c: LinearLayout) {
        for (v in rows) resetRow(v)
        c.pivotX = c.width.toFloat()
        c.pivotY = 0f
        c.scaleX = 0.3f
        c.scaleY = 0.2f
        c.translationX = 30 * dp
        c.translationY = -30 * dp
        c.alpha = 1f
        spring(c, DynamicAnimation.SCALE_X, 1f, 0.62f, 380f)
        spring(c, DynamicAnimation.SCALE_Y, 1f, 0.48f, 320f)
        spring(c, DynamicAnimation.TRANSLATION_X, 0f, 0.7f, 420f)
        spring(c, DynamicAnimation.TRANSLATION_Y, 0f, 0.55f, 380f)
        val corner = IntArray(2)
        c.getLocationOnScreen(corner)
        val cornerX = corner[0] + c.width.toFloat()
        val cornerY = corner[1].toFloat()
        val loc = IntArray(2)
        val speed = Prefs.speed(prefs, Prefs.PANEL_SPEED)
        for (v in tiles) {
            v.getLocationOnScreen(loc)
            val dist = hypot(cornerX - (loc[0] + v.width), loc[1] - cornerY)
            v.alpha = 0f
            v.scaleX = 0.5f
            v.scaleY = 0.5f
            v.pivotX = v.width.toFloat()
            v.pivotY = 0f
            handler.postDelayed({
                v.animate().alpha(1f).setDuration(120).start()
                spring(v, DynamicAnimation.SCALE_X, 1f, 0.42f, 420f)
                spring(v, DynamicAnimation.SCALE_Y, 1f, 0.36f, 360f)
            }, ((30L + (dist / (3.2f * dp)).toLong()) / speed).toLong())
        }
    }

    // ---- content (One UI 9 quick panel, measured on the CONTROL_PANEL capture) ---------------

    /** Animated rows, each tagged with its vertical position (0 top .. 1 bottom). */
    private val rows = mutableListOf<View>()
    /** Every tile, for the pour. */
    private val tiles = mutableListOf<View>()
    private val refreshables = mutableListOf<Refreshable>()

    private fun px(v: Float) = (v * dp).toInt()

    private fun text(size: Float, weight: Int = 400, alpha: Int = 255) = TextView(ctx).apply {
        textSize = size
        setTextColor((alpha shl 24) or 0xFFFFFF)
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, weight, false)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private fun <T : View> T.tile(): T = also { tiles += it }

    /** Wraps views that animate as one row of the ColorOS drop-in. */
    private fun row(v: View, frac: Float): View = v.also {
        it.tag = frac
        rows += it
    }

    private fun buildContent(): LinearLayout {
        rows.clear()
        tiles.clear()
        refreshables.clear()
        val screenH = ctx.resources.displayMetrics.heightPixels / dp
        val status = wm.currentWindowMetrics.windowInsets.getInsets(WindowInsets.Type.statusBars()).top / dp
        val c = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            // Header row centred ~91dp from the top of the screen.
            setPadding(px(16f), px(maxOf(67f, status + 20f)), px(16f), px(16f))
            clipChildren = false
            clipToPadding = false
        }

        // Header: 10:01 Sun 29 Nov ......... edit, power, settings (17dp glyphs, 33dp apart).
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10f), 0, px(2f), 0)
        }
        header.addView(text(22f, 700).apply { text = DateFormat.getTimeFormat(ctx).format(Date()) })
        header.addView(
            text(14f, 700).apply {
                text = DateFormat.format("EEE d MMM", Date())
                setPadding(px(6f), px(4f), 0, 0)
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        val hb = px(33f)
        header.addView(GlyphButton(ctx, Glyphs.EDIT, 19f) {
            android.widget.Toast.makeText(ctx, "Long-press a tile to make it smaller or bigger", android.widget.Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(hb, px(48f)))
        header.addView(GlyphButton(ctx, Glyphs.POWER, 19f) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)
            hide()
        }, LinearLayout.LayoutParams(hb, px(48f)))
        header.addView(GlyphButton(ctx, Glyphs.SETTINGS, 19f) {
            startAndClose(Intent(Settings.ACTION_SETTINGS))
        }, LinearLayout.LayoutParams(hb, px(48f)))
        c.addView(row(header, 0f))

        val specs = tileSpecs()
        fun spec(id: String) = specs.first { it.id == id }

        val gap = px(11f)
        val pillH = px(72.5f)
        val mediaH = px(155f)
        val circle = px(65f)
        val circleGap = px(17f)
        val leftH = mediaH + 3 * pillH + 3 * gap
        val sliderH = leftH - 2 * circle - circleGap - px(16f)

        // Two columns: media + three pills | four circles + two sliders.
        val columns = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
        }
        val left = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
        }
        val ms = FrameLayout(ctx).tile()
        mediaSlot = ms
        left.addView(ms, LinearLayout.LayoutParams(-1, mediaH))
        bindMedia()
        val pillIds = listOf("devices", "dnd", "torch")
        for (id in pillIds) {
            val tile = PillTile(ctx, spec(id), bareGlyph = id == "devices").tile()
            tile.compact = prefs.getBoolean(Prefs.WIDE_TILE_PREFIX + id + "_compact", false)
            tile.setOnLongClickListener {
                tile.compact = !tile.compact
                prefs.edit().putBoolean(Prefs.WIDE_TILE_PREFIX + id + "_compact", tile.compact).apply()
                tile.jiggle()
                tile.invalidate()
                true
            }
            refreshables += tile
            left.addView(tile, LinearLayout.LayoutParams(-1, pillH).apply { topMargin = gap })
        }
        columns.addView(left, LinearLayout.LayoutParams(0, -2, 1f))

        val right = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
        }
        for ((i, rowIds) in listOf(listOf("bluetooth", "sound"), listOf("wifi", "data")).withIndex()) {
            val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (id in rowIds) {
                val cell = FrameLayout(ctx)
                val tile = CircleTile(ctx, spec(id), small = false).tile()
                refreshables += tile
                cell.addView(tile, FrameLayout.LayoutParams(circle, circle, Gravity.CENTER))
                r.addView(cell, LinearLayout.LayoutParams(0, circle, 1f))
            }
            right.addView(r, LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = circleGap })
        }
        val sliders = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val audio = ctx.getSystemService(AudioManager::class.java)
        val brightness = VerticalSlider(ctx, Glyphs.SUN, 0xFFE87034.toInt(), getter = {
            Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
        }, setter = { v ->
            if (Settings.System.canWrite(ctx)) {
                Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, (v * 254).toInt() + 1)
                true
            } else {
                openWriteSettings()
                false
            }
        }).tile()
        val volume = VerticalSlider(ctx, Glyphs.NOTE, ON_GLYPH, getter = {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            audio.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat()
        }, setter = { v ->
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v * max), 0)
            true
        }).tile()
        refreshables += brightness
        refreshables += volume
        for (s in listOf(brightness, volume)) {
            val cell = FrameLayout(ctx)
            cell.addView(s, FrameLayout.LayoutParams(px(67f), sliderH, Gravity.CENTER))
            sliders.addView(cell, LinearLayout.LayoutParams(0, sliderH, 1f))
        }
        right.addView(sliders, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16f) })
        columns.addView(right, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = px(18f) })
        c.addView(row(columns, 0.12f), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6f) })

        // The 155dp card of small toggles, with its handle bar.
        val card = FrameLayout(ctx).apply {
            background = glass(ctx, 28f)
            clipChildren = false
        }.tile()
        val grid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12.5f), px(24f), px(12.5f), 0)
        }
        val small = px(43f)
        listOf(listOf("saver", "rotate", "eye", "cast"), listOf("airplane", "location", "dark", "nfc")).forEachIndexed { i, ids ->
            val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (id in ids) {
                val cell = FrameLayout(ctx)
                val tile = CircleTile(ctx, spec(id), small = true)
                refreshables += tile
                cell.addView(tile, FrameLayout.LayoutParams(small, small, Gravity.CENTER))
                r.addView(cell, LinearLayout.LayoutParams(0, small, 1f))
            }
            grid.addView(r, LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = px(23f) })
        }
        card.addView(grid, FrameLayout.LayoutParams(-1, -1))
        card.addView(View(ctx).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 2f * dp
                setColor(0x66FFFFFF)
            }
        }, FrameLayout.LayoutParams(px(28f), px(2.5f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(7f) })
        c.addView(row(card, 0.55f), LinearLayout.LayoutParams(-1, px(155f)).apply { topMargin = px(10f) })

        // The two wide pills under the card.
        val bottom = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
        }
        listOf("screenshot", "output").forEachIndexed { i, id ->
            val tile = PillTile(ctx, spec(id)).tile()
            refreshables += tile
            bottom.addView(tile, LinearLayout.LayoutParams(0, pillH, 1f).apply { if (i > 0) leftMargin = px(14f) })
        }
        c.addView(row(bottom, 0.7f), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10f) })

        // No notifications here: like One UI, they have their own panel (the shade, top left).

        refreshTiles()
        if (screenH < 700f) c.setPadding(c.paddingLeft, px(status + 8f), c.paddingRight, c.paddingBottom)
        return c
    }

    /** The notification shade (NOTIFICATION_PANEL capture): time and date, then the cards. */
    private fun buildShade(): LinearLayout {
        rows.clear()
        tiles.clear()
        refreshables.clear()
        val status = wm.currentWindowMetrics.windowInsets.getInsets(WindowInsets.Type.statusBars()).top / dp
        val c = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16f), px(maxOf(67f, status + 20f)), px(16f), px(96f))
            clipChildren = false
            clipToPadding = false
        }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10f), 0, px(2f), 0)
            minimumHeight = px(48f)
        }
        header.addView(text(22f, 700).apply { text = DateFormat.getTimeFormat(ctx).format(Date()) })
        header.addView(text(14f, 700).apply {
            text = DateFormat.format("EEE d MMM", Date())
            setPadding(px(6f), px(4f), 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        c.addView(row(header, 0f))
        val ns = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
        }
        notificationSlot = ns
        c.addView(ns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14f) })
        bindNotifications()
        if (rows.size == 1) row(ns, 0.3f)
        return c
    }

    /** One UI's media card: play glyph top-left, output top-right, prev/play/next ~92dp down. */
    private fun bindMedia() {
        val slot = mediaSlot ?: return
        slot.removeAllViews()
        val box = FrameLayout(ctx).apply {
            background = glass(ctx, 32f)
            setOnClickListener {
                media.controller?.sessionActivity?.let { IslandAccessibilityService.sendAllowingStart(ctx, it) }
                hide()
            }
        }
        val hasMedia = media.controller != null
        val g = px(40f)
        val art = media.art
        if (hasMedia && art != null) {
            box.addView(ImageView(ctx).apply {
                setImageBitmap(art)
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, 8f * dp)
                    }
                }
            }, FrameLayout.LayoutParams(px(30f), px(30f)).apply { leftMargin = px(20f); topMargin = px(14f) })
        } else {
            box.addView(GlyphButton(ctx, Glyphs.PLAY, 20f) { media.playPause() }, FrameLayout.LayoutParams(g, g).apply { leftMargin = px(15f); topMargin = px(8f) })
        }
        box.addView(GlyphButton(ctx, Glyphs.CAST, 20f) {
            startAndClose(Intent("com.android.settings.panel.action.MEDIA_OUTPUT").putExtra("com.android.settings.panel.extra.PACKAGE_NAME", media.controller?.packageName ?: ""))
        }, FrameLayout.LayoutParams(g, g, Gravity.END).apply { rightMargin = px(15f); topMargin = px(8f) })
        if (hasMedia) {
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            col.addView(text(14f, 600).apply { text = media.title ?: "" })
            col.addView(text(12.5f, 400, 190).apply { text = media.artist ?: "" })
            box.addView(col, FrameLayout.LayoutParams(-1, -2).apply {
                leftMargin = px(20f); rightMargin = px(20f); topMargin = px(52f)
            })
        }
        val controls = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val b = px(37f)
        controls.addView(GlyphButton(ctx, Glyphs.PREV, 22f) { media.previous() }, LinearLayout.LayoutParams(b, b))
        controls.addView(GlyphButton(ctx, if (media.isPlaying) Glyphs.PAUSE else Glyphs.PLAY, 24f) { media.playPause() }, LinearLayout.LayoutParams(b, b))
        controls.addView(GlyphButton(ctx, Glyphs.NEXT, 22f) { media.next() }, LinearLayout.LayoutParams(b, b))
        box.addView(controls, FrameLayout.LayoutParams(-1, b).apply { topMargin = px(92f) - b / 2 + (if (hasMedia) px(14f) else 0) })
        slot.addView(box, FrameLayout.LayoutParams(-1, -1))
    }

    private fun bindNotifications() {
        val slot = notificationSlot ?: return
        slot.removeAllViews()
        rows.removeAll { it.parent == null && it !== root }
        if (MediaListenerService.instance == null) {
            slot.addView(text(13f, 400, 170).apply { text = "Allow notification access in BetterUI Core to see notifications here."; maxLines = 3 })
            return
        }
        val shade = kind == Kind.NOTIFICATIONS
        val items = MediaListenerService.currentNotifications()
            .filter { it.packageName != ctx.packageName && (shade || !it.isOngoing) }
            .filter { (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
            .filter { it.notification.extras.getCharSequence(Notification.EXTRA_TITLE) != null }
            .sortedWith(compareByDescending<android.service.notification.StatusBarNotification> { it.isOngoing }.thenByDescending { it.postTime })
            .take(if (shade) 40 else 8)
        if (items.isEmpty()) {
            if (shade) {
                // One UI: "No notifications", centred on the screen.
                val h = ctx.resources.displayMetrics.heightPixels
                slot.addView(text(17f, 700, 225).apply {
                    text = "No notifications"
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(-1, (h * 0.62f).toInt()))
            }
            return
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6f), 0, px(6f), px(6f))
        }
        head.addView(text(14f, 600).apply { text = if (shade) "" else "Notifications" }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(
            text(14f, 600, 210).apply {
                text = "Clear"
                setOnClickListener { runCatching { MediaListenerService.instance?.cancelAllNotifications() } }
            },
        )
        slot.addView(head)
        val pm = ctx.packageManager
        for ((index, sbn) in items.withIndex()) {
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
            // App name · time, like One UI's notification header.
            val app = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)) }.getOrDefault(sbn.packageName)
            val time = android.text.format.DateUtils.getRelativeTimeSpanString(sbn.postTime, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS)
            col.addView(text(12f, 500, 170).apply { text = "$app · $time" })
            col.addView(text(14.5f, 600).apply {
                text = n.extras.getCharSequence(Notification.EXTRA_TITLE)
                setPadding(0, px(3f), 0, 0)
            })
            n.extras.getCharSequence(Notification.EXTRA_TEXT)?.let { body ->
                col.addView(text(13f, 400, 200).apply { text = body; maxLines = 2 })
            }
            card.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            n.getLargeIcon()?.let { large ->
                card.addView(ImageView(ctx).apply {
                    runCatching { setImageIcon(large) }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: android.graphics.Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, 10f * dp)
                        }
                    }
                }, LinearLayout.LayoutParams(px(40f), px(40f)).apply { leftMargin = px(10f) })
            }
            if (sbn.isClearable) {
                // Swipe a card sideways to dismiss it.
                card.setOnTouchListener(SwipeToDismiss(card) { runCatching { MediaListenerService.instance?.cancelNotification(sbn.key) } })
            }
            if (shade) row(card, (0.1f + index * 0.08f).coerceAtMost(0.9f))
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
            TileSpec("devices", "Devices", Glyphs.DEVICES, { false }, subtitle = { "Device control" }) {
                // Opens SmartThings when it's installed, else the connected-devices page.
                val st = ctx.packageManager.getLaunchIntentForPackage("com.samsung.android.oneconnect")
                startAndClose(st ?: Intent("android.settings.BLUETOOTH_SETTINGS"))
            },
            TileSpec("eye", "Eye comfort", Glyphs.SUN, {
                Settings.Secure.getInt(ctx.contentResolver, "night_display_activated", 0) == 1
            }) {
                startAndClose(Intent("android.settings.NIGHT_DISPLAY_SETTINGS"))
            },
            TileSpec("screenshot", "Screenshot", Glyphs.RECORD, { false }) {
                hide()
                handler.postDelayed({ service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT) }, 450)
            },
            TileSpec("output", "Media output", Glyphs.SHARE, { false }) {
                startAndClose(
                    Intent("com.android.settings.panel.action.MEDIA_OUTPUT")
                        .putExtra("com.android.settings.panel.extra.PACKAGE_NAME", media.controller?.packageName ?: ""),
                )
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

        // Every close gesture is decided here, before any child sees the event, so a tile,
        // slider or the scrolling list can never swallow it (that left the panel stuck open).
        private var startX = 0f
        private var startY = 0f
        private var startTime = 0L
        private var atEnd = false
        private var fromBottom = false
        private var closingGesture = false
        private var onControl = false
        private var lastSwipeUp = 0L
        private val tapSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = ev.x
                    startY = ev.y
                    startTime = ev.eventTime
                    atEnd = content?.canScrollVertically(1) != true
                    fromBottom = ev.y > height * 0.82f
                    // A finger that lands on a tile, slider or notification belongs to it: the
                    // vertical brightness and volume sliders were closing the panel.
                    onControl = hitsTappable(this, ev.rawX, ev.rawY)
                    closingGesture = false
                }
                MotionEvent.ACTION_MOVE -> if (!closingGesture) {
                    val up = startY - ev.y
                    // Swipe up closes: anywhere once the list is at its end, always from the bottom.
                    if (!onControl && (atEnd || fromBottom) && up > slop && up > 2f * kotlin.math.abs(ev.x - startX)) {
                        closingGesture = true
                        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        // Two swipes up close it: the first only nudges the panel, so a scroll
                        // that overshoots doesn't throw it away.
                        if (ev.eventTime - lastSwipeUp < 1600L) {
                            lastSwipeUp = 0L
                            onClose()
                        } else {
                            lastSwipeUp = ev.eventTime
                            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                            val d = 28f * resources.displayMetrics.density
                            content?.animate()?.translationY(-d)?.setDuration(120)?.withEndAction {
                                content?.animate()?.translationY(0f)?.setDuration(380)
                                    ?.setInterpolator(android.view.animation.OvershootInterpolator(2.2f))?.start()
                            }?.start()
                        }
                        return true
                    }
                }
                MotionEvent.ACTION_UP -> if (!closingGesture) {
                    val moved = kotlin.math.hypot(ev.x - startX, ev.y - startY)
                    // A tap on empty space (nothing tappable under the finger) closes.
                    if (!onControl && moved < tapSlop && ev.eventTime - startTime < 400) {
                        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        onClose()
                        return true
                    }
                }
            }
            if (closingGesture) return true
            return super.dispatchTouchEvent(ev)
        }

        private val hitLoc = IntArray(2)

        private fun hitsTappable(v: View, rx: Float, ry: Float): Boolean {
            if (v.visibility != View.VISIBLE) return false
            v.getLocationOnScreen(hitLoc)
            if (rx < hitLoc[0] || ry < hitLoc[1] || rx > hitLoc[0] + v.width || ry > hitLoc[1] + v.height) return false
            if (v !== this && v !is android.widget.ScrollView && (v.isClickable || v.isLongClickable || v.hasOnClickListeners())) return true
            // Custom views that handle touch themselves (sliders, tiles) count as tappable.
            if (v !is ViewGroup && v !== this) return v.isEnabled && v.javaClass.name.startsWith("app.betterui")
            if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) if (hitsTappable(v.getChildAt(i), rx, ry)) return true
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean = true
    }

    /** Horizontal swipe on a notification card dismisses it. */
    private class SwipeToDismiss(private val v: View, private val onDismiss: () -> Unit) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var swiping = false

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    swiping = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    if (!swiping && kotlin.math.abs(dx) > 24 * v.resources.displayMetrics.density && kotlin.math.abs(dx) > kotlin.math.abs(e.rawY - downY)) {
                        swiping = true
                        v.parent.requestDisallowInterceptTouchEvent(true)
                    }
                    if (swiping) {
                        v.translationX = dx
                        v.alpha = 1f - (kotlin.math.abs(dx) / v.width).coerceIn(0f, 0.8f)
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (swiping) {
                    val dx = e.rawX - downX
                    if (kotlin.math.abs(dx) > v.width * 0.35f && e.actionMasked == MotionEvent.ACTION_UP) {
                        v.animate().translationX(if (dx > 0) v.width.toFloat() else -v.width.toFloat()).alpha(0f).setDuration(160)
                            .withEndAction(onDismiss).start()
                    } else {
                        v.animate().translationX(0f).alpha(1f).setDuration(200).start()
                    }
                    return true
                }
            }
            return false
        }
    }

    companion object {
        const val COLUMNS = 4
        /** Finger travel, as a share of the screen height, that opens the panel fully. */
        private const val TRAVEL = 0.3f
    }
}
