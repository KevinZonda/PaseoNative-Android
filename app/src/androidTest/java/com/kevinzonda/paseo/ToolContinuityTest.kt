package com.kevinzonda.paseo

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.chat.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ToolContinuityTest {
    @get:Rule val compose = createComposeRule()

    private fun read(id: Long, status: String, updated: Long) = Entry(
        "tool:$id",
        streamItem(json("seqEnd" to updated, "item" to json(
            "type" to "tool_call", "status" to status,
            "detail" to json("type" to "read", "path" to "/work/file-$id.kt"),
        ))),
        "turn", id,
    )

    @Test fun inlineReaderKeepsExpandedOutputWhenNextCallJoins() {
        var mounted by mutableStateOf(true)
        val first = read(1, "completed", 1)
        first.item.obj("detail").put("content", (1..58).joinToString("\n") { "log-$it" })
        var calls by mutableStateOf(listOf(first))
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalMotion provides false) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    StreamToolGroup(calls, true, "", null) {}
                }
            }
        }
        compose.onNode(hasText("file-1.kt", substring = true) and hasClickAction()).performClick()
        compose.onNodeWithText(ui("展开全部 {0} 行", displayCount(58))).performScrollTo().performClick()
        compose.onNodeWithText("log-58").assertExists()
        compose.runOnIdle { calls = calls + read(2, "running", 2) }
        compose.onNodeWithText("log-58").assertExists()
        compose.onNodeWithText("${ToolKind.Read.label}  file-2.kt").assertExists()
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun handoffUsesLastCompletionEvenWhenThatToolStartedFirst() {
        compose.mainClock.autoAdvance = false
        val second = read(2, "failed", 3)
        var calls by mutableStateOf(listOf(read(1, "running", 1), second))
        compose.setContent {
            CompositionLocalProvider(LocalMotion provides true) {
                StreamToolGroup(calls, true, "", null) {}
            }
        }
        val header = compose.onNodeWithText(toolSummary(calls))
        fun height(ms: Long): Float {
            compose.mainClock.advanceTimeBy(ms)
            return header.fetchSemanticsNode().boundsInRoot.height
        }
        val running = height(128)
        calls = listOf(read(1, "completed", 4), second)
        assertEquals(running, height(128), 0f)
        assertTrue(height(256) < running)
        calls = listOf(read(1, "running", 5), read(2, "completed", 6))
        assertEquals(running, height(128), 0f)
        calls = listOf(read(1, "failed", 7), read(2, "completed", 6))
        assertTrue(height(128) < running)
    }
}
