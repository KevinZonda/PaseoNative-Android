package com.kevinzonda.paseo.feature.chat

import androidx.compose.runtime.*
import com.kevinzonda.paseo.busy
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.preference.ChatDisplay
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.composer.QueueDraft

internal enum class TranscriptActivity { Loading, Running, LocalMessage, None }

internal class ChatTranscript(val rows: List<StreamRow>, val tailRunning: Boolean) {
    private val compacting = rows.any { it.pendingCompaction }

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
    val grouped = remember(projection, entries, tailRunning) {
        projection.project(entries, tailRunning).asReversed()
    }
    val allRows = remember(grouped, pendingQuestions) {
        if (pendingQuestions.isEmpty()) grouped else grouped.filterNot { row ->
            val entry = row.entries.first()
            entry.isQuestionCall && ("permission-${entry.callId}" in pendingQuestions ||
                entry.callId in pendingQuestions)
        }
    }
    val outbox = draft.outbox
    val projected = remember(allRows, outbox, outbox.pending.toList()) { outboxRows(allRows, outbox) }
    if (outbox.pending.isNotEmpty()) SideEffect {
        for (row in projected) {
            val echo = row.localMessage?.takeIf { it.echoed } ?: continue
            if (outbox.finish(echo.attempt) && draft.staged === echo.attempt.staged) draft.staged = null
        }
    }
    val rows = turns.visibleRows(projected)
    return remember(rows, tailRunning) { ChatTranscript(rows, tailRunning) }
}
