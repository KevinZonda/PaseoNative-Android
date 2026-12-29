package com.kevinzonda.paseo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.preference.ChatDisplay
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.protocol.opening
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.chat.*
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

    @Test fun adjacentLaunchesShareSpacingOnlyWithinOneTurnAndStayClickable() {
        fun launch(id: String, seq: Long, turn: String, kind: String) = Entry(
            id, json("type" to "tool_call", "status" to "completed", "name" to kind,
                "detail" to json("type" to kind, "description" to id)), turn, seq,
        )
        val rows = streamRows(listOf(
            entries.first(),
            launch("alpha", 1, "turn", "sub_agent"),
            launch("beta", 2, "turn", "spawn_agent"),
            launch("gamma", 3, "next", "sub_agent"),
            entries.last().copy(turn = "next"),
        )).asReversed()
        val opened = mutableListOf<String>()
        compose.setContent {
            val turns = rememberTurnExpansion("launches")
            LazyColumn(reverseLayout = true) {
                turnItems(rows, turns, spacing = 14.dp) { row ->
                    if (row.type == "tool_call") {
                        StreamToolGroup(row.entries, true, "", { opened.add(it.id) }) {}
                    } else BasicText(row.id)
                }
            }
        }
        fun node(id: String) = compose.onNodeWithText(id, substring = true)
        fun bounds(id: String) = node(id).fetchSemanticsNode().boundsInRoot
        fun gap(a: String, b: String) = bounds(b).top - bounds(a).bottom
        val normal = with(compose.density) { 14.dp.roundToPx().toFloat() }
        assertEquals(normal, gap("row-0", "alpha"), 0.5f)
        assertEquals(0f, gap("alpha", "beta"), 0.5f)
        assertEquals(normal, gap("beta", "gamma"), 0.5f)
        assertEquals(normal, gap("gamma", "row-41"), 0.5f)
        node("alpha").performClick()
        node("beta").performClick()
        compose.runOnIdle { assertEquals(listOf("alpha", "beta"), opened) }
    }

    @Test fun toolsAndLaunchesShareSpacingInBothTranscripts() {
        val source = listOf(
            entries.first(), entries[1], entries[2],
            entries[3].copy(item = json("type" to "tool_call", "name" to "spawn_agent")),
            entries[4],
            entries[5].copy(item = json("type" to "tool_call", "name" to "request_user_input")),
            entries[6], entries.last(),
        )
        var display by mutableStateOf(ChatDisplay.Grouped)
        compose.setContent {
            val turns = rememberTurnExpansion("tools")
            val rows = streamRows(source, display).asReversed()
            val spacing = if (display == ChatDisplay.Grouped) 12.dp else 14.dp
            LazyColumn(reverseLayout = true) {
                turnItems(rows, turns, spacing) { row -> BasicText(row.id, Modifier.height(42.dp)) }
            }
        }
        fun bounds(i: Int) = compose.onNodeWithText("row-$i").fetchSemanticsNode().boundsInRoot
        fun checkGap(a: Int, b: Int, dp: Int) {
            val expected = with(compose.density) { dp.dp.roundToPx().toFloat() }
            assertEquals("Gap between $a and $b", expected, bounds(b).top - bounds(a).bottom, .5f)
        }
        // A two-call group, a launch, then a single tool, as in the child sheet.
        compose.onNodeWithText("row-2").assertDoesNotExist()
        checkGap(0, 1, 12)
        checkGap(1, 3, 0)
        checkGap(3, 4, 0)
        checkGap(4, 5, 12)
        checkGap(5, 6, 12)
        checkGap(6, 41, 12)

        compose.runOnIdle { display = ChatDisplay.Full }
        checkGap(0, 1, 14)
        checkGap(1, 2, 0)
        checkGap(2, 3, 0)
        checkGap(3, 4, 0)
        checkGap(6, 41, 14)
    }

    @Test fun reverseListKeepsSummaryInPlaceAcrossLargeChanges() {
        val atEnd = mutableListOf<Boolean>()
        lateinit var list: LazyListState
        compose.setContent {
            val turns = rememberTurnExpansion("agent")
            list = rememberLazyListState()
            val rows = turns.visibleRows(streamRows(entries, ChatDisplay.Turns, expandedTurns = turns.keys).asReversed())
            val toggle = rememberTurnToggle(list, turns, rows, leadingItems = 1) { atEnd.add(!list.canScrollBackward) }
            LazyColumn(
                Modifier.size(310.dp, 380.dp), state = list, reverseLayout = true,
                verticalArrangement = Arrangement.Top,
            ) {
                item("newer") { Spacer(Modifier.height(162.dp)) }
                turnItems(rows, turns, spacing = 12.dp) { row ->
                    BasicText(row.id, Modifier.height(42.dp).clickable { toggle(row) })
                }
                item("older") { Spacer(Modifier.height(612.dp)) }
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

    private val positions = mutableListOf<Float>()
    private val motion = mutableStateOf(true)
    private val summary get() = compose.onNodeWithText("turn-summary:row-41")
    private val reply get() = compose.onNodeWithText("row-41")
    private val reflows = mutableListOf<String>()

    // Model the real first turn. A short thread initially fits the viewport. With newer
    // messages below, a stale scroll offset can survive the collapse and accumulate.
    private fun showTurn(long: Boolean, newer: Boolean = false) {
        val source = if (!long) entries.take(3) + entries.last() else entries.mapIndexed { index, entry ->
            if (index % 2 == 0) entry
            else entry.copy(item = json("type" to "assistant_message", "text" to entry.text))
        }
        compose.setContent {
            CompositionLocalProvider(LocalMotion provides motion.value, LocalDensity provides Density(1f)) {
                val turns = rememberTurnExpansion("agent")
                val list = rememberLazyListState(if (newer) 2 else 0)
                val rows = turns.visibleRows(streamRows(source, ChatDisplay.Turns, expandedTurns = turns.keys).asReversed())
                val toggle = rememberTurnToggle(list, turns, rows, leadingItems = if (newer) 1 else 0) {}
                LazyColumn(
                    Modifier.size(340.dp, 720.dp), state = list, reverseLayout = true,
                    contentPadding = PaddingValues(18.dp, 110.dp, 18.dp, 132.dp),
                    verticalArrangement = Arrangement.Top,
                ) {
                    if (newer) item("later") { Spacer(Modifier.height(800.dp)) }
                    turnItems(rows, turns, spacing = 14.dp) { row ->
                        when {
                            row.turnSummary != null -> BasicText(
                                row.id, Modifier.fillMaxWidth().height(42.dp)
                                    .onGloballyPositioned { positions += it.positionInRoot().y }
                                    .clickable { toggle(row) },
                            )
                            row.type == "user_message" -> Spacer(Modifier.height(118.dp))
                            long && row.type == "assistant_message" -> {
                                // RichMarkdown first measures a one-line placeholder. Four
                                // newly mounted rows then add about 92dp inside the viewport.
                                var parsed by remember(row.id) { mutableStateOf(false) }
                                val beforeReflow by rememberUpdatedState(LocalBeforeTurnReflow.current)
                                LaunchedEffect(row.id) {
                                    repeat(4) { withFrameNanos {} }
                                    beforeReflow()
                                    parsed = true
                                    reflows += row.id
                                }
                                BasicText(row.id, Modifier.height(if (parsed) 46.dp else 23.dp))
                            }
                            else -> BasicText(row.id, Modifier.height(if (row.id == "row-1") 28.dp else 48.dp))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle {
            val rest = positions.last()
            positions.clear()
            positions.add(rest)
            reflows.clear()
        }
    }

    private fun checkAnchor() = compose.runOnIdle {
        assertTrue("Summary moved during layout: $positions", positions.max() - positions.min() <= 1f)
    }

    @Test fun expandingAcrossViewportAndBackKeepsOriginalTouchTarget() = checkRepeatedReflow(newer = false)

    @Test fun readingOlderTurnDoesNotDriftWhenNestedMessagesReflow() = checkRepeatedReflow(newer = true)

    private fun checkRepeatedReflow(newer: Boolean) {
        showTurn(long = true, newer = newer)
        repeat(3) {
            summary.performTouchInput { click() }
            compose.onNodeWithText("row-1").assertIsDisplayed()
            checkAnchor()
            summary.performTouchInput { click() }
            compose.onNodeWithText("row-1").assertDoesNotExist()
            reply.assertIsDisplayed()
            checkAnchor()
        }
        compose.runOnIdle { assertTrue("Expected nested reflows: $reflows", "row-1" in reflows) }
    }

    @Test fun followingReplyMovesDuringBothTransitionsAndCanReverseMidway() {
        showTurn(long = false)
        compose.mainClock.autoAdvance = false
        fun after(ms: Long): Float {
            compose.mainClock.advanceTimeBy(ms)
            compose.waitForIdle()
            checkAnchor()
            return reply.getUnclippedBoundsInRoot().top.value
        }
        val closed = after(16)
        summary.performClick()
        val opening = after(96)
        val open = after(360)
        assertTrue("Reply jumped: $closed, $opening, $open", closed < opening && opening < open)
        summary.performClick()
        val closing = after(96)
        assertTrue("Reply snapped shut: $open, $closing, $closed", closed < closing && closing < open)
        summary.performClick()
        assertEquals(open, after(360), .5f)
        summary.performClick()
        assertEquals(closed, after(360), .5f)
        compose.runOnIdle { motion.value = false }
        summary.performClick()
        assertEquals(open, after(48), .5f)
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
