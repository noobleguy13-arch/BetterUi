/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.Choreographer
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The music island, drawn around the real camera punch. Plain black, no shaders.
 *
 * - Music starts: two extra "camera punches" bud off the real one like drops of liquid and slide
 *   to the sides (the three-camera look). Left shows the album art, right a level meter.
 * - Tap the middle: a drop swells out of the punch, grows into a record (grooves, art label,
 *   progress ring), then pinches off and settles right under the punch. Tap again to merge it back.
 *
 * The merging and pinching come from [Metaball] bridges between the circles. Everything moves on
 * under-damped [Spring]s, so it overshoots and wobbles a little.
 *
 * All coordinates are screen coordinates; the window may sit anywhere, see [onDraw].
 */
@SuppressLint("ViewConstructor")
class IslandView(context: Context, private val media: MediaWatcher) : View(context) {

    enum class Phase { HIDDEN, COLLAPSED, OPENING, OPEN, CLOSING_MERGE, CLOSING_SHRINK }

    private val dp = resources.displayMetrics.density

    /** The real punch hole (screen coordinates). Set by the service from the display cutout. */
    var punchX = 0f
    var punchY = 0f
    var punchR = 0f

    var phase = Phase.HIDDEN
        private set
    private var active = false

    /** Called when the tappable area changes, so the service can move its touch window. */
    var onTargetsChanged: (() -> Unit)? = null

    private val side = Spring(0f, stiffness = 260f, dampingRatio = 0.48f, epsilon = 0.3f)
    private val sideR = Spring(0f, stiffness = 340f, dampingRatio = 0.5f, epsilon = 0.2f)
    private val discR = Spring(0f, stiffness = 230f, dampingRatio = 0.5f, epsilon = 0.3f)
    private val discY = Spring(0f, stiffness = 320f, dampingRatio = 0.4f, epsilon = 0.3f)

    private var rotation = 0f
    private var clock = 0f

    val discRadius get() = 58f * dp
    private val gap get() = 12f * dp
    private val sideDistance get() = punchR * 2.9f
    private val sideRadius get() = punchR * 0.8f

    private fun attachedY(r: Float) = punchY + (punchR + r) * 0.42f
    private val separatedY get() = punchY + punchR + gap + discRadius

    private val black = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bridge = Path()
    private val clip = Path()
    private val oval = RectF()
    private val loc = IntArray(2)

    // ---- state -------------------------------------------------------------------------------

    fun setActive(show: Boolean) {
        if (show == active) return
        active = show
        if (show) {
            side.target = sideDistance
            sideR.target = sideRadius
            if (phase == Phase.HIDDEN) phase = Phase.COLLAPSED
        } else {
            if (phase == Phase.OPENING || phase == Phase.OPEN) close()
            side.target = 0f
            sideR.target = 0f
        }
        onTargetsChanged?.invoke()
        kick()
    }

    /** Re-applies targets after the punch geometry changed. */
    fun onGeometryChanged() {
        if (active) {
            side.target = sideDistance
            sideR.target = sideRadius
        }
        if (phase == Phase.OPEN) discY.target = separatedY
        onTargetsChanged?.invoke()
        kick()
    }

    fun toggleDisc() {
        when (phase) {
            Phase.COLLAPSED, Phase.CLOSING_MERGE, Phase.CLOSING_SHRINK -> open()
            Phase.OPENING, Phase.OPEN -> close()
            Phase.HIDDEN -> Unit
        }
    }

    val isDiscOpen get() = phase == Phase.OPENING || phase == Phase.OPEN

    private fun open() {
        if (!active) return
        phase = Phase.OPENING
        discR.target = discRadius
        discY.snapTo(attachedY(discR.value))
        onTargetsChanged?.invoke()
        kick()
    }

    fun close() {
        if (phase != Phase.OPENING && phase != Phase.OPEN) return
        phase = Phase.CLOSING_MERGE
        discY.target = attachedY(discRadius)
        onTargetsChanged?.invoke()
        kick()
    }

    /** A small squeeze on the record, for play/pause taps. */
    fun pulse() {
        if (phase == Phase.OPEN) {
            discR.velocity -= discRadius * 4f
            kick()
        }
    }

    // ---- hit testing (screen coordinates) ----------------------------------------------------

    fun hitDisc(x: Float, y: Float) =
        phase == Phase.OPEN && hypot(x - punchX, y - discY.value) < discRadius + 8f * dp

    fun hitMain(x: Float, y: Float) = hypot(x - punchX, y - punchY) < punchR * 1.7f

    fun hitLeft(x: Float, y: Float) =
        active && hypot(x - (punchX - sideDistance), y - punchY) < sideRadius * 1.9f

    fun hitRight(x: Float, y: Float) =
        active && hypot(x - (punchX + sideDistance), y - punchY) < sideRadius * 1.9f

    /** The area the touch window should cover, empty when nothing can be tapped. */
    fun touchRect(out: Rect) {
        if (!active || phase == Phase.HIDDEN) {
            out.setEmpty()
            return
        }
        val pad = 10f * dp
        var left = punchX - sideDistance - sideRadius - pad
        var right = punchX + sideDistance + sideRadius + pad
        var bottom = punchY + punchR + pad
        if (isDiscOpen) {
            left = minOf(left, punchX - discRadius - pad)
            right = maxOf(right, punchX + discRadius + pad)
            bottom = separatedY + discRadius + pad
        }
        out.set(left.toInt(), (punchY - punchR - pad).toInt().coerceAtLeast(0), right.toInt(), bottom.toInt())
    }

    // ---- frame loop --------------------------------------------------------------------------

    private var running = false
    private var lastFrameNanos = 0L
    private val frameCallback = Choreographer.FrameCallback { onFrame(it) }

    fun kick() {
        if (running) return
        running = true
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun onFrame(now: Long) {
        val dt = if (lastFrameNanos == 0L) 1f / 60f else ((now - lastFrameNanos) / 1e9f).coerceIn(0f, 1f / 20f)
        lastFrameNanos = now
        clock += dt

        var moving = side.step(dt) or sideR.step(dt) or discR.step(dt)
        when (phase) {
            Phase.OPENING -> {
                // Still attached: the drop swells out of the punch.
                discY.snapTo(attachedY(discR.value))
                if (discR.value >= discRadius * 0.92f) {
                    phase = Phase.OPEN
                    discY.target = separatedY // pinch off and drop under the punch
                }
                moving = true
            }
            Phase.CLOSING_MERGE -> {
                moving = discY.step(dt) or true
                if (abs(discY.value - attachedY(discRadius)) < 3f * dp) {
                    phase = Phase.CLOSING_SHRINK
                    discR.target = 0f
                }
            }
            Phase.CLOSING_SHRINK -> {
                discY.snapTo(attachedY(discR.value))
                if (discR.value < 1f) {
                    discR.snapTo(0f)
                    phase = if (active) Phase.COLLAPSED else Phase.HIDDEN
                    onTargetsChanged?.invoke()
                }
                moving = true
            }
            Phase.OPEN -> moving = discY.step(dt) or moving
            Phase.COLLAPSED -> if (!active && sideR.isAtRest && sideR.value == 0f) {
                phase = Phase.HIDDEN
                onTargetsChanged?.invoke()
            }
            Phase.HIDDEN -> Unit
        }

        val playing = media.isPlaying
        if (playing && discR.value > 1f) {
            rotation = (rotation + dt * 90f) % 360f
            moving = true
        }
        if (playing && sideR.value > 1f) moving = true // level meter
        if (phase == Phase.OPEN) moving = true // progress ring

        invalidate()
        if (moving) {
            Choreographer.getInstance().postFrameCallback(frameCallback)
        } else {
            running = false
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        running = false
    }

    // ---- drawing -----------------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        if (phase == Phase.HIDDEN && sideR.value <= 0f && discR.value <= 0f) return
        getLocationOnScreen(loc)
        canvas.save()
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())

        val px = punchX
        val py = punchY
        val pr = punchR + 0.5f * dp // cover the real punch's anti-aliased rim
        val sr = sideR.value.coerceAtLeast(0f)
        val sd = side.value

        // Side punches, bridged to the main one while they are close (the drop pinching off).
        if (sr > 0.5f) {
            val maxD = (pr + sr) * 1.65f
            if (Metaball.bridge(bridge, px, py, pr, px - sd, py, sr, maxD)) canvas.drawPath(bridge, black)
            if (Metaball.bridge(bridge, px, py, pr, px + sd, py, sr, maxD)) canvas.drawPath(bridge, black)
            canvas.drawCircle(px - sd, py, sr, black)
            canvas.drawCircle(px + sd, py, sr, black)
        }

        // The record.
        val dr = discR.value.coerceAtLeast(0f)
        val dy = discY.value
        if (dr > 0.5f) {
            val maxD = pr + dr + gap * 0.7f
            if (Metaball.bridge(bridge, px, py, pr, px, dy, dr, maxD, v = 0.55f)) canvas.drawPath(bridge, black)
            // Squash and stretch along the motion.
            val stretch = (discY.velocity / 3500f).coerceIn(-0.16f, 0.16f)
            val sy = 1f + abs(stretch)
            val sx = 1f - abs(stretch) * 0.6f
            oval.set(px - dr * sx, dy - dr * sy, px + dr * sx, dy + dr * sy)
            canvas.drawOval(oval, black)
        }

        canvas.drawCircle(px, py, pr, black)

        if (sr > punchR * 0.3f) drawSideContent(canvas, px - sd, px + sd, py, sr)
        if (dr > discRadius * 0.55f) drawRecord(canvas, px, dy, dr)

        canvas.restore()
    }

    private fun drawSideContent(canvas: Canvas, lx: Float, rx: Float, y: Float, r: Float) {
        val fade = ((r / sideRadius - 0.4f) / 0.6f).coerceIn(0f, 1f)
        // Left: album art inside the "lens".
        val art = media.art
        if (art != null) {
            val ar = r * 0.78f
            clip.reset()
            clip.addCircle(lx, y, ar, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
            bitmapPaint.alpha = (255 * fade).toInt()
            oval.set(lx - ar, y - ar, lx + ar, y + ar)
            canvas.drawBitmap(art, null, oval, bitmapPaint)
            canvas.restore()
        } else {
            stroke.color = Color.argb((60 * fade).toInt(), 255, 255, 255)
            stroke.strokeWidth = r * 0.12f
            canvas.drawCircle(lx, y, r * 0.55f, stroke)
        }
        // Right: a small level meter, still when paused.
        val playing = media.isPlaying
        white.alpha = (255 * fade).toInt()
        val barW = r * 0.18f
        for (i in 0..2) {
            val h = if (playing) r * (0.35f + 0.45f * abs(sin(clock * (5f + i * 1.7f) + i * 1.3f))) else r * 0.22f
            val cx = rx + (i - 1) * barW * 1.7f
            oval.set(cx - barW / 2f, y - h / 2f, cx + barW / 2f, y + h / 2f)
            canvas.drawRoundRect(oval, barW / 2f, barW / 2f, white)
        }
        white.alpha = 255
    }

    private fun drawRecord(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val detail = ((r / discRadius - 0.55f) / 0.45f).coerceIn(0f, 1f) *
            if (phase == Phase.OPEN || phase == Phase.CLOSING_MERGE) 1f else 0.6f

        canvas.save()
        canvas.rotate(rotation, cx, cy)
        // Grooves.
        stroke.strokeWidth = 0.8f * dp
        for (i in 0..5) {
            stroke.color = Color.argb((26 * detail).toInt(), 255, 255, 255)
            canvas.drawCircle(cx, cy, r * (0.47f + i * 0.085f), stroke)
        }
        // Label: the album art.
        val lr = r * 0.36f
        val art = media.art
        if (art != null) {
            clip.reset()
            clip.addCircle(cx, cy, lr, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
            bitmapPaint.alpha = (255 * detail).toInt()
            oval.set(cx - lr, cy - lr, cx + lr, cy + lr)
            canvas.drawBitmap(art, null, oval, bitmapPaint)
            canvas.restore()
        } else {
            black.color = Color.rgb(40, 40, 40)
            canvas.drawCircle(cx, cy, lr * detail, black)
            black.color = Color.BLACK
        }
        canvas.restore()

        // Light sheen that stays put while the record turns.
        stroke.strokeWidth = r * 0.3f
        stroke.color = Color.argb((16 * detail).toInt(), 255, 255, 255)
        oval.set(cx - r * 0.68f, cy - r * 0.68f, cx + r * 0.68f, cy + r * 0.68f)
        canvas.drawArc(oval, -70f, 35f, false, stroke)
        canvas.drawArc(oval, 110f, 35f, false, stroke)

        // Spindle.
        black.color = Color.rgb(18, 18, 18)
        canvas.drawCircle(cx, cy, 3f * dp, black)
        black.color = Color.BLACK

        // Progress ring just outside the record.
        val progress = media.progress()
        if (progress >= 0f) {
            val rr = r + 5f * dp
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr)
            stroke.strokeWidth = 2.5f * dp
            stroke.strokeCap = Paint.Cap.ROUND
            stroke.color = Color.argb((50 * detail).toInt(), 255, 255, 255)
            canvas.drawCircle(cx, cy, rr, stroke)
            stroke.color = Color.argb((230 * detail).toInt(), 255, 255, 255)
            canvas.drawArc(oval, -90f, 360f * progress, false, stroke)
            stroke.strokeCap = Paint.Cap.BUTT
        }

        // Paused: a play mark on the label.
        if (!media.isPlaying) {
            white.alpha = (230 * detail).toInt()
            Glyphs.draw(canvas, Glyphs.PLAY, cx, cy, r * 0.42f, white)
            white.alpha = 255
        }
    }
}
