# BetterUi — rules for Claude (and any AI assistant)

BetterUi is an open-source (GPL-3.0) Android launcher that recreates One UI 9 Home 1:1, plus original tweaks.
It is a fork of Lawnchair (Launcher3). Upstream history is kept so engine fixes can be merged in.

## Hard rules
- **Rootless, always.** No root, Magisk, LSPosed, Shizuku-only features, or custom-ROM code paths.
- **No Samsung assets.** Never commit Samsung icons, fonts (SamsungOne), wallpapers, sounds, or decompiled Samsung code.
  The One UI look comes from the device at runtime: app-provided icons, the system icon mask, the system default typeface, the current wallpaper.
- **The spec is real-device captures.** Layout, spacing and motion match screenshots/recordings of One UI 9 Home in `docs/reference/`. Don't guess from memory.
- Every change lands through a PR reviewed by a maintainer.

## Layout (target)
- `lawnchair/`, `src/` etc. — the Launcher3/Lawnchair engine (upstream)
- `core/design/` — liquid glass (RenderEffect + AGSL), shapes, spacing tokens, typography
- `core/motion/` — springs, curves, app-open animation engine
- `apps/island/`, `apps/phone/`, `apps/settings/` — companion apps (later phases)

## Platform limits (do not try to work around)
Recents, gesture-nav home animation, app close animation, unlock/rotation animations, notification shade and lock screen stay stock.
