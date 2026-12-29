/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.audiofx.HapticGenerator
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Plays a song through the vibration motor, with public Android calls only.
 *
 * It follows the melody ([SongScore]) and plays it again low enough for the motor. That wave goes
 * into an AudioTrack of its own with Android's HapticGenerator on it, which drives the motor with it.
 * On phones without the effect only the strength of the vibration can follow the music.
 */
class MusicHaptics(context: Context) {
    enum class Way { EFFECT, STRENGTH, NONE }

    enum class State { EMPTY, READING, READY, PLAYING, FAILED }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val vibrator = vibrator(app)
    private val audio = app.getSystemService(AudioManager::class.java)

    var state = State.EMPTY
        private set
    var progress = 0f
        private set
    var title = ""
        private set
    var score: SongScore? = null
        private set
    var player: ScorePlayer? = null
        private set
    /** What moves the motor right now. */
    var way = Way.NONE
        private set
    var onChange: () -> Unit = {}

    /** 0 to 1 each. */
    var melody = 1f
        set(v) { field = v; player?.melody = if (uri == null) 1f else v }
    var rhythm = 0.6f
        set(v) { field = v; player?.rhythm = v }
    /** How loud the song itself is. The motor doesn't mind. */
    var volume = 0.5f
        set(v) { field = v; runCatching { sound?.setVolume(v, v) } }
    /** How hard the motor works, 0 to 1, whatever the volume is. */
    @Volatile var strength = 0.6f
        set(v) {
            if (field == v) return
            field = v
            if (way == Way.STRENGTH && state == State.PLAYING) {
                main.removeCallbacks(again)
                main.postDelayed(again, 150)
            }
        }
    /** Milliseconds the motor runs ahead (minus) or behind (plus). */
    @Volatile var delay = 0
    /** Follow the tune, or everything the song does. */
    var followTune = true
        set(v) { field = v; player?.whole = !v }
    /**
     * Android turns a track down, by its own volume and the phone's, before the effect gets it. So
     * a silent track moves nothing, and a quieter phone vibrates less. With this on, the track goes
     * up by as much as the phone goes down.
     */
    @Volatile var hold = true
    /** The phone's volume, 0 to 1, as last read. */
    @Volatile private var phone = 1f

    /** Start by itself once it is read. Forgotten when the page goes away first. */
    private var eager = false
    /** The speed test: a tone, no song. */
    val tone get() = uri == null && score != null

    /** From the song's own tags. */
    var artist = ""
        private set
    var cover: Bitmap? = null
        private set

    private var uri: Uri? = null
    private var sound: MediaPlayer? = null
    private var track: AudioTrack? = null
    private var effect: HapticGenerator? = null
    private var feeder: Thread? = null
    @Volatile private var feeding = false
    @Volatile private var reading = 0
    /** Where the song is or was, and when that was. */
    private var held = 0L
    private var startedAt = 0L

    val length get() = score?.millis ?: 0L
    val position: Long
        get() {
            if (state != State.PLAYING) return held
            val s = sound ?: return min(length, held + (System.nanoTime() - startedAt) / 1_000_000)
            return runCatching { s.currentPosition.toLong() }.getOrDefault(held)
        }

    // ---- reading a song ------------------------------------------------------------------------

    fun load(song: Uri) = read(nameOf(song)) { stopped ->
        uri = song
        tags(song, stopped)
        val d = decode(song, stopped)
        if (d == null || d.count < SongScore.RATE) null else SongScore.of(d.result(), d.count) { p -> say(0.5f + p / 2) }
    }

    /** Ode to Joy with a bass and a beat, made here, so there is something to try right away. */
    fun loadTestTune(name: String) = read(name) {
        val f = File(app.cacheDir, "test_tune.wav")
        val x = TestTune.make()
        TestTune.write(f, x)
        uri = Uri.fromFile(f)
        SongScore.of(x) { p -> say(p) }
    }

    /** One tone that climbs from 60 to 400 Hz: it is strongest at the speed the motor likes best. */
    fun loadSweep(name: String) = read(name) {
        uri = null
        SongScore.sweep()
    }

    private fun read(name: String, work: (() -> Boolean) -> SongScore?) {
        stop()
        val turn = ++reading
        title = name
        artist = ""
        cover = null
        score = null
        player = null
        held = 0L
        progress = 0f
        eager = true
        set(State.READING)
        Thread({
            val s = try {
                work { turn != reading }
            } catch (e: Exception) {
                Log.w(TAG, "can't read the song", e)
                null
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "song too big", e)
                null
            }
            val resonance = resonance(vibrator)
            val p = s?.let { ScorePlayer(it, resonance, uri != null) }
            main.post {
                if (turn != reading) return@post
                score = s
                player = p?.also { it.melody = if (uri == null) 1f else melody; it.rhythm = rhythm; it.whole = !followTune }
                set(if (s == null) State.FAILED else State.READY)
                if (eager && s != null) play()
            }
        }, "betterui-song").start()
    }

    /** Title, artist and cover, when the file has them. */
    private fun tags(song: Uri, stopped: () -> Boolean) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(app, song)
            val t = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val a = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            val art = r.embeddedPicture?.let { b ->
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(b, 0, b.size, o)
                o.inSampleSize = 1
                while (minOf(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= 300) o.inSampleSize *= 2
                o.inJustDecodeBounds = false
                BitmapFactory.decodeByteArray(b, 0, b.size, o)
            }
            main.post {
                if (stopped()) return@post
                if (!t.isNullOrBlank()) title = t
                artist = a.orEmpty()
                cover = art
                onChange()
            }
        } catch (e: RuntimeException) {
            Log.i(TAG, "no tags", e)
        } finally {
            runCatching { r.release() }
        }
    }

    private var said = 0L

    private fun say(p: Float) {
        val now = System.currentTimeMillis()
        if (now - said < 100) return
        said = now
        main.post { if (state == State.READING) { progress = p; onChange() } }
    }

    /** The whole song as mono sound, ten minutes of it at most. Null when it isn't one. */
    private fun decode(song: Uri, stopped: () -> Boolean): Downmix? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(app, song, null)
            val n = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            ex.selectTrack(n)
            val format = ex.getTrackFormat(n)
            val total = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION).coerceIn(1, MAX_SECONDS * 1_000_000L) else 0L
            val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(format, null, null, 0)
            c.start()
            val info = MediaCodec.BufferInfo()
            var mix: Downmix? = null
            var float = false
            var fed = false
            var idle = 0
            while (!stopped()) {
                if (!fed) {
                    val i = c.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val size = ex.readSampleData(c.getInputBuffer(i)!!, 0)
                        if (size < 0) {
                            c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            fed = true
                        } else {
                            c.queueInputBuffer(i, 0, size, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = c.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED || (o >= 0 && mix == null)) {
                    val f = c.outputFormat
                    float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    if (mix == null) mix = Downmix(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT), MAX_SECONDS * SongScore.RATE)
                }
                if (o < 0) {
                    // A decoder that says nothing for ten seconds won't any more.
                    if (o == MediaCodec.INFO_TRY_AGAIN_LATER && ++idle > 2000) return null
                    continue
                }
                idle = 0
                val m = mix!!
                val b = c.getOutputBuffer(o)!!
                b.position(info.offset)
                b.limit(info.offset + info.size)
                take(b.order(ByteOrder.nativeOrder()), m, float)
                c.releaseOutputBuffer(o, false)
                if (total > 0) say(0.5f * info.presentationTimeUs / total)
                if (m.full || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return m
            }
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            ex.release()
        }
    }

    private fun take(b: ByteBuffer, m: Downmix, float: Boolean) {
        if (float) {
            val f = b.asFloatBuffer()
            while (f.remaining() >= m.channelCount) m.frame { f.get() }
        } else {
            val s = b.asShortBuffer()
            while (s.remaining() >= m.channelCount) m.frame { s.get() / 32768f }
        }
    }

    private fun nameOf(song: Uri): String = runCatching {
        app.contentResolver.query(song, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()?.substringBeforeLast('.') ?: song.lastPathSegment.orEmpty()

    // ---- playing -------------------------------------------------------------------------------

    fun play() {
        val sc = score ?: return
        val p = player ?: return
        if (state == State.PLAYING) return
        if (held >= length - 200) held = 0L
        val tone = uri == null
        way = when {
            effectAvailable() -> Way.EFFECT
            vibrator.hasVibrator() -> Way.STRENGTH
            else -> Way.NONE
        }
        try {
            if (!tone) {
                val s = MediaPlayer()
                sound = s
                s.setAudioAttributes(attributes())
                s.setDataSource(app, uri!!)
                s.setVolume(volume, volume)
                s.setOnCompletionListener { ended() }
                s.setOnErrorListener { _, _, _ -> ended(); true }
                s.prepare()
                s.seekTo(held, MediaPlayer.SEEK_CLOSEST)
            }
            if (way == Way.EFFECT) startTrack(p)
        } catch (e: Exception) {
            Log.w(TAG, "can't play", e)
            release()
            set(State.FAILED)
            return
        }
        // The effect is there on paper but didn't start: fall back to strength.
        if (way == Way.EFFECT && effect == null) {
            release(keepSound = true)
            way = if (vibrator.hasVibrator()) Way.STRENGTH else Way.NONE
        }
        if (way == Way.STRENGTH || way == Way.EFFECT) audio.requestAudioFocus(focus)
        startedAt = System.nanoTime()
        sound?.start()
        if (way == Way.STRENGTH) shake(sc, held)
        set(State.PLAYING)
        if (tone) main.postDelayed(toneEnd, length - held)
    }

    private val toneEnd = Runnable { ended() }

    /** Other players stop while this one plays, and this one when a call comes in. */
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes())
        .setOnAudioFocusChangeListener({ if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause() }, main)
        .build()

    fun pause() {
        eager = false
        if (state != State.PLAYING) return
        held = position
        release()
        set(State.READY)
    }

    fun seek(ms: Long) {
        val was = state == State.PLAYING
        if (was) pause()
        held = ms.coerceIn(0L, length)
        if (was) play() else onChange()
    }

    fun toggle() = if (state == State.PLAYING) pause() else play()

    private val again = Runnable {
        if (way == Way.STRENGTH && state == State.PLAYING) score?.let { vibrator.cancel(); shake(it, position) }
    }

    private fun ended() {
        if (state != State.PLAYING) return
        release()
        held = 0L
        set(State.READY)
    }

    /** Ends everything, a song still being read too. */
    fun stop() {
        reading++
        release()
        held = 0L
        if (state == State.PLAYING) set(State.READY) else if (state == State.READING) set(State.EMPTY)
    }

    private fun release(keepSound: Boolean = false) {
        main.removeCallbacks(toneEnd)
        main.removeCallbacks(again)
        feeding = false
        feeder?.let { runCatching { it.join(400) } }
        feeder = null
        if (way == Way.STRENGTH) vibrator.cancel()
        runCatching { effect?.release() }
        effect = null
        track?.let { t -> runCatching { t.pause(); t.flush() }; runCatching { t.release() } }
        track = null
        if (!keepSound) {
            audio.abandonAudioFocusRequest(focus)
            sound?.let { s -> s.setOnCompletionListener(null); s.setOnErrorListener(null); runCatching { s.release() } }
            sound = null
        }
    }

    private fun set(s: State) {
        state = s
        onChange()
    }

    private fun attributes() = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        // Off by default, and then the motor stays still whatever the effect makes.
        .setHapticChannelsMuted(false)
        .build()

    private fun attach(session: Int): HapticGenerator? {
        if (Build.VERSION.SDK_INT < 31) return null
        return try {
            val e = HapticGenerator.create(session)
            if (e.setEnabled(true) == android.media.audiofx.AudioEffect.SUCCESS) e else { e.release(); null }
        } catch (e: RuntimeException) {
            Log.w(TAG, "no haptic effect", e)
            null
        }
    }

    /**
     * How loud the wave has to reach the effect for a [strength]. The effect evens out what it gets,
     * so even steps of vibration take ever bigger steps of the wave.
     */
    private fun wanted(): Float = if (strength <= 0f) 0f else 0.002f.pow(1f - strength)

    private fun trackVolume(): Float = when {
        !hold -> wanted()
        phone <= 0f -> 0f
        else -> min(1f, wanted() / phone)
    }

    /** How much of a sound is left at the phone's volume, 0 to 1. */
    private fun loudness(index: Int): Float {
        val db = audio.getStreamVolumeDb(AudioManager.STREAM_MUSIC, index, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        return if (db.isNaN() || db <= -100f || index <= 0) 0f else 10f.pow(db / 20f).coerceAtMost(1f)
    }

    private fun phoneLoudness() = runCatching { loudness(audio.getStreamVolume(AudioManager.STREAM_MUSIC)) }.getOrDefault(1f)

    /** The phone's volume is so low that the motor can't reach [strength]. */
    val tooQuiet get() = hold && effectAvailable() && strength > 0f && phoneLoudness() < wanted() * 0.7f

    /** Turns the phone up as far as [strength] needs and the song down by as much. Gives the new [volume]. */
    fun makeRoom(): Float {
        val before = phoneLoudness()
        val top = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val to = (now..top).firstOrNull { loudness(it) >= wanted() } ?: top
        // First the song down, so it is never loud in between.
        volume = (volume * before / loudness(to).coerceAtLeast(0.001f)).coerceIn(0f, 1f)
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, to, 0) }
        phone = phoneLoudness()
        return volume
    }

    private fun startTrack(p: ScorePlayer) {
        val session = audio.generateAudioSessionId()
        // First the effect, then the track: Android then puts the track where the motor is.
        val e = attach(session) ?: return
        effect = e
        val format = AudioFormat.Builder()
            .setSampleRate(OUT)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val least = AudioTrack.getMinBufferSize(OUT, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(attributes())
            .setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setSessionId(session)
            .setBufferSizeInBytes(maxOf(least, OUT / 10 * 4))
            .build()
        track = t
        phone = phoneLoudness()
        t.setVolume(trackVolume())
        val song = sound
        val from = held
        feeding = true
        feeder = Thread({ feed(t, p, song, from) }, "betterui-motor").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    /** Keeps the track full, and the motor in step with the song. */
    private fun feed(t: AudioTrack, p: ScorePlayer, song: MediaPlayer?, from: Long) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
        val n = SongScore.RATE / 50
        val x = FloatArray(n)
        val out = ShortArray(n * UP * 2)
        val stamp = AudioTimestamp()
        val per = SongScore.RATE / 1000.0
        p.seek(((from - delay) * per).toLong())
        // Song time, in samples of the score, of the track's very first frame.
        var start = p.position.toDouble()
        var written = 0L
        var before = 0f
        var off = 0
        var turns = 0
        var level = trackVolume()
        try {
            t.play()
            while (feeding) {
                if (turns % 5 == 0) phone = phoneLoudness()
                val v2 = trackVolume()
                if (v2 != level) { level = v2; t.setVolume(v2) }
                p.render(x, n)
                var o = 0
                for (v in x) {
                    // Straight lines between the samples: far below what a motor could tell apart.
                    for (k in 1..UP) {
                        val s = ((before + (v - before) * k / UP) * 32767f).toInt().toShort()
                        // The motor listens to the left side. The right one is turned round, so in
                        // the air the two mostly cancel out and the wave is felt more than heard.
                        out[o++] = s
                        out[o++] = (s * -0.7f).toInt().toShort()
                    }
                    before = v
                }
                var done = 0
                while (feeding && done < out.size) {
                    val w = t.write(out, done, out.size - done, AudioTrack.WRITE_BLOCKING)
                    if (w < 0) return
                    done += w
                }
                written += n * UP
                turns++
                if (song == null || turns % 10 != 0 || !t.getTimestamp(stamp)) continue
                // Android 11 can't say; then both simply started together.
                val s = runCatching { song.timestamp }.getOrNull() ?: continue
                if (s.mediaClockRate <= 0f || stamp.framePosition <= 0) continue
                val heard = s.anchorMediaTimeUs / 1000.0 + (stamp.nanoTime - s.anchorSystemNanoTime) / 1e6 * s.mediaClockRate
                val felt = (start + stamp.framePosition.toDouble() / UP) / per
                val late = felt - (heard - delay)
                // Twice in a row, so one odd reading doesn't make it jump.
                off = if (abs(late) > SLIP) off + 1 else 0
                if (off >= 2) {
                    off = 0
                    val to = p.position - (late * per).toLong()
                    start -= p.position - to
                    p.seek(to)
                }
            }
        } catch (e: IllegalStateException) {
            // Released while it was writing.
            Log.i(TAG, "track gone", e)
        }
    }

    /** Without the effect: the strength of the vibration follows the music, 25 times a second. */
    private fun shake(sc: SongScore, at: Long) {
        val every = 2
        val from = (at * SongScore.RATE / 1000 / SongScore.HOP).toInt()
        val count = (sc.steps - from) / every
        if (count < 1) return
        val control = vibrator.hasAmplitudeControl()
        val times = LongArray(count) { every * 1000L * SongScore.HOP / SongScore.RATE }
        val power = IntArray(count) {
            val v = maxOf(sc.strength(from + it * every), sc.strength(from + it * every + 1))
            if (control) (v * strength * 255).toInt().coerceIn(0, 255) else if (v > 0.45f && strength > 0f) 255 else 0
        }
        if (power.none { it > 0 }) return
        val e = VibrationEffect.createWaveform(times, power, -1)
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(e, attributes())
        }
    }

    // ---- what the phone says about its motor ---------------------------------------------------

    /** One line of the report. [good]: true yes, false no, null just a fact. */
    class Fact(val title: Int, val value: String, val good: Boolean? = null)

    companion object {
        private const val TAG = "MusicHaptics"
        private const val OUT = 48000
        private const val UP = OUT / SongScore.RATE
        private const val MAX_SECONDS = 600
        /** Milliseconds the motor may be off before it is put right. */
        private const val SLIP = 15.0

        fun effectAvailable() = Build.VERSION.SDK_INT >= 31 && runCatching { HapticGenerator.isAvailable() }.getOrDefault(false)

        private fun vibrator(c: Context): Vibrator =
            if (Build.VERSION.SDK_INT >= 31) {
                c.getSystemService(VibratorManager::class.java).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                c.getSystemService(Vibrator::class.java)
            }

        /** The motor's own speed, or what Android assumes when a phone doesn't say. */
        private fun resonance(v: Vibrator): Float {
            val f = if (Build.VERSION.SDK_INT >= 34) runCatching { v.resonantFrequency }.getOrDefault(Float.NaN) else Float.NaN
            return if (f.isNaN() || f !in 60f..400f) 150f else f
        }

        fun facts(c: Context): List<Fact> {
            val v = vibrator(c)
            val sdk = Build.VERSION.SDK_INT
            fun yes(b: Boolean) = tr(if (b) R.string.yes else R.string.no)
            val out = ArrayList<Fact>()
            val fx = effectAvailable()
            out += Fact(R.string.mh_f_effect, if (sdk < 31) tr(R.string.mh_needs_android, 12) else yes(fx), fx)
            val channel = AudioManager.isHapticPlaybackSupported()
            out += Fact(R.string.mh_f_channel, yes(channel), channel)
            if (Build.VERSION.SDK_INT >= 36) {
                val p = runCatching { v.frequencyProfile }.getOrNull()
                out += Fact(
                    R.string.mh_f_control,
                    if (p == null) tr(R.string.no) else tr(R.string.mh_range, Math.round(p.minFrequencyHz), Math.round(p.maxFrequencyHz)),
                    p != null,
                )
                val env = runCatching { v.areEnvelopeEffectsSupported() }.getOrDefault(false)
                out += Fact(R.string.mh_f_envelope, yes(env), env)
            } else {
                out += Fact(R.string.mh_f_control, tr(R.string.mh_needs_android, 16), false)
            }
            val f = if (Build.VERSION.SDK_INT >= 34) v.resonantFrequency else Float.NaN
            out += Fact(R.string.mh_f_resonance, if (f.isNaN()) tr(R.string.mh_not_said) else tr(R.string.mh_hz, Math.round(f)))
            val amp = v.hasAmplitudeControl()
            out += Fact(R.string.mh_f_strength, yes(amp), amp)
            return out
        }

        fun report(c: Context): String = buildString {
            append("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.DISPLAY})\n")
            for (f in facts(c)) append("${tr(f.title)}: ${f.value}\n")
        }.trim()
    }
}

/** A short tune with a bass and a drum. Beethoven's, so anyone may use it. */
object TestTune {
    private val NOTES = intArrayOf(76, 76, 77, 79, 79, 77, 76, 74, 72, 72, 74, 76, 76, 74, 74, 0, 76, 76, 77, 79, 79, 77, 76, 74, 72, 72, 74, 76, 74, 72, 72, 0)
    private const val BEAT = 0.42

    fun make(): ShortArray {
        val rate = SongScore.RATE
        val each = (BEAT * rate).toInt()
        var phase = 0.0
        return ShortArray(each * NOTES.size) { i ->
            val k = i / each
            val t = (i % each) / rate.toDouble()
            var v = 0.0
            if (NOTES[k] > 0) {
                phase += hz(NOTES[k]) / rate
                val env = min(1.0, t / 0.015) * exp(-t * 2.2) * min(1.0, (BEAT - t) / 0.02)
                for (h in 1..4) v += 0.34 * env * sin(2 * PI * h * phase) * 0.5.pow(h - 1)
            }
            val low = hz(if (k / 4 % 2 == 0) 48 else 43)
            v += 0.12 * sin(2 * PI * low * i / rate) * min(1.0, (BEAT - t) / 0.02)
            val d = (i % (each * 2)) / rate.toDouble()
            v += 0.4 * exp(-d * 16) * sin(2 * PI * (48 * d + 3 * (1 - exp(-d * 30))))
            (v.coerceIn(-1.0, 1.0) * 32000).toInt().toShort()
        }
    }

    private fun hz(note: Int) = 440.0 * 2.0.pow((note - 69) / 12.0)

    fun write(f: File, x: ShortArray) {
        val b = ByteBuffer.allocate(44 + x.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + x.size * 2).put("WAVEfmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(1).putInt(SongScore.RATE).putInt(SongScore.RATE * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(x.size * 2)
        for (v in x) b.putShort(v)
        RandomAccessFile(f, "rw").use { it.setLength(0); it.write(b.array()) }
    }
}
