/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

/** Shared liquid glass look for the island, the pill and the flashlight card. */
object PanelStyle {
    /** Tint over the glass body where the see-through glass isn't drawn (black at 15%). */
    const val surface = 0x26000000
    /** How much the see-through glass body is darkened, for readable white text on top. */
    const val glassDim = 0.45f
    // GlassLayer's glass style (1 = its default, up to 2).
    var blur = 1f
    var refract = 1f
    var reflect = 1f
    var rim = 1f
    var shadow = 1f
    // The open island (music player and events): liquid glass on/off and its own strength.
    var islandGlass = true
    var islandRefract = 1f
    var islandBlur = 0.6f
    var islandDim = 0.45f
    var islandGlassCompact = false

    fun apply(p: android.content.SharedPreferences) {
        islandGlass = p.getBoolean(Prefs.ISLAND_GLASS, true)
        islandRefract = p.getInt(Prefs.ISLAND_REFRACT, 100) / 100f
        islandBlur = p.getInt(Prefs.ISLAND_BLUR, 60) / 100f
        islandDim = p.getInt(Prefs.ISLAND_DIM, 45) / 100f
        islandGlassCompact = p.getString(Prefs.ISLAND_GLASS_WHERE, Prefs.GLASS_OPEN) == Prefs.GLASS_ALWAYS
        CaptureHub.maxFps = (p.getString(Prefs.GLASS_FPS, "60")?.toIntOrNull() ?: 60).coerceIn(30, 120)
        blur = p.getInt(Prefs.GLASS_BLUR, 100) / 100f
        refract = p.getInt(Prefs.GLASS_REFRACT, 100) / 100f
        reflect = p.getInt(Prefs.GLASS_REFLECT, 100) / 100f
        rim = p.getInt(Prefs.GLASS_RIM, 100) / 100f
        shadow = p.getInt(Prefs.GLASS_SHADOW, 100) / 100f
    }
}
