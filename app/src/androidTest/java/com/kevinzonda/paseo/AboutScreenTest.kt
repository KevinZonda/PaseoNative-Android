package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.theme.CouiTheme
import com.kevinzonda.paseo.design.LocalMotion
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AboutScreenTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    @Test fun everyReaderEntryHasPackagedTextInBothLocales() {
        for (locale in listOf(Locale.ENGLISH, Locale.CHINA)) {
            for (document in AboutDocument.entries) {
                val path = document.asset(locale)
                app.assets.open(path).bufferedReader().use {
                    assertTrue(path, it.lineSequence().any { line -> line.isNotBlank() })
                }
            }
        }
        assertTrue(app.assets.open(AboutDocument.Privacy.asset(Locale.CHINA)).bufferedReader().use {
            it.readLine() == "# 隐私政策"
        })
        assertTrue(app.assets.open(AboutDocument.Privacy.asset(Locale.ENGLISH)).bufferedReader().use {
            it.readLine() == "# Privacy policy"
        })
    }

    @Test fun readOfflineReturnAndOpenOnlyExplicitProjectLinks() {
        val model = compose.runOnIdle { PaseoModel(app).apply { navigate(Page.Settings) } }
        val opened = mutableListOf<String>()
        val links = object : UriHandler {
            override fun openUri(uri: String) { opened.add(uri) }
        }
        var visible by mutableStateOf(true)
        compose.setContent {
            if (visible) CouiTheme {
                CompositionLocalProvider(LocalMotion provides false, LocalUriHandler provides links) {
                    NativeApp(model)
                }
            }
        }
        fun tap(label: String) = compose.onNodeWithText(ui(label)).performScrollTo().performClick()
        fun back(expected: Page) {
            compose.onNodeWithContentDescription(ui("返回")).performClick()
            compose.runOnIdle { assertEquals(expected, model.page) }
        }
        fun waitFor(text: String) {
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
        try {
            tap("关于")
            tap("隐私政策")
            waitFor(if (uiLocale == Locale.ENGLISH) "Paseo Native for Android" else "Paseo Native 安卓版")
            back(Page.About)
            tap("开源许可证")
            waitFor("Version 2.0, January 2004")
            back(Page.About)
            tap("第三方声明")
            tap("Google SDK 附带声明")
            waitFor(".aar")
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(12)
            back(Page.Licenses)
            back(Page.About)
            assertTrue(opened.isEmpty())
            tap("反馈问题")
            compose.runOnIdle {
                assertEquals(listOf("https://github.com/KevinZonda/PaseoNative-Android/issues/new"), opened)
            }
            back(Page.Settings)
        } finally {
            compose.runOnIdle { visible = false }
            compose.waitForIdle()
        }
    }
}
