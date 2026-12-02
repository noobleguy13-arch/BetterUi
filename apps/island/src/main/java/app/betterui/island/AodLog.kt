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

    private fun file(context: Context) = File(context.filesDir, "aod_log.txt")

    @Synchronized
    fun log(context: Context, msg: String) {
        if (!loaded) {
            loaded = true
            runCatching { file(context).readLines().takeLast(MAX_LINES).forEach { lines.addLast(it) } }
        }
        lines.addLast(time.format(Date()) + "  " + msg)
        while (lines.size > MAX_LINES) lines.removeFirst()
        runCatching { file(context).writeText(lines.joinToString("\n")) }
    }

    @Synchronized
    fun text(context: Context): String {
        if (!loaded) {
            loaded = true
            runCatching { file(context).readLines().takeLast(MAX_LINES).forEach { lines.addLast(it) } }
        }
        return lines.joinToString("\n")
    }

    @Synchronized
    fun clear(context: Context) {
        lines.clear()
        loaded = true
        runCatching { file(context).delete() }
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
