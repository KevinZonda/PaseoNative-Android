package com.kevinzonda.paseo

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.design.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DesignControlsTest {
    @get:Rule val compose = createComposeRule()
    private var visible by mutableStateOf(true)

    @After fun disposeControls() {
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
    }

    @Test fun titleWhitespaceAndSwitchShareOneToggle() {
        var checked by mutableStateOf(false)
        val changes = mutableListOf<Boolean>()
        compose.setContent {
            if (visible) CompositionLocalProvider(LocalMotion provides false) {
                Column(Modifier.width(300.dp)) {
                    SwitchLine(I.Tune, "Test", checked) {
                        checked = it
                        changes += it
                    }
                }
            }
        }
        compose.onAllNodes(hasClickAction()).assertCountEquals(1)
        val row = compose.onNodeWithText("Test")
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)).assertIsOff()
        compose.onNodeWithText("Test", useUnmergedTree = true).performTouchInput { click() }
        row.assertIsOn().performTouchInput { click(center) }
        row.assertIsOff().performTouchInput { click(Offset(width * .86f, center.y)) }
        row.assertIsOn()
        compose.runOnIdle { assertEquals(listOf(true, false, true), changes) }
    }

    @Test fun disabledRemovalIsInertUntilSavingEnds() {
        var saving by mutableStateOf(true)
        var removed = 0
        compose.setContent {
            if (visible) Action(I.RemoveCircleOutline, "Remove", enabled = !saving) { removed++ }
        }
        val button = compose.onNodeWithContentDescription("Remove")
        compose.onNodeWithContentDescription("Remove", useUnmergedTree = true)
            .assertIsNotEnabled().assertWidthIsEqualTo(44.dp)
        button.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(0, removed)
            saving = false
        }
        button.assertIsEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, removed) }
    }

    @Test fun switchDragsAreDirectionalAndDoNotRepeatAsRowClicks() {
        val changes = mutableListOf<Int>()
        compose.setContent {
            if (visible) Column(Modifier.width(300.dp)) {
                // Independent tracks so a previous spring never masks the next input.
                repeat(4) { index ->
                    var checked by remember { mutableStateOf(index < 2) }
                    SwitchLine(I.Tune, "Setting $index", checked) {
                        checked = it
                        changes += index
                    }
                }
            }
        }
        fun row(index: Int) = compose.onNodeWithText("Setting $index")
        repeat(4) { index ->
            row(index).performTouchInput {
                val start = Offset(width * .81f, center.y)
                val end = Offset(width * .91f, center.y)
                down(if (index % 2 == 0) start else end)
                moveTo(if (index % 2 == 0) end else start, 250)
            }
            // COUI settles from the thumb's rendered position. A single batched swipe
            // delivers down, move and up in one frame without advancing Android's spring.
            android.os.SystemClock.sleep(300)
            row(index).performTouchInput { up() }
        }
        compose.waitUntil(3000) { changes.size >= 2 }
        row(0).assertIsOn()
        row(1).assertIsOff()
        row(2).assertIsOn()
        row(3).assertIsOff()
        compose.runOnIdle { assertEquals(listOf(1, 2), changes.sorted()) }
    }

    @Test fun staticSheetKeepsButtonBoundsStableAndHonorsDismissLock() {
        var locked by mutableStateOf(true)
        compose.setContent {
            if (visible) CompositionLocalProvider(LocalMotion provides false) {
                PaseoSheet({ visible = false }, "Test", dismissEnabled = !locked) {
                    Cta("Unlock") { locked = false }
                }
            }
        }
        val close = compose.onNode(hasText(ui("关闭")) or hasContentDescription(ui("关闭")))
        close.assertIsNotEnabled().performTouchInput { click() }
        val button = compose.onNodeWithText("Unlock")
        val text = compose.onNodeWithText("Unlock", useUnmergedTree = true)
        val bounds = text.fetchSemanticsNode().boundsInRoot
        button.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(150)
        assertEquals(bounds, text.fetchSemanticsNode().boundsInRoot)
        button.performTouchInput { up() }
        close.assertIsEnabled().performClick()
        button.assertDoesNotExist()
    }

    @Test fun scrollingCancelsPressedLine() {
        var tapped = 0
        compose.setContent {
            if (visible) Column(Modifier.height(210.dp).verticalScroll(rememberScrollState())) {
                repeat(12) { Line(I.Tune, "Row $it") { tapped++ } }
            }
        }
        compose.onNodeWithText("Row 1").performTouchInput { swipeUp() }
        compose.runOnIdle { assertEquals(0, tapped) }
    }
}
