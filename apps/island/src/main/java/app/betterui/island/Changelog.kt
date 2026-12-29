/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

/**
 * What's new, shown once after an update and any time from the main page. Newest first. Add an
 * entry (with the next [Entry.id]) for each release people get, and mirror it in CHANGELOG.md.
 */
object Changelog {
    class Entry(val id: Int, val title: String, val added: List<String>, val better: List<String>, val fixed: List<String>)

    val ALL get() = listOf(
        // Test builds since 1.1.0 share its version number; only the id (= versionCode) goes up.
        Entry(
            id = 28,
            title = tr(R.string.test_builds),
            added = listOf(
                tr(R.string.cl_parallax),
                tr(R.string.cl_parallax_objects),
                tr(R.string.cl_parallax_4d),
                tr(R.string.cl_charge),
                tr(R.string.cl_pour_apps),
                tr(R.string.cl_1110_corner),
                tr(R.string.cl_1110_line),
                tr(R.string.every_event_gets_its_own_small),
                tr(R.string.toggles_like_wi_fi_or_bluetooth),
                tr(R.string.dot_size_and_a_switch_for),
                tr(R.string.apps_go_into_the_island_leave),
                tr(R.string.the_pill_splits_like_liquid_with),
                tr(R.string.the_split_has_character_the_pill),
                tr(R.string.stretch_and_gap_for_the_split),
            ),
            better = listOf(
                tr(R.string.cl_1100_flow),
                tr(R.string.cl_1100_light),
                tr(R.string.cl_190_wave),
                tr(R.string.cl_190_punch),
                tr(R.string.cl_150_motion),
                tr(R.string.cl_150_dots),
                tr(R.string.cl_150_speed),
                tr(R.string.cl_141_switches),
                tr(R.string.the_pill_can_hold_two_live),
            ),
            fixed = listOf(
                tr(R.string.cl_parallax_edges),
                tr(R.string.cl_view_button),
                tr(R.string.cl_hang_up),
                tr(R.string.cl_pour_picture),
                tr(R.string.cl_190_sharp),
                tr(R.string.cl_190_steady),
                tr(R.string.cl_141_pour),
            ),
        ),
        Entry(
            id = 6,
            title = tr(R.string.december_2026),
            added = listOf(
                tr(R.string.shake_actions_chop_twice_or_flick),
                tr(R.string.shake_actions_can_leave_the_app),
                tr(R.string.torch_button_use_betteruis_own_torch),
                tr(R.string.status_icons_put_pictures_of_yours),
                tr(R.string.companion_a_little_blob_cat_ghost),
                tr(R.string.standby_a_dim_clock_with_a),
                tr(R.string.the_player_takes_the_colours_of),
                tr(R.string.join_telegram_suletechs_telegram_and_tiktok),
                tr(R.string.this_page_it_opens_once_after),
            ),
            better = listOf(
                tr(R.string.new_motion_for_the_island_it),
                tr(R.string.opening_the_pill_melts_the_small),
                tr(R.string.the_cover_and_the_meter_fly),
                tr(R.string.side_punches_and_the_record_settle),
                tr(R.string.pages_rows_and_switches_in_this),
                tr(R.string.a_cleaner_app_clearer_cards_and),
            ),
            fixed = listOf(
                tr(R.string.the_torch_now_fades_out_as),
                tr(R.string.the_battery_icon_picture_shows_up),
                tr(R.string.standby_starts_when_you_tilt_the),
                tr(R.string.the_liquid_glass_player_switch_works),
                tr(R.string.changes_to_the_companion_and_to),
                tr(R.string.the_long_vibration_of_a_shake),
                tr(R.string.pressing_volume_down_three_times_no),
                tr(R.string.opening_two_pages_quickly_no_longer),
            ),
        ),
    )

    val LATEST get() = ALL.first().id
}
