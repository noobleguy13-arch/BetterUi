/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextUtils
import kotlin.math.abs
import kotlin.math.sin

/**
 * The pill that grows out of the camera punch: the Apple-style island, and the live events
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
    private val compactH get() = pr * 2f + 9f * dp
    private val compactW get() = pr * 2f + 2f * maxOf(compactH + 14f * dp, 64f * dp)
    private val expandedW get() = host.width.coerceAtLeast(1) - 22f * dp
    private fun expandedH(c: Content) = when (c) {
        Content.Music -> 176f * dp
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
            w.target = pr * 2f
            h.target = pr * 2f
            fade.target = 0f
        } else {
            w.target = if (expanded) expandedW else compactW
            h.target = if (expanded) expandedH(c) else compactH
            fade.target = 1f
        }
        if (w.value == 0f) {
            w.snapTo(pr * 2f)
            h.snapTo(pr * 2f)
            w.target = if (c == null) pr * 2f else if (expanded) expandedW else compactW
            h.target = if (c == null) pr * 2f else if (expanded) expandedH(c) else compactH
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
        val top = if (hh <= compactH) host.punchY - hh / 2f else host.punchY - compactH / 2f
        out.set(host.punchX - ww / 2f, top, host.punchX + ww / 2f, top + hh)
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
            if (liveGlass) {
                liveGlass = false
                CaptureHub.wanted = false
            }
            return
        }
        bounds(rect)
        val radius = minOf(rect.height() / 2f, 34f * dp)
        // Glass: a smoked, slightly see-through body (85%) so the pill reads as a lens, not a hole.
        bg.color = if (glass) alphaOf(fill, 0.85f) else fill
        canvas.drawRoundRect(rect, radius, radius, bg)
        if (glass) drawGlass(canvas, rect, radius)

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
    private val refractShader = RefractShader()
    private val screenLoc = IntArray(2)
    /** See-through glass (screen capture) chosen in settings. Falls back to smoked when not running. */
    var captureGlass = false
    /** True while the pill is drawing see-through glass, so new capture frames redraw it. */
    var liveGlass = false
        private set
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawGlass(canvas: Canvas, r: RectF, radius: Float) {
        // See-through: the screen around the pill bends into its edge (GlassLayer refraction).
        val frame = CaptureHub.frame
        val live = captureGlass && CaptureHub.running
        if (live != liveGlass) {
            liveGlass = live
            CaptureHub.wanted = live
        }
        if (live && frame != null && CaptureHub.screenWidth == host.context.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds.width()) {
            host.getLocationOnScreen(screenLoc)
            refractShader.draw(canvas, r, radius, dp, frame, screenLoc[0].toFloat(), screenLoc[1].toFloat(), refraction)
        }
        // Inner sheen: light pooling under the top of the lens.
        sheen.shader = LinearGradient(
            0f, r.top, 0f, r.top + minOf(r.height(), 60f * dp),
            Color.argb((255 * (0.05f + 0.10f * refraction)).toInt(), 255, 255, 255), Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(r, radius, radius, sheen)
        sheen.shader = null
        // GlassLayer's rim, reflection band and shade, on the GPU.
        if (glassShader.draw(canvas, r, radius, dp, 1.2f + 1.2f * refraction, 0.6f + refraction)) return
        // A lit rim, brighter along the top, like light bending through the edge of a glass lens.
        val strength = 0.08f + 0.32f * refraction
        rim.strokeWidth = 1.2f * dp
        rim.shader = LinearGradient(
            0f, r.top, 0f, r.bottom,
            intArrayOf(Color.argb((255 * strength).toInt(), 255, 255, 255), Color.argb((255 * strength * 0.15f).toInt(), 255, 255, 255), Color.argb((255 * strength * 0.5f).toInt(), 255, 255, 255)),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        tmp.set(r.left + 0.6f * dp, r.top + 0.6f * dp, r.right - 0.6f * dp, r.bottom - 0.6f * dp)
        canvas.drawRoundRect(tmp, radius, radius, rim)
        rim.shader = null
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
        if (art != null && showArt) {
            circleBitmap(canvas, art, lx, cy, ir, a)
        } else {
            paint.color = alphaOf(0x33FFFFFF, a)
            canvas.drawCircle(lx, cy, ir, paint)
            paint.color = alphaOf(Color.WHITE, a)
            Glyphs.draw(canvas, Glyphs.PLAY, lx, cy, ir * 1.1f, paint)
        }
        bars(canvas, rect.right - 5f * dp - ir, cy, ir * 2f, alphaOf(accentFor(art), a), media.isPlaying)
    }

    private fun drawMusicExpanded(canvas: Canvas, a: Float) {
        val pad = 18f * dp
        val art = media.art
        val artSize = 62f * dp
        val top = host.punchY + compactH / 2f + 4f * dp
        tmp.set(rect.left + pad, top, rect.left + pad + artSize, top + artSize)
        if (art != null && showArt) {
            roundBitmap(canvas, art, RectF(tmp), 14f * dp, a)
        } else {
            paint.color = alphaOf(0x26FFFFFF, a)
            canvas.drawRoundRect(tmp, 14f * dp, 14f * dp, paint)
        }
        val tx = rect.left + pad + artSize + 14f * dp
        val avail = rect.right - pad - 40f * dp - tx
        title.color = alphaOf(Color.WHITE, a)
        body.color = alphaOf(0xB3FFFFFF.toInt(), a)
        canvas.drawText(ellipsize(media.title ?: "Not playing", title, avail), tx, top + 24f * dp, title)
        canvas.drawText(ellipsize(media.artist ?: "", body, avail), tx, top + 46f * dp, body)
        bars(canvas, rect.right - pad - 12f * dp, top + 30f * dp, 24f * dp, alphaOf(accentFor(art), a), media.isPlaying)

        // Progress.
        val py = top + artSize + 16f * dp
        val progress = media.progress()
        paint.color = alphaOf(0x40FFFFFF, a)
        tmp.set(rect.left + pad, py - 2f * dp, rect.right - pad, py + 2f * dp)
        canvas.drawRoundRect(tmp, 2f * dp, 2f * dp, paint)
        if (progress >= 0f) {
            paint.color = alphaOf(Color.WHITE, a)
            tmp.right = tmp.left + (rect.width() - 2 * pad) * progress
            canvas.drawRoundRect(tmp, 2f * dp, 2f * dp, paint)
        }

        // Controls.
        val cy = rect.bottom - 30f * dp
        val cx = rect.centerX()
        val gap = 62f * dp
        paint.color = alphaOf(Color.WHITE, a)
        Glyphs.draw(canvas, Glyphs.PREV, cx - gap, cy, 28f * dp, paint)
        Glyphs.draw(canvas, if (media.isPlaying) Glyphs.PAUSE else Glyphs.PLAY, cx, cy, 34f * dp, paint)
        Glyphs.draw(canvas, Glyphs.NEXT, cx + gap, cy, 28f * dp, paint)
        val t = 26f * dp
        targets += RectF(cx - gap - t, cy - t, cx - gap + t, cy + t) to { media.previous(); Unit }
        targets += RectF(cx - t, cy - t, cx + t, cy + t) to { media.playPause() }
        targets += RectF(cx + gap - t, cy - t, cx + gap + t, cy + t) to { media.next(); Unit }
    }

    private fun glyphFor(e: IslandEvent) = when (e.kind) {
        IslandEvent.Kind.CALL -> Glyphs.PHONE
        IslandEvent.Kind.TIMER -> Glyphs.TIMER
        IslandEvent.Kind.NAVIGATION -> Glyphs.NAV
        IslandEvent.Kind.CHARGING -> Glyphs.BOLT
        IslandEvent.Kind.NOTIFICATION -> Glyphs.BELL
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
    }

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
