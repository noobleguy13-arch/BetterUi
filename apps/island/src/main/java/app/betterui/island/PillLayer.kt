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
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.view.MotionEvent
import android.view.VelocityTracker
import android.os.SystemClock
import android.text.TextUtils
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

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

    // Motion 3.0 (2026-12-23). Tuned in tuneSprings(): opening is lively (the height lands a touch
    // after the width, so it reads as one liquid shape), closing is tighter so it snaps home
    // without wobbling around the camera, and only a finger's throw gets a real overshoot.
    private val w = Spring(0f, stiffness = 300f, dampingRatio = 0.62f, epsilon = 0.3f)
    private val h = Spring(0f, stiffness = 340f, dampingRatio = 0.66f, epsilon = 0.3f)
    private val fade = Spring(0f, stiffness = 460f, dampingRatio = 1f, epsilon = 0.01f)
    /** The outgoing content, blurring out while the new one blurs in. */
    private val leave = Spring(0f, stiffness = 900f, dampingRatio = 1f, epsilon = 0.01f)
    private var leaving: Content? = null
    /** Icon pop: 0 -> 1 with overshoot each time new content arrives (drives scale and colour). */
    private val pop = Spring(1f, stiffness = 520f, dampingRatio = 0.48f, epsilon = 0.004f)
    private var speedK = 1f
    private var dampingFn: (Float) -> Float = { it }
    private var opening = true
    /** The motion under way was thrown by a finger: it may overshoot more. */
    private var thrown = false

    /** Everything running, most important first; the first has the pill and the rest get dots (see [LiquidSplit]). */
    private var lives: List<IslandEvent> = emptyList()
    private var musicLive = false
    /** Things that are simply on (torch, charger, recording) or just came in; never ahead of [lives] and music. */
    private var extras: List<IslandEvent> = emptyList()
    /** Toggles that pass by as a dot while the pill is busy, and when each goes again. */
    private val moments = LinkedHashMap<String, Pair<IslandEvent, Long>>()
    private var flash: IslandEvent? = null
    private var flashUntil = 0L
    private var expanded = false
    /** Live events the user swiped away (keys); they stay hidden while they last. */
    private val dismissed = HashSet<String>()

    /**
     * The pill in pieces: whatever else is going on sits in small dots that break off its right
     * end, one per event. [content] is what a dot is showing; it finishes going in first.
     */
    private class Dot(dp: Float) {
        val split = LiquidSplit(dp)
        var content: Content? = null
        val node by lazy(LazyThreadSafetyMode.NONE) { RenderNode("islandDot") }
    }
    private val dots = List(MAX_DOTS) { Dot(dp) }
    /** The dots that are out, nearest to the pill first. */
    private val row = ArrayList<Dot>()
    var splitOn = true
    private var play = 0f
    fun setSplit(stretch: Float, gap: Float, play: Float, size: Float) {
        this.play = play
        for (d in dots) d.split.let {
            it.play = play
            // Beside a notch a dot as tall as the notch would touch the screen's edge.
            it.size = if (notch) size * 0.8f else size
            // The pill recoils from the snap, both ends, and jiggles back.
            it.onSnap = { w.velocity -= 170f * dp * play }
            it.tune(::tune)
            it.stretch = stretch
            it.gap = gap
        }
    }
    /** As many as fit before the status icons (or the clock, about the last quarter of the screen). */
    private val dotRoom: Int
        get() = if (roomy) ((host.width * 0.8f - host.punchX - compactW / 2f) / dots[0].split.pitch(compactH)).toInt().coerceIn(1, MAX_DOTS)
        else ((host.width * 0.77f - (if (cam == 0) host.punchX + pr + 5f * dp else mx(host.punchX) + kept)) / dots[0].split.pitch(compactH)).toInt().coerceIn(1, MAX_DOTS)
    private val ends = RectF()
    private val anyOut get() = row.isNotEmpty()
    /** What belongs in the dots now. */
    private var wants: List<Content> = emptyList()
    /** Moved to the front by a tap on its dot. */
    private var focus: String? = null
    private var swapping: Dot? = null
    /** The whole pill shows for this long (s) before it breaks, so its text can be read. */
    private var hold = SPLIT_HOLD_S
    private var demo: List<Content>? = null
    /** 0 while an app is on its way in (see [AppPour]): the pill waits empty, 1 otherwise. */
    private val veil = Spring(1f, epsilon = 0.01f)
    /** The user's Speed, for what has to keep in step with the pill. */
    val pace get() = sqrt(speedK)
    private var shown: Content? = null
    private var clock = 0f

    // Look, set by the island from the settings.
    var fill = Color.BLACK
    var accent = Color.WHITE
    /** The player takes the cover's colours. */
    var artTheme = true
    var showArt = true
    var glass = false
    var refraction = 0.5f
    var flashMs = 4000L
    /** Setting: toggles get a dot too while the pill is busy. */
    var dotsForAll = true
    /** Pill style with "always show": an empty pill rests around the camera. */
    var restPill = false
        set(v) {
            if (field == v) return
            field = v
            retarget()
        }

    /**
     * The flashlight card is open where the pill is. The two are windows of their own, so the pill
     * would stick out from behind the card: it folds into the camera instead, and what it showed
     * comes back when the card is gone.
     */
    var covered = false
        set(v) {
            if (field == v) return
            field = v
            // Came in while the card was folding away: it opens as it would have.
            if (!v && flash?.kind?.let { it != IslandEvent.Kind.SYSTEM } == true) expanded = true
            retarget()
        }
    /** Resting pill length (px), height scale, and nudge from the camera (px). */
    var restW = 0f
    var heightScale = 1f
    var offX = 0f
    var offY = 0f

    private val motion = PlayerMotion()
    private val backdrop = ArtBackdrop()
    /** How open the card being drawn is; its rows come in one after another with it. */
    private var openNow = 1f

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

    /**
     * Notch style: the same body and motion, hung from the screen's top edge. Its size is its own
     * ([notchW], [notchH]) instead of the camera's; put away, it slides up into the edge.
     */
    var notch = false
    var notchW = 0f
    var notchH = 0f
    /** How round its lower corners are, 0..1. */
    var notchRound = 0.5f
    /** A wide screen: the dots hang beside the notch, which keeps its shape. */
    private val roomy get() = notch && host.width >= 600f * dp
    /** The middle of the small island's row. */
    private val midY get() = if (notch) compactH / 2f else host.punchY
    /** The size it goes to with nothing to show. */
    private val homeW get() = if (notch) restWidth * 0.7f else pr * 2f
    private val homeH get() = if (notch) 0f else pr * 2f

    private val pr get() = if (notch && !host.hasCamera) 4f * dp else host.visualR
    private val compactH get() = if (notch) maxOf(notchH, if (host.hasCamera) host.punchY + pr + 3f * dp else 0f) else (pr * 2f + 9f * dp) * heightScale
    private val restWidth get() = if (notch) notchW.coerceIn(compactH, maxOf(compactH, host.width - 90f * dp)) else maxOf(restW, compactH)
    private val compactW get() = if (notch) maxOf(restWidth + 28f * dp, pr * 2f + 2f * maxOf(compactH + 14f * dp, 64f * dp))
    else if (cam == 0) pr * 2f + 2f * maxOf(compactH + 14f * dp, 64f * dp) else compactH / 2f + kept + 48f * dp

    // A camera in a corner: it sits in the pill's round end, and the pill grows from there into
    // the screen. Everything beside it goes on that one side.
    private val cam get() = host.corner
    /** Mirrors [x] for a camera at the top right, so all the maths can be for one at the top left. */
    private fun mx(x: Float) = if (cam > 0) host.width - x else x
    /** From the camera's centre to past the cover or icon beside it, which stays when the pill parts. */
    private val kept get() = pr + CAM_ROOM * dp + compactH
    /** What the camera takes off the pill's left and right end, for what is on show in it. */
    private val inL get() = if (notch) notchIn else if (cam < 0) host.punchX + pr + CAM_ROOM * dp - rect.left else 0f
    private val inR get() = if (notch) notchIn else if (cam > 0) rect.right - (host.punchX - pr - CAM_ROOM * dp) else 0f

    /** Keeps what is at the ends of a small notch out of its round corners. */
    private val notchIn get() = 2f * dp + compactH * 0.25f * notchRound

    /** The body's corners now; a notch's are only its lower two. */
    private fun roundOf(body: RectF): Float {
        if (!notch) return minOf(body.height() / 2f, cornerR(body))
        val open = ((body.height() - compactH) / (60f * dp)).coerceIn(0f, 1f)
        return lerp(compactH * 0.7f * notchRound, 34f * dp, open).coerceIn(0f, body.height())
    }

    /** What is painted for [body]: a notch's upper corners and rim are above the screen. */
    private fun skinOf(body: RectF, radius: Float): RectF {
        if (!notch) return body
        skin.set(body)
        skin.top -= radius + 2f * dp
        return skin
    }
    private val skin = RectF()

    /** The two inward curves between a notch and the screen's edge, [k] of their full size. */
    private fun shoulders(out: Path, body: RectF, k: Float) {
        val e = minOf(9f * dp, compactH * 0.3f, body.height() / 2f) * k
        if (e < 0.5f) return
        val t = body.top
        // A pixel into the body, so no seam shows between the two.
        out.moveTo(body.left - e, t)
        tmp.set(body.left - 2f * e, t, body.left, t + 2f * e)
        out.arcTo(tmp, -90f, 90f, false)
        out.lineTo(body.left + 1f, t + e)
        out.lineTo(body.left + 1f, t)
        out.close()
        out.moveTo(body.right + e, t)
        tmp.set(body.right, t, body.right + 2f * e, t + 2f * e)
        out.arcTo(tmp, -90f, -90f, false)
        out.lineTo(body.right - 1f, t + e)
        out.lineTo(body.right - 1f, t)
        out.close()
    }
    private val shoulderPath = Path()

    /** The camera moved to another corner (setting). */
    fun follow(corner: Int) {
        if (corner == lastCorner) return
        lastCorner = corner
        for (d in dots) d.split.flip = corner > 0
        retarget()
    }
    private var lastCorner = 0

    /** Left and right of a pill [ww] wide with its camera in a corner, for one at the left ([mx]). */
    private fun span(out: RectF, ww: Float, nudge: Float) {
        val x = mx(host.punchX)
        val open = CoreUi.seg(ww, compactW, expandedW)
        val edge = minOf(11f * dp, (host.width - ww) / 2f)
        val left = lerp(x - minOf(ww, compactH) / 2f + nudge, edge, open)
        out.left = minOf(left, x - pr)
        out.right = out.left + ww
    }

    private fun mirror(out: RectF) {
        if (cam <= 0) return
        val l = out.left
        out.left = host.width - out.right
        out.right = host.width - l
    }

    /** A card's corners, less round where they would leave a camera in one of them uncovered. */
    private fun cornerR(card: RectF): Float {
        val most = 34f * dp
        if (cam == 0) return most
        val a = if (cam < 0) host.punchX - card.left else card.right - host.punchX
        val b = host.punchY - card.top
        val c = pr + 2f * dp
        val s = a + b - c
        val q = s * s - (a * a + b * b - c * c)
        return (s + sqrt(q.coerceAtLeast(0f))).coerceIn(minOf(compactH / 2f, most), most)
    }
    private val expandedW get() = (host.width.coerceAtLeast(1) - 22f * dp).let { if (notch) maxOf(minOf(it, 420f * dp), compactW) else it }
    /**
     * A system toggle (Wi-Fi, torch, DND...) is a "glance": a wide compact pill with the icon and
     * name left of the camera and the state right of it, the way the iOS island and One UI 9's
     * Now Bar report a switch. No big card for a one-word message.
     */
    private val glanceW get() = if (notch) maxOf(minOf(host.width - 40f * dp, pr * 2f + 264f * dp), compactW + 20f * dp)
    else if (cam != 0) minOf(host.width.coerceAtLeast(1) - 40f * dp, compactH / 2f + pr + 210f * dp) else minOf(host.width.coerceAtLeast(1) - 40f * dp, pr * 2f + 2f * 132f * dp)
    private val glanceH get() = maxOf(compactH, 38f * dp)
    private fun isGlance(c: Content?) = !expanded && c is Content.Event && c.e === flash && c.e.kind == IslandEvent.Kind.SYSTEM
    private fun expandedH(c: Content) = if (cam != 0 && c is Content.Event) {
        // The icon goes under the camera, not beside it.
        compactH + 64f * dp + if (c.e.actions.isNotEmpty() && c.e.kind != IslandEvent.Kind.CHARGING) 50f * dp else 0f
    } else when (c) {
        // Camera row, art, scrubber, times, controls (the "DynamicI design" reference).
        Content.Music -> compactH + 186f * dp
        is Content.Event -> if (c.e.actions.isNotEmpty() && c.e.kind != IslandEvent.Kind.CHARGING) (if (notch) compactH + 112f * dp else 128f * dp)
        else (if (notch) compactH + 60f * dp else 86f * dp)
    }

    /** True while a live event or a flash is in the pill (music not counted). */
    val hasEvent get() = flash != null || lives.isNotEmpty()

    /** A card or a pop-up is open, or still folding. */
    val isOpen get() = expanded || h.value > compactH * 1.3f

    /** Told whenever what the pill shows changes. */
    var onContentChanged: (() -> Unit)? = null

    val isVisible get() = shown != null || if (notch) h.value > 0.5f else w.value > pr * 2f + 1f

    // ---- state -------------------------------------------------------------------------------

    fun setMusicLive(on: Boolean) {
        if (musicLive == on) return
        musicLive = on
        retarget()
    }

    fun setLives(events: List<IslandEvent>) {
        // A swiped-away live event stays away while it lasts; the next one (a new call, another
        // timer) shows again.
        forget(events, extras)
        // Something new takes the front, whatever was tapped there before.
        if (events.any { e -> lives.none { it.key == e.key } }) focus = null
        lives = events
        retarget()
    }

    fun setExtras(events: List<IslandEvent>) {
        if (events == extras) return
        forget(lives, events)
        extras = events
        retarget()
    }

    /** What the user put away may come back once it has ended. */
    private fun forget(a: List<IslandEvent>, b: List<IslandEvent>) {
        dismissed.retainAll { k -> a.any { it.key == k } || b.any { it.key == k } }
    }

    private val expireMoments = Runnable {
        val now = SystemClock.uptimeMillis()
        if (moments.values.removeAll { it.second <= now }) retarget()
    }

    fun flash(e: IslandEvent) {
        dismissed -= e.key
        // The pill is busy: a toggle passes by as a dot instead of taking the pill over.
        if (e.kind == IslandEvent.Kind.SYSTEM && dotsForAll && splitOn && flash == null && !expanded && ongoing().isNotEmpty()) {
            moments[e.key] = e to SystemClock.uptimeMillis() + flashMs
            host.postDelayed(expireMoments, flashMs + 30)
            retarget()
            return
        }
        val sameKey = flash?.key == e.key
        flash = e
        flashUntil = SystemClock.uptimeMillis() + flashMs
        // Toggles stay a glance; notifications and the rest open as a card.
        val open = e.kind != IslandEvent.Kind.SYSTEM
        if (open && !expanded) grabPlayerGlass()
        expanded = open
        // A repeat of the same toggle (Wi-Fi off, on, off) re-pops the icon in place.
        if (sameKey) { pop.snapTo(0f); pop.target = 1f }
        host.postDelayed({ expireFlash() }, flashMs + 30)
        retarget()
    }

    private fun expireFlash() {
        if (flash == null) return
        val left = flashUntil - SystemClock.uptimeMillis()
        if (left > 0L || dragging) {
            host.postDelayed({ expireFlash() }, if (left > 0L) left + 30 else 300L)
            return
        }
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

    /**
     * Swipe up: put it away. An open card folds; a pop-up goes; a live event (call, timer) hides
     * until it changes; music folds back to the side punches.
     */
    fun dismiss(byFinger: Boolean = false) {
        when {
            expanded -> { putAway(flash); expanded = false; flash = null }
            flash != null -> { putAway(flash); flash = null }
            shown is Content.Event -> dismissed += (shown as Content.Event).e.key
            // Nothing to put away (music): settle back from wherever the finger left it.
            else -> {
                if (byFinger) retarget(byFinger = true)
                return
            }
        }
        retarget(byFinger)
    }

    /** A notification that was swiped away or opened doesn't stay behind as a dot. */
    private fun putAway(e: IslandEvent?) {
        if (e?.kind == IslandEvent.Kind.NOTIFICATION) dismissed += e.key
    }

    /** What music is called in [expect]; events go by their key. */
    val musicId get() = MUSIC_ID
    val hasMusic get() = musicLive

    private fun idOf(c: Content) = if (c is Content.Event) c.e.key else MUSIC_ID

    /** What is going on, the one for the pill first. */
    private fun ongoing(): List<Content> {
        val all = demo ?: buildList {
            for (e in lives) if (e.key !in dismissed) add(Content.Event(e))
            if (musicLive) add(Content.Music)
            for (e in extras) if (e.key !in dismissed && !moments.containsKey(e.key)) add(Content.Event(e))
        }
        val list = all.sortedBy { if (idOf(it) == focus) 0 else 1 }.toMutableList()
        // What passes by must be seen: ahead of the other dots, but never in the pill itself.
        if (demo == null) list.addAll(minOf(1, list.size), moments.values.map { Content.Event(it.first) })
        return list
    }

    /** The app behind [id] is pouring in: it gets the pill, which stays empty until [arrive]. */
    fun expect(id: String) {
        focus = id
        veil.tune(0.12f, 0f)
        veil.target = 0f
        retarget()
    }

    /** It landed: the pill gulps and shows what came in. Safe to call twice. */
    fun arrive() {
        if (veil.target == 1f) return
        veil.tune(0.3f, 0f)
        veil.target = 1f
        pop.snapTo(0f)
        pop.target = 1f
        w.velocity += (170f + 190f * play) * dp
        h.velocity += (110f + 150f * play) * dp
        // Let it be read before anything else breaks off.
        hold = SPLIT_HOLD_S
        host.kick()
    }

    /** The last of the app went in: the wave runs through the pill. */
    fun gulp() {
        dots.last().split.swallow(through = !PanelStyle.islandGlassCompact)
        host.kick()
    }

    /** The island's silhouette now, in screen coordinates. */
    fun outline(out: Path) {
        bounds(tmpSelf)
        val r = roundOf(tmpSelf)
        out.addRoundRect(skinOf(tmpSelf, r), r, r, Path.Direction.CW)
        if (notch) shoulders(out, tmpSelf, if (PanelStyle.islandGlassCompact) 0f else 1f)
        for (d in dots) if (d.content != null) d.split.outline(out)
    }

    /** A tap on a dot: it goes back in and takes the pill, and what was there comes out as a dot. */
    private fun swap(d: Dot) {
        val c = d.content ?: return
        if (swapping != null) return
        val id = idOf(c)
        if (moments.remove(id) != null) {
            retarget()
            return
        }
        swapping = d
        d.split.poke()
        host.kick()
    }

    private fun dotAt(x: Float, y: Float): Dot? = row.filter { it.content != null && it.split.hit(x, y) }.minByOrNull { abs(it.split.cx - x) }

    /** Four made-up events that split, trade places and leave again, for the settings page. */
    fun demoSplit() {
        fun event(key: String, kind: IslandEvent.Kind, tint: Int, title: String) =
            Content.Event(IslandEvent(key, kind, null, tint, title, null, chronoBase = System.currentTimeMillis()))
        val timer = event("demo-timer", IslandEvent.Kind.TIMER, 0xFFFF9F0A.toInt(), tr(R.string.timer))
        val call = event("demo-call", IslandEvent.Kind.CALL, 0xFF34C759.toInt(), tr(R.string.call))
        val torch = Content.Event(IslandEvent("demo-torch", IslandEvent.Kind.SYSTEM, null, 0xFFFFD60A.toInt(), tr(R.string.torch), null, glyph = Symbols.FLASHLIGHT_ON))
        val charger = Content.Event(IslandEvent("demo-charge", IslandEvent.Kind.CHARGING, null, 0xFF30D158.toInt(), tr(R.string.charging), "72%", progress = 0.72f))
        demoSteps.forEach { host.removeCallbacks(it) }
        demoSteps = listOf(
            Runnable { focus = null; demo = listOf(timer); retarget() },
            Runnable { demo = listOf(call, timer); retarget() },
            Runnable { demo = listOf(call, timer, torch); retarget() },
            Runnable { demo = listOf(call, timer, torch, charger); retarget() },
            Runnable { dots.firstOrNull { d -> d.content?.let { idOf(it) } == idOf(timer) }?.let { swap(it) } },
            Runnable { demo = null; focus = null; retarget() },
        )
        demoSteps.zip(listOf(0L, 900L, 1900L, 2700L, 4600L, 7000L)) { r, at -> host.postDelayed(r, at) }
    }
    private var demoSteps = emptyList<Runnable>()

    /** Moves the dots towards what they should be doing. True while one still has something to do. */
    private fun stepSplit(dt: Float): Boolean {
        val want = swapping?.content?.let { s -> wants.filter { !sameContent(it, s) } } ?: wants
        val waiting = want.filter { c -> dots.none { it.content != null && sameContent(it.content, c) } }
        val before = row.size
        for (d in dots) {
            val cur = d.content ?: continue
            val now = want.firstOrNull { sameContent(it, cur) }
            if (now != null) {
                // The same thing with new data (a download's percent): straight into the dot.
                d.content = now
                if (!d.split.isOut) send(d)
                continue
            }
            if (d.split.isOut) {
                d.split.absorb()
                d.split.tune(::tune)
                row.remove(d)
            }
            // Only making room for another one: the pill stays short meanwhile.
            d.split.cutTo(if (swapping === d || waiting.isNotEmpty()) SPLIT_WAIT_CUT else 0f)
            if (d.split.isAbsorbed) {
                d.content = null
                // The pill swells a little as it swallows the drop.
                w.velocity += (60f + 60f * play) * dp
                // The wave runs through the pill however a dot comes home: swapped or simply over.
                // On clear glass the lump would show as a dark blot.
                d.split.swallow(through = !PanelStyle.islandGlassCompact)
                // And outwards, through the dots that stay.
                row.forEach { it.split.poke() }
                if (swapping === d) {
                    swapping = null
                    focus = idOf(cur)
                    retarget()
                }
                hold = if (wants.isNotEmpty()) splitNext else SPLIT_HOLD_S
            }
        }
        val free = dots.filter { it.content == null }
        // The one that is still half out of the way goes first.
        val next = if (waiting.isEmpty()) null else free.maxByOrNull { it.split.cutAmount }
        for (d in free) if (d !== next) {
            if (swapping == null) d.split.cutTo(0f)
            d.split.relax()
        }
        if (waiting.isEmpty()) {
            // Not right after a swap, which has just set its own shorter wait.
            if (swapping == null && row.size >= wants.size) hold = if (anyOut) splitNext else SPLIT_HOLD_S
        } else if (next != null && swapping == null && !dragging && veil.target == 1f && h.value < compactH * 1.15f) {
            hold -= dt
            if (hold < SPLIT_WIND_S) next.split.windUp()
            if (hold <= 0f) {
                next.content = waiting.first()
                next.split.place(0f, now = true)
                send(next)
                hold = splitNext
            }
        }
        row.forEachIndexed { i, d ->
            if (d.split.rank != i) {
                d.split.rank = i
                d.split.tune(::tune)
            }
            d.split.place(i * d.split.pitch(compactH))
        }
        bounds(ends)
        for (d in dots) d.split.follow(if (cam > 0) -ends.left else ends.right, now = d.content == null)
        if (before != row.size) host.onTargetsChanged?.invoke()
        var moving = false
        for (d in dots) if (d.split.step(dt)) moving = true
        return moving || swapping != null || waiting.isNotEmpty()
    }

    /** Out of the pill's end; the ones already out move up. */
    private fun send(d: Dot) {
        d.split.release()
        d.split.cutTo(1f)
        d.split.tune(::tune)
        row.remove(d)
        row.add(0, d)
    }

    /** One after another, not all at once. */
    private val splitNext get() = SPLIT_SWAP_S + 0.05f * play

    fun applySprings(speed: Float, damping: (Float) -> Float) {
        speedK = speed * speed
        dampingFn = damping
        tuneSprings()
        for (d in dots) d.split.tune(::tune)
    }

    private fun tuneSprings() {
        val extra = if (thrown) 0.08f else 0f
        if (opening) {
            tune(w, 0.35f, 0.22f + extra)
            tune(h, 0.39f, 0.16f + extra)
        } else {
            tune(w, 0.27f, 0.12f + extra)
            tune(h, 0.24f, 0.06f + extra)
        }
    }

    private fun tune(s: Spring, response: Float, bounce: Float) {
        s.stiffness = Motion.stiffness(response) * speedK
        s.dampingRatio = dampingFn(Motion.dampingRatio(bounce))
    }

    /**
     * Same thing on show: music and music, or the same notification/event key. Apps re-post
     * ongoing notifications constantly (a download's percent, a navigation turn, a call's
     * timer), and every re-post is a new IslandEvent; treating each as new content restarted the
     * blur cross-fade and icon pop several times a second, so progress pills and navigation
     * flickered. Now an update swaps the data in place.
     */
    private fun sameContent(a: Content?, b: Content?): Boolean = when {
        a == null || b == null -> a == b
        a is Content.Music || b is Content.Music -> a == b
        // The same notification is the same content even if a tick changed how it classifies
        // (a timer that shows a progress bar on some updates): update in place, no blur swap.
        else -> (a as Content.Event).e.key == (b as Content.Event).e.key
    }

    private val resting get() = restPill && !covered

    fun retarget(byFinger: Boolean = false) {
        val going = ongoing()
        val c = if (covered) null else flash?.let { Content.Event(it) } ?: going.firstOrNull()
        // A card or a pop-up is one body: the dots go back into it and return afterwards.
        wants = if (splitOn && !covered && flash == null && !expanded) going.drop(1).take(dotRoom) else emptyList()
        if (c != shown && sameContent(c, shown)) {
            shown = c
        } else if (c != shown) {
            val was = shown
            // Going back to what was just leaving (on, off, on): turn its fade around from where
            // it is instead of starting it again from nothing.
            val back = leaving
            val resume = if (back != null && sameContent(back, c)) leave.value.coerceIn(0f, 1f) else 0f
            // The old content blurs out while the new one blurs in, instead of a hard cut.
            if (was != null && fade.value > 0.05f) {
                leaving = was
                leave.snapTo(fade.value)
                leave.target = 0f
            }
            fade.snapTo(resume)
            pop.snapTo(resume)
            pop.target = 1f
            shown = c
            if ((was == null) != (c == null) || was is Content.Music != c is Content.Music) {
                host.post { onContentChanged?.invoke() }
            }
        }
        if (c == null) {
            expanded = false
            w.target = if (resting) restWidth else homeW
            h.target = if (resting) compactH else homeH
            fade.target = 0f
        } else {
            w.target = if (expanded) expandedW else if (isGlance(c)) glanceW else compactW
            h.target = if (expanded) expandedH(c) else if (isGlance(c)) glanceH else compactH
            fade.target = 1f
        }
        val grow = w.target * h.target >= w.value * h.value
        if (grow != opening || byFinger != thrown) {
            opening = grow
            thrown = byFinger
            tuneSprings()
        }
        if (w.value == 0f) {
            w.snapTo(homeW)
            h.snapTo(homeH)
            w.target = if (c == null) (if (resting) restWidth else homeW) else if (expanded) expandedW else if (isGlance(c)) glanceW else compactW
            h.target = if (c == null) (if (resting) compactH else homeH) else if (expanded) expandedH(c) else if (isGlance(c)) glanceH else compactH
        }
        host.onTargetsChanged?.invoke()
        host.kick()
    }

    /** Advances the springs; true while anything moves. */
    fun step(dt: Float): Boolean {
        clock += dt
        val inside = motion.step(dt, media.art, media.title, media.artist, media.isPlaying, artTheme, animate = shown is Content.Music)
        val parting = stepSplit(dt)
        if (spinning) spin = (spin + dt * 60f) % 360f else if (dots.none { it.content is Content.Music }) spin = 0f
        val moving = w.step(dt) or h.step(dt) or fade.step(dt) or leave.step(dt) or pop.step(dt) or veil.step(dt) or parting
        if (leave.value <= 0.01f) leaving = null
        // Once it has settled, shrink the touch window to the pill again: while it collapses the
        // window still covers the open size, and leaving it there blocked taps under it.
        if (wasMoving && !moving) host.onTargetsChanged?.invoke()
        wasMoving = moving
        return moving || dragging || (inside && shown is Content.Music)
    }

    /**
     * Content that keeps changing without any spring moving: the music meter and a call or timer
     * clock. The frame loop redraws for it at a reduced rate (see IslandView.onFrame).
     */
    val ticking: Boolean
        get() {
            val c = shown ?: return false
            // Split, the pill has no room for the meter or the clock.
            if (anyOut && h.target <= compactH && !roomy) return spinning
            // The meter, and the expanded player's scrubber and times, only move while it plays.
            return (c is Content.Music && media.isPlaying) || ((c as? Content.Event)?.e?.chronoBase ?: 0L) != 0L
        }

    private var wasMoving = false

    fun bounds(out: RectF) {
        var ww = w.value.coerceAtLeast(0f)
        var hh = h.value.coerceAtLeast(0f)
        // Squash and stretch: while it shoots sideways it gets a little thinner, and fatter as it
        // springs back, so the width overshoot reads as one soft body (mass preserved).
        val sq = (w.velocity / (2600f * dp)).coerceIn(-0.5f, 0.5f)
        hh *= 1f - 0.12f * sq
        // The finger's pull: down stretches it (rubber band), up squeezes it towards the camera.
        val rp = rubber(pull)
        if (rp >= 0f) hh += rp else {
            val k = 1f + rp / (compactH * 3f)
            ww *= k.coerceAtLeast(0.7f)
            hh *= k.coerceAtLeast(0.7f)
        }
        if (notch) {
            // Flat against the edge whatever the springs do.
            out.set(host.punchX - ww / 2f, 0f, host.punchX + ww / 2f, hh.coerceAtLeast(0f))
            if (roomy) return
            for (d in dots) d.split.trim(out, minOf(hh, compactH))
            out.right = maxOf(out.right, host.punchX + pr + 5f * dp)
            return
        }
        // Position nudge only while small: the open island stays centred under the camera.
        val small = ((compactH * 1.6f - hh) / (compactH * 0.6f)).coerceIn(0f, 1f)
        val cx = host.punchX + offX * small
        val cy = host.punchY + offY * small
        val top = if (hh <= compactH) cy - hh / 2f else cy - compactH / 2f
        if (cam != 0) {
            span(out, ww, if (cam > 0) -offX * small else offX * small)
            out.top = top
            out.bottom = top + hh
            val x = mx(host.punchX)
            val whole = out.right
            for (d in dots) d.split.trim(out, minOf(hh, compactH))
            out.right = maxOf(out.right, minOf(whole, x + kept), x + pr + 5f * dp)
            mirror(out)
            return
        }
        out.set(cx - ww / 2f, top, cx + ww / 2f, top + hh)
        for (d in dots) d.split.trim(out, minOf(hh, compactH))
        // Whatever the springs do, the camera stays covered.
        out.right = maxOf(out.right, host.punchX + pr + 5f * dp)
    }

    fun touchRect(out: Rect) {
        if (shown == null) {
            out.setEmpty()
            return
        }
        // Cover where the pill is heading, so a tap mid-animation still lands.
        val ww = maxOf(w.value, w.target)
        val hh = maxOf(h.value, h.target)
        val top = midY - compactH / 2f
        if (cam != 0) {
            span(tmp, w.value, 0f)
            val l = tmp.left
            val r = tmp.right
            span(tmp, w.target, 0f)
            tmp.set(minOf(l, tmp.left), top.coerceAtLeast(0f), maxOf(r, tmp.right), top + hh)
            if (anyOut) tmp.right = maxOf(tmp.right, mx(host.punchX) + kept + row.size * row[0].split.pitch(compactH)) + 10f * dp
            mirror(tmp)
            out.set(tmp.left.toInt(), tmp.top.toInt(), tmp.right.toInt(), tmp.bottom.toInt())
            return
        }
        // The dots rest where the pill's end was, or past it when there are many; leave a finger's
        // edge around them.
        var right = host.punchX + ww / 2f
        if (anyOut) {
            val room = row.size * row[0].split.pitch(compactH)
            right = (if (roomy) right + room else maxOf(right, host.punchX + pr + 5f * dp + room)) + 10f * dp
        }
        out.set((host.punchX - ww / 2f).toInt(), top.toInt().coerceAtLeast(0), right.toInt(), (top + hh).toInt())
    }

    /** Handles a tap; false when it wasn't on the pill. */
    fun tap(x: Float, y: Float): Boolean {
        val c = shown ?: return false
        dotAt(x, y)?.let {
            swap(it)
            return true
        }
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
                    putAway(c.e)
                    collapse()
                }
            }
        } else if (flash == null && c is Content.Event && c.e.open != null) {
            c.e.open.invoke()
        } else if (isGlance(c)) {
            // A toggle's glance: a tap sends it away (there's nothing more to open).
            dismiss()
        } else {
            // Compact: open what is showing. A pop-up stays the pop-up (it used to drop it and
            // open whatever was underneath) and gets the full time again.
            expanded = true
            if (flash != null) flashUntil = SystemClock.uptimeMillis() + flashMs
            grabPlayerGlass()
            retarget()
        }
        return true
    }

    // ---- drag (pull down to open, flick up to put away) ---------------------------------------

    /** How far the finger has pulled the pill (px, + down), while [dragging]. */
    private var pull = 0f
    var dragging = false
        private set
    private var tracking = false
    private var downX = 0f
    private var downY = 0f
    private var velocity: VelocityTracker? = null

    private companion object {
        /** How long a flick coasts after the finger lifts, for guessing where it was headed. */
        const val COAST_S = 0.1f
        const val MUSIC_ID = "music"
        /** Reference video: the whole pill rests this long before it breaks; less when trading places. */
        const val SPLIT_HOLD_S = 0.36f
        const val SPLIT_SWAP_S = 0.07f
        const val SPLIT_WIND_S = 0.12f
        /** How short the pill stays while one dot makes room for the next. */
        const val SPLIT_WAIT_CUT = 0.9f
        /** More would run into the status icons. */
        const val MAX_DOTS = 3
        /** Between a camera in a corner and what is beside it (dp). */
        const val CAM_ROOM = 2f
    }

    /** Rubber band: follows 1:1 at first, then gets stiffer, like iOS overscroll. */
    private fun rubber(x: Float): Float {
        if (x == 0f) return 0f
        val lim = if (x > 0f) 90f * dp else compactH * 1.2f
        val a = abs(x)
        return Math.copySign(lim * (1f - 1f / (a * 0.55f / lim + 1f)), x)
    }

    /** How fast [rubber] moves per unit of finger at [x] (its derivative). */
    private fun rubberSlope(x: Float): Float {
        val lim = if (x >= 0f) 90f * dp else compactH * 1.2f
        val q = abs(x) * 0.55f / lim + 1f
        return 0.55f / (q * q)
    }

    /**
     * Feeds the touch window's events (screen coordinates). Returns true once the finger is
     * dragging the pill, so the caller stops treating it as a tap.
     */
    fun drag(e: MotionEvent, slop: Float): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracking = false
                dragging = false
                if (shown == null || dotAt(e.rawX, e.rawY) != null) return false
                bounds(rect)
                rect.inset(-12f * dp, -12f * dp)
                if (!rect.contains(e.rawX, e.rawY)) return false
                tracking = true
                downX = e.rawX
                downY = e.rawY
                velocity?.recycle()
                velocity = VelocityTracker.obtain().also { addRaw(it, e) }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return false
                velocity?.let { addRaw(it, e) }
                val dy = e.rawY - downY
                val dx = e.rawX - downX
                if (!dragging) {
                    if (abs(dy) < slop || abs(dy) < abs(dx)) return false
                    dragging = true
                    // Start from here, so the pill doesn't jump by the slop.
                    downY = e.rawY
                }
                pull = e.rawY - downY
                host.kick()
                host.invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!tracking) return false
                tracking = false
                val vt = velocity
                velocity = null
                if (!dragging) {
                    vt?.recycle()
                    return false
                }
                dragging = false
                vt?.let { addRaw(it, e) }
                vt?.computeCurrentVelocity(1000)
                val vy = vt?.yVelocity ?: 0f
                vt?.recycle()
                release(if (e.actionMasked == MotionEvent.ACTION_UP) vy else 0f)
                return true
            }
        }
        return dragging
    }

    /** The touch window moves with the pill, so track the finger in screen coordinates. */
    private fun addRaw(vt: VelocityTracker, e: MotionEvent) {
        val m = MotionEvent.obtain(e)
        m.setLocation(e.rawX, e.rawY)
        vt.addMovement(m)
        m.recycle()
    }

    /** Hands the pull to the springs (no jump: the stretch becomes their start) and decides. */
    private fun release(vy: Float) {
        val rp = rubber(pull)
        // The pill moves at the finger's speed through the rubber band, so that is the speed the
        // springs take over: no kick and no stall at the moment of letting go.
        val v = vy.coerceIn(-6000f * dp, 6000f * dp) * rubberSlope(pull)
        // Where the flick would have coasted to decides, not where the finger happened to lift.
        val landing = pull + vy * COAST_S
        pull = 0f
        if (rp >= 0f) {
            h.value += rp
            h.velocity += v
        } else {
            val k = (1f + rp / (compactH * 3f)).coerceAtLeast(0.7f)
            w.velocity += w.value * v / (compactH * 3f)
            h.velocity += h.value * v / (compactH * 3f)
            w.value *= k
            h.value *= k
        }
        val c = shown
        when {
            landing < -30f * dp -> dismiss(byFinger = true)
            !expanded && c != null && landing > 80f * dp && !isGlance(c) -> {
                expanded = true
                if (flash != null) flashUntil = SystemClock.uptimeMillis() + flashMs
                grabPlayerGlass()
                retarget(byFinger = true)
            }
            else -> retarget(byFinger = true)
        }
        host.kick()
    }

    fun longPress(x: Float, y: Float): Boolean {
        val b = dotAt(x, y)?.content
        val c = b ?: shown ?: return false
        bounds(rect)
        if (b == null && !rect.contains(x, y)) return false
        when (c) {
            Content.Music -> media.controller?.sessionActivity?.let { IslandAccessibilityService.sendAllowingStart(host.context, it) }
            is Content.Event -> {
                c.e.open?.invoke() ?: c.e.contentIntent?.let { IslandAccessibilityService.sendAllowingStart(host.context, it) }
                putAway(c.e)
            }
        }
        if (expanded) collapse() else retarget()
        return true
    }

    // ---- drawing -----------------------------------------------------------------------------

    fun draw(canvas: Canvas) {
        if (shown == null && if (notch) h.value <= 0.5f else w.value <= pr * 2f + 0.5f) {
            setLive(false)
            return
        }
        bounds(rect)
        val radius = roundOf(rect)
        val skin = skinOf(rect, radius)
        if (h.value < compactH * 1.3f && !PanelStyle.islandGlassCompact) {
            bg.color = fill
            for (d in dots) d.split.drawBody(canvas, rect, bg)
        }
        for (d in dots) {
            val c = d.content ?: continue
            // From the middle of a notch's straight side.
            d.split.layout(rect, if (notch) minOf(rect.height(), compactH) / 2f else radius, minOf(rect.height(), compactH))
            // Always the punch's flat colour, like the camera it came out of; the pill goes on top.
            bg.color = fill
            d.split.draw(canvas, bg)
            drawDot(canvas, d, c)
        }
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
        // A notch on a screen without a camera has nothing to keep black.
        val bare = notch && !host.hasCamera
        if (!wantGlass) setLive(false)
        if (wantGlass) {
            canvas.saveLayerAlpha(skin, (255 * glassAmt).toInt())
            // Live: the rim (and the whole small pill) bends in the screen around the island,
            // fresh every capture frame; only the open island's middle uses the frame taken as
            // it opened. Nothing is sampled where our own island is in the capture, so it never
            // shows a copy of itself.
            // Live all the way through: the middle used to be one frame taken as the island
            // opened, and that frame often already had the opening island in it, so the glass
            // showed a picture of where it would land, through the whole expand and contract.
            // Now the middle bends the newest capture frame too. The capture records our own
            // window, so it steps out of everywhere the island has been in the last few frames
            // (the capture lags a little behind); what is directly behind the island can't be
            // seen by any rootless app, so the middle bends in what is around it.
            val liveFrame = CaptureHub.frame
            trackSelf(rect)
            glassDrawn = liveGlassShader.draw(
                canvas, host, skin, radius, liveFrame, liveFrame ?: playerSnap, host.punchX, if (bare) -1000f * dp else host.punchY, pr,
                PanelStyle.refract * 0.5f, PanelStyle.glassDim,
                fullRim = 1f - open, stillSelf = selfTrail, stillSelfRadius = minOf(radius, selfTrail.height() / 2f),
            )
            setLive(glassDrawn)
            if (!glassDrawn) {
                glassDrawn = PanelGlass.drawBody(canvas, host, skin, radius, PanelStyle.refract * 0.5f, PanelStyle.glassDim, from = playerSnap)
            }
            if (glassDrawn && !bare) {
                // Black over the camera: a hard core that fades out into the glass sideways.
                val core = pr + 9f * dp
                val reach = core + (if (PanelStyle.islandGlassCompact) 46f else 30f) * dp * (1f - 0.3f * open)
                camPaint.shader = coreGradient.get(host.punchX, host.punchY, reach, core) {
                    android.graphics.RadialGradient(
                        host.punchX, host.punchY, reach,
                        intArrayOf(Color.BLACK, Color.BLACK, Color.TRANSPARENT),
                        floatArrayOf(0f, core / reach, 1f), android.graphics.Shader.TileMode.CLAMP,
                    )
                }
                canvas.drawRoundRect(skin, radius, radius, camPaint)
            }
            canvas.restore()
        }
        bg.color = if (glassDrawn) alphaOf(fill, 1f - glassAmt) else fill
        canvas.drawRoundRect(skin, radius, radius, bg)
        if (notch) {
            // They sink into the edge as the glass and its rim take over.
            shoulderPath.reset()
            shoulders(shoulderPath, rect, 1f - if (glassDrawn) glassAmt else open)
            bg.color = fill
            canvas.drawPath(shoulderPath, bg)
        }
        // The open player wears the cover's colours; the small pill stays black, part of the camera.
        val music = if (shown is Content.Music) fade.value else if (leaving is Content.Music) leave.value else 0f
        if (motion.colors !== ArtPalette.NONE) backdrop.draw(canvas, skin, radius, motion.colors, music.coerceIn(0f, 1f) * open, glassDrawn)
        val rimAmt = if (glassDrawn) glassAmt else open
        if (rimAmt > 0f) {
            canvas.saveLayerAlpha(skin, (255 * rimAmt).toInt())
            if (!glassShader.draw(canvas, skin, radius, dp, PanelStyle.rim, PanelStyle.reflect, PanelStyle.shadow, PanelStyle.refract)) {
                rim.strokeWidth = 1f * dp
                rim.color = 0x33FFFFFF
                tmp.set(skin.left + 0.5f * dp, skin.top + 0.5f * dp, skin.right - 0.5f * dp, skin.bottom - 0.5f * dp)
                canvas.drawRoundRect(tmp, radius, radius, rim)
            }
            canvas.restore()
        }
        // Pure OLED black around the camera, on top of the glass and its rim at full strength, so
        // the real camera hole disappears into it (user screenshot 2026-12-02).
        if (glassDrawn && !bare) {
            camPaint.shader = null
            camPaint.color = Color.BLACK
            canvas.save()
            clip.reset()
            clip.addRoundRect(skin, radius, radius, Path.Direction.CW)
            canvas.clipPath(clip)
            // Solid over the camera itself, then a long soft fade into the glass, so it reads as
            // the camera's dark housing rather than a cut-out disc.
            val solid = pr + 3f * dp
            val reach = pr + 30f * dp
            camPaint.shader = housingGradient.get(host.punchX, host.punchY, reach, solid) {
                android.graphics.RadialGradient(
                    host.punchX, host.punchY, reach,
                    intArrayOf(Color.BLACK, Color.BLACK, Color.argb(150, 0, 0, 0), Color.argb(40, 0, 0, 0), Color.TRANSPARENT),
                    floatArrayOf(0f, solid / reach, (solid / reach + 1f) / 2f - 0.1f, 0.8f, 1f),
                    android.graphics.Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(host.punchX, host.punchY, reach, camPaint)
            camPaint.shader = null
            canvas.restore()
        }

        targets.clear()
        canvas.save()
        clip.reset()
        clip.addRoundRect(skin, radius, radius, Path.Direction.CW)
        canvas.clipPath(clip)
        val compact = h.value < compactH * 1.4f
        blurUsed = 0
        // The old content leaves blurred and shrinking while the new one arrives.
        leaving?.let { old ->
            val la = (leave.value * veil.value).coerceIn(0f, 1f)
            // Its icon is already settled; only the new content pops.
            popNow = 1f
            if (la > 0.02f) withBlur(canvas, la, compact) { cv, a ->
                openNow = 1f
                drawContent(cv, old, compact, a)
                if (old is Content.Music) drawMusicShared(cv, if (compact) 0f else 1f, a)
            }
            popNow = -1f
            targets.clear()
        }
        val c = shown
        if (c != null) {
            // Content fades in once the pill is close to its size, so it never spills.
            val grown = (if (notch) h.value / compactH else (w.value - pr * 2f) / (w.target - pr * 2f).coerceAtLeast(1f)).coerceIn(0f, 1f)
            val alpha = (fade.value * grown * grown * veil.value).coerceIn(0f, 1f)
            // Opening and closing the same content morphs too: the compact row melts away as the
            // card's content comes in, tied to the pill's height so a drag or a reversal scrubs it.
            val openness = if (isGlance(c)) 0f else {
                ((h.value - compactH) / (expandedH(c) - compactH).coerceAtLeast(1f)).coerceIn(0f, 1f)
            }
            val small = 1f - CoreUi.seg(openness, 0.04f, 0.30f)
            val big = CoreUi.seg(openness, 0.22f, 0.62f)
            val aSmall = alpha * small
            val aBig = alpha * big
            openNow = openness
            if (aSmall >= 0.02f) withBlur(canvas, aSmall, true) { cv, a -> drawContent(cv, c, true, a) }
            if (aBig >= 0.02f) {
                targets.clear()
                withBlur(canvas, aBig, false) { cv, a -> drawContent(cv, c, false, a) }
            }
            // The cover and the meter are the same objects in the pill and in the card, so they
            // travel between the two instead of fading out in one place and in at another.
            if (c is Content.Music && alpha >= 0.02f) withBlur(canvas, alpha, true) { cv, a -> drawMusicShared(cv, openness, a) }
        }
        canvas.restore()
    }

    private fun drawContent(canvas: Canvas, c: Content, compact: Boolean, alpha: Float) {
        when (c) {
            Content.Music -> if (compact) drawMusicCompact(canvas, alpha) else drawMusicExpanded(canvas, alpha)
            is Content.Event -> when {
                compact && c.e.kind == IslandEvent.Kind.SYSTEM && w.target > compactW + 1f -> drawGlance(canvas, c.e, alpha)
                compact -> drawEventCompact(canvas, c.e, alpha)
                else -> drawEventExpanded(canvas, c.e, alpha)
            }
        }
    }

    // ---- blur transitions ---------------------------------------------------------------------
    // One node per layer drawn in a frame (outgoing, compact, open and shared): a node can hold only one
    // recording, and all are drawn in the same frame.
    private val blurNodes = arrayOfNulls<RenderNode>(4)
    private var blurUsed = 0

    /**
     * Draws content that is [a] of the way in: under 1 it is blurred, slightly smaller and faded,
     * the "materialise" the iOS island uses between states. GPU blur (RenderEffect) on Android
     * 12+; older phones get the scale and fade only.
     */
    private inline fun withBlur(canvas: Canvas, a: Float, compact: Boolean, draw: (Canvas, Float) -> Unit) {
        val k = 1f - a
        val scale = 1f - (if (compact) 0.10f else 0.05f) * k
        val blurPx = 14f * dp * k
        if (Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated && blurPx > 0.5f) {
            val i = blurUsed++ % blurNodes.size
            val node = blurNodes[i] ?: RenderNode("islandContent$i").also { blurNodes[i] = it }
            // Recorded in the same (screen) coordinates as the host canvas, which is already
            // shifted to them; the node sits at their origin.
            node.setPosition(0, 0, host.width.coerceAtLeast(1), host.height.coerceAtLeast(1))
            node.setClipToBounds(false)
            val rc = node.beginRecording()
            rc.scale(scale, scale, rect.centerX(), midY)
            draw(rc, 1f)
            node.endRecording()
            node.setRenderEffect(RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.DECAL))
            node.setAlpha(a.coerceIn(0f, 1f))
            canvas.drawRenderNode(node)
        } else {
            canvas.save()
            canvas.scale(scale, scale, rect.centerX(), midY)
            draw(canvas, a)
            canvas.restore()
        }
    }

    private val glassShader = GlassShader()
    private val camPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val coreGradient = GradientCache()
    private val housingGradient = GradientCache()

    /** One gradient per centre and size; they were built anew twice a frame while glass showed. */
    private class GradientCache {
        private var x = Float.NaN
        private var y = Float.NaN
        private var r = Float.NaN
        private var inner = Float.NaN
        private var g: Shader? = null
        fun get(cx: Float, cy: Float, reach: Float, innerR: Float, make: () -> Shader): Shader {
            val cur = g
            if (cur != null && cx == x && cy == y && abs(reach - r) < 0.5f && innerR == inner) return cur
            x = cx; y = cy; r = reach; inner = innerR
            return make().also { g = it }
        }
    }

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
        host.around(sideRect)
        snapSelf.union(sideRect)
    }
    private val tmpSelf = RectF()
    private val sideRect = RectF()

    /** Where the island was over its last few frames, so the live capture never shows it. */
    private val selfTrail = RectF()
    private val recentRects = Array(6) { RectF() }
    private var recentAt = 0

    private fun trackSelf(now: RectF) {
        recentRects[recentAt % recentRects.size].set(now)
        recentAt++
        selfTrail.set(now)
        val n = minOf(recentAt, recentRects.size)
        for (i in 0 until n) selfTrail.union(recentRects[i])
        for (d in dots) if (d.content != null) d.split.let { selfTrail.union(it.cx - it.r * 1.3f, it.cy - it.r, it.cx + it.r * 1.3f, it.cy + it.r) }
        // The side punches (art, visualizer) sit around the camera too.
        host.around(sideRect)
        selfTrail.union(sideRect)
    }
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

    /** The bright colour of the player: the cover's, or the accent the user picked. */
    private fun playerColor(): Int = if (artTheme && motion.art != null) motion.colors.vivid else accent

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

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

    /** [energy]: 1 dancing, 0 at rest; in between it settles instead of dropping flat. */
    private fun bars(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int, energy: Float) {
        paint.color = color
        val barW = size * 0.16f
        for (i in 0..3) {
            val hh = size * lerp(0.2f, 0.3f + 0.6f * abs(sin(clock * (4.5f + i * 1.6f) + i * 1.1f)), energy.coerceIn(0f, 1.15f))
            val x = cx + (i - 1.5f) * barW * 1.8f
            tmp.set(x - barW / 2f, cy - hh / 2f, x + barW / 2f, cy + hh / 2f)
            canvas.drawRoundRect(tmp, barW / 2f, barW / 2f, paint)
        }
    }

    /** Compact, the music is only its cover and its meter: see [drawMusicShared]. */
    private fun drawMusicCompact(canvas: Canvas, a: Float) = Unit

    private val coverRect = RectF()

    /** Cover and meter at [t] of the way from their place in the pill to their place in the card. */
    private fun drawMusicShared(canvas: Canvas, t: Float, a: Float) {
        val ir = (compactH - 10f * dp) / 2f
        val pad = 20f * dp
        val big = 66f * dp
        val top = midY + compactH / 2f + 6f * dp
        val size = lerp(ir * 2f, big, t)
        val left = rect.left + lerp(inL + 5f * dp, pad, t)
        val y = lerp(midY - ir, top, t)
        // Paused, the cover sits back a little; it comes forward again when the music does.
        val k = lerp(1f, 0.88f + 0.12f * motion.playing, t)
        val corner = lerp(ir * 0.45f, 14f * dp, t)
        val c = motion.coverT
        val shift = size * 0.42f * motion.way
        if (c < 1f || motion.oldArt != null) {
            val out = (1f - c).coerceIn(0f, 1f)
            cover(canvas, motion.oldArt, left - shift * (1f - out), y, size, k * (0.8f + 0.2f * out), corner, a * out * out)
        }
        cover(canvas, motion.art, left + shift * (1f - c), y, size, k * (0.8f + 0.2f * c), corner, a * c.coerceIn(0f, 1f))
        bars(
            canvas, rect.right - lerp(inR + 7f * dp + ir, pad + 12f * dp, t), lerp(midY, top + big / 2f, t),
            lerp(ir * 1.7f, 24f * dp, t), alphaOf(playerColor(), a * lerp(besideRoom, 1f, t)), motion.playing,
        )
    }

    private fun cover(canvas: Canvas, art: Bitmap?, left: Float, top: Float, size: Float, scale: Float, corner: Float, a: Float) {
        if (a < 0.01f) return
        val half = size * scale / 2f
        val cx = left + size / 2f
        val cy = top + size / 2f
        coverRect.set(cx - half, cy - half, cx + half, cy + half)
        if (art != null && showArt) {
            roundBitmap(canvas, art, coverRect, corner * scale, a)
        } else {
            paint.color = alphaOf(0x33FFFFFF, a)
            canvas.drawRoundRect(coverRect, corner * scale, corner * scale, paint)
            paint.color = alphaOf(Color.WHITE, a)
            Glyphs.draw(canvas, Glyphs.NOTE, cx, cy, half, paint)
        }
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

    private val audio by lazy { host.context.getSystemService(android.media.AudioManager::class.java) }
    private var muted = false
    private var mutedAt = 0L

    /** isStreamMute is a Binder call: asked at most twice a second, not every frame. */
    private fun musicMuted(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - mutedAt > 500L) {
            mutedAt = now
            muted = runCatching { audio.isStreamMute(android.media.AudioManager.STREAM_MUSIC) }.getOrDefault(false)
        }
        return muted
    }

    // String.format every frame (twice, at up to 120 Hz) for text that changes once a second.
    private val clockCache = HashMap<Long, String>()
    private fun clockText(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        clockCache[s]?.let { return it }
        if (clockCache.size > 8) clockCache.clear()
        val t = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        clockCache[s] = t
        return t
    }

    /**
     * The expanded player, after the "DynamicI design" reference: cover top-left, title and
     * artist beside it with the waveform at the right, a full-width scrubber with elapsed and
     * remaining time under it, then output, rewind, play/pause, forward and like.
     */
    private fun drawMusicExpanded(canvas: Canvas, a: Float) {
        val pad = 20f * dp
        val artSize = 66f * dp
        val top = midY + compactH / 2f + 6f * dp
        val tx = rect.left + pad + artSize + 14f * dp
        val avail = rect.right - pad - 40f * dp - tx
        val mid = top + artSize / 2f
        val quiet = if (motion.colors === ArtPalette.NONE) 0x99FFFFFF.toInt() else motion.colors.quiet
        // Each row rises in a beat after the one above it, tied to how far the card is open, so a
        // drag or a change of mind scrubs them back the same way.
        fun rise(from: Float) = 18f * dp * (1f - CoreUi.seg(openNow, from, from + 0.42f)).let { it * it }
        canvas.save()
        canvas.translate(0f, rise(0.3f))
        val n = motion.namesT
        val slide = 26f * dp * motion.way
        if (n < 1f) names(canvas, motion.oldSong, tx - slide * n, mid, avail, quiet, a * CoreUi.seg(n, 0.45f, 0f))
        names(canvas, motion.song, tx + slide * (1f - n), mid, avail, quiet, a * CoreUi.seg(n, 0.3f, 1f))
        canvas.restore()

        // Scrubber, full width, with elapsed time at the left and time left at the right.
        val scrub = rise(0.42f)
        canvas.save()
        canvas.translate(0f, scrub)
        val py = top + artSize + 24f * dp
        val progress = motion.progress(media.progress())
        seekBar.set(rect.left + pad, py - 2.5f * dp, rect.right - pad, py + 2.5f * dp)
        seekRect.set(seekBar.left, py - 16f * dp, seekBar.right, py + 16f * dp)
        paint.color = alphaOf(0x40FFFFFF, a)
        canvas.drawRoundRect(seekBar, 2.5f * dp, 2.5f * dp, paint)
        if (progress >= 0f) {
            paint.color = alphaOf(playerColor(), a)
            tmp.set(seekBar)
            tmp.right = tmp.left + seekBar.width() * progress
            canvas.drawRoundRect(tmp, 2.5f * dp, 2.5f * dp, paint)
        }
        val pos = media.position()
        val dur = media.duration()
        if (pos >= 0L && dur > 0L) {
            time.color = alphaOf(quiet, a)
            val ty = py + 20f * dp
            canvas.drawText(clockText(pos), seekBar.left, ty, time)
            val left = "-" + clockText(dur - pos)
            canvas.drawText(left, seekBar.right - time.measureText(left), ty, time)
        }

        canvas.restore()

        // Controls: output (mute), rewind, play/pause, forward, like.
        // At the bottom, but never above their place under the scrubber: while the card is still
        // growing they wait below its edge instead of riding down over the names.
        val cy = maxOf(rect.bottom - 34f * dp, py + 56f * dp)
        val slot = (rect.width() - 2 * pad) / 5f
        fun x(i: Int) = rect.left + pad + slot * (i + 0.5f)
        val t = minOf(slot / 2f, 28f * dp)
        canvas.save()
        canvas.translate(0f, rise(0.54f))
        // A tapped button gives under the finger; the skip buttons also lean the way they go.
        fun button(i: Int, size: Float, glyph: String, color: Int, k: Float = 1f, alpha: Float = 1f) {
            val g = motion.give(i)
            val lean = if (i == 1) -7f * dp * g else if (i == 3) 7f * dp * g else 0f
            paint.color = alphaOf(color, a * alpha.coerceIn(0f, 1f))
            Glyphs.draw(canvas, glyph, x(i) + lean, cy, size * k * (1f - 0.22f * g), paint)
        }
        val muted = musicMuted()
        button(0, 22f * dp, if (muted) Glyphs.VOLUME_OFF else Glyphs.VOLUME_UP, quiet)
        button(1, 34f * dp, Glyphs.REWIND, Color.WHITE)
        button(3, 34f * dp, Glyphs.FORWARD, Color.WHITE)
        val themed = artTheme && motion.art != null
        if (themed) {
            paint.color = alphaOf(motion.colors.vivid, a)
            canvas.drawCircle(x(2), cy, 25f * dp * (1f - 0.12f * motion.give(2)), paint)
        }
        val ink = if (themed) AppTheme.mix(motion.colors.deep, Color.BLACK, 0.55f) else Color.WHITE
        val face = if (themed) 30f * dp else 42f * dp
        val p = motion.playing
        if (p < 0.99f) button(2, face, Glyphs.PLAY, ink, k = 1f - 0.5f * p.coerceAtLeast(0f), alpha = 1f - 1.6f * p)
        if (p > 0.01f) button(2, face, Glyphs.PAUSE, ink, k = 0.5f + 0.5f * p, alpha = 1.6f * p - 0.6f)
        val liked = media.liked()
        button(
            4, 22f * dp, if (liked == true) Glyphs.HEART else Glyphs.HEART_OUTLINE,
            if (liked == null) 0x59FFFFFF else if (liked && themed) motion.colors.vivid else quiet, k = 1f + 0.5f * motion.give(4),
        )
        canvas.restore()
        fun target(i: Int, action: () -> Unit) {
            targets += RectF(x(i) - t, cy - t, x(i) + t, cy + t) to {
                motion.tapped(i)
                action()
                host.kick()
            }
        }
        target(0) {
            runCatching { audio.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_TOGGLE_MUTE, 0) }
            mutedAt = 0L
        }
        target(1) { media.previous() }
        target(2) { media.playPause() }
        target(3) { media.next() }
        if (liked != null) target(4) { media.toggleLike() }
    }

    private fun names(canvas: Canvas, s: PlayerMotion.Song, x: Float, mid: Float, avail: Float, quiet: Int, a: Float) {
        if (a < 0.01f) return
        songTitle.color = alphaOf(Color.WHITE, a)
        songArtist.color = alphaOf(quiet, a)
        canvas.drawText(ellipsize(s.title ?: tr(R.string.not_playing), songTitle, avail), x, mid - 4f * dp, songTitle)
        canvas.drawText(ellipsize(s.artist ?: "", songArtist, avail), x, mid + 18f * dp, songArtist)
    }

    fun glyphFor(e: IslandEvent) = e.glyph ?: when (e.kind) {
        IslandEvent.Kind.CALL -> Symbols.CALL
        IslandEvent.Kind.TIMER -> Symbols.TIMER
        IslandEvent.Kind.NAVIGATION -> Symbols.NAVIGATION
        IslandEvent.Kind.CHARGING -> Symbols.BOLT
        IslandEvent.Kind.NOTIFICATION -> Symbols.NOTIFICATIONS
        IslandEvent.Kind.PROGRESS -> Symbols.DOWNLOAD
        IslandEvent.Kind.SYSTEM -> Symbols.NOTIFICATIONS
    }

    private fun lerpColor(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun ch(sh: Int) = (((a shr sh) and 0xFF) + (((b shr sh) and 0xFF) - ((a shr sh) and 0xFF)) * k).toInt().coerceIn(0, 255)
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun isLight(c: Int) = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) > 170f

    /**
     * The event's icon, One UI 9 quick-settings style: a filled colour chip with the glyph cut in
     * dark or light (whichever reads), a grey chip when something turned off. It pops in on a
     * spring and the colour runs from the old state to the new one, so a toggle visibly switches
     * instead of just appearing. App icons get the rounded-square app shape.
     */
    /** Icon pop for what is being drawn: the spring, or 1 for outgoing content. */
    private var popNow = -1f
    private val popValue get() = if (popNow >= 0f) popNow else pop.value

    private fun drawEventIcon(canvas: Canvas, e: IslandEvent, cx: Float, cy: Float, r: Float, a: Float) {
        val p = popValue
        val s = (0.55f + 0.45f * p).coerceAtLeast(0f)
        val icon = e.icon
        if (icon != null && e.kind == IslandEvent.Kind.NOTIFICATION) {
            val rr = r * s
            tmp.set(cx - rr, cy - rr, cx + rr, cy + rr)
            roundBitmap(canvas, icon, RectF(tmp), rr * 0.46f, a)
            return
        }
        val grey = 0x2EFFFFFF
        val chip = if (e.off) lerpColor(e.tint, grey, p) else lerpColor(grey, e.tint, p)
        paint.color = alphaOf(chip, a)
        canvas.drawCircle(cx, cy, r * s, paint)
        val glyphColor = if (!e.off && isLight(e.tint)) lerpColor(0xCCFFFFFF.toInt(), 0xE6000000.toInt(), p)
        else if (e.off) 0xCCFFFFFF.toInt() else Color.WHITE
        paint.color = alphaOf(glyphColor, a)
        // The glyph lands a beat after the chip, with its own small overshoot.
        val g = (0.4f + 0.6f * p * p).coerceAtLeast(0f)
        val glyph = glyphFor(e)
        Glyphs.draw(canvas, glyph, cx, cy, r * 1.2f * g, paint)
        if (e.off && !glyph.startsWith("S:")) {
            // Old-style glyph without an "off" variant: a slash, drawn in as it switches off.
            val k = r * 0.62f * p
            slash.strokeWidth = 4.2f * dp
            slash.color = alphaOf(chip, a)
            canvas.drawLine(cx - k, cy - k, cx + k, cy + k, slash)
            slash.strokeWidth = 1.8f * dp
            slash.color = alphaOf(glyphColor, a)
            canvas.drawLine(cx - k, cy - k, cx + k, cy + k, slash)
        }
    }
    private val slash = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    /** A toggle's glance: chip and name left of the camera, the new state right of it. */
    private fun drawGlance(canvas: Canvas, e: IslandEvent, a: Float) {
        val cy = rect.centerY()
        val ir = (rect.height() - 12f * dp) / 2f
        val ix = rect.left + inL + 6f * dp + ir
        val state = trailing(e) ?: if (e.off) tr(R.string.off) else tr(R.string.on)
        val end = rect.right - inR - 14f * dp
        drawEventIcon(canvas, e, ix, cy, ir, a)
        // With the camera in a corner the two share one side of it.
        val leftRoom = (if (cam == 0) host.punchX - pr - 10f * dp else end - minOf(small.measureText(state), 70f * dp) - 10f * dp) - (ix + ir + 8f * dp)
        small.color = alphaOf(Color.WHITE, a)
        val name = ellipsize(e.title.toString(), small, leftRoom)
        val baseline = cy - (small.ascent() + small.descent()) / 2f
        canvas.drawText(name, ix + ir + 8f * dp, baseline, small)
        val rightRoom = if (cam == 0) end - (host.punchX + pr + 10f * dp) else 70f * dp
        small.color = alphaOf(if (e.off) 0x99FFFFFF.toInt() else e.tint, a)
        val st = ellipsize(state, small, rightRoom)
        // The state slides in from the camera side as the icon pops.
        val slide = (1f - popValue).coerceAtLeast(0f) * 10f * dp
        canvas.drawText(st, end - small.measureText(st) - slide, baseline, small)
        if (e.progress >= 0f && e.kind == IslandEvent.Kind.SYSTEM && trailing(e) == null) {
            ring(canvas, end - ir, cy, ir * 0.7f, e.progress, e.tint, a)
        }
    }

    private fun trailing(e: IslandEvent): String? = LiveEvents.clock(e) ?: e.shortText?.toString()

    /** The room right of the camera, 1 whole to 0 split: what sat there fades as the pill parts. */
    private val besideRoom get() = if (roomy) 1f else 1f - CoreUi.seg(dots.maxOf { it.split.cutAmount }, 0f, 0.45f)

    /** An event as one round badge, its progress a ring around it ([ringed] 0..1). */
    private fun drawBadge(canvas: Canvas, e: IslandEvent, cx: Float, cy: Float, r: Float, ringed: Float, a: Float) {
        val k = if (e.progress >= 0f) ringed else 0f
        drawEventIcon(canvas, e, cx, cy, r * (1f - 0.3f * k), a)
        if (k > 0.01f) ring(canvas, cx, cy, r * 0.94f, e.progress, e.tint, a * k)
    }

    private var spin = 0f
    /** A playing cover in a dot turns, unless Personality is at 0. */
    private val spinning get() = row.any { it.content is Content.Music } && play > 0f && media.isPlaying && showArt && motion.art != null

    /** What a dot shows: it comes into focus as the dot leaves the pill, and melts as it goes back. */
    private fun drawDot(canvas: Canvas, d: Dot, c: Content) {
        val split = d.split
        val a = CoreUi.seg(split.amount, 0.2f, 0.8f)
        if (a <= 0.01f) return
        val blur = 7f * dp * (1f - a)
        if (Build.VERSION.SDK_INT < 31 || !canvas.isHardwareAccelerated || blur < 0.5f) {
            dotFace(canvas, split, c, a)
            return
        }
        val half = split.r * 2f
        d.node.setPosition(0, 0, (half * 2f).toInt(), (half * 2f).toInt())
        val rc = d.node.beginRecording()
        rc.translate(half - split.cx, half - split.cy)
        dotFace(rc, split, c, 1f)
        d.node.endRecording()
        d.node.setRenderEffect(RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL))
        d.node.setAlpha(a)
        canvas.save()
        canvas.translate(split.cx - half, split.cy - half)
        canvas.drawRenderNode(d.node)
        canvas.restore()
    }

    private fun dotFace(canvas: Canvas, split: LiquidSplit, c: Content, a: Float) {
        // A small dot needs its room for the icon.
        val r = split.r * lerp(0.78f, 0.68f, CoreUi.seg(split.size, 0.6f, 1f))
        canvas.save()
        canvas.translate(split.lag, 0f)
        // It rolls out of the pill like a wheel; a playing cover keeps turning, like the record.
        canvas.rotate(if (c is Content.Music) -220f * split.roll * split.way + spin else -80f * split.roll * split.way, split.cx, split.cy)
        when (c) {
            Content.Music -> {
                val art = motion.art
                if (art != null && showArt) circleBitmap(canvas, art, split.cx, split.cy, r, a) else {
                    paint.color = alphaOf(Color.WHITE, a)
                    Glyphs.draw(canvas, Glyphs.NOTE, split.cx, split.cy, r * 1.3f, paint)
                }
            }
            is Content.Event -> {
                popNow = a
                drawBadge(canvas, c.e, split.cx, split.cy, r, 1f, a)
                popNow = -1f
            }
        }
        canvas.restore()
    }

    private fun drawEventCompact(canvas: Canvas, e: IslandEvent, alpha: Float) {
        val cy = midY
        val ir = (compactH - 10f * dp) / 2f
        drawBadge(canvas, e, rect.left + inL + 5f * dp + ir, cy, ir, 1f - besideRoom, alpha)
        val a = alpha * besideRoom
        if (a <= 0.01f) return
        val t = trailing(e)
        if (t != null) {
            small.color = alphaOf(e.tint, a)
            val room = if (cam == 0) rect.right - inR - host.punchX - pr - 14f * dp else rect.width() - inL - inR - 2f * ir - 19f * dp
            val text = ellipsize(t, small, room)
            canvas.drawText(text, rect.right - inR - 10f * dp - small.measureText(text), cy - (small.ascent() + small.descent()) / 2f, small)
        } else if (e.progress >= 0f) {
            ring(canvas, rect.right - inR - 5f * dp - ir, cy, ir * 0.8f, e.progress, e.tint, a)
        } else {
            paint.color = alphaOf(e.tint, a)
            canvas.drawCircle(rect.right - inR - 5f * dp - ir, cy, 4f * dp, paint)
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
        val textTop = midY + compactH / 2f
        val iconCy = if (cam != 0 || notch) textTop + 26f * dp else if (e.actions.isEmpty()) rect.centerY() + 4f * dp else textTop + 18f * dp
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
                    if (e.kind == IslandEvent.Kind.CALL) CallEnd.press(host.context, e, act)
                    else runCatching { IslandAccessibilityService.sendAllowingStart(host.context, act.actionIntent) }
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

    private val measure = android.text.TextPaint()

    private fun ellipsize(text: String, p: Paint, avail: Float): String {
        if (avail <= 0f) return ""
        // Fits as it is: no copy, no ellipsizing (the common case, every frame).
        if (p.measureText(text) <= avail) return text
        measure.set(p)
        return TextUtils.ellipsize(text, measure, avail, TextUtils.TruncateAt.END).toString()
    }
}

/** The bright colour of a cover ([ArtPalette.vivid]), cached per bitmap. */
object ArtColor {
    private var last: Bitmap? = null
    private var lastColor = Color.WHITE

    fun of(b: Bitmap): Int {
        if (b !== last) {
            last = b
            lastColor = ArtPalette.of(b).vivid
        }
        return lastColor
    }
}
