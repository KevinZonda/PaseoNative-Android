package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.storage.*
import com.kevinzonda.paseo.feature.chat.Timeline
import com.kevinzonda.paseo.navigation.foregroundSpaces
import javax.crypto.KeyGenerator
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun store(limit: Long = 1024 * 1024) =
        OfflineStore(tmp.root, DeviceCipher { key }, limit)

    private val a = Conversation("machine", "private-space", "conversation")
    private val b = a.copy(host = "other")
    private val agent =
        json(
            "id" to a.agent,
            "workspaceId" to a.workspace,
            "title" to "private title",
            "secret" to "token",
        )
    private val index = Directory(listOf(json("id" to a.workspace)), listOf(agent), 123)

    private fun cursor(n: Int) = json("epoch" to "e", "seq" to n)

    private fun row(
        seq: Int,
        text: String = "secret contents",
        kind: String = "assistant_message",
    ) = json("turnId" to "t", "seqStart" to seq, "item" to json("type" to kind, "text" to text))

    private fun page(start: Int, end: Int, vararg rows: Json) =
        json(
            "epoch" to "e",
            "startCursor" to cursor(start),
            "endCursor" to cursor(end),
            "entries" to JSONArray(rows.toList()),
            "hasOlder" to (start > 1),
        )

    private fun delta(n: Int, text: String) =
        cursor(n).put("event", row(n, text).put("type", "timeline"))

    private fun history() = Timeline().apply { replace(page(5, 5, row(5))) }.history()!!

    @Test
    fun sharedPrefixKeepsCurrentMetadataAndTailAndInvalidatesOnEarlierEdits() {
        val line = "中文\n\"json\",]}🦦"
        val timeline = Timeline()
        val rows = (2..130).map { row(it, "$line $it") }.toTypedArray()
        assertTrue(timeline.replace(page(2, 130, *rows)))
        val disk = store()
        val first = timeline.history()!!
        val prefix = requireNotNull(first.prefix(null))
        disk.saveHistory(a, first)
        assertTrue(timeline.delta(delta(131, line)))
        val next = timeline.history()!!
        assertSame(prefix, next.prefix(prefix))
        disk.saveHistory(a, next)
        val read = store().loadHistory(a)!!
        assertEquals(next.head, read.head)
        assertEquals(next.checkpoint, read.checkpoint)
        assertEquals(next.savedAt, read.savedAt)
        assertEquals(next.older.toString(), read.older.toString())
        assertEquals(next.entries.map { it.text }, read.entries.map { it.text })
        assertEquals("$line 130$line", read.entries.last().text)

        assertTrue(timeline.delta(delta(132, " edit").put("seqStart", 3)))
        val edited = timeline.history()!!
        assertNotSame(prefix, edited.prefix(prefix))
        disk.saveHistory(a, edited)
        assertEquals("$line 3 edit", store().loadHistory(a)!!.entries[1].text)
        disk.saveHistory(a, history())
        assertEquals("secret contents", store().loadHistory(a)!!.entries.single().text)
    }

    @Test
    fun coldReadKeepsVisibilityFlagsWithoutRestoringLiveWaitCounts() {
        val w = index.work.single().put("background", true).put("waitingOn", 2)
        agent.put("background", true).put("waitingOn", 1)
        store().saveDirectory(a.host, index)
        val saved = store().loadDirectory(a.host)!!
        assertEquals(w.id, saved.work.single().id)
        assertTrue(saved.work.foregroundSpaces().isEmpty())
        assertTrue(saved.agents.single().getBoolean("background"))
        assertFalse(saved.work.single().has("waitingOn"))
        assertFalse(saved.agents.single().has("waitingOn"))
    }

    @Test
    fun coldReadAndHostIsolation() {
        val one = store()
        one.saveDirectory(a.host, index)
        one.saveHistory(a, history())
        one.saveSpot(a, ReadingSpot("seq:5", 55))
        val next = store()
        assertNull(next.loadDirectory(b.host))
        assertNull(next.loadHistory(b))
        assertNull(next.loadHistory(a.copy(workspace = "other")))
        assertNull(next.loadHistory(a.copy(agent = "other")))
        val saved = next.loadDirectory(a.host)!!
        assertEquals(123L, saved.time)
        assertEquals("private title", saved.agents.single().title)
        assertFalse(saved.agents.single().has("secret"))
        assertEquals(setOf(a.agent), next.cached(a.host, saved.agents))
        assertEquals("secret contents", next.loadHistory(a)!!.entries.single().text)
        assertEquals(ReadingSpot("seq:5", 55), next.loadSpot(a))
        val paragraph = ReadingSpot("seq:5", 6452, top = 17, block = 28)
        next.saveSpot(a, paragraph)
        assertEquals(paragraph, store().loadSpot(a))
        for (file in tmp.root.walk().filter { it.isFile }) {
            assertFalse(file.path.contains("private-space"))
            assertFalse(file.readBytes().decodeToString().contains("secret contents"))
        }
    }

    @Test
    fun removalAndPruning() {
        val one = store()
        for (k in listOf(a, b)) {
            one.saveDirectory(k.host, index)
            one.saveHistory(k, history())
            one.saveSpot(k, ReadingSpot("seq:5", 8))
        }
        one.saveDirectory(a.host, index.copy(agents = emptyList()))
        assertNull(one.loadHistory(a))
        assertNull(one.loadSpot(a))
        assertNotNull(one.loadHistory(b))
        one.clear(b.host)
        assertNull(one.loadHistory(b))
        assertNull(one.loadDirectory(b.host))
        assertNotNull(one.loadDirectory(a.host))
    }

    @Test
    fun authenticatedFilesCannotBeSwapped() {
        val one = store()
        one.saveHistory(a, history())
        one.saveHistory(b, history())
        val files = tmp.root.walk().filter { it.extension == "chat" }.toList()
        files[0].copyTo(files[1], overwrite = true)
        assertEquals(1, listOf(a, b).count { runCatching { one.loadHistory(it) }.isFailure })
    }

    @Test
    fun cacheEvictionKeepsLatest() {
        val one = store(1)
        one.saveHistory(a, history())
        val next = a.copy(agent = "next")
        one.saveHistory(next, history())
        assertNull(one.loadHistory(a))
        assertNotNull(one.loadHistory(next))
    }

    @Test
    fun streamingOverwritesReuseMembershipUntilGrowthEvictsAnotherChat() {
        val first = history()
        val next = a.copy(agent = "next")
        val agents = listOf(agent, json("id" to next.agent, "workspaceId" to next.workspace))
        store().saveHistory(a, first)
        val bytes = tmp.root.walk().single { it.extension == "chat" }.length()
        val one = store(bytes * 2)
        one.saveSpot(a, ReadingSpot("seq:5", 8))
        assertFalse(one.saveHistory(next, first))
        val both = one.cached(a.host, agents)
        assertEquals(setOf(a.agent, next.agent), both)
        repeat(3) {
            assertFalse(one.saveHistory(next, first))
            assertSame(both, one.cached(a.host, agents))
        }
        val longer = Timeline().apply {
            replace(page(5, 5, row(5, (1..200).joinToString())))
        }.history()!!
        assertTrue(one.saveHistory(next, longer))
        assertNull(one.loadHistory(a))
        assertNull(one.loadSpot(a))
        assertEquals(setOf(next.agent), one.cached(a.host, agents))
        assertFalse(one.saveHistory(next, longer))
        assertEquals(longer.entries.single().text, store().loadHistory(next)!!.entries.single().text)
    }

    @Test
    fun cachedIdsFollowDirectoryChangesClearAndOtherWriters() {
        val one = store(1)
        one.saveHistory(a, history())
        assertEquals(setOf(a.agent), one.cached(a.host, index.agents))
        val moved = listOf(json("id" to a.agent, "workspaceId" to "moved"))
        assertTrue(one.cached(a.host, moved).isEmpty())
        assertTrue(one.cached(b.host, index.agents).isEmpty())
        val retained = one.saveDirectory(a.host, index)
        assertEquals(setOf(a.agent), retained)
        assertSame(retained, one.cached(a.host, index.agents))
        one.saveDirectory(a.host, index.copy(agents = emptyList()))
        assertTrue(one.cached(a.host, index.agents).isEmpty())
        one.saveHistory(a, history())
        assertEquals(setOf(a.agent), one.cached(a.host, index.agents))
        one.clear(a.host)
        assertTrue(one.cached(a.host, index.agents).isEmpty())
        one.saveHistory(a, history())
        val next = a.copy(agent = "next")
        store().saveHistory(next, history())
        assertTrue(one.saveHistory(a, history()))
        assertNull(one.loadHistory(next))
    }

    @Test
    fun failedOverwriteRetainsCommittedHistoryAndDropsCachedMembership() {
        var fail = false
        val one = OfflineStore(tmp.root, DeviceCipher { check(!fail); key })
        val saved = history()
        one.saveHistory(a, saved)
        val before = one.cached(a.host, index.agents)
        fail = true
        assertThrows(IllegalStateException::class.java) { one.saveHistory(a, saved.copy(head = 99)) }
        fail = false
        assertEquals(saved.head, one.loadHistory(a)!!.head)
        assertFalse(one.saveHistory(a, saved))
        val after = one.cached(a.host, index.agents)
        assertEquals(before, after)
        assertNotSame(before, after)
    }

    @Test
    fun restoreStreamReprojectAndMergeRacingDeltas() {
        val live = Timeline()
        live.replace(page(4, 5, row(4, "question", "user_message"), row(5, "first")))
        live.prepend(page(1, 3, row(1), row(2), row(3)))
        live.delta(delta(6, " half"))
        store().saveHistory(a, live.history()!!)
        val cached = store().loadHistory(a)!!
        assertEquals("first half", cached.entries.last().text)
        assertEquals(5L, cached.checkpoint)
        assertEquals(6L, cached.head)
        val t = Timeline()
        t.delta(delta(7, "duplicate"))
        t.delta(delta(8, "!"))
        assertTrue(t.catchUp(cached, listOf(page(6, 7, row(5, "first half done")))))
        assertEquals("first half done!", t.snapshot().last().text)
        assertEquals(5, t.snapshot().size)
        assertEquals(8L, t.history()!!.head)
        assertNull(t.cursor)
    }

    @Test
    fun pagedCatchUp() {
        val t = Timeline()
        val first = page(6, 6, row(6, "B")).put("hasNewer", true)
        val last = page(7, 8, row(7, "C"), row(8, "D"))
        assertTrue(t.catchUp(history(), listOf(first, last)))
        assertEquals(listOf(5L, 6L, 7L, 8L), t.snapshot().map { it.seq })
        assertEquals(5L, t.cursor!!.getLong("seq"))
        val empty = json("epoch" to "e", "entries" to JSONArray())
        assertTrue(t.catchUp(t.history()!!, listOf(empty)))
        assertEquals(8L, t.history()!!.checkpoint)
    }

    @Test
    fun rejectInvalidCatchUpWithoutPublishing() {
        val t = Timeline()
        for (p in
            listOf(
                page(7, 7),
                page(6, 6).put("hasNewer", true),
                page(6, 6).put("epoch", "new"),
                page(6, 6).put("reset", true),
                page(6, 6).put("staleCursor", true),
                page(6, 6).put("gap", true),
            )) {
            assertFalse(t.catchUp(history(), listOf(p)))
            assertTrue(t.snapshot().isEmpty())
        }
    }

    @Test
    fun retirementRemovesStaleRows() {
        val t = Timeline()
        val p =
            page(6, 7, row(7, "new"))
                .put("retirements", JSONArray().put(json("seq" to 6, "retireFromSeq" to 5)))
        assertTrue(t.catchUp(history(), listOf(p)))
        assertEquals("new", t.snapshot().single().text)
    }
}
