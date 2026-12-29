package com.kevinzonda.paseo.feature.composer

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.text.input.TextFieldValue
import com.kevinzonda.paseo.core.network.str

internal fun List<PendingFile>.hasImage() = any {
    it is PendingFile.Photo || it is PendingFile.Remote && it.attachment.str("role") == "image"
}

internal enum class SendPhase { Uploading, Awaiting, Sent, Failed }

private val Outgoing.initialPhase get() =
    if (submission.attachments.isEmpty()) SendPhase.Awaiting else SendPhase.Uploading

internal data class LocalMessage(
    val attempt: Outgoing,
    val provider: String,
    val afterSeq: Long?,
    val phase: SendPhase = attempt.initialPhase,
    val echoed: Boolean = false,
    val afterMessage: String? = null,
) {
    val id get() = attempt.id
    val files get() = attempt.submission.attachments
}

// Keep retries independent of the editable draft and of later submissions. Only the small
// identity survives handoff, so a replay still has the same list key without retaining photos.
internal class MessageOutbox {
    val pending = mutableStateListOf<LocalMessage>()
    private val keys = mutableStateMapOf<String, Unit>()
    operator fun contains(id: String) = id in keys
    val empty get() = keys.isEmpty()
    val hasUnsent get() = pending.any { it.phase != SendPhase.Sent }
    val unsentFiles get() = pending.sumOf { if (it.phase == SendPhase.Sent) 0 else it.files.size }

    fun add(send: LocalMessage) {
        keys[send.id] = Unit
        pending.add(send.copy(afterMessage = pending.lastOrNull()?.id))
    }

    fun retry(send: LocalMessage): Outgoing? {
        val index = pending.indexOfFirst { it === send && it.phase == SendPhase.Failed }
        if (index < 0) return null
        val next = send.attempt.retry()
        pending[index] = send.copy(attempt = next, phase = next.initialPhase)
        return next
    }

    fun update(attempt: Outgoing, phase: SendPhase): Boolean {
        val index = pending.indexOfFirst { it.attempt === attempt }
        if (index < 0 || pending[index].phase == SendPhase.Sent ||
            pending[index].phase == SendPhase.Failed) return false
        pending[index] = pending[index].copy(phase = phase)
        return true
    }

    fun finish(attempt: Outgoing) = pending.removeAll { it.attempt === attempt }
}

internal fun QueueDraft.takeSubmission(attempt: Outgoing, provider: String, afterSeq: Long?) {
    check(delivery.attempt === attempt)
    outbox.add(LocalMessage(attempt, provider, afterSeq))
    delivery.clear(attempt)
    editor = TextFieldValue()
    files.clear()
    preferQueue = false
}
