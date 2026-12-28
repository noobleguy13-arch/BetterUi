# BetterUI Core changelog

The app shows the same notes once after an update (`apps/island/.../Changelog.kt`). Keep the two in step.

## Test builds (still 1.1.0 Beta)

**New**
- Native blur (beta): blur behind the notification panel and the control panel, with sliders for strength, transparency, light and colour, and a black tint. It's in Look, under Liquid glass, on Android 12 and newer, and needs "Display over other apps".
- Cameras at the top left or top right are supported: the pill, pop-ups, dots, side punches, the record and apps going into the island all grow from the camera into the screen. Turn on Camera in a corner under Camera punch; it is off, and made for a camera in the middle, unless you do.
- The camera punch can be lined up left and right too, not only up and down.
- BetterUI Core speaks Russian. It follows your phone's language, or pick one yourself with Language on the main page.
- Every event gets its own small dot: music, calls, timers, navigation, downloads, torch, charging, screen recording and new notifications snap off the pill one by one, up to three at a time. Tap a dot to bring it into the pill, hold it to open it. Pill style.
- Toggles like Wi-Fi or Bluetooth pass by as a dot while the pill is busy, instead of taking it over.
- Dot size, and a switch for which events get a dot, in Motion. At 100% a dot is as tall as the pill, like before.
- Apps go into the island (Beta): leave your player or a running stopwatch, and the app itself pours into the pill. Pill style; the switch is in Motion.
- The pill splits like liquid: with two things going on, like music and a timer, its end stretches, snaps off and becomes a bubble with the second one. Tap the bubble to swap them, hold it to open its app.
- The split has character: the pill swells before it lets go, flicks a droplet that the bubble catches, recoils, and gulps when you swap. Covers roll out and keep turning. Personality in Motion sets how much.
- Stretch and Gap for the split are in Motion too, with a button that shows it on your pill. It works in the Pill style.

**Better**
- Native blur is brighter and more colourful, with its own Light and colour slider. One UI already blurs behind its panels and darkens it, so ours couldn't be told apart.
- "Test the blur" always answers: it blurs the page, or says what is in the way.
- Apps flow into the island (Beta) as one drop of liquid: the pill draws the app in from the top, it narrows into a neck, rounds up and slips inside, and the wave runs through the pill.
- The light, the reflections and the shadow of that drop are rendered in 3D beforehand; your phone plays them on a sharp picture of your own app.
- The wave runs through the pill every time a dot goes back in, not only when you swap, and the dots that stay feel it too.
- Camera punches move like liquid: they stretch out of the camera, snap off one after the other and jiggle to rest, and melt back in the same way. What they show changes softly instead of cutting, and a swipe to the next song makes them swing.
- Motion matched to the reference frame by frame: cards open in one go and close faster, what they show melts in and out of focus instead of cutting, and swaps have no pause in the middle.
- Dots move as one liquid row: they stretch as they travel, follow the pill a beat late like a wave, and their icons come into focus as they leave it. The wave through the pill stays.
- Full display speed while the island moves, also when you're not touching the screen (Android 15 and newer).
- The switches for "Apps go into the island" and "Split into dots" are on the main page too, right under Style.
- The pill can hold two live events at once, for example a call and a timer. Before, only the most important one showed.

**Fixed**
- Native blur shows on One UI. It used One UI's own blur, which drew nothing; now BetterUI Core blurs a picture of your app itself, so moving things like videos stand still behind the panel.
- The notification and control panels open on the first swipe again while Native blur is on. The volume-button shortcut caused it and is gone.
- Apps going into the island (Beta) stay sharp, and so does the home screen behind them. Nothing blurs any more.
- Apps go into the island more reliably: also right after unlocking, after a full-screen video, and when a picture failed the first time. If it still skips one, the diagnostic log says why (lines starting with "pour:").
- Apps going into the island: the app no longer jumps back to full size, shows a second island inside it, or flashes an old home screen page. It also skips the animation when the phone reports it too late.

## December 2026

**New**
- Shake actions: chop twice or flick your wrist twice for the torch, or pick another action. Each move has its own sensitivity, and the page shows it so you can try it first. A long vibration means on, a short one off.
- Shake actions can leave the app they opened: do the move again to close it or go back a page. You can turn that off.
- Torch button: use BetterUI's own "Torch (fade)" in the control panel (quick settings), not the phone's Flashlight button, which can't fade. Add it from the new Torch page.
- Status icons: put pictures of yours over the battery, Wi-Fi, mobile data and up to three others, and drag each exactly where you want it. Rotate them, choose which way they drain, and give the battery another picture while charging.
- Companion: a little blob, cat, ghost or picture of yours, anywhere on your screen. It hops while charging and naps when the battery is low.
- Standby: a dim clock with a calendar or your own widget, that comes up by itself when you tilt the phone on its side, and covers the normal clock. It can also follow the charger. Choose the fonts, sizes, colours and text, and drag the parts where you want them. Pixel shift protects the screen.
- The player takes the colours of the album cover. Turn it off in Look.
- Join Telegram: SuleTech's Telegram and TikTok are at the bottom of the main page.
- What's new page, shown once after an update and always available from the main page.

**Better**
- New island motion: follows the speed of a flick and can be reversed half way.
- Opening the pill melts the small row into the card instead of cutting to it.
- The cover and the meter fly from the pill into the player, songs slide the way you skip, and buttons react.
- Side punches and the record settle quickly. Raise Bounciness for more wobble.
- Pages, rows and switches in the app spring.
- A cleaner app: clearer cards and grouping, and two new backgrounds: Smoke, the new default, and Silk in your accent colour.

**Fixed**
- The torch fades out as well as in.
- The battery icon picture shows up now. It was invisible before.
- Standby starts when you tilt the phone on Always On Display, and its clock no longer freezes.
- The Liquid glass player switch works right away, and turning it off also ends the screen capture.
- Changes to the companion and to the Wi-Fi, data and other pictures show right away, not only after you move them.
- The long vibration of a shake is no longer cut off when the torch or an app comes on.
- Pressing volume down three times no longer turns Fullscreen AOD off. Use Stop in its notification or on its page.
- Opening two pages quickly no longer leaves one stuck underneath.
