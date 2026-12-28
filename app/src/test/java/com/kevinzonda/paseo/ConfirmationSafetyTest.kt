package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.feature.chat.ApprovalSubmissions
import com.kevinzonda.paseo.feature.chat.approvalLabel
import com.kevinzonda.paseo.feature.chat.archiveWarning
import com.kevinzonda.paseo.feature.composer.PendingFile
import com.kevinzonda.paseo.feature.composer.QueueDraft
import com.kevinzonda.paseo.feature.notifications.AlertRoute
import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ConfirmationSafetyTest {
    @Test fun archiveCountsOnlySelectedDraftsAndIncludesUnrestoredWithdrawals() {
        val pending = QueueDraft("already typed", mutableListOf(PendingFile.Remote(Json())))
        val item = json("id" to "q", "text" to "held", "attachments" to JSONArray().put(Json()))
        pending.receive(json("agentId" to "a", "messageId" to "q", "withdrawn" to true, "item" to item), "a", "q")
        val drafts = mapOf(
            Conversation("host", "w", "a") to pending,
            Conversation("host", "w", "b") to QueueDraft("text", mutableListOf()),
            Conversation("host", "w", "c") to QueueDraft("", mutableListOf()),
            Conversation("other", "w", "c") to pending,
            Conversation("host", "w", "d") to pending,
        )
        assertEquals("", archiveWarning("host", setOf("c"), drafts))
        assertEquals(ui("{0} 个会话有未发送的草稿，归档后部分内容可能丢失。", 1),
            archiveWarning("host", setOf("b"), drafts))
        assertEquals(ui("{0} 个会话有未发送的草稿，归档会移除 {1} 个待发附件。", 2, 2),
            archiveWarning("host", setOf("a", "b", "c"), drafts))
    }

    @Test fun approvalKeepsFirstChoiceUntilWorkFinishesAndUnlocksOnFailure() = runBlocking {
        val tracker = ApprovalSubmissions()
        val route = AlertRoute("host", "w", "agent", false, "r")
        val done = CompletableDeferred<Unit>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            tracker.submit(route, "Allow") { done.await() }
        }
        tracker.submit(route, "Deny") { fail("Must not replace the in-flight decision") }
        assertEquals("Allow", tracker[route])
        assertNull(tracker[route.copy(host = "other")])
        assertNull(tracker[route.copy(request = "other")])
        done.complete(Unit)
        first.join()
        assertNull(tracker[route])
        val failure = runCatching { tracker.submit(route, "Deny") { error("Disconnected") } }
        assertTrue(failure.isFailure)
        assertNull(tracker[route])
    }

    @Test fun approvalShowsTheChosenActionWithoutAnswers() {
        val actions = listOf("once", "always").map { json("behavior" to "allow", "id" to it, "label" to it) }
        val request = json("actions" to JSONArray(actions))
        val response = json("behavior" to "allow", "selectedActionId" to "always", "updatedInput" to "secret")
        assertEquals("always", request.approvalLabel(response))
        assertEquals(ui("提交回答"), Json().approvalLabel(response))
    }
}
