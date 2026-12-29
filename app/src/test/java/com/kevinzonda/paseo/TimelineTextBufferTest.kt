package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.TailSnapshot
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.storage.History
import com.kevinzonda.paseo.feature.chat.Timeline
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class TimelineTextBufferTest {
    private fun page(seq: Int, text: String) = json(
        "epoch" to "e", "endCursor" to json("seq" to seq),
        "entries" to JSONArray().put(json(
            "seqStart" to seq, "turnId" to "turn",
            "item" to json("type" to "assistant_message", "text" to text, "messageId" to "m"),
        )),
    )

    private fun packet(seq: Int, anchor: Int, text: String, type: String = "assistant_message") = json(
        "epoch" to "e", "seq" to seq, "seqStart" to anchor,
        "event" to json("type" to "timeline", "turnId" to "turn", "item" to json("type" to type, "text" to text)),
    )

    @Test fun burstPublishesOnceAcrossHistoryAndSnapshotWithoutChangingEarlierValues() {
        val t = Timeline()
        t.replace(page(1, "A"))
        val first = t.snapshot()
        repeat(512) { assertTrue(t.delta(packet(it + 2, 1, "文"))) }
        assertTrue(t.delta(packet(513, 1, "duplicate")))
        assertFalse(t.delta(packet(515, 1, "gap")))
        val saved = t.history()!!
        assertSame(saved.entries, t.snapshot())
        assertTrue((saved.entries as TailSnapshot<*>).sharesAllButLast(first))
        assertTrue(t.delta(packet(514, 1, "!")))
        val expected = "A" + "文".repeat(512)
        assertEquals(expected + "!", t.snapshot().single().text)
        assertEquals(expected, History.decode(saved.encode()).entries.single().text)
        assertEquals("m", saved.entries.single().item.str("messageId"))
        assertEquals("A", first.single().text)
    }

    @Test fun interleavedAnchorsKeepTheirOwnTextWhenRowsShiftOrDisappear() {
        val t = Timeline()
        t.replace(page(3, "A"))
        t.delta(packet(4, 3, "B"))
        t.delta(packet(5, 5, "tool", "tool_call"))
        t.delta(packet(6, 6, "X", "reasoning"))
        t.delta(packet(7, 6, "Y", "reasoning"))
        t.delta(packet(8, 3, "C"))
        t.delta(packet(9, 6, "Z", "reasoning"))
        assertTrue(t.prepend(page(1, "old")))
        assertEquals(listOf("old", "ABC", "tool", "XYZ"), t.snapshot().map { it.text })
        t.delta(packet(10, 3, "D"))
        t.delta(packet(11, 6, "retired", "reasoning"))
        assertTrue(t.rewind(json("epoch" to "e", "seq" to 12, "retireFromSeq" to 5)))
        t.delta(packet(13, 13, "new", "reasoning"))
        assertEquals(listOf("old", "ABCD", "new"), t.snapshot().map { it.text })
    }

    @Test fun replacingARowOrRestoringAProjectionDoesNotInheritPendingText() {
        val t = Timeline()
        t.replace(page(1, "base"))
        val original = t.history()!!
        t.delta(packet(2, 1, "stale"))
        val replacement = packet(3, 1, "new")
        replacement.obj("event").obj("item").put("messageId", "replacement")
        t.delta(replacement)
        t.delta(packet(4, 1, "!"))
        assertEquals("new!", t.snapshot().single().text)
        t.delta(packet(5, 1, "discard"))
        t.restore(original)
        assertEquals("base", t.snapshot().single().text)
        t.delta(packet(2, 1, "discard"))
        assertTrue(t.catchUp(original, listOf(page(2, "projected"))))
        assertEquals(listOf("base", "projected"), t.snapshot().map { it.text })
        t.delta(packet(3, 2, "discard"))
        t.replace(page(1, "reset"))
        assertEquals("reset", t.snapshot().single().text)
    }
}
