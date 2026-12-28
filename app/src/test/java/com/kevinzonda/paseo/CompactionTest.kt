package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class CompactionTest {
    private fun marker(seq: Long, status: String, turn: String = "a") =
        Entry("seq:$seq", json("type" to "compaction", "status" to status), turn, seq)

    private val start = marker(1, "loading")
    private val done = marker(3, "completed")
    private val prompt = Entry("seq:2", json("type" to "user_message"), "b", 2)

    @Test
    fun livePairKeepsBothAnchorsAndReadsTheBestMetadata() {
        start.item.put("trigger", "manual").put("preTokens", 180000)
        done.item.put("preTokens", 182345)
        assertTrue(streamRows(listOf(start)).single().pendingCompaction)
        val row = streamRows(listOf(start, done)).single()
        assertFalse(row.pendingCompaction)
        assertEquals(start.id, row.id)
        assertTrue(row.containsId(done.id))
        assertEquals("manual", row.compactionTrigger)
        assertEquals(182345L, row.preCompactionTokens)
        assertEquals("loading", start.item.str("status"))
        assertNull(row.compactionDuration())
    }

    @Test
    fun onlyTheNearestStartCanCloseAndOnlyTheLatestCanAnimate() {
        val retry = marker(2, "loading")
        val loading = streamRows(listOf(start, retry))
        assertFalse(loading.first().pendingCompaction)
        assertTrue(loading.last().pendingCompaction)
        val history = streamRows(listOf(start, retry, done, marker(4, "completed")))
        assertEquals(listOf(start.id, retry.id, "seq:4"), history.map { it.id })
        assertFalse(history.any { it.pendingCompaction })
    }

    @Test
    fun distinctTurnsAndUntaggedPromptsSeparateAttempts() {
        assertEquals(2, streamRows(listOf(start, done.copy(turn = "b"))).size)
        val rows = streamRows(listOf(start.copy(turn = ""), prompt, done.copy(turn = "")))
        assertEquals(3, rows.size)
        assertFalse(rows.any { it.pendingCompaction })
        assertFalse(streamRows(listOf(start, prompt)).first().pendingCompaction)
    }

    @Test
    fun sameTurnSteeringAndInterveningToolsDoNotLoseActions() {
        val tool = Entry("tool:1", json("type" to "tool_call"), "a", 2)
        val rows = streamRows(listOf(start, prompt.copy(turn = "a"), tool, done))
        assertEquals(listOf(start.id, prompt.id, tool.id), rows.map { it.id })
        assertTrue(rows.first().containsId(done.id))
        assertEquals(tool, rows.last().footer?.entry)
    }

    @Test
    fun historyPrependJoinsWithoutInventingDurationOrCounts() {
        fun page(entry: Entry, time: String) = json(
            "epoch" to "epoch", "endCursor" to json("seq" to entry.seq),
            "entries" to JSONArray().put(json(
                "seqStart" to entry.seq, "timestamp" to time, "turnId" to entry.turn, "item" to entry.item,
            )),
        )
        val timeline = Timeline()
        done.item.put("preTokens", -12)
        timeline.replace(page(done, "2026-12-27T08:01:09Z"))
        val only = streamRows(timeline.snapshot()).single()
        assertNull(only.preCompactionTokens)
        assertNull(only.compactionDuration())
        assertFalse(only.pendingCompaction)
        start.item.put("preTokens", 20000)
        timeline.prepend(page(start, "2026-12-27T08:01:00Z"))
        val both = streamRows(timeline.snapshot()).single()
        assertEquals(9000L, both.compactionDuration())
        assertEquals(20000L, both.preCompactionTokens)
        assertEquals(2, timeline.snapshot().size)
    }

    @Test
    fun liveDeltasAndRestoredHistoryProduceTheSameMarker() {
        val timeline = Timeline()
        timeline.replace(json("epoch" to "e", "endCursor" to json("seq" to 0)))
        fun send(seq: Int, status: String) {
            assertTrue(timeline.delta(json(
                "epoch" to "e", "seq" to seq, "timestamp" to "2026-12-27T12:02:0${seq}Z",
                "event" to json("type" to "timeline", "turnId" to "abc",
                    "item" to json("type" to "compaction", "status" to status)),
            )))
        }
        send(1, "loading")
        val loading = streamRows(timeline.snapshot()).single()
        send(2, "completed")
        send(2, "completed")
        val complete = streamRows(timeline.snapshot()).single()
        assertEquals(loading.id, complete.id)
        assertTrue(loading.pendingCompaction)
        assertFalse(complete.pendingCompaction)
        assertEquals(1000L, complete.compactionDuration())
        val restored = Timeline().apply { restore(timeline.history()!!) }
        assertEquals(complete, streamRows(restored.snapshot()).single())
    }
}
