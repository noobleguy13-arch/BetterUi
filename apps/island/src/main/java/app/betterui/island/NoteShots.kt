/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/*
 * The moving pictures of single changes in What's new: one for each, so no two notes look the same.
 * Drawn like the ones in FeatureShot.kt, in the same space and from the time alone.
 */

private const val ORANGE = 0xFFFFB340.toInt()
private const val GREEN = 0xFF4CD07D.toInt()
private const val DARK = 0xFF0C0D10.toInt()
private const val GREY = 0xFF5B6272.toInt()

internal fun FeatureShot.note(c: Canvas, shot: Shot) {
    when (shot) {
        Shot.U_SHAPE -> uShape(c)
        Shot.AUTO_COLOUR -> autoColour(c)
        Shot.DEEPER -> deeper(c)
        Shot.ICON -> icon(c)
        Shot.PRIVACY -> privacy(c)
        Shot.NAMES -> names(c)
        Shot.HEAVEN -> heaven(c)
        Shot.THUMBS -> thumbs(c)
        Shot.SMEARS -> smears(c)
        Shot.TORCH_CARD -> torchCard(c)
        Shot.AREAS -> areas(c)
        Shot.PICTURES -> pictures(c)
        Shot.OWN_PAGES -> ownPages(c)
        Shot.OBJECTS -> objects(c)
        Shot.EDGES -> edges(c)
        Shot.POUR_APPS -> pourApps(c)
        Shot.POUR_PICTURE -> pourPicture(c)
        Shot.FLOW -> flow(c)
        Shot.LIGHT -> light(c)
        Shot.SHARP -> sharp(c)
        Shot.RELIABLE -> reliable(c)
        Shot.STEADY -> steady(c)
        Shot.LINE_UP -> lineUp(c)
        Shot.SETTLE -> settle(c)
        Shot.SPLIT -> split(c)
        Shot.TWO -> two(c)
        Shot.TOGGLES -> toggles(c)
        Shot.DOT_SIZE -> dotSize(c)
        Shot.CHARACTER -> character(c)
        Shot.STRETCH -> stretch(c)
        Shot.DOT_ROW -> dotRow(c)
        Shot.WAVE -> wavePill(c)
        Shot.CARDS -> cards(c)
        Shot.FULL_SPEED -> fullSpeed(c)
        Shot.FLICK -> flick(c)
        Shot.MELT -> melt(c)
        Shot.ALBUM -> album(c)
        Shot.GLASS -> glass(c)
        Shot.SPRINGS -> springs(c)
        Shot.STYLES -> styles(c)
        Shot.STUCK -> stuck(c)
        Shot.TORCH_TILE -> torchTile(c)
        Shot.SHAKE_LEAVE -> shakeLeave(c)
        Shot.BUZZ -> buzz(c)
        Shot.STATUS_PLACE -> statusPlace(c)
        Shot.STANDBY_TILT -> standbyTilt(c)
        Shot.BUDDY_NOW -> buddyNow(c)
        Shot.AOD_KEY -> aodKey(c)
        Shot.FLOW_BACK -> flowBack(c)
        Shot.MUSIC_STRENGTH -> musicStrength(c)
        Shot.MUSIC_PLAYER -> musicPlayer(c)
        Shot.MUSIC_VOLUME -> musicVolume(c)
        else -> Unit
    }
}

// ---- shared pieces ------------------------------------------------------------------------------

private inline fun FeatureShot.onScreen(c: Canvas, draw: () -> Unit) {
    c.save()
    clip.rewind()
    clip.addRoundRect(-108f, 16f, 108f, 170f, 20f, 20f, Path.Direction.CW)
    c.clipPath(clip)
    draw()
    c.restore()
}

private fun FeatureShot.outline(color: Int, a: Float, wide: Float): Paint = ink(color, a).apply {
    style = Paint.Style.STROKE
    strokeWidth = wide
}

/** The pill with a song in it. */
private fun FeatureShot.songPill(c: Canvas, l: Float, r: Float, a: Float = 1f) {
    black(c, l, 22f, r, 46f, 12f)
    glyph(c, Glyphs.NOTE, l + 13f, 34f, 13f, accent, a)
    bars(c, r - 27f, 34f, a)
}

private fun FeatureShot.dot(c: Canvas, x: Float, r: Float, g: String, color: Int, a: Float = 1f, y: Float = 34f) {
    if (r <= 0f) return
    c.drawCircle(x, y, r, ink(Color.BLACK))
    glyph(c, g, x, y, r * 1.1f, color, a)
}

private fun FeatureShot.neck(c: Canvas, x1: Float, r1: Float, x2: Float, r2: Float, reach: Float, y: Float = 34f) {
    if (Metaball.bridge(path, x1, y, r1, x2, y, r2, reach)) c.drawPath(path, ink(Color.BLACK))
}

/** Someone, cut off at the bottom of the picture. */
private fun FeatureShot.person(c: Canvas, x: Float, p: Paint, more: Float = 0f) {
    path.rewind()
    path.addCircle(x, 46f, 15f + more, Path.Direction.CW)
    val body = Path()
    body.addRoundRect(x - 27f - more, 64f - more, x + 27f + more, 160f, 24f, 24f, Path.Direction.CW)
    path.op(body, Path.Op.UNION)
    c.drawPath(path, p)
}

/** Leaves and grass, the same every time. */
private fun FeatureShot.leaves(c: Canvas, shift: Float) {
    for (row in 0..8) for (i in -14..14) {
        val k = (i * 37 + row * 53).mod(17) / 17f
        c.drawCircle(i * 14f + row % 2 * 7f + shift + 5f * k, 8f + row * 14f, 5f + 3f * k, ink(AppTheme.mix(0xFF25402F.toInt(), 0xFF6FA36B.toInt(), k)))
    }
}

private fun FeatureShot.homeIcons(c: Canvas, a: Float) {
    for (row in 0..1) for (i in -1..2) box(c, i * 44f - 34f, 62f + row * 34f, i * 44f - 10f, 86f + row * 34f, 8f, ink(if ((i + row) % 2 == 0) accent else Color.WHITE, 0.6f * a))
}

/** An app's window on its way into the pill: [k] 0 fills the screen, 1 is gone. */
private fun FeatureShot.window(c: Canvas, k: Float, tint: Int, g: String?) {
    if (k >= 1f) return
    val w = mix(108f, 12f, k)
    val t = mix(16f, 28f, k)
    val b = mix(170f, 42f, k)
    box(c, -w, t, w, b, mix(20f, 8f, k), ink(tint))
    if (g != null) glyph(c, g, 0f, mix(78f, 35f, k), mix(34f, 8f, k))
}

private fun FeatureShot.appTint() = AppTheme.mix(accent, 0xFF101218.toInt(), 0.35f)

private fun FeatureShot.slider(c: Canvas, x: Float, y: Float, w: Float, k: Float) {
    box(c, x, y - 2f, x + w, y + 2f, 2f, ink(Color.WHITE, 0.25f))
    box(c, x, y - 2f, x + w * k, y + 2f, 2f, ink(accent))
    c.drawCircle(x + w * k, y, 6f, ink(Color.WHITE))
}

/** The real animation in an upright phone: up from the port to the top. */
private fun FeatureShot.heaven(c: Canvas) {
    box(c, -32f, 3f, 32f, 109f, 10f, ink(0xFF2B2E36.toInt()))
    c.save()
    clip.rewind()
    clip.addRoundRect(-30f, 5f, 30f, 107f, 8.5f, 8.5f, Path.Direction.CW)
    c.clipPath(clip)
    c.drawColor(Color.BLACK)
    c.translate(-30f, 5f)
    heaven.draw(c, 60f, 102f, clock * (heaven.seconds / FeatureShot.LOOP))
    c.restore()
    // The plug.
    val y = mix(122f, 110f, go(0f, 0.3f) - go(3.9f, 4.2f))
    box(c, -5f, y, 5f, y + 20f, 2f, ink(Color.WHITE, 0.85f))
}

// ---- What's new and the pages of the app --------------------------------------------------------

/** A list of updates, each with a small picture that moves. */
private fun FeatureShot.thumbs(c: Canvas) {
    c.save()
    c.translate(0f, -39f * (go(1.2f, 1.9f) - go(3.6f, 4.1f)))
    for (i in 0..3) {
        val y = 10f + i * 39f
        box(c, -98f, y, 98f, y + 34f, 11f, ink(DARK, 0.85f))
        box(c, -92f, y + 5f, -48f, y + 29f, 6f, ink(accent, 0.45f))
        val x = -70f
        val m = y + 17f
        when (i) {
            0 -> box(c, x - 7f - 7f * abs(wave(2f)), m - 4f, x + 7f + 7f * abs(wave(2f)), m + 4f, 4f, ink(Color.BLACK))
            1 -> for (s in -1..1) c.drawCircle(x + s * 10f * abs(wave(1.5f)), m, 4f, ink(Color.BLACK))
            2 -> glyph(c, Glyphs.BOLT, x, m + 2f * wave(3f), 14f, GREEN)
            else -> beam(c, x, m, 14f, abs(wave(1f)))
        }
        line(c, -40f, y + 9f, 58f + (i * 23) % 30, 0.95f)
        line(c, -40f, y + 19f, 124f - (i * 29) % 40, 0.4f, 3f)
    }
    c.restore()
}

/** One card comes apart into an area for each feature. */
private fun FeatureShot.areas(c: Canvas) {
    val k = stay(0.7f, 3.3f)
    val icons = arrayOf(Icons.IMAGE, Icons.MOTION, Glyphs.TORCH, Icons.SHAKE)
    c.save()
    clip.rewind()
    clip.addRoundRect(-90f - 4f * k, 16f - 4f * k, 90f + 4f * k, 102f + 4f * k, 12f, 12f, Path.Direction.CW)
    c.clipPath(clip)
    for (i in icons.indices) {
        val x = if (i % 2 == 0) -1 else 1
        val y = if (i < 2) -1 else 1
        val gap = 4f * k
        val l = if (x < 0) -90f - gap else gap
        val t = if (y < 0) 16f - gap else 59f + gap
        box(c, l, t, l + 90f, t + 43f, 12f * k.coerceIn(0f, 1f), ink(DARK, 0.9f))
        tile(c, icons[i], l + 20f, t + 21.5f, 22f)
        line(c, l + 38f, t + 15f, 40f, 0.95f)
        line(c, l + 38f, t + 25f, 28f + i * 4f, 0.4f, 3f)
    }
    c.restore()
}

/** A settings page with its picture at the top. */
private fun FeatureShot.pictures(c: Canvas) {
    line(c, -88f, 10f, 56f, 1f, 5f)
    box(c, -92f, 22f, 92f, 72f, 12f, ink(accent, 0.45f))
    val k = stay(0.5f, 3f)
    val w = mix(16f, 60f, k)
    box(c, -w, 32f, w, 32f + mix(13f, 30f, k), 7f + 3f * k.coerceIn(0f, 1f), ink(Color.BLACK))
    val a = go(0.8f, 1.1f) - go(2.9f, 3.1f)
    box(c, -52f, 38f, -34f, 56f, 5f, ink(accent, a))
    line(c, -26f, 41f, 46f, a)
    line(c, -26f, 50f, 30f, 0.45f * a, 3f)
    for (i in 0..1) {
        val y = 78f + i * 26f
        box(c, -92f, y, 92f, y + 22f, 8f, ink(DARK, 0.85f))
        line(c, -80f, y + 9f, 62f - 14f * i, 0.9f)
        toggle(c, 74f, y + 11f, 1f, 1f)
    }
}

/** One crowded page becomes two. */
private fun FeatureShot.ownPages(c: Canvas) {
    val k = stay(0.7f, 3.3f)
    for (s in intArrayOf(-1, 1)) {
        val x = s * 46f * k
        box(c, x - 40f, 12f, x + 40f, 106f, 12f, ink(DARK))
        val y = mix(if (s < 0) 34f else 72f, 36f, k)
        tile(c, if (s < 0) Glyphs.DOWNLOAD else Icons.SPLIT, x + mix(-22f, 0f, k), y, mix(18f, 28f, k))
        if (s > 0 && k < 0.5f) tile(c, Glyphs.DOWNLOAD, -22f, 34f, 18f)
        val a = go(0.7f, 1f, k)
        line(c, x - 24f, 62f, 48f, 0.95f * a)
        for (i in 0..1) {
            line(c, x - 28f, 78f + i * 13f, 26f, 0.5f * a, 3f)
            toggle(c, x + 20f, 79.5f + i * 13f, 1f, a)
        }
    }
}

/** Rows drop in one after another and swing to rest. */
private fun FeatureShot.springs(c: Canvas) {
    for (i in 0..2) {
        val at = 0.15f + i * 0.16f
        val t = (clock - at).coerceAtLeast(0f)
        val off = 90f * exp(-6f * t) * cos(9f * t)
        val a = go(at, at + 0.2f) * (1f - go(3.8f, 4.1f))
        val y = 14f + i * 32f + off
        val dip = go(1.9f, 2.05f) - go(2.05f, 2.2f)
        val inset = if (i == 1) 5f * dip else 0f
        box(c, -92f + inset, y + inset / 2, 92f - inset, y + 27f - inset / 2, 10f, ink(DARK, 0.88f * a))
        line(c, -80f, y + 11.5f, 74f - i * 12f, 0.95f * a)
        toggle(c, 74f - inset, y + 13.5f, if (i == 1) pop(2.05f, 2.5f) else 1f, a)
    }
    finger(c, 74f, 60f, go(1.8f, 1.95f) - go(2.1f, 2.3f))
}

/** The two backgrounds, Smoke and Silk, behind the same clear card. */
private fun FeatureShot.styles(c: Canvas) {
    val silk = go(1.4f, 2f) - go(3.5f, 4.1f)
    c.drawRect(-half, 0f, half, 118f, ink(0xFF0B0C0F.toInt()))
    for (i in 0..5) c.drawCircle(-150f + i * 62f + 12f * wave(1f), 30f + (i * 41) % 70, 34f, ink(Color.WHITE, 0.05f * (1f - silk)))
    for (i in 0..4) hills(c, 24f + i * 20f, 60f * i + 24f * wave(1f), 9f, AppTheme.withAlpha(AppTheme.lighten(accent, 0.1f * i), (70 * silk).toInt()))
    box(c, -76f, 26f, 76f, 92f, 14f, ink(Color.BLACK, 0.5f))
    box(c, -76f, 26f, 76f, 92f, 14f, ink(Color.WHITE, 0.10f))
    for (i in 0..1) {
        tile(c, if (i == 0) Icons.BRUSH else Icons.PALETTE, -56f, 43f + i * 32f, 20f)
        line(c, -38f, 37f + i * 32f, 60f - i * 12f, 0.95f)
        line(c, -38f, 47f + i * 32f, 92f - i * 20f, 0.4f, 3f)
    }
}

/** Two quick taps, two pages, and both leave again. */
private fun FeatureShot.stuck(c: Canvas) {
    for (i in 0..2) {
        val k = if (i == 0) 1f else go(0.5f + i * 0.35f, 0.8f + i * 0.35f) - go(3.3f - i * 0.4f, 3.6f - i * 0.4f)
        if (k <= 0f) continue
        val x = i * 16f + 150f * (1f - k)
        val y = 12f + i * 7f
        box(c, -78f + x, y, 62f + x, 130f, 12f, ink(AppTheme.mix(0xFF16181E.toInt(), accent, 0.18f * i)))
        line(c, -66f + x, y + 11f, 48f, 0.95f, 5f)
        for (j in 0..2) line(c, -66f + x, y + 28f + j * 17f, 104f - j * 16f, 0.35f, 4f)
    }
    finger(c, -20f, 60f, go(0.4f, 0.55f) - go(0.6f, 0.75f) + go(0.8f, 0.95f) - go(1f, 1.15f))
}

// ---- parallax -----------------------------------------------------------------------------------

/** Beside someone: first a grey blur, then the leaves that belong there. */
private fun FeatureShot.smears(c: Canvas) {
    val x = 20f * wave(1f)
    leaves(c, -0.3f * x)
    val blur = 1f - go(1.5f, 2.2f) + go(3.9f, 4.2f)
    for (i in 0..5) person(c, x * (1f - i / 4f), ink(0xFF7C8A80.toInt(), 0.34f * blur), 2f * i)
    person(c, x, ink(0xFF101218.toInt()))
}

/** A tap finds the outline; from then on it moves on its own. */
private fun FeatureShot.objects(c: Canvas) {
    val free = go(1.9f, 2.4f) * (1f - go(3.8f, 4.1f))
    val x = sin((clock - 1.9f) * 4f) * free
    c.drawCircle(56f, 32f, 13f, ink(0xFFFFE2B0.toInt()))
    hills(c, 74f, -12f * x, 9f, AppTheme.mix(0xFF2A3042.toInt(), accent, 0.5f))
    hills(c, 96f, 30f - 6f * x, 7f, AppTheme.mix(0xFF1C2130.toInt(), accent, 0.3f))
    val at = -10f + 24f * x
    person(c, at, ink(0xFF090A0E.toInt()))
    val a = go(1f, 1.4f) * (1f - go(3.7f, 4f))
    if (a > 0f) {
        val p = outline(AppTheme.lighten(accent, 0.35f), a, 2.6f)
        p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(9f, 6f), -clock * 22f)
        person(c, at, p, 3f)
        p.pathEffect = null
        p.style = Paint.Style.FILL
    }
    finger(c, -10f, 78f, go(0.6f, 0.8f) - go(1f, 1.2f))
}

/** Torn lines beside a ball, and then a clean edge. */
private fun FeatureShot.edges(c: Canvas) {
    val x = 26f * wave(1f)
    hills(c, 58f, -0.3f * x, 9f, AppTheme.mix(0xFF2A3042.toInt(), accent, 0.55f))
    hills(c, 88f, 40f - 0.1f * x, 8f, AppTheme.mix(0xFF1C2130.toInt(), accent, 0.32f))
    val torn = 1f - go(1.6f, 2f) + go(3.9f, 4.2f)
    for (i in 0..8) {
        val y = 34f + i * 7f
        val side = 36f * sin(PI * (i + 1) / 10).toFloat()
        for (s in intArrayOf(-1, 1)) box(c, x + s * (side + 5f + (i * 5) % 7) - 6f, y, x + s * (side + 5f + (i * 5) % 7) + 6f, y + 2f, 1f, ink(0xFFFFC58A.toInt(), 0.9f * torn))
    }
    c.drawCircle(x, 64f, 36f, ink(0xFFE8854A.toInt()))
    c.drawCircle(x - 11f, 52f, 9f, ink(Color.WHITE, 0.25f))
}

// ---- apps into the island -----------------------------------------------------------------------

/** The player and the timer go in; the film and the photos stay out. */
private fun FeatureShot.pourApps(c: Canvas) {
    phone(c)
    val icons = arrayOf(Glyphs.NOTE, Glyphs.TIMER, Glyphs.PLAY, Icons.IMAGE)
    val back = go(3.6f, 4f)
    var gulp = 0f
    for (i in icons.indices) {
        val x = -63f + i * 42f
        val goes = i < 2
        val k = if (goes) go(0.7f + i * 0.8f, 1.3f + i * 0.8f) else 0f
        if (goes) gulp += go(1.15f + i * 0.8f, 1.3f + i * 0.8f) - go(1.3f + i * 0.8f, 1.8f + i * 0.8f)
        val a = if (goes) 1f else 1f - 0.65f * (go(0.4f, 0.8f) - back)
        val s = 32f * (1f - 0.75f * k)
        if (k < 1f) {
            box(c, mix(x, 0f, k) - s / 2, mix(84f, 34f, k) - s / 2, mix(x, 0f, k) + s / 2, mix(84f, 34f, k) + s / 2, s * 0.32f, ink(if (goes) accent else GREY, a))
            glyph(c, icons[i], mix(x, 0f, k), mix(84f, 34f, k), s * 0.55f, a = a)
        } else {
            // Back in its place for the next round.
            box(c, x - 16f, 68f, x + 16f, 100f, 10f, ink(accent, back))
            glyph(c, icons[i], x, 84f, 17.6f, a = back)
        }
    }
    black(c, -30f - 7f * gulp, 22f - gulp, 30f + 7f * gulp, 46f + 2f * gulp, 13f)
}

/** The app itself goes in, and the home screen stays where it is. */
private fun FeatureShot.pourPicture(c: Canvas) {
    phone(c)
    onScreen(c) {
        homeIcons(c, 1f)
        c.save()
        c.translate(0f, 160f * (1f - go(0f, 0.4f)))
        window(c, go(1f, 1.8f), appTint(), Glyphs.NOTE)
        c.restore()
    }
    val k = stay(1.7f, 3.5f)
    songPill(c, -30f - 14f * k, 30f + 14f * k, go(1.9f, 2.2f) - go(3.4f, 3.6f))
}

/** A single drop rises, hangs on by a neck and slips in. */
private fun FeatureShot.flow(c: Canvas) {
    phone(c)
    val k = go(0.3f, 1.9f)
    val y = mix(112f, 36f, k)
    val r = mix(30f, 10f, go(0.8f, 1.9f))
    val swell = go(1.7f, 2f) - go(2f, 2.7f)
    if (k < 1f) {
        val tint = appTint()
        if (Metaball.bridge(path, 0f, 36f, 13f, 0f, y, r, 72f)) c.drawPath(path, ink(tint))
        c.drawCircle(0f, y, r, ink(tint))
        glyph(c, Glyphs.NOTE, 0f, y, r * 0.9f, a = 1f - go(1.4f, 1.8f))
    }
    val w = 32f + 9f * swell + 3f * sin(clock * 14f) * go(1.9f, 2f) * (1f - go(2f, 3.2f))
    black(c, -w, 22f - 2f * swell, w, 46f + 3f * swell, 14f)
}

/** Light runs around a drop, and its shadow follows. */
private fun FeatureShot.light(c: Canvas) {
    val turn = clock / FeatureShot.LOOP * 2f * PI.toFloat()
    val lx = 20f * cos(turn)
    val ly = 48f + 8f * sin(turn)
    c.save()
    c.scale(1f, 0.22f, 0f, 104f)
    paint.shader = RadialGradient(-0.9f * lx, 104f, 46f, 0xB0000000.toInt(), Color.TRANSPARENT, Shader.TileMode.CLAMP)
    paint.alpha = 255
    c.drawCircle(-0.9f * lx, 104f, 46f, paint)
    c.restore()
    paint.shader = RadialGradient(lx, ly, 62f, intArrayOf(AppTheme.lighten(accent, 0.75f), accent, AppTheme.mix(accent, Color.BLACK, 0.75f)), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
    paint.alpha = 255
    val wob = 1.5f * wave(2f)
    rect.set(-37f - wob, 23f + wob, 37f + wob, 97f - wob)
    c.drawOval(rect, paint)
    paint.shader = null
    c.save()
    c.rotate(-20f, lx, ly - 6f)
    rect.set(lx - 9f, ly - 11f, lx + 9f, ly - 3f)
    c.drawOval(rect, ink(Color.WHITE, 0.75f))
    c.restore()
}

/** Blurred on one side of the line, sharp on the other. */
private fun FeatureShot.sharp(c: Canvas) {
    phone(c)
    val at = mix(-108f, 108f, go(0.6f, 2.2f) - go(3.7f, 4.1f))
    onScreen(c) {
        c.drawRect(-108f, 16f, 108f, 118f, ink(appTint()))
        c.save()
        c.clipRect(at, 16f, 108f, 118f)
        for (i in 4 downTo 1) {
            box(c, -84f - i * 3f, 58f - i * 3f, -44f + i * 3f, 98f + i * 3f, 12f, ink(Color.WHITE, 0.16f))
            for (j in 0..2) box(c, -28f - i * 2f, 62f + j * 14f - i * 1.6f, 74f - j * 18f + i * 2f, 66f + j * 14f + i * 1.6f, 5f, ink(Color.WHITE, 0.12f))
        }
        c.restore()
        c.save()
        c.clipRect(-108f, 16f, at, 118f)
        box(c, -84f, 58f, -44f, 98f, 9f, ink(Color.WHITE, 0.95f))
        glyph(c, Glyphs.NOTE, -64f, 78f, 24f, accent)
        for (j in 0..2) line(c, -28f, 62f + j * 14f, 102f - j * 18f, 0.95f)
        c.restore()
        if (at > -107f && at < 107f) c.drawRect(at - 0.8f, 16f, at + 0.8f, 118f, ink(Color.WHITE, 0.9f))
    }
    black(c, -30f, 22f, 30f, 46f, 12f)
}

/** After unlocking, after a film, after anything: each one goes in. */
private fun FeatureShot.reliable(c: Canvas) {
    phone(c)
    var gulp = 0f
    onScreen(c) {
        for ((i, g) in arrayOf(Icons.LOCK_OPEN, Glyphs.PLAY, Glyphs.NOTE).withIndex()) {
            val t = 0.15f + i * 1.2f
            gulp += go(t + 0.75f, t + 0.9f) - go(t + 0.9f, t + 1.3f)
            val k = go(t + 0.25f, t + 0.9f)
            if (clock < t || k >= 1f) continue
            val s = mix(30f, 8f, k)
            val y = mix(84f, 34f, k) + 70f * (1f - go(t, t + 0.3f))
            box(c, -s, y - s, s, y + s, s * 0.35f, ink(appTint()))
            glyph(c, g, 0f, y, s * 1.1f)
        }
    }
    black(c, -30f - 8f * gulp, 22f - gulp, 30f + 8f * gulp, 46f + 2f * gulp, 13f)
    for (i in 0..2) c.drawCircle(-10f + i * 10f, 34f, 2.8f, ink(GREEN, go(1f + i * 1.2f, 1.2f + i * 1.2f) * (1f - go(3.95f, 4.15f))))
}

/** One even way in: the marks it passes are all in line. */
private fun FeatureShot.steady(c: Canvas) {
    phone(c)
    onScreen(c) {
        val k = go(0.7f, 2.6f)
        for (i in 1..5) {
            val s = i / 6f
            val w = mix(108f, 12f, s)
            box(c, -w, mix(16f, 28f, s), w, mix(170f, 42f, s), mix(20f, 8f, s), outline(Color.WHITE, 0.45f * go(s - 0.05f, s + 0.05f, k) * (1f - go(3.3f, 3.8f)), 1.2f))
            paint.style = Paint.Style.FILL
        }
        c.save()
        c.translate(0f, 160f * (1f - go(0f, 0.4f)))
        window(c, k, appTint(), Glyphs.NOTE)
        c.restore()
    }
    black(c, -30f, 22f, 30f, 46f, 12f)
}

// ---- punches ------------------------------------------------------------------------------------

/** The ring slides sideways, then up, onto the camera. */
private fun FeatureShot.lineUp(c: Canvas) {
    phone(c)
    val back = go(3.6f, 4f)
    val x = 26f * (1f - go(0.7f, 1.5f) + back)
    val y = 12f * (1f - go(1.8f, 2.4f) + back)
    c.drawCircle(0f, 48f, 8f, ink(Color.BLACK))
    c.drawCircle(0f, 48f, 3f, ink(0xFF2A3350.toInt()))
    val done = go(2.4f, 2.7f) - back
    val color = AppTheme.mix(AppTheme.lighten(accent, 0.3f), GREEN, done.coerceIn(0f, 1f))
    c.drawCircle(x, 48f + y, 13f, outline(color, 1f, 2.6f))
    paint.style = Paint.Style.FILL
    slider(c, -60f, 88f, 120f, 0.5f + x / 80f)
    slider(c, -60f, 105f, 120f, 0.5f + y / 50f)
}

/** Out they go, a short swing, and rest. */
private fun FeatureShot.settle(c: Canvas) {
    phone(c)
    val t = (clock - 0.5f).coerceAtLeast(0f)
    val k = (1f - exp(-5f * t) * cos(13f * t)) * (1f - go(3.4f, 3.8f))
    for (s in intArrayOf(-1, 1)) {
        neck(c, 0f, 12f, s * 36f * k, 12f * k.coerceIn(0f, 1f), 30f, 40f)
        c.drawCircle(s * 36f * k, 40f, 12f * k.coerceIn(0f, 1f), ink(Color.BLACK))
    }
    c.drawCircle(0f, 40f, 12f, ink(Color.BLACK))
    c.drawCircle(0f, 40f, 3f, ink(0xFF2A3350.toInt()))
    val a = go(0.6f, 1f, k)
    c.save()
    c.rotate(120f * clock, -36f * k, 40f)
    c.drawCircle(-36f * k, 40f, 9f * a, ink(accent, a))
    c.drawCircle(-36f * k + 5f, 40f, 1.6f * a, ink(Color.WHITE, 0.8f * a))
    c.restore()
    c.drawCircle(-36f * k, 40f, 2.4f * a, ink(Color.BLACK))
    if (a > 0f) bars(c, 36f * k - 6.4f, 40f, a)
    // How far it swings, dying away.
    path.rewind()
    for (i in 0..80) {
        val s = i / 80f * 1.6f
        val py = 90f + 30f * exp(-5f * s) * cos(13f * s) * -0.7f
        if (i == 0) path.moveTo(-60f, py) else path.lineTo(-60f + i * 1.5f, py)
    }
    c.save()
    c.clipRect(-62f, 60f, -60f + 122f * (t / 1.6f).coerceIn(0f, 1f), 118f)
    c.drawPath(path, outline(AppTheme.lighten(accent, 0.3f), 1f - go(3.4f, 3.8f), 2.4f))
    paint.style = Paint.Style.FILL
    c.restore()
}

// ---- dots ---------------------------------------------------------------------------------------

/** The end of the pill lets go; a tap swaps the two. */
private fun FeatureShot.split(c: Canvas) {
    phone(c)
    c.save()
    c.translate(-14f, 0f)
    val k = stay(0.4f, 3.4f)
    val swap = go(2f, 2.4f) - go(3.7f, 4f)
    val x = mix(18f, 60f, k)
    neck(c, 22f, 12f, x, 12f, 34f)
    black(c, -46f, 22f, 34f, 46f, 12f)
    c.drawCircle(x, 34f, 12f, ink(Color.BLACK))
    glyph(c, Glyphs.NOTE, -33f, 34f, 13f, accent, 1f - swap)
    bars(c, 8f, 34f, 1f - swap)
    glyph(c, Glyphs.TIMER, -33f, 34f, 13f, ORANGE, swap)
    word(c, "4:59", 16f, 37.5f, 9.5f, swap)
    val a = go(0.7f, 1f, k)
    glyph(c, Glyphs.TIMER, x, 34f, 13f, ORANGE, a * (1f - swap))
    glyph(c, Glyphs.NOTE, x, 34f, 13f, accent, a * swap)
    finger(c, x, 34f, go(1.7f, 1.9f) - go(2f, 2.2f))
    c.restore()
}

/** A call, and a timer beside it in the same pill. */
private fun FeatureShot.two(c: Canvas) {
    phone(c)
    val k = stay(0.8f, 3.4f)
    val w = mix(34f, 62f, k)
    black(c, -w, 22f, w, 46f, 12f)
    glyph(c, Glyphs.PHONE, -w + 14f, 34f, 13f, GREEN)
    word(c, "1:24", -w + 40f, 37.5f, 9.5f, 1f)
    val a = go(0.6f, 1f, k)
    box(c, -0.6f, 28f, 0.6f, 40f, 0.6f, ink(Color.WHITE, 0.3f * a))
    glyph(c, Glyphs.TIMER, w - 48f, 34f, 13f, ORANGE, a)
    word(c, "4:59", w - 22f, 37.5f, 9.5f, a)
}

/** Wi-Fi and Bluetooth pass by; the song stays. */
private fun FeatureShot.toggles(c: Canvas) {
    phone(c)
    c.save()
    c.translate(-14f, 0f)
    for (i in 0..1) {
        val s = 0.4f + i * 1.8f
        val k = pop(s, s + 0.45f) * (1f - go(s + 1.2f, s + 1.6f))
        if (clock < s) continue
        val x = mix(18f, 58f, k)
        val r = 11.5f * k.coerceIn(0f, 1f)
        neck(c, 22f, 12f, x, r, 33f)
        dot(c, x, r, if (i == 0) Glyphs.WIFI else Glyphs.BLUETOOTH, AppTheme.lighten(accent, 0.3f), go(0.6f, 1f, k))
    }
    songPill(c, -46f, 34f)
    c.restore()
}

/** The slider makes the dots smaller and bigger. */
private fun FeatureShot.dotSize(c: Canvas) {
    phone(c)
    c.save()
    c.translate(-10f, 0f)
    val k = 1f - go(0.7f, 1.6f) + go(2.4f, 3.4f)
    songPill(c, -58f, 14f)
    val r = mix(6.5f, 12f, k)
    dot(c, 20f + r, r, Glyphs.TIMER, ORANGE)
    dot(c, 26f + 3f * r, r, Glyphs.DOWNLOAD, GREEN)
    c.translate(10f, 0f)
    box(c, -84f, 72f, 84f, 104f, 12f, ink(DARK, 0.9f))
    slider(c, -66f, 88f, 132f, k)
    finger(c, -66f + 132f * k, 88f, 0.9f)
    c.restore()
}

/** It swells, flicks a droplet, and the bubble catches it. */
private fun FeatureShot.character(c: Canvas) {
    phone(c)
    c.save()
    c.translate(-14f, 0f)
    val swell = go(0.3f, 0.7f) - go(0.7f, 0.95f)
    val k = stay(0.75f, 3.3f)
    val recoil = 5f * exp(-4f * (clock - 0.9f).coerceAtLeast(0f)) * sin((clock - 0.9f).coerceAtLeast(0f) * 15f)
    black(c, -52f + recoil, 22f - 2.5f * swell, 24f + 6f * swell + recoil, 46f + 2.5f * swell, 14f)
    glyph(c, Glyphs.NOTE, -39f + recoil, 34f, 13f, accent)
    bars(c, -3f + recoil, 34f, 1f)
    val x = mix(12f, 62f, k)
    val fly = ((clock - 1f) / 0.5f).coerceIn(0f, 1f)
    val caught = go(1.45f, 1.6f) - go(1.6f, 2f)
    val r = 10f * k.coerceIn(0f, 1f) + 2.5f * caught
    neck(c, 14f + recoil, 12f, x, r, 32f)
    if (fly > 0f && fly < 1f) c.drawCircle(mix(28f, x, fly), 34f - 22f * sin(PI * fly).toFloat(), 3.6f, ink(Color.BLACK))
    c.save()
    c.rotate(200f * k, x, 34f)
    dot(c, x, r, Glyphs.STAR, ORANGE, go(0.6f, 1f, k))
    c.restore()
    c.restore()
}

/** Two sliders: how long the neck holds, and how far off the bubble rests. */
private fun FeatureShot.stretch(c: Canvas) {
    phone(c)
    c.save()
    c.translate(-10f, 0f)
    val s = go(0.6f, 1.5f) - go(3.3f, 4f)
    val g = go(1.9f, 2.7f) - go(3.3f, 4f)
    songPill(c, -58f, 14f)
    val x = mix(32f, 48f, s) + 16f * g
    neck(c, 2f, 12f, x, 11f, if (g > 0.55f) 0f else 90f)
    dot(c, x, 11f, Glyphs.TIMER, ORANGE)
    c.translate(10f, 0f)
    box(c, -84f, 64f, 84f, 112f, 12f, ink(DARK, 0.9f))
    line(c, -72f, 76f, 30f, 0.9f)
    line(c, -72f, 96f, 22f, 0.9f)
    slider(c, -30f, 78f, 100f, 0.2f + 0.7f * s)
    slider(c, -30f, 98f, 100f, 0.2f + 0.6f * g)
    c.restore()
}

/** The row follows the pill a beat late, each dot after the one before. */
private fun FeatureShot.dotRow(c: Canvas) {
    phone(c)
    c.save()
    c.translate(-6f, 0f)
    fun at(late: Float) = 9f * sin((clock - late) / FeatureShot.LOOP * 4 * PI).toFloat()
    val p = -28f + at(0f)
    val marks = arrayOf(Glyphs.TIMER to ORANGE, Glyphs.DOWNLOAD to GREEN, Glyphs.BELL to Color.WHITE)
    var before = p + 20f
    for (i in 0..2) {
        val x = 14f + i * 21f + at(0.12f * (i + 1))
        neck(c, before, 10f, x, 9f, 27f)
        before = x
    }
    black(c, p - 26f, 22f, p + 30f, 46f, 12f)
    glyph(c, Glyphs.NOTE, p - 13f, 34f, 13f, accent)
    bars(c, p + 7f, 34f, 1f)
    for (i in 0..2) dot(c, 14f + i * 21f + at(0.12f * (i + 1)), 9.5f, marks[i].first, marks[i].second)
    c.restore()
}

/** A dot goes back in, and a wave runs through the pill to the dot that stays. */
private fun FeatureShot.wavePill(c: Canvas) {
    phone(c)
    c.save()
    c.translate(6f, 0f)
    val k = 1f - go(0.6f, 1.05f) + go(3.6f, 4.1f)
    val run = (clock - 1f) / 1.1f
    val x = mix(26f, 52f, k)
    neck(c, 30f, 12f, x, 11f, 28f)
    dot(c, x, 11f, Glyphs.TIMER, ORANGE, k)
    val kick = go(1.75f, 1.95f) - go(1.95f, 2.5f)
    path.rewind()
    fun bulge(px: Float) = if (run in 0f..1.2f) 6f * exp(-((px - mix(40f, -52f, run)) / 13f).let { it * it }) * sin(PI * (px + 42f) / 75f).toFloat() else 0f
    path.moveTo(-42f, 22f)
    for (i in 0..30) (-42f + i * 2.5f).let { path.lineTo(it, 22f - bulge(it)) }
    path.quadTo(45f, 22f, 45f, 34f)
    path.quadTo(45f, 46f, 33f, 46f)
    for (i in 30 downTo 0) (-42f + i * 2.5f).let { path.lineTo(it, 46f + bulge(it)) }
    path.quadTo(-54f, 46f, -54f, 34f)
    path.quadTo(-54f, 22f, -42f, 22f)
    path.close()
    c.drawPath(path, ink(Color.BLACK))
    glyph(c, Glyphs.NOTE, -40f, 34f, 13f, accent)
    bars(c, 18f, 34f, 1f)
    dot(c, -68f - 5f * kick, 11f, Glyphs.DOWNLOAD, GREEN)
    c.restore()
}

// ---- cards and the player -----------------------------------------------------------------------

/** Two cards, one after the other, each in a single move. */
private fun FeatureShot.cards(c: Canvas) {
    phone(c)
    val i = if (clock < 2.1f) 0 else 1
    val s = 0.2f + i * 2.1f
    val k = pop(s, s + 0.4f) * (1f - go(s + 1.4f, s + 1.65f))
    val a = card(c, if (clock < s) 0f else k, if (i == 0) 76f else 52f)
    val color = if (i == 0) accent else GREEN
    // Out of focus first, then clear; never outside the card.
    c.save()
    c.clipRect(rect)
    for (j in 3 downTo 0) {
        val blur = j * 2.4f * (1f - a)
        val f = a * if (a < 0.98f) 0.4f else if (j == 0) 1f else 0f
        c.drawCircle(-72f, 48f, 13f + blur, ink(color, f))
        box(c, -48f - blur, 41f - blur, 18f + blur, 45f + blur, 3f, ink(Color.WHITE, f))
        box(c, -48f - blur, 52f - blur, 50f + blur, 55f + blur, 3f, ink(Color.WHITE, 0.45f * f))
        if (i == 0) box(c, -84f - blur, 78f - blur, 84f + blur, 81f + blur, 3f, ink(color, f))
    }
    c.restore()
}

/** The same move twice: in steps, and at the display's full speed. */
private fun FeatureShot.fullSpeed(c: Canvas) {
    fun x(t: Float) = -72f * cos(2 * PI * t / FeatureShot.LOOP * 2).toFloat()
    val steps = (clock * 7f).toInt() / 7f
    for (row in 0..1) {
        val y = 34f + row * 50f
        box(c, -100f, y - 17f, 100f, y + 17f, 17f, ink(DARK, 0.7f))
        val t = if (row == 0) steps else clock
        if (row == 1) for (i in 9 downTo 1) x(t - i * 0.02f).let { box(c, it - 20f, y - 11f, it + 20f, y + 11f, 11f, ink(accent, 0.09f)) }
        box(c, x(t) - 20f, y - 11f, x(t) + 20f, y + 11f, 11f, ink(if (row == 0) GREY else accent))
    }
}

/** A finger pulls the card open, changes its mind, and flicks. */
private fun FeatureShot.flick(c: Canvas) {
    phone(c)
    val k = 0.62f * go(0.4f, 1.1f) - 0.4f * go(1.2f, 1.7f) + 0.78f * pop(1.9f, 2.3f) - go(3.4f, 3.8f)
    val a = card(c, k, 76f)
    c.save()
    c.clipRect(rect)
    box(c, -84f, 32f, -56f, 60f, 8f, ink(accent, a))
    line(c, -46f, 38f, 66f, 0.95f * a)
    line(c, -46f, 48f, 44f, 0.45f * a, 3f)
    line(c, -84f, 76f, 168f, 0.3f * a, 3f)
    c.restore()
    finger(c, 0f, 30f + 66f * k, go(0.2f, 0.4f) - go(2f, 2.2f))
}

/** The small row grows into the card instead of being cut. */
private fun FeatureShot.melt(c: Canvas) {
    phone(c)
    val k = go(0.6f, 1.7f) - go(3.2f, 3.9f)
    val w = mix(46f, 96f, k)
    black(c, -w, 22f, w, mix(46f, 98f, k), mix(12f, 20f, k))
    for (i in 0..3) {
        // The bars of the pill become the lines of the card.
        val x = mix(18f + i * 5f, -46f, k)
        val y = mix(34f, 38f + i * 14f, k)
        val wide = mix(2.4f, 120f - i * 22f, k)
        val tall = mix(4f + 6f * abs(sin(clock * 5f + i * 1.3f)), 4.5f, k)
        box(c, x, y - tall / 2, x + wide, y + tall / 2, 2f, ink(AppTheme.mix(accent, Color.WHITE, k), mix(1f, if (i == 0) 0.95f else 0.45f, k)))
    }
    val s = mix(7f, 17f, k)
    box(c, mix(-33f, -70f, k) - s, mix(34f, 50f, k) - s, mix(-33f, -70f, k) + s, mix(34f, 50f, k) + s, s * 0.4f, ink(accent))
    glyph(c, Glyphs.NOTE, mix(-33f, -70f, k), mix(34f, 50f, k), s * 1.1f)
}

private fun FeatureShot.playerInk(c: Canvas, color: Int) {
    box(c, -84f, 32f, -50f, 66f, 7f, ink(color))
    glyph(c, Glyphs.NOTE, -67f, 49f, 19f)
    line(c, -40f, 40f, 66f, 0.95f)
    line(c, -40f, 51f, 44f, 0.5f, 3f)
    line(c, -84f, 75f, 168f, 0.25f, 3f)
    box(c, -84f, 75f, -84f + 30f * clock, 78f, 1.5f, ink(color))
    glyph(c, Glyphs.PREV, -26f, 90f, 13f)
    glyph(c, Glyphs.PAUSE, 0f, 90f, 15f)
    glyph(c, Glyphs.NEXT, 26f, 90f, 13f)
}

/** Three covers, and a player in the colours of each. */
private fun FeatureShot.album(c: Canvas) {
    phone(c)
    val colors = intArrayOf(0xFFE8553F.toInt(), 0xFF35B08A.toInt(), 0xFF8E63E8.toInt())
    val each = FeatureShot.LOOP / 3
    val i = (clock / each).toInt().coerceIn(0, 2)
    val color = AppTheme.mix(colors[i], colors[(i + 1) % 3], go(each - 0.4f, each, clock - i * each))
    box(c, -96f, 22f, 96f, 104f, 20f, ink(AppTheme.mix(Color.BLACK, color, 0.38f)))
    playerInk(c, AppTheme.lighten(color, 0.15f))
}

/** The player turns to glass at once: what is behind it shines through. */
private fun FeatureShot.glass(c: Canvas) {
    phone(c)
    onScreen(c) {
        for (i in 0..3) c.drawCircle(-84f + i * 56f + 12f * wave(1f), 40f + (i % 2) * 50f, 24f, ink(intArrayOf(0xFFE8553F.toInt(), ORANGE, 0xFF35B08A.toInt(), 0xFF8E63E8.toInt())[i]))
    }
    val k = go(1f, 1.3f) - go(3.6f, 3.9f)
    box(c, -96f, 22f, 96f, 104f, 20f, ink(Color.BLACK, 1f - 0.62f * k))
    box(c, -96f, 22f, 96f, 104f, 20f, ink(Color.WHITE, 0.14f * k))
    box(c, -95f, 23f, 95f, 103f, 19f, outline(Color.WHITE, 0.55f * k, 1.4f))
    paint.style = Paint.Style.FILL
    playerInk(c, accent)
    toggle(c, 76f, 40f, k, 1f)
    finger(c, 76f, 40f, go(0.7f, 0.9f) - go(1.1f, 1.3f))
}

// ---- torch, shake and the rest ------------------------------------------------------------------

/** The card opens where the pill was, and nothing sticks out behind it. */
private fun FeatureShot.torchCard(c: Canvas) {
    phone(c)
    val k = stay(0.7f, 3.2f)
    val away = go(0.6f, 0.9f) - go(3.4f, 3.8f)
    val w = mix(38f, 11f, away)
    black(c, -w, 22f, w, 46f, 12f)
    glyph(c, Glyphs.TORCH, -26f, 34f, 13f, ORANGE, 1f - go(0f, 0.4f, away))
    word(c, "On", 24f, 37.5f, 9.5f, 1f - go(0f, 0.4f, away))
    if (k <= 0.02f) return
    val h = mix(24f, 90f, k)
    val s = mix(11f, 48f, k)
    black(c, -s, 22f, s, 22f + h, mix(12f, 20f, k.coerceIn(0f, 1f)))
    val a = go(0.6f, 1f, k)
    c.save()
    clip.rewind()
    clip.addRoundRect(-s, 22f, s, 22f + h, 20f, 20f, Path.Direction.CW)
    c.clipPath(clip)
    beam(c, -8f, 84f, 58f, 0.9f * a)
    glyph(c, Glyphs.TORCH, -8f, 90f, 26f, a = a)
    c.restore()
    box(c, 34f, 38f, 38f, 96f, 2f, ink(Color.WHITE, 0.25f * a))
    box(c, 34f, mix(96f, 46f, go(1.2f, 2.2f)), 38f, 96f, 2f, ink(Color.WHITE, a))
}

/** The control panel, and BetterUI's own torch button in it. */
private fun FeatureShot.torchTile(c: Canvas) {
    phone(c)
    val on = go(1f, 1.7f) - go(2.9f, 3.6f)
    val icons = arrayOf(Glyphs.WIFI, Glyphs.BLUETOOTH, Glyphs.TORCH, Glyphs.ROTATE, Glyphs.AIRPLANE, Glyphs.MOON, Glyphs.LOCATION, Glyphs.DND)
    box(c, -98f, 42f, 98f, 130f, 16f, ink(DARK, 0.75f))
    for (i in icons.indices) {
        val x = -69f + i % 4 * 46f
        val y = 63f + i / 4 * 38f
        val lit = if (i == 2) on else if (i == 0) 1f else 0f
        if (i == 2) beam(c, x, y, 34f, on)
        c.drawCircle(x, y, 15f, ink(AppTheme.mix(0xFF33363F.toInt(), if (i == 2) ORANGE else accent, lit)))
        glyph(c, icons[i], x, y, 16f)
    }
    finger(c, 23f, 63f, go(0.7f, 0.9f) - go(1f, 1.2f) + go(2.6f, 2.8f) - go(2.9f, 3.1f))
}

private fun FeatureShot.body(c: Canvas, inside: () -> Unit) {
    box(c, -26f, 10f, 26f, 108f, 10f, ink(0xFF08090B.toInt()))
    paint.shader = screen
    paint.alpha = 255
    box(c, -23.5f, 12.5f, 23.5f, 105.5f, 8f, paint)
    inside()
}

/** The same move again, and the app it opened closes. */
private fun FeatureShot.shakeLeave(c: Canvas) {
    fun swing(at: Float) = ((1 - cos(2 * PI * ((clock - at) / 0.36f).coerceIn(0f, 1f))) / 2).toFloat()
    c.save()
    c.rotate(34f * (swing(0.3f) + swing(0.7f) + swing(2.3f) + swing(2.7f)), 0f, 130f)
    body(c) {
        for (i in 0..5) box(c, -17f + i % 3 * 12.5f, 62f + i / 3 * 14f, -8f + i % 3 * 12.5f, 71f + i / 3 * 14f, 3f, ink(Color.WHITE, 0.6f))
        val k = go(1.1f, 1.4f) - go(3.1f, 3.4f)
        if (k > 0f) {
            box(c, -23.5f * k, 59f - 46.5f * k, 23.5f * k, 59f + 46.5f * k, 8f, ink(accent))
            glyph(c, Icons.PUNCHES, 0f, 59f, 28f * k)
        }
    }
    c.restore()
}

/** A long buzz runs to its end; a short one is short. */
private fun FeatureShot.buzz(c: Canvas) {
    val long = if (clock in 0.4f..2.2f) 1f else 0f
    val short = if (clock in 3f..3.25f) 1f else 0f
    val on = long + short
    c.save()
    c.translate(-58f + 1.8f * on * sin(clock * 90f), 0f)
    body(c) { glyph(c, Glyphs.TORCH, 0f, 59f, 24f, ORANGE, 0.35f + 0.65f * (go(0.9f, 1.1f) - go(3f, 3.2f))) }
    c.restore()
    for (s in intArrayOf(-1, 1)) for (i in 0..1) if (on > 0f) {
        rect.set(-58f - 36f - i * 9f, 59f - 24f - i * 6f, -58f + 36f + i * 9f, 59f + 24f + i * 6f)
        c.drawArc(rect, if (s < 0) 150f else -30f, 60f, false, outline(AppTheme.lighten(accent, 0.3f), 0.9f - 0.4f * i, 2.4f))
        paint.style = Paint.Style.FILL
    }
    for (row in 0..1) {
        val y = 44f + row * 30f
        val w = if (row == 0) 100f else 18f
        val k = if (row == 0) ((clock - 0.4f) / 1.8f) else ((clock - 3f) / 0.25f)
        box(c, 14f, y - 6f, 14f + w, y + 6f, 6f, ink(Color.WHITE, 0.18f))
        if (k > 0f) box(c, 14f, y - 6f, 14f + w * k.coerceIn(0.12f, 1f), y + 6f, 6f, ink(accent))
    }
}

/** Pictures of your own, dragged onto the icons of the status bar. */
private fun FeatureShot.statusPlace(c: Canvas) {
    box(c, -104f, 16f, 104f, 58f, 21f, ink(0xFF08090B.toInt()))
    word(c, "10:08", -70f, 43f, 16f, 0.95f)
    val spots = floatArrayOf(10f, 41f, 73f)
    val old = arrayOf(Icons.SIGNAL, Glyphs.WIFI, Glyphs.BATTERY)
    val own = arrayOf(Glyphs.STAR to ORANGE, Glyphs.HEART to 0xFFFF4F6D.toInt(), Glyphs.MOON to AppTheme.lighten(accent, 0.4f))
    val back = go(3.7f, 4.1f)
    var fx = 0f
    var fy = 0f
    var press = 0f
    for (i in 0..2) {
        val s = 0.3f + i * 1.05f
        val k = go(s + 0.15f, s + 0.75f)
        glyph(c, old[i], spots[i], 37f, 20f, a = 0.9f * (1f - go(0.7f, 1f, k) + back))
        val from = -44f + i * 44f
        val x = mix(from, spots[i], k)
        val y = mix(88f, 37f, k)
        box(c, from - 16f, 72f, from + 16f, 104f, 10f, ink(DARK, 0.8f))
        glyph(c, own[i].first, x, y, 22f, own[i].second, 1f - back)
        glyph(c, own[i].first, from, 88f, 22f, own[i].second, back)
        val p = go(s, s + 0.15f) - go(s + 0.8f, s + 0.95f)
        if (p > press) {
            press = p
            fx = x
            fy = y
        }
    }
    finger(c, fx, fy, press)
}

/** On its side the clock comes up by itself, and it keeps running. */
private fun FeatureShot.standbyTilt(c: Canvas) {
    val k = go(0.6f, 1.2f) - go(3.6f, 4.1f)
    c.save()
    c.translate(0f, 59f)
    c.rotate(-90f * (1f - k))
    val s = mix(0.56f, 1f, k)
    c.scale(s, s)
    box(c, -94f, -48f, 94f, 48f, 16f, ink(0xFF2B2E36.toInt()))
    box(c, -90f, -44f, 90f, 44f, 13f, ink(Color.BLACK))
    val a = go(1.1f, 1.5f) - go(3.5f, 3.7f)
    word(c, "10:08", -14f, 15f, 42f, 0.95f * a, 500)
    c.drawCircle(66f, 0f, 15f, outline(Color.WHITE, 0.2f * a, 3f))
    rect.set(51f, -15f, 81f, 15f)
    c.drawArc(rect, -90f, 360f * go(1.4f, 3.5f), false, outline(accent, a, 3f))
    paint.style = Paint.Style.FILL
    c.restore()
}

/** Another colour, and it has it that moment. */
private fun FeatureShot.buddyNow(c: Canvas) {
    val colors = intArrayOf(accent, 0xFFFF8A5B.toInt(), 0xFF35B08A.toInt())
    val i = if (clock < 1.2f || clock > 3.9f) 0 else if (clock < 2.5f) 1 else 2
    c.save()
    c.translate(-34f, 0f)
    buddy(c, colors[i])
    c.restore()
    for (j in 0..2) {
        val y = 27f + j * 32f
        if (j == i) {
            c.drawCircle(62f, y, 14f, outline(Color.WHITE, 0.95f, 2f))
            paint.style = Paint.Style.FILL
        }
        c.drawCircle(62f, y, 10.5f, ink(colors[j]))
    }
    finger(c, 62f, 59f, go(0.9f, 1.1f) - go(1.2f, 1.4f))
    finger(c, 62f, 91f, go(2.2f, 2.4f) - go(2.5f, 2.7f))
}

/** Volume down three times, and the picture stays. */
private fun FeatureShot.aodKey(c: Canvas) {
    var press = 0f
    for (i in 0..2) press += go(0.8f + i * 0.6f, 0.92f + i * 0.6f) - go(1f + i * 0.6f, 1.15f + i * 0.6f)
    box(c, 84f - 3f * press, 60f, 91f - 3f * press, 96f, 3f, ink(AppTheme.mix(GREY, Color.WHITE, 0.4f * press)))
    box(c, -88f, 12f, 88f, 170f, 24f, ink(0xFF2B2E36.toInt()))
    c.save()
    clip.rewind()
    clip.addRoundRect(-84f, 16f, 84f, 170f, 20f, 20f, Path.Direction.CW)
    c.clipPath(clip)
    c.drawColor(Color.BLACK)
    hills(c, 80f, 0f, 9f, AppTheme.mix(Color.BLACK, accent, 0.55f))
    hills(c, 100f, 50f, 8f, AppTheme.mix(Color.BLACK, accent, 0.25f))
    c.restore()
    word(c, "10:08", 0f, 58f, 28f, 0.85f, 300)
    glyph(c, Glyphs.VOLUME, 108f, 78f, 18f, a = 0.4f + 0.6f * press)
    finger(c, 98f, 78f, press)
}

/** A look at an app, a quick scroll in it, and it still goes in. */
private fun FeatureShot.flowBack(c: Canvas) {
    phone(c)
    val k = go(1.6f, 2.4f)
    val scroll = 46f * (go(0.7f, 1.2f))
    onScreen(c) {
        homeIcons(c, 1f)
        c.save()
        c.translate(0f, 160f * (1f - go(0f, 0.35f)))
        window(c, k, appTint(), null)
        val a = 1f - go(0f, 0.5f, k)
        val s = mix(1f, 0.15f, k)
        c.scale(s, s, 0f, 34f)
        for (i in 0..5) {
            val y = 56f + i * 24f - scroll
            if (y > 48f) {
                box(c, -92f, y, -76f, y + 16f, 5f, ink(Color.WHITE, 0.8f * a))
                line(c, -66f, y + 2f, 90f - (i * 29) % 40, 0.9f * a)
                line(c, -66f, y + 10f, 130f - (i * 37) % 50, 0.4f * a, 3f)
            }
        }
        c.restore()
    }
    finger(c, 40f, 98f - scroll, go(0.5f, 0.65f) - go(1.15f, 1.3f))
    val gulp = go(2.2f, 2.45f) - go(2.45f, 2.9f)
    val o = stay(2.3f, 3.5f)
    songPill(c, -30f - 14f * o - 4f * gulp, 30f + 14f * o + 4f * gulp, go(2.5f, 2.8f) - go(3.4f, 3.6f))
}

/** A phone that hums; [k] is how strongly. */
private fun FeatureShot.humming(c: Canvas, x: Float, k: Float) {
    c.save()
    c.translate(x + 2.2f * k * sin(clock * 80f), 0f)
    body(c) { glyph(c, Glyphs.NOTE, 0f, 59f, 24f) }
    c.restore()
    for (i in 0..2) {
        val a = ((k * 3f - i).coerceIn(0f, 1f)) * (0.75f + 0.25f * sin(clock * 11f - i))
        rect.set(x - 36f - i * 9f, 59f - 24f - i * 7f, x + 36f + i * 9f, 59f + 24f + i * 7f)
        for (s in intArrayOf(150, -30)) c.drawArc(rect, s.toFloat(), 60f, false, outline(AppTheme.lighten(accent, 0.3f), a, 2.6f))
        paint.style = Paint.Style.FILL
    }
}

/** From soft to strong with a slider of its own. */
private fun FeatureShot.musicStrength(c: Canvas) {
    val k = 0.2f + 0.8f * (go(0.6f, 1.7f) - go(2.9f, 3.9f))
    humming(c, -58f, k)
    box(c, 6f, 42f, 112f, 78f, 12f, ink(DARK, 0.85f))
    glyph(c, Glyphs.VIBRATE, 20f, 60f, 15f)
    slider(c, 34f, 60f, 64f, k)
    finger(c, 34f + 64f * k, 60f, 0.8f)
}

/** The melody moves past a line in the middle, over the buttons of a player. */
private fun FeatureShot.musicPlayer(c: Canvas) {
    box(c, -98f, 8f, 98f, 110f, 16f, ink(AppTheme.mix(0xFF0C0D10.toInt(), accent, 0.22f)))
    c.save()
    c.clipRect(-90f, 12f, 90f, 74f)
    val notes = intArrayOf(2, 2, 3, 4, 4, 3, 2, 1, 0, 0, 1, 2)
    for (i in -5..16) {
        val x = i * 22f - clock / FeatureShot.LOOP * 22f * 12f + 0f
        for (turn in 0..1) {
            val l = x + turn * 22f * 12f
            val hit = l <= 0f && l + 18f > 0f
            if (i in 0..11 || turn == 0) box(c, l, 60f - 10f * notes[i.mod(12)], l + 18f, 66f - 10f * notes[i.mod(12)], 3f, ink(if (hit) Color.WHITE else AppTheme.lighten(accent, 0.2f), if (l < -18f) 0.45f else 0.95f))
        }
    }
    c.restore()
    box(c, -0.8f, 14f, 0.8f, 74f, 0.8f, ink(Color.WHITE, 0.7f))
    glyph(c, Glyphs.REWIND, -36f, 92f, 16f)
    c.drawCircle(0f, 92f, 13f, ink(accent))
    glyph(c, Glyphs.PAUSE, 0f, 92f, 15f)
    glyph(c, Glyphs.FORWARD, 36f, 92f, 16f)
}

/** The song gets quieter, the vibration doesn't. */
private fun FeatureShot.musicVolume(c: Canvas) {
    humming(c, -58f, 0.8f)
    val v = 0.9f - 0.65f * (go(0.8f, 1.9f) - go(3.2f, 4f))
    for (row in 0..1) {
        val y = 42f + row * 34f
        val k = if (row == 0) v else 0.8f
        box(c, 6f, y - 13f, 112f, y + 13f, 13f, ink(DARK, 0.85f))
        box(c, 34f, y - 3f, 102f, y + 3f, 3f, ink(Color.WHITE, 0.2f))
        box(c, 34f, y - 3f, 34f + 68f * k, y + 3f, 3f, ink(if (row == 0) Color.WHITE else accent))
        glyph(c, if (row == 0) Glyphs.VOLUME else Glyphs.VIBRATE, 20f, y, 14f)
    }
}

// ---- build 44 -----------------------------------------------------------------------------------

/** A hole that hangs from the edge; two punches bud from it, then the record drops out. */
private fun FeatureShot.uShape(c: Canvas) {
    phone(c)
    val out = stay(0.5f, 3.4f)
    val drop = go(1.5f, 2f) - go(2.9f, 3.3f)
    val p = ink(Color.BLACK)
    CameraHole.neck(path, 0f, 31f, 9.5f, 15.5f)
    onScreen(c) { c.drawPath(path, p) }
    c.drawCircle(0f, 31f, 9.5f, p)
    for (s in intArrayOf(-1, 1)) {
        neck(c, 0f, 9.5f, s * 27f * out, 9f * out.coerceAtMost(1f), 26f, 31f)
        if (out > 0.02f) c.drawCircle(s * 27f * out, 31f, 9f * out.coerceAtMost(1.1f), ink(Color.BLACK))
    }
    if (out > 0.7f) {
        glyph(c, Glyphs.NOTE, -27f, 31f, 9f, accent, go(0.9f, 1.1f) * (1f - go(3.3f, 3.5f)))
        bars(c, 21f, 31f, go(0.9f, 1.1f) * (1f - go(3.3f, 3.5f)))
    }
    if (drop > 0f) {
        val y = mix(31f, 79f, drop)
        c.drawCircle(0f, y, 9f + 19f * drop, ink(Color.BLACK))
        c.drawCircle(0f, y, 12f * drop, ink(accent))
        c.drawCircle(0f, y, 3f * drop, ink(Color.BLACK))
    }
}

/** The wallpaper changes, and the app's rows and icon follow. */
private fun FeatureShot.autoColour(c: Canvas) {
    val looks = intArrayOf(0xFF3E7BF6.toInt(), 0xFFE0892B.toInt(), 0xFF14A394.toInt())
    val at = clock / 4.2f * 3f
    val i = at.toInt().coerceIn(0, 2)
    val k = go(0.72f, 1f, at - i)
    val now = AppTheme.mix(looks[i], looks[(i + 1) % 3], k)
    box(c, -98f, 12f, -34f, 150f, 14f, ink(0xFF08090B.toInt()))
    c.save()
    clip.rewind()
    clip.addRoundRect(-94f, 16f, -38f, 150f, 11f, 11f, Path.Direction.CW)
    c.clipPath(clip)
    c.drawRect(-94f, 16f, -38f, 150f, ink(AppTheme.mix(now, Color.BLACK, 0.45f)))
    c.drawCircle(-54f, 40f, 13f, ink(AppTheme.lighten(now, 0.55f)))
    hills(c, 78f, 0f, 9f, now)
    hills(c, 98f, 40f, 8f, AppTheme.mix(now, Color.BLACK, 0.6f))
    c.restore()
    // The colour runs over.
    for (n in 0..2) c.drawCircle(-20f + n * 9f, 59f, 2.2f, ink(now, 0.35f + 0.5f * (((clock * 2.4f + 2 - n) % 3f) / 3f)))
    for (n in 0..2) {
        val y = 18f + n * 30f
        box(c, 14f, y, 104f, y + 24f, 9f, ink(AppTheme.mix(0xFF16181E.toInt(), now, 0.22f)))
        c.drawCircle(27f, y + 12f, 6f, ink(now))
        line(c, 39f, y + 10f, 28f - n * 4f, 0.8f)
        box(c, 78f, y + 7f, 97f, y + 17f, 5f, ink(now))
        c.drawCircle(92f, y + 12f, 4f, ink(Color.WHITE))
    }
}

/** Someone in front of hills: the shadow slides under them as it tilts, and far away is soft. */
private fun FeatureShot.deeper(c: Canvas) {
    val x = wave(1f)
    val near = 1f + 0.05f * wave(2f)
    for (i in 4 downTo 0) c.drawCircle(62f - 6f * x, 32f, 13f + i * 3f, ink(0xFFFFE2B0.toInt(), if (i == 0) 1f else 0.12f))
    for (i in 3 downTo 0) hills(c, 62f - i * 1.5f, -8f * x, 9f, AppTheme.withAlpha(AppTheme.mix(0xFF2A3042.toInt(), accent, 0.5f), if (i == 0) 255 else 70))
    hills(c, 84f, 12f * x + 50f, 8f, AppTheme.mix(0xFF1C2130.toInt(), accent, 0.30f))
    c.save()
    c.translate(-26f + 22f * x, 0f)
    c.scale(near, near, 0f, 118f)
    for (i in 4 downTo 1) person(c, 11f - 5f * x, ink(Color.BLACK, 0.10f), i * 1.8f)
    person(c, 0f, ink(AppTheme.mix(0xFF0A0B10.toInt(), accent, 0.10f)))
    c.restore()
}

/** The new icon: a drop breaks off the pill, in one colour of the app after another. */
private fun FeatureShot.icon(c: Canvas) {
    val colors = AppTheme.ACCENTS
    val at = clock / 4.2f * colors.size
    val i = at.toInt() % colors.size
    val now = AppTheme.mix(colors[i].color, colors[(i + 1) % colors.size].color, go(0.6f, 1f, at - at.toInt()))
    box(c, -43f, 16f, 43f, 102f, 26f, ink(now))
    val k = 0.86f + 0.14f * wave(2f)
    c.save()
    c.translate(0f, 59f)
    c.scale(1.24f, 1.24f)
    val body = 0xFF0B0B0E.toInt()
    val x = 11f + 6f * k
    box(c, -26f, -10f, 6f, 10f, 10f, ink(body))
    if (Metaball.bridge(path, -4f, 0f, 10f, x, 0f, 8.5f, 26f)) c.drawPath(path, ink(body))
    c.drawCircle(x, 0f, 8.5f, ink(body))
    c.drawCircle(x, 0f, 5.2f, ink(AppTheme.lighten(now, 0.35f)))
    c.drawCircle(x, 0f, 3.2f, ink(body))
    for (n in 0..3) {
        val h = 2f + 3f * abs(sin(clock * 5f + n * 1.3f))
        box(c, -19f + n * 4.6f, -h, -16.6f + n * 4.6f, h, 1.2f, ink(Color.WHITE))
    }
    c.restore()
    for (n in colors.indices) {
        val s = if (n < colors.size / 2) -1 else 1
        c.drawCircle(s * (70f + (n % 3) * 20f), 59f, if (n == i) 7f else 5f, ink(colors[n].color, if (n == i) 1f else 0.55f))
    }
}

/** A list of permissions gets its ticks, one by one, behind a shield. */
private fun FeatureShot.privacy(c: Canvas) {
    box(c, -100f, 12f, 100f, 150f, 16f, ink(0xFF0E0F13.toInt()))
    tile(c, Icons.SHIELD, -66f, 50f + 2f * wave(1f), 42f)
    for (i in 0..3) {
        val y = 26f + i * 24f
        line(c, -28f, y, 64f - i * 9f, 0.85f)
        line(c, -28f, y + 8f, 86f - (i * 23) % 31, 0.3f, 3f)
        val k = (pop(0.5f + i * 0.35f, 0.9f + i * 0.35f) * (1f - go(3.6f, 4f))).coerceAtLeast(0f)
        if (k > 0f) {
            c.drawCircle(80f, y + 5f, 8f * k, ink(GREEN))
            path.rewind()
            path.moveTo(76.4f, y + 5f)
            path.lineTo(79f, y + 7.8f)
            path.lineTo(83.8f, y + 2.4f)
            c.drawPath(path, outline(Color.WHITE, k, 1.8f))
        }
    }
}

/** Labels turn over, one after another. */
private fun FeatureShot.names(c: Canvas) {
    val icons = arrayOf(Icons.PALETTE, Icons.IMAGE, Icons.BRUSH)
    for (i in 0..2) {
        val y = 18f + i * 30f
        val k = go(0.7f + i * 0.4f, 1.2f + i * 0.4f) - go(3.3f + i * 0.15f, 3.7f + i * 0.15f)
        box(c, -86f, y, 86f, y + 24f, 9f, ink(AppTheme.mix(0xFF16181E.toInt(), accent, 0.14f)))
        glyph(c, icons[i], -70f, y + 12f, 12f, accent)
        c.save()
        c.clipRect(-54f, y + 2f, 80f, y + 22f)
        line(c, -54f, y + 10f - 16f * k, 52f + i * 9f, 0.35f * (1f - k))
        line(c, -54f, y + 26f - 16f * k, 84f - i * 14f, 0.95f * k)
        c.restore()
    }
}
