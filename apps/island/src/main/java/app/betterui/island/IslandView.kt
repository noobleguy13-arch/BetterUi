/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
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
    /**
     * Where the camera is: -1 top left, 1 top right (setting), 0 anywhere else. In a corner
     * there is no room on both sides, so everything grows from the camera into the screen.
     */
    var corner = 0

    /** The cutout is a U that hangs from the top edge, not a round hole (see [CameraHole]). */
    var uShape = false

    /** The pill is drawn as part of the top edge: the notch style, or a U-shaped cutout in the middle. */
    val hangs get() = pill.notch

    /** False where the screen has no camera hole to cover (most tablets); only the notch style asks. */
    var hasCamera = true

    /** Extra black ring around the real punch, so it looks like a bigger cutout (px). */
    var bigPunchPx = 0f
    /** The punch as drawn: the real one plus the optional ring. */
    val visualR get() = punchR + bigPunchPx
    /** False in landscape: nothing is drawn. */
    var portrait = true

    /** The pill and the live events. */
    val pill = PillLayer(this, media)

    // Look, from the settings.
    private var fillColor = Color.BLACK
    private var accent = Color.WHITE
    private var artTheme = true
    private var showArt = true
    private var recordScale = 1f
    private var glass = false
    private var refraction = 0.5f
    private var calibrating = false
    /** The middle camera drawn bigger (setting). */
    private var bigMain = false
    private val mainScale get() = if (bigMain) 1.3f else 1f

    var phase = Phase.HIDDEN
        private set

    /**
     * What the side punches show. MUSIC: album art on the left, visualizer on the right. ACTION
     * (something running, music or not): album art on the left, the running thing on the right
     * (torch, screen recording) in place of the visualizer; tap it to open it.
     */
    enum class Sides { MUSIC, ACTION, IDLE }
    var sides = Sides.MUSIC
        private set
    var action = ACTION_NONE
        private set

    fun setSides(mode: Sides, what: Int) {
        if (mode == sides && what == action) return
        sides = mode
        action = what
        invalidate()
        kick()
    }

    /**
     * Camera punch style: a system event (torch, charger, unlock, a toggle) shows in the punches
     * for a moment, the icon in the left one and the new state in the right one, instead of
     * growing a pill around them. [onGlanceEnd] asks the service to put the punches back.
     */
    var glance: IslandEvent? = null
        private set
    var onGlanceEnd: (() -> Unit)? = null
    private val endGlance = Runnable {
        glance = null
        onGlanceEnd?.invoke()
        invalidate()
        kick()
    }

    fun showGlance(e: IslandEvent, ms: Long) {
        glance = e
        removeCallbacks(endGlance)
        postDelayed(endGlance, ms)
        invalidate()
        kick()
    }

    /**
     * Camera punch style: a live event (download, call, timer, navigation) stays in the punches
     * while it lasts, icon left and progress (or a steady dot) right. A short [glance] shows
     * over it for its moment.
     */
    var liveGlance: IslandEvent? = null
        private set

    fun setLiveGlance(e: IslandEvent?) {
        liveGlance = e
        invalidate()
        kick()
    }

    fun clearGlance() {
        if (glance == null) return
        removeCallbacks(endGlance)
        glance = null
        invalidate()
        kick()
    }

    /** An event in the left punch: its icon on a chip. */
    private fun drawEventIcon(canvas: Canvas, e: IslandEvent, x: Float, y: Float, r: Float, fade: Float) {
        val chip = if (e.off) 0x2EFFFFFF else e.tint
        white.color = chip
        white.alpha = (Color.alpha(chip) * fade).toInt()
        canvas.drawCircle(x, y, r * 0.78f, white)
        val light = !e.off && (Color.red(e.tint) * 299 + Color.green(e.tint) * 587 + Color.blue(e.tint) * 114) / 1000 > 170
        white.color = if (light) 0xE6000000.toInt() else if (e.off) 0xCCFFFFFF.toInt() else Color.WHITE
        white.alpha = (Color.alpha(white.color) * fade).toInt()
        val glyph = pill.glyphFor(e)
        Glyphs.draw(canvas, glyph, x, y, r * 0.95f, white)
        if (e.off && !glyph.startsWith("S:")) {
            stroke.strokeWidth = r * 0.12f
            stroke.strokeCap = Paint.Cap.ROUND
            stroke.color = Color.argb((204 * fade).toInt(), 255, 255, 255)
            val k = r * 0.42f
            canvas.drawLine(x - k, y - k, x + k, y + k, stroke)
            stroke.strokeCap = Paint.Cap.BUTT
        }
        white.color = Color.WHITE
    }

    /** Its state in the right one: a progress ring, or an on/off dot. */
    private fun drawEventState(canvas: Canvas, e: IslandEvent, x: Float, y: Float, r: Float, fade: Float) {
        if (e.progress >= 0f) {
            val rr = r * 0.55f
            stroke.strokeWidth = r * 0.16f
            stroke.strokeCap = Paint.Cap.ROUND
            stroke.color = (e.tint and 0x00FFFFFF) or ((64 * fade).toInt() shl 24)
            canvas.drawCircle(x, y, rr, stroke)
            stroke.color = (e.tint and 0x00FFFFFF) or ((255 * fade).toInt() shl 24)
            oval.set(x - rr, y - rr, x + rr, y + rr)
            canvas.drawArc(oval, -90f, 360f * punches.right.face.progress, false, stroke)
            stroke.strokeCap = Paint.Cap.BUTT
        } else if (e.off) {
            stroke.strokeWidth = r * 0.12f
            stroke.color = Color.argb((150 * fade).toInt(), 255, 255, 255)
            canvas.drawCircle(x, y, r * 0.32f, stroke)
        } else {
            white.color = e.tint
            white.alpha = (255 * fade).toInt()
            canvas.drawCircle(x, y, r * 0.32f, white)
        }
        white.color = Color.WHITE
    }

    /** The side punches swing the way of a next/previous swipe. */
    fun nudge(forward: Boolean) {
        if (!punches.isGone) punches.nudge(forward)
        kick()
    }
    private var active = false

    /** Called when the tappable area changes, so the service can move its touch window. */
    var onTargetsChanged: (() -> Unit)? = null

    private val punches = Punches(dp)
    /** The meter: 1 while the music plays, 0 when it stands still. */
    private val energy = Spring(0f, epsilon = 0.01f)
    /** The record's jelly wobble after it drops off the camera. */
    private val discWobble = Spring(0f, epsilon = 0.002f)
    private val discR = Spring(0f, epsilon = 0.3f)
    private val discY = Spring(0f, epsilon = 0.3f)

    private var rotation = 0f
    /** Set once the record has pinched off, so its bounce doesn't glue it back to the hole. */
    private var discDetached = false
    private var clock = 0f

    val discRadius get() = 58f * dp * recordScale
    /** Where the record's centre is right now (screen coordinates). */
    val discCenterY get() = discY.value
    val discCenterX: Float
        get() {
            if (corner == 0) return punchX
            val travel = separatedY - punchY
            return punchX + (discRestX - punchX) * (if (travel > 0f) ((discY.value - punchY) / travel).coerceIn(0f, 1f) else 1f)
        }
    /** Under the camera, or as near to it as the whole record fits. */
    private val discRestX: Float
        get() {
            val room = discRadius + 20f * dp
            return if (corner == 0 || width < room * 2f) punchX else punchX.coerceIn(room, width - room)
        }
    private val gap get() = 12f * dp
    // Side holes are as big as the camera hole, with a clear gap once they have popped apart.
    private val sideDistance get() = visualR * (if (bigMain) 2.95f else 2.75f)
    private val sideRadius get() = visualR

    private val separatedY get() = punchY + visualR + gap + discRadius

    private val black = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bridge = Path()
    private val clip = Path()
    private val oval = RectF()
    private val loc = IntArray(2)

    // ---- settings ----------------------------------------------------------------------------

    /** Reads the look and motion settings. Safe to call any time. */
    private val lens = CameraLens()
    private var lensOn = true
    private var lensStyle = Prefs.LENS_MAIN
    private var lensTint = 0.5f
    private var lensColor = CameraLens.DEFAULT_COLOR
    private var lensSize = 1f

    fun applyConfig(p: android.content.SharedPreferences) {
        lensOn = p.getBoolean(Prefs.LENS_ON, true)
        lensStyle = p.getString(Prefs.LENS_STYLE, Prefs.LENS_MAIN) ?: Prefs.LENS_MAIN
        lensTint = p.getInt(Prefs.LENS_TINT, 50).coerceIn(0, 100) / 100f
        lensColor = p.getInt(Prefs.LENS_COLOR, CameraLens.DEFAULT_COLOR)
        lensSize = p.getInt(Prefs.LENS_SIZE, 100).coerceIn(50, 100) / 100f
        fillColor = p.getInt(Prefs.ISLAND_COLOR, Color.BLACK)
        accent = p.getInt(Prefs.ISLAND_ACCENT, Color.WHITE)
        if (p.getBoolean(Prefs.ISLAND_ACCENT_AUTO, false)) AppTheme.fromWallpaper(context)?.let { accent = AppTheme.lighten(it, 0.25f) }
        artTheme = p.getBoolean(Prefs.ART_THEME, true)
        PanelStyle.apply(p)
        showArt = p.getBoolean(Prefs.SHOW_ART, true)
        recordScale = p.getInt(Prefs.RECORD_SIZE, 100) / 100f
        glass = p.getBoolean(Prefs.ISLAND_GLASS, true)
        refraction = p.getInt(Prefs.ISLAND_REFRACTION, 50) / 100f
        bigPunchPx = p.getInt(Prefs.BIG_PUNCH, 0) * dp / 2f
        calibrating = p.getBoolean(Prefs.CALIBRATING, false)
        bigMain = p.getBoolean(Prefs.BIG_MAIN, false)
        black.color = fillColor

        val speed = Prefs.speed(p, Prefs.ISLAND_SPEED)
        val k = speed * speed
        fun d(base: Float) = Prefs.damping(p, Prefs.ISLAND_BOUNCE, base)
        // Drops of liquid, so bouncier than the pill, but settled after one soft overshoot: at
        // 0.6 bounce they used to wobble four or five times. The Bounciness slider still goes there.
        fun tune(s: Spring, response: Float, bounce: Float) {
            s.stiffness = Motion.stiffness(response) * k
            s.dampingRatio = d(Motion.dampingRatio(bounce))
        }
        val play = p.getInt(Prefs.ISLAND_SPLIT_PLAY, 70) / 100f
        punches.configure(play, p.getInt(Prefs.ISLAND_SPLIT_STRETCH, 65) / 100f, ::tune)
        tune(energy, 0.35f, 0f)
        tune(discWobble, 0.3f, 0.6f + 0.1f * play)
        tune(discR, 0.44f, 0.38f)
        tune(discY, 0.46f, 0.36f)
        pill.applySprings(speed, ::d)
        pill.fill = fillColor
        pill.accent = accent
        pill.artTheme = artTheme
        pill.showArt = showArt
        // The pill stays pure black so it reads as part of the camera (user request).
        pill.glass = false
        pill.refraction = refraction
        pill.flashMs = p.getInt(Prefs.EV_DURATION, 4) * 1000L
        pill.restW = p.getInt(Prefs.PILL_WIDTH, 104) * dp
        pill.heightScale = p.getInt(Prefs.PILL_HEIGHT, 100) / 100f
        pill.offX = p.getInt(Prefs.PILL_X, 0) * dp
        pill.offY = p.getInt(Prefs.PILL_Y, 0) * dp
        notchStyle = Prefs.notch(p)
        notchW = p.getInt(Prefs.NOTCH_WIDTH, Prefs.NOTCH_WIDTH_DEFAULT) * dp
        notchH = p.getInt(Prefs.NOTCH_HEIGHT, Prefs.NOTCH_HEIGHT_DEFAULT) * dp
        notchRound = p.getInt(Prefs.NOTCH_ROUND, 50) / 100f
        hang()
        pill.splitOn = p.getBoolean(Prefs.ISLAND_SPLIT, true)
        pill.setSplit(p.getInt(Prefs.ISLAND_SPLIT_STRETCH, 65) / 100f, p.getInt(Prefs.ISLAND_SPLIT_GAP, 7) * dp, p.getInt(Prefs.ISLAND_SPLIT_PLAY, 70) / 100f, p.getInt(Prefs.ISLAND_DOT_SIZE, 100) / 100f)
        pill.dotsForAll = p.getBoolean(Prefs.ISLAND_DOT_ALL, true)
        pill.retarget()
        onGeometryChanged()
        invalidate()
    }

    private var notchStyle = false
    private var notchW = 0f
    private var notchH = 0f
    private var notchRound = 0.5f

    /**
     * How the pill meets the top edge. A pill floating under a U-shaped cutout would hang on a stem,
     * so there it grows out of the edge, the way the notch does, at the pill's own size.
     */
    private fun hang() {
        val u = uShape && !notchStyle && corner == 0
        val was = pill.notch
        pill.notch = notchStyle || u
        pill.notchW = if (u) pill.restW else notchW
        pill.notchH = if (u) (punchY + visualR + 4.5f * dp) * pill.heightScale else notchH
        pill.notchRound = if (u) 1f else notchRound
        if (was != pill.notch) pill.retarget()
    }

    private fun accentColor(): Int {
        val art = media.art
        return if (artTheme && art != null) ArtColor.of(art) else accent
    }

    // ---- state -------------------------------------------------------------------------------

    fun setActive(show: Boolean) {
        if (show == active) return
        active = show
        placePunches()
        punches.show(show)
        if (show) {
            if (phase == Phase.HIDDEN) phase = Phase.COLLAPSED
        } else {
            if (phase == Phase.OPENING || phase == Phase.OPEN) close()
        }
        onTargetsChanged?.invoke()
        kick()
    }

    /** The punch as drawn, covering the real one's anti-aliased rim (and the bigger rings). */
    private val mainR get() = visualR * mainScale + 0.5f * dp
    private fun placePunches() = punches.place(punchX, punchY, mainR, sideRadius, sideDistance, corner, uShape)

    /** Where the camera and its side punches can be, with room for their wobble. */
    fun around(out: RectF) {
        val near = visualR * 4f + 18f * dp
        val far = near + sideDistance
        val y = visualR * 1.8f
        out.set(
            punchX - (if (corner > 0) far else near), punchY - y,
            punchX + (if (corner < 0) far else near), punchY + y,
        )
    }

    /** Re-applies targets after the punch geometry changed. */
    fun onGeometryChanged() {
        placePunches()
        hang()
        pill.follow(corner)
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
        if (phase == Phase.COLLAPSED) discY.snapTo(punchY)
        discDetached = false
        phase = Phase.OPENING
        punches.bulge(5f)
        // A dark drop pushes out of the camera hole, stretches into a teardrop, pinches off and
        // drops into place while it swells into the record; the record's colour fades in last.
        discR.target = discRadius
        discY.target = separatedY
        onTargetsChanged?.invoke()
        kick()
    }

    fun close() {
        if (phase != Phase.OPENING && phase != Phase.OPEN) return
        phase = Phase.CLOSING_MERGE
        discDetached = false
        // Reverse: it darkens, rises, necks into the hole and gets swallowed.
        discY.target = punchY
        discR.target = 0f
        onTargetsChanged?.invoke()
        kick()
    }

    /** 0 while the drop is still at the hole, 1 once it has settled below (drives the colour). */
    private fun reveal(): Float {
        val travel = separatedY - punchY
        if (travel <= 0f) return 1f
        val t = ((discY.value - punchY) / travel).coerceIn(0f, 1.2f)
        val x = ((t - 0.45f) / 0.5f).coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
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
        phase == Phase.OPEN && hypot(x - discCenterX, y - discY.value) < discRadius + 8f * dp

    /** While the finger scrubs the rim: the position shown (0..1), else -1. */
    var scrub = -1f
        set(v) {
            field = v
            invalidate()
        }

    /**
     * The song position under ([x], [y]) when it is on the record's rim (its outer band and the
     * progress ring), measured clockwise from the top; null elsewhere.
     */
    fun rimFraction(x: Float, y: Float): Float? {
        if (phase != Phase.OPEN) return null
        val dx = x - discCenterX
        val dy = y - discY.value
        val d = hypot(dx, dy)
        if (d < discRadius * 0.7f || d > discRadius + 20f * dp) return null
        val a = kotlin.math.atan2(dx.toDouble(), (-dy).toDouble())
        return (((a / (2 * Math.PI)) + 1.0) % 1.0).toFloat()
    }

    fun hitMain(x: Float, y: Float) = hypot(x - punchX, y - punchY) < punchR * 1.7f

    /** Where the two side punches rest. */
    private val leftX get() = punchX + punches.left.let { it.way * (sideDistance + it.further) }
    private val rightX get() = punchX + punches.right.let { it.way * (sideDistance + it.further) }

    fun hitLeft(x: Float, y: Float) =
        active && hypot(x - leftX, y - punchY) < sideRadius * 1.9f

    fun hitRight(x: Float, y: Float) =
        active && hypot(x - rightX, y - punchY) < sideRadius * 1.9f

    private val touchTmp = Rect()

    /** The area the touch window should cover, empty when nothing can be tapped. */
    fun touchRect(out: Rect) {
        if (!active || phase == Phase.HIDDEN) {
            out.setEmpty()
            pill.touchRect(out)
            return
        }
        val pad = 10f * dp
        var left = minOf(leftX, punchX) - sideRadius - pad
        var right = maxOf(rightX, punchX) + sideRadius + pad
        var bottom = punchY + punchR + pad
        if (isDiscOpen) {
            left = minOf(left, discRestX - discRadius - pad)
            right = maxOf(right, discRestX + discRadius + pad)
            bottom = separatedY + discRadius + pad
        }
        out.set(left.toInt(), (punchY - punchR - pad).toInt().coerceAtLeast(0), right.toInt(), bottom.toInt())
        val p = touchTmp
        pill.touchRect(p)
        if (!p.isEmpty) out.union(p)
    }

    // ---- frame loop --------------------------------------------------------------------------

    private var running = false
    private var lastFrameNanos = 0L
    private val frameCallback = Choreographer.FrameCallback { onFrame(it) }

    /** True while the next frame is a delayed "ambient" one (see [onFrame]). */
    private var throttled = false

    fun kick() {
        if (running) {
            // Something real started moving while the loop idles at the ambient rate: go back to
            // every frame now, not after the delay.
            if (throttled) {
                throttled = false
                Choreographer.getInstance().removeFrameCallback(frameCallback)
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
            return
        }
        running = true
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun onFrame(now: Long) {
        throttled = false
        // A crash here takes the whole accessibility service down (and the phone may then switch
        // it off). One bad frame is logged and skipped instead.
        val next = try {
            frame(now)
        } catch (t: RuntimeException) {
            CoreLog.error(context, "island frame", t)
            0
        }
        when (next) {
            FRAME_NEXT -> Choreographer.getInstance().postFrameCallback(frameCallback)
            FRAME_AMBIENT -> {
                throttled = true
                Choreographer.getInstance().postFrameCallbackDelayed(frameCallback, AMBIENT_FRAME_MS)
            }
            else -> running = false
        }
    }

    private fun firstFrameDt(): Float {
        val hz = display?.refreshRate ?: 60f
        return 1f / hz.coerceIn(30f, 144f)
    }

    /**
     * Without a finger on the glass the display drops to 60 Hz or less, and that is when most of
     * this plays: a dot leaving the pill, a card closing. Ask for the full rate while it moves.
     */
    private var fast = false
    private fun fullSpeed(on: Boolean) {
        if (Build.VERSION.SDK_INT < 35 || on == fast) return
        fast = on
        requestedFrameRate = if (on) REQUESTED_FRAME_RATE_CATEGORY_HIGH else REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
    }

    /** Steps one frame; returns [FRAME_NEXT], [FRAME_AMBIENT] or 0 (stop). */
    private fun frame(now: Long): Int {
        // The first frame of a motion steps one real frame: at 120 Hz a fixed 1/60 s made every
        // animation lurch forward on its first frame (twice the time of the frames after it).
        val dt = if (lastFrameNanos == 0L) firstFrameDt() else ((now - lastFrameNanos) / 1e9f).coerceIn(0f, 1f / 20f)
        lastFrameNanos = now
        clock += dt
        updateFaces()

        var moving = punches.step(dt) or energy.step(dt) or discWobble.step(dt) or discR.step(dt) or discY.step(dt)
        if (pill.step(dt)) moving = true
        when (phase) {
            Phase.OPENING -> {
                // The radius lags the drop a little at first, so it leaves as a small dark bead.
                if (discY.value - punchY > (separatedY - punchY) * 0.8f) phase = Phase.OPEN
                moving = true
            }
            Phase.CLOSING_MERGE, Phase.CLOSING_SHRINK -> {
                if (discR.value < 1f && abs(discY.value - punchY) < punchR) {
                    discR.snapTo(0f)
                    discY.snapTo(punchY)
                    phase = if (active) Phase.COLLAPSED else Phase.HIDDEN
                    punches.bulge(10f)
                    onTargetsChanged?.invoke()
                }
                moving = true
            }
            Phase.OPEN -> Unit
            Phase.COLLAPSED -> if (!active && punches.isGone) {
                phase = Phase.HIDDEN
                onTargetsChanged?.invoke()
            }
            Phase.HIDDEN -> Unit
        }

        // Perf (2026-12-06): these used to keep the loop at full display rate (120 Hz on the
        // test phone) for as long as music played, redrawing a full-width overlay for three bars.
        // Springs and the spinning record still get every frame; the meter, the recording dot
        // and the pill's clock/meter tick at ~40 fps, which reads the same and costs a third.
        val playing = media.isPlaying
        if (playing && discR.value > 1f) {
            rotation = (rotation + dt * 90f) % 360f
            moving = true
        }
        // The progress ring only moves while the song plays (it used to spin the loop when paused).
        if (phase == Phase.OPEN && (playing || scrub >= 0f)) moving = true
        var ambient = false
        if (playing && !punches.isGone) ambient = true // level meter
        if (sides == Sides.ACTION && action == ACTION_RECORD && !punches.isGone) ambient = true // pulsing dot
        if (pill.ticking) ambient = true

        fullSpeed(moving)
        invalidate()
        return when {
            moving -> FRAME_NEXT
            ambient -> FRAME_AMBIENT
            else -> 0
        }
    }

    /** A new screen capture frame: redraw while the pill shows see-through glass. */
    private val onFrame: () -> Unit = { if (pill.liveGlass) invalidate() }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        CaptureHub.addListener(onFrame)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        CaptureHub.removeListener(onFrame)
        pill.releaseCapture()
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        running = false
        throttled = false
    }

    // ---- drawing -----------------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        if (!portrait) return
        if (phase == Phase.HIDDEN && punches.isGone && discR.value <= 0f && bigPunchPx <= 0f && !bigMain && !pill.isVisible && !calibrating) return
        val saved = canvas.save()
        try {
            drawIsland(canvas)
        } catch (t: RuntimeException) {
            // Same as the frame loop: a bad frame must not kill the service.
            CoreLog.error(context, "island draw", t)
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    private fun drawIsland(canvas: Canvas) {
        getLocationOnScreen(loc)
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())

        val px = punchX
        val py = punchY
        val pr = mainR
        if (hasCamera || !pill.notch) punches.draw(canvas, black)

        // The record.
        val dr = discR.value.coerceAtLeast(0f)
        val dy = discY.value
        val dx = discCenterX
        if (dr > 0.5f) {
            val maxD = pr + dr + gap * 0.75f
            // Squash and stretch along the motion.
            val stretch = (discY.velocity / 3500f).coerceIn(-0.16f, 0.16f)
            val sy = 1f + abs(stretch) - discWobble.value * 0.8f
            val sx = 1f - abs(stretch) * 0.6f + discWobble.value
            // Coming in at an angle, the neck would show past the narrower sides.
            val neckR = if (corner == 0) dr else dr * minOf(sx, sy, 1f)
            val opening = phase == Phase.OPENING || phase == Phase.OPEN
            if (!(opening && discDetached)) {
                if (Metaball.bridge(bridge, px, py, pr, dx, dy, neckR, maxD, v = 0.6f)) {
                    canvas.drawPath(bridge, black)
                } else if (opening && dy > py + pr) {
                    discDetached = true
                    discWobble.velocity -= 2.6f
                    punches.bulge(-4f)
                }
            }
            oval.set(dx - dr * sx, dy - dr * sy, dx + dr * sx, dy + dr * sy)
            canvas.drawOval(oval, black)
        }

        // Punches stay pure flat black (user feedback 2026-11-30): no rim, no highlight. The
        // fluid glass setting only dresses the pill.

        drawFace(canvas, punches.left)
        drawFace(canvas, punches.right)
        if (dr > discRadius * 0.3f) drawRecord(canvas, dx, dy, dr)

        // The pill (pill style and live events) sits on top of everything.
        pill.draw(canvas)

        if (calibrating) drawCalibrationGuide(canvas, px, py)
    }

    /**
     * While calibrating: a bright ring on the edge of BetterUi's punch and a crosshair on its
     * centre, so it can be lined up with the real camera hole even on a black background.
     */
    private fun drawCalibrationGuide(canvas: Canvas, px: Float, py: Float) {
        stroke.strokeWidth = 1.5f * dp
        // The drawn punch (real size plus the bigger ring).
        stroke.color = 0xFF30D158.toInt()
        canvas.drawCircle(px, py, visualR + 0.5f * dp, stroke)
        if (uShape) {
            CameraHole.neck(bridge, px, py, visualR + 0.5f * dp)
            canvas.drawPath(bridge, stroke)
        }
        // The calibrated real punch, when the bigger ring is on.
        if (bigPunchPx > 0f) {
            stroke.color = 0xFFFF9F0A.toInt()
            canvas.drawCircle(px, py, punchR, stroke)
        }
        stroke.color = 0xFFFF375F.toInt()
        val arm = visualR + 10f * dp
        canvas.drawLine(px - arm, py, px - visualR - 2f * dp, py, stroke)
        canvas.drawLine(px + visualR + 2f * dp, py, px + arm, py, stroke)
        canvas.drawLine(px, py + visualR + 2f * dp, px, py + arm, stroke)
    }


    /** What belongs in the side punches now. While they go in they keep what they had. */
    private fun updateFaces() {
        energy.target = if (media.isPlaying) 1f else 0f
        if (!active) return
        val e = glance ?: liveGlance
        val l: Face
        val r: Face
        when {
            e != null -> {
                l = Face(Face.Kind.EVENT, e = e)
                r = l
            }
            // The "always out" punches with nothing going on: still camera lenses, or plain black
            // holes if the user turned them off.
            sides == Sides.IDLE -> {
                l = Face(Face.Kind.LENS)
                r = l
            }
            else -> {
                l = Face(Face.Kind.ART, art = media.art.takeIf { showArt })
                r = if (sides == Sides.ACTION) Face(Face.Kind.ACTION, action = action) else Face(Face.Kind.METER)
            }
        }
        for ((s, f) in arrayOf(punches.left to l, punches.right to r)) {
            if (s.face.set(f, cut = s.split.amount < 0.2f)) s.split.poke()
        }
    }

    private fun drawFace(canvas: Canvas, s: Punches.Side) {
        val split = s.split
        val a = CoreUi.seg(split.amount, 0.25f, 0.85f)
        if (a <= 0.01f) return
        val way = s.way
        val x = punches.centre(s)
        val y = split.cy
        val r = split.r
        s.face.draw(canvas, x, y, r, a) { c, f, fade ->
            c.save()
            // It rolls out of the camera like a wheel. Lenses are part of the phone: never moved.
            if (f.kind != Face.Kind.LENS) {
                c.translate(split.lag * way, 0f)
                c.rotate((if (f.kind == Face.Kind.ART) -160f else -60f) * split.roll * way, x, y)
            }
            when (f.kind) {
                Face.Kind.EVENT -> f.e?.let { if (s === punches.left) drawEventIcon(c, it, x, y, r, fade) else drawEventState(c, it, x, y, r, fade) }
                Face.Kind.LENS -> if (lensOn) lens.draw(c, x, y, r, fade, lensStyle, lensTint, lensColor, lensSize)
                Face.Kind.ART -> drawArt(c, f.art, x, y, r, fade)
                Face.Kind.METER -> drawMeter(c, x, y, r, fade)
                Face.Kind.ACTION -> drawAction(c, f.action, x, y, r, fade)
            }
            c.restore()
        }
    }

    /** Album art inside the "lens". */
    private fun drawArt(canvas: Canvas, art: Bitmap?, x: Float, y: Float, r: Float, fade: Float) {
        if (art == null || art.isRecycled) {
            stroke.color = Color.argb((60 * fade).toInt(), 255, 255, 255)
            stroke.strokeWidth = r * 0.12f
            canvas.drawCircle(x, y, r * 0.55f, stroke)
            return
        }
        val ar = r * 0.78f
        clip.reset()
        clip.addCircle(x, y, ar, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        bitmapPaint.alpha = (255 * fade).toInt()
        oval.set(x - ar, y - ar, x + ar, y + ar)
        canvas.drawBitmap(art, null, oval, bitmapPaint)
        canvas.restore()
    }

    /** A small level meter; it sinks to three dots when paused. */
    private fun drawMeter(canvas: Canvas, x: Float, y: Float, r: Float, fade: Float) {
        white.color = accentColor()
        white.alpha = (255 * fade).toInt()
        val barW = r * 0.18f
        for (i in 0..2) {
            val live = 0.35f + 0.45f * abs(sin(clock * (5f + i * 1.7f) + i * 1.3f))
            val h = r * (0.22f + (live - 0.22f) * energy.value.coerceIn(0f, 1f))
            val cx = x + (i - 1) * barW * 1.7f
            oval.set(cx - barW / 2f, y - h / 2f, cx + barW / 2f, y + h / 2f)
            canvas.drawRoundRect(oval, barW / 2f, barW / 2f, white)
        }
        white.color = Color.WHITE
    }

    /** The running thing in the right punch: a lit torch, or a pulsing red recording dot. */
    private fun drawAction(canvas: Canvas, action: Int, x: Float, y: Float, r: Float, fade: Float) {
        when (action) {
            ACTION_TORCH -> {
                white.color = Color.rgb(255, 244, 214)
                white.alpha = (255 * fade).toInt()
                Glyphs.draw(canvas, Glyphs.TORCH, x, y, r * 1.05f, white)
            }
            ACTION_RECORD -> {
                val pulse = 0.75f + 0.25f * abs(sin(clock * 3f))
                white.color = Color.rgb(255, 59, 48)
                white.alpha = (255 * fade * pulse).toInt()
                canvas.drawCircle(x, y, r * 0.38f, white)
                stroke.strokeWidth = r * 0.1f
                stroke.color = Color.argb((150 * fade).toInt(), 255, 255, 255)
                canvas.drawCircle(x, y, r * 0.6f, stroke)
            }
        }
        white.color = Color.WHITE
    }

    private fun drawRecord(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val detail = reveal() * ((r / discRadius - 0.3f) / 0.5f).coerceIn(0f, 1f)
        if (detail <= 0.01f) return

        canvas.save()
        canvas.rotate(rotation, cx, cy)
        // The vinyl takes its tint from the album art, kept dark, like a real coloured record.
        val art = media.art.takeIf { showArt }
        if (art != null) {
            clip.reset()
            clip.addCircle(cx, cy, r, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
            bitmapPaint.alpha = (255 * detail).toInt()
            oval.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawBitmap(art, null, oval, bitmapPaint)
            black.alpha = (175 * detail + 80 * (1f - detail)).toInt().coerceAtMost(255)
            canvas.drawCircle(cx, cy, r, black)
            black.alpha = 255
            canvas.restore()
        }
        // Grooves.
        stroke.strokeWidth = 0.8f * dp
        for (i in 0..5) {
            stroke.color = Color.argb((26 * detail).toInt(), 255, 255, 255)
            canvas.drawCircle(cx, cy, r * (0.47f + i * 0.085f), stroke)
        }
        // Label: the album art.
        val lr = r * 0.36f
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
            black.color = fillColor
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
        black.color = fillColor

        // Progress ring just outside the record.
        val scrubbing = scrub >= 0f
        val progress = if (scrubbing) scrub else media.progress()
        if (progress >= 0f) {
            val rr = r + 5f * dp
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr)
            stroke.strokeWidth = if (scrubbing) 4f * dp else 2.5f * dp
            stroke.strokeCap = Paint.Cap.ROUND
            stroke.color = Color.argb((50 * detail).toInt(), 255, 255, 255)
            canvas.drawCircle(cx, cy, rr, stroke)
            val ac = accentColor()
            stroke.color = Color.argb((230 * detail).toInt(), Color.red(ac), Color.green(ac), Color.blue(ac))
            canvas.drawArc(oval, -90f, 360f * progress, false, stroke)
            stroke.strokeCap = Paint.Cap.BUTT
            if (scrubbing) {
                // The thumb under the finger.
                val a = Math.toRadians(360.0 * progress - 90.0)
                white.color = Color.WHITE
                white.alpha = (255 * detail).toInt()
                canvas.drawCircle(cx + (rr * kotlin.math.cos(a)).toFloat(), cy + (rr * kotlin.math.sin(a)).toFloat(), 7f * dp, white)
                white.alpha = 255
            }
        }

        // Paused: a play mark on the label.
        if (!media.isPlaying) {
            white.alpha = (230 * detail).toInt()
            Glyphs.draw(canvas, Glyphs.PLAY, cx, cy, r * 0.42f, white)
            white.alpha = 255
        }
    }

    companion object {
        /** -1 for a camera at the left of a screen [width] wide, 1 at the right, 0 in the middle. */
        fun cornerOf(x: Float, width: Int) = if (x < width * 0.3f) -1 else if (x > width * 0.7f) 1 else 0

        const val ACTION_NONE = 0
        const val ACTION_TORCH = 1
        const val ACTION_RECORD = 2

        private const val FRAME_NEXT = 1
        private const val FRAME_AMBIENT = 2
        /** Delay before an ambient-only frame: about 40 fps on a 120 Hz panel, 30 fps on 60 Hz. */
        private const val AMBIENT_FRAME_MS = 16L
    }
}
