package com.kevinzonda.paseo.feature.chat

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.composer.MessageOutbox
import com.kevinzonda.paseo.feature.composer.SendPhase

internal val Entry.sentKey get() = item.str("clientMessageId").ifEmpty { item.str("messageId") }

// Project only after turn grouping. A provisional row must never end a turn, enter
// history, or hide a reply following its echo.
internal fun outboxRows(rows: List<StreamRow>, outbox: MessageOutbox): List<StreamRow> {
    if (outbox.empty) return rows
    val waiting = outbox.pending.associateBy { it.id }
    // A legacy host may omit both IDs. Only adopt a newly appended, matching
    // text row after acceptance, and never prefer it over a keyed echo.
    val legacy = waiting.values.singleOrNull()?.takeIf { send ->
        send.phase == SendPhase.Sent && send.files.isEmpty() &&
            rows.none { it.type == "user_message" && it.entries.first().sentKey == send.id }
    }
    val seen = mutableSetOf<String>()
    val result = ArrayList<StreamRow>(rows.size + waiting.size)
    for (row in rows) {
        if (row.type != "user_message") {
            result.add(row)
            continue
        }
        val entry = row.entries.first()
        val id = entry.sentKey.ifEmpty {
            legacy?.takeIf { it.id !in seen && entry.seq > (it.afterSeq ?: -1L) &&
                entry.text == it.attempt.submission.text }?.id.orEmpty()
        }
        if (id.isEmpty() || id !in outbox) result.add(row)
        else if (seen.add(id)) result.add(row.copy(
            localKey = id, localMessage = waiting[id]?.copy(echoed = true),
        ))
    }
    // Rows are newest first. Keep failed A before a subsequent B, including
    // while B is still local or has just received its canonical sequence.
    for (send in waiting.values) {
        if (send.id in seen) continue
        val entry = Entry("local:" + send.id, json("type" to "user_message"), "", -1,
            send.attempt.submission.text)
        val index = result.indexOfFirst { row ->
            row.localMessage?.echoed == false || (send.afterMessage != null && row.localKey == send.afterMessage) ||
                (send.afterSeq != null && row.entries.first().seq <= send.afterSeq)
        }
        result.add(if (index < 0) result.size else index,
            StreamRow(listOf(entry), localKey = send.id, localMessage = send))
    }
    return result
}
