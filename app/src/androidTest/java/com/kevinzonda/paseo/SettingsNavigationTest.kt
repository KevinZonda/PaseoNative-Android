package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.theme.CouiTheme
import com.kevinzonda.paseo.design.LocalMotion
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SettingsNavigationTest {
    @get:Rule val compose = createComposeRule()
    private var visible by mutableStateOf(true)

    @After fun dispose() {
        // Release COUI springs on the main thread, before Compose tears down its dispatcher.
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
    }

    @Test fun phoneOpensAppearanceOfflineAndReturnsToGeneralSettings() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app).apply { navigate(Page.Settings) } }
        compose.setContent {
            if (visible) CouiTheme {
                CompositionLocalProvider(LocalMotion provides false) {
                    Box(Modifier.widthIn(max = 360.dp)) { NativeApp(model) }
                }
            }
        }
        compose.onNodeWithText(ui("界面语言")).assertExists()
        compose.onNodeWithText(ui("平板布局")).assertDoesNotExist()
        compose.onNodeWithText(ui("主题")).assertDoesNotExist()
        compose.onNodeWithText(ui("外观与显示")).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(Page.Appearance, model.page) }
        compose.onNodeWithText(ui("主题")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(ui("自动预览图片")).assertDoesNotExist()
        compose.onNodeWithContentDescription(ui("返回")).performClick()
        compose.runOnIdle { assertEquals(Page.Settings, model.page) }
        compose.onNodeWithText(ui("自动预览图片")).performScrollTo().assertIsDisplayed()
    }
}
