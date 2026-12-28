package com.kevinzonda.paseo

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.terminal.TerminalControl
import com.kevinzonda.paseo.feature.terminal.TerminalToolbar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TerminalToolbarTest {
    @get:Rule val compose = createComposeRule()

    private var visible by mutableStateOf(true)

    @org.junit.After fun dismissToolbar() {
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
    }

    @Test fun largeTextKeepsDistinctActionsAndEveryKeyReachableInNarrowPanes() {
        var width by mutableStateOf(320.dp)
        val sent = mutableListOf<String>()
        compose.setContent {
            if (visible) CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalMotion provides false,
            ) {
                Box(Modifier.width(width)) {
                    TerminalToolbar(false, {}, TerminalControl.Locked, {}) { sent.add(it) }
                }
            }
        }
        fun checkKey(key: SemanticsNodeInteraction, scroll: Boolean = false) {
            if (scroll) {
                // performScrollTo retries indefinitely when the target is at a clamped edge.
                // Request one scroll towards the viewport centre and verify the actual hit area.
                val strip = compose.onNode(hasScrollAction())
                val viewport = strip.fetchSemanticsNode().boundsInRoot
                val target = key.fetchSemanticsNode()
                val dx = target.positionInRoot.x + target.size.width / 2f - viewport.center.x
                strip.performSemanticsAction(SemanticsActions.ScrollBy) { it(dx, 0f) }
                compose.waitForIdle()
            }
            val bounds = key.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("Clipped key: $bounds", bounds.width >= 48f && bounds.height >= 48f)
        }
        val interrupt = compose.onNodeWithContentDescription(ui("中断"))
        val enter = compose.onNodeWithContentDescription(ui("回车"))
        val arrows = listOf("Esc", "Tab", "←", "↑", "↓", "→")
        for (label in arrows) {
            checkKey(compose.onNodeWithText(label))
            checkKey(interrupt)
            checkKey(enter)
        }
        val gap = enter.fetchSemanticsNode().boundsInRoot.left - interrupt.fetchSemanticsNode().boundsInRoot.right
        assertTrue(gap >= 8f)
        interrupt.performTouchInput { click() }
        enter.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(listOf("\u0003", "\r"), sent)
            width = 180.dp
        }
        for (label in arrows + listOf("^C", "↵", "Ctrl")) {
            checkKey(compose.onNodeWithText(label), scroll = true)
        }
        checkKey(compose.onNodeWithContentDescription(ui("命令")), scroll = true)
    }

    @Test fun directNavigationKeysAreFullyVisibleAtPhoneWidth() {
        compose.setContent {
            if (visible) CompositionLocalProvider(LocalDensity provides Density(1f), LocalMotion provides false) {
                Box(Modifier.width(360.dp)) {
                    TerminalToolbar(false, {}, TerminalControl.Off, {}) {}
                }
            }
        }
        for (key in listOf("Esc", "Tab", "←", "↑", "↓", "→", "^C", "↵")) {
            val node = compose.onNodeWithText(key).assertIsDisplayed().fetchSemanticsNode()
            assertEquals(key, node.size.width.toFloat(), node.boundsInRoot.width, 0.5f)
        }
    }

    @Test fun commandAndInputModeFollowTheirHostAndTerminal() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as android.app.Application
        val first = uuid()
        val second = uuid()
        compose.setContent { if (visible) Box(Modifier.width(1.dp)) }
        compose.runOnIdle {
            val tabs = PaseoModel(app).tabs
            tabs.attach(first)
            tabs.command("one", "pwd")
            tabs.commandMode("one", false)
            assertTrue(tabs.commandMode("two"))
            tabs.detach()
            tabs.attach(second)
            assertTrue(tabs.commandMode("one"))
            assertEquals("", tabs.command("one"))
            tabs.detach()
            tabs.attach(first)
            assertTrue(!tabs.commandMode("one"))
            assertEquals("pwd", tabs.command("one"))
            tabs.forgetCommands(first)
            assertTrue(tabs.commandMode("one"))
            assertEquals("", tabs.command("one"))
            tabs.detach()
        }
    }

    @Test fun commandModeLabelsAndDisablesEnterUntilTheDraftCanBeSubmitted() {
        var canSubmit by mutableStateOf(false)
        val sent = mutableListOf<String>()
        compose.setContent {
            if (visible) CompositionLocalProvider(LocalMotion provides false, LocalDensity provides Density(1f)) {
                Box(Modifier.width(320.dp)) {
                    TerminalToolbar(true, {}, TerminalControl.Off, {}, canSubmit = canSubmit) { sent.add(it) }
                }
            }
        }
        val enter = compose.onNodeWithContentDescription(ui("发送命令"))
        enter.assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertTrue(sent.isEmpty())
            canSubmit = true
        }
        enter.assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(listOf("\r"), sent)
            visible = false
        }
        compose.waitForIdle()
    }

    @Test fun modeAndLockStayVisibleWhileReachingTheLastKeys() {
        var commandMode by mutableStateOf(true)
        var control by mutableStateOf(TerminalControl.Off)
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
        command.assertIsSelected()
        compose.onNodeWithText("↑").assertDoesNotExist()
        compose.onNodeWithContentDescription(ui("终端")).performClick().assertIsSelected()
        command.assertIsNotSelected()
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
