/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.view.View
import androidx.annotation.StringRes
import java.io.File
import java.util.WeakHashMap

/**
 * How the BetterUI Core app itself looks: accent colour, background and its own liquid glass.
 * This only styles the app's screens; the island and panels have their own settings.
 *
 * The app's glass never needs screen capture: the app draws its own background, so the glass
 * cards refract that drawing directly (see [AppGlass]).
 */
object AppTheme {
    class Accent(val id: String, @param:StringRes private val label: Int, val color: Int) {
        val name get() = tr(label)
    }

    /** Muted, deliberate colours; each has a matching launcher icon. */
    val ACCENTS = listOf(
        Accent("blue", R.string.blue, 0xFF3E7BF6.toInt()),
        Accent("violet", R.string.violet, 0xFF7C5CE6.toInt()),
        Accent("teal", R.string.teal, 0xFF14A394.toInt()),
        Accent("amber", R.string.amber, 0xFFE0892B.toInt()),
        Accent("rose", R.string.rose, 0xFFD9466A.toInt()),
        Accent("graphite", R.string.graphite, 0xFF7D8590.toInt()),
    )

    /** The app's design language. */
    const val STYLE_GLASS = "glass"
    const val STYLE_ONEUI = "oneui"
    const val STYLE_MATERIAL = "material"
    const val STYLE_OWN = "own"
    val STYLES get() = listOf(
        STYLE_GLASS to tr(R.string.liquid_glass),
        STYLE_ONEUI to "One UI",
        STYLE_MATERIAL to "Material 3 Expressive",
        STYLE_OWN to "BetterUI",
    )

    const val BG_SMOKE = "smoke"
    const val BG_SILK = "silk"
    const val BG_NIGHT = "night"
    const val BG_BOKEH = "bokeh"
    const val BG_AURORA = "aurora"
    const val BG_BLACK = "black"
    const val BG_PICTURE = "picture"

    var accent = ACCENTS[0]
        private set
    var background = BG_SMOKE
        private set
    var style = STYLE_GLASS
        private set
    /** Liquid glass cards (the Liquid glass style). */
    val glass get() = style == STYLE_GLASS
    /** 0..1 */
    var refraction = 0.6f
        private set
    /** 0..1 */
    var frost = 0.4f
        private set

    /**
     * Smoke became the default on 2026-12-24. Phones that had picked an older background move to it
     * once; a picture of the user's own stays, and so does anything picked afterwards.
     */
    fun moveToSmoke(p: SharedPreferences) {
        if (p.getBoolean(Prefs.APP_BG_SMOKED, false)) return
        val e = p.edit().putBoolean(Prefs.APP_BG_SMOKED, true)
        if (p.getString(Prefs.APP_BG, null) != BG_PICTURE) e.remove(Prefs.APP_BG)
        e.apply()
    }

    fun load(p: SharedPreferences) {
        accent = ACCENTS.firstOrNull { it.id == p.getString(Prefs.APP_ACCENT, "blue") } ?: ACCENTS[0]
        background = p.getString(Prefs.APP_BG, BG_SMOKE) ?: BG_SMOKE
        style = p.getString(Prefs.APP_STYLE, STYLE_GLASS) ?: STYLE_GLASS
        refraction = p.getInt(Prefs.APP_REFRACT, 60) / 100f
        frost = p.getInt(Prefs.APP_FROST, 40) / 100f
        // The settings widgets read these.
        OneUi.BLUE = accent.color
        OneUi.SUMMARY = lighten(accent.color, 0.28f)
    }

    /** Corner radius of cards and rows, per style (dp). */
    val radius get() = when (style) {
        STYLE_MATERIAL -> 30f
        STYLE_OWN -> 18f
        else -> 26f
    }

    /** The background of a settings card in the current style. */
    fun card(density: Float): android.graphics.drawable.Drawable = when (style) {
        STYLE_ONEUI -> android.graphics.drawable.GradientDrawable().apply {
            setColor(OneUi.CARD)
            cornerRadius = radius * density
        }
        // Tonal surface tinted by the accent, big soft corners.
        STYLE_MATERIAL -> android.graphics.drawable.GradientDrawable().apply {
            setColor(mix(0xFF1D1B20.toInt(), accent.color, 0.12f))
            cornerRadius = radius * density
        }
        // Quiet near-black panel with a hairline edge.
        STYLE_OWN -> android.graphics.drawable.GradientDrawable().apply {
            setColor(0xF00E0E10.toInt())
            cornerRadius = radius * density
            setStroke((1 * density).toInt().coerceAtLeast(1), 0x24FFFFFF)
        }
        else -> GlassDrawable(radius * density, density)
    }

    fun mix(a: Int, b: Int, f: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt(),
    )

    fun lighten(c: Int, f: Float) = Color.rgb(
        (Color.red(c) + (255 - Color.red(c)) * f).toInt(),
        (Color.green(c) + (255 - Color.green(c)) * f).toInt(),
        (Color.blue(c) + (255 - Color.blue(c)) * f).toInt(),
    )

    fun withAlpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    // ---- background picture --------------------------------------------------------------------

    private fun pictureFile(context: Context) = File(context.filesDir, "app_background.jpg")

    fun hasPicture(context: Context) = pictureFile(context).exists()

    /** Copies the picked picture in, scaled to the screen, so it stays after the pick. */
    fun importPicture(context: Context, uri: Uri): Boolean = runCatching {
        val dm = context.resources.displayMetrics
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= dm.widthPixels && bounds.outHeight / (sample * 2) >= dm.heightPixels) sample *= 2
        val bmp = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return false
        SafeImport.write(pictureFile(context)) { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) } == SafeImport.Result.OK
    }.getOrDefault(false)

    fun loadPicture(context: Context): Bitmap? =
        runCatching { BitmapFactory.decodeFile(pictureFile(context).path) }.getOrNull()

    // ---- launcher icon ---------------------------------------------------------------------------

    /**
     * Switches the launcher icon to the one matching [id] by enabling its activity alias and
     * turning the others off. Launchers can take a few seconds to notice, and some (Samsung's
     * One UI Home among them) drop a home-screen shortcut of the old icon when it changes.
     */
    fun applyIcon(context: Context, id: String) {
        val pm = context.packageManager
        for (a in ACCENTS) {
            val cn = ComponentName(context, "app.betterui.island.Launcher" + a.id.replaceFirstChar { it.uppercase() })
            val want = if (a.id == id) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            if (runCatching { pm.getComponentEnabledSetting(cn) }.getOrNull() != want) {
                runCatching { pm.setComponentEnabledSetting(cn, want, PackageManager.DONT_KILL_APP) }
            }
        }
    }
}

/**
 * The app's own glass source: the background view renders a small copy of itself in screen
 * coordinates, and every glass card refracts the part behind it. No screen capture involved.
 */
object AppGlass {
    /** Quarter-size picture of the app background, laid out like the screen. */
    var frame: Bitmap? = null
        internal set
    private val views = WeakHashMap<View, IntArray>()
    private val loc = IntArray(2)

    fun register(v: View) {
        if (!views.containsKey(v)) views[v] = intArrayOf(Int.MIN_VALUE, Int.MIN_VALUE)
    }

    /** The background changed: glass redraws. */
    fun changed() {
        for (v in views.keys.toList()) v.invalidate()
    }

    /**
     * Called every frame by the backdrop: a card that moved on screen (scrolling, page slides,
     * cards rising in) has new background behind it, so it redraws right away instead of on the
     * next touch. Cards that stayed put cost nothing.
     */
    fun track() {
        for ((v, last) in views.entries.toList()) {
            if (!v.isAttachedToWindow) continue
            v.getLocationOnScreen(loc)
            if (loc[0] != last[0] || loc[1] != last[1]) {
                last[0] = loc[0]
                last[1] = loc[1]
                v.invalidate()
            }
        }
    }
}
