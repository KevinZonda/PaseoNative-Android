package com.kevinzonda.paseo.feature.chat

import androidx.compose.runtime.*
import androidx.compose.ui.unit.Dp
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.id
import kotlinx.coroutines.delay

private val Entry.sentKey get() = item.str("clientMessageId").ifEmpty { item.str("messageId") }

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
