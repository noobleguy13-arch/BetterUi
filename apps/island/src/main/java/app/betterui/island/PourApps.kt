/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo

/**
 * Which apps may go into the island when they are left ([AppPour]). The user's choice comes first;
 * the rest go by what the app says it is: players, clocks, phones and maps may; browsers and apps
 * for video, photos, games, news and social media, which play sound all the time, may not.
 */
object PourApps {
    fun may(context: Context, prefs: SharedPreferences, pkg: String): Boolean = choice(prefs, pkg) ?: usual(context, pkg)

    /** [kind] of what it has in the island; null is music. A download alone doesn't take its app along. */
    fun mayWith(context: Context, prefs: SharedPreferences, pkg: String, kind: IslandEvent.Kind?): Boolean =
        choice(prefs, pkg) ?: (kind != IslandEvent.Kind.PROGRESS && usual(context, pkg))

    /** What the user picked, or null. */
    private fun choice(prefs: SharedPreferences, pkg: String): Boolean? = when (pkg) {
        in prefs.getStringSet(Prefs.ISLAND_POUR_YES, null).orEmpty() -> true
        in prefs.getStringSet(Prefs.ISLAND_POUR_NO, null).orEmpty() -> false
        else -> null
    }

    fun choose(prefs: SharedPreferences, pkg: String, on: Boolean) {
        val yes = prefs.getStringSet(Prefs.ISLAND_POUR_YES, null).orEmpty()
        val no = prefs.getStringSet(Prefs.ISLAND_POUR_NO, null).orEmpty()
        prefs.edit()
            .putStringSet(Prefs.ISLAND_POUR_YES, if (on) yes + pkg else yes - pkg)
            .putStringSet(Prefs.ISLAND_POUR_NO, if (on) no - pkg else no + pkg)
            .apply()
    }

    fun reset(prefs: SharedPreferences) = prefs.edit().remove(Prefs.ISLAND_POUR_YES).remove(Prefs.ISLAND_POUR_NO).apply()

    /** Asked on every change in the island and from the settings' own thread, so it is remembered. */
    private val known = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    private fun usual(context: Context, pkg: String): Boolean = known.getOrPut(pkg) {
        val pm = context.packageManager
        val category = runCatching { pm.getApplicationInfo(pkg, 0).category }.getOrDefault(ApplicationInfo.CATEGORY_UNDEFINED)
        category !in LOUD && runCatching {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER).setPackage(pkg), 0).isEmpty()
        }.getOrDefault(true)
    }

    private val LOUD = setOf(
        ApplicationInfo.CATEGORY_VIDEO, ApplicationInfo.CATEGORY_IMAGE, ApplicationInfo.CATEGORY_GAME,
        ApplicationInfo.CATEGORY_NEWS, ApplicationInfo.CATEGORY_SOCIAL,
    )
}
