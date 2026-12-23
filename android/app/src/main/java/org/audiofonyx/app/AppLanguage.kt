package org.audiofonyx.app

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/** Each language carries its own name, so it can be found whatever the current one is. */
internal enum class AppLanguage(val tag: String, val ownName: String?) {
    System("", null),
    English("en", "English"),
    Chinese("zh", "简体中文"),
    Hindi("hi", "हिन्दी"),
    Spanish("es", "Español"),
    Arabic("ar", "العربية"),
    French("fr", "Français"),
    Bengali("bn", "বাংলা"),
    Portuguese("pt", "Português"),
    Russian("ru", "Русский"),
    German("de", "Deutsch"),
    Japanese("ja", "日本語"),
    Italian("it", "Italiano"),
    Turkish("tr", "Türkçe"),
    Korean("ko", "한국어"),
    Indonesian("id", "Bahasa Indonesia"),
    Polish("pl", "Polski"),
    Urdu("ur", "اردو"),
    Dutch("nl", "Nederlands"),
    Persian("fa", "فارسی"),
    Greek("el", "Ελληνικά"),
    ;

    companion object {
        private const val PREFERENCES = "audiofonyx.language.v1"
        private const val LANGUAGE = "language"

        fun current(context: Context): AppLanguage {
            val saved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.getSystemService(LocaleManager::class.java)?.applicationLocales
                    ?.get(0)?.language
            } else {
                context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                    .getString(LANGUAGE, null)
            }
            val tag = saved?.takeIf(String::isNotEmpty)?.let { Locale.forLanguageTag(it).language }
            // Android still calls Indonesian "in" in some versions.
            return entries.firstOrNull { it != System && Locale.forLanguageTag(it.tag).language == tag } ?: System
        }

        fun activityContext(context: Context): Context {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return context
            val language = current(context)
            if (language == System) return context
            val config = Configuration(context.resources.configuration)
            config.setLocales(LocaleList(Locale.forLanguageTag(language.tag)))
            return context.createConfigurationContext(config)
        }

        fun select(activity: Activity, language: AppLanguage) {
            if (current(activity) == language) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                activity.getSystemService(LocaleManager::class.java)
                    ?.applicationLocales = LocaleList.forLanguageTags(language.tag)
            } else {
                activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                    .edit().putString(LANGUAGE, language.tag).apply()
                activity.recreate()
            }
        }
    }
}
