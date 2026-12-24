/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.abs

/**
 * The colours the player takes from a cover: two deep tones for the card, always dark enough for
 * white text, and one bright tone for the meter, the scrubber and the play button.
 */
class ArtPalette(val deep: Int, val second: Int, val vivid: Int, private val print: Int) {
    fun sameAs(o: ArtPalette) = print == o.print

    /** Text a step quieter than white, with a breath of the cover in it. */
    val quiet get() = AppTheme.mix(0xFFB4B4B4.toInt(), vivid, 0.3f)

    companion object {
        /** No cover, or the theme is off: the plain black player. */
        val NONE = ArtPalette(Color.BLACK, Color.BLACK, Color.WHITE, 0)
        private const val N = 16
        private const val BINS = 24

        fun mix(a: ArtPalette, b: ArtPalette, t: Float): ArtPalette = when {
            t <= 0f -> a
            t >= 1f -> b
            else -> ArtPalette(AppTheme.mix(a.deep, b.deep, t), AppTheme.mix(a.second, b.second, t), AppTheme.mix(a.vivid, b.vivid, t), b.print)
        }

        fun of(b: Bitmap): ArtPalette {
            val px = IntArray(N * N)
            runCatching {
                // Covers can be hardware bitmaps, whose pixels can't be read directly.
                val soft = if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
                Bitmap.createScaledBitmap(soft, N, N, true).getPixels(px, 0, N, 0, 0, N, N)
            }.onFailure { return NONE }
            return of(px)
        }

        fun of(px: IntArray): ArtPalette {
            val weight = FloatArray(BINS)
            val sat = FloatArray(BINS)
            val hsv = FloatArray(3)
            var light = 0f
            for (c in px) {
                Color.colorToHSV(c, hsv)
                light += hsv[2]
                // Greys and near blacks have no colour worth taking, whatever hue they compute to.
                if (hsv[1] < 0.12f || hsv[2] < 0.12f) continue
                val i = (hsv[0] / 360f * BINS).toInt().coerceIn(0, BINS - 1)
                val w = hsv[1] * (0.35f + hsv[2])
                weight[i] += w
                sat[i] += w * hsv[1]
            }
            val print = px.contentHashCode()
            // Neighbouring hues belong together, so a sky split over two bins still wins.
            fun sum(i: Int) = weight[i] + 0.6f * (weight[(i + 1) % BINS] + weight[(i + BINS - 1) % BINS])
            val top = (0 until BINS).maxByOrNull { sum(it) } ?: 0
            if (sum(top) < px.size * 0.02f) {
                // Black and white covers: a grey card, darker or lighter with the picture.
                val g = 0.16f + 0.12f * (light / px.size)
                return ArtPalette(hsv(0f, 0f, g), hsv(0f, 0f, g * 0.6f), hsv(0f, 0f, 0.96f), print)
            }
            fun hue(i: Int) = (i + 0.5f) * 360f / BINS
            fun satOf(i: Int) = if (weight[i] > 0f) sat[i] / weight[i] else 0f
            val far = (0 until BINS).filter { i -> minOf(abs(i - top), BINS - abs(i - top)) >= 3 }.maxByOrNull { sum(it) }
            val s = satOf(top)
            // A second hue only when the cover really has one; otherwise a darker shade of the first.
            val other = far?.takeIf { sum(it) > sum(top) * 0.22f }
            return ArtPalette(
                deep = hsv(hue(top), (s * 1.15f).coerceIn(0.35f, 0.78f), 0.36f),
                second = if (other != null) hsv(hue(other), satOf(other).coerceIn(0.35f, 0.75f), 0.34f) else hsv(hue(top), (s * 1.1f).coerceIn(0.3f, 0.8f), 0.18f),
                vivid = hsv(hue(top), (s * 0.85f).coerceIn(0.28f, 0.58f), 1f),
                print,
            )
        }

        private fun hsv(h: Float, s: Float, v: Float) = Color.HSVToColor(floatArrayOf(h, s, v))
    }
}

/** Paints a card in a cover's colours, black at the top where the camera is. */
class ArtBackdrop {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val m = Matrix()
    private var made: ArtPalette? = null
    private var base: Shader? = null
    private var glow: Shader? = null

    /** [amount] 0..1; [glass] leaves the see-through glass visible underneath. */
    fun draw(canvas: Canvas, r: RectF, radius: Float, p: ArtPalette, amount: Float, glass: Boolean) {
        if (amount < 0.01f || r.isEmpty) return
        // Made once per palette in a unit square and stretched over the card as it grows.
        if (made !== p) {
            made = p
            base = LinearGradient(0f, 0f, 0f, 1f, intArrayOf(AppTheme.withAlpha(p.deep, 0), AppTheme.withAlpha(p.deep, 150), p.deep), floatArrayOf(0.08f, 0.45f, 1f), Shader.TileMode.CLAMP)
            glow = RadialGradient(0f, 0f, 1f, p.second, AppTheme.withAlpha(p.second, 0), Shader.TileMode.CLAMP)
        }
        paint.alpha = (255 * amount.coerceAtMost(1f) * (if (glass) 0.62f else 1f)).toInt()
        m.setScale(1f, r.height())
        m.postTranslate(0f, r.top)
        base?.setLocalMatrix(m)
        paint.shader = base
        canvas.drawRoundRect(r, radius, radius, paint)
        // The second colour rises from the lower right corner.
        m.setScale(r.width() * 0.75f, r.height() * 0.95f)
        m.postTranslate(r.right, r.bottom)
        glow?.setLocalMatrix(m)
        paint.shader = glow
        canvas.drawRoundRect(r, radius, radius, paint)
        paint.shader = null
    }
}

/**
 * What moves inside the player: colours flow from one song to the next, cover and names slide the
 * way you skipped, the cover breathes out on pause, play and pause turn into each other, buttons
 * give, and the scrubber glides to a new place. All springs, so anything can be interrupted.
 */
class PlayerMotion {
    class Song(val key: String, val title: String?, val artist: String?)

    private val flow = Spring(1f, epsilon = 0.004f).apply { tune(0.8f, 0f) }
    private val cover = Spring(1f, epsilon = 0.003f).apply { tune(0.52f, 0.2f) }
    private val names = Spring(1f, epsilon = 0.003f).apply { tune(0.46f, 0.08f) }
    private val play = Spring(0f, epsilon = 0.003f).apply { tune(0.36f, 0.24f) }
    private val seek = Spring(0f, epsilon = 0.0006f).apply { tune(0.45f, 0f) }
    private val press = Array(5) { Spring(0f, epsilon = 0.003f).apply { tune(0.34f, 0.34f) } }

    private var fromColors = ArtPalette.NONE
    private var toColors = ArtPalette.NONE
    var colors = ArtPalette.NONE
        private set

    var art: Bitmap? = null
        private set
    var oldArt: Bitmap? = null
        private set
    private var artColors = ArtPalette.NONE
    private var seen: Bitmap? = null
    private var gone = 0f
    var song = Song("", null, null)
        private set
    var oldSong = song
        private set
    private var fresh = true
    private var lastProgress = -1f

    /** Which way the last skip went: 1 next, -1 previous. */
    var way = 1
        private set
    private var wayFor = 0f

    val coverT get() = cover.value
    val namesT get() = names.value
    /** 0 paused, 1 playing; overshoots a little on the way. */
    val playing get() = play.value
    fun give(button: Int) = press[button].value

    /** A button was tapped: it gives and springs back. 1 is back, 3 is forward. */
    fun tapped(button: Int) {
        press[button].velocity = 15f
        if (button == 1 || button == 3) {
            way = if (button == 3) 1 else -1
            wayFor = 4f
        }
    }

    /** Looks for changes and moves everything on by [dt]. [animate] is false while nobody sees it. */
    fun step(dt: Float, newArt: Bitmap?, title: String?, artist: String?, isPlaying: Boolean, themed: Boolean, animate: Boolean): Boolean {
        wayFor -= dt
        val move = animate && !fresh
        val key = "$title\n$artist"
        if (key != song.key) {
            if (wayFor <= 0f) way = 1
            oldSong = song
            song = Song(key, title, artist)
            restart(names, move)
        }
        // Players send the names first and the cover a moment later, often with an empty one in
        // between: keep the old cover up through that gap.
        gone = if (newArt == null) gone + dt else 0f
        if (newArt !== seen && (newArt != null || gone > 0.7f || !move)) {
            seen = newArt
            val c = if (newArt == null) ArtPalette.NONE else ArtPalette.of(newArt)
            // The same picture in a new bitmap (players re-send it) isn't a change.
            if (newArt == null || art == null || !c.sameAs(artColors)) {
                oldArt = art
                restart(cover, move)
            }
            art = newArt
            artColors = c
        }
        val want = if (themed) artColors else ArtPalette.NONE
        if (!want.sameAs(toColors)) {
            fromColors = colors
            toColors = want
            restart(flow, move)
        }
        play.target = if (isPlaying) 1f else 0f
        if (!move) play.snapTo(play.target)
        fresh = false

        var on = flow.step(dt)
        colors = if (flow.isAtRest) toColors else ArtPalette.mix(fromColors, toColors, flow.value)
        on = cover.step(dt) or on
        on = names.step(dt) or on
        on = play.step(dt) or on
        on = seek.step(dt) or on
        for (p in press) on = p.step(dt) or on
        if (cover.isAtRest) oldArt = null
        return on || (newArt == null && art != null)
    }

    /** Where to draw the scrubber for the real [progress]: a jump glides instead of cutting. */
    fun progress(progress: Float): Float {
        if (progress < 0f) {
            lastProgress = -1f
            return progress
        }
        if (lastProgress >= 0f && abs(progress - lastProgress) > 0.015f) seek.value += lastProgress - progress
        lastProgress = progress
        return (progress + seek.value).coerceIn(0f, 1f)
    }

    private fun restart(s: Spring, move: Boolean) {
        s.snapTo(if (move) 0f else 1f)
        s.target = 1f
    }
}
