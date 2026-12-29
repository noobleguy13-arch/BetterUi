/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Something the island shows besides music. */
data class IslandEvent(
    val key: String,
    val kind: Kind,
    val icon: Bitmap?,
    /** Accent for the compact text and the icon ring. */
    val tint: Int,
    val title: CharSequence,
    val text: CharSequence?,
    /** Wall-clock base for a running clock: start of a call or stopwatch, end of a timer. */
    val chronoBase: Long = 0L,
    val countDown: Boolean = false,
    /** 0..1 for charging or a progress notification, else -1. */
    val progress: Float = -1f,
    val contentIntent: PendingIntent? = null,
    val actions: List<Notification.Action> = emptyList(),
    val shortText: CharSequence? = null,
    /** Icon path for a system event (see [Glyphs]); [off] draws a slash through it. */
    val glyph: String? = null,
    val off: Boolean = false,
    /** What a tap opens instead of a card; keep one instance per event, it counts for equality. */
    val open: (() -> Unit)? = null,
) {
    enum class Kind { NOTIFICATION, CALL, TIMER, NAVIGATION, CHARGING, PROGRESS, SYSTEM }
}

/**
 * Turns notifications and the charger into island events, rootless: the notification listener
 * (already needed for music) sees every notification, and ACTION_POWER_CONNECTED is a public
 * broadcast.
 *
 * - Ongoing calls, timers/stopwatches and navigation are "live": they stay in the island as a
 *   compact pill while they last (call > timer > navigation). With more than one, the pill shows
 *   the first and the others get dots (see [LiquidSplit]).
 * - New notifications and plugging in the charger "flash": the pill expands for a few seconds.
 */
class LiveEvents(
    private val context: Context,
    private val onLive: (List<IslandEvent>) -> Unit,
    private val onFlash: (IslandEvent) -> Unit,
    /** Plugged in, with the level; null once unplugged. */
    private val onCharge: (IslandEvent?) -> Unit = {},
    /** A notification left the shade (its key). */
    private val onGone: (String) -> Unit = {},
) {
    private val prefs = Prefs.get(context)
    private val handler = Handler(Looper.getMainLooper())
    private val live = LinkedHashMap<String, IslandEvent>()
    /** Last `when` per key, so updates to a notification don't pop it again. */
    private val seen = HashMap<String, Long>()
    private val iconCache = HashMap<String, Bitmap?>()

    private val posted: (StatusBarNotification) -> Unit = { onPosted(it) }
    private val removed: (StatusBarNotification) -> Unit = { onRemoved(it) }
    private val power = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_POWER_CONNECTED -> charging()
                Intent.ACTION_BATTERY_CHANGED -> {
                    val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                    val l = if (i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0) -1 else i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / scale
                    if (l != plugged) {
                        plugged = l
                        publishCharge()
                    }
                }
            }
        }
    }
    /** The level while the charger is in, else -1. */
    private var plugged = -1

    private fun publishCharge() = onCharge(if (plugged >= 0 && prefs.getBoolean(Prefs.EV_CHARGING, true)) chargeEvent(plugged) else null)

    private fun chargeEvent(level: Int) = IslandEvent(
        key = "charging",
        kind = IslandEvent.Kind.CHARGING,
        icon = null,
        tint = if (level <= 20) 0xFFFF453A.toInt() else 0xFF30D158.toInt(),
        title = tr(R.string.charging),
        text = "$level%",
        progress = level / 100f,
        shortText = "$level%",
    )

    fun start() {
        Hub.onPosted(posted)
        Hub.onRemoved(removed)
        val filter = IntentFilter(Intent.ACTION_POWER_CONNECTED).apply { addAction(Intent.ACTION_BATTERY_CHANGED) }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(power, filter, Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(power, filter)
        }
        // Pick up anything ongoing from before.
        MediaListenerService.currentNotifications().forEach { onPosted(it, quiet = true) }
    }

    fun stop() {
        Hub.removePosted(posted)
        Hub.removeRemoved(removed)
        runCatching { context.unregisterReceiver(power) }
        handler.removeCallbacksAndMessages(null)
    }

    /** Re-evaluates after a settings change. */
    fun refresh() {
        live.clear()
        MediaListenerService.currentNotifications().forEach { onPosted(it, quiet = true) }
        handler.removeCallbacks(publishLater)
        doPublish()
        publishCharge()
    }

    private fun onPosted(sbn: StatusBarNotification, quiet: Boolean = false) {
        if (sbn.packageName == context.packageName) return
        val n = sbn.notification
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return // music has its own island
        // The recording has the right punch; its notification's clock is not a timer.
        if (ScreenRecord.matches(sbn)) {
            if (live.remove(sbn.key) != null) publishLive()
            return
        }

        val kind = classify(sbn)
        if (kind != null && enabled(kind)) {
            live[sbn.key] = toEvent(sbn, kind)
            publishLive()
            // A ringing call pops open too.
            if (!quiet && kind == IslandEvent.Kind.CALL && seen.put(sbn.key, n.`when`) == null) onFlash(live[sbn.key]!!)
            return
        }
        if (live.remove(sbn.key) != null) publishLive()

        if (quiet || !prefs.getBoolean(Prefs.EV_NOTIFICATIONS, true)) return
        if (sbn.isOngoing || !sbn.isClearable) return
        if (n.extras.getCharSequence(Notification.EXTRA_TITLE).isNullOrBlank()) return
        val previous = seen.put(sbn.key, n.`when`)
        if (previous != null && ((n.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0 || previous == n.`when`)) return
        if (!important(sbn)) return
        onFlash(toEvent(sbn, IslandEvent.Kind.NOTIFICATION))
    }

    private fun onRemoved(sbn: StatusBarNotification) {
        seen.remove(sbn.key)
        onGone(sbn.key)
        if (live.remove(sbn.key) != null) publishLive()
    }

    private val order = listOf(IslandEvent.Kind.CALL, IslandEvent.Kind.TIMER, IslandEvent.Kind.NAVIGATION, IslandEvent.Kind.PROGRESS)

    /**
     * Everything running, most important first. Equals keep the order they already show in, and
     * one app's several of a kind (a store's downloads) count as one.
     */
    private fun pick(): List<IslandEvent> = live.values
        .sortedWith(compareBy({ order.indexOf(it.kind) }, { e -> published.indexOfFirst { it.key == e.key }.let { if (it < 0) Int.MAX_VALUE else it } }))
        // A notification key is user|package|id|tag|uid.
        .distinctBy { it.key.split('|').getOrNull(1) to it.kind }

    /** The live events the island has now. */
    private var published: List<IslandEvent> = emptyList()
    private var waiting = false
    private val publishLater = Runnable { doPublish() }

    /**
     * Some apps update a running timer by cancelling and re-posting its notification every tick,
     * or post a tick that briefly doesn't look like a timer. Each tick took the event away and put
     * it back, and the island blurred out and in: the flash on every refresh. When a shown event
     * goes away, wait a moment before letting go; a re-post of the same key in that time just
     * updates it in place. Nothing new joins during the wait, so an app that re-posts under
     * another key doesn't show up twice.
     */
    private fun publishLive() {
        if (published.any { !live.containsKey(it.key) }) {
            // Once per wait: another event's ticks must not keep the ended one alive.
            if (!waiting) handler.postDelayed(publishLater, LINGER_MS)
            waiting = true
            published = published.map { live[it.key] ?: it }
            onLive(published)
            return
        }
        handler.removeCallbacks(publishLater)
        doPublish()
    }

    private fun doPublish() {
        waiting = false
        published = pick()
        onLive(published)
    }

    private fun enabled(kind: IslandEvent.Kind) = when (kind) {
        IslandEvent.Kind.CALL -> prefs.getBoolean(Prefs.EV_CALLS, true)
        IslandEvent.Kind.TIMER -> prefs.getBoolean(Prefs.EV_TIMERS, true)
        IslandEvent.Kind.NAVIGATION -> prefs.getBoolean(Prefs.EV_NAVIGATION, true)
        IslandEvent.Kind.CHARGING -> prefs.getBoolean(Prefs.EV_CHARGING, true)
        IslandEvent.Kind.NOTIFICATION -> prefs.getBoolean(Prefs.EV_NOTIFICATIONS, true)
        IslandEvent.Kind.PROGRESS -> prefs.getBoolean(Prefs.EV_PROGRESS, true)
        IslandEvent.Kind.SYSTEM -> true
    }

    private fun classify(sbn: StatusBarNotification): IslandEvent.Kind? {
        val n = sbn.notification
        return when {
            n.category == Notification.CATEGORY_CALL -> IslandEvent.Kind.CALL
            !sbn.isOngoing -> null
            n.category == Notification.CATEGORY_NAVIGATION -> IslandEvent.Kind.NAVIGATION
            n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) -> IslandEvent.Kind.TIMER
            n.category == "stopwatch" -> IslandEvent.Kind.TIMER
            // Downloads, uploads, deliveries: anything ongoing with a real progress bar.
            n.extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0 &&
                !n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE) -> IslandEvent.Kind.PROGRESS
            else -> null
        }
    }

    /** Skips silent and low-importance notifications, like the heads-up rules do. */
    private fun important(sbn: StatusBarNotification): Boolean {
        val l = MediaListenerService.instance ?: return true
        val ranking = NotificationListenerService.Ranking()
        val map = runCatching { l.currentRanking }.getOrNull() ?: return true
        if (!map.getRanking(sbn.key, ranking)) return true
        if (ranking.matchesInterruptionFilter().not()) return false
        return ranking.importance >= NotificationManager.IMPORTANCE_DEFAULT
    }

    private fun toEvent(sbn: StatusBarNotification, kind: IslandEvent.Kind): IslandEvent {
        val n = sbn.notification
        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE) ?: appLabel(sbn.packageName)
        val text = e.getCharSequence(Notification.EXTRA_TEXT) ?: e.getCharSequence(Notification.EXTRA_SUB_TEXT)
        val countDown = e.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
        val chrono = if (kind == IslandEvent.Kind.CALL || kind == IslandEvent.Kind.TIMER) n.`when` else 0L
        val max = e.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        val progress = if (max > 0) e.getInt(Notification.EXTRA_PROGRESS, 0) / max.toFloat() else -1f
        val tint = when (kind) {
            IslandEvent.Kind.CALL -> 0xFF34C759.toInt()
            IslandEvent.Kind.TIMER -> 0xFFFF9F0A.toInt()
            IslandEvent.Kind.NAVIGATION -> 0xFF0A84FF.toInt()
            IslandEvent.Kind.PROGRESS -> 0xFFFF9F0A.toInt()
            else -> if (n.color != 0 && n.color != Notification.COLOR_DEFAULT) n.color or 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        val actions = n.actions.orEmpty().filter { it.remoteInputs.isNullOrEmpty() && it.actionIntent != null }
            .let { if (kind == IslandEvent.Kind.CALL) CallEnd.two(it) else it.take(2) }
        val short = when (kind) {
            IslandEvent.Kind.NAVIGATION -> title
            else -> null
        }
        return IslandEvent(
            key = sbn.key,
            kind = kind,
            icon = icon(sbn),
            tint = tint,
            title = title,
            text = text,
            chronoBase = chrono,
            countDown = countDown,
            progress = progress,
            contentIntent = n.contentIntent ?: n.fullScreenIntent,
            actions = actions,
            shortText = short,
        )
    }

    private fun charging() {
        if (!prefs.getBoolean(Prefs.EV_CHARGING, true)) return
        // The level arrives a moment after the plug event on some phones.
        handler.postDelayed({
            val bm = context.getSystemService(BatteryManager::class.java)
            val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
            onFlash(chargeEvent(level))
        }, 250)
    }

    private fun appLabel(pkg: String): CharSequence = runCatching {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0))
    }.getOrDefault(pkg)

    /** The conversation/large icon when there is one, else the app's own icon. */
    private fun icon(sbn: StatusBarNotification): Bitmap? {
        val large: Icon? = sbn.notification.getLargeIcon()
        if (large != null) {
            runCatching { large.loadDrawable(context) }.getOrNull()?.let { return toBitmap(it) }
        }
        return iconCache.getOrPut(sbn.packageName) {
            runCatching { toBitmap(context.packageManager.getApplicationIcon(sbn.packageName)) }.getOrNull()
        }
    }

    private fun toBitmap(d: Drawable): Bitmap {
        if (d is BitmapDrawable && d.bitmap != null) return d.bitmap
        val size = (48 * context.resources.displayMetrics.density).toInt()
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        d.setBounds(0, 0, size, size)
        d.draw(c)
        return b
    }

    companion object {
        /** How long a live event that went away is held, in case its app is only re-posting it. */
        private const val LINGER_MS = 1500L

        /** "1:23" or "12:03:09" for a running clock. */
        fun clock(e: IslandEvent): String? {
            if (e.chronoBase == 0L) return null
            val now = System.currentTimeMillis()
            val ms = if (e.countDown) e.chronoBase - now else now - e.chronoBase
            val s = (ms.coerceAtLeast(0) / 1000).toInt()
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }
    }
}
