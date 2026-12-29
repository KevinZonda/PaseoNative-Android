package com.kevinzonda.paseo.core.storage

import com.kevinzonda.paseo.core.TailSnapshot
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.protocol.Entry
import java.lang.ref.WeakReference
import org.json.JSONArray

/** Main-thread snapshots only. An incomplete stream must never replace a confirmed cursor. */
internal class RecentChats(
    private val budget: Long = minOf(8L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 16),
) {
    data class Snapshot(val history: History, val spot: ReadingSpot?)

    private class Cached(
        var snapshot: Snapshot,
        val costs: LongArray,
        val rowBytes: Long,
        val bytes: Long,
    )

    private val chats = LinkedHashMap<Conversation, Cached>(8, .75f, true)

    // If even the fixed prefix is over budget, skip repeated scans while it streams.
    // Never retain the discarded entries through this hint.
    private var oversized: WeakReference<List<Entry>>? = null

    operator fun get(key: Conversation) = chats[key]?.snapshot

    fun save(key: Conversation, history: History, spot: ReadingSpot?) {
        // Drop a superseded window even if its replacement only fits on disk. Never
        // trim rows independently of the confirmed cursor and the reading anchor.
        val prior = chats.remove(key)
        val rows = history.entries
        if (rows.size * ROW_OVERHEAD > budget) return
        val prefix = (rows as? TailSnapshot<Entry>)?.prefixBeforeLast
        if (prefix != null && oversized?.get() === prefix) return
        val base = 512L + 2L * history.epoch.length + jsonBytes(history.older, budget)
        if (base > budget) return

        val previous = prior?.snapshot?.history?.entries
        val costs = prior?.costs?.takeIf { it.size == rows.size } ?: LongArray(rows.size)
        var rowBytes = 0L
        var start = 0
        // Tail snapshots share an immutable prefix. A text delta only changes the
        // last row. After structural edits still reuse individual unchanged rows.
        if (prior != null && previous != null) {
            if (rows === previous) {
                start = rows.size
                rowBytes = prior.rowBytes
            } else if (rows is TailSnapshot && rows.sharesAllButLast(previous)) {
                start = rows.lastIndex
                rowBytes = prior.rowBytes - costs.last()
            }
        }
        for (i in start until rows.size) {
            val entry = rows[i]
            val cost = if (prior != null && previous?.getOrNull(i) === entry) prior.costs[i]
                else entry.estimatedBytes(budget - rowBytes)
            costs[i] = cost
            rowBytes += cost
            if (rowBytes > budget) {
                if (prefix != null && i < rows.lastIndex) oversized = WeakReference(prefix)
                return
            }
        }
        if (base + rowBytes > budget) return

        chats[key] = Cached(Snapshot(history, spot), costs, rowBytes, base + rowBytes)
        // At most six retained chats, so a sum avoids maintaining a separate total
        // through replacements, host purges and individual removals.
        while (chats.size > 6 || chats.values.sumOf { it.bytes } > budget) {
            chats.remove(chats.keys.first())
        }
    }

    fun position(key: Conversation, spot: ReadingSpot?) {
        val current = chats[key] ?: return
        current.snapshot = current.snapshot.copy(spot = spot)
    }

    fun forget(host: String, matches: (Conversation) -> Boolean = { true }) {
        chats.keys.removeAll { it.host == host && matches(it) }
    }

    // Estimate retained heap, including item metadata, nested tool output and inline
    // attachments. Count UTF-16 storage conservatively without serializing any JSON.
    private fun Entry.estimatedBytes(limit: Long): Long {
        val fields = ROW_OVERHEAD + 2L * id.length + 2L * turn.length +
            if (item.opt("text") === text) 0L else 2L * text.length
        return fields + jsonBytes(item, limit - fields)
    }

    private fun jsonBytes(value: Any?, limit: Long, depth: Int = 0): Long {
        if (limit <= 0 || depth > 32) return budget + 1
        return when (value) {
            is String -> 32L + 2L * value.length
            is Json -> {
                var bytes = 96L + 80L * value.length()
                val keys = value.keys()
                while (bytes <= limit && keys.hasNext()) {
                    val key = keys.next()
                    bytes += 2L * key.length + jsonBytes(value.opt(key), limit - bytes, depth + 1)
                }
                bytes
            }
            is JSONArray -> {
                var bytes = 48L + 8L * value.length()
                for (i in 0 until value.length()) {
                    if (bytes > limit) break
                    bytes += jsonBytes(value.opt(i), limit - bytes, depth + 1)
                }
                bytes
            }
            else -> 24L
        }
    }

    private companion object {
        const val ROW_OVERHEAD = 192L
    }
}
