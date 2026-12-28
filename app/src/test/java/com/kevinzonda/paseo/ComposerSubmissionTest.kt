package com.kevinzonda.paseo

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.composer.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ComposerSubmissionTest {
    private fun photo() = PendingFile.Photo("same.png", "image/png", "AA==")

    @Test fun delayedReceiptPreservesLaterEditsAndFilesWithTheSameName() {
        val sent = photo()
        val extra = photo()
        val draft = QueueDraft("hello", mutableStateListOf<PendingFile>(sent))
        val staged = json("provider" to "one")
        draft.staged = staged
        val outgoing = draft.delivery.begin(ComposerAction.SEND, draft.editor.text, draft.files, staged)
        draft.files.add(extra)
        draft.editor = TextFieldValue("next")
        draft.staged = json("provider" to "two")
        assertFalse(outgoing.matches("hello", draft.files, staged))
        assertTrue(draft.acceptSubmission(outgoing) { fail("newer text must survive") })
        assertEquals("next", draft.editor.text)
        assertEquals("two", draft.staged?.str("provider"))
        assertEquals(listOf(extra), draft.files.toList())
        assertNull(draft.delivery.attempt)
    }

    @Test fun aRetryConsumesTheDraftOnlyOnceEvenIfTheFirstAttemptEventuallySucceeds() {
        val draft = QueueDraft("hello", mutableListOf(photo()))
        draft.preferQueue = true
        fun begin() = draft.delivery.begin(ComposerAction.QUEUE, draft.editor.text, draft.files, null)
        val first = begin()
        draft.delivery.fail(first)
        val retry = begin()
        var cleared = 0
        assertFalse(draft.acceptSubmission(first) { cleared++ })
        assertFalse(draft.empty())
        assertTrue(draft.acceptSubmission(retry) { cleared++ })
        assertFalse(draft.acceptSubmission(retry) { cleared++ })
        assertEquals(1, cleared)
        assertTrue(draft.empty())
        assertFalse(draft.preferQueue)
    }

    @Test fun pickerResultsDoNotOverwriteConcurrentChanges() = runBlocking {
        val first = photo()
        val newer = photo()
        val files = mutableListOf<PendingFile>(first)
        val changes = mutableListOf<List<PendingFile>>()
        var editable = true
        val controller = AttachmentController(files, { editable }) { changes.add(it) }
        val stale = runCatching {
            controller.add {
                files.add(newer)
                listOf(photo())
            }
        }
        assertTrue(stale.isFailure)
        assertEquals(listOf(first, newer), files)
        assertTrue(changes.isEmpty())
        controller.remove(first)
        assertEquals(listOf(first, newer), changes.single())
        editable = false
        controller.remove(newer)
        assertEquals(listOf(newer), files)
    }

    @Test fun reviewInsertionRespectsSelectionsAndExistingWhitespace() {
        val first = TextFieldValue("abc def", TextRange(3, 6)).insertReview("xyz")
        assertEquals("abc xyzf", first.text)
        assertEquals(TextRange(7), first.selection)
        val second = TextFieldValue("abc ", TextRange(4)).insertReview("xyz")
        assertEquals("abc xyz", second.text)
    }

    @Test fun draftLaunchKeepsValidOptionsAndRejectsForeignProfiles() {
        val provider = json("provider" to "demo", "modes" to JSONArray().put(json("id" to "safe")))
        val draft = json("mode" to "safe", "thinking" to "gone", "provider" to "demo")
        val config = ComposerModel(draft, provider, json("provider" to "demo", "model" to "model"))
        val launch = config.draftLaunch("/repo", "host", Json())
        assertEquals("safe", launch.str("modeId"))
        assertFalse(launch.has("thinkingOptionId"))
        assertEquals("model", launch.str("model"))
        assertEquals("/repo", launch.str("cwd"))
        draft.put("profileHost", "another")
        assertTrue(runCatching { config.draftLaunch("/repo", "host", Json()) }.isFailure)
    }

    @Test fun attachmentOnlyCreationUsesStableDraftAndMessageIds() {
        val docs = JSONArray().put(json("id" to "upload"))
        val fields = draftCreationRequest("draft", "message", "workspace", "  ", Json(), JSONArray(), docs)
        assertFalse(fields.has("initialPrompt"))
        assertFalse(fields.has("images"))
        assertSame(docs, fields.getJSONArray("attachments"))
        assertEquals("draft", fields.str("idempotencyKey"))
        assertEquals("message", fields.str("clientMessageId"))
        assertEquals("workspace", fields.str("workspaceId"))
    }
}
