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

    val ALL = listOf(
        Entry(
            id = 11,
            title = "1.5.0 Beta",
            added = emptyList(),
            better = listOf(
                "Motion matched to the reference frame by frame: cards open in one go and close faster, what they show melts in and out of focus instead of cutting, and swaps have no pause in the middle.",
                "Dots move as one liquid row: they stretch as they travel, follow the pill a beat late like a wave, and their icons come into focus as they leave it. The wave through the pill stays.",
                "Full display speed while the island moves, also when you're not touching the screen (Android 15 and newer).",
                "Apps going into the island melt around the pill, which already shows what came in. This one is marked Beta: it covers the phone's own animation and depends on when the phone reports it.",
            ),
            fixed = emptyList(),
        ),
        Entry(
            id = 10,
            title = "1.4.1 Beta",
            added = emptyList(),
            better = listOf(
                "Dots are as tall as the pill now. Dot size in Motion makes them smaller, which also makes room for a third one.",
                "The switches for \"Apps go into the island\" and \"Split into dots\" are on the main page too, right under Style.",
            ),
            fixed = listOf(
                "Apps going into the island: the app no longer jumps back to full size, shows a second island inside it, or flashes an old home screen page. It also skips the animation when the phone reports it too late.",
            ),
        ),
        Entry(
            id = 9,
            title = "1.4.0 Beta",
            added = listOf(
                "Every event gets its own small dot: music, calls, timers, navigation, downloads, torch, charging, screen recording and new notifications snap off the pill one by one, up to three at a time. Tap a dot to bring it into the pill, hold it to open it. Pill style.",
                "Toggles like Wi-Fi or Bluetooth pass by as a dot while the pill is busy, instead of taking it over.",
                "Dot size, and a switch for which events get a dot, in Motion. At 100% a dot is as tall as the pill, like before.",
            ),
            better = emptyList(),
            fixed = emptyList(),
        ),
        Entry(
            id = 8,
            title = "1.3.0 Beta",
            added = listOf(
                "Apps go into the island (Beta): leave your player or a running stopwatch, and the app itself pours into the pill. Pill style; the switch is in Motion.",
                "The pill splits like liquid: with two things going on, like music and a timer, its end stretches, snaps off and becomes a bubble with the second one. Tap the bubble to swap them, hold it to open its app.",
                "The split has character: the pill swells before it lets go, flicks a droplet that the bubble catches, recoils, and gulps when you swap. Covers roll out and keep turning. Personality in Motion sets how much.",
                "Stretch and Gap for the split are in Motion too, with a button that shows it on your pill. It works in the Pill style.",
            ),
            better = listOf(
                "The pill can hold two live events at once, for example a call and a timer. Before, only the most important one showed.",
            ),
            fixed = emptyList(),
        ),
        Entry(
            id = 6,
            title = "December 2026",
            added = listOf(
                "Shake actions: chop twice or flick your wrist twice for the torch, or pick another action. Each move has its own sensitivity, and the page shows it so you can try it first. A long vibration means on, a short one off.",
                "Shake actions can leave the app they opened: do the move again to close it or go back a page. You can turn that off.",
                "Torch button: use BetterUI's own \"Torch (fade)\" in your control panel, not the phone's Flashlight button. Add it from the new Torch page.",
                "Status icons: put pictures of yours over the battery, Wi-Fi, mobile data and up to three others, and drag each exactly where you want it. Rotate them, choose which way they drain, and give the battery another picture while charging.",
                "Companion: a little blob, cat, ghost or picture of yours, anywhere on your screen. It hops while charging and naps when the battery is low.",
                "Standby: a dim clock with a calendar or your own widget, that comes up by itself when you tilt the phone on its side, and covers the normal clock. It can also follow the charger. Choose the fonts, sizes, colours and text, and drag the parts where you want them. Pixel shift protects the screen.",
                "The player takes the colours of the album cover. Turn it off in Look.",
                "Join Telegram: SuleTech's Telegram and TikTok are at the bottom of the main page.",
                "This page. It opens once after an update.",
            ),
            better = listOf(
                "New motion for the island: it follows the speed of your flick, and turns around smoothly if you change your mind.",
                "Opening the pill melts the small row into the card instead of cutting to it.",
                "The cover and the meter fly from the pill into the player, songs slide the way you skip, and buttons react.",
                "Side punches and the record settle quickly. Raise Bounciness in Motion for more wobble.",
                "Pages, rows and switches in this app spring too.",
                "A cleaner app: clearer cards and grouping, and two new backgrounds: Smoke, the new default, and Silk in your accent colour.",
            ),
            fixed = listOf(
                "The torch now fades out as well as in.",
                "The battery icon picture shows up now. It was invisible before.",
                "Standby starts when you tilt the phone on Always On Display, and its clock no longer freezes.",
                "The Liquid glass player switch works right away, and turning it off also ends the screen capture.",
                "Changes to the companion and to the Wi-Fi, data and other pictures show right away, not only after you move them.",
                "The long vibration of a shake is no longer cut off when the torch or an app comes on.",
                "Pressing volume down three times no longer turns Fullscreen AOD off. Use Stop in its notification or on its page.",
                "Opening two pages quickly no longer leaves one stuck underneath.",
            ),
        ),
    )

    val LATEST = ALL.first().id
}
