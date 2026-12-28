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
        Entry(
            id = 20,
            title = tr(R.string.v1_11_1_beta),
            added = listOf(
                tr(R.string.cl_1111_tint),
            ),
            better = listOf(
                tr(R.string.cl_1111_glow),
            ),
            fixed = emptyList(),
        ),
        Entry(
            id = 19,
            title = tr(R.string.v1_11_0_beta),
            added = listOf(
                tr(R.string.cl_1110_corner),
                tr(R.string.cl_1110_line),
            ),
            better = emptyList(),
            fixed = emptyList(),
        ),
        Entry(
            id = 18,
            title = tr(R.string.v1_10_1_beta),
            added = emptyList(),
            better = listOf(
                tr(R.string.cl_1101_test),
            ),
            fixed = listOf(
                tr(R.string.cl_1101_blur),
            ),
        ),
        Entry(
            id = 17,
            title = tr(R.string.v1_10_0_beta),
            added = emptyList(),
            better = listOf(
                tr(R.string.cl_1100_flow),
                tr(R.string.cl_1100_light),
            ),
            fixed = emptyList(),
        ),
        Entry(
            id = 16,
            title = tr(R.string.v1_9_0_beta),
            added = emptyList(),
            better = listOf(
                tr(R.string.cl_190_wave),
                tr(R.string.cl_190_punch),
            ),
            fixed = listOf(
                tr(R.string.cl_190_sharp),
                tr(R.string.cl_190_steady),
            ),
        ),
        Entry(
            id = 15,
            title = tr(R.string.v1_8_1_beta),
            added = emptyList(),
            better = listOf(
                tr(R.string.cl_181_blur),
            ),
            fixed = listOf(
                tr(R.string.cl_181_swipe),
            ),
        ),
        Entry(
            id = 14,
            title = tr(R.string.v1_8_0_beta),
            added = emptyList(),
            better = listOf(
                tr(R.string.cl_180_blur),
            ),
            fixed = emptyList(),
        ),
        Entry(
            id = 13,
            title = tr(R.string.v1_7_0_beta),
            added = listOf(
                tr(R.string.cl_170_blur),
                tr(R.string.cl_170_off),
            ),
            better = emptyList(),
            fixed = emptyList(),
        ),
        Entry(
            id = 12,
            title = tr(R.string.v1_6_0_beta),
            added = listOf(
                tr(R.string.betterui_core_speaks_russian_it_follows),
            ),
            better = emptyList(),
            fixed = emptyList(),
        ),
        Entry(
            id = 11,
            title = tr(R.string.v1_5_0_beta),
            added = emptyList(),
            better = listOf(
                tr(R.string.cl_150_motion),
                tr(R.string.cl_150_dots),
                tr(R.string.cl_150_speed),
                tr(R.string.cl_150_pour),
            ),
            fixed = emptyList(),
        ),
        Entry(
            id = 10,
            title = tr(R.string.v1_4_1_beta),
            added = emptyList(),
            better = listOf(
                tr(R.string.cl_141_dots),
                tr(R.string.cl_141_switches),
            ),
            fixed = listOf(
                tr(R.string.cl_141_pour),
            ),
        ),
        Entry(
            id = 9,
            title = tr(R.string.v1_4_0_beta),
            added = listOf(
                tr(R.string.every_event_gets_its_own_small),
                tr(R.string.toggles_like_wi_fi_or_bluetooth),
                tr(R.string.dot_size_and_a_switch_for),
            ),
            better = emptyList(),
            fixed = emptyList(),
        ),
        Entry(
            id = 8,
            title = tr(R.string.v1_3_0_beta),
            added = listOf(
                tr(R.string.apps_go_into_the_island_leave),
                tr(R.string.the_pill_splits_like_liquid_with),
                tr(R.string.the_split_has_character_the_pill),
                tr(R.string.stretch_and_gap_for_the_split),
            ),
            better = listOf(
                tr(R.string.the_pill_can_hold_two_live),
            ),
            fixed = emptyList(),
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
