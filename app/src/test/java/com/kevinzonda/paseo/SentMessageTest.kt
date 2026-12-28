package com.kevinzonda.paseo

import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.SentMessage
import org.junit.Assert.*
import org.junit.Test

class SentMessageTest {
    private val sent = SentMessage("local", "old", 140.dp)
    private fun user(id: String, client: String? = null, server: String? = null) =
        Entry(id, json("type" to "user_message", "clientMessageId" to client, "messageId" to server), "", 1)
    private val history = listOf(user("old"))

    @Test fun waitsForThisSubmissionEvenWhenOtherClientsAppend() {
        assertFalse(sent.visibleIn(history))
        val other = user("other", "foreign", "local")
        assertFalse(sent.visibleIn(history + other))
        assertTrue(sent.visibleIn(history + user("new", "local", "server") + other))
        assertTrue(sent.visibleIn(history + user("new", server = "local")))
    }

    @Test fun legacyHistoryPrependDoesNotTriggerScroll() {
        assertFalse(sent.visibleIn(listOf(user("older")) + history))
        assertTrue(sent.visibleIn(history + user("new")))
        assertTrue(sent.copy(previousUser = null).visibleIn(listOf(user("new"))))
    }
}
