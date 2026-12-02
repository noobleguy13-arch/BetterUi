/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextUtils
import kotlin.math.abs
import kotlin.math.sin

/**
 * The pill that grows out of the camera punch: the pill-style island, and the live events
 * (notifications, calls, timers, navigation, charging) in either style.
 *
 * It starts exactly as the punch (a circle the punch's size) and its width and height spring
 * outward, so it reads as the punch itself stretching. The camera stays inside the pill, so the
 * content keeps clear of it: compact content sits left and right of the hole, expanded text sits
 * below it.
 */
class PillLayer(private val host: IslandView, private val media: MediaWatcher) {

    private sealed class Content {
        object Music : Content()
        data class Event(val e: IslandEvent) : Content()
    }

    private val dp = host.resources.displayMetrics.density

    private val w = Spring(0f, stiffness = 300f, dampingRatio = 0.62f, epsilon = 0.3f)
    private val h = Spring(0f, stiffness = 340f, dampingRatio = 0.66f, epsilon = 0.3f)
    private val fade = Spring(0f, stiffness = 260f, dampingRatio = 1f, epsilon = 0.01f)

    private var live: IslandEvent? = null
    private var musicLive = false
    private var flash: IslandEvent? = null
    private var flashUntil = 0L
    private var expanded = false
    private var shown: Content? = null
    private var clock = 0f

    // Look, set by the island from the settings.
    var fill = Color.BLACK
    var accent = Color.WHITE
    var accentFromArt = true
    var showArt = true
    var glass = false
    var refraction = 0.5f
    var flashMs = 4000L
    /** Pill style with "always show": an empty pill rests around the camera. */
    var restPill = false
        set(v) {
            if (field == v) return
            field = v
            retarget()
        }
    /** Resting pill length (px), height scale, and nudge from the camera (px). */
    var restW = 0f
    var heightScale = 1f
    var offX = 0f
    var offY = 0f

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 15f * host.resources.displayMetrics.scaledDensity
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
    }
    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13.5f * host.resources.displayMetrics.scaledDensity
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14f * host.resources.displayMetrics.scaledDensity
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
    }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val tmp = RectF()
    private val clip = Path()

    /** Tap targets from the last frame, in screen coordinates. */
    private val targets = ArrayList<Pair<RectF, () -> Unit>>()

    // ---- geometry ----------------------------------------------------------------------------

    private val pr get() = host.visualR
    private val compactH get() = (pr * 2f + 9f * dp) * heightScale
    private val restWidth get() = maxOf(restW, compactH)
    private val compactW get() = pr * 2f + 2f * maxOf(compactH + 14f * dp, 64f * dp)
    private val expandedW get() = host.width.coerceAtLeast(1) - 22f * dp
    private fun expandedH(c: Content) = when (c) {
        // Camera row, art, scrubber, times, controls (the "DynamicI design" reference).
        Content.Music -> compactH + 186f * dp
        is Content.Event -> if (c.e.actions.isNotEmpty() && c.e.kind != IslandEvent.Kind.CHARGING) 128f * dp else 86f * dp
    }

    /** True while a live event or a flash is in the pill (music not counted). */
    val hasEvent get() = flash != null || live != null

    /** Told whenever what the pill shows changes. */
    var onContentChanged: (() -> Unit)? = null

    val isVisible get() = shown != null || w.value > pr * 2f + 1f

    // ---- state -------------------------------------------------------------------------------

    fun setMusicLive(on: Boolean) {
        if (musicLive == on) return
        musicLive = on
        retarget()
    }

    fun setLive(e: IslandEvent?) {
        live = e
        retarget()
    }

    fun flash(e: IslandEvent) {
        flash = e
        flashUntil = SystemClock.uptimeMillis() + flashMs
        if (!expanded) grabPlayerGlass()
        expanded = true
        host.postDelayed({ expireFlash() }, flashMs + 30)
        retarget()
    }

    private fun expireFlash() {
        if (flash == null || SystemClock.uptimeMillis() < flashUntil) return
        flash = null
        expanded = false
        retarget()
    }

    fun collapse() {
        if (!expanded) return
        expanded = false
        flash = null
        retarget()
    }

    private fun current(): Content? = flash?.let { Content.Event(it) }
        ?: live?.let { Content.Event(it) }
        ?: if (musicLive) Content.Music else null

    fun applySprings(speed: Float, damping: (Float) -> Float) {
        w.stiffness = 300f * speed * speed
        h.stiffness = 340f * speed * speed
        w.dampingRatio = damping(0.62f)
        h.dampingRatio = damping(0.66f)
    }

    fun retarget() {
        val c = current()
        if (c != shown) {
            fade.snapTo(0f)
            val was = shown
            shown = c
            if ((was == null) != (c == null) || was is Content.Music != c is Content.Music) {
                host.post { onContentChanged?.invoke() }
            }
        }
        if (c == null) {
            expanded = false
            w.target = if (restPill) restWidth else pr * 2f
            h.target = if (restPill) compactH else pr * 2f
            fade.target = 0f
        } else {
            w.target = if (expanded) expandedW else compactW
            h.target = if (expanded) expandedH(c) else compactH
            fade.target = 1f
        }
        if (w.value == 0f) {
            w.snapTo(pr * 2f)
            h.snapTo(pr * 2f)
            w.target = if (c == null) (if (restPill) restWidth else pr * 2f) else if (expanded) expandedW else compactW
            h.target = if (c == null) (if (restPill) compactH else pr * 2f) else if (expanded) expandedH(c) else compactH
        }
        host.onTargetsChanged?.invoke()
        host.kick()
    }

    /** Advances the springs; true while anything moves. */
    fun step(dt: Float): Boolean {
        clock += dt
        val moving = w.step(dt) or h.step(dt) or fade.step(dt)
        val c = shown
        // Clocks, meters and progress keep ticking.
        return moving || (c != null && (c is Content.Music || (c as? Content.Event)?.e?.chronoBase != 0L))
    }

    fun bounds(out: RectF) {
        val ww = w.value.coerceAtLeast(0f)
        val hh = h.value.coerceAtLeast(0f)
        // Position nudge only while small: the open island stays centred under the camera.
        val small = ((compactH * 1.6f - hh) / (compactH * 0.6f)).coerceIn(0f, 1f)
        val cx = host.punchX + offX * small
        val cy = host.punchY + offY * small
        val top = if (hh <= compactH) cy - hh / 2f else cy - compactH / 2f
        out.set(cx - ww / 2f, top, cx + ww / 2f, top + hh)
    }

    fun touchRect(out: Rect) {
        if (shown == null) {
            out.setEmpty()
            return
        }
        // Cover where the pill is heading, so a tap mid-animation still lands.
        val ww = maxOf(w.value, w.target)
        val hh = maxOf(h.value, h.target)
        val top = host.punchY - compactH / 2f
        out.set((host.punchX - ww / 2f).toInt(), top.toInt().coerceAtLeast(0), (host.punchX + ww / 2f).toInt(), (top + hh).toInt())
    }

    /** Handles a tap; false when it wasn't on the pill. */
    fun tap(x: Float, y: Float): Boolean {
        val c = shown ?: return false
        bounds(rect)
        if (!rect.contains(x, y)) {
            if (expanded) {
                collapse()
                return true
            }
            return false
        }
        if (expanded) {
            if (c == Content.Music && seekRect.contains(x, y) && media.duration() > 0L) {
                media.seekTo((x - seekBar.left) / seekBar.width())
                host.kick()
                return true
            }
            for ((r, action) in targets) {
                if (r.contains(x, y)) {
                    action()
                    return true
                }
            }
            when (c) {
                Content.Music -> collapse()
                is Content.Event -> {
                    c.e.contentIntent?.let { IslandAccessibilityService.sendAllowingStart(host.context, it) }
                    collapse()
                }
            }
        } else {
            expanded = true
            flash = null
            grabPlayerGlass()
            retarget()
        }
        return true
    }

    fun longPress(x: Float, y: Float): Boolean {
        val c = shown ?: return false
        bounds(rect)
        if (!rect.contains(x, y)) return false
        when (c) {
            Content.Music -> media.controller?.sessionActivity?.let { IslandAccessibilityService.sendAllowingStart(host.context, it) }
            is Content.Event -> c.e.contentIntent?.let { IslandAccessibilityService.sendAllowingStart(host.context, it) }
        }
        collapse()
        return true
    }

    // ---- drawing -----------------------------------------------------------------------------

    fun draw(canvas: Canvas) {
        if (w.value <= pr * 2f + 0.5f && shown == null) {
            setLive(false)
            return
        }
        bounds(rect)
        val radius = minOf(rect.height() / 2f, 34f * dp)
        // Expanded, the island is live liquid glass (when screen capture runs): the screen
        // behind bends in at the rim and the camera area stays black. Compact, it stays pure
        // black, part of the camera.
        val c0 = shown
        val open = if (c0 != null) ((h.value - compactH) / (expandedH(c0) - compactH).coerceAtLeast(1f)).coerceIn(0f, 1f) else 0f
        if (open <= 0f && !expanded && !PanelStyle.islandGlassCompact) dropPlayerGlass()
        // The same liquid glass as the control panel (PanelGlass body + GlassShader rim, with
        // the panel's Glass style), over one frame of the screen taken as the island opens.
        // The open island always; the small pill too when chosen.
        val glassAmt = if (PanelStyle.islandGlassCompact) 1f else open
        val wantGlass = glassAmt > 0f && PanelStyle.islandGlass && CaptureHub.running
        if (wantGlass && playerSnap == null && playerWaiting == null) grabPlayerGlass()
        var glassDrawn = false
        if (!wantGlass) setLive(false)
        if (wantGlass) {
            canvas.saveLayerAlpha(rect, (255 * glassAmt).toInt())
            // Live: the rim (and the whole small pill) bends in the screen around the island,
            // fresh every capture frame; only the open island's middle uses the frame taken as
            // it opened. Nothing is sampled where our own island is in the capture, so it never
            // shows a copy of itself.
            glassDrawn = liveGlassShader.draw(
                canvas, host, rect, radius, CaptureHub.frame, playerSnap, host.punchX, host.punchY, pr,
                PanelStyle.refract * 0.5f, PanelStyle.glassDim,
                fullRim = 1f - open, stillSelf = snapSelf, stillSelfRadius = snapSelf.height() / 2f,
            )
            setLive(glassDrawn)
            if (!glassDrawn) {
                glassDrawn = PanelGlass.drawBody(canvas, host, rect, radius, PanelStyle.refract * 0.5f, PanelStyle.glassDim, from = playerSnap)
            }
            if (glassDrawn) {
                // Black over the camera: a hard core that fades out into the glass sideways.
                val core = pr + 9f * dp
                val reach = core + (if (PanelStyle.islandGlassCompact) 46f else 30f) * dp * (1f - 0.3f * open)
                camPaint.shader = android.graphics.RadialGradient(
                    host.punchX, host.punchY, reach,
                    intArrayOf(Color.BLACK, Color.BLACK, Color.TRANSPARENT),
                    floatArrayOf(0f, core / reach, 1f), android.graphics.Shader.TileMode.CLAMP,
                )
                canvas.drawRoundRect(rect, radius, radius, camPaint)
            }
            canvas.restore()
        }
        bg.color = if (glassDrawn) alphaOf(fill, 1f - glassAmt) else fill
        canvas.drawRoundRect(rect, radius, radius, bg)
        val rimAmt = if (glassDrawn) glassAmt else open
        if (rimAmt > 0f) {
            canvas.saveLayerAlpha(rect, (255 * rimAmt).toInt())
            if (!glassShader.draw(canvas, rect, radius, dp, PanelStyle.rim, PanelStyle.reflect, PanelStyle.shadow, PanelStyle.refract)) {
                rim.strokeWidth = 1f * dp
                rim.color = 0x33FFFFFF
                tmp.set(rect.left + 0.5f * dp, rect.top + 0.5f * dp, rect.right - 0.5f * dp, rect.bottom - 0.5f * dp)
                canvas.drawRoundRect(tmp, radius, radius, rim)
            }
            canvas.restore()
        }
        // Pure OLED black around the camera, on top of the glass and its rim at full strength, so
        // the real camera hole disappears into it (user screenshot 2026-12-02).
        if (glassDrawn) {
            camPaint.shader = null
            camPaint.color = Color.BLACK
            canvas.save()
            clip.reset()
            clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
            canvas.clipPath(clip)
            // Solid over the camera itself, then a long soft fade into the glass, so it reads as
            // the camera's dark housing rather than a cut-out disc.
            val solid = pr + 3f * dp
            val reach = pr + 30f * dp
            camPaint.shader = android.graphics.RadialGradient(
                host.punchX, host.punchY, reach,
                intArrayOf(Color.BLACK, Color.BLACK, Color.argb(150, 0, 0, 0), Color.argb(40, 0, 0, 0), Color.TRANSPARENT),
                floatArrayOf(0f, solid / reach, (solid / reach + 1f) / 2f - 0.1f, 0.8f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(host.punchX, host.punchY, reach, camPaint)
            camPaint.shader = null
            canvas.restore()
        }

        targets.clear()
        val c = shown ?: return
        // Content fades in once the pill is close to its size, so it never spills.
        val grown = ((w.value - pr * 2f) / (w.target - pr * 2f).coerceAtLeast(1f)).coerceIn(0f, 1f)
        val alpha = (fade.value * grown * grown).coerceIn(0f, 1f)
        if (alpha < 0.02f) return
        canvas.save()
        clip.reset()
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.clipPath(clip)
        val compact = h.value < compactH * 1.4f
        when (c) {
            Content.Music -> if (compact) drawMusicCompact(canvas, alpha) else drawMusicExpanded(canvas, alpha)
            is Content.Event -> if (compact) drawEventCompact(canvas, c.e, alpha) else drawEventExpanded(canvas, c.e, alpha)
        }
        canvas.restore()
    }

    private val glassShader = GlassShader()
    private val camPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // ---- live glass ---------------------------------------------------------------------------
    private val liveGlassShader = LiveGlass()

    /** True while the island draws live glass, so each new capture frame redraws it. */
    var liveGlass = false
        private set

    private fun setLive(on: Boolean) {
        if (on == liveGlass) return
        liveGlass = on
        CaptureHub.want(this, on)
    }

    fun releaseCapture() {
        setLive(false)
        dropPlayerGlass()
    }

    // The screen as the island opened (the glass's middle). The capture records our own window,
    // so the middle can't be live; see LiveGlass.
    private var playerSnap: Bitmap? = null
    /** Where the island itself was when [playerSnap] was taken (it is in that frame). */
    private val snapSelf = RectF()
    private var playerWaiting: (() -> Unit)? = null

    private fun markSelf() {
        bounds(tmpSelf)
        if (snapSelf.isEmpty) snapSelf.set(tmpSelf) else snapSelf.union(tmpSelf)
        // The side punches (art, visualizer) sit around the camera too.
        val half = host.visualR * 4f + 18f * dp
        snapSelf.union(host.punchX - half, host.punchY - host.visualR * 1.8f, host.punchX + half, host.punchY + host.visualR * 1.8f)
    }
    private val tmpSelf = RectF()
    private val snapOwner = Any()

    private fun grabPlayerGlass() {
        dropPlayerGlass()
        if (!CaptureHub.running || !PanelStyle.islandGlass) return
        // Use the newest frame at once; on a still screen no new one comes until something moves.
        snapSelf.setEmpty()
        markSelf()
        CaptureHub.frame?.let { f ->
            playerSnap = runCatching { f.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()?.let { PanelGlass.soften(it) }
            if (playerSnap != null) {
                host.invalidate()
                return
            }
        }
        val l = object : () -> Unit {
            override fun invoke() {
                CaptureHub.removeListener(this)
                CaptureHub.want(snapOwner, false)
                if (playerWaiting !== this) return
                playerWaiting = null
                val f = CaptureHub.frame ?: return
                markSelf()
                playerSnap = runCatching { f.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()?.let { PanelGlass.soften(it) }
                host.invalidate()
            }
        }
        playerWaiting = l
        CaptureHub.addListener(l)
        CaptureHub.want(snapOwner, true)
    }

    /**
     * Frosts the picture behind the open island: shrunk down and drawn back up with smooth
     * filtering, which blurs it the way the reference player is blurred. Stronger with Blur.
     */
    private fun frost(b: Bitmap): Bitmap {
        val k = 1f + 15f * PanelStyle.islandBlur.coerceIn(0f, 1f)
        if (k < 1.5f) return b
        val small = Bitmap.createScaledBitmap(b, (b.width / k).toInt().coerceAtLeast(1), (b.height / k).toInt().coerceAtLeast(1), true)
        // Twice through a half-size step smooths the blocky look of one big shrink.
        val mid = Bitmap.createScaledBitmap(small, (small.width / 2).coerceAtLeast(1), (small.height / 2).coerceAtLeast(1), true)
        val back = Bitmap.createScaledBitmap(mid, small.width, small.height, true)
        if (small !== b) small.recycle()
        if (mid !== back) mid.recycle()
        b.recycle()
        return back
    }

    private fun dropPlayerGlass() {
        playerWaiting?.let { CaptureHub.removeListener(it) }
        if (playerWaiting != null) CaptureHub.want(snapOwner, false)
        playerWaiting = null
        playerSnap = null
    }

    private fun accentFor(art: Bitmap?): Int = if (accentFromArt && art != null) ArtColor.of(art) else accent

    private fun alphaOf(color: Int, a: Float) = Color.argb((Color.alpha(color) * a).toInt(), Color.red(color), Color.green(color), Color.blue(color))

    private fun circleBitmap(canvas: Canvas, b: Bitmap, cx: Float, cy: Float, r: Float, alpha: Float) {
        clip.reset()
        clip.addCircle(cx, cy, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        bmp.alpha = (255 * alpha).toInt()
        tmp.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawBitmap(b, null, tmp, bmp)
        canvas.restore()
    }

    private fun roundBitmap(canvas: Canvas, b: Bitmap, r: RectF, corner: Float, alpha: Float) {
        clip.reset()
        clip.addRoundRect(r, corner, corner, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        bmp.alpha = (255 * alpha).toInt()
        canvas.drawBitmap(b, null, r, bmp)
        canvas.restore()
    }

    private fun bars(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int, playing: Boolean) {
        paint.color = color
        val barW = size * 0.16f
        for (i in 0..3) {
            val hh = if (playing) size * (0.3f + 0.6f * abs(sin(clock * (4.5f + i * 1.6f) + i * 1.1f))) else size * 0.2f
            val x = cx + (i - 1.5f) * barW * 1.8f
            tmp.set(x - barW / 2f, cy - hh / 2f, x + barW / 2f, cy + hh / 2f)
            canvas.drawRoundRect(tmp, barW / 2f, barW / 2f, paint)
        }
    }

    private fun drawMusicCompact(canvas: Canvas, a: Float) {
        val cy = host.punchY
        val ir = (compactH - 10f * dp) / 2f
        val art = media.art
        val lx = rect.left + 5f * dp + ir
        tmp.set(lx - ir, cy - ir, lx + ir, cy + ir)
        // Small rounded-square cover at the left, the waveform at the right.
        if (art != null && showArt) {
            roundBitmap(canvas, art, RectF(tmp), ir * 0.45f, a)
        } else {
            paint.color = alphaOf(0x33FFFFFF, a)
            canvas.drawRoundRect(tmp, ir * 0.45f, ir * 0.45f, paint)
            paint.color = alphaOf(Color.WHITE, a)
            Glyphs.draw(canvas, Glyphs.PLAY, lx, cy, ir * 1.1f, paint)
        }
        bars(canvas, rect.right - 7f * dp - ir, cy, ir * 1.7f, alphaOf(accentFor(art), a), media.isPlaying)
    }

    private val seekRect = RectF()
    private val seekBar = RectF()
    private val time = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * host.resources.displayMetrics.scaledDensity
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        fontFeatureSettings = "tnum"
    }
    private val songTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 17f * host.resources.displayMetrics.scaledDensity
        typeface = Typeface.create(Typeface.DEFAULT, 700, false)
    }
    private val songArtist = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 15f * host.resources.displayMetrics.scaledDensity
    }

    private fun clockText(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    /**
     * The expanded player, after the "DynamicI design" reference: cover top-left, title and
     * artist beside it with the waveform at the right, a full-width scrubber with elapsed and
     * remaining time under it, then output, rewind, play/pause, forward and like.
     */
    private fun drawMusicExpanded(canvas: Canvas, a: Float) {
        val pad = 20f * dp
        val art = media.art
        val artSize = 66f * dp
        val top = host.punchY + compactH / 2f + 6f * dp
        tmp.set(rect.left + pad, top, rect.left + pad + artSize, top + artSize)
        if (art != null && showArt) {
            roundBitmap(canvas, art, RectF(tmp), 14f * dp, a)
        } else {
            paint.color = alphaOf(0x26FFFFFF, a)
            canvas.drawRoundRect(tmp, 14f * dp, 14f * dp, paint)
            paint.color = alphaOf(0x99FFFFFF.toInt(), a)
            Glyphs.draw(canvas, Glyphs.PLAY, tmp.centerX(), tmp.centerY(), 28f * dp, paint)
        }
        val tx = rect.left + pad + artSize + 14f * dp
        val avail = rect.right - pad - 40f * dp - tx
        val mid = top + artSize / 2f
        songTitle.color = alphaOf(Color.WHITE, a)
        songArtist.color = alphaOf(0x99FFFFFF.toInt(), a)
        canvas.drawText(ellipsize(media.title ?: "Not playing", songTitle, avail), tx, mid - 4f * dp, songTitle)
        canvas.drawText(ellipsize(media.artist ?: "", songArtist, avail), tx, mid + 18f * dp, songArtist)
        bars(canvas, rect.right - pad - 12f * dp, mid, 24f * dp, alphaOf(accentFor(art), a), media.isPlaying)

        // Scrubber, full width, with elapsed time at the left and time left at the right.
        val py = top + artSize + 24f * dp
        val progress = media.progress()
        seekBar.set(rect.left + pad, py - 2.5f * dp, rect.right - pad, py + 2.5f * dp)
        seekRect.set(seekBar.left, py - 16f * dp, seekBar.right, py + 16f * dp)
        paint.color = alphaOf(0x40FFFFFF, a)
        canvas.drawRoundRect(seekBar, 2.5f * dp, 2.5f * dp, paint)
        if (progress >= 0f) {
            paint.color = alphaOf(0xE6FFFFFF.toInt(), a)
            tmp.set(seekBar)
            tmp.right = tmp.left + seekBar.width() * progress
            canvas.drawRoundRect(tmp, 2.5f * dp, 2.5f * dp, paint)
        }
        val pos = media.position()
        val dur = media.duration()
        if (pos >= 0L && dur > 0L) {
            time.color = alphaOf(0x99FFFFFF.toInt(), a)
            val ty = py + 20f * dp
            canvas.drawText(clockText(pos), seekBar.left, ty, time)
            val left = "-" + clockText(dur - pos)
            canvas.drawText(left, seekBar.right - time.measureText(left), ty, time)
        }

        // Controls: output (mute), rewind, play/pause, forward, like.
        val cy = rect.bottom - 34f * dp
        val slot = (rect.width() - 2 * pad) / 5f
        fun x(i: Int) = rect.left + pad + slot * (i + 0.5f)
        val t = minOf(slot / 2f, 28f * dp)
        val audio = host.context.getSystemService(android.media.AudioManager::class.java)
        val muted = runCatching { audio.isStreamMute(android.media.AudioManager.STREAM_MUSIC) }.getOrDefault(false)
        paint.color = alphaOf(0xB3FFFFFF.toInt(), a)
        Glyphs.draw(canvas, if (muted) Glyphs.VOLUME_OFF else Glyphs.VOLUME_UP, x(0), cy, 22f * dp, paint)
        paint.color = alphaOf(Color.WHITE, a)
        Glyphs.draw(canvas, Glyphs.REWIND, x(1), cy, 34f * dp, paint)
        Glyphs.draw(canvas, if (media.isPlaying) Glyphs.PAUSE else Glyphs.PLAY, x(2), cy, 42f * dp, paint)
        Glyphs.draw(canvas, Glyphs.FORWARD, x(3), cy, 34f * dp, paint)
        val liked = media.liked()
        paint.color = alphaOf(if (liked == null) 0x59FFFFFF else 0xB3FFFFFF.toInt(), a)
        Glyphs.draw(canvas, if (liked == true) Glyphs.HEART else Glyphs.HEART_OUTLINE, x(4), cy, 22f * dp, paint)
        targets += RectF(x(0) - t, cy - t, x(0) + t, cy + t) to {
            runCatching { audio.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_TOGGLE_MUTE, 0) }
            host.kick()
        }
        targets += RectF(x(1) - t, cy - t, x(1) + t, cy + t) to { media.previous(); Unit }
        targets += RectF(x(2) - t, cy - t, x(2) + t, cy + t) to { media.playPause() }
        targets += RectF(x(3) - t, cy - t, x(3) + t, cy + t) to { media.next(); Unit }
        if (liked != null) targets += RectF(x(4) - t, cy - t, x(4) + t, cy + t) to {
            media.toggleLike()
            host.kick()
        }
    }

    private fun glyphFor(e: IslandEvent) = e.glyph ?: when (e.kind) {
        IslandEvent.Kind.CALL -> Glyphs.PHONE
        IslandEvent.Kind.TIMER -> Glyphs.TIMER
        IslandEvent.Kind.NAVIGATION -> Glyphs.NAV
        IslandEvent.Kind.CHARGING -> Glyphs.BOLT
        IslandEvent.Kind.NOTIFICATION -> Glyphs.BELL
        IslandEvent.Kind.PROGRESS -> Glyphs.DOWNLOAD
        IslandEvent.Kind.SYSTEM -> Glyphs.BELL
    }

    private fun drawEventIcon(canvas: Canvas, e: IslandEvent, cx: Float, cy: Float, r: Float, a: Float) {
        val icon = e.icon
        if (icon != null && e.kind == IslandEvent.Kind.NOTIFICATION) {
            circleBitmap(canvas, icon, cx, cy, r, a)
            return
        }
        paint.color = alphaOf(e.tint, a * 0.22f)
        canvas.drawCircle(cx, cy, r, paint)
        paint.color = alphaOf(e.tint, a)
        Glyphs.draw(canvas, glyphFor(e), cx, cy, r * 1.15f, paint)
        if (e.off) {
            // "Turned off": a slash across the icon, with a dark gap so it reads.
            val k = r * 0.62f
            slash.strokeWidth = 4.2f * dp
            slash.color = alphaOf(Color.BLACK, a)
            canvas.drawLine(cx - k, cy - k, cx + k, cy + k, slash)
            slash.strokeWidth = 1.8f * dp
            slash.color = alphaOf(e.tint, a)
            canvas.drawLine(cx - k, cy - k, cx + k, cy + k, slash)
        }
    }
    private val slash = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    private fun trailing(e: IslandEvent): String? = LiveEvents.clock(e) ?: e.shortText?.toString()

    private fun drawEventCompact(canvas: Canvas, e: IslandEvent, a: Float) {
        val cy = host.punchY
        val ir = (compactH - 10f * dp) / 2f
        drawEventIcon(canvas, e, rect.left + 5f * dp + ir, cy, ir, a)
        val t = trailing(e)
        if (t != null) {
            small.color = alphaOf(e.tint, a)
            val room = rect.right - host.punchX - pr - 14f * dp
            val text = ellipsize(t, small, room)
            canvas.drawText(text, rect.right - 10f * dp - small.measureText(text), cy - (small.ascent() + small.descent()) / 2f, small)
        } else if (e.progress >= 0f) {
            ring(canvas, rect.right - 5f * dp - ir, cy, ir * 0.8f, e.progress, e.tint, a)
        } else {
            paint.color = alphaOf(e.tint, a)
            canvas.drawCircle(rect.right - 5f * dp - ir, cy, 4f * dp, paint)
        }
    }

    private fun ring(canvas: Canvas, cx: Float, cy: Float, r: Float, p: Float, color: Int, a: Float) {
        rim.shader = null
        rim.strokeWidth = 3f * dp
        rim.strokeCap = Paint.Cap.ROUND
        rim.color = alphaOf(color, a * 0.25f)
        canvas.drawCircle(cx, cy, r, rim)
        rim.color = alphaOf(color, a)
        tmp.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(tmp, -90f, 360f * p, false, rim)
        rim.strokeCap = Paint.Cap.BUTT
    }

    private fun drawEventExpanded(canvas: Canvas, e: IslandEvent, a: Float) {
        val pad = 16f * dp
        val ir = 22f * dp
        val textTop = host.punchY + compactH / 2f
        val iconCy = if (e.actions.isEmpty()) rect.centerY() + 4f * dp else textTop + 18f * dp
        drawEventIcon(canvas, e, rect.left + pad + ir, iconCy, ir, a)
        val tx = rect.left + pad + ir * 2f + 12f * dp
        val t = trailing(e)
        val trailingW = if (t != null) small.measureText(t) + 12f * dp else 0f
        val avail = rect.right - pad - tx - trailingW
        title.color = alphaOf(Color.WHITE, a)
        body.color = alphaOf(0xB3FFFFFF.toInt(), a)
        canvas.drawText(ellipsize(e.title.toString(), title, avail), tx, iconCy - 3f * dp, title)
        e.text?.let { canvas.drawText(ellipsize(it.toString(), body, avail), tx, iconCy + 16f * dp, body) }
        if (t != null) {
            small.color = alphaOf(e.tint, a)
            canvas.drawText(t, rect.right - pad - small.measureText(t), iconCy + 4f * dp, small)
        }
        if (e.kind == IslandEvent.Kind.CHARGING && e.progress >= 0f) {
            ring(canvas, rect.right - pad - 16f * dp, iconCy, 13f * dp, e.progress, e.tint, a)
        }
        // Actions: Answer / Decline, Mark as read, ...
        if (e.actions.isNotEmpty() && e.kind != IslandEvent.Kind.CHARGING) {
            val n = e.actions.size
            val bh = 40f * dp
            val by = rect.bottom - pad - bh
            val gap = 10f * dp
            val bw = (rect.width() - 2 * pad - gap * (n - 1)) / n
            e.actions.forEachIndexed { i, act ->
                val left = rect.left + pad + i * (bw + gap)
                val r = RectF(left, by, left + bw, by + bh)
                val label = act.title?.toString().orEmpty()
                paint.color = alphaOf(actionColor(label), a)
                canvas.drawRoundRect(r, bh / 2f, bh / 2f, paint)
                small.color = alphaOf(Color.WHITE, a)
                val text = ellipsize(label, small, bw - 16f * dp)
                canvas.drawText(text, r.centerX() - small.measureText(text) / 2f, r.centerY() - (small.ascent() + small.descent()) / 2f, small)
                targets += r to {
                    runCatching { act.actionIntent.send() }
                    collapse()
                }
            }
        }
    }

    private fun actionColor(label: String): Int {
        val l = label.lowercase()
        return when {
            listOf("decline", "reject", "hang", "end", "dismiss", "stop").any { it in l } -> 0xFFFF3B30.toInt()
            listOf("answer", "accept").any { it in l } -> 0xFF34C759.toInt()
            else -> 0x33FFFFFF
        }
    }

    private fun ellipsize(text: String, p: Paint, avail: Float): String =
        if (avail <= 0f) "" else TextUtils.ellipsize(text, android.text.TextPaint(p), avail, TextUtils.TruncateAt.END).toString()
}

/** A vivid colour picked from album art, cached per bitmap. */
object ArtColor {
    private var last: Bitmap? = null
    private var lastColor = Color.WHITE

    fun of(b: Bitmap): Int {
        if (b === last) return lastColor
        val s = runCatching { Bitmap.createScaledBitmap(b, 16, 16, true) }.getOrNull() ?: return Color.WHITE
        var best = Color.WHITE
        var bestScore = -1f
        val hsv = FloatArray(3)
        for (y in 0 until 16) for (x in 0 until 16) {
            val c = s.getPixel(x, y)
            Color.colorToHSV(c, hsv)
            val score = hsv[1] * (0.3f + hsv[2])
            if (score > bestScore && hsv[2] > 0.35f) {
                bestScore = score
                best = c
            }
        }
        Color.colorToHSV(best, hsv)
        hsv[2] = maxOf(hsv[2], 0.85f)
        hsv[1] = minOf(hsv[1], 0.75f)
        last = b
        lastColor = if (bestScore < 0.12f) Color.WHITE else Color.HSVToColor(hsv)
        return lastColor
    }
}
