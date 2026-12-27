/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

/**
 * Screen recordings are shown by the right camera punch (the record action), never as a live
 * event: the recorder's ongoing notification has a running clock, so it also looked like a timer
 * and popped a pill even with the camera punch style.
 */
object ScreenRecord {
    /**
     * Best guess at "this is a screen recording": an ongoing notification from a screen recorder
     * (Samsung's, AOSP's or one that says so). There is no public rootless API for other apps'
     * recordings, so this reads the notification.
     */
    fun matches(sbn: android.service.notification.StatusBarNotification): Boolean {
        if (!sbn.isOngoing) return false
        val pkg = sbn.packageName.lowercase()
        if ("screenrecord" in pkg || pkg == "com.samsung.android.app.smartcapture") return true
        val n = sbn.notification
        val ch = (n.channelId ?: "").lowercase()
        if ("screen_record" in ch || "screenrecord" in ch) return true
        val text = (n.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString() ?: "").lowercase() + " " +
            (n.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString() ?: "").lowercase()
        return "screen record" in text || "запись экрана" in text || "записи экрана" in text
    }
}
