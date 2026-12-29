package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.feature.chat.*
import com.kevinzonda.paseo.feature.composer.*
import org.junit.Assert.*
import org.junit.Test

class SentMessageTest {
    private val draft = QueueDraft("hello", mutableListOf())
    private val outbox = draft.outbox
    private val attempt = draft.delivery.begin(ComposerAction.SEND, "hello", draft.files, null)
    init { draft.takeSubmission(attempt, "codex", 5) }

    private fun user(seq: Long, client: String? = null, server: String? = null, text: String = "hello") =
        Entry("seq:$seq", json("type" to "user_message", "clientMessageId" to client,
            "messageId" to server, "text" to text), "", seq)
    private fun rows(vararg entries: Entry) = outboxRows(streamRows(entries.toList()).asReversed(), outbox)

    @Test fun localTextAppearsBeforeReceiptAndMatchesOnlyItsOwnEcho() {
        val local = rows().single()
        assertEquals("hello", local.entries.single().text)
        assertTrue(draft.empty())
        assertEquals(SendPhase.Awaiting, local.localMessage?.phase)
        val other = user(6, "foreign", attempt.id)
        assertEquals(2, rows(other).size)
        for (entry in listOf(user(7, attempt.id, "server"), user(7, server = attempt.id))) {
            val result = rows(other, entry)
            assertEquals(listOf(entry.id, other.id), result.map { it.id })
            assertEquals(local.listKey, result.first().listKey)
            assertTrue(result.first().localMessage!!.echoed)
        }
    }

    @Test fun legacyEchoRequiresMatchingNewTextAndConfirmation() {
        assertEquals(2, rows(user(6)).size)
        outbox.update(attempt, SendPhase.Sent)
        assertEquals(2, rows(user(5)).size)
        assertEquals(2, rows(user(6, text = "other")).size)
        assertTrue(rows(user(6)).single().localMessage!!.echoed)
        val both = rows(user(6, attempt.id), user(7))
        assertEquals(2, both.size)
        assertEquals(attempt.id, both.last().localKey)
    }

    @Test fun failedTextWarnsBeforeArchiveAndRetryReusesMessageId() {
        outbox.update(attempt, SendPhase.Failed)
        val drafts = mapOf(Conversation("h", "w", "a") to draft)
        assertTrue(archiveWarning("h", setOf("a"), drafts).isNotEmpty())
        val retry = checkNotNull(outbox.retry(outbox.pending.single()))
        assertEquals(attempt.id, retry.id)
        assertEquals(SendPhase.Awaiting, rows().single().localMessage!!.phase)
        assertFalse(outbox.update(attempt, SendPhase.Failed))
        outbox.update(retry, SendPhase.Sent)
        assertEquals("", archiveWarning("h", setOf("a"), drafts))
    }
}
