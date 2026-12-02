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

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            if (state?.state == PlaybackState.STATE_PLAYING) lastPlayingAt = SystemClock.uptimeMillis()
            onChange()
        }
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            localLike = false
            onChange()
        }
        override fun onSessionDestroyed() = refresh(null)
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
        if (started) manager.removeOnActiveSessionsChangedListener(sessionsListener)
        started = false
        controller?.unregisterCallback(callback)
        controller = null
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
            controller?.unregisterCallback(callback)
            controller = pick
            pick?.registerCallback(callback, handler)
        }
        if (isPlaying) lastPlayingAt = SystemClock.uptimeMillis()
        onChange()
    }

    val isPlaying: Boolean
        get() = controller?.playbackState?.state == PlaybackState.STATE_PLAYING

    val art: Bitmap?
        get() {
            val m = controller?.metadata ?: return null
            return m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: m.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        }

    val title: String?
        get() = controller?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)

    val artist: String?
        get() = controller?.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)

    /** Song length in ms, or 0 when unknown. */
    fun duration(): Long = controller?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L

    /** Where the song is now, in ms (moving while it plays), or -1 when unknown. */
    fun position(): Long {
        val state = controller?.playbackState ?: return -1L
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
        val c = controller ?: return null
        if (c.ratingType == Rating.RATING_HEART) {
            val r = c.metadata?.getRating(MediaMetadata.METADATA_KEY_USER_RATING)
            return r?.isRated == true && r.hasHeart()
        }
        return likeAction()?.let { localLike }
    }

    private var localLike = false

    private fun likeAction() = controller?.playbackState?.customActions?.firstOrNull { a ->
        val n = (a.action + " " + a.name).lowercase()
        listOf("like", "favorite", "favourite", "heart", "thumbs_up", "thumb_up").any { it in n } && "dislike" !in n && "unlike" !in n
    }

    fun toggleLike() {
        val c = controller ?: return
        if (c.ratingType == Rating.RATING_HEART) {
            c.transportControls.setRating(Rating.newHeartRating(liked() != true))
            return
        }
        val a = likeAction() ?: return
        c.transportControls.sendCustomAction(a, null)
        localLike = !localLike
    }

    /** 0..1 through the song, or -1 when unknown. */
    fun progress(): Float {
        val c = controller ?: return -1f
        val duration = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val state = c.playbackState ?: return -1f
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

    fun next() = controller?.transportControls?.skipToNext()
    fun previous() = controller?.transportControls?.skipToPrevious()
}
