package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.theme.CouiTheme
import com.kevinzonda.paseo.core.preference.ActivityFrameRate
import com.kevinzonda.paseo.core.preference.AppearanceSettings as Preferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AppearancePreviewTest {
    @get:Rule val compose = createComposeRule()
    private var visible by mutableStateOf(true)

    @After fun dispose() {
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
    }

    @Test fun loopingRateDefaultsTo60AndPersistsEachChoice() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val prefs = model.prefs
        val original = prefs.all["activityFps"] as? Int
        try {
            prefs.edit().remove("activityFps").apply()
            assertEquals(ActivityFrameRate.Fps60, Preferences(prefs).activityFrameRate)
            prefs.edit().putInt("activityFps", 99).apply()
            assertEquals(ActivityFrameRate.Fps60, Preferences(prefs).activityFrameRate)
            compose.setContent { if (visible) CouiTheme { AppearanceSettings(model) } }
            for (choice in ActivityFrameRate.entries) {
                val label = if (choice == ActivityFrameRate.Highest) ui("最高") else choice.fps.toString()
                compose.onNodeWithText(label).performScrollTo().performClick()
                compose.runOnIdle {
                    assertEquals(choice, model.activityFrameRate)
                    assertEquals(choice, Preferences(prefs).activityFrameRate)
                }
            }
        } finally {
            if (original == null) prefs.edit().remove("activityFps").apply()
            else prefs.edit().putInt("activityFps", original).apply()
        }
    }

    @Test fun fontPreviewStaysInViewWhileAdjustingButScrollsAwayInShortWindows() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app).apply { font = 13f } }
        var short by mutableStateOf(false)
        compose.setContent {
            if (visible) BoxWithConstraints(Modifier.fillMaxSize()) {
                val scale = minOf(constraints.maxWidth / 360f, constraints.maxHeight / 800f)
                CompositionLocalProvider(LocalDensity provides Density(scale)) {
                    Box(Modifier.size(360.dp, if (short) 360.dp else 800.dp)) {
                        CouiTheme { AppearanceSettings(model) }
                    }
                }
            }
        }
        val preview = compose.onNodeWithContentDescription(ui("预览"))
        val slider = compose.onNodeWithContentDescription(ui("消息字号"))
        val reply = compose.onNodeWithText(ui("新增了外观预览。"), useUnmergedTree = true)
        slider.performScrollTo().assertIsDisplayed()
        preview.assertIsDisplayed()
        fun replyHeight() = reply.getUnclippedBoundsInRoot().let { it.bottom - it.top }
        val height = replyHeight()
        val top = slider.getUnclippedBoundsInRoot().top
        compose.runOnIdle { model.font = 22f }
        assertTrue(replyHeight() > height)
        assertEquals(top.value, slider.getUnclippedBoundsInRoot().top.value, 1f)
        compose.runOnIdle { short = true }
        compose.onNodeWithText(ui("侧边栏会话图标")).performScrollTo().assertIsDisplayed()
        preview.assertIsNotDisplayed()
    }
}
