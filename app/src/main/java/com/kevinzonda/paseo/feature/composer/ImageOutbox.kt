package com.kevinzonda.paseo.feature.composer

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.text.input.TextFieldValue
import com.kevinzonda.paseo.core.network.str

internal fun List<PendingFile>.hasImage() = any {
    it is PendingFile.Photo || it is PendingFile.Remote && it.attachment.str("role") == "image"
}

internal enum class ImageSendPhase { Uploading, Awaiting, Sent, Failed }

internal data class ImageSend(
    val attempt: Outgoing,
    val provider: String,
    val afterSeq: Long?,
    val phase: ImageSendPhase = ImageSendPhase.Uploading,
    val echoed: Boolean = false,
    val afterImage: String? = null,
) {
    val id get() = attempt.id
    val files get() = attempt.submission.attachments
}

// Keep retries independent of the editable draft and of later submissions. Only the small
// identity survives handoff, so a replay still has the same list key without retaining photos.
internal class ImageOutbox {
    val pending = mutableStateListOf<ImageSend>()
    private val keys = mutableStateMapOf<String, Unit>()
    operator fun contains(id: String) = id in keys
    val empty get() = keys.isEmpty()
    val unsentFiles get() = pending.sumOf { if (it.phase == ImageSendPhase.Sent) 0 else it.files.size }

    fun add(send: ImageSend) {
        keys[send.id] = Unit
        pending.add(send.copy(afterImage = pending.lastOrNull()?.id))
    }

    fun retry(send: ImageSend): Outgoing? {
        val index = pending.indexOfFirst { it === send && it.phase == ImageSendPhase.Failed }
        if (index < 0) return null
        val next = send.attempt.retry()
        pending[index] = send.copy(attempt = next, phase = ImageSendPhase.Uploading)
        return next
    }

    fun update(attempt: Outgoing, phase: ImageSendPhase): Boolean {
        val index = pending.indexOfFirst { it.attempt === attempt }
        if (index < 0 || pending[index].phase == ImageSendPhase.Sent ||
            pending[index].phase == ImageSendPhase.Failed) return false
        pending[index] = pending[index].copy(phase = phase)
        return true
    }

    fun finish(attempt: Outgoing) = pending.removeAll { it.attempt === attempt }
}

internal fun QueueDraft.takeImage(attempt: Outgoing, provider: String, afterSeq: Long?) {
    check(delivery.attempt === attempt)
    imageSends.add(ImageSend(attempt, provider, afterSeq))
    delivery.clear(attempt)
    editor = TextFieldValue()
    files.clear()
    preferQueue = false
}
