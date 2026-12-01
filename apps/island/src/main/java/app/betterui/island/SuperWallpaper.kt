/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import java.io.File

/**
 * BetterUi's super wallpaper: a live wallpaper made from a video of the user's, in two acts.
 * Screen on (lock screen): the first part plays and stops at the unlock point. Unlock: the rest
 * plays into the home screen and holds its last frame. Screen off: back to the start.
 * The same wallpaper covers home and lock. Nothing is bundled: the video comes from the phone.
 */
class SuperWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = SuperEngine()

    private inner class SuperEngine : Engine() {
        private val handler = Handler(Looper.getMainLooper())
        private var player: MediaPlayer? = null
        private var prepared = false
        /** Where the current act stops, in ms; -1 plays to the end. */
        private var stopAt = -1
        private var loadedVersion = -1L

        private val prefs get() = Prefs.get(this@SuperWallpaperService)
        private val split get() = prefs.getInt(Prefs.SUPER_SPLIT, 50).coerceIn(5, 95) / 100f

        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.action) {
                    Intent.ACTION_SCREEN_OFF -> rewind()
                    Intent.ACTION_SCREEN_ON -> lockAct()
                    Intent.ACTION_USER_PRESENT -> unlockAct()
                }
            }
        }

        private val watch = object : Runnable {
            override fun run() {
                val p = player ?: return
                if (!prepared) return
                if (stopAt >= 0 && p.isPlaying && p.currentPosition >= stopAt) {
                    p.pause()
                    return
                }
                if (p.isPlaying) handler.postDelayed(this, 16L)
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            setOffsetNotificationsEnabled(false)
            val f = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, Context.RECEIVER_EXPORTED) else registerReceiver(receiver, f)
        }

        override fun onDestroy() {
            runCatching { unregisterReceiver(receiver) }
            release()
            super.onDestroy()
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            load(holder)
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            release()
            super.onSurfaceDestroyed(holder)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            if (!visible) {
                player?.takeIf { prepared && it.isPlaying }?.pause()
                return
            }
            if (prefs.getLong(Prefs.SUPER_VERSION, 0L) != loadedVersion) {
                release()
                load(surfaceHolder)
            }
        }

        private fun load(holder: SurfaceHolder) {
            val file = videoFile(this@SuperWallpaperService)
            loadedVersion = prefs.getLong(Prefs.SUPER_VERSION, 0L)
            if (!file.exists()) return
            prepared = false
            player = runCatching {
                MediaPlayer().apply {
                    setDataSource(file.path)
                    setSurface(holder.surface)
                    setVolume(0f, 0f)
                    setOnPreparedListener {
                        prepared = true
                        it.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
                        // Opened while in use (e.g. just set): show the home end.
                        if (isPreview) lockAct() else it.seekTo(it.duration.coerceAtLeast(1) - 1)
                    }
                    prepareAsync()
                }
            }.getOrNull()
        }

        private fun release() {
            handler.removeCallbacks(watch)
            runCatching { player?.release() }
            player = null
            prepared = false
        }

        private fun play(from: Int, to: Int) {
            val p = player ?: return
            if (!prepared) return
            stopAt = to
            if (from >= 0) seek(p, from)
            p.start()
            handler.removeCallbacks(watch)
            handler.post(watch)
        }

        private fun seek(p: MediaPlayer, ms: Int) {
            if (Build.VERSION.SDK_INT >= 26) p.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST) else p.seekTo(ms)
        }

        /** Screen off: ready at the first frame for the next wake. */
        private fun rewind() {
            val p = player ?: return
            if (!prepared) return
            if (p.isPlaying) p.pause()
            handler.removeCallbacks(watch)
            seek(p, 0)
        }

        private fun lockAct() {
            val p = player ?: return
            if (!prepared) return
            play(0, (p.duration * split).toInt())
        }

        private fun unlockAct() {
            val p = player ?: return
            if (!prepared) return
            // From wherever the lock act got to, on to the end, holding the last frame.
            play(-1, -1)
        }
    }

    companion object {
        fun videoFile(context: Context) = File(context.filesDir, "super_wallpaper.mp4")

        fun importVideo(context: Context, uri: Uri): Boolean = runCatching {
            val tmp = File(context.filesDir, "super_wallpaper.tmp")
            context.contentResolver.openInputStream(uri)!!.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            tmp.renameTo(videoFile(context)).also {
                if (it) Prefs.get(context).edit().putLong(Prefs.SUPER_VERSION, System.currentTimeMillis()).apply()
            }
        }.getOrDefault(false)
    }
}
