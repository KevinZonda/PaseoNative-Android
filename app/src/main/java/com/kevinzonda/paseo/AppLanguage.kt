package com.kevinzonda.paseo

import android.app.Application
import android.app.LocaleManager
import android.content.res.Configuration
import android.os.LocaleList
import android.os.Process
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.kevinzonda.paseo.feature.tools.Diagnostics
import java.util.Locale

internal enum class AppLanguage(val tag: String) {
    System(""),
    Chinese("zh-CN"),
    English("en");

    companion object {
        fun selection(locale: Locale?) =
            when (locale?.language) {
                null, "" -> System
                "zh" -> Chinese
                else -> English
            }
    }
}

// Android owns the preference and recreates the activity on locale changes. The existing
// activity-scoped model keeps the connection, open tabs and drafts across that recreation.
class PaseoApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        if (!Process.isIsolated()) runCatching { Diagnostics.install(this) }
        updateLanguage(resources.configuration)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateLanguage(newConfig)
    }

    private fun updateLanguage(config: Configuration) {
        // System languages can be reordered by Android's resource matching. Use the actual
        // preference where available. The isolated PDF process can only read its configuration.
        val manager = if (Process.isIsolated()) null else getSystemService(LocaleManager::class.java)
        val preferred = manager?.applicationLocales?.get(0) ?: manager?.systemLocales?.get(0)
        val language = AppLanguage.selection(preferred ?: config.locales[0])
        if (language != AppLanguage.Chinese && catalog == null) catalog = loadUiCatalog()
        uiLocale = if (language == AppLanguage.Chinese) Locale.CHINA else Locale.ENGLISH
    }
}

// Keep the original source locale for plain JVM callers without an Android application.
@Volatile
internal var uiLocale: Locale = Locale.CHINA
    private set

private var catalog: UiCatalog? = null

internal fun ui(source: String): String =
    if (uiLocale == Locale.ENGLISH) catalog?.englishText(source) ?: source else source

// Android's ICU regex engine requires both literal braces to be escaped.
private val slot = Regex("""\{(\d+)\}""")

internal fun formatUi(template: String, vararg values: Any?): String =
    slot.replace(template) { values[it.groupValues[1].toInt()].toString() }

internal fun ui(source: String, vararg values: Any?): String = formatUi(ui(source), *values)

@Composable
internal fun AppLanguageRow() {
    val manager = checkNotNull(LocalContext.current.getSystemService(LocaleManager::class.java))
    AppLanguageSelector(
        read = { AppLanguage.selection(manager.applicationLocales[0]) },
        write = { manager.applicationLocales = LocaleList.forLanguageTags(it.tag) },
    )
}

@Composable
internal fun AppLanguageSelector(read: () -> AppLanguage, write: (AppLanguage) -> Unit) {
    // Selecting the system's current language can change the preference without recreating the activity.
    var current by remember { mutableStateOf(read()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { current = read() }
    SelectRow(
        ui("界面语言"),
        listOf(ui("跟随系统"), "简体中文", "English"),
        current.ordinal,
    ) { index ->
        write(AppLanguage.entries[index])
        current = read()
    }
}
