# Signing BetterUI Core

CI builds BetterUI Core as a **release** APK (not debuggable). It is signed with the project's
release key when these repository secrets exist (Settings → Secrets and variables → Actions):

| Secret | Value |
| --- | --- |
| `CORE_KEYSTORE_BASE64` | the keystore file, base64-encoded on one line |
| `CORE_KEYSTORE_PASSWORD` | keystore password |
| `CORE_KEY_ALIAS` | `betterui-core` |
| `CORE_KEY_PASSWORD` | key password (same as the keystore password) |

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
