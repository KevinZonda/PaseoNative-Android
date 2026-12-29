package com.kevinzonda.paseo

import androidx.compose.ui.text.input.TextFieldValue
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.preference.ChatDisplay
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.feature.chat.*
import com.kevinzonda.paseo.feature.composer.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ImageOutboxTest {
    private val photo = PendingFile.Photo("p.png", "image/png", "AA==")
    private val doc = PendingFile.Document("d.txt", "text/plain", "test", byteArrayOf())
    private val draft = QueueDraft("", mutableListOf())
    private val outbox = draft.outbox

    private fun start(text: String = "", seq: Long? = null): Outgoing {
        draft.editor = TextFieldValue(text)
        draft.files.add(photo)
        val outgoing = draft.delivery.begin(ComposerAction.SEND, text, draft.files, null)
        draft.takeSubmission(outgoing, "codex", seq)
        return outgoing
    }

    private fun echo(id: String, seq: Long, field: String = "clientMessageId") =
        Entry("seq:$seq", json("type" to "user_message", field to id), "turn", seq)

    @Test fun firstPhotoHasNoServerActionsAndOnlyItsEchoCanTakeOver() {
        val a = start()
        assertTrue(draft.empty())
        val local = outboxRows(emptyList(), outbox).single()
        assertEquals(-1L, local.entries.single().seq)
        assertNull(local.entries.single().userCopyText())
        assertTrue(local.entries.single().sentKey.isEmpty())
        assertSame(photo, local.localMessage!!.files.single())
        outbox.update(a, SendPhase.Sent)
        assertFalse(outbox.update(a, SendPhase.Failed))
        assertEquals(local.listKey, outboxRows(emptyList(), outbox).single().listKey)
        val other = echo("other", 1)
        val real = echo(a.id, 2, "messageId")
        val answer = Entry("seq:3", json("type" to "assistant_message", "text" to "reply"), "turn", 3)
        for (display in ChatDisplay.entries) {
            val rows = streamRows(listOf(other, real, answer), display).asReversed()
            val projected = outboxRows(rows, outbox)
            assertEquals(listOf(answer.id, real.id, other.id), projected.map { it.id })
            assertEquals(local.listKey, projected[1].listKey)
            assertTrue(projected[1].localMessage!!.echoed)
            assertSame(real, projected[1].entries.single())
        }
        assertTrue(outbox.finish(a))
        assertFalse(outbox.update(a, SendPhase.Failed))
        val replay = outboxRows(streamRows(listOf(real, echo(a.id, 4))).asReversed(), outbox)
        assertEquals(local.listKey, replay.single().listKey)
        assertNull(replay.single().localMessage)
        assertTrue(outboxRows(emptyList(), outbox).isEmpty()) // rewind
    }

    @Test fun failedAAndLaterBKeepTheirOwnFilesAndRetryDoesNotConsumeAnIdenticalNewDraft() {
        draft.files.add(doc)
        val a = start("same")
        val prepared = JSONArray() to JSONArray()
        a.prepared = prepared
        outbox.update(a, SendPhase.Failed)
        val b = start("same")
        assertEquals(listOf(b.id, a.id), outboxRows(emptyList(), outbox).map { it.localKey })
        val echoB = listOf(StreamRow(listOf(echo(b.id, 4))))
        assertEquals(listOf(b.id, a.id), outboxRows(echoB, outbox).map { it.localKey })
        outbox.finish(b)
        val route = Conversation("h", "w", "a")
        assertEquals(2, outbox.unsentFiles)
        assertTrue(archiveWarning("h", setOf("a"), mapOf(route to draft)).isNotEmpty())
        assertTrue(archiveWarning("h", setOf("b"), mapOf(route to draft)).isEmpty())
        draft.files.addAll(listOf(doc, photo))
        draft.editor = TextFieldValue("same")
        val failed = outbox.pending.single()
        val retry = checkNotNull(outbox.retry(failed))
        assertNull(outbox.retry(failed))
        assertSame(prepared, retry.prepared)
        assertEquals(a.id, retry.id)
        assertFalse(outbox.finish(a))
        assertFalse(outbox.update(a, SendPhase.Failed))
        assertTrue(outbox.update(retry, SendPhase.Sent))
        assertEquals(0, outbox.unsentFiles)
        assertTrue(outbox.finish(retry))
        assertTrue(a.submission.matches(draft.editor.text, draft.files))
    }

    @Test fun receiptThenAnotherSendThenFirstEchoKeepsTheNewBubbleLast() {
        val a = start(seq = 1)
        outbox.update(a, SendPhase.Sent)
        val b = start(seq = 1)
        val rows = streamRows(listOf(echo("old", 1), echo(a.id, 2))).asReversed()
        assertEquals(listOf(b.id, a.id, null), outboxRows(rows, outbox).map { it.localKey })
        outbox.finish(a)
        assertEquals(listOf(b.id, a.id, null), outboxRows(rows, outbox).map { it.localKey })
        outbox.finish(b) // queued
        assertEquals(listOf(a.id, null), outboxRows(rows, outbox).map { it.localKey })
    }
}
