# Translating BetterUI Core

Every text in the app comes from `apps/island/src/main/res/values/strings.xml` (English, the base).

To add a language:

1. Copy that file to `res/values-<code>/strings.xml`, for example `values-de`, and translate the texts. Leave out the entries marked `translatable="false"`.
2. Add `<locale android:name="de" />` to `res/xml/locales_config.xml`.

That is all: the Language picker in the app and "App languages" in the phone's settings (Android 13 and up) both read that list. The picker only shows when there is more than one language. A text that is missing in a language shows in English.

Keep in mind:

- `%1$s`, `%2$s` are filled in by the app. Keep all of them; their order may change. In a text that has them, a real percent sign is `%%`.
- `<plurals>` need the forms your language uses (Polish: one, few, many, other).
- Quoted names such as "Pixel shift" must match the translation of that setting.
- Say "pill" and "camera punches" in your language, not a phone maker's own name for them.

In code, new texts go into `strings.xml` and are read with `tr(R.string.name)` (`Lang.kt`), never written in Kotlin. Lists of texts are getters, so they follow a language change.
