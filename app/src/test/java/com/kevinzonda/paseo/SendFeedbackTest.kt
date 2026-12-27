package com.kevinzonda.paseo

import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SendFeedbackTest {
    private val delivery = ComposerDelivery()

    private fun begin(choice: ComposerAction = ComposerAction.SEND) =
        delivery.begin(choice, "draft", emptyList(), null, if (choice == ComposerAction.STEER) "turn" else "")

    @Test
    fun ordinarySuccessIsSilentBeforeAndAfterThePendingIndicator() = runBlocking {
        for (choice in listOf(ComposerAction.SEND, ComposerAction.INTERRUPT)) {
            for (disposition in listOf("", "turn_started")) {
                val receipt = SendReceipt(false, disposition)
                assertNull(receipt.notice(choice))
                val fast = begin(choice)
                assertFalse(delivery.visible)
                delivery.receipt = receipt
                delivery.showPending(fast)
                assertFalse(delivery.visible)
                delivery.awaitFeedback(fast, receipt)
                assertNull(delivery.attempt)

                val slow = begin(choice)
                delivery.showPending(slow)
                assertTrue(delivery.visible)
                delivery.receipt = receipt
                assertFalse(delivery.visible)
            }
        }
    }

    @Test
    fun steeringWaitsForTimelineEvidenceInsteadOfClaimingSuccessOnAcceptance() = runBlocking {
        val attempt = begin(ComposerAction.STEER)
        val entry = Entry(
            "row", json("type" to "user_message", "clientMessageId" to attempt.id), "turn", 1,
        )
        val observed = listOf(entry).observedDisposition(attempt.id, attempt.turn)
        val accepted = SendReceipt(false, "")
        assertEquals(ui("主机已接收"), accepted.notice(attempt.choice))
        delivery.receipt = accepted
        val fallback = launch(start = CoroutineStart.UNDISPATCHED) {
            delivery.awaitFeedback(attempt, accepted)
        }
        assertTrue(fallback.isActive)
        assertFalse(delivery.visible)
        fallback.cancelAndJoin()
        delivery.awaitFeedback(attempt, accepted, observed)
        assertTrue(delivery.visible)
        assertEquals(ui("已追加到当前任务"), accepted.notice(attempt.choice, observed))
        assertEquals(
            ui("已开始新一轮"),
            SendReceipt(false, "turn_started").notice(attempt.choice, observed),
        )
        delivery.expire(attempt)
        assertNull(delivery.attempt)
        assertFalse(delivery.visible)
    }

    @Test
    fun queuedReceiptFollowsLivePositionAndDoesNotGuessBeforeSync() {
        val queue = LiveQueue(null, "agent")
        val attempt = begin(ComposerAction.QUEUE)
        val queued = SendReceipt(true, "")
        assertEquals(ui("消息已加入队列"), queued.notice(attempt.choice))
        assertEquals(ui("消息已加入队列"), queued.notice(ComposerAction.SEND))
        assertEquals(ui("主机已接收"), SendReceipt(false, "").notice(attempt.choice))
        assertEquals(0, queue.receiptPosition(attempt.id))
        fun item(id: String, seq: Int, state: String = "queued") =
            json("value" to json("id" to id, "seq" to seq, "state" to state))
        fun install(vararg rows: Json) {
            queue.install(json("snapshot" to json("items" to JSONArray(rows.toList()))))
        }
        install(item(attempt.id, 20), item("other", 10))
        assertEquals(2, queue.receiptPosition(attempt.id))
        install(item(attempt.id, 20))
        assertEquals(1, queue.receiptPosition(attempt.id))
        install(item(attempt.id, 20, "dispatching"))
        assertEquals(0, queue.receiptPosition(attempt.id))
    }

    @Test
    fun aCancelledDelayAndAnOldReceiptCannotChangeTheNextAttempt() = runBlocking {
        val cancelled = begin()
        assertTrue(SENDING_DELAY_MS >= 500L)
        val pending = launch(start = CoroutineStart.UNDISPATCHED) {
            delivery.awaitFeedback(cancelled, null)
        }
        assertTrue(pending.isActive)
        assertFalse(delivery.visible)
        pending.cancelAndJoin()
        delivery.reset()
        delivery.showPending(cancelled)
        assertFalse(delivery.visible)

        val queued = begin(ComposerAction.QUEUE)
        delivery.receipt = SendReceipt(true, "")
        assertTrue(delivery.visible)
        val next = begin(ComposerAction.STEER)
        delivery.showPending(cancelled)
        assertFalse(delivery.visible)
        val steered = SendReceipt(false, "steered")
        delivery.receipt = steered
        delivery.expire(queued)
        assertSame(next, delivery.attempt)
        assertTrue(delivery.visible)
        assertEquals(ui("已追加到当前任务"), steered.notice(next.choice))
    }

    @Test
    fun unchangedComposerStateKeepsRetryAvailableWithOrWithoutFiles() {
        val files = mutableStateListOf<PendingFile>()
        val photo = PendingFile.Photo("photo.png", "image/png", "AA==")
        repeat(2) {
            val attempt = delivery.begin(ComposerAction.SEND, "draft", files.toList(), null, "")
            delivery.failed = true
            assertTrue(attempt.matches("draft", files, null))
            assertFalse(attempt.matches("edited", files, null))
            files.add(photo)
            assertFalse(attempt.matches("draft", files, null))
        }
    }

    @Test
    fun failureSurvivesTimeoutAndRetryKeepsTheUploadButGetsAFreshTimer() {
        val files = listOf(PendingFile.Photo("photo.png", "image/png", "AA=="))
        fun submit() = delivery.begin(ComposerAction.SEND, "draft", files, null, "")
        val failed = submit()
        val prepared = JSONArray() to JSONArray().put(json("id" to "upload"))
        failed.prepared = prepared
        delivery.failed = true
        delivery.expire(failed)
        assertTrue(delivery.visible)
        assertSame(failed, delivery.attempt)

        val retry = submit()
        assertNotSame(failed, retry)
        assertEquals(failed.id, retry.id)
        assertSame(prepared, retry.prepared)
        assertFalse(delivery.failed)
        delivery.showPending(failed)
        assertFalse(delivery.visible)
        delivery.showPending(retry)
        assertTrue(delivery.visible)
        delivery.receipt = SendReceipt(false, "turn_started")
        assertFalse(delivery.visible)
    }
}
