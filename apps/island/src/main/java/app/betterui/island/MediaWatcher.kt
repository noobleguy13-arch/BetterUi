/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Follows the active music session. Picks the session that is playing, else the most recent one.
 * Needs the notification listener to be enabled; [start] returns false until it is.
 */
class MediaWatcher(context: Context, private val onChange: () -> Unit) {

    private val app = context.applicationContext
    private val manager = app.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = ComponentName(app, MediaListenerService::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var started = false

    var controller: MediaController? = null
        private set

    // Perf (2026-12-06 quality pass): MediaController.getMetadata() and getPlaybackState() are
    // Binder calls into the player's process, and the metadata parcel carries the album art
    // bitmap. The island read them several times per frame (art, isPlaying, progress, accent),
    // i.e. hundreds of IPC round trips and bitmap copies a second at 120 Hz while music played,
    // each returning a new Bitmap that the GPU then had to upload again. Now they are read once
    // when the session reports a change and served from these fields.
    private var metadata: MediaMetadata? = null
    private var state: PlaybackState? = null
    private var cachedArt: Bitmap? = null
    private var ratingType = Rating.RATING_NONE

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            this@MediaWatcher.state = state
            if (state?.state == PlaybackState.STATE_PLAYING) lastPlayingAt = SystemClock.uptimeMillis()
            onChange()
        }
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            localLike = false
            setMetadata(metadata)
            onChange()
        }
        override fun onSessionDestroyed() = refresh(null)
    }

    private fun setMetadata(m: MediaMetadata?) {
        metadata = m
        cachedArt = m?.let { readArt(it) }
    }

    /**
     * The cover, once per song, scaled down to what the island can show (the record is the
     * largest use, ~120 dp across). Players hand over covers up to 1000+ px square; uploading
     * those to the GPU is wasted memory and time.
     */
    private fun readArt(m: MediaMetadata): Bitmap? {
        val b = runCatching {
            m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: m.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        }.getOrNull() ?: return null
        val max = (140 * app.resources.displayMetrics.density).toInt().coerceAtLeast(64)
        val big = maxOf(b.width, b.height)
        if (big <= max || b.width <= 0 || b.height <= 0) return b
        val k = max.toFloat() / big
        return runCatching {
            Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true)
        }.getOrDefault(b)
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { refresh(it) }

    /** When playback last stopped being "playing", so a paused song can linger a little. */
    var lastPlayingAt = 0L
        private set

    fun start(): Boolean {
        if (started) return true
        return try {
            manager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, handler)
            started = true
            refresh(manager.getActiveSessions(listenerComponent))
            true
        } catch (e: SecurityException) {
            false
        }
    }

    fun stop() {
        if (started) runCatching { manager.removeOnActiveSessionsChangedListener(sessionsListener) }
        started = false
        controller?.let { c -> runCatching { c.unregisterCallback(callback) } }
        controller = null
        metadata = null
        state = null
        cachedArt = null
    }

    private fun refresh(sessions: List<MediaController>?) {
        val list = sessions ?: try {
            manager.getActiveSessions(listenerComponent)
        } catch (e: SecurityException) {
            emptyList()
        }
        val pick = list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: list.firstOrNull()
        if (pick?.sessionToken != controller?.sessionToken) {
            controller?.let { c -> runCatching { c.unregisterCallback(callback) } }
            controller = pick
            pick?.let { c -> runCatching { c.registerCallback(callback, handler) } }
            localLike = false
        }
        // One read per session change; the callback keeps them fresh from here.
        state = pick?.playbackState
        ratingType = pick?.let { runCatching { it.ratingType }.getOrNull() } ?: Rating.RATING_NONE
        setMetadata(pick?.metadata)
        if (isPlaying) lastPlayingAt = SystemClock.uptimeMillis()
        onChange()
    }

    val isPlaying: Boolean
        get() = controller != null && state?.state == PlaybackState.STATE_PLAYING

    /** The cover (cached and scaled once per song; the same object every frame). */
    val art: Bitmap?
        get() = if (controller != null) cachedArt else null

    val title: String?
        get() = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)

    val artist: String?
        get() = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)

    /** Song length in ms, or 0 when unknown. */
    fun duration(): Long = if (controller != null) metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L else 0L

    /** Where the song is now, in ms (moving while it plays), or -1 when unknown. */
    fun position(): Long {
        if (controller == null) return -1L
        val state = state ?: return -1L
        var pos = state.position
        if (pos < 0L) return -1L
        if (state.state == PlaybackState.STATE_PLAYING) {
            pos += ((SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
        }
        val d = duration()
        return if (d > 0L) pos.coerceIn(0L, d) else pos
    }

    fun seekTo(fraction: Float) {
        val d = duration()
        if (d > 0L) controller?.transportControls?.seekTo((d * fraction.coerceIn(0f, 1f)).toLong())
    }

    /**
     * Whether the song is liked: the session's heart rating, or null when the player offers no
     * way to like from outside (no heart rating and no like/favourite custom action).
     */
    fun liked(): Boolean? {
        if (controller == null) return null
        if (ratingType == Rating.RATING_HEART) {
            val r = metadata?.getRating(MediaMetadata.METADATA_KEY_USER_RATING)
            return r?.isRated == true && r.hasHeart()
        }
        return likeAction()?.let { localLike }
    }

    private var localLike = false

    private fun likeAction() = state?.customActions?.firstOrNull { a ->
        val n = (a.action + " " + a.name).lowercase()
        listOf("like", "favorite", "favourite", "heart", "thumbs_up", "thumb_up").any { it in n } && "dislike" !in n && "unlike" !in n
    }

    fun toggleLike() {
        val c = controller ?: return
        if (ratingType == Rating.RATING_HEART) {
            c.transportControls.setRating(Rating.newHeartRating(liked() != true))
            return
        }
        val a = likeAction() ?: return
        c.transportControls.sendCustomAction(a, null)
        localLike = !localLike
    }

    /** 0..1 through the song, or -1 when unknown. */
    fun progress(): Float {
        if (controller == null) return -1f
        val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val state = state ?: return -1f
        if (duration <= 0L) return -1f
        var pos = state.position
        if (state.state == PlaybackState.STATE_PLAYING) {
            pos += ((SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
        }
        return (pos.toFloat() / duration).coerceIn(0f, 1f)
    }

    fun playPause() {
        val t = controller?.transportControls ?: return
        if (isPlaying) t.pause() else t.play()
    }

    fun next() { controller?.transportControls?.skipToNext() }
    fun previous() { controller?.transportControls?.skipToPrevious() }
}
