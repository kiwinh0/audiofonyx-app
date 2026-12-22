package org.audiofonyx.app

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

internal enum class AppLanguage(val tag: String, val label: Int) {
    System("", R.string.app_language_system),
    English("en", R.string.app_language_english),
    Spanish("es", R.string.app_language_spanish),
    ;

    companion object {
        private const val PREFERENCES = "audiofonyx.language.v1"
        private const val LANGUAGE = "language"

        fun current(context: Context): AppLanguage {
            val tag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.getSystemService(LocaleManager::class.java)?.applicationLocales
                    ?.get(0)?.language
            } else {
                context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                    .getString(LANGUAGE, null)
            }
            return entries.firstOrNull { it.tag == tag } ?: System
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
