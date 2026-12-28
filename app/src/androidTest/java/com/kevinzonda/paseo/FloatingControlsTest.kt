package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.design.FloatingAction
import com.kevinzonda.paseo.design.FloatingVisibility
import com.kevinzonda.paseo.design.I
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.files.DownloadStatus
import com.kevinzonda.paseo.feature.files.FileDownload
import com.kevinzonda.paseo.feature.media.MediaPreviewHeader
import kotlin.math.abs
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FloatingControlsTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)
    private var visible by mutableStateOf(true)
    private var clicks = 0

    @After fun dispose() {
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    private fun showButton(motion: Boolean) {
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides motion) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    FloatingVisibility(visible, edge = Alignment.CenterVertically) {
                        FloatingAction(
                            I.PlayArrow, "play",
                            Modifier.size(56.dp).testTag("surface").background(Color.Black, CircleShape),
                            Color.White,
                        ) { clicks++ }
                    }
                }
            }
        }
    }

    @Test fun pressSpringsBackInsideStableTargetAndDragCancelsPlayback() {
        showButton(true)
        val button = compose.onNodeWithTag("surface")
        val icon = compose.onNodeWithContentDescription("play", useUnmergedTree = true)
        val target = button.fetchSemanticsNode().boundsInRoot
        fun width() = icon.fetchSemanticsNode().boundsInRoot.width
        val rest = width()
        button.performTouchInput { down(center) }
        compose.waitUntil(3000) { abs(width() - rest) > 1f }
        assertEquals(target, button.fetchSemanticsNode().boundsInRoot)
        button.performTouchInput { moveBy(Offset(0f, height * .4f)); moveTo(center); up() }
        compose.waitUntil(3000) { abs(width() - rest) < 1f }
        compose.runOnIdle { assertEquals(0, clicks) }
        button.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun previewHeaderSlidesAndCannotBeTappedDuringExit() {
        visible = false
        compose.setContent {
            if (mounted) Box(Modifier.fillMaxSize()) {
                MediaPreviewHeader("preview", { clicks++ }, visible = visible)
            }
        }
        val back = compose.onNodeWithContentDescription(ui("返回"))
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { visible = true }
        compose.mainClock.advanceTimeBy(48)
        val entering = back.fetchSemanticsNode().boundsInRoot
        compose.mainClock.advanceTimeBy(1000)
        val rest = back.fetchSemanticsNode().boundsInRoot
        assertTrue(entering.center.y < rest.center.y && entering.width < rest.width)
        compose.runOnIdle { visible = false }
        compose.mainClock.advanceTimeBy(48)
        back.assertDoesNotExist()
        compose.onRoot().performTouchInput { click(rest.center) }
        compose.mainClock.advanceTimeBy(300)
        compose.runOnIdle { assertEquals(0, clicks) }
    }

    @Test fun reducedMotionKeepsSurfaceStillAndClickable() {
        showButton(false)
        val button = compose.onNodeWithTag("surface")
        val icon = compose.onNodeWithContentDescription("play", useUnmergedTree = true)
        val rest = icon.fetchSemanticsNode().boundsInRoot
        button.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(200)
        assertEquals(rest, icon.fetchSemanticsNode().boundsInRoot)
        button.performTouchInput { up() }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun progressChangesDoNotRestartEntranceOrCancelTheWrongDownload() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val task = FileDownload("test", Job())
        compose.setContent {
            if (mounted) Box(Modifier.fillMaxSize()) {
                DownloadStatus(model, Modifier.align(Alignment.BottomCenter))
            }
        }
        val cancel = compose.onNodeWithContentDescription(ui("取消下载"))
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { model.download = task }
        compose.mainClock.advanceTimeBy(48)
        val entering = cancel.fetchSemanticsNode().boundsInRoot
        compose.mainClock.advanceTimeBy(1000)
        val rest = cancel.fetchSemanticsNode().boundsInRoot
        assertTrue(entering.center.y > rest.center.y)
        compose.runOnIdle { task.percent = 75 }
        compose.mainClock.advanceTimeBy(48)
        assertEquals(rest, cancel.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { model.download = null }
        compose.mainClock.advanceTimeBy(48)
        cancel.assertDoesNotExist()
        compose.onRoot().performTouchInput { click(rest.center) }
        val next = FileDownload("next", Job())
        compose.runOnIdle { model.download = next }
        compose.mainClock.autoAdvance = true
        cancel.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertTrue(task.job.isActive)
            assertTrue(next.job.isCancelled)
            task.job.cancel()
        }
    }
}
