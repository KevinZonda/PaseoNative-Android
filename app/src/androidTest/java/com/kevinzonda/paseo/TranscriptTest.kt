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
                            .clickable {
                                pin("group")
                                open = !open
                            })
                        if (open) Spacer(Modifier.height(700.dp))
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
}
