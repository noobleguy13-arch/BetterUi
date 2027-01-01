/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Works out how near each part of a picture is, on the phone and offline, and what the picture
 * could look like behind its near parts. [Parallax] does this once, when a picture is picked.
 *
 * The depth comes from MiDaS v2.1 small (MIT licence, Intel ISL), its weights stored in 8 bits.
 */
object PictureDepth {
    /** The work is done at this width; edges are followed in the picture itself. */
    const val WIDTH = 320
    private const val MODEL = "depth/midas_small_v21_int8.tflite"
    private const val IN = 256

    /** 0 is far, 1 is near. [hole] marks what a near part hides or may uncover; [back] is the fill for it. */
    class Maps(val w: Int, val h: Int, val depth: FloatArray, val backDepth: FloatArray, val hole: BooleanArray, val back: IntArray, val backWidth: Int = w) {
        /** Red: depth, green: depth behind, blue: hole. */
        fun bitmap(): Bitmap {
            fun v(f: Float) = (f.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
            val px = IntArray(w * h) { (0xFF shl 24) or (v(depth[it]) shl 16) or (v(backDepth[it]) shl 8) or if (hole[it]) 255 else 0 }
            return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        }

        fun backBitmap(): Bitmap = Bitmap.createBitmap(back, backWidth, back.size / backWidth, Bitmap.Config.ARGB_8888)
    }

    /** What the user said about a point: in front, or part of the background. 0 is nothing. */
    const val NEAR: Byte = 1
    const val FAR: Byte = 2

    fun height(picture: Bitmap) = max(8, Math.round(picture.height * WIDTH / picture.width.toFloat()))

    /** [marks]: one of [NEAR], [FAR] and 0 for each point, or null. */
    fun of(context: Context, picture: Bitmap, marks: ByteArray? = null): Maps {
        val w = WIDTH
        val h = height(picture)
        val small = pixels(picture, w, h)
        val m = split(small, scale(estimate(context, pixels(picture, IN, IN)), IN, IN, w, h), w, h, marks)
        return repaint(m, pixels(picture, w * FINER, h * FINER))
    }

    /** What shows behind near parts, painted from the background around them; [px] is the picture, [FINER] times as big as [m]. */
    fun repaint(m: Maps, px: IntArray): Maps {
        // The whole of a thing in front is painted over, or its middle would be copied beside it.
        val cover = m.hole.copyOf()
        val behind = m.backDepth.copyOf()
        val queue = IntArray(cover.size)
        var n = 0
        for (i in cover.indices) if (cover[i]) queue[n++] = i
        var head = 0
        while (head < n) {
            val i = queue[head++]
            val x = i % m.w
            fun next(j: Int) {
                if (cover[j] || m.depth[j] < behind[i] + 0.12f) return
                cover[j] = true
                behind[j] = behind[i]
                queue[n++] = j
            }
            if (x > 0) next(i - 1)
            if (x < m.w - 1) next(i + 1)
            if (i >= m.w) next(i - m.w)
            if (i < cover.size - m.w) next(i + m.w)
        }
        val w = m.w * FINER
        val h = m.h * FINER
        fun at(i: Int) = i / w / FINER * m.w + i % w / FINER
        val start = Bitmap.createScaledBitmap(m.backBitmap(), w, h, true)
        val back = IntArray(w * h).also { start.getPixels(it, 0, w, 0, 0, w, h) }
        val painted = PictureFill.paint(px, w, h, BooleanArray(w * h) { m.hole[at(it)] }, BooleanArray(w * h) { cover[at(it)] }, FloatArray(w * h) { behind[at(it)] }, back) ?: return m
        return between(m, px, painted)
    }

    /**
     * Behind a tree can be a hill, and only behind that the sky. The back is one picture, so far it
     * has the farthest of them; here the strip along each outline gets what is next behind it
     * instead. Otherwise sky would show between the tree and the hill as they move apart.
     */
    private fun between(m: Maps, px: IntArray, painted: IntArray): Maps {
        val w = m.w
        val h = m.h
        val n = w * h
        val high = spread(m.depth, w, h, 2, true)
        val low = spread(m.depth, w, h, 2, false)
        val flat = BooleanArray(n) { high[it] - low[it] < 0.05f }
        val rim = spread(m.depth, w, h, 3, true)
        // Only something of some size is a layer; specks left along an outline aren't.
        val wide = spread(m.depth, w, h, WIDE, true).let { a -> spread(m.depth, w, h, WIDE, false).let { b -> FloatArray(n) { if (a[it] - b[it] < 0.05f) 1f else 0f } } }
        val layer = spread(wide, w, h, WIDE, true).let { a -> BooleanArray(n) { a[it] > 0f && flat[it] } }
        // From every outline into what is in front: which point lies next to it, a layer farther back.
        var from = IntArray(n) { -1 }
        repeat((w * 0.1f).toInt()) {
            val to = from.copyOf()
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                if (from[i] >= 0 || !m.hole[i]) continue
                val own = (if (flat[i]) m.depth[i] else rim[i]) - LAYER
                fun look(j: Int) {
                    val q = if (layer[j] && m.depth[j] < own) j else from[j]
                    if (q >= 0 && m.depth[q] < own && (to[i] < 0 || m.depth[q] > m.depth[to[i]])) to[i] = q
                }
                if (x > 0) look(i - 1)
                if (x < w - 1) look(i + 1)
                if (y > 0) look(i - w)
                if (y < h - 1) look(i + w)
            }
            from = to
        }
        val set = BooleanArray(n) { from[it] >= 0 && m.depth[from[it]] > m.backDepth[it] + LAYER }
        if (set.none { it }) return Maps(w, h, m.depth, m.backDepth, m.hole, painted, w * FINER)
        val z = FloatArray(n) { if (set[it]) m.depth[from[it]] else m.depth[it] }
        val fw = w * FINER
        val fh = h * FINER
        fun at(i: Int) = i / fw / FINER * w + i % fw / FINER
        val guess = IntArray(fw * fh) { i -> if (set[at(i)]) from[at(i)].let { q -> px[q / w * FINER * fw + q % w * FINER] } else px[i] }
        val next = PictureFill.paint(px, fw, fh, BooleanArray(fw * fh) { set[at(it)] }, BooleanArray(fw * fh) { set[at(it)] || !flat[at(it)] }, FloatArray(fw * fh) { z[at(it)] }, guess) ?: guess
        for (i in painted.indices) if (set[at(i)]) painted[i] = next[i]
        return Maps(w, h, m.depth, FloatArray(n) { if (set[it]) z[it] else m.backDepth[it] }, m.hole, painted, fw)
    }

    /** Parts further apart than this count as one behind the other. */
    private const val LAYER = 0.06f
    /** Half of how wide a part has to be to count as a layer. */
    private const val WIDE = 6

    /** How much finer the painted background is than the depth. */
    private const val FINER = 2

    fun asset(context: Context, name: String): ByteBuffer {
        val bytes = context.assets.open(name).use { it.readBytes() }
        return ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
    }

    /** Shrinks by halves first, so fine detail averages out instead of flickering through. */
    fun pixels(src: Bitmap, w: Int, h: Int): IntArray {
        var b = src
        while (b.width >= w * 2 && b.height >= h * 2) b = Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true)
        b = Bitmap.createScaledBitmap(b, w, h, true)
        return IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
    }

    /**
     * The model looks twice, the second time in a mirror, and the two are averaged: its mistakes
     * differ from one to the other, what is really there doesn't.
     */
    private fun estimate(context: Context, px: IntArray): FloatArray {
        val model = asset(context, MODEL)
        return Interpreter(model, Interpreter.Options().setNumThreads(4)).use { net ->
            val a = infer(net, px)
            val b = infer(net, mirror(px))
            FloatArray(a.size) { 0.5f * (a[it] + b[it / IN * IN + IN - 1 - it % IN]) }
        }
    }

    private fun mirror(px: IntArray) = IntArray(px.size) { px[it / IN * IN + IN - 1 - it % IN] }

    private fun infer(net: Interpreter, px: IntArray): FloatArray {
        val input = ByteBuffer.allocateDirect(IN * IN * 3 * 4).order(ByteOrder.nativeOrder())
        for (p in px) {
            input.putFloat(((p shr 16 and 255) / 255f - 0.485f) / 0.229f)
            input.putFloat(((p shr 8 and 255) / 255f - 0.456f) / 0.224f)
            input.putFloat(((p and 255) / 255f - 0.406f) / 0.225f)
        }
        input.rewind()
        val output = ByteBuffer.allocateDirect(IN * IN * 4).order(ByteOrder.nativeOrder())
        net.run(input, output)
        output.rewind()
        return FloatArray(IN * IN).also { output.asFloatBuffer().get(it) }
    }

    /** From a raw depth estimate to clean layers. Pure arithmetic, so it can be tested without a phone. */
    fun split(px: IntArray, raw: FloatArray, w: Int, h: Int, marks: ByteArray? = null): Maps {
        val n = w * h
        val sorted = raw.copyOf().also { it.sort() }
        val lo = sorted[(n * 0.02f).toInt()]
        val span = max(sorted[(n * 0.98f).toInt()] - lo, 1e-6f)
        var d = FloatArray(n) { ((raw[it] - lo) / span).coerceIn(0f, 1f) }

        // The estimate is blurry: pull its edges onto the picture's own.
        val guided = follow(px, d, w, h, 6)
        // Never beyond what was estimated around it, or bright and dark rims get a depth of their own.
        val least = spread(d, w, h, 6, false)
        val most = spread(d, w, h, 6, true)
        d = FloatArray(n) { guided[it].coerceIn(least[it], most[it]) }

        // Slopes at an outline become steps: each point joins the side it is closer to.
        repeat(5) {
            val low = spread(d, w, h, 2, false)
            val high = spread(d, w, h, 2, true)
            d = FloatArray(n) { if (high[it] - low[it] > 0.08f) (if (d[it] - low[it] > high[it] - d[it]) high[it] else low[it]) else d[it] }
        }
        d = median(d, w, h)
        if (marks != null) d = place(d, marks, w, h)
        val sharp = grow(d, w, h)
        d = soften(sharp, w, h)

        // A hole is wherever something farther lies within reach, but only across a sudden step: a lawn
        // or a table that runs towards the camera hides nothing of itself.
        val reach = (w * 0.17f).toInt()
        val far = spread(sharp, w, h, reach, false)
        val own = slide(sharp, w, h, reach)
        val near = FloatArray(n) { if (own[it] - far[it] > 0.12f) 1f else 0f }
        val hole = spread(near, w, h, 3, true).let { m -> BooleanArray(n) { m[it] > 0.5f } }

        // Filled in from around it, the far parts counting most.
        val c = Array(4) { k -> FloatArray(n) { if (k == 3) d[it] else (px[it] shr (16 - 8 * k) and 255) / 255f } }
        val weight = FloatArray(n) { if (hole[it]) 0f else exp(-6f * d[it]) }
        val f = fill(c, weight, w, h)
        fun v(x: Float) = (x.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return Maps(
            w, h, d,
            FloatArray(n) { if (hole[it]) f[3][it] else d[it] },
            hole,
            IntArray(n) { (0xFF shl 24) or (v(f[0][it]) shl 16) or (v(f[1][it]) shl 8) or v(f[2][it]) },
        )
    }

    /**
     * A guided filter (He, Sun and Tang) with the picture's three colours as the guide: around each
     * point, [d] is redrawn as a mix of the colours there. Brightness alone, which did this before,
     * can't tell a red thing from an equally bright blue sky.
     */
    private fun follow(px: IntArray, d: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val n = w * h
        val c = Array(3) { k -> FloatArray(n) { (px[it] shr (16 - 8 * k) and 255) / 255f } }
        val mc = Array(3) { box(c[it], w, h, r) }
        val md = box(d, w, h, r)
        val cd = Array(3) { k -> box(FloatArray(n) { c[k][it] * d[it] }, w, h, r) }
        // rr, rg, rb, gg, gb, bb
        val cc = arrayOf(0 to 0, 0 to 1, 0 to 2, 1 to 1, 1 to 2, 2 to 2).map { (i, j) -> box(FloatArray(n) { c[i][it] * c[j][it] }, w, h, r) }
        val a = Array(3) { FloatArray(n) }
        val b = FloatArray(n)
        for (i in 0 until n) {
            val m0 = mc[0][i]; val m1 = mc[1][i]; val m2 = mc[2][i]
            val rr = cc[0][i] - m0 * m0 + EVEN
            val rg = cc[1][i] - m0 * m1
            val rb = cc[2][i] - m0 * m2
            val gg = cc[3][i] - m1 * m1 + EVEN
            val gb = cc[4][i] - m1 * m2
            val bb = cc[5][i] - m2 * m2 + EVEN
            // The inverse of that 3 x 3 table, which is its own mirror image.
            val i00 = gg * bb - gb * gb
            val i01 = gb * rb - rg * bb
            val i02 = rg * gb - gg * rb
            val i11 = rr * bb - rb * rb
            val i12 = rb * rg - rr * gb
            val i22 = rr * gg - rg * rg
            val det = rr * i00 + rg * i01 + rb * i02
            val v0 = cd[0][i] - m0 * md[i]
            val v1 = cd[1][i] - m1 * md[i]
            val v2 = cd[2][i] - m2 * md[i]
            a[0][i] = (i00 * v0 + i01 * v1 + i02 * v2) / det
            a[1][i] = (i01 * v0 + i11 * v1 + i12 * v2) / det
            a[2][i] = (i02 * v0 + i12 * v1 + i22 * v2) / det
            b[i] = md[i] - a[0][i] * m0 - a[1][i] * m1 - a[2][i] * m2
        }
        val ma = Array(3) { box(a[it], w, h, r) }
        val mb = box(b, w, h, r)
        return FloatArray(n) { ma[0][it] * c[0][it] + ma[1][it] * c[1][it] + ma[2][it] * c[2][it] + mb[it] }
    }

    /** Colour differences smaller than about this, squared, are not followed. */
    private const val EVEN = 1e-3f

    fun scale(s: FloatArray, sw: Int, sh: Int, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val fy = ((y + 0.5f) * sh / h - 0.5f).coerceIn(0f, sh - 1f)
            val y0 = fy.toInt()
            val y1 = min(y0 + 1, sh - 1)
            for (x in 0 until w) {
                val fx = ((x + 0.5f) * sw / w - 0.5f).coerceIn(0f, sw - 1f)
                val x0 = fx.toInt()
                val x1 = min(x0 + 1, sw - 1)
                val u = fx - x0
                val v = fy - y0
                out[y * w + x] = (s[y0 * sw + x0] * (1 - u) + s[y0 * sw + x1] * u) * (1 - v) + (s[y1 * sw + x0] * (1 - u) + s[y1 * sw + x1] * u) * v
            }
        }
        return out
    }

    /** One pass along rows; the result is turned on its side, so two passes do both directions. */
    private inline fun rows(s: FloatArray, w: Int, h: Int, line: (FloatArray, Int, FloatArray) -> Unit): FloatArray {
        val out = FloatArray(w * h)
        val row = FloatArray(w)
        for (y in 0 until h) {
            line(s, y * w, row)
            for (x in 0 until w) out[x * h + y] = row[x]
        }
        return out
    }

    private fun box(s: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        fun pass(a: FloatArray, w: Int, h: Int) = rows(a, w, h) { src, at, out ->
            var sum = 0f
            for (i in -r..r) sum += src[at + i.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                out[x] = sum / (2 * r + 1)
                sum += src[at + min(x + r + 1, w - 1)] - src[at + max(x - r, 0)]
            }
        }
        return pass(pass(s, w, h), h, w)
    }

    /** The highest ([up]) or lowest value within [r] each way. */
    private fun spread(s: FloatArray, w: Int, h: Int, r: Int, up: Boolean): FloatArray {
        fun pass(a: FloatArray, w: Int, h: Int): FloatArray {
            // Candidates still in reach, best first.
            val queue = IntArray(w)
            return rows(a, w, h) { src, at, out ->
                var head = 0
                var tail = 0
                var next = 0
                for (x in 0 until w) {
                    while (next <= min(x + r, w - 1)) {
                        val v = src[at + next]
                        while (tail > head && (if (up) src[at + queue[tail - 1]] <= v else src[at + queue[tail - 1]] >= v)) tail--
                        queue[tail++] = next++
                    }
                    while (queue[head] < x - r) head++
                    out[x] = src[at + queue[head]]
                }
            }
        }
        return pass(pass(s, w, h), h, w)
    }

    /** Moves what the user marked in front of everything else, or back to what is around it. */
    private fun place(d: FloatArray, marks: ByteArray, w: Int, h: Int): FloatArray {
        val out = d.copyOf()
        // Room in front: the rest keeps its order, a little closer together.
        if (marks.any { it == NEAR }) for (i in out.indices) out[i] = if (marks[i] == NEAR) 0.88f + 0.12f * d[i] else 0.75f * d[i]
        val seen = BooleanArray(d.size)
        val queue = IntArray(d.size)
        for (start in d.indices) {
            if (marks[start] != FAR || seen[start]) continue
            // One thing at a time, each to its own surroundings.
            var n = 0
            queue[n++] = start
            seen[start] = true
            var head = 0
            while (head < n) {
                val i = queue[head++]
                val x = i % w
                fun next(j: Int) {
                    if (marks[j] == FAR && !seen[j]) {
                        seen[j] = true
                        queue[n++] = j
                    }
                }
                if (x > 0) next(i - 1)
                if (x < w - 1) next(i + 1)
                if (i >= w) next(i - w)
                if (i < d.size - w) next(i + w)
            }
            val inside = FloatArray(d.size)
            var sum = 0f
            for (k in 0 until n) {
                inside[queue[k]] = 1f
                sum += out[queue[k]]
            }
            val old = sum / n
            val rim = spread(inside, w, h, RIM, true)
            val reach = spread(inside, w, h, RIM * 3, true)
            // Beyond the rim, where the estimate no longer smears the thing itself outwards.
            val around = d.indices.filter { reach[it] > 0f && rim[it] == 0f && marks[it] != NEAR }.map { out[it] }.sorted()
            var to = if (around.isEmpty()) 0f else around[around.size / 10]
            // Nothing farther around it, like a sky taken for something near: all the way back.
            if (to > old - 0.08f) to = 0f
            for (i in out.indices) {
                if (inside[i] > 0f) out[i] = min(out[i], to)
                else if (rim[i] > 0f && marks[i] != NEAR && out[i] > to && out[i] > old - 0.15f) out[i] = to
            }
        }
        return out
    }

    /** How far beside a thing the depth estimate still counts as part of it. */
    private const val RIM = 2

    /** The lowest value to be reached in [r] small steps without crossing an outline. */
    private fun slide(d: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        var a = d.copyOf()
        var b = FloatArray(d.size)
        repeat(r) { time ->
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                var low = a[i]
                fun look(j: Int) {
                    if (a[j] < low && d[j] - d[i] < STEP && d[i] - d[j] < STEP) low = a[j]
                }
                if (x > 0) look(i - 1)
                if (x < w - 1) look(i + 1)
                if (y > 0) look(i - w)
                if (y < h - 1) look(i + w)
                // Every other time also across corners, which comes close to a circle.
                if (time % 2 == 0) {
                    if (x > 0 && y > 0) look(i - w - 1)
                    if (x < w - 1 && y > 0) look(i - w + 1)
                    if (x > 0 && y < h - 1) look(i + w - 1)
                    if (x < w - 1 && y < h - 1) look(i + w + 1)
                }
                b[i] = low
            }
            val t = a
            a = b
            b = t
        }
        return a
    }

    /** More than this from one point to the next is an outline. */
    private const val STEP = 0.03f

    /** Takes out specks beside an outline and evens the outline itself. */
    private fun median(s: FloatArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        val near = FloatArray(49)
        for (y in 0 until h) for (x in 0 until w) {
            var i = 0
            for (dy in -3..3) for (dx in -3..3) near[i++] = s[(y + dy).coerceIn(0, h - 1) * w + (x + dx).coerceIn(0, w - 1)]
            near.sort()
            out[y * w + x] = near[24]
        }
        return out
    }

    /** Near parts get two points bigger, so their soft rim goes along with them. */
    private fun grow(s: FloatArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var m = 0f
            for (dy in -2..2) for (dx in -2..2) {
                if ((dy == 2 || dy == -2) && dx != 0) continue
                m = max(m, s[(y + dy).coerceIn(0, h - 1) * w + (x + dx).coerceIn(0, w - 1)])
            }
            out[y * w + x] = m
        }
        return out
    }

    private fun soften(s: FloatArray, w: Int, h: Int): FloatArray {
        fun pass(a: FloatArray, w: Int, h: Int) = rows(a, w, h) { src, at, out ->
            for (x in 0 until w) out[x] = 0.25f * src[at + max(x - 1, 0)] + 0.5f * src[at + x] + 0.25f * src[at + min(x + 1, w - 1)]
        }
        return pass(pass(s, w, h), h, w)
    }

    /** Fills where [weight] is 0 from ever coarser copies of what is around it. */
    private fun fill(c: Array<FloatArray>, weight: FloatArray, w: Int, h: Int): Array<FloatArray> {
        if (min(w, h) <= 2) {
            val sum = weight.sum()
            if (sum <= 0f) return c
            return Array(c.size) { k ->
                var v = 0f
                for (i in weight.indices) v += c[k][i] * weight[i]
                FloatArray(w * h) { v / sum }
            }
        }
        val w2 = (w + 1) / 2
        val h2 = (h + 1) / 2
        val sw = FloatArray(w2 * h2)
        val sc = Array(c.size) { FloatArray(w2 * h2) }
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val j = (y / 2) * w2 + x / 2
            sw[j] += weight[i]
            for (k in c.indices) sc[k][j] += c[k][i] * weight[i]
        }
        for (j in sw.indices) if (sw[j] > 0f) for (k in c.indices) sc[k][j] /= sw[j]
        for (j in sw.indices) sw[j] = min(sw[j], 1f)
        val coarse = fill(sc, sw, w2, h2)
        return Array(c.size) { k ->
            val up = scale(coarse[k], w2, h2, w2 * 2, h2 * 2)
            FloatArray(w * h) { i -> c[k][i] * weight[i] + up[i / w * w2 * 2 + i % w] * (1f - weight[i]) }
        }
    }
}
