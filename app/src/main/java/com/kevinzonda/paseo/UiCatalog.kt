package com.kevinzonda.paseo

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

// The generated array references the same string IDs in both locales. Existing callers use
// Chinese templates as keys; values supplied by a host or a user never pass through lookup.
internal class UiCatalog(source: Array<String>, translations: Array<String>) {
    private val english = buildMap(source.size) {
        require(source.size == translations.size)
        source.forEachIndexed { index, key -> put(key, translations[index]) }
    }

    fun englishText(source: String): String = english[source] ?: source
}

internal fun Context.loadUiCatalog(): UiCatalog {
    fun templates(locale: Locale): Array<String> {
        val config = Configuration().apply { setLocale(locale) }
        return createConfigurationContext(config).resources.getStringArray(R.array.ui_catalog)
    }
    return UiCatalog(templates(Locale.CHINA), templates(Locale.ENGLISH))
}
