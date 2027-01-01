/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.pow

/** Every setting of the app, with its default. The settings screen edits these live. */
object Prefs {
    // Island.
    const val ISLAND_ENABLED = "island_enabled"
    /** [STYLE_PUNCH] (camera punches), [STYLE_PILL] (a pill) or [STYLE_NOTCH] (a notch at the top edge). */
    const val ISLAND_STYLE = "island_style"
    const val STYLE_PUNCH = "punch"
    const val STYLE_PILL = "pill"
    const val STYLE_NOTCH = "notch"
    const val ISLAND_SPEED = "island_speed"
    const val ISLAND_BOUNCE = "island_bounce"
    /** Pill style: a second live thing breaks off as a bubble; neck stretch (0-100) and gap (dp). */
    const val ISLAND_SPLIT = "island_split"
    const val ISLAND_SPLIT_STRETCH = "island_split_stretch"
    const val ISLAND_SPLIT_GAP = "island_split_gap"
    /** 0 splits plainly; up to 100 the pill winds up, recoils, flicks a droplet and gulps. */
    /** The dots' width as a percentage of the pill's height, and whether everything gets one. */
    const val ISLAND_DOT_SIZE = "island_dot_height"
    const val ISLAND_DOT_ALL = "island_dot_all"
    const val ISLAND_SPLIT_PLAY = "island_split_play"
    /** Pill style: leaving an app that is in the island pours it into the pill; apps seen to do so. */
    const val ISLAND_POUR = "island_pour"
    const val ISLAND_POUR_APPS = "island_pour_apps"
    /** Apps the user let in or kept out; for the rest see [PourApps]. */
    const val ISLAND_POUR_YES = "island_pour_yes"
    const val ISLAND_POUR_NO = "island_pour_no"
    const val ISLAND_COLOR = "island_color"
    const val ISLAND_ACCENT = "island_accent"
    const val ISLAND_ACCENT_AUTO = "island_accent_auto"
    /** The player, meters and progress take the cover's colours. */
    const val ART_THEME = "art_theme"
    const val SHOW_ART = "show_art"
    const val RECORD_SIZE = "record_size"
    const val AUTO_CLOSE = "auto_close"
    const val ISLAND_GLASS = "island_glass"
    const val ISLAND_REFRACTION = "island_refraction"
    /** Pill glass: [GLASS_SMOKED] (no permissions) or [GLASS_CAPTURE] (see-through, uses screen capture). */
    const val ISLAND_GLASS_MODE = "island_glass_mode"
    /** Full-screen AOD image (beta). */
    const val AOD_ENABLED = "aod_enabled"
    const val AOD_OPACITY = "aod_opacity"
    const val AOD_SIZE = "aod_size"
    /** AOD picture brightness: three levels (the old slider's 10%, 25% and 40%). */
    const val AOD_LEVEL = "aod_level"
    const val AOD_LOW = "low"
    const val AOD_MID = "mid"
    const val AOD_HIGH = "high"
    /** Picks Low, Medium or High from the room's light as AOD comes on. */
    const val AOD_AUTO = "auto"
    /** The level the light sensor last picked, for [AOD_AUTO]. */
    @Volatile var autoAlpha = 0.25f
    fun aodAlpha(p: android.content.SharedPreferences) = when (p.getString(AOD_LEVEL, AOD_MID)) {
        AOD_LOW -> 0.10f
        AOD_HIGH -> 0.40f
        AOD_AUTO -> autoAlpha
        else -> 0.25f
    }

    /** Room light (lux) to an AOD picture level: night, dim room, indoor light, bright. */
    fun alphaForLux(lux: Float) = when {
        lux < 3f -> 0.10f
        lux < 40f -> 0.18f
        lux < 250f -> 0.28f
        else -> 0.40f
    }
    /** Super wallpaper: where the lock act ends (% of the video), and the imported video's version. */
    const val SUPER_SPLIT = "super_split"
    const val SUPER_VERSION = "super_version"
    const val SUPER_LOOP = "super_loop"
    /** Where the AOD part of the super wallpaper ends (% of the video). */
    const val SUPER_AOD = "super_aod"
    /** Fade between the lock screen and AOD, in ms. */
    const val AOD_FADE = "aod_fade"
    /** Effect drawn over the stock unlock animation. */
    const val UNLOCK_EFFECT = "unlock_effect"
    const val UNLOCK_NONE = "none"
    const val UNLOCK_FADE = "fade"
    const val UNLOCK_IRIS = "iris"
    const val UNLOCK_CURTAIN = "curtain"
    const val UNLOCK_GLOW = "glow"
    /** A glass vortex that opens from the fingerprint sensor (BetterUi's take on the reference video). */
    const val UNLOCK_FINGERPRINT = "fingerprint"
    /** Fingerprint sensor height, % of the screen from the top. */
    const val UNLOCK_SENSOR_Y = "unlock_sensor_y"
    /** Opt-in: a small touch window over the sensor starts the vortex bubble as the finger lands. */
    const val UNLOCK_TOUCH_BUBBLE = "unlock_touch_bubble"
    /** Unlock animation speed, % of normal (50 = half speed, 200 = twice as fast). */
    const val UNLOCK_SPEED = "unlock_speed"
    /** Strength of the vortex warp and glass refraction, % of normal (25-200). */
    const val UNLOCK_INTENSITY = "unlock_intensity"
    /** How far the vortex twists the picture, % of normal (0-300). */
    const val UNLOCK_TWIST = "unlock_twist"
    /** Per-effect duration in ms: this prefix + the effect key. */
    const val UNLOCK_DURATION_PREFIX = "unlock_duration_"
    /** Easing of the unlock effect's timeline (UnlockCurve), and the custom curve's points (0-100). */
    const val UNLOCK_CURVE = "unlock_curve"
    const val UNLOCK_CURVE_X1 = "unlock_curve_x1"
    const val UNLOCK_CURVE_Y1 = "unlock_curve_y1"
    const val UNLOCK_CURVE_X2 = "unlock_curve_x2"
    const val UNLOCK_CURVE_Y2 = "unlock_curve_y2"
    /** Vortex fine tuning, % of normal: rim light, halo, swirl streaks, colour fringe, glass band width, bubble size. */
    const val UNLOCK_RIM = "unlock_rim"
    const val UNLOCK_HALO = "unlock_halo"
    const val UNLOCK_SWIRL = "unlock_swirl"
    const val UNLOCK_FRINGE = "unlock_fringe"
    const val UNLOCK_BAND = "unlock_band"
    const val UNLOCK_SIZE = "unlock_size"
    /** Changes whenever the vortex wallpaper picture is picked or removed; 0 = none. */
    const val UNLOCK_BG_VERSION = "unlock_bg_version"
    /** AOD media: a picture or a video. */
    const val AOD_KIND = "aod_kind"
    const val AOD_KIND_IMAGE = "image"
    const val AOD_KIND_VIDEO = "video"
    /** AOD plays the super wallpaper's opening, which then carries on into lock and home. */
    const val AOD_KIND_SUPER = "super"
    /** The user chose AOD media themselves; don't switch AOD to the super wallpaper on our own. */
    const val AOD_USER_PICKED = "aod_user_picked"
    /** The burn-in and beta warnings were accepted for the current "on". */
    const val AOD_ACK = "aod_ack"
    /** Pixel shift (burn-in care), on by default. */
    const val AOD_SHIFT = "aod_shift"
    /** Take the picture off AOD after [AOD_TIMEOUT] minutes; off keeps it until wake. */
    const val AOD_TIMEOUT_ON = "aod_timeout_on"
    const val AOD_TIMEOUT = "aod_timeout"
    const val AOD_IMAGE_VERSION = "aod_image_version"
    const val GLASS_SMOKED = "smoked"
    const val GLASS_CAPTURE = "capture"

    // The camera punch.
    /** Punch size calibration, percent of the cutout's reported size. */
    const val PUNCH_SCALE = "punch_scale"
    /** The cutout's shape: found from its outline, or said by the user. */
    const val PUNCH_SHAPE = "punch_shape"
    const val SHAPE_AUTO = "auto"
    const val SHAPE_ROUND = "round"
    const val SHAPE_U = "u"
    /** Vertical nudge in px, for cutouts that report a slightly offset box. */
    const val PUNCH_OFFSET_Y = "punch_offset_y"
    /** The same sideways. */
    const val PUNCH_OFFSET_X = "punch_offset_x"
    /** The camera sits at the top left or top right, so the island grows into the screen from there. */
    const val PUNCH_CORNER = "punch_corner"
    const val PUNCH_CORNER_SIDE = "punch_corner_side"
    const val CORNER_AUTO = "auto"
    const val CORNER_LEFT = "left"
    const val CORNER_RIGHT = "right"
    /** Extra black ring drawn around the real punch so it looks bigger, in dp (0 = off). */
    const val BIG_PUNCH = "big_punch"
    /** True while the Camera punch settings page is open: the punch is drawn with a bright guide. */
    const val CALIBRATING = "calibrating"

    // Quick actions on the punch.
    const val ACTION_TAP = "action_tap"
    const val ACTION_DOUBLE_TAP = "action_double_tap"
    const val ACTION_LONG_PRESS = "action_long_press"
    const val ACTION_SWIPE_DOWN = "action_swipe_down"
    /** The app for [Actions.APP], per gesture: key + "_pkg". */
    const val ACTION_APP_SUFFIX = "_pkg"

    // Live events.
    const val EV_MUSIC = "ev_music"
    const val EV_NOTIFICATIONS = "ev_notifications"
    const val EV_CALLS = "ev_calls"
    const val EV_TIMERS = "ev_timers"
    const val EV_NAVIGATION = "ev_navigation"
    const val EV_CHARGING = "ev_charging"
    const val EV_FLASHLIGHT = "ev_flashlight"
    const val EV_PROGRESS = "ev_progress"
    const val EV_VOLUME = "ev_volume"
    /** System events: each id in [SystemEvents.ALL] is a switch under this prefix (default on). */
    const val EV_SYS_PREFIX = "ev_sys_"
    /** Torch fades through its strength steps when it turns on and off. */
    const val FLASH_FADE = "flash_fade"
    /** Time per strength step while fading (ms). */
    const val FLASH_FADE_MS = "flash_fade_ms"
    /** Two quick chops switch the torch; how light a shake counts (0-100); also with the screen off. */
    /** Two chops. The name dates from when they could only switch the torch. */
    // Music in the vibration motor (MusicHaptics).
    const val MUSIC_MODE = "music_mode"
    const val MUSIC_TUNE = "tune"
    const val MUSIC_SONG = "song"
    const val MUSIC_MELODY = "music_melody"
    const val MUSIC_RHYTHM = "music_rhythm"
    const val MUSIC_VOLUME = "music_volume"
    const val MUSIC_DELAY = "music_delay"
    const val MUSIC_STRENGTH = "music_strength"
    const val MUSIC_HOLD = "music_hold"

    const val SHAKE_TORCH = "shake_torch"
    const val SHAKE_CHOP_ACTION = "shake_chop_action"
    const val SHAKE_FLICK = "shake_flick"
    const val SHAKE_BUZZ = "shake_buzz"
    const val SHAKE_FLICK_ACTION = "shake_flick_action"
    /** The one sensitivity both moves used to share; the start value for their own. */
    const val SHAKE_SENSITIVITY = "shake_sensitivity"
    const val SHAKE_CHOP_SENSITIVITY = "shake_chop_sensitivity"
    const val SHAKE_FLICK_SENSITIVITY = "shake_flick_sensitivity"
    /** Added to an action's key: doing it again leaves the app it opened, and how. */
    const val AGAIN_SUFFIX = "_again"
    const val AGAIN_HOW_SUFFIX = "_again_how"
    const val AGAIN_CLOSE = "close"
    const val AGAIN_BACK = "back"
    const val SHAKE_SCREEN_OFF = "shake_screen_off"
    // Pictures over the status bar icons: their settings are named by StatusSlot. These are the values.
    /** The side of the screen a picture empties from. */
    const val BATTERY_FROM_TOP = "top"
    const val BATTERY_FROM_BOTTOM = "bottom"
    const val BATTERY_FROM_LEFT = "left"
    const val BATTERY_FROM_RIGHT = "right"
    const val BATTERY_BACK_NONE = "none"
    const val BATTERY_BACK_BLACK = "black"
    const val BATTERY_BACK_WHITE = "white"
    /** The animation when the charger goes in: a built-in style or the user's video, its colour, the level on it. */
    const val CHARGE_ON = "charge_on"
    const val CHARGE_STYLE = "charge_style"
    const val CHARGE_LIQUID = "liquid"
    const val CHARGE_ENERGY = "energy"
    const val CHARGE_HEAVEN = "heaven"
    const val CHARGE_EDGE = "edge"
    const val CHARGE_VIDEO = "video"
    const val CHARGE_COLOR = "charge_color"
    const val CHARGE_HEAVEN_COLOR = "charge_heaven_color"
    const val CHARGE_PERCENT = "charge_percent"
    /** Parallax wallpaper: which picture (changes with each pick), strength 0-100, the other way round. */
    const val PARALLAX_VERSION = "parallax_version"
    const val PARALLAX_STRENGTH = "parallax_strength"
    const val PARALLAX_FLIP = "parallax_flip"
    /** Shadow and blur, 0-100, and whether swiping between home pages moves it. */
    const val PARALLAX_SHADOW = "parallax_shadow"
    const val PARALLAX_BLUR = "parallax_blur"
    const val PARALLAX_PAGES = "parallax_pages"
    /** 4D: the picture drifts by itself, and something floats through it ([PARALLAX_DUST] and so on). */
    const val PARALLAX_LIFE = "parallax_life"
    const val PARALLAX_MOTES = "parallax_motes"
    const val PARALLAX_DUST = "dust"
    const val PARALLAX_SNOW = "snow"
    const val PARALLAX_SPARKS = "sparks"
    const val PARALLAX_NOTHING = "nothing"
    /** The little companion: who, size and middle (dp from the top left), tilt, colour. */
    const val BUDDY_ON = "buddy_on"
    const val BUDDY_WHO = "buddy_who"
    const val BUDDY_VERSION = "buddy_version"
    const val BUDDY_SIZE = "buddy_size"
    const val BUDDY_X = "buddy_x"
    const val BUDDY_Y = "buddy_y"
    const val BUDDY_TURN = "buddy_turn"
    const val BUDDY_COLOR = "buddy_color"
    const val BUDDY_MOVES = "buddy_moves"
    /** The one-handed trackpad (see [Trackpad]): size in dp, the edge it is called from, where it was left. */
    const val PAD_ON = "pad_on"
    const val PAD_WIDTH = "pad_width"
    const val PAD_HEIGHT = "pad_height"
    const val PAD_SPEED = "pad_speed"
    const val PAD_SIDE = "pad_side"
    const val PAD_ZONE = "pad_zone"
    const val PAD_INSET = "pad_inset"
    const val PAD_Y = "pad_y"
    /** The standby screen: when it shows, what sits beside the clock, brightness %, minutes on battery. */
    const val STANDBY_ON = "standby_on"
    const val STANDBY_WHEN = "standby_when"
    const val STANDBY_CHARGING = "charging"
    const val STANDBY_TILT = "tilt"
    const val STANDBY_BOTH = "both"
    /** Standing the phone on its side is enough, on the charger or off it. */
    const val STANDBY_WHEN_DEFAULT = STANDBY_TILT
    const val STANDBY_SIDE = "standby_side"
    const val STANDBY_CALENDAR = "calendar"
    const val STANDBY_WIDGET = "widget"
    const val STANDBY_NOTHING = "nothing"
    const val STANDBY_WIDGET_ID = "standby_widget_id"
    const val STANDBY_FONT = "standby_font"
    const val STANDBY_WEIGHT = "standby_weight"
    const val STANDBY_CLOCK_SIZE = "standby_clock_size"
    const val STANDBY_CLOCK_COLOR = "standby_clock_color"
    const val STANDBY_CLOCK_X = "standby_clock_x"
    const val STANDBY_CLOCK_Y = "standby_clock_y"
    const val STANDBY_TEXT_SIZE = "standby_text_size"
    const val STANDBY_TEXT_COLOR = "standby_text_color"
    const val STANDBY_DATE = "standby_date"
    const val STANDBY_BATTERY = "standby_battery"
    const val STANDBY_ALARM = "standby_alarm"
    const val STANDBY_NOTE = "standby_note"
    const val STANDBY_MONTH_SIZE = "standby_month_size"
    const val STANDBY_MONTH_COLOR = "standby_month_color"
    const val STANDBY_TODAY_COLOR = "standby_today_color"
    const val STANDBY_SIDE_X = "standby_side_x"
    const val STANDBY_SIDE_Y = "standby_side_y"
    const val STANDBY_SWAP = "standby_swap"
    /** Pixel shift (burn-in care), on by default, and how far it goes at most (dp). */
    const val STANDBY_SHIFT = "standby_shift"
    const val STANDBY_SHIFT_RANGE = "standby_shift_range"
    const val STANDBY_BATTERY_MIN = "standby_battery_min"
    /** The open island's fluid glass ([ISLAND_GLASS]): its blur, refraction, darkness. */
    const val ISLAND_BLUR = "island_blur"
    const val ISLAND_REFRACT = "island_refract"
    const val ISLAND_DIM = "island_dim"
    /** Where the pill is glass: only open ([GLASS_OPEN]) or also the small pill's sides ([GLASS_ALWAYS]). */
    const val ISLAND_GLASS_WHERE = "island_glass_where"
    /** How often the live glass refreshes from the screen capture: "60", "90" or "120" fps. */
    const val GLASS_FPS = "glass_fps"
    const val GLASS_OPEN = "open"
    const val GLASS_ALWAYS = "always"
    const val EV_DURATION = "ev_duration"

    // GlassLayer's glass style, each 0..200% (100 = GlassLayer's default).
    const val GLASS_BLUR = "glass_style_blur"
    const val GLASS_REFRACT = "glass_style_refraction"
    const val GLASS_REFLECT = "glass_style_reflection"
    const val GLASS_RIM = "glass_style_rim"
    const val GLASS_SHADOW = "glass_style_shadow"

    /**
     * Master switch: off turns every BetterUI Core feature off at once; on brings back each one
     * exactly as the user had it (their own settings are never touched).
     */
    const val MASTER = "master_on"
    /** Show all three punches all the time; idle, they look like a triple camera. */
    const val ALWAYS_PUNCHES = "always_punches"
    /** Draw the middle (real) camera bigger than the side ones, always. */
    const val BIG_MAIN = "big_main_camera"
    /** Idle side punches drawn as camera lenses (off = plain black), their style, and the coating tint 0-100. */
    const val LENS_ON = "lens_on"
    const val LENS_STYLE = "lens_style"
    const val LENS_MAIN = "main"
    const val LENS_TELE = "tele"
    const val LENS_SENSOR = "sensor"
    const val LENS_TINT = "lens_tint"
    /** Lens size inside the punch, % (50-100), and the coating colour. */
    const val LENS_SIZE = "lens_size"
    const val LENS_COLOR = "lens_color"
    /** Set once the first-start welcome has been finished. */
    const val WELCOME_DONE = "welcome_done"
    /** The newest [Changelog] entry this user has been shown. */
    const val CHANGELOG_SEEN = "changelog_seen"
    // Pill style: always-on pill, its size and position.
    const val PILL_ALWAYS = "pill_always"
    const val PILL_WIDTH = "pill_width"
    const val PILL_HEIGHT = "pill_height"
    const val PILL_X = "pill_x"
    const val PILL_Y = "pill_y"
    // Notch style: always there, its size (dp), how round its corners are (%), and sideways tablets.
    const val NOTCH_ALWAYS = "notch_always"
    const val NOTCH_WIDTH = "notch_width"
    const val NOTCH_WIDTH_DEFAULT = 180
    const val NOTCH_HEIGHT = "notch_height"
    const val NOTCH_HEIGHT_DEFAULT = 32
    const val NOTCH_ROUND = "notch_round"
    const val NOTCH_LANDSCAPE = "notch_landscape"
    // The app's own look (Customize).
    /** The language picked in the app; only used before Android 13, see [Lang]. */
    const val APP_LANGUAGE = "app_language"
    const val APP_ACCENT = "app_accent"
    /** The accent comes from the wallpaper instead (the picked one is kept for later). */
    const val APP_ACCENT_AUTO = "app_accent_auto"
    const val APP_BG = "app_bg"
    /** The one-time move to the Smoke background has happened. */
    const val APP_BG_SMOKED = "app_bg_smoked"
    const val APP_GLASS = "app_glass"
    const val APP_STYLE = "app_style"
    const val APP_REFRACT = "app_refract"
    const val APP_FROST = "app_frost"
    const val APP_ICON_MATCH = "app_icon_match"
    fun notch(p: SharedPreferences) = p.getString(ISLAND_STYLE, STYLE_PUNCH) == STYLE_NOTCH
    /** Everything lives in one body, the pill or the notch, instead of in the camera punches. */
    fun oneBody(p: SharedPreferences) = notch(p) || p.getString(ISLAND_STYLE, STYLE_PUNCH) == STYLE_PILL
    fun master(p: SharedPreferences) = p.getBoolean(MASTER, true)

    fun get(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences("island", Context.MODE_PRIVATE)

    /** 0..100 slider to a time multiplier: 0.5x at 0, 1x at 50, 2x at 100. */
    fun speed(p: SharedPreferences, key: String): Float =
        2f.pow((p.getInt(key, 50).coerceIn(0, 100) - 50) / 50f)

    /**
     * Scales a spring's damping ratio by a 0..100 bounciness slider: 50 keeps the tuned value,
     * 100 makes it about twice as wobbly, 0 settles without overshoot.
     */
    fun damping(p: SharedPreferences, key: String, base: Float): Float {
        val b = p.getInt(key, 50).coerceIn(0, 100) / 100f
        val f = if (b < 0.5f) 1f + (0.5f - b) * 2f * (1f / base - 1f) else 1f - (b - 0.5f) * 1.1f
        return (base * f).coerceIn(0.12f, 1f)
    }

    fun on(p: SharedPreferences, key: String) = p.getBoolean(key, true)
}
