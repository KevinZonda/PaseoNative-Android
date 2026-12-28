package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.preference.ChatDisplay
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.feature.chat.*
import org.junit.Assert.*
import org.junit.Test

class TurnProjectionTest {
    private fun row(seq: Int, type: String, turn: String = "a", message: String = "m$seq") =
        Entry(
            "seq:$seq",
            json("type" to type, "text" to "Text $seq", "messageId" to message),
            turn,
            seq.toLong(),
        )

    private fun call(
        seq: Int,
        name: String = "shell",
        status: String = "completed",
        turn: String = "a",
    ) = Entry(
        "tool:$seq",
        json("type" to "tool_call", "callId" to "$seq", "name" to name, "status" to status),
        turn,
        seq.toLong(),
    )

    private val prompt = row(1, "user_message")
    private val tools = listOf(call(2), call(3, status = "failed"))
    private val progress = row(4, "assistant_message")
    private val answer = row(5, "assistant_message")
    private val turn = listOf(prompt) + tools + progress + answer

    @Test
    fun fullAndGroupedKeepTheSameFooterAndLiveTurnsUseGroupedRows() {
        val grouped = streamRows(turn)
        val full = streamRows(turn, ChatDisplay.Full)
        assertEquals(grouped, streamRows(turn, ChatDisplay.Grouped))
        assertEquals(grouped, streamRows(turn, ChatDisplay.Turns, running = true))
        assertEquals(listOf(1, 2, 1, 1), grouped.map { it.entries.size })
        assertEquals(turn, full.map { it.entries.single() })
        assertEquals(grouped.last().footer, full.single { it.footer != null }.footer)
    }

    @Test
    fun foldedAndExpandedRowsResolveEachAnchorOnceAndCopyOnlyVisibleReplies() {
        val folded = streamRows(turn, ChatDisplay.Turns)
        val summary = folded[1].turnSummary!!
        assertFalse(summary.expanded)
        assertEquals(tools, summary.tools)
        assertEquals(listOf("user_message", "turn_summary", "assistant_message"), folded.map { it.type })
        assertEquals("Text 5", folded.last().footer!!.replyCopyText())
        assertEquals(folded[1], folded.single { it.containsId("tool:3") })
        assertEquals(folded[1], folded.single { it.containsId(progress.id) })

        val expanded = streamRows(turn, ChatDisplay.Turns, expandedTurns = setOf(summary.key))
        assertTrue(expanded[1].turnSummary!!.expanded)
        assertEquals(folded[1].id, expanded[1].id)
        assertEquals(turn, expanded.filter { it.turnSummary == null }.map { it.entries.single() })
        assertEquals(tools + progress, expanded.filter { it.nested }.map { it.entries.single() })
        assertEquals("Text 4\n\nText 5", expanded.last().footer!!.replyCopyText())
        for (entry in turn) {
            assertEquals(entry.id, expanded.single { it.containsId(entry.id) }.id)
            assertEquals(1, folded.count { it.containsId(entry.id) })
        }
    }

    @Test
    fun pendingOrNewAgentTurnDoesNotReopenUnstampedHistory() {
        val pending = json("status" to "running", "nextTurnPending" to true)
        val next = json("status" to "running", "activeTurn" to json("turnId" to "b"))
        for (agent in listOf(pending, next)) {
            val running = agent.activeTurnMatches(answer, null)
            assertFalse(running)
            for (display in ChatDisplay.entries) {
                val rows = streamRows(turn, display, running)
                assertEquals(streamRows(turn, display), rows)
                assertNotNull(rows.last().settledFooter(running))
            }
        }

        val reply = row(7, "assistant_message", "b")
        val running = next.activeTurnMatches(reply, answer.id)
        assertTrue(running)
        val rows = streamRows(turn + row(6, "user_message", "b") + reply, ChatDisplay.Turns, running)
        assertEquals(answer.id, rows.single { it.turnSummary != null }.turnSummary!!.key)
        assertNotNull(rows.single { it.id == answer.id }.settledFooter(running))
        assertNull(rows.last().settledFooter(running))
    }

    @Test
    fun missingTurnIdsPreserveIdleTailWithoutFreezingNewOrAlreadyLiveReplies() {
        val legacy = json("status" to "running")
        val next = json("activeTurn" to json("turnId" to "b"))
        assertFalse(legacy.activeTurnMatches(null, null))
        assertFalse(legacy.activeTurnMatches(answer, answer.id))
        assertFalse(next.activeTurnMatches(answer.copy(turn = ""), answer.id))
        assertTrue(legacy.activeTurnMatches(answer, null))
        assertTrue(legacy.activeTurnMatches(row(7, "assistant_message", ""), answer.id))
        assertTrue(next.activeTurnMatches(row(7, "assistant_message", ""), answer.id))
    }

    @Test
    fun steeringSplitsSharedTurnIdsAndAnOpenTailDoesNotUnfoldPreviousWork() {
        val second = listOf(row(6, "user_message"), call(7), row(8, "assistant_message"))
        val rows = streamRows(turn + second, ChatDisplay.Turns)
        val keys = rows.mapNotNull { it.turnSummary?.key }
        assertEquals(2, keys.distinct().size)
        val live = streamRows(turn + second, ChatDisplay.Turns, running = true)
        assertEquals(listOf(keys.first()), live.mapNotNull { it.turnSummary?.key })
        assertEquals(second, live.takeLast(3).flatMap { it.entries })
        val expanded = streamRows(turn + second, ChatDisplay.Turns, expandedTurns = setOf(keys.last()))
        assertEquals(listOf(false, true), expanded.mapNotNull { it.turnSummary?.expanded })
    }

    @Test
    fun failedOrCanceledTurnStaysOpenButAFailedCommandAloneDoesNotPreventFolding() {
        for (status in listOf("turn_failed", "turn_canceled", "turn_completed")) {
            val entries = turn.toMutableList()
            streamTurnEvent(entries, json("type" to status, "turnId" to "a"), "")
            val rows = streamRows(entries, ChatDisplay.Turns, running = true)
            assertEquals(status, rows.last().footer!!.status)
            if (status == "turn_completed") assertEquals(tools, rows[1].turnSummary!!.tools)
            else assertEquals(streamRows(entries), rows)
        }
    }

    @Test
    fun noFinalAnswerRunningToolOrAnOpenDisclosureKeepsTheGroup() {
        for (entries in listOf(
            listOf(prompt) + tools,
            listOf(prompt, call(2, status = "executing"), answer),
            listOf(prompt, row(2, "reasoning"), answer),
            listOf(prompt, progress, answer.copy(text = "")),
        )) assertEquals(streamRows(entries), streamRows(entries, ChatDisplay.Turns))
        assertEquals(
            streamRows(turn),
            streamRows(turn, ChatDisplay.Turns, unfoldedCallIds = setOf("tool:3")),
        )
        val expanded = setOf(streamRows(turn, ChatDisplay.Turns)[1].turnSummary!!.key)
        assertEquals(
            streamRows(turn, ChatDisplay.Turns, expandedTurns = expanded),
            streamRows(
                turn,
                ChatDisplay.Turns,
                expandedTurns = expanded,
                unfoldedCallIds = setOf("tool:3"),
            ),
        )
    }

    @Test
    fun importantRowsStayVisibleAndOutsideTheToolSummary() {
        val visible = listOf(
            row(6, "error"),
            row(7, "notification"),
            call(8, "request_user_input_async"),
            call(9, "spawn_agent"),
            call(10, "agent_errored"),
            row(11, "compaction"),
            row(12, "provider_switch"),
            row(13, "plugin"),
        )
        val entries = listOf(prompt) + tools + visible + row(14, "assistant_message")
        val folded = streamRows(entries, ChatDisplay.Turns)
        assertEquals(tools, folded[1].turnSummary!!.tools)
        assertEquals(visible, folded.drop(2).dropLast(1).map { it.entries.single() })
    }

    @Test
    fun promptlessPagesKeepTheDisclosureKeyWhenThePromptIsPrepended() {
        for (turnId in listOf("a", "")) {
            val entries = turn.map { it.copy(turn = turnId) }
            val tail = streamRows(entries.drop(2), ChatDisplay.Turns, hasOlder = true)
            val partial = tail.first().turnSummary!!
            assertTrue(partial.partial)
            val restored = streamRows(
                entries,
                ChatDisplay.Turns,
                expandedTurns = setOf(partial.key),
                hasOlder = true,
            )
            assertFalse(restored[1].turnSummary!!.partial)
            assertTrue(restored[1].turnSummary!!.expanded)
            assertEquals(tail.first().id, restored[1].id)
        }
    }

    @Test
    fun intermediateReplyFoldsWithoutToolsAndTheWholeFinalReplyStaysVisible() {
        val entries = listOf(prompt, progress, answer, row(6, "assistant_message", message = "m5"), call(7))
        val rows = streamRows(entries, ChatDisplay.Turns)
        assertTrue(rows[1].turnSummary!!.tools.isEmpty())
        assertEquals(entries.takeLast(3), rows.takeLast(3).map { it.entries.single() })
        assertEquals("Text 5\n\nText 6", rows.last().footer!!.replyCopyText())
    }
}
