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
        button.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(0, removed)
            saving = false
        }
        button.assertIsEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, removed) }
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
