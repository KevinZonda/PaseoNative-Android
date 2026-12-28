package com.kevinzonda.paseo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.protocol.opening
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.chat.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TranscriptTest {
    @get:Rule val compose = createComposeRule()

    @Test fun outsideTapDismissesSelectionAndStillInvokesItsTarget() {
        val selection = SelectionState()
        var clicks = 0
        compose.setContent {
            TranscriptBox(Modifier.fillMaxSize()) {
                Column {
                    TranscriptSelection(state = selection) {
                        BasicText("selectable", Modifier.testTag("message"))
                    }
                    Spacer(Modifier.size(72.dp).testTag("blank"))
                    BasicText("command", Modifier.testTag("action").clickable { clicks++ })
                }
            }
        }
        fun select() {
            compose.onNodeWithTag("message").performTouchInput { longClick() }
            compose.runOnIdle { assertTrue(selection.selectedTexts.isNotEmpty()) }
        }
        select()
        compose.onNodeWithTag("blank").performTouchInput { click() }
        compose.runOnIdle { assertTrue(selection.selectedTexts.isEmpty()) }
        select()
        compose.onNodeWithTag("action").performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, clicks)
            assertTrue(selection.selectedTexts.isEmpty())
        }
    }

    @Test fun disclosureStaysFixedEvenWhenOutputExceedsViewport() {
        val positions = mutableListOf<Float>()
        val atBottom = mutableListOf<Boolean>()
        compose.setContent {
            val list = rememberLazyListState()
            val pin = rememberTranscriptPin(list) {
                atBottom.add(!list.canScrollBackward)
            }
            LazyColumn(
                Modifier.size(260.dp, 350.dp),
                state = list,
                reverseLayout = true,
                contentPadding = PaddingValues(top = 18.dp, bottom = 70.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp, androidx.compose.ui.Alignment.Top),
            ) {
                item { Spacer(Modifier.height(100.dp)) }
                item(key = "group") {
                    var open by remember { mutableStateOf(false) }
                    Column {
                        BasicText("command", Modifier.height(48.dp).testTag("command")
                            .onGloballyPositioned { positions.add(it.positionInRoot().y) }
                            .clickable { open = !open })
                        TranscriptDetails(open, { pin("group", it) }) {
                            Spacer(Modifier.height(6000.dp))
                        }
                    }
                }
                item { Spacer(Modifier.height(600.dp)) }
            }
        }
        repeat(4) {
            compose.onNodeWithTag("command").performTouchInput { click() }
            compose.waitForIdle()
        }
        compose.runOnIdle {
            assertEquals(listOf(false, true, false, true), atBottom)
            assertTrue("Unexpected header movement $positions", positions.distinct().size == 1)
        }
    }

    @Test fun commandsMoveFollowingRowsThroughoutCollapseAndCanReverse() {
        val tools = listOf("echo first", "echo second").mapIndexed { index, cmd ->
            Entry("tool:$index", json(
                "type" to "tool_call", "status" to "completed",
                "detail" to json("type" to "shell", "command" to cmd),
            ), "turn", index.toLong())
        }
        val motion = mutableStateOf(true)
        val mounted = mutableStateOf(true)
        compose.setContent {
            if (!mounted.value) return@setContent
            val list = rememberLazyListState()
            val pin = rememberTranscriptPin(list) {}
            CompositionLocalProvider(LocalMotion provides motion.value) {
                LazyColumn(Modifier.size(310.dp, 400.dp), state = list, reverseLayout = true) {
                    item { Spacer(Modifier.height(245.dp)) }
                    item { BasicText("after", Modifier.height(25.dp).testTag("after")) }
                    item(key = "group") {
                        StreamToolGroup(tools, true, "", null) { pin("group", it) }
                    }
                    item { Spacer(Modifier.height(600.dp)) }
                }
            }
        }
        val group = compose.onNodeWithText(toolSummary(tools))
        val command = compose.onNode(hasText("echo first") and hasClickAction())
        fun top(node: SemanticsNodeInteraction) = node.getUnclippedBoundsInRoot().top.value
        val header = top(group)
        compose.mainClock.autoAdvance = false
        fun after(ms: Long): Float {
            compose.mainClock.advanceTimeBy(ms)
            compose.waitForIdle()
            assertEquals(header, top(group), .5f)
            return top(compose.onNodeWithTag("after"))
        }
        val closed = after(16)
        group.performClick()
        val opening = after(96)
        val open = after(300)
        assertTrue(closed < opening && opening < open)
        command.performClick()
        val details = after(300)
        command.performClick()
        val shrinking = after(96)
        assertTrue(open < shrinking && shrinking < details)
        command.performClick()
        assertEquals(details, after(300), .5f)
        group.performClick()
        val closing = after(96)
        assertTrue(closed < closing && closing < details)
        assertEquals(closed, after(300), .5f)
        compose.runOnIdle { motion.value = false }
        group.performClick()
        assertEquals(open, after(48), .5f)
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { mounted.value = false }
        compose.waitForIdle()
    }
}
