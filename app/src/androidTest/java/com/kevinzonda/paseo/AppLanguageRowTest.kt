package com.kevinzonda.paseo

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AppLanguageRowTest {
    @get:Rule val compose = createComposeRule()
    private val visible = mutableStateOf(true)

    // Dispose COUI springs on the main thread before the test dispatcher shuts down.
    @After fun removeSelector() {
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
    }

    @Test fun switchingBetweenSystemAndEnglishDoesNotRequireActivityRecreation() {
        // Like LocaleManager, this preference does not notify Compose when written.
        var preference = AppLanguage.System
        compose.setContent {
            if (visible.value) AppLanguageSelector(read = { preference }, write = { preference = it })
        }
        val system = compose.onNodeWithText(ui("跟随系统"))
        val english = compose.onNodeWithText("English")
        system.assertIsSelected()
        repeat(2) {
            english.performClick().assertIsSelected()
            compose.runOnIdle { assertEquals(AppLanguage.English, preference) }
            system.performClick().assertIsSelected()
            compose.runOnIdle { assertEquals(AppLanguage.System, preference) }
        }
    }
}
