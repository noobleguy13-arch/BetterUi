# Third-party notices

## GlassLayer
BetterUi's GPU liquid glass shader (`lawnchair/src/app/lawnchair/glass/GlassShader.kt` and
`apps/island/src/main/java/app/betterui/island/GlassShader.kt`) adapts the shape distance field,
edge band and lighting model of GlassLayer 1.4.0 by DrDisagree (Mahmud0808),
https://github.com/Mahmud0808/GlassLayer, licensed under the GNU GPL v3.0.
See `third_party/glasslayer/LICENSE-GlassLayer-GPL-3.0.txt`.

Only the overlay pass (rim, reflection, shade) is used. GlassLayer's Xposed hooks, SystemUI
integration and root screen capture are not included: BetterUi is rootless.

## AndroidLiquidGlass
GlassLayer builds on AndroidLiquidGlass by Kyant, https://github.com/Kyant0/AndroidLiquidGlass,
licensed under the Apache License 2.0. See `third_party/glasslayer/LICENSE-AndroidLiquidGlass-Apache-2.0.txt`.

The island's see-through glass (`apps/island/.../CaptureGlass.kt`, `RefractShader`) adapts
GlassLayer's refraction pass (dispersion, saturation, edge band). GlassLayer captures the screen
with root; BetterUi uses Android's MediaProjection with the user's consent instead.

## Material Symbols
The island's system-event icons (`apps/island/.../Symbols.kt`) are path data from Google's
Material Symbols (Rounded, filled), https://github.com/google/material-design-icons, licensed
under the Apache License 2.0 (the same licence `third_party/glasslayer/LICENSE-AndroidLiquidGlass-Apache-2.0.txt`
reproduces). The older outlines in `Glyphs.kt` come from the same project.

## MiDaS (depth in the parallax wallpaper)

`apps/island/src/main/assets/depth/midas_small_v21_int8.tflite` is the MiDaS v2.1 small model by Intel ISL
(https://github.com/isl-org/MiDaS, release v2_1, `model_opt.tflite`), with its weights stored in 8 bits. MIT License,
see `apps/island/src/main/assets/depth/LICENSE-MiDaS.txt`. It runs on the phone with LiteRT (TensorFlow Lite) by
Google, Apache License 2.0.

## MagicTouch (tapping things in the parallax picture)

`apps/island/src/main/assets/depth/magic_touch_int8.tflite` is the MagicTouch interactive segmentation model from
MediaPipe by Google (https://storage.googleapis.com/mediapipe-models/interactive_segmenter/magic_touch/float32/1/magic_touch.tflite),
changed only in that its weights are stored in 8 bits. Apache License 2.0, as its model card states.
