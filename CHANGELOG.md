# BetterUI Core changelog

The app shows the same notes once after an update (`apps/island/.../Changelog.kt`). Keep the two in step.

## Test builds (still 1.1.0 Beta)

**New**
- Notch: a third island style, recommended for tablets. The island hangs from the top edge of the screen as a notch, with the same animations: it grows for music, calls and notifications, opens into the player, and sheds dots. Set its width, height and corners under Island > Notch size. On tablets it also stays when the screen is sideways. Your style stays as it is unless you pick it under Island > Style.
- Parallax wallpaper: pick any picture, and your phone works out what is near and what is far in it. Tilt the phone and the parts move apart, like looking through a window. Off until you set it as your wallpaper.
- 4D parallax: the parallax wallpaper can move by itself. The picture drifts in depth, and dust, snow or sparks float through it, behind the things that are nearer. It rests a few seconds after your last tilt or touch. Off unless you turn it on under Parallax wallpaper; it uses more battery.
- Charging animation: plug in and the screen fills with liquid, sparks or light, in your colour, up to your battery level. Or use a short video of your own. Off unless you turn it on.
- Pick which apps go into the island. Music players, clocks, calls and maps do unless you say otherwise; browsers, games and apps for video, photos, news and social media stay out until you let them in, and so do apps that only show a download.
- Cameras at the top left or top right are supported: the pill, pop-ups, dots, side punches, the record and apps going into the island all grow from the camera into the screen. Turn on Camera in a corner under Camera punch; it is off, and made for a camera in the middle, unless you do.
- The camera punch can be lined up left and right too, not only up and down.
- Every event gets its own small dot: music, calls, timers, navigation, downloads, torch, charging, screen recording and new notifications snap off the pill one by one, up to three at a time. Tap a dot to bring it into the pill, hold it to open it. Pill style.
- Toggles like Wi-Fi or Bluetooth pass by as a dot while the pill is busy, instead of taking it over.
- Dot size, and a switch for which events get a dot, under Island > Dots. At 100% a dot is as tall as the pill, like before.
- Apps go into the island (Beta): leave your player or a running stopwatch, and the app itself pours into the pill. Pill style; the switch is under Island > Apps into the island.
- The pill splits like liquid: with two things going on, like music and a timer, its end stretches, snaps off and becomes a bubble with the second one. Tap the bubble to swap them, hold it to open its app.
- The split has character: the pill swells before it lets go, flicks a droplet that the bubble catches, recoils, and gulps when you swap. Covers roll out and keep turning. Personality under Island > Dots sets how much.
- Stretch and Gap for the split are under Island > Dots too, with a button that shows it on your pill. It works in the Pill style.

**Better**
- The app is sorted into groups: Island, Wallpapers and animations, Always On and standby, Status bar and companion, Torch and shake, This app, and Help and about. The small text under each title says what is inside, and the coloured line says how it is set. All your settings stay as they were.
- Apps into the island and Dots have pages of their own under Island, instead of being part of Motion. The diagnostic log moved from Fullscreen AOD to Help and about.
- Apps flow into the island (Beta) as one drop of liquid: the pill draws the app in from the top, it narrows into a neck, rounds up and slips inside, and the wave runs through the pill.
- The light, the reflections and the shadow of that drop are rendered in 3D beforehand; your phone plays them on a sharp picture of your own app.
- The wave runs through the pill every time a dot goes back in, not only when you swap, and the dots that stay feel it too.
- Camera punches move like liquid: they stretch out of the camera, snap off one after the other and jiggle to rest, and melt back in the same way. What they show changes softly instead of cutting, and a swipe to the next song makes them swing.
- Motion matched to the reference frame by frame: cards open in one go and close faster, what they show melts in and out of focus instead of cutting, and swaps have no pause in the middle.
- Dots move as one liquid row: they stretch as they travel, follow the pill a beat late like a wave, and their icons come into focus as they leave it. The wave through the pill stays.
- Full display speed while the island moves, also when you're not touching the screen (Android 15 and newer).
- The pill can hold two live events at once, for example a call and a timer. Before, only the most important one showed.

**Fixed**
- A notification's own buttons in the island, like View or Answer, open their app again. Android was silently blocking them.
- Hanging up from the island works harder: if the phone app ignores the button, the island ends the call the way a headset button does (Android 12 and newer). With three or more buttons, ending the call is always one of the two shown.
- Apps going into the island show the app again. After a very quick look at an app, a picture of your home screen could be kept as the app's, and the home screen went into the island instead. After a visit too short for a new picture (about a second), you get the phone's own animation.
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
