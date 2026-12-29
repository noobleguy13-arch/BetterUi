/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Hanging up from the island. The call notification's own button comes first. Some phone apps do
 * nothing when it is pressed from outside the shade; then, if the same call is still up, the
 * accessibility service presses the headset button, which ends a call.
 */
object CallEnd {
    private val WORDS = Regex("\\b(hang\\s?up|end|disconnect)\\b", RegexOption.IGNORE_CASE)

    /** Ends a running call. Not "decline": on a ringing call the headset button would answer it. */
    fun ends(a: Notification.Action) = WORDS.containsMatchIn(a.title ?: "")

    /** The two buttons that fit in the card; ending the call is always one of them. */
    fun two(all: List<Notification.Action>): List<Notification.Action> {
        val end = all.firstOrNull(::ends) ?: return all.take(2)
        return if (all.indexOf(end) < 2) all.take(2) else listOf(all[0], end)
    }

    fun press(context: Context, e: IslandEvent, a: Notification.Action) {
        val pi = a.actionIntent
        val sent = runCatching { IslandAccessibilityService.sendAllowingStart(context, pi) }
        val how = if (Build.VERSION.SDK_INT < 31) "?" else if (pi.isActivity) "activity" else if (pi.isBroadcast) "broadcast" else "service"
        AodLog.log(context, "call: pressed ${a.title} ($how) of ${pi.creatorPackage}${sent.exceptionOrNull()?.let { ", failed: $it" } ?: ""}")
        if (Build.VERSION.SDK_INT < 31 || !ends(a)) return
        Handler(Looper.getMainLooper()).postDelayed({
            if (stillUp(context, e)) {
                val ok = IslandAccessibilityService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_KEYCODE_HEADSETHOOK)
                AodLog.log(context, "call: still up, pressed the headset button: $ok")
            }
        }, WAIT_MS)
    }

    /**
     * Only the phone's own calls (an app's call doesn't answer to that button, and music would),
     * and only when it is the one call there is: with a second one waiting the button would answer it.
     */
    private fun stillUp(context: Context, e: IslandEvent): Boolean {
        if (context.getSystemService(AudioManager::class.java).mode != AudioManager.MODE_IN_CALL) return false
        val call = MediaListenerService.currentNotifications()
            .filter { it.notification.category == Notification.CATEGORY_CALL && (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
            .singleOrNull() ?: return false
        return call.key == e.key && (e.chronoBase == 0L || call.notification.`when` == e.chronoBase) &&
            call.notification.actions.orEmpty().any(::ends)
    }

    const val WAIT_MS = 1_500L
}
