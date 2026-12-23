# BetterUi

BetterUi is a refreshed launcher that looks just like One UI. The goal is to keep your Samsung phone on its original One UI, but make it miles better by revamping the animations, **without root**.

- **1:1 One UI 9 Home** layout and motion, plus original tweaks: liquid glass surfaces and a per-part app-open animation editor.
- **Rootless.** Installs as a normal app. Set it as your default Home app, and switch back to Samsung's launcher any time in Settings → Apps → Default apps → Home app.
- **Open source** under GPL-3.0. Built on [Lawnchair](https://github.com/LawnchairLauncher/lawnchair), which is built on AOSP Launcher3.
- **No Samsung assets are bundled.** On a Galaxy phone, icons, the font and the wallpaper come from the device itself.

## Build

```bash
git clone --recursive https://github.com/noobleguy13-arch/BetterUi.git
cd BetterUi
./gradlew assembleLawnWithQuickstepGithubDebug
```

The APK lands in `build/outputs/apk/`. CI also builds it on every pull request; download it from the run's **Artifacts**.

## What a rootless launcher can't change

Recents, the gesture-nav home animation, the app close animation, unlock and rotation animations, the notification shade and the lock screen all stay stock One UI.

## Docs

- [CLAUDE.md](CLAUDE.md): project rules for AI assistants
- [CONTRIBUTING.md](CONTRIBUTING.md)
- [UPSTREAM.md](UPSTREAM.md): how we track Lawnchair
- [docs/reference/](docs/reference/): One UI 9 captures, which are the design spec

## Follow

- TikTok: [@s23plus_hype2323](https://www.tiktok.com/@s23plus_hype2323)
<!-- Telegram: add the link here and in apps/island/src/main/java/app/betterui/island/Links.kt -->
