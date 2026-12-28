package com.kevinzonda.paseo.feature.chat

import androidx.compose.runtime.*
import androidx.compose.ui.unit.Dp
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.composer.ImageOutbox
import com.kevinzonda.paseo.id
import kotlinx.coroutines.delay

internal val Entry.sentKey get() = item.str("clientMessageId").ifEmpty { item.str("messageId") }

// Project only after turn grouping. A provisional row must never end a turn, enter
// history, satisfy the text-send scroll latch, or hide a reply following its echo.
internal fun imageRows(rows: List<StreamRow>, outbox: ImageOutbox): List<StreamRow> {
    if (outbox.empty) return rows
    val waiting = outbox.pending.associateBy { it.id }
    val seen = mutableSetOf<String>()
    val result = mutableListOf<StreamRow>()
    for (row in rows) {
        val id = if (row.type == "user_message") row.entries.first().sentKey else ""
        if (id !in outbox) result.add(row)
        else if (seen.add(id)) result.add(row.copy(
            imageKey = id, imageSend = waiting[id]?.copy(echoed = true),
        ))
    }
    // Rows are newest first. Keep failed A before a subsequent B, including
    // while B is still local or has just received its canonical sequence.
    for (send in waiting.values) {
        if (send.id in seen) continue
        val entry = Entry("image:" + send.id, json("type" to "user_message"), "", -1,
            send.attempt.submission.text)
        val index = result.indexOfFirst { row ->
            row.imageSend?.echoed == false || (send.afterImage != null && row.imageKey == send.afterImage) ||
                (send.afterSeq != null && row.entries.first().seq <= send.afterSeq)
        }
        result.add(if (index < 0) result.size else index,
            StreamRow(listOf(entry), imageKey = send.id, imageSend = send))
    }
    return result
}

// The echo can beat its receipt by a frame. Keep that tail with the draft
// until the editor can release its height. Never block a slow or lost receipt.
@Composable
internal fun chatEntries(entries: List<Entry>, sendingId: String?): List<Entry> {
    if (sendingId == null) return entries
    val index = entries.indexOfLast { it.type == "user_message" && it.sentKey == sendingId }
    if (index < 0) return entries
    var expired by remember(sendingId) { mutableStateOf(false) }
    LaunchedEffect(sendingId) {
        delay(200)
        expired = true
    }
    return if (expired) entries else entries.subList(0, index)
}

// The receipt and the canonical timeline can arrive in either order. Older
// hosts without a message key can still identify a new prompt by its row.
internal data class SentMessage(val key: String, val previousUser: String?, val inset: Dp) {
    fun visibleIn(entries: List<Entry>): Boolean {
        for (i in entries.indices.reversed()) {
            val entry = entries[i]
            if (entry.type != "user_message") continue
            val id = entry.sentKey
            if (id == key) return true
            if (entry.id == previousUser) return false
            if (id.isEmpty()) return true
        }
        return false
    }
}
