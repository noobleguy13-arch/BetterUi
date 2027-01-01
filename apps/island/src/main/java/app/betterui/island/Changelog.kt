/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import androidx.annotation.StringRes

/**
 * What's new. After an update the newest [Update] opens once, by itself; the older ones are behind
 * "Earlier updates". Each lists only what that update brought, never what an older one did.
 *
 * For every build people get, add an update on top (its id is the versionCode) and mirror it in
 * CHANGELOG.md. A [Note] needs a title, a text, a small moving picture
 * that no other note has (NoteShots.kt) and the page it is about.
 */
object Changelog {
    enum class Kind(@param:StringRes val label: Int) { NEW(R.string.new_label), BETTER(R.string.better), FIXED(R.string.fixed) }

    /** Where a note leads. SetupActivity knows how to open each. */
    enum class Dest(@param:StringRes val title: Int) {
        HOME(R.string.home_page), EARLIER(R.string.earlier_updates), LOG(R.string.diagnostic_log),
        ISLAND(R.string.island), LOOK(R.string.look), MOTION(R.string.motion), PUNCH(R.string.camera_punch), EVENTS(R.string.live_events),
        POUR(R.string.apps_into_the_island), POUR_APPS(R.string.which_apps), DOTS(R.string.dots),
        PARALLAX(R.string.parallax_wallpaper), CHARGE(R.string.charge_animation), AOD(R.string.aod_title),
        STANDBY(R.string.standby), STATUS(R.string.status_icons), BUDDY(R.string.companion),
        TORCH(R.string.torch), SHAKE(R.string.shake_actions), MUSIC(R.string.mh_title), TRACKPAD(R.string.trackpad), CUSTOMIZE(R.string.customize_app), CREDITS(R.string.credits), PRIVACY(R.string.privacy_policy),
    }

    class Note(val kind: Kind, @param:StringRes val title: Int, @param:StringRes val text: Int, val shot: Shot, val dest: Dest)

    class Update(val id: Int, private val name: Int?, val notes: List<Note>) {
        val title get() = if (name != null) tr(name) else tr(R.string.test_build, id)
    }

    private fun new(title: Int, text: Int, shot: Shot, dest: Dest) = Note(Kind.NEW, title, text, shot, dest)
    private fun better(title: Int, text: Int, shot: Shot, dest: Dest) = Note(Kind.BETTER, title, text, shot, dest)
    private fun fixed(title: Int, text: Int, shot: Shot, dest: Dest) = Note(Kind.FIXED, title, text, shot, dest)

    /** Newest first. Numbers that are missing were builds with nothing left to tell. */
    val ALL = listOf(
        Update(
            44, null,
            listOf(
                new(R.string.t_u_shape, R.string.cl_u_shape, Shot.U_SHAPE, Dest.PUNCH),
                new(R.string.t_auto_colour, R.string.cl_auto_colour, Shot.AUTO_COLOUR, Dest.CUSTOMIZE),
                better(R.string.t_deeper, R.string.cl_deeper, Shot.DEEPER, Dest.PARALLAX),
                better(R.string.t_icon, R.string.cl_icon, Shot.ICON, Dest.CUSTOMIZE),
                new(R.string.t_privacy, R.string.cl_privacy, Shot.PRIVACY, Dest.PRIVACY),
                better(R.string.t_names, R.string.cl_names, Shot.NAMES, Dest.CUSTOMIZE),
            ),
        ),
        Update(43, null, listOf(new(R.string.t_heaven, R.string.cl_heaven, Shot.HEAVEN, Dest.CHARGE))),
        Update(41, null, listOf(better(R.string.t_thumbs, R.string.cl_thumbs, Shot.THUMBS, Dest.EARLIER))),
        Update(38, null, listOf(fixed(R.string.t_smears, R.string.cl_parallax_smears, Shot.SMEARS, Dest.PARALLAX))),
        Update(36, null, listOf(fixed(R.string.t_torch_card, R.string.cl_torch_card, Shot.TORCH_CARD, Dest.TORCH))),
        Update(35, null, listOf(fixed(R.string.t_flow_back, R.string.cl_flow_back, Shot.FLOW_BACK, Dest.POUR))),
        Update(
            34, null,
            listOf(
                new(R.string.t_music_strength, R.string.cl_music_strength, Shot.MUSIC_STRENGTH, Dest.MUSIC),
                better(R.string.t_music_player, R.string.cl_music_player, Shot.MUSIC_PLAYER, Dest.MUSIC),
                fixed(R.string.t_music_volume, R.string.cl_music_volume, Shot.MUSIC_VOLUME, Dest.MUSIC),
            ),
        ),
        Update(33, null, listOf(better(R.string.t_areas, R.string.cl_areas, Shot.AREAS, Dest.HOME))),
        Update(32, null, listOf(new(R.string.t_music, R.string.cl_music, Shot.MUSIC, Dest.MUSIC))),
        Update(31, null, listOf(new(R.string.t_notch, R.string.cl_notch, Shot.NOTCH, Dest.ISLAND))),
        Update(
            30, R.string.v1_2_0_beta,
            listOf(
                new(R.string.t_trackpad, R.string.cl_trackpad, Shot.TRACKPAD, Dest.TRACKPAD),
                new(R.string.t_groups, R.string.cl_sorted, Shot.GROUPS, Dest.HOME),
                new(R.string.t_notes, R.string.cl_notes, Shot.NOTES, Dest.EARLIER),
                new(R.string.t_shots, R.string.cl_shots, Shot.PICTURES, Dest.EVENTS),
                better(R.string.t_own_pages, R.string.cl_own_pages, Shot.OWN_PAGES, Dest.DOTS),
                better(R.string.t_place, R.string.cl_place, Shot.PLACE, Dest.HOME),
                better(R.string.t_log, R.string.cl_log, Shot.LOG, Dest.LOG),
            ),
        ),
        Update(28, null, listOf(new(R.string.t_objects, R.string.cl_parallax_objects, Shot.OBJECTS, Dest.PARALLAX))),
        Update(27, null, listOf(fixed(R.string.t_edges, R.string.cl_parallax_edges, Shot.EDGES, Dest.PARALLAX))),
        Update(
            26, null,
            listOf(
                new(R.string.t_4d, R.string.cl_parallax_4d, Shot.FOUR_D, Dest.PARALLAX),
                fixed(R.string.t_buttons, R.string.cl_view_button, Shot.NOTICE, Dest.EVENTS),
                fixed(R.string.t_hang_up, R.string.cl_hang_up, Shot.CALL, Dest.EVENTS),
            ),
        ),
        Update(25, null, listOf(new(R.string.t_pour_apps, R.string.cl_pour_apps, Shot.POUR_APPS, Dest.POUR_APPS))),
        Update(
            24, null,
            listOf(
                new(R.string.t_parallax, R.string.cl_parallax, Shot.PARALLAX, Dest.PARALLAX),
                new(R.string.t_charge, R.string.cl_charge, Shot.CHARGE, Dest.CHARGE),
                fixed(R.string.t_pour_picture, R.string.cl_pour_picture, Shot.POUR_PICTURE, Dest.POUR),
            ),
        ),
        Update(
            19, null,
            listOf(
                new(R.string.t_corner, R.string.cl_1110_corner, Shot.CORNER, Dest.PUNCH),
                new(R.string.t_line_up, R.string.cl_1110_line, Shot.LINE_UP, Dest.PUNCH),
            ),
        ),
        Update(
            17, null,
            listOf(
                better(R.string.t_flow, R.string.cl_1100_flow, Shot.FLOW, Dest.POUR),
                better(R.string.t_light, R.string.cl_1100_light, Shot.LIGHT, Dest.POUR),
            ),
        ),
        Update(
            16, null,
            listOf(
                better(R.string.t_wave, R.string.cl_190_wave, Shot.WAVE, Dest.DOTS),
                better(R.string.t_punches, R.string.cl_190_punch, Shot.PUNCHES, Dest.PUNCH),
                fixed(R.string.t_sharp, R.string.cl_190_sharp, Shot.SHARP, Dest.POUR),
                fixed(R.string.t_steady, R.string.cl_190_steady, Shot.RELIABLE, Dest.POUR),
            ),
        ),
        Update(
            12, null,
            listOf(
                better(R.string.t_motion, R.string.cl_150_motion, Shot.CARDS, Dest.MOTION),
                better(R.string.t_dots_row, R.string.cl_150_dots, Shot.DOT_ROW, Dest.DOTS),
                better(R.string.t_full_speed, R.string.cl_150_speed, Shot.FULL_SPEED, Dest.MOTION),
            ),
        ),
        Update(10, null, listOf(fixed(R.string.t_steady_pour, R.string.cl_141_pour, Shot.STEADY, Dest.POUR))),
        Update(
            9, null,
            listOf(
                new(R.string.t_event_dots, R.string.every_event_gets_its_own_small, Shot.DOTS, Dest.DOTS),
                new(R.string.t_toggle_dots, R.string.toggles_like_wi_fi_or_bluetooth, Shot.TOGGLES, Dest.DOTS),
                new(R.string.t_dot_size, R.string.dot_size_and_a_switch_for, Shot.DOT_SIZE, Dest.DOTS),
            ),
        ),
        Update(
            8, null,
            listOf(
                new(R.string.apps_into_the_island, R.string.apps_go_into_the_island_leave, Shot.POUR, Dest.POUR),
                new(R.string.t_character, R.string.the_split_has_character_the_pill, Shot.CHARACTER, Dest.DOTS),
                new(R.string.t_stretch, R.string.stretch_and_gap_for_the_split, Shot.STRETCH, Dest.DOTS),
            ),
        ),
        Update(
            7, null,
            listOf(
                new(R.string.t_split, R.string.the_pill_splits_like_liquid_with, Shot.SPLIT, Dest.DOTS),
                better(R.string.t_two, R.string.the_pill_can_hold_two_live, Shot.TWO, Dest.EVENTS),
            ),
        ),
        Update(
            6, R.string.december_2026,
            listOf(
                new(R.string.shake_actions, R.string.shake_actions_chop_twice_or_flick, Shot.SHAKE, Dest.SHAKE),
                new(R.string.t_shake_leave, R.string.shake_actions_can_leave_the_app, Shot.SHAKE_LEAVE, Dest.SHAKE),
                new(R.string.t_torch_button, R.string.torch_button_use_betteruis_own_torch, Shot.TORCH_TILE, Dest.TORCH),
                new(R.string.status_icons, R.string.status_icons_put_pictures_of_yours, Shot.STATUS_PLACE, Dest.STATUS),
                new(R.string.companion, R.string.companion_a_little_blob_cat_ghost, Shot.BUDDY, Dest.BUDDY),
                new(R.string.standby, R.string.standby_a_dim_clock_with_a, Shot.STANDBY, Dest.STANDBY),
                new(R.string.album_art_colours, R.string.the_player_takes_the_colours_of, Shot.ALBUM, Dest.LOOK),
                better(R.string.t_island_motion, R.string.new_motion_for_the_island_it, Shot.FLICK, Dest.MOTION),
                better(R.string.t_melt, R.string.opening_the_pill_melts_the_small, Shot.MELT, Dest.MOTION),
                better(R.string.t_cover_flies, R.string.the_cover_and_the_meter_fly, Shot.PLAYER, Dest.MOTION),
                better(R.string.t_settle, R.string.side_punches_and_the_record_settle, Shot.SETTLE, Dest.MOTION),
                better(R.string.t_springs, R.string.pages_rows_and_switches_in_this, Shot.SPRINGS, Dest.HOME),
                better(R.string.t_cleaner, R.string.a_cleaner_app_clearer_cards_and, Shot.STYLES, Dest.CUSTOMIZE),
                fixed(R.string.t_torch_fade, R.string.the_torch_now_fades_out_as, Shot.TORCH, Dest.TORCH),
                fixed(R.string.battery_icon, R.string.the_battery_icon_picture_shows_up, Shot.STATUS, Dest.STATUS),
                fixed(R.string.t_standby_tilt, R.string.standby_starts_when_you_tilt_the, Shot.STANDBY_TILT, Dest.STANDBY),
                fixed(R.string.liquid_glass_player, R.string.the_liquid_glass_player_switch_works, Shot.GLASS, Dest.LOOK),
                fixed(R.string.t_right_away, R.string.changes_to_the_companion_and_to, Shot.BUDDY_NOW, Dest.BUDDY),
                fixed(R.string.t_long_buzz, R.string.the_long_vibration_of_a_shake, Shot.BUZZ, Dest.SHAKE),
                fixed(R.string.t_volume_key, R.string.pressing_volume_down_three_times_no, Shot.AOD_KEY, Dest.AOD),
                fixed(R.string.t_stuck, R.string.opening_two_pages_quickly_no_longer, Shot.STUCK, Dest.HOME),
            ),
        ),
    )

    val LATEST = ALL.first().id
}
