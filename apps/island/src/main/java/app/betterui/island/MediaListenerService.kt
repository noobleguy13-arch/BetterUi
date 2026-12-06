/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Being an enabled notification listener is what lets this app read media sessions (music only)
 * without root. It also feeds the island's live events and recording detection.
 */
class MediaListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        instance = this
        Hub.notifyListenerConnected()
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn?.let { Hub.notifyPosted(it) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn?.let { Hub.notifyRemoved(it) }
    }

    companion object {
        @Volatile
        var instance: MediaListenerService? = null
            private set

        fun currentNotifications(): List<StatusBarNotification> = try {
            instance?.activeNotifications?.toList().orEmpty()
        } catch (e: SecurityException) {
            emptyList()
        } catch (e: RuntimeException) {
            emptyList()
        }
    }
}

/** In-process events between the two services (they share the app process). Main thread. */
object Hub {
    private val listenerConnected = mutableListOf<() -> Unit>()

    fun onListenerConnected(cb: () -> Unit) { listenerConnected += cb }
    fun remove(cb: () -> Unit) { listenerConnected.remove(cb) }

    private val posted = mutableListOf<(StatusBarNotification) -> Unit>()
    private val removed = mutableListOf<(StatusBarNotification) -> Unit>()
    fun onPosted(cb: (StatusBarNotification) -> Unit) { posted += cb }
    fun onRemoved(cb: (StatusBarNotification) -> Unit) { removed += cb }
    fun removePosted(cb: (StatusBarNotification) -> Unit) { posted.remove(cb) }
    fun removeRemoved(cb: (StatusBarNotification) -> Unit) { removed.remove(cb) }
    fun notifyPosted(sbn: StatusBarNotification) = posted.toList().forEach { it(sbn) }
    fun notifyRemoved(sbn: StatusBarNotification) = removed.toList().forEach { it(sbn) }

    fun notifyListenerConnected() = listenerConnected.toList().forEach { it() }
}
