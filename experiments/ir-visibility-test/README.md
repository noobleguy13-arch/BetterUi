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

## What it cannot do
- The proximity sensor reports distance only; it produces no image.
- Most phone cameras have an IR-cut filter, and proximity emitters (~940 nm) fire very short pulses,
  so a "NO" result is likely. If Samsung's own services keep the sensor running, the emitter may not
  switch off when this app lets go, which also hides any difference.

## Build
`./gradlew assembleDebug` (JDK 17, Android SDK 35). CI: `.github/workflows/ir-visibility-test.yml`.
