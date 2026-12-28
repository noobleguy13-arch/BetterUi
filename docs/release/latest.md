**BetterUI 1.11.1 Beta** — a One UI 9 style home screen plus BetterUI Core (Dynamic punch, Fullscreen AOD, super wallpaper, unlock animations). Rootless, open source (GPL-3.0), never sold.

### Download
- **BetterUI-Core-1.11.1-beta.apk**: the companion app (island, AOD, unlock effects).
- **BetterUI-Home-1.11.1-beta.apk**: the launcher. Set it as your default Home app after installing.

Both are below under *Assets*. No account or sign-in needed.

### New in this release
- **Native blur (Beta):** blur behind the notification panel and the control panel, with strength, transparency, light and colour, and a black tint.
- **Russian:** the app follows your phone's language, or pick English or Russian yourself.
- **Liquid island** (Pill style): leave your player or a running stopwatch and the app pours into the pill (Beta). Everything else that is going on snaps off the pill as its own dot.
- **Shake actions:** chop twice or flick your wrist twice for the torch or any app, with vibration and sensitivity per move.
- **Standby:** a dim clock with a calendar or widget when the phone lies on its side, with your own fonts, colours and layout.
- **Status icon pictures:** your own pictures over the battery, Wi-Fi, mobile data and more, dragged into place.
- **Companion:** a small character or picture of yours anywhere on the screen.
- **Player** in the colours of the album cover, and new island animations throughout.
- **Redesigned app** with the new Smoke background. The torch fades out as well as in.

The full list is in [CHANGELOG.md](https://github.com/noobleguy13-arch/BetterUi/blob/claude/project-thread-euov57/CHANGELOG.md).

### Updating
Install it over the version you have. Your settings stay. This beta is signed with the project's public test key, so Play Protect may warn about it.

### First start
1. Open BetterUI Core and follow *Finish setting up*. It needs the accessibility permission (the island and AOD windows) and notification access (music and live events).
2. One UI may stop BetterUI Core in the background. Set its battery use to *Unrestricted*.

### Good to know
- **Fullscreen AOD (beta):** a still picture on an OLED screen can burn in. Pixel shift is on by default; keep brightness low and use the timeout. Emergency stop: tap *Stop* in its notification or on its page.
- During AOD the S23-series panel keeps the first frame it gets, so AOD shows a still picture. Motion resumes when the phone wakes.
- Unlock effects play on top of the phone's own unlock animation. They can't replace it without root. The same goes for apps pouring into the island: it covers the phone's own close animation.
- Tested on a Galaxy S23+ (One UI 8). Other phones may need the punch calibration and the fingerprint sensor height adjusted.

### Report a problem
Open an issue at https://github.com/noobleguy13-arch/BetterUi/issues and attach the log from BetterUI Core > Fullscreen AOD > *Copy diagnostic log*.

Credits: SuleTech and S23_hype. Built on Lawnchair / AOSP Launcher3, GlassLayer (DrDisagree) and AndroidLiquidGlass (Kyant). No artwork from any phone maker is included.
