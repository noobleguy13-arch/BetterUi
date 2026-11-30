/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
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
        override fun onMetadataChanged(metadata: MediaMetadata?) = onChange()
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
