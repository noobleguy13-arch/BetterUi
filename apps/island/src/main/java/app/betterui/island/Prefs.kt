/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    const val ISLAND_ENABLED = "island_enabled"
    const val PANEL_ENABLED = "panel_enabled"
    /** Punch size calibration, percent of the cutout's reported size. */
    const val PUNCH_SCALE = "punch_scale"
    /** Vertical nudge in px, for cutouts that report a slightly offset box. */
    const val PUNCH_OFFSET_Y = "punch_offset_y"
    const val PANEL_TRIGGER_WIDTH = "panel_trigger_width"
    const val WIDE_TILE_PREFIX = "wide_"

    fun get(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences("island", Context.MODE_PRIVATE)
}
