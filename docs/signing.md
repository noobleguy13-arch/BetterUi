# Signing BetterUI Core

CI builds BetterUI Core as a **release** APK (not debuggable). It is signed with the project's
release key when these repository secrets exist (Settings → Secrets and variables → Actions):

| Secret | Value |
| --- | --- |
| `CORE_KEYSTORE_BASE64` | the keystore file, base64-encoded on one line |
| `CORE_KEYSTORE_PASSWORD` | keystore password |
| `CORE_KEY_ALIAS` | `betterui-core` |
| `CORE_KEY_PASSWORD` | key password (same as the keystore password) |

Paste each value exactly, with no trailing line break. The key password is the keystore password
(the keystore is PKCS12, which has one password). To check which key signed a build, read the
*Show BetterUI Core signer* step in the CI log: the release key's SHA-256 is
`30:58:10:CA:8B:2A:D6:8E:26:14:5F:3C:47:AB:7D:B2:3E:25:77:D7:8F:8F:34:38:1C:26:A3:4C:61:ED:8A:EC`.
A `v*` tag refuses to publish a public release that isn't signed with it.

Without them, CI falls back to the public debug key in `debug.keystore`, so forks still build.

The keystore itself is **never** committed. Keep a backup: if it is lost, updates can no longer
install over existing copies, and everyone has to uninstall and reinstall.

Switching an installed copy from the debug key to the release key needs one uninstall first
(Android refuses an update signed by a different key).

## What signing does not fix

Play Protect scans apps installed outside the Play Store. A release signature avoids the extra
suspicion a debug-signed, debuggable build gets, but it does not by itself stop the
"unknown/unsafe app" prompt for a sideloaded app, and apps that ask for Accessibility are scanned
more strictly. What actually helps over time: one stable key, a consistent package name, and
submitting the APK to Google for review as a false positive.

`targetSdk` doesn't help here either. BetterUI already targets the newest API (37, Android 17).
"Restricted settings", the greyed-out Accessibility switch, applies to any app installed outside an
app store, whatever it targets. Users unlock it from the app's App info page, in the ⋮ menu, with
*Allow restricted settings*.
