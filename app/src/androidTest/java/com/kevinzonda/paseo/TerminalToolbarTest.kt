package com.kevinzonda.paseo

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class TerminalToolbarTest {
    @get:Rule val compose = createComposeRule()

    @Test fun modeAndLockStayVisibleWhileReachingTheLastKeys() {
        var commandMode by mutableStateOf(true)
        var control by mutableStateOf(TerminalControl.Off)
        var visible by mutableStateOf(true)
        val sent = mutableListOf<String>()
        compose.setContent {
            if (visible) CompositionLocalProvider(LocalMotion provides false) {
                Box(Modifier.width(260.dp)) {
                    TerminalToolbar(commandMode, { commandMode = !commandMode }, control, { control = it }) {
                        sent.add(it)
                    }
                }
            }
        }
        val command = compose.onNodeWithContentDescription(ui("命令"))
        val ctrl = compose.onNodeWithText("Ctrl")
        command.assertIsSelected().performClick().assertIsNotSelected()
        ctrl.performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(TerminalControl.Locked, control) }
        compose.onNodeWithText("↵").performScrollTo().performClick()
        command.assertIsDisplayed()
        ctrl.assertIsDisplayed().assertIsSelected().performClick()
        compose.runOnIdle {
            assertEquals(TerminalControl.Off, control)
            assertEquals(listOf("\r"), sent)
            visible = false
        }
        compose.waitForIdle()
    }
}
