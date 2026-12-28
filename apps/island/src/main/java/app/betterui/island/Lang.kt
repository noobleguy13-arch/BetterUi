/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** The text for [id] in the app's language. Every text people can read goes through here. */
fun tr(@StringRes id: Int, vararg args: Any?): String = Lang.text(id, args)

/**
 * The app's language: the phone's own, or one picked in the app. Android 13 and up keeps the
 * choice itself, so the phone's "App languages" page and this app always agree; older versions
 * keep it in our settings.
 *
 * Texts come from one place instead of each Context, because the island, the wallpaper and the
 * tiles have no Activity to follow a language change for them.
 *
 * To add a language: a res/values-xx/strings.xml and a line in res/xml/locales_config.xml. The
 * picker reads that file. See docs/translating.md.
 */
object Lang {
    /** No choice made: follow the phone. */
    const val SYSTEM = ""

    private lateinit var app: Context

    @Volatile private var res: Resources = Resources.getSystem()

    /** Plain texts already looked up; some are drawn on every frame. */
    private var plain = ConcurrentHashMap<Int, String>()

    fun init(context: Context) {
        app = context.applicationContext ?: context
        if (Build.VERSION.SDK_INT >= 33) {
            // Picked on Android 12 or older, before an upgrade: hand it over to the system.
            val prefs = Prefs.get(app)
            val old = prefs.getString(Prefs.APP_LANGUAGE, null)
            if (old != null) {
                prefs.edit().remove(Prefs.APP_LANGUAGE).apply()
                if (current() == SYSTEM) set(old)
            }
        }
        // Picked in an older version that had a language this one doesn't: follow the phone again.
        val picked = current()
        if (picked != SYSTEM && available().none { sameLanguage(it.first, picked) }) set(SYSTEM)
        reload()
    }

    /** The tag of the picked language, or [SYSTEM]. */
    fun current(): String =
        if (Build.VERSION.SDK_INT >= 33) {
            manager().applicationLocales.let { if (it.isEmpty) SYSTEM else it[0].toLanguageTag() }
        } else {
            Prefs.get(app).getString(Prefs.APP_LANGUAGE, SYSTEM) ?: SYSTEM
        }

    fun set(tag: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            manager().applicationLocales = LocaleList.forLanguageTags(tag)
        } else {
            Prefs.get(app).edit().putString(Prefs.APP_LANGUAGE, tag).apply()
        }
        reload()
    }

    /** Reads the choice again. Also needed when the phone's own language or settings change. */
    fun reload() {
        val tag = current()
        val locales = when {
            tag != SYSTEM -> LocaleList.forLanguageTags(tag)
            Build.VERSION.SDK_INT >= 33 -> manager().systemLocales
            else -> Resources.getSystem().configuration.locales
        }
        // Dates and the calendar follow the default locale.
        if (!locales.isEmpty) LocaleList.setDefault(locales)
        res = app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocales(locales) }).resources
        plain = ConcurrentHashMap()
    }

    fun text(id: Int, args: Array<out Any?>): String =
        if (args.isEmpty()) plain.getOrPut(id) { res.getString(id) } else res.getString(id, *args)

    fun plural(@PluralsRes id: Int, n: Int): String = res.getQuantityString(id, n, n)

    private fun sameLanguage(a: String, b: String) = Locale.forLanguageTag(a).language == Locale.forLanguageTag(b).language

    /** What the picker offers, as listed in locales_config.xml: tag to the language's own name. */
    fun available(): List<Pair<String, String>> {
        val tags = ArrayList<String>()
        app.resources.getXml(R.xml.locales_config).use { xml ->
            while (xml.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (xml.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && xml.name == "locale") {
                    xml.getAttributeValue("http://schemas.android.com/apk/res/android", "name")?.let { tags += it }
                }
            }
        }
        return tags.map { it to nameOf(it) }
    }

    /** A language's name in that language, so people find theirs whatever the app is set to. */
    fun nameOf(tag: String): String {
        val l = Locale.forLanguageTag(tag)
        return l.getDisplayName(l).replaceFirstChar { it.titlecase(l) }
    }

    @androidx.annotation.RequiresApi(33)
    private fun manager() = app.getSystemService(LocaleManager::class.java)
}

/** Loads the language before anything else in the app runs, services included. */
class CoreApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Lang.init(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Lang.reload()
    }
}
