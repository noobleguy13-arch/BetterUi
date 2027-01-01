# Privacy policy for BetterUI Core

_Last updated: 1 January 2027_

BetterUI Core (app.betterui.island) is made by SuleTech. This policy says what the app can access on your phone, why, and what happens to it.

## In short

The app has no internet permission, so it can't send anything from your phone by itself. It has no ads, no analytics, no accounts and no trackers. What it works with stays on your phone, and is not collected, sold or shared with anyone.

## Accessibility service (BetterUI Core)

You turn this on yourself in Android's settings, after the app has told you what it is for. It is used to:

- draw the island, the fullscreen AOD picture, status icon pictures, the companion and the unlock, charging and app animations over other apps
- learn when a window opens and which app it belongs to, so animations start at the right time and hide where they should
- take a picture of the screen for the unlock and app animations. It is kept in memory only while the animation needs it, and is never saved or sent
- do the action you chose for a tap, swipe or shake: a screenshot, locking the phone, opening notifications or quick settings, back, home, or ending a call

The app has not asked Android for the content of windows, so it can't read the text on your screen, what you type or your passwords through this service. BetterUI Core is not an accessibility tool made for people with disabilities.

## Accessibility service (BetterUI Trackpad)

A separate service that you only need for the one-handed trackpad. It taps, holds, drags and scrolls where you point, goes back when you swipe from its edge, and shows the pad over other apps. It acts only when you use it, gets no events from other apps and can't read your screen.

## Notification access

You turn this on yourself in Android's settings. The app reads active notifications and media sessions to show music, calls, timers, navigation, downloads and messages in the island: the app's name and icon, the title and text, the picture, the progress and the buttons. Tapping a button in the island presses the one in the notification. This is held in memory while it is shown. It is not stored as a history and never leaves the phone.

## Wi-Fi state (ACCESS_WIFI_STATE)

Used to notice when your phone's hotspot is turned on or off, so the island can show it. The app doesn't scan for networks, doesn't turn Wi-Fi on or off, and doesn't read network names, passwords or your location from Wi-Fi.

## Network state (ACCESS_NETWORK_STATE)

Used to see whether Wi-Fi, mobile data or a VPN is connected, so the island and the status icon pictures can show it. It doesn't tell the app what you do online, and it doesn't give the app access to the internet.

## Audio settings (MODIFY_AUDIO_SETTINGS)

Used for the mute and volume controls. The app has no microphone permission and can't record sound.

## Vibration (VIBRATE)

Used for touch feedback, shake actions and Music vibration.

## Keeping awake (WAKE_LOCK)

Used for short moments so that fullscreen AOD, standby and shake actions work while the screen is off.

## Screen capture (FOREGROUND_SERVICE, FOREGROUND_SERVICE_MEDIA_PROJECTION)

Only for see-through fluid glass in the open island, and only if you turn it on. Android asks for your permission each time it starts and shows its own sign while it runs. The app uses the picture of the screen behind the island to draw the glass, in memory. It is never saved or sent. You can stop it at any time from the notification or in the app.

## Showing notifications (POST_NOTIFICATIONS)

Used for the app's own notifications, such as the one with the Stop button while the fullscreen AOD picture or the glass is running.

## Which apps you have

The app can see the apps that have an icon in your app drawer, your home screen app, live wallpapers and apps with device controls. It uses this to show their names and icons, to let you pick an app for a quick action, and to open it. The list isn't sent anywhere. Only the apps you pick, and those that have been in the island, are remembered on your phone.

## Sensors and phone state

These need no permission. The motion sensors are used for the parallax wallpaper, shake actions and standby; the proximity and light sensors to notice a pocket and to set the brightness of the AOD picture. The app also reads the state of things it shows, such as the battery, signal strength, ringer, Bluetooth, hotspot, location switch (on or off, never where you are), the name of connected headphones or USB devices, and the time of your next alarm. The torch is switched without the camera permission, so the app can't take photos. None of this is stored as a history or sent.

## Pictures, videos and songs you pick

The app only gets the files you choose in Android's picker. It keeps its own copy in its private storage, for your wallpaper, AOD picture, status icons, companion, background or charging animation. The depth of a parallax picture is worked out on the phone.

## Diagnostic log

To help with bugs, the app keeps the last 400 lines about what its own features did, with times and sometimes the names of apps and buttons involved. The log stays on the phone. You can read, copy or clear it under Help and about. It reaches us only if you paste it into a bug report yourself.

## Links

Some buttons open a website, such as GitHub or TikTok, in your browser. Those sites have privacy policies of their own. A bug report on GitHub is public, so leave out anything private.

## Keeping, protecting and deleting data

Settings and the files you picked are in the app's private storage, which Android protects from other apps, and are left out of cloud backups. They stay until you change them, clear the app's storage or uninstall it; then they are gone. As we never receive your data, there is nothing for us to delete. You can take back any permission in Android's settings at any time.

## Children

The app is not directed at children, and it doesn't collect data from anyone, including children.

## Changes

If the app starts to use something new, such as ads or the internet, this policy and the page in the app will say so before that version comes out.

## Contact

Questions about privacy: open an issue at https://github.com/noobleguy13-arch/BetterUi/issues. Issues are public; say there if you would like to talk in private.
