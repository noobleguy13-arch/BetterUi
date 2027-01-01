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
        /** Unlocked while the wallpaper wasn't visible yet: play the unlock act once it shows. */
        private var pendingUnlock = false
        private var visibleNow = false
        private val loopHome get() = prefs.getBoolean(Prefs.SUPER_LOOP, true)

        private val prefs get() = Prefs.get(this@SuperWallpaperService)
        private val split get() = prefs.getInt(Prefs.SUPER_SPLIT, 50).coerceIn(5, 95) / 100f

        /**
         * Where the lock screen starts, in ms. When AOD plays this wallpaper's opening, the lock
         * screen picks up from the frame AOD stopped on, so the three run as one motion.
         */
        private fun lockStart(p: MediaPlayer): Int {
            val aodPlays = prefs.getBoolean(Prefs.AOD_ENABLED, false) &&
                prefs.getString(Prefs.AOD_KIND, null) == Prefs.AOD_KIND_SUPER
            if (!aodPlays) return 0
            val aod = prefs.getInt(Prefs.SUPER_AOD, 15).coerceIn(0, 90) / 100f
            return (p.duration * minOf(aod, split - 0.03f).coerceAtLeast(0f)).toInt()
        }

        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                log("wallpaper: ${i.action?.substringAfterLast('.')} visible=$visibleNow preview=$isPreview")
                when (i.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        pendingUnlock = false
                        rewind()
                    }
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

        private fun log(msg: String) {
            if (!isPreview) AodLog.log(this@SuperWallpaperService, msg)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            log("wallpaper visible=$visible position=${runCatching { player?.takeIf { prepared }?.currentPosition }.getOrNull()}")
            visibleNow = visible
            if (!visible) {
                player?.takeIf { prepared && it.isPlaying }?.pause()
                return
            }
            if (prefs.getLong(Prefs.SUPER_VERSION, 0L) != loadedVersion) {
                release()
                load(surfaceHolder)
                return
            }
            when {
                pendingUnlock -> unlockAct()
                // Back on the home screen: keep it alive.
                loopHome && player?.isPlaying == false -> homeLoop()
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
                    setOnCompletionListener { homeLoop() }
                    setOnPreparedListener {
                        prepared = true
                        log("wallpaper ready: ${it.duration} ms")
                        it.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
                        // Opened while in use (e.g. just set): show the home end.
                        if (isPreview) lockAct() else if (loopHome) homeLoop() else it.seekTo(it.duration.coerceAtLeast(1) - 1)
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
            log("wallpaper play from=$from to=$to (at ${p.currentPosition})")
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
            seek(p, lockStart(p))
        }

        private fun lockAct() {
            val p = player ?: return
            if (!prepared) return
            play(lockStart(p), (p.duration * split).toInt())
        }

        private fun unlockAct() {
            val p = player ?: return
            if (!prepared) return
            if (!visibleNow) {
                // Some phones show the wallpaper only once the unlock animation lands.
                pendingUnlock = true
                return
            }
            pendingUnlock = false
            // From wherever the lock act got to, on to the end.
            play(if (p.currentPosition > (p.duration * split).toInt() + 200) (p.duration * split).toInt() else -1, -1)
        }

        /** On the home screen the home act plays on a loop (or holds its last frame when off). */
        private fun homeLoop() {
            val p = player ?: return
            if (!prepared || !visibleNow || !loopHome || pendingUnlock) return
            play((p.duration * split).toInt(), -1)
        }
    }

    companion object {
        fun videoFile(context: Context) = File(context.filesDir, "super_wallpaper.mp4")

        /** Copies the user's video in (own temp file, size-limited, atomic replace). */
        fun importVideo(context: Context, uri: Uri): SafeImport.Result {
            SafeImport.cleanStale(context)
            val r = SafeImport.copyVideo(context, uri, videoFile(context))
            if (r == SafeImport.Result.OK) {
                Prefs.get(context).edit().putLong(Prefs.SUPER_VERSION, System.currentTimeMillis()).apply()
                linkAod(context)
            }
            return r
        }

        /**
         * One set, AOD to lock to home: AOD plays the video's opening and holds where it ends,
         * which is exactly where the lock act starts when the screen turns on.
         */
        fun linkAod(context: Context): Boolean = runCatching {
            if (!videoFile(context).exists()) return false
            Prefs.get(context).edit()
                .putString(Prefs.AOD_KIND, Prefs.AOD_KIND_SUPER)
                .putBoolean(Prefs.AOD_USER_PICKED, false)
                .putLong(Prefs.AOD_IMAGE_VERSION, System.currentTimeMillis())
                .putBoolean(Prefs.AOD_ENABLED, true)
                .apply()
            true
        }.getOrDefault(false)

        /** Is AOD playing this wallpaper's opening? */
        fun linkedToAod(context: Context) = Prefs.get(context).getString(Prefs.AOD_KIND, null) == Prefs.AOD_KIND_SUPER

        /**
         * A port's AOD part: if its APK carries an AOD picture or video (a file with "aod" in its
         * path), that becomes the AOD media. Ports drawn by a phone maker's own engine have none; then
         * this returns false and the user picks an AOD picture or video instead.
         */
        fun linkPortAod(context: Context, packageName: String): Boolean = runCatching {
            val apk = context.packageManager.getApplicationInfo(packageName, 0).sourceDir
            java.util.zip.ZipFile(apk).use { zip ->
                val videoExt = listOf(".mp4", ".webm", ".mkv", ".3gp")
                val imageExt = listOf(".png", ".jpg", ".jpeg", ".webp")
                val candidates = zip.entries().asSequence()
                    .filter { !it.isDirectory && "aod" in it.name.lowercase() }
                    .filter { e -> (videoExt + imageExt).any { e.name.lowercase().endsWith(it) } }
                    .toList()
                // Prefer a video, then the biggest picture (likely full screen, not an icon).
                val pick = candidates.filter { e -> videoExt.any { e.name.lowercase().endsWith(it) } }.maxByOrNull { it.size }
                    ?: candidates.filter { it.size > 40_000 }.maxByOrNull { it.size }
                    ?: return false
                val isVideo = videoExt.any { pick.name.lowercase().endsWith(it) }
                val out = if (isVideo) AodOverlay.videoFile(context) else AodOverlay.imageFile(context)
                if (pick.size > SafeImport.MAX_VIDEO_BYTES) return false
                val r = zip.getInputStream(pick).use { input -> SafeImport.copyStream(input, out) }
                if (r != SafeImport.Result.OK) return false
                Prefs.get(context).edit()
                    .putString(Prefs.AOD_KIND, if (isVideo) Prefs.AOD_KIND_VIDEO else Prefs.AOD_KIND_IMAGE)
                    .putBoolean(Prefs.AOD_USER_PICKED, true)
                    .putLong(Prefs.AOD_IMAGE_VERSION, System.currentTimeMillis())
                    .putBoolean(Prefs.AOD_ENABLED, true)
                    .apply()
                true
            }
        }.getOrDefault(false)
    }
}
