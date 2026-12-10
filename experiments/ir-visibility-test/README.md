# IR Visibility Test (experiment)

Standalone test app, separate from BetterUI Core and the launcher. It answers one question on the
Galaxy S23+: **can the front camera see the proximity sensor's own infrared light on your face?**

## How it works
- The proximity emitter runs only while an app listens to the sensor. The app turns its listener
  on and off ("Emitter" button) and shows the sensor's name, vendor, range and live reading.
- The front camera's centre region is measured every frame. A rolling graph plots brightness:
  red while the emitter runs, grey while it is off. A boosted crop (gain x8) makes faint light visible.
- **Run A/B test** locks exposure and white balance, toggles the emitter every 1.5 s for 30 s,
  drops the first 400 ms after each switch, and reports on/off means, the difference and a z-score.
  "YES" needs z > 4 and a gap above 0.5 brightness levels.
- **Dark screen** hides the preview and dims the panel so the display doesn't light your face.

## v0.3 additions
- **Every light/proximity sensor** the phone exposes (Samsung lists several: light streams, WideIR,
  palm and touch proximity, and more) shows in a checklist with its live reading. **All sensors**
  turns them all on together. **Test each sensor** runs a 12 s A/B on each one alone and lists YES/NO per sensor.
- **Long manual exposure** (up to 100 ms at max ISO) during A/B, and the **red channel** is measured too,
  since IR that leaks past the filter shows mostly in red.
- **Luminator**: a small white square under the front camera at full window brightness, with the rest of
  the screen black (OLED black pixels are off). **A/B luminator** measures how much it lights your face.
  Apps can set full brightness, but not Samsung's outdoor high-brightness boost (that needs the light sensor
  to trigger it).
- **Copy result** copies the result and readings so they can be pasted.

## v0.4: lock screen luminator
An accessibility service (Settings > Accessibility > Installed apps > IR Test lock screen luminator).
When the screen wakes while locked, it dims the screen to 85% black and shows a white square under the
front camera at full brightness for up to 4 s, so Samsung's own face unlock can see you in the dark.
It hides on unlock or screen off. No face matching or unlock code: Samsung's face recognition does that.
It uses an overlay rather than a show-when-locked activity, because an activity covers the lock screen
and face unlock doesn't run while it is covered.

## What it cannot do
- The proximity sensor reports distance only; it produces no image.
- Most phone cameras have an IR-cut filter, and proximity emitters (~940 nm) fire very short pulses,
  so a "NO" result is likely. If Samsung's own services keep the sensor running, the emitter may not
  switch off when this app lets go, which also hides any difference.

## Build
`./gradlew assembleDebug` (JDK 17, Android SDK 35). CI: `.github/workflows/ir-visibility-test.yml`.
