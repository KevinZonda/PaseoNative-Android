package com.kevinzonda.paseo

import android.app.Application
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.design.Form
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.host.setting
import com.kevinzonda.paseo.feature.tools.Diagnostics
import com.kevinzonda.paseo.navigation.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PredictiveBackTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var dispatcher: OnBackPressedDispatcher

    private fun drag() {
        compose.runOnIdle {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 300f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(210f, 300f, .65f, BackEventCompat.EDGE_LEFT))
        }
        compose.waitForIdle()
    }

    @Test fun cancelledPanelBackRestoresProgressWithoutCommitting() {
        val motion = BackMotion()
        var count = 0
        compose.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            motion.HandleBack(true) { count++ }
        }
        drag()
        compose.runOnIdle {
            assertEquals(.65f, motion.progress, .001f)
            dispatcher.dispatchOnBackCancelled()
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(0f, motion.progress, .001f)
            assertEquals(0, count)
        }
        drag()
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.runOnIdle { assertEquals(1, count) }
    }

    @Test fun reducedMotionStillHandlesBackWithoutMovingContent() {
        val motion = BackMotion()
        var count = 0
        compose.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            CompositionLocalProvider(LocalMotion provides false) {
                motion.HandleBack(true, finish = true) { count++ }
            }
        }
        drag()
        compose.runOnIdle {
            assertEquals(0f, motion.progress, .001f)
            dispatcher.onBackPressed()
        }
        compose.runOnIdle { assertEquals(1, count) }
    }

    @Test fun settingsScrollSurvivesChangingMotionLayoutAndOpeningChildPages() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle {
            PaseoModel(app).apply {
                motion = true
                navigate(Page.Settings)
            }
        }
        var layout by mutableStateOf(WorkspaceLayout())
        compose.setContent {
            CompositionLocalProvider(LocalWorkspaceLayout provides layout, LocalMotion provides model.motion) {
                Box(Modifier.height(200.dp)) {
                    PageNavigation(model, model.motion) { page ->
                        if (page == Page.Settings) Form {
                            Spacer(Modifier.height(700.dp))
                            BasicText("Motion")
                        } else BasicText(page.name)
                    }
                }
            }
        }
        val setting = compose.onNodeWithText("Motion")
        setting.performScrollTo().assertIsDisplayed()
        compose.runOnIdle { model.motion = false }
        setting.assertIsDisplayed()
        fun visitChild() {
            compose.runOnIdle { model.navigate(Page.Diagnostics) }
            compose.onNodeWithText("Diagnostics").assertIsDisplayed()
            compose.runOnIdle { model.back() }
            setting.assertIsDisplayed()
        }
        visitChild()
        compose.runOnIdle { model.motion = true }
        setting.assertIsDisplayed()
        compose.runOnIdle { layout = WorkspaceLayout(navigation = 280) }
        setting.assertIsDisplayed()
        visitChild()
        compose.runOnIdle { layout = WorkspaceLayout() }
        setting.assertIsDisplayed()
        visitChild()
        compose.runOnIdle { model.back() }
        compose.onNodeWithText("Home").assertIsDisplayed()
        compose.runOnIdle { model.navigate(Page.Settings) }
        setting.assertExists().assertIsNotDisplayed()
    }

    @Test fun fileBrowserScrollSurvivesMotionChangeAndPreviewWithoutAnimation() {
        var path by mutableStateOf<String?>(null)
        var motion by mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalMotion provides motion) {
                Box(Modifier.height(200.dp)) {
                    FileNavigation(path, { path = null }, { BasicText(it) }) {
                        Form {
                            Spacer(Modifier.height(700.dp))
                            BasicText("Last file")
                        }
                    }
                }
            }
        }
        val last = compose.onNodeWithText("Last file")
        last.performScrollTo().assertIsDisplayed()
        compose.runOnIdle { motion = false }
        last.assertIsDisplayed()
        compose.runOnIdle { path = "main.kt" }
        compose.onNodeWithText("main.kt").assertIsDisplayed()
        compose.runOnIdle { path = null }
        last.assertIsDisplayed()
    }

    @Test fun filePreviewHonorsDirtyEditorThenPopsOnlyOneLayer() {
        var path by mutableStateOf<String?>("main.kt")
        var dirty by mutableStateOf(true)
        var prompted = false
        var drawerClosed = false
        compose.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            BackHandler { drawerClosed = true }
            Box(Modifier.fillMaxSize()) {
                FileNavigation(path, { path = null }, {
                    BackHandler(dirty) { prompted = true }
                    BasicText("Editor")
                }) { BasicText("Browser") }
            }
        }
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.runOnIdle {
            assertTrue(prompted)
            assertNotNull(path)
            dirty = false
        }
        drag()
        compose.runOnIdle { dispatcher.dispatchOnBackCancelled() }
        compose.onNodeWithText("Editor").assertIsDisplayed()
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.onNodeWithText("Browser").assertIsDisplayed()
        compose.runOnIdle { assertFalse(drawerClosed) }
    }
}
