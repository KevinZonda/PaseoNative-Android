package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.preference.ChatDisplay
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.*
import org.junit.Assert.*
import org.junit.Test

class StreamProjectionTest {
    private fun entry(seq: Int, type: String, turn: String, text: String = "part $seq") = Entry(
        "row:$seq", json("type" to type, "text" to text), turn, seq.toLong(),
    )

    private val history = listOf(
        entry(1, "user_message", "a"), entry(2, "tool_call", "a"), entry(3, "tool_call", "a"),
        entry(4, "assistant_message", "a"), entry(5, "user_message", "b"),
        entry(6, "assistant_message", "b"),
    )

    @Test fun streamingTextReusesEarlierRowsAndRefreshesFooterWithoutMutatingThePriorSnapshot() {
        for (display in ChatDisplay.entries) for (type in listOf("assistant_message", "reasoning")) {
            val expanded = setOf("row:4")
            val projection = StreamProjection(display, expanded, true, emptySet())
            val tail = entry(7, type, "b")
            val first = projection.project(history + tail, true)
            for (i in 1..3) {
                val text = "delta $i"
                val item = streamItem(json("item" to json("type" to type, "text" to text)),
                    timestamp = "time$i", epoch = "e", seq = 7L + i)
                val entries = history + tail.copy(item = item, text = text)
                val live = projection.project(entries, true)
                assertEquals(streamRows(entries, display, true, expanded, true), live)
                for (index in 0 until first.lastIndex) assertSame(first[index], live[index])
                assertEquals("time$i", live.last().footer!!.end)
            }
            assertEquals(streamRows(history + tail, display, true, expanded, true), first)
        }
    }

    @Test fun appendsAndBusyChangesReuseHistoryButRefreshTheLastFooterAndFold() {
        val old = (1..200).flatMap { index ->
            history.take(4).map { it.copy(id = "$index:${it.id}", turn = "old$index") }
        }
        for (display in ChatDisplay.entries) for (expanded in listOf(emptySet(), setOf("1:row:4", "row:4"))) {
            val projection = StreamProjection(display, expanded, true, emptySet())
            val initial = old + history.take(4)
            val first = projection.project(initial, true)
            val prefix = first.indexOfFirst { it.id == "row:1" }
            assertTrue(prefix >= 600)
            assertTrue(first.last().footer!!.latest)
            for ((entries, running) in listOf(
                initial to false,
                initial to true,
                old + history.take(5) to false,
                old + history to true,
                old + history + entry(7, "tool_call", "b") to true,
                old + history + entry(7, "tool_call", "b") + entry(8, "assistant_message", "b") to false,
            )) {
                val projected = projection.project(entries, running)
                assertEquals(streamRows(entries, display, running, expanded, true), projected)
                for (i in 0 until prefix) assertSame(first[i], projected[i])
                if (entries.size > initial.size) {
                    val previous = projected.first { it.footer?.entry?.id == "row:4" }.footer!!
                    assertFalse(previous.latest)
                    assertEquals(5L, previous.nextSeq)
                }
            }
            assertTrue(first.last().footer!!.latest)
        }
    }

    @Test fun crossPromptCompactionsAndAnswersUpdateOlderRows() {
        val request = entry(7, "tool_call", "b").also {
            it.item.put("name", "request_user_input_async").put("detail", json("text" to "question"))
        }
        val next = entry(8, "user_message", "c")
        val answer = entry(9, "user_message", "d", "Answers to your questions:\n\nquestion")
        val loading = entry(10, "compaction", "d").also { it.item.put("status", "loading") }
        val steer = entry(11, "user_message", "d")
        val done = entry(12, "compaction", "d").also { it.item.put("status", "completed") }
        val entries = history + listOf(request, next, answer, loading, steer, done)
        for (display in ChatDisplay.entries) {
            val projection = StreamProjection(display, emptySet(), false, emptySet())
            for (size in listOf(8, 9, 11, 12, 11, 9, 8)) {
                val snapshot = entries.take(size)
                assertEquals(streamRows(snapshot, display), projection.project(snapshot, false))
            }
        }
    }

    @Test fun changesOutsideTheTailAndTurnCompletionMatchTheFullProjection() {
        val request = entry(8, "tool_call", "b").also {
            it.item.put("name", "request_user_input_async").put("detail", json("text" to "input"))
        }
        val reply = entry(9, "user_message", "b", "Answers to your questions:\n\ninput")
        val compact = entry(10, "compaction", "b").also { it.item.put("status", "loading") }
        val tail = entry(11, "assistant_message", "b")
        val initial = history + listOf(request, reply, compact, tail)
        val replaced = history + listOf(request, reply.copy(text = "other"), compact, tail.copy(text = "delta"))
        val done = (history + listOf(request, tail)).toMutableList()
        streamTurnEvent(done, json("type" to "turn_completed", "turnId" to "b"), "now")
        for (display in ChatDisplay.entries) {
            val projection = StreamProjection(display, emptySet(), false, emptySet())
            for (snapshot in listOf(initial, replaced, replaced.drop(1), history + listOf(request, tail),
                done, initial, emptyList())) {
                assertEquals(streamRows(snapshot, display, true), projection.project(snapshot, true))
            }
        }
    }
}
