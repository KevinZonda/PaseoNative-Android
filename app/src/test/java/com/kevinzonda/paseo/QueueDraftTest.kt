package com.kevinzonda.paseo

import androidx.compose.ui.text.input.TextFieldValue
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.composer.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class QueueDraftTest {
    private val features = json("providerSwitching" to true, "agentMessageQueue" to true)
    private val target = json(
        "provider" to "codex", "model" to "m", "modeId" to "ask",
        "thinkingOptionId" to "low", "providerOptions" to json("profile" to "dev"),
    )
    private val attachments = JSONArray(listOf(
        json("type" to "uploaded_file", "id" to "f", "fileName" to "A.png",
            "role" to "image", "mimeType" to "image/png", "size" to 1, "path" to "/host/A.png"),
        json("type" to "text", "title" to "Context", "text" to "body", "mimeType" to "text/plain"),
    ))
    private val reply = json("agentId" to "a", "messageId" to "q", "withdrawn" to true,
        "item" to json("id" to "q", "text" to " edit me ", "attachments" to attachments,
            "providerSwitch" to target))

    @Test fun retrievesOnlyConfirmedPayloadAndRequeuesWithoutUploading() = runBlocking {
        val state = QueueDraft("", mutableListOf())
        state.receive(reply, "a", "q")
        assertEquals(" edit me ", state.editor.text)
        assertEquals(9, state.editor.selection.start)
        assertEquals(listOf("A.png", "Context"), state.files.map { it.name })
        val (images, docs) = packageAttachments(state.files, true, { error("read") }) { _, _, _ -> error("upload") }
        assertEquals(0, images.length())
        assertEquals(attachments.toString(), docs.toString())
        val fields = json("messageId" to "new", "text" to "edited", "attachments" to docs)
        assertEquals("agent.provider.switch.request", composerRequest(fields, features, "queue", state.staged))
        assertEquals("queue", fields.str("activeTurnBehavior"))
        assertEquals("dev", fields.obj("providerOptions").str("profile"))
        assertEquals("ask", fields.str("modeId"))
        assertEquals("low", fields.str("thinkingOptionId"))
    }

    @Test fun consumingTheFocusRequestDoesNotForgetTheWithdrawnSendMode() {
        val draft = QueueDraft("", mutableListOf())
        draft.receive(reply, "a", "q")
        draft.restored = false
        assertTrue(draft.preferQueue)
        assertEquals(ComposerAction.QUEUE, composerAction(false, true, true, "interrupt", restored = draft.preferQueue))
    }

    @Test fun alreadyDispatchedWrongConversationAndMissingItemCannotRestore() {
        val state = QueueDraft("keep", mutableListOf())
        assertThrows(IllegalStateException::class.java) { state.receive(reply, "b", "q") }
        assertThrows(IllegalStateException::class.java) { state.receive(reply, "a", "other") }
        assertThrows(IllegalStateException::class.java) { state.receive(reply.put("withdrawn", false), "a", "q") }
        reply.put("withdrawn", true).remove("item")
        assertThrows(IllegalStateException::class.java) { state.receive(reply, "a", "q") }
        assertEquals("keep", state.editor.text)
        assertTrue(state.files.isEmpty())
        assertNull(state.staged)
        assertNull(state.recovered)
    }

    @Test fun delayedReplyLeavesNewDraftAndSettingsAlone() {
        val state = QueueDraft("typing", mutableListOf())
        state.staged = json("provider" to "other")
        state.receive(reply, "a", "q")
        assertEquals("typing", state.editor.text)
        assertTrue(state.files.isEmpty())
        assertEquals("other", state.staged?.str("provider"))
        state.editor = TextFieldValue()
        state.restore()
        assertNotNull(state.recovered)
        state.staged = null
        state.restore()
        assertEquals(" edit me ", state.editor.text)
        assertNull(state.recovered)
    }

    @Test fun stagedSettingsDoNotMutateLiveSettingsOrBypassCapabilities() {
        val updated = target.withSwitchSetting("model", "new")
        assertEquals("m", target.str("model"))
        assertFalse(updated.has("thinkingOptionId"))
        assertThrows(IllegalStateException::class.java) { composerRequest(Json(), Json(), "interrupt", updated) }
        assertThrows(IllegalStateException::class.java) {
            composerRequest(Json(), json("providerSwitching" to true), "queue", updated)
        }
        val fields = json("text" to "safe", "messageId" to "new")
        updated.put("text", "stray").put("messageId", "old")
        assertEquals("agent.provider.switch.request", composerRequest(fields, features, "interrupt", updated))
        assertEquals("new", fields.str("model"))
        assertEquals("safe", fields.str("text"))
        assertEquals("new", fields.str("messageId"))
        assertFalse(fields.has("activeTurnBehavior"))
        val ordinary = Json()
        assertEquals("send_agent_message_request", composerRequest(ordinary, features, "interrupt", null))
        assertEquals("interrupt", ordinary.str("activeTurnBehavior"))
        assertFalse(ordinary.has("provider"))
    }
}
