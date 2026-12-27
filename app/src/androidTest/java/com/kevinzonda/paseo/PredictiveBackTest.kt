package com.kevinzonda.paseo

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
