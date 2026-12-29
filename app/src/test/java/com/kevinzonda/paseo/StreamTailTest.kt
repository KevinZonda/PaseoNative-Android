package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.TailSnapshot
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.preference.ChatDisplay
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.StreamProjection
import com.kevinzonda.paseo.feature.chat.streamRows
import org.junit.Assert.*
import org.junit.Test

class StreamTailTest {
    @Test fun streamingDeltasSkipHistoryWhileRetainingCompactionAndFooterState() {
        val history = List(1000) { i ->
            Entry("row:$i", json("type" to "user_message"), "turn:$i", i.toLong())
        }
        val marker = Entry("marker", json("type" to "compaction", "status" to "loading"), "live", 1000)
        val answer = Entry("answer", json("type" to "assistant_message"), "live", 1001)
        val prefix = object : AbstractList<Entry>() {
            var reads = 0
            override val size = history.size + 1
            override fun get(index: Int): Entry {
                reads++
                return if (index == history.size) marker else history[index]
            }
        }
        val projection = StreamProjection(ChatDisplay.Grouped, emptySet(), false, emptySet())
        fun project(text: String) = projection.project(
            TailSnapshot(prefix, listOf(answer.copy(text = text))), running = true,
        )
        val first = project("A")
        assertTrue(projection.hasPendingCompaction)
        prefix.reads = 0
        val second = project("AB")
        val third = project("ABC")
        assertEquals(0, prefix.reads)
        assertTrue((third as TailSnapshot<*>).sharesAllButLast(second))
        assertTrue(projection.hasPendingCompaction)
        assertEquals(listOf("A"), first.last().footer!!.responses)
        assertEquals(listOf("AB"), second.last().footer!!.responses)
        assertEquals(streamRows(history + marker + answer.copy(text = "ABC")), third)

        val corrected = history + answer.copy(text = "done")
        assertEquals(streamRows(corrected), projection.project(corrected, running = false))
        assertFalse(projection.hasPendingCompaction)
    }
}
