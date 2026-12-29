/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The player on the Music vibration page, in the colours of the song's cover. It stays in place
 * from the moment a song is picked: [sync] brings it up to date with what [music] is doing.
 */
@SuppressLint("ViewConstructor")
class SongCard(context: Context, private val music: MusicHaptics) : LinearLayout(context) {
    private val dp = resources.displayMetrics.density
    private val art = CoverView(context)
    private val title = line(19f, 700, Color.WHITE)
    private val under = line(14f, 400, 0xB3FFFFFF.toInt())
    private val how = line(13f, 500, Color.WHITE).apply { maxLines = 2 }
    private val wave = ScoreView(context, music)
    private val seek = SeekLine(context, music)
    private val back = GlyphButton(context, Glyphs.REWIND, tr(R.string.mh_back_10)) { jump(-10_000) }
    private val play = GlyphButton(context, Glyphs.PLAY, tr(R.string.mh_play), big = true) { music.toggle() }
    private val ahead = GlyphButton(context, Glyphs.FORWARD, tr(R.string.mh_ahead_10)) { jump(10_000) }
    private var shown: Bitmap? = null

    init {
        orientation = VERTICAL
        setPadding(px(20f), px(20f), px(20f), px(18f))
        val names = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(title)
            addView(under)
            addView(how)
        }
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(art, LayoutParams(px(72f), px(72f)).apply { rightMargin = px(16f) })
            addView(names, LayoutParams(0, -2, 1f))
        })
        addView(wave, LayoutParams(-1, px(150f)).apply { topMargin = px(14f) })
        addView(seek, LayoutParams(-1, px(48f)))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER
            clipChildren = false
            addView(back, LayoutParams(px(56f), px(56f)))
            addView(play, LayoutParams(px(72f), px(72f)).apply { leftMargin = px(24f); rightMargin = px(24f) })
            addView(ahead, LayoutParams(px(56f), px(56f)))
        }, LayoutParams(-1, -2).apply { topMargin = px(4f) })
        paint(null)
        sync()
    }

    private fun px(v: Float) = (v * dp).toInt()

    private fun line(size: Float, weight: Int, color: Int) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        typeface = Typeface.create(Typeface.DEFAULT, weight, false)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, 0, 0, px(2f))
    }

    private fun jump(ms: Long) = music.seek(music.position + ms)

    private fun paint(cover: Bitmap?) {
        val a = AppTheme.accent.color
        val own = ArtPalette(AppTheme.mix(a, Color.BLACK, 0.68f), AppTheme.mix(a, Color.BLACK, 0.8f), a, a)
        val p = if (cover == null) own else ArtPalette.of(cover)
        background = LayerDrawable(arrayOf(AppTheme.card(dp), Tint(p, AppTheme.radius * dp)))
        how.setTextColor(p.vivid)
        art.set(cover, p)
        for (v in listOf(wave, seek)) (v as Tinted).tint = p.vivid
        play.tint = p.vivid
    }

    fun sync() {
        val s = music.state
        val reading = s == MusicHaptics.State.READING
        val playing = s == MusicHaptics.State.PLAYING
        if (music.cover !== shown) { shown = music.cover; paint(shown) }
        title.text = music.title
        under.text = music.artist
        under.visibility = if (music.artist.isEmpty()) GONE else VISIBLE
        how.text = when {
            reading -> tr(R.string.mh_reading, (music.progress * 100).toInt())
            music.score?.hasTune == false && music.followTune && !music.tone -> tr(R.string.mh_no_tune)
            !playing -> tr(R.string.mh_ready)
            music.way == MusicHaptics.Way.EFFECT -> tr(if (music.followTune || music.tone) R.string.mh_way_effect else R.string.mh_way_song)
            music.way == MusicHaptics.Way.STRENGTH -> tr(R.string.mh_way_strength)
            else -> tr(R.string.mh_way_none)
        }
        play.glyph = if (playing) Glyphs.PAUSE else Glyphs.PLAY
        play.contentDescription = tr(if (playing) R.string.mh_pause else R.string.mh_play)
        for (b in listOf(back, play, ahead)) {
            b.isEnabled = !reading
            b.alpha = if (reading) 0.35f else 1f
        }
        wave.invalidate()
        seek.invalidate()
    }

    /** The cover's colours over the card, deeper towards the bottom. */
    private class Tint(private val p: ArtPalette, private val radius: Float) : Drawable() {
        private val back = ArtBackdrop()
        private val r = RectF()
        override fun draw(canvas: Canvas) {
            r.set(bounds)
            back.draw(canvas, r, radius, p, 0.85f, false)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(f: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}

/** Something the player gives the colour of the cover. */
interface Tinted {
    var tint: Int
}

/** The song's cover, or a note on the accent when it has none. */
private class CoverView(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val m = Matrix()
    private var cover: Bitmap? = null
    private var palette = ArtPalette.NONE

    fun set(b: Bitmap?, p: ArtPalette) {
        cover = b
        palette = p
        paint.shader = b?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val b = cover
        val round = 16 * dp
        if (b != null) {
            val k = w / minOf(b.width, b.height)
            m.setScale(k, k)
            m.postTranslate((w - b.width * k) / 2, (w - b.height * k) / 2)
            paint.shader?.setLocalMatrix(m)
            paint.color = Color.WHITE
            c.drawRoundRect(0f, 0f, w, w, round, round, paint)
        } else {
            paint.color = AppTheme.withAlpha(palette.vivid, 56)
            c.drawRoundRect(0f, 0f, w, w, round, round, paint)
            paint.color = palette.vivid
            Glyphs.draw(c, Glyphs.NOTE, w / 2, w / 2, w * 0.5f, paint)
        }
    }
}

/** A round button that gives under the finger. The big one is filled. */
@SuppressLint("ViewConstructor")
private class GlyphButton(context: Context, first: String, label: String, private val big: Boolean = false, tap: () -> Unit) : View(context), Tinted {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override var tint = Color.WHITE
        set(v) { field = v; invalidate() }
    private var turn = 1f
    var glyph = first
        set(v) {
            if (field == v) return
            field = v
            // The new sign grows into place.
            turn = 0.5f
            invalidate()
        }

    init {
        contentDescription = label
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK); tap() }
        setOnTouchListener(PressSpring())
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"

    override fun onDraw(c: Canvas) {
        val r = width / 2f
        paint.color = if (big) tint else 0x1FFFFFFF
        c.drawCircle(r, r, r, paint)
        // Dark on a light cover colour, white on a dark accent.
        paint.color = if (big && Color.luminance(tint) > 0.3f) 0xFF101012.toInt() else Color.WHITE
        Glyphs.draw(c, glyph, r, r, width * 0.5f * turn, paint)
        if (turn < 1f) {
            turn = (turn + (1.02f - turn) * 0.3f).coerceAtMost(1f)
            postInvalidateOnAnimation()
        }
    }
}

/** Where the song is, with the times under it. While it is still being read, how far that is. */
@SuppressLint("ViewConstructor")
private class SeekLine(context: Context, private val music: MusicHaptics) : View(context), Tinted {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12.5f * resources.displayMetrics.scaledDensity
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        fontFeatureSettings = "tnum"
    }
    private val r = RectF()
    private var dragged = -1f
    private var thick = 0f
    override var tint = Color.WHITE
        set(v) { field = v; invalidate() }

    init {
        contentDescription = tr(R.string.mh_place)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.text = time(music.position) + " / " + time(music.length)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (music.score == null) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent.requestDisallowInterceptTouchEvent(true)
                dragged = (e.x / width).coerceIn(0f, 1f)
            }
            MotionEvent.ACTION_UP -> { music.seek((dragged * music.length).toLong()); dragged = -1f }
            MotionEvent.ACTION_CANCEL -> dragged = -1f
        }
        invalidate()
        return true
    }

    override fun onDraw(c: Canvas) {
        val reading = music.state == MusicHaptics.State.READING
        val length = music.length
        val at = when {
            reading -> music.progress
            dragged >= 0f -> dragged
            length <= 0L -> 0f
            else -> (music.position / length.toFloat()).coerceIn(0f, 1f)
        }
        val goal = if (dragged >= 0f) 1f else 0f
        thick += (goal - thick) * 0.3f
        val h = (5 + 5 * thick) * dp
        val y = 12 * dp
        r.set(0f, y - h / 2, width.toFloat(), y + h / 2)
        paint.color = 0x33FFFFFF
        c.drawRoundRect(r, h / 2, h / 2, paint)
        r.right = (width * at).coerceAtLeast(h)
        paint.color = tint
        c.drawRoundRect(r, h / 2, h / 2, paint)
        if (!reading) {
            paint.color = 0xB3FFFFFF.toInt()
            val base = height - 8 * dp
            paint.textAlign = Paint.Align.LEFT
            c.drawText(time((at * length).toLong()), 0f, base, paint)
            paint.textAlign = Paint.Align.RIGHT
            c.drawText(time(length), width.toFloat(), base, paint)
        }
        if (music.state == MusicHaptics.State.PLAYING || kotlin.math.abs(goal - thick) > 0.01f) postInvalidateOnAnimation()
    }

    private fun time(ms: Long) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)
}
