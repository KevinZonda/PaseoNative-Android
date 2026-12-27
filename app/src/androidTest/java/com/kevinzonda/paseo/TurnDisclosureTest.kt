package com.kevinzonda.paseo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TurnDisclosureTest {
    @get:Rule val compose = createComposeRule()

    private val entries = (0..41).map { i ->
        val type = when (i) {
            0 -> "user_message"
            41 -> "assistant_message"
            else -> "tool_call"
        }
        Entry("row-$i", json("type" to type, "text" to "Message $i"), "turn", i.toLong())
    }

    @Test fun reverseListKeepsSummaryInPlaceAcrossLargeChanges() {
        val atEnd = mutableListOf<Boolean>()
        lateinit var list: LazyListState
        compose.setContent {
            val turns = rememberTurnExpansion("agent")
            list = rememberLazyListState()
            val rows = streamRows(entries, ChatDisplay.Turns, expandedTurns = turns.keys).asReversed()
            val toggle = rememberTurnToggle(list, turns, rows, leadingItems = 1) { atEnd.add(!list.canScrollBackward) }
            LazyColumn(
                Modifier.size(310.dp, 380.dp), state = list, reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item("newer") { Spacer(Modifier.height(150.dp)) }
                items(rows, key = { it.id }) { row ->
                    BasicText(row.id, Modifier.height(42.dp).clickable { toggle(row) })
                }
                item("older") { Spacer(Modifier.height(600.dp)) }
            }
        }
        val key = "turn-summary:row-41"
        fun offset() = compose.runOnIdle {
            val visible = list.layoutInfo.visibleItemsInfo
            checkNotNull(visible.firstOrNull { it.key == key }) {
                "Summary not visible after $atEnd. Visible rows: ${visible.map { it.key to it.offset }}"
            }.offset
        }
        val y = offset()
        repeat(4) {
            compose.onNodeWithText(key).performClick()
            compose.waitForIdle()
            assertEquals(y, offset())
        }
        compose.runOnIdle { assertEquals(listOf(false, true, false, true), atEnd) }
    }

    @Test fun searchRevealsOnlyTheRequestedTurnAndFindsTheOriginalCall() {
        val turns = TurnExpansion()
        fun rows() = streamRows(entries, ChatDisplay.Turns, expandedTurns = turns.keys)
        val folded = rows().single { it.containsId("row-32") }
        assertFalse(turns.reveal(folded, folded.id))
        assertTrue(turns.reveal(folded, "row-32"))
        val found = rows().single { it.containsId("row-32") }
        assertEquals("row-32", found.id)
        assertFalse(turns.reveal(found, "row-32"))
        val panel = ToolInspector(inline = false)
        panel.reveal(rows(), "row-32")
        assertEquals("row-32", panel.visibleCallId)
    }
}
