package com.kevinzonda.paseo

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.TerminalCapturePage
import com.kevinzonda.paseo.feature.terminal.TerminalCaptureText
import com.kevinzonda.paseo.feature.terminal.TerminalChoices
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TerminalInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun identicalTerminalsAreSelectedById() {
        val terminals = listOf("a", "b").map { json("id" to it, "title" to "shell", "cwd" to "/") }
        var current by mutableStateOf("b")
        compose.setContent {
            TerminalChoices(terminals, current) { current = it.id }
        }
        val rows = compose.onAllNodesWithText("shell")
        rows[1].assertIsSelected()
        rows[0].assertIsNotSelected().performClick()
        rows[0].assertIsSelected()
        rows[1].assertIsNotSelected()
        compose.runOnIdle { assertEquals("a", current) }
    }

    @Test fun latestOpensAtBottomAndHistoryRestoresItsScrollPosition() {
        val latest = TerminalCapturePage(500, 999, 1000, (500..999).joinToString("\n"))
        val older = TerminalCapturePage(0, 499, 1000, (0..499).joinToString("\n"))
        var page by mutableStateOf(latest)
        compose.setContent {
            TerminalCaptureText(page, rememberSaveableStateHolder())
        }
        val axis = SemanticsProperties.VerticalScrollAxisRange
        fun output() = compose.onNode(SemanticsMatcher.keyIsDefined(axis), useUnmergedTree = true)
        fun position() = output().fetchSemanticsNode().config[axis]
        val tail = position()
        assertTrue(tail.maxValue() > 0f)
        assertEquals(tail.maxValue(), tail.value(), 0f)
        compose.runOnIdle { page = older }
        assertEquals(0f, position().value(), 0f)
        output().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 200f) }
        compose.waitForIdle()
        val saved = position().value()
        assertTrue(saved > 0f)
        compose.runOnIdle { page = latest }
        compose.waitForIdle()
        compose.runOnIdle { page = older }
        assertEquals(saved, position().value(), 0f)
    }
}
