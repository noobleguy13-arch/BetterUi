/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A song written out for the phone's vibration motor: the tune as a pitch over time, the bass as a
 * wave, and the beats as short knocks.
 *
 * A motor (LRA) is only strong in a narrow band, around 100 to 300 Hz, while a tune mostly sits
 * between 200 and 1000 Hz. Android's own effect filters all of that away and leaves its rhythm. So
 * the tune is followed here first, and then played again whole octaves lower, where the motor can
 * move at each note's own speed. Everything is worked out from the sound; nothing is looked up.
 */
class SongScore(
    /** The tune in Hz as it is in the song, one value per [HOP]; 0 where there is none. */
    val pitch: FloatArray,
    /** How loud the tune is, 0 to 1, per [HOP]. */
    val loud: FloatArray,
    /** How hard a beat hits, 0 to 1, per [HOP]; 0 almost everywhere. */
    val beat: FloatArray,
    /** The song's low end at [RATE], full scale at 32767. */
    val bass: ShortArray,
    /** The ups and downs of the whole song, low enough for the motor, at [RATE]. */
    val whole: ShortArray = ShortArray(0),
) {
    val steps get() = pitch.size
    val millis get() = steps * HOP * 1000L / RATE

    /** Any tune in it at all? A drum loop has none. */
    val hasTune get() = pitch.count { it > 0f } > steps / 50

    /** The same loudness Android's effect would follow, for phones that can only change strength. */
    fun strength(step: Int): Float {
        if (step !in 0 until steps) return 0f
        var low = 0f
        val from = step * HOP
        for (i in from until min(from + HOP, bass.size)) low = max(low, abs(bass[i].toInt()) / 32767f)
        return max(max(loud[step] * 0.55f, beat[step]), low * 0.8f).coerceIn(0f, 1f)
    }

    companion object {
        /** Everything is worked out at this rate; the motor gets nothing above 700 Hz anyway. */
        const val RATE = 12000
        const val HOP = 240
        private const val SIZE = 2048

        // Where a tune can be, in steps of a third of a semitone.
        private const val LOWEST = 150f
        private const val PER_OCTAVE = 36
        private const val PLACES = 106
        private const val HARMONICS = 6

        /** Follows the tune, the bass and the beats of a mono song at [RATE]. [progress] gets 0 to 1. */
        fun of(song: ShortArray, count: Int = song.size, progress: (Float) -> Unit = {}): SongScore {
            val steps = count / HOP
            val fft = Fft(SIZE)
            val window = FloatArray(SIZE) { 0.5f - 0.5f * cos(2 * PI * it / SIZE).toFloat() }
            val re = FloatArray(SIZE)
            val im = FloatArray(SIZE)
            val half = SIZE / 2
            val mag = FloatArray(half)
            val places = FloatArray(PLACES) { LOWEST * 2f.pow(it / PER_OCTAVE.toFloat()) }
            // Down there it is mostly the bass. A deep voice is then followed an octave up, which is
            // as good: the motor gets it octaves lower anyway.
            val lean = FloatArray(PLACES) { (0.45f + 0.55f * log2(places[it] / LOWEST)).coerceAtMost(1f) }
            val sal = Array(steps) { FloatArray(PLACES) }
            val body = FloatArray(steps)

            for (s in 0 until steps) {
                // Centred on the step, so a note starts when it is heard.
                val from = s * HOP + HOP / 2 - half
                for (i in 0 until SIZE) {
                    val at = from + i
                    re[i] = if (at in 0 until count) song[at] / 32768f * window[i] else 0f
                    im[i] = 0f
                }
                fft.run(re, im)
                var e = 0f
                for (i in 0 until half) {
                    val p = re[i] * re[i] + im[i] * im[i]
                    // The tune's own band, for its loudness.
                    if (i in BODY) e += p
                    // Square root of the size: a loud drum or bass can't drown out a voice.
                    mag[i] = sqrt(sqrt(p))
                }
                body[s] = sqrt(e)
                val row = sal[s]
                for (k in 0 until PLACES) {
                    val f = places[k]
                    var sum = 0f
                    var weight = 1f
                    for (h in 1..HARMONICS) {
                        if (f * h > RATE * 0.46f) break
                        // What lies between the harmonics counts against it, or an octave too low wins.
                        sum += weight * (at(mag, f * h) - 0.6f * at(mag, f * (h - 0.5f)))
                        weight *= 0.8f
                    }
                    row[k] = max(0f, sum) * lean[k]
                }
                if (s % 100 == 0) progress(0.9f * s / steps)
            }

            val path = follow(sal)
            val best = FloatArray(steps) { sal[it][path[it]] }
            val strong = level(best, 0.9f)
            val loudest = level(body, 0.95f)
            val pitch = FloatArray(steps)
            val loud = FloatArray(steps)
            var on = false
            for (s in 0 until steps) {
                val quiet = body[s] < loudest * 0.04f
                on = !quiet && strong > 0f && best[s] > strong * (if (on) 0.22f else 0.34f)
                if (!on) continue
                pitch[s] = finer(sal[s], path[s])
                loud[s] = (body[s] / max(loudest, 1e-6f)).coerceIn(0f, 1f).pow(0.6f)
            }
            dropBlips(pitch, loud)

            val beat = beats(song, count, steps)
            val bass = low(song, count)
            progress(1f)
            return SongScore(pitch, loud, beat, bass, whole(song, count))
        }

        /** 60 to 400 Hz in twelve seconds, to feel which speeds a motor reaches. */
        fun sweep(): SongScore {
            val steps = 12 * RATE / HOP
            return SongScore(FloatArray(steps) { 60f * (400f / 60f).pow(it / (steps - 1f)) }, FloatArray(steps) { 1f }, FloatArray(steps), ShortArray(steps * HOP))
        }

        private val BODY = (200 * SIZE / RATE)..(3500 * SIZE / RATE)

        private fun at(mag: FloatArray, f: Float): Float {
            val x = f * SIZE / RATE
            val i = x.toInt()
            if (i + 1 >= mag.size) return 0f
            return mag[i] + (mag[i + 1] - mag[i]) * (x - i)
        }

        /** The one line through [sal] that is strong and doesn't jump about: the cheapest path. */
        private fun follow(sal: Array<FloatArray>): IntArray {
            val n = sal.size
            if (n == 0) return IntArray(0)
            val mean = sal.sumOf { r -> r.maxOrNull()!!.toDouble() }.toFloat() / n
            val step = mean * 0.035f
            val cap = 14
            var score = sal[0].copyOf()
            val back = Array(n) { ByteArray(PLACES) }
            for (s in 1 until n) {
                val next = FloatArray(PLACES)
                // Far jumps all cost the same, so they can start at the best place so far.
                var top = 0
                for (k in 1 until PLACES) if (score[k] > score[top]) top = k
                for (k in 0 until PLACES) {
                    var from = top
                    var v = score[top] - step * min(abs(top - k), cap)
                    for (j in max(0, k - cap)..min(PLACES - 1, k + cap)) {
                        val w = score[j] - step * abs(j - k)
                        if (w > v) { v = w; from = j }
                    }
                    next[k] = v + sal[s][k]
                    back[s][k] = from.toByte()
                }
                val low = next.minOrNull()!!
                for (k in 0 until PLACES) next[k] -= low
                score = next
            }
            val path = IntArray(n)
            path[n - 1] = score.indices.maxByOrNull { score[it] }!!
            for (s in n - 1 downTo 1) path[s - 1] = back[s][path[s]].toInt()
            return path
        }

        /** Between two places, by the shape of the peak. */
        private fun finer(row: FloatArray, k: Int): Float {
            var off = 0f
            if (k in 1 until PLACES - 1) {
                val a = row[k - 1]
                val b = row[k]
                val c = row[k + 1]
                val d = a - 2 * b + c
                if (d < 0f) off = (0.5f * (a - c) / d).coerceIn(-0.5f, 0.5f)
            }
            return LOWEST * 2f.pow((k + off) / PER_OCTAVE)
        }

        /** Shorter than 80 ms is no note, and a gap that short in one is no rest. */
        private fun dropBlips(pitch: FloatArray, loud: FloatArray) {
            var s = 0
            while (s < pitch.size) {
                val on = pitch[s] > 0f
                var e = s
                while (e < pitch.size && (pitch[e] > 0f) == on) e++
                if (on && e - s < 4) {
                    for (i in s until e) { pitch[i] = 0f; loud[i] = 0f }
                } else if (!on && e - s < 3 && s > 0 && e < pitch.size && abs(log2(pitch[e] / pitch[s - 1])) < 0.06f) {
                    for (i in s until e) { pitch[i] = pitch[s - 1]; loud[i] = loud[s - 1] }
                }
                s = e
            }
        }

        /** Drums: where the low end or the top gets louder all at once. */
        private fun beats(song: ShortArray, count: Int, steps: Int): FloatArray {
            val kick = Biquad.lowPass(130f, RATE)
            val snare = Biquad.highPass(2500f, RATE)
            val out = FloatArray(steps)
            val levels = arrayOf(FloatArray(steps), FloatArray(steps))
            for (s in 0 until steps) {
                var a = 0f
                var b = 0f
                for (i in s * HOP until (s + 1) * HOP) {
                    val x = song[i] / 32768f
                    val l = kick.next(x)
                    val h = snare.next(x)
                    a += l * l
                    b += h * h
                }
                levels[0][s] = sqrt(a / HOP)
                levels[1][s] = sqrt(b / HOP)
            }
            for ((n, lev) in levels.withIndex()) {
                val rise = FloatArray(steps) { s -> if (s < 2) 0f else max(0f, lev[s] - max(lev[s - 1], lev[s - 2])) }
                val top = level(rise, 0.985f)
                // A steady sound also flickers a little: that is no drum.
                val floor = level(lev, 0.95f) * 0.12f
                if (top <= 1e-5f) continue
                var last = -10
                for (s in 1 until steps - 1) {
                    if (rise[s] < max(top * 0.35f, floor) || rise[s] < rise[s - 1] || rise[s] < rise[s + 1] || s - last < 5) continue
                    last = s
                    out[s] = max(out[s], (rise[s] / top).coerceIn(0.4f, 1f) * (if (n == 0) 1f else 0.7f))
                }
            }
            return out
        }

        private fun low(song: ShortArray, count: Int): ShortArray {
            val a = Biquad.lowPass(120f, RATE)
            val b = Biquad.lowPass(120f, RATE)
            val c = Biquad.highPass(35f, RATE)
            val x = FloatArray(count) { c.next(b.next(a.next(song[it] / 32768f))) }
            var top = 0f
            for (v in x) top = max(top, abs(v))
            // As loud as it goes, unless there is no bass worth the name.
            val gain = if (top < 0.02f) 1f else 0.95f / top
            return ShortArray(count) { (x[it] * gain * 32767f).toInt().coerceIn(-32767, 32767).toShort() }
        }

        /** What Android's effect starts with, done here so the speaker never gets the song twice. */
        private fun whole(song: ShortArray, count: Int): ShortArray {
            val out = ShortArray(count)
            val a = Biquad.highPass(60f, RATE)
            val b = Biquad.lowPass(400f, RATE)
            var top = 0f
            for (pass in 0..1) {
                if (pass == 1) { a.clear(); b.clear() }
                val gain = if (top < 0.01f) 1f else 0.95f / top
                for (i in 0 until count) {
                    val y = b.next(a.next(max(0f, song[i] / 32768f)))
                    if (pass == 0) top = max(top, abs(y)) else out[i] = (y * gain * 32767f).toInt().coerceIn(-32767, 32767).toShort()
                }
            }
            return out
        }

        /** The value that a [part] of [v] stays under. */
        private fun level(v: FloatArray, part: Float): Float = if (v.isEmpty()) 0f else v.copyOf().apply { sort() }[((v.size - 1) * part).toInt()]
    }
}

/**
 * Plays a [SongScore] as a wave for the motor. [resonance] is the speed the motor likes best: the
 * tune is moved by whole octaves so it lies around it, which keeps its ups and downs as they are.
 */
class ScorePlayer(private val score: SongScore, private val resonance: Float, shift: Boolean = true) {
    /** 0 to 1 each; read while playing. */
    @Volatile var melody = 1f
    @Volatile var rhythm = 0.6f
    /** Everything the song does instead of its tune. */
    @Volatile var whole = false

    /** Octaves the tune goes down (or up), the same for the whole song. */
    val octaves: Int = if (!shift) 0 else {
        val notes = score.pitch.filter { it > 0f }.sorted()
        if (notes.isEmpty()) 0 else Math.round(log2(resonance * 1.1f / notes[notes.size / 2]))
    }

    /**
     * What the motor is asked for at each step, in Hz. Which octave a note is in is hard to hear
     * under a band, so a note that seems to leap a whole octave stays near the one before it.
     */
    private val motor = FloatArray(score.steps).also { out ->
        var before = 0f
        var rest = 0
        for (s in out.indices) {
            val f = score.pitch[s]
            if (f <= 0f) {
                if (++rest > SongScore.RATE / SongScore.HOP) before = 0f
                continue
            }
            rest = 0
            if (!shift) { out[s] = f; continue }
            val base = f * 2f.pow(octaves)
            var least = Float.MAX_VALUE
            for (k in -3..3) {
                val g = base * 2f.pow(k)
                if (g < resonance * 0.6f || g > resonance * 2.05f) continue
                val cost = (if (before > 0f) abs(log2(g / before)) else 0f) + 0.4f * abs(log2(g / resonance)) + 0.15f * abs(k)
                if (cost < least) { least = cost; out[s] = g }
            }
            before = out[s]
        }
    }

    /** What the motor is asked for at a step, in Hz; 0 for no tune. */
    fun motorPitch(step: Int): Float = motor.getOrElse(step) { 0f }

    private var phase = 0.0
    private var knock = 0.0
    private var hit = 0f
    private var level = 0f
    private var freq = 0f
    private var fade = 0f
    private var at = 0L
    private var lastStep = -1

    /** Goes to a place in the song, in samples at [SongScore.RATE]. The wave comes back in softly. */
    fun seek(sample: Long) {
        at = sample
        lastStep = -1
        hit = 0f
        fade = 0f
    }

    val position get() = at

    /** The next [n] samples at [SongScore.RATE], in -1..1. */
    fun render(out: FloatArray, n: Int) {
        val hop = SongScore.HOP
        val rate = SongScore.RATE
        val m = melody
        val r = rhythm
        val all = whole && score.whole.isNotEmpty()
        for (i in 0 until n) {
            val here = at++
            if (all) {
                fade = min(1f, fade + 0.004f)
                out[i] = if (here in 0 until score.whole.size) 0.85f * fade * score.whole[here.toInt()] / 32767f else 0f
                continue
            }
            val step = if (here < 0) -1 else (here / hop).toInt()
            if (step != lastStep) {
                lastStep = step
                val f = if (step < 0) 0f else motorPitch(step)
                if (f > 0f) {
                    // A new note starts with a short breath, so the same finger feels two notes.
                    if (freq > 0f && abs(log2(f / freq)) > 0.055f) level *= 0.15f
                    freq = f
                }
                val b = score.beat.getOrElse(step) { 0f }
                if (b > 0f) { hit = b; knock = 0.0 }
            }
            val want = if (step < 0) 0f else if (score.pitch.getOrElse(step) { 0f } > 0f) 0.35f + 0.65f * score.loud[step] else 0f
            level += (want - level) * 0.012f
            fade = min(1f, fade + 0.004f)
            phase += freq / rate
            if (phase >= 1.0) phase -= 1.0
            knock += resonance / rate
            // The tune steps back while a drum hits, so both can be told apart.
            val tune = m * level * (1f - 0.7f * min(1f, hit * r * 1.4f)) * sin(2 * PI * phase).toFloat()
            val drum = r * hit * sin(2 * PI * knock).toFloat()
            hit *= KNOCK
            if (hit < 0.001f) hit = 0f
            val low = if (here in 0 until score.bass.size) score.bass[here.toInt()] / 32767f else 0f
            out[i] = (0.75f * fade * (tune + drum + 0.45f * r * low)).coerceIn(-1f, 1f)
        }
    }

    private companion object {
        /** A knock is over in about 60 ms. */
        val KNOCK = exp(-1.0 / (0.022 * SongScore.RATE)).toFloat()
    }
}

/** A second-order filter, after the well-known Audio EQ Cookbook. */
class Biquad private constructor(private val b0: Float, private val b1: Float, private val b2: Float, private val a1: Float, private val a2: Float) {
    private var x1 = 0f
    private var x2 = 0f
    private var y1 = 0f
    private var y2 = 0f

    fun next(x: Float): Float {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1
        x1 = x
        y2 = y1
        y1 = if (abs(y) < 1e-15f) 0f else y
        return y1
    }

    fun clear() { x1 = 0f; x2 = 0f; y1 = 0f; y2 = 0f }

    companion object {
        fun lowPass(f: Float, rate: Int, q: Float = 0.7071f) = make(f, rate, q, false)
        fun highPass(f: Float, rate: Int, q: Float = 0.7071f) = make(f, rate, q, true)

        private fun make(f: Float, rate: Int, q: Float, high: Boolean): Biquad {
            val w = 2 * PI * f / rate
            val c = cos(w)
            val alpha = sin(w) / (2 * q)
            val a0 = 1 + alpha
            val side = if (high) (1 + c) / 2 else (1 - c) / 2
            val mid = if (high) -(1 + c) else 1 - c
            return Biquad((side / a0).toFloat(), (mid / a0).toFloat(), (side / a0).toFloat(), (-2 * c / a0).toFloat(), ((1 - alpha) / a0).toFloat())
        }
    }
}

/** Turns sound of any rate and any number of channels into mono at [SongScore.RATE]. */
class Downmix(private val rate: Int, private val channels: Int, private val max: Int) {
    private val a = Biquad.lowPass(min(5000f, rate * 0.45f), rate, 0.541f)
    private val b = Biquad.lowPass(min(5000f, rate * 0.45f), rate, 1.307f)
    private val step = rate.toDouble() / SongScore.RATE
    private var next = 0.0
    private var seen = 0L
    private var last = 0f
    private var out = ShortArray(SongScore.RATE * 60)
    var count = 0
        private set
    val full get() = count >= max

    /** One moment of sound: [get] gives each channel in -1..1. */
    inline fun frame(get: (Int) -> Float) {
        var s = 0f
        for (c in 0 until channelCount) s += get(c)
        push(s / channelCount)
    }

    val channelCount get() = channels

    fun push(x: Float) {
        val y = b.next(a.next(x))
        while (next <= seen && count < max) {
            val k = (1 - (seen - next)).toFloat()
            if (count == out.size) out = out.copyOf(min(max, out.size * 2))
            out[count++] = ((last + (y - last) * k) * 32767f).toInt().coerceIn(-32767, 32767).toShort()
            next += step
        }
        last = y
        seen++
    }

    fun result(): ShortArray = out
}

/** A plain radix-2 Fourier transform, in place. */
class Fft(private val n: Int) {
    private val cosT = FloatArray(n / 2) { cos(2 * PI * it / n).toFloat() }
    private val sinT = FloatArray(n / 2) { sin(2 * PI * it / n).toFloat() }
    private val swap = IntArray(n).also { r -> val bits = Integer.numberOfTrailingZeros(n); for (i in 0 until n) r[i] = Integer.reverse(i) ushr (32 - bits) }

    fun run(re: FloatArray, im: FloatArray) {
        for (i in 0 until n) {
            val j = swap[i]
            if (j > i) {
                val t = re[i]; re[i] = re[j]; re[j] = t
                val u = im[i]; im[i] = im[j]; im[j] = u
            }
        }
        var len = 2
        while (len <= n) {
            val half = len / 2
            val step = n / len
            var i = 0
            while (i < n) {
                var k = 0
                for (j in i until i + half) {
                    val c = cosT[k]
                    val s = -sinT[k]
                    val xr = re[j + half] * c - im[j + half] * s
                    val xi = re[j + half] * s + im[j + half] * c
                    re[j + half] = re[j] - xr
                    im[j + half] = im[j] - xi
                    re[j] += xr
                    im[j] += xi
                    k += step
                }
                i += len
            }
            len *= 2
        }
    }
}
