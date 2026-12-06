# BetterUI Core vs Dynamic Motion (December 2026)

## What "Dynamic Motion" is

Dynamic Motion is a rootless Dynamic Island app for Android by OrvexOS (Orvex Studio), shown on
TikTok and posted as a beta in the CodeOnTheGo GitHub discussions (#2050, November 2026). Its
public GitHub repo, OrvexOS/Dynamic-Motion, is a fork of abh80/smart-edge (MIT, Java). The post
describes a Kotlin and Jetpack Compose rewrite with:

- spring physics everywhere (stiffness, damping and velocity are user settings),
- state-driven morphs between island states,
- notifications with actions, media controls, calls, timers, battery and system events,
- lock and unlock animations,
- a "liquid glass" settings app (blur, highlights, lens effects).

It uses the same permissions we do: accessibility overlay, notification listener and overlay
permission. **No root.** So there is no platform excuse for the gap: it is all craft.

The download link in the post was broken when we checked (November 2026), so this comparison is
based on the feature list and the demo video, not on running the APK.

## Where we stood (tester rating 2/10, 2026-12-06)

| Area | Dynamic Motion | BetterUI Core before | Now (this PR) |
|---|---|---|---|
| Closing a pop-up | Swipe or tap away | Could not close: tap outside did nothing, no swipe, and the touch area stayed at the open size after it collapsed | Tap outside, flick up or tap a glance to close. Pull down to open. Touch area shrinks once it settles |
| Torch off | Pop-up | Nothing | "Flashlight off" glance with its own switch |
| Icons | Modern rounded, coloured | 2014 Material outlines with a painted slash ("Android 11") | Material Symbols Rounded, real on/off variants, One UI 9 colour chips |
| Toggle pop-ups | Compact | Full card for a one-word message | Wide glance: icon and name, then the state |
| Springs | Physics, velocity-aware | Physics, one set for open and close | Lively set for opening, tight set for closing; flick speed carries into the spring |
| Shape morph | Liquid | Width and height springs only | Adds squash and stretch from velocity |
| Content change | Cross-morph | Hard cut, then fade in | Old content blurs out while the new one blurs in and scales up (GPU blur on Android 12+) |
| Gestures | Drag-driven | Taps only | Rubber-band pull with finger tracking |
| Lock/unlock | Dedicated animations | Unlock glance plus the unlock effect layer | Unlock glance now uses the open padlock chip that pops in |
| Glass | Settings UI | Live liquid glass on the island itself (MediaProjection) | Same; still ahead here |
| AOD image | No | Yes (rootless fullscreen AOD) | Same; still unique |

## Where we still fall short, and why

- **Nothing has run on a phone yet.** The motion is tuned by numbers, not by eye. Expect a round
  of tuning after the S23+ test (spring values sit in `PillLayer.tuneSprings()`).
- **Lock animation.** Android gives no rootless hook for the moment the screen locks, and the panel
  freezes once AOD starts. A lock animation would have to play before the screen turns off, which
  delays the lock. We show unlock only.
- **System animations** (app open from other launchers, rotation, recents, Samsung's own unlock).
  These belong to SystemUI and the window manager. Neither app can change them without root, and
  Dynamic Motion doesn't claim to.
- **Blur on Android 11.** RenderEffect needs Android 12, so Android 11 phones get scale and fade
  without blur. The S23+ is fine.

## How to test

1. Turn on any system event (Settings > System events), toggle Wi-Fi: a glance pops, the icon chip
   switches colour, tap it or flick it up to dismiss.
2. Turn the torch on, then off from Quick Settings: the card shows on, the "Flashlight off" glance
   shows off.
3. Get a notification: the card opens. Tap outside it, or flick it up. It must close every time.
4. With music in the pill: pull it down slowly (it stretches and follows), let go past a short
   distance and it opens, flick up and it closes.
