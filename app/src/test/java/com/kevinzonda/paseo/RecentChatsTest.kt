package com.kevinzonda.paseo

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

    @Test fun evictionKeepsRecentlyVisitedChatsAndDropsOversizedReplacements() {
        val keys = List(7) { a.copy(agent = it.toString()) }
        keys.take(6).forEach { cache.save(it, history(it.agent), null) }
        assertNotNull(cache[keys[0]])
        cache.save(keys[6], history("new"), null)
        assertNotNull(cache[keys[0]])
        assertNull(cache[keys[1]])
        cache.save(keys[0], history("a".repeat(524289)), null)
        assertNull(cache[keys[0]])
        val row = history("many")
        cache.save(keys[6], row.copy(entries = List(513) { row.entries.single() }), null)
        assertNull(cache[keys[6]])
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
