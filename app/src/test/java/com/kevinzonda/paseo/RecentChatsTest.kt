package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.TailSnapshot
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.core.storage.History
import com.kevinzonda.paseo.core.storage.ReadingSpot
import com.kevinzonda.paseo.core.storage.RecentChats
import com.kevinzonda.paseo.feature.chat.Timeline
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class RecentChatsTest {
    private val cache = RecentChats()
    private val a = Conversation("desktop", "main", "a")
    private val b = a.copy(agent = "b")
    private val spot = ReadingSpot("seq:1", 35)

    private fun history(text: String) = History("epoch", 1, 1, null, listOf(
        Entry("seq:1", json("type" to "assistant_message", "text" to text), "turn", 1L)
    ))

    @Test fun switchingBackPreservesOnlyThatChatsRowsAndPosition() {
        val first = history("A")
        cache.save(a, first, null)
        cache.position(a, spot)
        cache.save(b, history("B"), null)
        assertSame(first, cache[a]?.history)
        assertEquals(spot, cache[a]?.spot)
        assertNull(cache[b]?.spot)
        assertNull(cache[a.copy(host = "other")])
        assertNull(cache[a.copy(workspace = "other")])
        cache.position(a, null)
        assertNull(cache[a]?.spot)
    }

    @Test fun countLimitKeepsRecentlyVisitedChats() {
        val keys = List(7) { a.copy(agent = it.toString()) }
        keys.take(6).forEach { cache.save(it, history(it.agent), null) }
        assertNotNull(cache[keys[0]])
        cache.save(keys[6], history("new"), null)
        assertNotNull(cache[keys[0]])
        assertNull(cache[keys[1]])
    }

    @Test fun longConversationKeepsItsEntireWindowAndBothCursors() {
        val recent = RecentChats(6L * 1024 * 1024)
        val entries = List(4000) { i ->
            Entry("seq:$i", json("type" to "assistant_message", "text" to "x".repeat(160)), "turn", i.toLong())
        }
        val history = History("epoch", 3990, 3999, json("seq" to 0), entries)
        recent.save(a, history, spot)
        val restored = requireNotNull(recent[a])
        assertSame(history, restored.history)
        assertSame(spot, restored.spot)
    }

    @Test fun totalBudgetEvictsLeastRecentlyReadAndAccountsForReplacementAndForget() {
        val recent = RecentChats(12L * 1024)
        val c = a.copy(agent = "c")
        val medium = history("x".repeat(2000))
        recent.save(a, medium, null)
        recent.save(b, medium, null)
        assertNotNull(recent[a])
        recent.save(c, medium, null)
        assertNull(recent[b])
        assertNotNull(recent[a])
        assertNotNull(recent[c])

        recent.save(a, history("small"), null)
        recent.save(b, medium, null)
        assertNotNull(recent[c])
        recent.forget(a.host) { it == b }
        recent.save(a, medium, null)
        assertNotNull(recent[c])
        assertNotNull(recent[a])
    }

    @Test fun oversizedTextAttachmentsAndToolOutputDropOnlyTheStaleChat() {
        val recent = RecentChats(12L * 1024)
        val other = history("other")
        recent.save(b, other, spot)
        val large = "x".repeat(6400)
        val small = history("ok")
        fun withItem(item: org.json.JSONObject) =
            small.copy(entries = listOf(small.entries.single().copy(item = item)))
        val image = json("images" to JSONArray().put(json("data" to large)))
        val tool = json("detail" to json("result" to JSONArray().put(large)))
        for (window in listOf(history(large), withItem(image), withItem(tool))) {
            recent.save(a, small, spot)
            recent.save(a, window, null)
            assertNull(recent[a])
            assertSame(other, recent[b]?.history)
        }
    }

    @Test fun streamedTailReusesPrefixEstimateAndRechecksTheGrowingText() {
        val recent = RecentChats(12L * 1024)
        val row = history("text").entries.single()
        var reads = 0
        val prefix = object : AbstractList<Entry>() {
            override val size = 2
            override fun get(index: Int): Entry {
                reads++
                return row
            }
        }
        val first = TailSnapshot(prefix, listOf(row))
        val initial = history("small").copy(entries = first)
        recent.save(a, initial, spot)
        assertEquals(2, reads)
        val update = initial.copy(entries = TailSnapshot.replacingLast(first, row.copy(text = "longer")))
        recent.save(a, update, spot)
        assertSame(update, recent[a]?.history)
        val large = TailSnapshot.replacingLast(first, row.copy(text = "x".repeat(6400)))
        recent.save(a, initial.copy(entries = large), spot)
        assertNull(recent[a])
        assertEquals(2, reads)

        val tiny = RecentChats(768L)
        tiny.save(a, initial, spot)
        val afterRejection = reads
        tiny.save(a, update, spot)
        assertNull(tiny[a])
        assertEquals(afterRejection, reads)
    }

    @Test fun removingOneChatOrClearingAHostDoesNotAffectAnotherHost() {
        val other = a.copy(host = "laptop")
        listOf(a, b, other).forEach { cache.save(it, history(it.agent), spot) }
        cache.forget(a.host) { it.agent == a.agent }
        assertNull(cache[a])
        assertNotNull(cache[b])
        cache.forget(a.host)
        assertNull(cache[b])
        assertNotNull(cache[other])
    }

    @Test fun reconnectMergesRacingDeltasWithoutMutatingTheVisibleSnapshot() {
        cache.save(a, history("old"), null)
        val visible = requireNotNull(cache[a]).history
        val target = Timeline()
        fun row(seq: Int, text: String) = json("type" to "timeline", "seqStart" to seq,
            "turnId" to "turn", "item" to json("type" to "assistant_message", "text" to text))
        assertTrue(target.delta(json("epoch" to "epoch", "seq" to 3, "event" to row(3, "!"))))
        val page = json("epoch" to "epoch", "startCursor" to json("seq" to 2),
            "endCursor" to json("seq" to 2), "entries" to JSONArray(listOf(row(1, "new"))))
        assertTrue(target.catchUp(visible, listOf(page)))
        assertEquals("old", visible.entries.single().text)
        assertEquals("new!", target.snapshot().single().text)
        assertEquals(3L, target.history()!!.head)
    }
}
