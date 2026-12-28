package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class StreamCopyTest {
    private fun entry(seq: Int, type: String, text: String, turn: String = "a") =
        Entry("seq:$seq", json("type" to type, "text" to text), turn, seq.toLong())

    private fun reply(seq: Int, text: String, turn: String = "a") =
        entry(seq, "assistant_message", text, turn)

    private fun copies(entries: List<Entry>, running: Boolean = false) =
        streamRows(entries).mapNotNull { it.settledFooter(running)?.replyCopyText() }

    @Test
    fun sentUserTextPreservesWhitespaceAndExcludesAttachmentMetadata() {
        val source = "  first\n    second  "
        val user = entry(1, "user_message", source)
        user.item.put("images", JSONArray().put(json("data" to "image bytes")))
        assertEquals(source, user.userCopyText())
        assertNull(user.copy(text = "").userCopyText())
        assertNull(user.copy(text = " \t\n").userCopyText())
        user.item.remove("images")
        user.item.put("attachments", JSONArray().put(json("fileName" to "report.zip")))
        assertNull(user.copy(text = "").userCopyText())
        assertEquals(source, user.userCopyText())
        assertNull(reply(2, source).userCopyText())
    }

    @Test
    fun localPlaceholderWaitsForAcknowledgementWhileLegacyHistoryNeedsNoMessageId() {
        val local = entry(-1, "user_message", "pending")
        local.item.put("clientMessageId", "local")
        assertNull(local.userCopyText())
        assertEquals("pending", local.copy(seq = 12).userCopyText())
        local.item.put("messageId", "server")
        assertEquals("pending", local.userCopyText())
    }

    @Test
    fun onlyFinalRowOwnsAllAssistantProseEvenWhenAToolClosesTheTurn() {
        val items = listOf(
            entry(1, "user_message", "prompt"),
            reply(2, "**First**"),
            entry(3, "tool_call", "command"),
            entry(4, "reasoning", "private"),
            reply(5, "![plot](./plot.png)"),
            entry(6, "notification", "notice"),
            reply(7, "  second"),
            entry(8, "tool_call", "output"),
            entry(9, "tool_call", "more output"),
        )
        val rows = streamRows(items)
        assertTrue(rows.dropLast(1).all { it.footer == null })
        assertEquals("tool_call", rows.last().type)
        assertEquals("seq:7", rows.last().footer!!.entry.id)
        assertEquals(listOf("**First**\n\n  second"), copies(items))
        assertTrue(copies(items, running = true).isEmpty())
    }

    @Test
    fun activeTurnDoesNotHideHistoryAndSteeringStartsANewReply() {
        val items = listOf(
            reply(1, "history"),
            entry(2, "user_message", "steer"),
            reply(3, "next"),
            reply(4, "active", "b"),
        )
        assertEquals(listOf("history", "next"), copies(items, running = true))
        assertEquals(listOf("history", "next", "active"), copies(items))
    }

    @Test
    fun terminalEventWinsOverStaleRunningState() {
        val tool = entry(2, "tool_call", "hidden")
        tool.item.put("status", "executing")
        for (status in listOf("turn_completed", "turn_failed", "turn_canceled")) {
            val items = mutableListOf(reply(1, "answer"), tool)
            assertTrue(copies(items).isEmpty())
            streamTurnEvent(items, json("type" to status, "turnId" to "a"), "")
            assertEquals(listOf("answer"), copies(items, running = true))
        }
    }

    @Test
    fun mediaAndToolOnlyTurnsHaveNoReplyAction() {
        assertTrue(copies(listOf(entry(1, "tool_call", "payload"))).isEmpty())
        assertTrue(copies(listOf(reply(1, " \n"), reply(2, "![plot](./plot.png)"))).isEmpty())
        val mixed = "**Caption**\n\n![plot](./plot.png)"
        assertEquals(listOf(mixed), copies(listOf(reply(1, mixed))))
    }

    @Test
    fun partialHistoryAndAccumulatedDeltasUseTheCurrentVisibleBody() {
        val tail = reply(3, "delta").copy(text = "full delta")
        assertEquals(listOf("full delta"), copies(listOf(tail)))
        val page = listOf(reply(1, "prefix"), entry(2, "tool_call", "omitted"), tail)
        assertEquals(listOf("prefix\n\nfull delta"), copies(page))
    }
}
