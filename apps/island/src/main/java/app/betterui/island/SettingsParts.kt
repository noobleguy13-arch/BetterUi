/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

/**
 * Which running part of the service a setting belongs to, so a slider only refreshes what it
 * changes. A setting nobody listed here refreshes everything: a little work too much, never a
 * change that waits for the next touch (the companion and the Wi-Fi and data pictures did).
 */
enum class SettingsPart(private vararg val prefixes: String) {
    AOD("aod_", "super_"),
    SHAKE("shake_"),
    STANDBY("standby_"),
    PICTURES("battery_", "pic_"),
    COMPANION("buddy_"),
    CHARGE("charge_"),
    EVENTS("ev_"),
    /** Read by the island itself, which is refreshed on every change, or only when they are used. */
    NONE(
        "island_", "glass_", "art_", "show_", "record_", "auto_close", "punch_", "big_", "calibrating", "always_", "lens_", "pill_", "notch_",
        "action_", "flash_", "unlock_", "app_", "welcome_", "changelog_", "parallax_", "music_",
        // The trackpad runs in a service of its own and listens for these itself.
        "pad_",
    );

    companion object {
        private val ALL = entries.toSet() - NONE

        /** [key] is null when all settings were cleared. */
        fun of(key: String?): Set<SettingsPart> {
            if (key == null || key == Prefs.MASTER) return ALL
            val part = entries.firstOrNull { p -> p.prefixes.any { key.startsWith(it) } } ?: return ALL
            return if (part == NONE) emptySet() else setOf(part)
        }
    }
}
