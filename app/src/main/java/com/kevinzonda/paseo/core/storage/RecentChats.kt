package com.kevinzonda.paseo.core.storage

import com.kevinzonda.paseo.feature.chat.History

/** Main-thread snapshots only. An incomplete stream must never replace a confirmed cursor. */
internal class RecentChats {
    data class Snapshot(val history: History, val spot: ReadingSpot?)

    private val chats = LinkedHashMap<Conversation, Snapshot>(8, .75f, true)

    operator fun get(key: Conversation) = chats[key]

    fun save(key: Conversation, history: History, spot: ReadingSpot?) {
        // Don't truncate a history: its cursor and the user's scroll anchor describe the full window.
        // Large windows still use the encrypted on-disk copy.
        if (history.entries.size > 512 || history.entries.sumOf { it.text.length.toLong() } > 512 * 1024) {
            chats.remove(key)
            return
        }
        chats[key] = Snapshot(history, spot)
        if (chats.size > 6) chats.remove(chats.keys.first())
    }

    fun position(key: Conversation, spot: ReadingSpot?) {
        val current = chats[key] ?: return
        chats[key] = current.copy(spot = spot)
    }

    fun forget(host: String, matches: (Conversation) -> Boolean = { true }) {
        chats.keys.removeAll { it.host == host && matches(it) }
    }
}
