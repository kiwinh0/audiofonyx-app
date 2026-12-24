package org.audiofonyx.app

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/** Shares the app locale with service callbacks and other non-Compose UI producers. */
internal object AppUiText {
    @Volatile
    private var application: Context? = null
    private val legacyContexts = ConcurrentHashMap<AppLanguage, Context>()

    fun initialize(context: Context) {
        application = context.applicationContext
    }

    private fun context(): Context {
        val base = checkNotNull(application)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val language = AppLanguage.current(base)
        if (language == AppLanguage.System) return base
        return legacyContexts.getOrPut(language) {
            val configuration = Configuration(base.resources.configuration)
            configuration.setLocales(LocaleList(Locale.forLanguageTag(language.tag)))
            base.createConfigurationContext(configuration)
        }
    }

    fun locale(): Locale = context().resources.configuration.locales[0]

    /** Java's formatter does not know Kotlin's unsigned numbers, which the core returns: %d would crash. */
    private fun formattable(value: Any): Any = when (value) {
        is UInt -> value.toLong()
        is ULong -> value.toLong()
        is UShort -> value.toInt()
        is UByte -> value.toInt()
        else -> value
    }

    fun get(@StringRes resource: Int, vararg arguments: Any): String {
        val context = context()
        return if (arguments.isEmpty()) context.getString(resource)
        else context.getString(resource, *Array(arguments.size) { formattable(arguments[it]) })
    }

    fun count(@PluralsRes resource: Int, size: Int): String =
        context().resources.getQuantityString(resource, size, size)
}

internal fun uiText(@StringRes resource: Int, vararg arguments: Any): String =
    AppUiText.get(resource, *arguments)
