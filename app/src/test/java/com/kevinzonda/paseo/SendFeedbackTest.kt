package com.kevinzonda.paseo

import androidx.compose.runtime.mutableStateListOf
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.composer.ComposerAction
import com.kevinzonda.paseo.feature.composer.ComposerDelivery
import com.kevinzonda.paseo.feature.composer.PendingFile
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SendFeedbackTest {
    private val delivery = ComposerDelivery()

    @Test fun eachSendModeResetsOnAcceptanceWithoutKeepingAReceipt() {
        for (choice in listOf(ComposerAction.SEND, ComposerAction.STEER, ComposerAction.QUEUE, ComposerAction.INTERRUPT)) {
            val attempt = delivery.begin(choice, "draft", emptyList(), null)
            assertFalse(delivery.failed)
            delivery.clear(attempt)
            assertNull(delivery.attempt)
            assertFalse(delivery.failed)
            assertNotEquals(attempt.id, delivery.begin(choice, "draft", emptyList(), null).id)
        }
    }

    @Test fun unchangedComposerStateKeepsRetryAvailableWithOrWithoutFiles() {
        val files = mutableStateListOf<PendingFile>()
        val photo = PendingFile.Photo("photo.png", "image/png", "AA==")
        repeat(2) {
            val attempt = delivery.begin(ComposerAction.SEND, "draft", files.toList(), null)
            delivery.fail(attempt)
            assertTrue(attempt.matches("draft", files, null))
            assertFalse(attempt.matches("edited", files, null))
            files.add(photo)
            assertFalse(attempt.matches("draft", files, null))
        }
    }

    @Test fun retryKeepsTheUploadAndIgnoresThePreviousAttemptsCallbacks() {
        val files = listOf(PendingFile.Photo("photo.png", "image/png", "AA=="))
        fun submit() = delivery.begin(ComposerAction.SEND, "draft", files, null)
        val failed = submit()
        val prepared = JSONArray() to JSONArray().put(json("id" to "upload"))
        failed.prepared = prepared
        delivery.fail(failed)
        assertTrue(delivery.failed)
        assertSame(failed, delivery.attempt)

        val retry = submit()
        assertNotSame(failed, retry)
        assertEquals(failed.id, retry.id)
        assertSame(prepared, retry.prepared)
        assertFalse(delivery.failed)
        delivery.fail(failed)
        delivery.clear(failed)
        assertFalse(delivery.failed)
        assertSame(retry, delivery.attempt)
        delivery.clear(retry)
        delivery.fail(retry)
        assertFalse(delivery.failed)
        assertNull(delivery.attempt)
    }

    @Test fun changingFilesOrProviderStartsAFreshUpload() {
        val files = listOf(PendingFile.Photo("photo.png", "image/png", "AA=="))
        val initial = delivery.begin(ComposerAction.QUEUE, "draft", files, null)
        initial.prepared = JSONArray() to JSONArray()
        delivery.fail(initial)
        val provider = json("provider" to "new")
        val switched = delivery.begin(ComposerAction.QUEUE, "draft", files, provider)
        assertNotEquals(initial.id, switched.id)
        assertNull(switched.prepared)
        switched.prepared = JSONArray() to JSONArray()
        delivery.fail(switched)
        val next = delivery.begin(ComposerAction.QUEUE, "draft", emptyList(), provider)
        assertNotEquals(switched.id, next.id)
        assertNull(next.prepared)
    }
}
