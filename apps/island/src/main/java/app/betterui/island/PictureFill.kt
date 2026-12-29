/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Paints what could be behind something, out of small patches of the picture around it: leaves go on
 * as leaves and a wall as a wall. It works from coarse to fine, each time looking for the patches that
 * fit best (PatchMatch) and laying them over each other. Pure arithmetic, no model.
 */
object PictureFill {
    /** Patches are 2 * R + 1 points wide. */
    private const val R = 3
    /** How much a patch from another height costs: skies stay up and lawns stay down. */
    private const val LEVEL = 1.5f
    private const val ACROSS = 0.05f
    /** And one from nearer or farther than what is painted. */
    private const val DEPTH = 1f

    /** One size of the picture: [c] is colour, 3 numbers a point; [hole] is to be painted, [use] may be copied from. */
    private class Size(val w: Int, val h: Int, val c: FloatArray, val hole: BooleanArray, val use: BooleanArray, val z: FloatArray)

    /**
     * [px] is the picture, [hole] what will show, [cover] all of what is in front (never copied from),
     * [z] how near the background is, also behind the cover, and [start] a first guess. Returns the picture with the hole painted, or null when
     * there is too little to copy from.
     */
    fun paint(px: IntArray, w: Int, h: Int, hole: BooleanArray, cover: BooleanArray, z: FloatArray, start: IntArray): IntArray? {
        fun colours(p: IntArray) = FloatArray(p.size * 3) { (p[it / 3] shr (16 - 8 * (it % 3)) and 255) / 255f }
        val sizes = ArrayList<Size>()
        val use = BooleanArray(w * h) { !cover[it] }
        // The finest size only paints what can show; the coarser ones all of it, so nothing leaks in.
        sizes += Size(w, h, colours(px), hole, use, z)
        sizes += half(Size(w, h, sizes[0].c, cover, use, z))
        while (min(sizes.last().w, sizes.last().h) > 48) sizes += half(sizes.last())
        // What a patch may be copied from, at every size that has any.
        while (sizes.isNotEmpty() && sources(sizes.last()).size < 60) sizes.removeAt(sizes.size - 1)
        if (sizes.isEmpty()) return null

        var guess = Size(w, h, colours(start), hole, use, z)
        level(guess, sizes[0])
        while (guess.w != sizes.last().w) guess = half(guess, true)
        var c = guess.c
        var match: IntArray? = null
        var above = sizes.last()
        for (k in sizes.indices.reversed()) {
            val s = sizes[k]
            if (s !== above) c = larger(c, above, s)
            for (i in 0 until s.w * s.h) if (!s.hole[i]) for (j in 0..2) c[i * 3 + j] = s.c[i * 3 + j]
            val from = sources(s)
            var m = match?.let { spread(it, above, s, from) } ?: random(s, from)
            val rounds = if (k == sizes.size - 1) 14 else if (k == 0) 2 else 5
            for (round in 0 until rounds) {
                m = search(s, c, m, from, if (k == 0) 2 else 4)
                c = lay(s, c, m, k == 0 && round == rounds - 1)
            }
            match = m
            above = s
        }
        return IntArray(w * h) { i ->
            if (!hole[i]) px[i] else {
                fun v(j: Int) = (c[i * 3 + j].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                (0xFF shl 24) or (v(0) shl 16) or (v(1) shl 8) or v(2)
            }
        }
    }

    /** A better first guess where there is background left and right at the same height: from one to the other. */
    private fun level(guess: Size, s: Size) {
        val w = s.w
        for (y in 0 until s.h) {
            var x = 0
            while (x < w) {
                if (s.use[y * w + x]) {
                    x++
                    continue
                }
                val from = x - 1
                while (x < w && !s.use[y * w + x]) x++
                for (a in from + 1 until x) for (k in 0..2) {
                    // A few points in, clear of the soft rim of what is in front.
                    val l = if (from >= 0) s.c[(y * w + max(from - 3, 0)) * 3 + k] else -1f
                    val r = if (x < w) s.c[(y * w + min(x + 3, w - 1)) * 3 + k] else -1f
                    val u = (a - from) / (x - from).toFloat()
                    if (l >= 0f || r >= 0f) guess.c[(y * w + a) * 3 + k] = if (l < 0f) r else if (r < 0f) l else l * (1f - u) + r * u
                }
            }
        }
    }

    /** Half as big. A point counts as known when any of its four does; only those are averaged, unless [all]. */
    private fun half(s: Size, all: Boolean = false): Size {
        val w = (s.w + 1) / 2
        val h = (s.h + 1) / 2
        val c = FloatArray(w * h * 3)
        val hole = BooleanArray(w * h)
        val use = BooleanArray(w * h)
        val z = FloatArray(w * h) { s.z[min(it / w * 2, s.h - 1) * s.w + min(it % w * 2, s.w - 1)] }
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            var n = 0
            var good = 0
            var any = 0
            for (pass in 0..1) {
                if (pass == 1 && n > 0) break
                for (dy in 0..1) for (dx in 0..1) {
                    val j = min(y * 2 + dy, s.h - 1) * s.w + min(x * 2 + dx, s.w - 1)
                    if (pass == 0) {
                        if (s.use[j]) good++
                        if (s.hole[j]) any++
                    }
                    if (pass == 1 || all || s.use[j]) {
                        for (k in 0..2) c[i * 3 + k] += s.c[j * 3 + k]
                        n++
                    }
                }
            }
            for (k in 0..2) c[i * 3 + k] /= n.toFloat()
            hole[i] = any > 0
            use[i] = good >= 3 && any == 0
        }
        return Size(w, h, c, hole, use, z)
    }

    /** Middles of patches that may be copied whole. */
    private fun sources(s: Size): IntArray {
        // Summed over the picture, so each patch is one look.
        val sum = IntArray((s.w + 1) * (s.h + 1))
        for (y in 0 until s.h) for (x in 0 until s.w) {
            sum[(y + 1) * (s.w + 1) + x + 1] = sum[y * (s.w + 1) + x + 1] + sum[(y + 1) * (s.w + 1) + x] - sum[y * (s.w + 1) + x] + if (s.use[y * s.w + x]) 0 else 1
        }
        val out = IntArray(s.w * s.h)
        var n = 0
        for (y in R until s.h - R) for (x in R until s.w - R) {
            val bad = sum[(y + R + 1) * (s.w + 1) + x + R + 1] - sum[(y - R) * (s.w + 1) + x + R + 1] - sum[(y + R + 1) * (s.w + 1) + x - R] + sum[(y - R) * (s.w + 1) + x - R]
            if (bad == 0) out[n++] = y * s.w + x
        }
        return out.copyOf(n)
    }

    /** Chance, but the same every time. */
    private class Dice(private var seed: Long) {
        fun next(n: Int): Int {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            return ((seed ushr 33) % n).toInt()
        }
    }

    private const val BANDS = 4

    private fun bands(work: (Int) -> Unit) = java.util.stream.IntStream.rangeClosed(0, BANDS).parallel().forEach { work(it) }

    /** Points whose patch touches the hole; the others are not needed. */
    private fun needed(s: Size): BooleanArray {
        val out = BooleanArray(s.w * s.h)
        for (y in 0 until s.h) for (x in 0 until s.w) if (s.hole[y * s.w + x]) {
            for (b in max(0, y - R)..min(s.h - 1, y + R)) for (a in max(0, x - R)..min(s.w - 1, x + R)) out[b * s.w + a] = true
        }
        return out
    }

    private fun random(s: Size, from: IntArray): IntArray {
        val dice = Dice(1L)
        val need = needed(s)
        return IntArray(s.w * s.h) { if (need[it]) from[dice.next(from.size)] else it }
    }

    /** The matches of the size above, for this one. */
    private fun spread(m: IntArray, above: Size, s: Size, from: IntArray): IntArray {
        val may = BooleanArray(s.w * s.h).also { for (i in from) it[i] = true }
        val need = needed(s)
        val dice = Dice(2L)
        return IntArray(s.w * s.h) { i ->
            if (!need[i]) return@IntArray i
            val x = i % s.w
            val y = i / s.w
            val up = m[min(y / 2, above.h - 1) * above.w + min(x / 2, above.w - 1)]
            val t = min(up / above.w * 2 + y % 2, s.h - 1) * s.w + min(up % above.w * 2 + x % 2, s.w - 1)
            if (may[t]) t else from[dice.next(from.size)]
        }
    }

    private fun larger(c: FloatArray, above: Size, s: Size): FloatArray {
        val out = FloatArray(s.w * s.h * 3)
        for (k in 0..2) {
            val one = PictureDepth.scale(FloatArray(above.w * above.h) { c[it * 3 + k] }, above.w, above.h, s.w, s.h)
            for (i in one.indices) out[i * 3 + k] = one[i]
        }
        return out
    }

    /** How badly the patch around [t] fits around [i]; gives up once it is worse than [best]. */
    private fun cost(s: Size, c: FloatArray, i: Int, t: Int, best: Float): Float {
        val x = i % s.w
        val y = i / s.w
        val tx = t % s.w
        val ty = t / s.w
        val rise = (ty - y) / s.h.toFloat()
        val aside = (tx - x) / s.w.toFloat()
        val apart = s.z[t] - s.z[i]
        val sum = LEVEL * rise * rise + ACROSS * aside * aside + DEPTH * apart * apart
        if (sum >= best) return Float.MAX_VALUE
        var n = 0
        val cut = (best - sum) * SIDE
        var err = 0f
        for (dy in -R..R) {
            val b = y + dy
            if (b < 0 || b >= s.h) continue
            for (dx in -R..R) {
                val a = x + dx
                if (a < 0 || a >= s.w) continue
                val p = (b * s.w + a) * 3
                val q = ((ty + dy) * s.w + tx + dx) * 3
                val r = c[p] - s.c[q]
                val g = c[p + 1] - s.c[q + 1]
                val l = c[p + 2] - s.c[q + 2]
                // What is really there counts more than what was painted.
                val sure = if (s.hole[b * s.w + a]) 1f else 3f
                err += (r * r + g * g + l * l) * sure
                n++
            }
            if (err > cut) return Float.MAX_VALUE
        }
        return sum + err / n
    }

    private const val SIDE = (2 * R + 1) * (2 * R + 1)

    /** Better matches: from the neighbours, then by chance, ever closer to the one it has. */
    private fun search(s: Size, c: FloatArray, m: IntArray, from: IntArray, times: Int): IntArray {
        val may = BooleanArray(s.w * s.h).also { for (i in from) it[i] = true }
        val need = needed(s)
        val fit = FloatArray(m.size) { if (need[it]) cost(s, c, it, m[it], Float.MAX_VALUE / SIDE / 4f) else 0f }
        for (time in 0 until times) {
            val step = if (time % 2 == 0) 1 else -1
            // In bands side by side, which lie differently each time; the outcome is always the same.
            val tall = s.h / BANDS + 1
            bands { band ->
                val top = max(0, band * tall - time % 2 * tall / 2)
                val end = if (band == BANDS) s.h else min(s.h, (band + 1) * tall - time % 2 * tall / 2)
                val dice = Dice(1L + band + 97L * time)
                val all = if (step == 1) top * s.w until end * s.w else (end * s.w - 1) downTo top * s.w
                for (i in all) {
                    if (!need[i]) continue
                    fun attempt(tx: Int, ty: Int) {
                        if (tx < R || ty < R || tx >= s.w - R || ty >= s.h - R) return
                        val t = ty * s.w + tx
                        if (t == m[i] || !may[t]) return
                        val f = cost(s, c, i, t, fit[i])
                        if (f < fit[i]) {
                            fit[i] = f
                            m[i] = t
                        }
                    }
                    val x = i % s.w
                    val y = i / s.w
                    if (x - step in 0 until s.w) attempt(m[i - step] % s.w + step, m[i - step] / s.w)
                    if (y - step in top until end) attempt(m[i - step * s.w] % s.w, m[i - step * s.w] / s.w + step)
                    var reach = max(s.w, s.h) / 2
                    while (reach >= 1) {
                        attempt(m[i] % s.w + dice.next(2 * reach + 1) - reach, m[i] / s.w + dice.next(2 * reach + 1) - reach)
                        reach /= 2
                    }
                }
            }
        }
        this.fit = fit
        return m
    }

    private var fit = FloatArray(0)

    /** Lays the patches over each other; the best fitting ones show most, and at the [last] go nearly alone. */
    private fun lay(s: Size, c: FloatArray, m: IntArray, last: Boolean): FloatArray {
        val need = needed(s)
        val some = FloatArray(need.count { it })
        var n = 0
        for (i in fit.indices) if (need[i]) some[n++] = fit[i]
        some.sort()
        val usual = max(if (some.isEmpty()) 0f else some[some.size * 3 / 4], 1e-5f)
        val sharp = if (last) 6f else 1.5f
        val out = c.copyOf()
        val tall = s.h / BANDS + 1
        bands { band -> for (y in band * tall until min(s.h, (band + 1) * tall)) for (x in 0 until s.w) {
            val i = y * s.w + x
            if (!s.hole[i]) continue
            var r = 0f
            var g = 0f
            var b = 0f
            var sum = 0f
            for (dy in -R..R) for (dx in -R..R) {
                val a = x + dx
                val e = y + dy
                if (a < 0 || e < 0 || a >= s.w || e >= s.h) continue
                val j = e * s.w + a
                val t = m[j]
                val q = ((t / s.w - dy) * s.w + t % s.w - dx) * 3
                val near = 1f - (abs(dx) + abs(dy)) / (2f * R + 1f)
                val v = exp(-sharp * fit[j] / usual) * (if (last) near * near * near else near) + 1e-9f
                r += s.c[q] * v
                g += s.c[q + 1] * v
                b += s.c[q + 2] * v
                sum += v
            }
            out[i * 3] = r / sum
            out[i * 3 + 1] = g / sum
            out[i * 3 + 2] = b / sum
        } }
        return out
    }
}
