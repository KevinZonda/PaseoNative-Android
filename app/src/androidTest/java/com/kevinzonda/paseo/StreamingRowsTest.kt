package com.kevinzonda.paseo

import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.kevinzonda.paseo.core.TailSnapshot
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.*
import com.kevinzonda.paseo.feature.composer.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class StreamingRowsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun echoesKeepTheirKeysAndHistoryIsReusedOnlyAfterAcknowledgement() {
        val draft = QueueDraft("", mutableListOf())
        val send = draft.delivery.begin(ComposerAction.SEND, "hello", emptyList(), null)
        draft.takeSubmission(send, "codex", null)
        val echo = StreamRow(listOf(Entry("echo", json("type" to "user_message",
            "clientMessageId" to send.id), "t", 1)))
        val reply = Entry("reply", json("type" to "assistant_message"), "t", 2)
        var prefix by mutableStateOf(listOf(echo))
        var text by mutableStateOf("a")
        lateinit var displayed: List<StreamRow>
        compose.setContent {
            val rows = TailSnapshot(prefix, listOf(StreamRow(listOf(reply.copy(text = text)))))
            val result = rememberOutboxRows(rows, draft.outbox)
            SideEffect { displayed = result }
        }
        compose.runOnIdle {
            assertTrue(displayed.last().localMessage!!.echoed)
            assertTrue(draft.outbox.finish(send))
        }
        val first = compose.runOnIdle {
            assertNull(displayed.last().localMessage)
            assertEquals("local:" + send.id, displayed.last().listKey)
            text = "ab"
            displayed as StreamingRows
        }
        compose.runOnIdle {
            assertSame(first.history, (displayed as StreamingRows).history)
            assertEquals("a", first.first().entries.single().text)
            assertEquals("ab", displayed.first().entries.single().text)
            prefix = emptyList()
        }
        compose.runOnIdle { assertEquals("reply", displayed.single().id) }
    }
}
