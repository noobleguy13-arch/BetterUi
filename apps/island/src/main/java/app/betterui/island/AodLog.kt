/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.Context
import android.view.Display
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A small on-phone log of what the AOD picture and the super wallpaper did: screen off and on,
 * display states, when the picture was shown or taken down, and where the video was. Testers copy
 * it from the AOD page and paste it; no computer or adb needed. It keeps only the last few hundred
 * lines and never leaves the phone by itself.
 */
object AodLog {
    private const val MAX_LINES = 400
    private val lines = ArrayDeque<String>()
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var loaded = false

    // Perf (2026-12-06): every line used to rewrite the whole file (up to 400 lines) on the main
    // thread, and the AOD writes several lines at each screen off/on, exactly when the lock
    // screen and unlock animation need the main thread. Lines now go to memory at once and to
    // the file on a background thread, several lines per write.
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "BetterUiLog").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private var writePending = false

    private fun file(context: Context) = File(context.filesDir, "aod_log.txt")

    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        runCatching { file(context).readLines().takeLast(MAX_LINES).forEach { lines.addLast(it) } }
    }

    @Synchronized
    fun log(context: Context, msg: String) {
        load(context)
        lines.addLast(time.format(Date()) + "  " + msg)
        while (lines.size > MAX_LINES) lines.removeFirst()
        if (writePending) return
        writePending = true
        val app = context.applicationContext
        runCatching {
            writer.execute {
                val snapshot = synchronized(this) {
                    writePending = false
                    lines.joinToString("\n")
                }
                runCatching { file(app).writeText(snapshot) }
            }
        }.onFailure { writePending = false }
    }

    @Synchronized
    fun text(context: Context): String {
        load(context)
        return lines.joinToString("\n")
    }

    @Synchronized
    fun clear(context: Context) {
        lines.clear()
        loaded = true
        val app = context.applicationContext
        runCatching { writer.execute { runCatching { file(app).delete() } } }
    }

    fun state(s: Int?) = when (s) {
        Display.STATE_OFF -> "OFF"
        Display.STATE_ON -> "ON"
        Display.STATE_DOZE -> "DOZE"
        Display.STATE_DOZE_SUSPEND -> "DOZE_SUSPEND"
        Display.STATE_ON_SUSPEND -> "ON_SUSPEND"
        Display.STATE_VR -> "VR"
        null -> "none"
        else -> "UNKNOWN($s)"
    }
}

/**
 * Errors caught by the crash guards, written to the same on-phone log testers already copy from
 * the AOD page, so a "the island vanished" report comes with the reason. The same error is
 * written at most once every 10 seconds (a guard in the frame loop could otherwise repeat it at
 * the display's refresh rate).
 */
object CoreLog {
    private val last = HashMap<String, Long>()

    fun error(context: Context, where: String, t: Throwable) {
        val key = where + ":" + t.javaClass.name
        val now = android.os.SystemClock.uptimeMillis()
        synchronized(last) {
            val prev = last[key]
            if (prev != null && now - prev < 10_000L) return
            last[key] = now
        }
        android.util.Log.e("BetterUi", "Recovered in $where", t)
        val at = t.stackTrace.firstOrNull { it.className.startsWith("app.betterui") }
        AodLog.log(context, "ERROR in $where: $t" + (at?.let { " at ${it.fileName}:${it.lineNumber}" } ?: ""))
    }

    /** Runs [block]; a failure is logged and swallowed so the caller (a service) keeps going. */
    inline fun guard(context: Context, where: String, block: () -> Unit) {
        try {
            block()
        } catch (t: RuntimeException) {
            error(context, where, t)
        } catch (t: LinkageError) {
            // A missing API on an older or OEM build (NoSuchMethodError and friends).
            error(context, where, t)
        }
    }
}
