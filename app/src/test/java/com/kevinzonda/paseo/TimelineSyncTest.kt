package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.TailSnapshot
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.storage.History
import com.kevinzonda.paseo.feature.chat.Timeline
import com.kevinzonda.paseo.feature.chat.TimelineMatches
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class TimelineSyncTest {
    private fun position(n: Int) = json("epoch" to "e", "seq" to n)

    private fun row(n: Int, text: String = "entry $n") =
        json(
            "type" to "timeline",
            "seqStart" to n,
            "turnId" to "turn",
            "item" to json("type" to "assistant_message", "text" to text),
        )

    private fun page(start: Int, end: Int, vararg rows: Json) =
        json(
            "epoch" to "e",
            "startCursor" to position(start),
            "endCursor" to position(end),
            "hasOlder" to (start > 1),
            "entries" to JSONArray(rows.toList()),
        )

    @Test
    fun historyReusesPublishedRowsButNeverMutatesAnEarlierSnapshot() {
        val timeline = Timeline()
        timeline.replace(page(2, 3, row(2), row(3, "A")))
        val displayed = timeline.snapshot()
        assertSame(displayed, timeline.history()!!.entries)
        assertTrue(timeline.delta(position(4).put("seqStart", 3).put("event", row(3, "B"))))
        val streaming = timeline.history()!!
        assertSame(streaming.entries, timeline.snapshot())
        assertEquals("AB", streaming.entries.last().text)
        assertEquals("A", displayed.last().text)
        val completion = json("type" to "turn_completed", "turnId" to "turn")
        assertTrue(timeline.delta(position(5).put("event", completion)))
        assertNotSame(streaming.entries.last(), timeline.snapshot().last())
        assertTrue(timeline.prepend(page(1, 1, row(1))))
        assertEquals(listOf(1L, 2L, 3L), timeline.history()!!.entries.map { it.seq })
        assertTrue(timeline.rewind(position(6).put("retireFromSeq", 3)))
        assertEquals(listOf(1L, 2L), timeline.snapshot().map { it.seq })
        timeline.restore(streaming)
        assertEquals(listOf("entry 2", "AB"), timeline.snapshot().map { it.text })
        timeline.replace(page(1, 1, row(1, "replacement")))
        assertEquals("replacement", timeline.snapshot().single().text)
        assertEquals("AB", History.decode(Json(streaming.encode().toString())).entries.last().text)
    }

    @Test
    fun batchedTextDeltasShareOnlyTheUnchangedPrefixIncludingAcrossSkippedPublications() {
        val timeline = Timeline()
        timeline.replace(page(1, 3, row(1), row(2), row(3, "A")))
        val first = timeline.snapshot()
        fun append(seq: Int, anchor: Int, text: String) {
            assertTrue(timeline.delta(position(seq).put("seqStart", anchor).put("event", row(anchor, text))))
        }
        append(4, 3, "B")
        val saved = timeline.history()!!.entries
        append(5, 3, "C")
        append(6, 3, "D")
        val latest = timeline.snapshot()
        assertTrue((latest as TailSnapshot<*>).sharesAllButLast(first))
        assertSame(latest, timeline.snapshot())
        assertEquals("ABCD", latest.last().text)
        assertEquals("AB", saved.last().text)
        assertEquals("A", first.last().text)

        append(7, 2, "!")
        append(8, 3, "E")
        val corrected = timeline.snapshot()
        assertFalse((corrected as TailSnapshot<*>).sharesAllButLast(latest))
        assertEquals(listOf("entry 1", "entry 2!", "ABCDE"), corrected.map { it.text })
        assertEquals("entry 2", latest[1].text)
    }

    @Test
    fun rewindDuringInitialFetchRespectsOrderingAndColdCache() {
        val t = Timeline()
        val rewind = position(4).put("retireFromSeq", 2)
        assertTrue(t.rewind(rewind))
        assertTrue(t.delta(position(5).put("seqStart", 5).put("event", row(5))))
        assertTrue(t.replace(page(1, 3, row(1), row(2), row(3))))
        assertTrue(t.rewind(rewind))
        assertEquals(listOf(1L, 5L), t.snapshot().map { it.seq })
        val saved = History.decode(Json(t.history()!!.encode().toString()))
        assertEquals(3L, saved.checkpoint)
        assertEquals(5L, saved.head)
        val offline = Timeline().apply { restore(saved) }
        assertEquals(listOf(1L, 5L), offline.snapshot().map { it.seq })
        val after = page(4, 5, row(5)).put("retirements", JSONArray().put(rewind))
        val reconnect = Timeline()
        assertTrue(reconnect.catchUp(saved, listOf(after)))
        assertEquals(listOf(1L, 5L), reconnect.snapshot().map { it.seq })
    }

    @Test
    fun rewindRemovesByAnchorNotLastUpdate() {
        val t = Timeline()
        t.replace(page(1, 2, row(1), row(2)))
        assertTrue(t.delta(position(3).put("seqStart", 1).put("event", row(1, "!"))))
        assertTrue(t.rewind(position(4).put("retireFromSeq", 2)))
        assertEquals("entry 1!", t.snapshot().single().text)
        assertEquals("e", t.currentEpoch)
        assertEquals(4L, t.history()!!.head)
    }

    @Test
    fun rewindRejectsGapsEpochChangesAndMalformedRanges() {
        val t = Timeline()
        t.replace(page(1, 1, row(1)))
        assertFalse(t.rewind(position(3).put("retireFromSeq", 1)))
        assertFalse(t.rewind(position(2).put("retireFromSeq", 1).put("epoch", "other")))
        assertFalse(t.rewind(position(2).put("retireFromSeq", 3)))
        assertFalse(t.rewind(position(2)))
        assertEquals(1L, t.history()!!.head)
        assertEquals(1L, t.snapshot().single().seq)
    }

    @Test
    fun rewindDuringPrependDoesNotResurrectEarlierRetiredRows() {
        val t = Timeline()
        t.replace(page(3, 4, row(3), row(4)))
        assertTrue(t.rewind(position(5).put("retireFromSeq", 2)))
        assertTrue(t.prepend(page(1, 2, row(1), row(2))))
        assertEquals(1L, t.snapshot().single().seq)
        assertNull(t.cursor)
    }

    @Test fun repeatedOrMissingBeforeCursorDoesNotChangeThePageBeingRead() {
        val timeline = Timeline()
        timeline.replace(page(8, 9, row(8), row(9)))
        val original = timeline.snapshot()
        for (invalid in listOf(
            page(8, 9, row(7)),
            page(9, 9, row(7)),
            page(7, 7, row(7)).apply { remove("startCursor") },
        )) {
            assertThrows(IllegalArgumentException::class.java) { timeline.prepend(invalid) }
            assertEquals(original, timeline.snapshot())
            assertEquals(8L, timeline.cursor!!.getLong("seq"))
        }
        assertTrue(timeline.prepend(page(1, 7, row(1), row(7))))
        assertEquals(listOf(1L, 7L, 8L, 9L), timeline.snapshot().map { it.seq })
        assertNull(timeline.cursor)
    }

    private fun response() = json("agentId" to "a", "epoch" to "e")

    @Test fun foregroundCatchUpKeepsScrollbackAndMergesProjectedTextOnce() {
        val t = Timeline()
        t.replace(page(4, 5, row(4), row(5, "partial")))
        t.delta(position(6).put("seqStart", 5).put("event", row(5, " text")))
        val since = t.currentHead
        assertEquals(6L, since)
        t.prepend(page(2, 3, row(2), row(3)))
        val pages = listOf(
            page(7, 7, row(5, "partial text done")).put("hasNewer", true),
            page(8, 8, row(8)),
        )
        assertTrue(t.resumeAfter(since, pages))
        assertEquals(listOf(2L, 3L, 4L, 5L, 8L), t.snapshot().map { it.seq })
        assertEquals("partial text done", t.snapshot()[3].text)
        assertEquals(2L, t.cursor!!.getLong("seq"))
        assertEquals(8L, t.history()!!.checkpoint)
        assertFalse(t.resumeAfter(since, pages))
    }

    @Test fun foregroundCheckNeverReplacesNewerLiveRowsOrPublishesPartialPages() {
        val t = Timeline()
        t.replace(page(1, 1, row(1, "A")))
        val since = t.currentHead
        assertTrue(t.delta(position(2).put("seqStart", 1).put("event", row(1, "B"))))
        assertFalse(t.resumeAfter(since, listOf(page(2, 2, row(1, "stale")))))
        assertFalse(t.resumeAfter(since, listOf(page(2, 3, row(1, "partial")).put("hasNewer", true))))
        assertFalse(t.resumeAfter(since, listOf(page(2, 3, row(1, "reset")).put("reset", true))))
        assertFalse(t.resumeAfter(since, listOf(json("epoch" to "e"))))
        assertEquals("AB", t.snapshot().single().text)
        assertEquals(2L, t.currentHead)
    }

    @Test fun foregroundRetirementCannotBeUndoneByAnOlderPageInFlight() {
        val t = Timeline()
        t.replace(page(3, 4, row(3), row(4)))
        val rewind = position(5).put("retireFromSeq", 2)
        val after = page(5, 5).put("retirements", JSONArray().put(rewind))
        assertTrue(t.resumeAfter(t.currentHead, listOf(after)))
        assertTrue(t.prepend(page(1, 2, row(1), row(2))))
        assertEquals(1L, t.snapshot().single().seq)
    }

    @Test
    fun remoteSearchResolvesLoadedTextAndIncludesLocalToolNames() {
        val first = response()
            .put("locations", JSONArray().put(json("seq" to 1, "role" to "user")))
            .put("nextCursor", 1)
        val result = TimelineMatches().append(first, "a", "e", "read")
        assertEquals(1L, result.next)
        val rows = (1..4).map { json("seq" to it, "role" to "assistant", "count" to 1) }
        val second = response().put("locations", JSONArray(rows)).put("nextCursor", 1)
        val complete = result.append(second, "a", "e", "read")
        assertNull(complete.next)
        val entries = listOf(
            Entry("seq:3", row(3, "Read it").obj("item"), "turn", 3),
            Entry("seq:4", json("type" to "user_message", "text" to "stale"), "turn", 4),
            Entry("tool:x", json("type" to "tool_call", "name" to "read_file"), "turn", 5),
        )
        val hits = complete.visible(entries, "read")
        assertEquals(listOf(1L, 2L, 3L, 5L), hits.map { it.seq })
        assertTrue(hits.first().user)
        assertEquals("Read it", hits[2].text)
        assertEquals("tool:x", hits.last().rowId)
    }

    @Test
    fun searchLocatesMergedMarkdownByEndSequenceAndMatchesWhitespace() {
        val t = Timeline()
        t.replace(page(1, 3, row(1, "go **now**").put("seqEnd", 3)))
        val locations = response().put("locations", JSONArray().put(json("seq" to 3, "role" to "assistant")))
        val result = TimelineMatches().append(locations, "a", "e", "go now")
        assertEquals("seq:1", result.visible(t.snapshot(), "go now").single().rowId)
        t.replace(page(1, 1, row(1, "go\nnow.")))
        assertEquals("seq:1", TimelineMatches().visible(t.snapshot(), "go now.").single().rowId)
        assertTrue(TimelineMatches().visible(t.snapshot(), "go now?").isEmpty())
    }

    @Test
    fun promptOutlineRejectsOtherAgentsAndEpochsAndUsesOfflinePrompts() {
        val prompts = JSONArray().put(json("seq" to 2, "preview" to "Older prompt"))
        val page = response().put("prompts", prompts)
        val empty = TimelineMatches()
        assertTrue(runCatching { empty.append(page, "b", "e", "") }.isFailure)
        assertTrue(runCatching { empty.append(page, "a", "other", "") }.isFailure)
        val local = listOf(
            Entry("seq:3", row(3).obj("item"), "", 3),
            Entry("seq:4", json("type" to "user_message", "text" to "Local prompt"), "", 4),
        )
        assertEquals("Local prompt", empty.visible(local, "").single().text)
        val outline = empty.append(page, "a", "e", "")
        assertEquals(listOf("Older prompt", "Local prompt"), outline.visible(local, "").map { it.text })
    }
}
