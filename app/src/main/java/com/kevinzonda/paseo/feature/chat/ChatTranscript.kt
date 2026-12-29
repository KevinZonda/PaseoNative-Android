package com.kevinzonda.paseo.feature.chat

import androidx.compose.runtime.*
import com.kevinzonda.paseo.busy
import com.kevinzonda.paseo.core.TailSnapshot
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.preference.ChatDisplay
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.composer.MessageOutbox
import com.kevinzonda.paseo.feature.composer.QueueDraft

internal enum class TranscriptActivity { Loading, Running, LocalMessage, None }

// The list is newest first. Only the assistant text or reasoning at index zero changes.
internal class StreamingRows(
    private val latest: StreamRow,
    val history: List<StreamRow>,
) : AbstractList<StreamRow>(), RandomAccess {
    override val size get() = history.size + 1
    override fun get(index: Int) = if (index == 0) latest else history[index - 1]
}

@Composable
internal fun rememberOutboxRows(grouped: List<StreamRow>, outbox: MessageOutbox): List<StreamRow> {
    val prefix = (grouped as? TailSnapshot<StreamRow>)?.prefixBeforeLast
    // Sent messages keep their local keys after acknowledgement. Resolve those keys once per
    // stable history. Pending sends still need the whole timeline to find echoes and insertion points.
    if (prefix != null && outbox.pending.isEmpty()) {
        val history = remember(prefix, outbox) { outboxRows(prefix.asReversed(), outbox) }
        return remember(grouped, history) { StreamingRows(grouped.last(), history) }
    }
    return remember(grouped, outbox, outbox.pending.toList()) { outboxRows(grouped.asReversed(), outbox) }
}

internal class ChatTranscript(
    val rows: List<StreamRow>,
    val tailRunning: Boolean,
    private val compacting: Boolean = rows.any { it.pendingCompaction },
) {

    // Only Running occupies a separate list item. The terminal packet can precede idle.
    fun activity(loading: Boolean, busy: Boolean, approvalsEmpty: Boolean): TranscriptActivity = when {
        !approvalsEmpty -> TranscriptActivity.None
        loading && rows.isEmpty() -> TranscriptActivity.Loading
        !busy || compacting || rows.firstOrNull()?.settledFooter(tailRunning) != null -> TranscriptActivity.None
        rows.firstOrNull()?.localKey != null -> TranscriptActivity.LocalMessage
        else -> TranscriptActivity.Running
    }
}

@Composable
internal fun rememberTranscript(
    entries: List<Entry>,
    a: Json,
    epoch: String,
    display: ChatDisplay,
    older: Boolean,
    turns: TurnExpansion,
    inspectedCall: String?,
    pendingQuestions: Set<String>,
    draft: QueueDraft,
): ChatTranscript {
    val lastEntry = entries.lastOrNull()
    var idleTailId by remember(epoch) { mutableStateOf<String?>(null) }
    if (!a.busy) SideEffect { idleTailId = lastEntry?.id }
    val tailRunning = a.busy && a.activeTurnMatches(lastEntry, idleTailId)
    val projection = remember(epoch, display, turns.keys, older, inspectedCall) {
        StreamProjection(display, turns.keys, older, setOfNotNull(inspectedCall))
    }
    val (grouped, compacting) = remember(projection, entries, tailRunning) {
        projection.project(entries, tailRunning) to projection.hasPendingCompaction
    }
    val allRows = remember(grouped, pendingQuestions) {
        if (pendingQuestions.isEmpty()) grouped else grouped.filterNot { row ->
            val entry = row.entries.first()
            entry.isQuestionCall && ("permission-${entry.callId}" in pendingQuestions ||
                entry.callId in pendingQuestions)
        }
    }
    val outbox = draft.outbox
    val projected = rememberOutboxRows(allRows, outbox)
    if (outbox.pending.isNotEmpty()) SideEffect {
        for (row in projected) {
            val echo = row.localMessage?.takeIf { it.echoed } ?: continue
            if (outbox.finish(echo.attempt) && draft.staged === echo.attempt.staged) draft.staged = null
        }
    }
    val rows = turns.visibleRows(projected)
    return remember(rows, tailRunning, compacting) {
        // Only recheck if a filter could hide an existing compaction marker.
        ChatTranscript(rows, tailRunning, compacting && (rows === projected || rows.any { it.pendingCompaction }))
    }
}
