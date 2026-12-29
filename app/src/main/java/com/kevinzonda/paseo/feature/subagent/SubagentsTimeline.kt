package com.kevinzonda.paseo.feature.subagent

import androidx.compose.runtime.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.StreamProjection
import com.kevinzonda.paseo.feature.chat.Timeline
import com.kevinzonda.paseo.feature.chat.streamTurnEvent
import com.kevinzonda.paseo.id
import org.json.JSONArray

/**
 * The child protocol calls the window "rows" and sends its timeline item directly. Adapt to
 * Timeline so projection identity, rich timestamps, replay, and deduplication stay identical to the
 * parent stream. A new tail buffers events while the RPC runs.
 */
internal class SubagentLog {
    private var window = Timeline()
    private var staging: Timeline? = null
    private var generation by mutableIntStateOf(0)
    private var ready = false
    val rows by derivedStateOf {
        generation
        window.snapshot()
    }

    var cursor by mutableStateOf<Json?>(null)
        private set

    var failure by mutableStateOf(false)
    var loading by mutableStateOf(false)
        private set

    var needsRefresh by mutableStateOf(false)
        private set

    // Keep timeline order for incremental updates. Only the reverse-layout list needs newest first.
    fun project(projection: StreamProjection, child: Json?) =
        projection.project(settledChildRows(rows, child), child?.runningChild == true).asReversed()

    fun begin(older: Boolean) {
        loading = true
        if (!older) {
            staging = Timeline()
            needsRefresh = false
        }
    }

    fun finish() {
        staging = null
        loading = false
    }

    fun install(response: Json, older: Boolean): Boolean {
        val page =
            json(
                "epoch" to response.str("epoch"),
                "entries" to (response.optJSONArray("rows") ?: JSONArray()),
                "startCursor" to response.optJSONObject("startCursor"),
                "endCursor" to response.optJSONObject("endCursor"),
                "gap" to response.optBoolean("gap"),
                "hasOlder" to response.optBoolean("hasOlder"),
                "reset" to response.optBoolean("reset"),
                "staleCursor" to response.optBoolean("staleCursor"),
            )
        if (older) {
            if (!window.prepend(page)) return false
        } else {
            val fresh = staging ?: Timeline()
            if (!fresh.replace(page)) return false
            retainEarlierRows(fresh, page)
            window = fresh
            staging = null
            ready = true
        }
        cursor = window.cursor
        generation++
        return true
    }

    // Reconnecting requests a short tail even when the reader has paged back.
    // Retain only a contiguous prefix from the same, unchanged history.
    private fun retainEarlierRows(fresh: Timeline, page: Json) {
        if (!ready || fresh.cursor == null || page.optBoolean("reset") ||
            page.optBoolean("gap") || page.optBoolean("staleCursor")
        ) return
        val previous = window.history() ?: return
        val latest = fresh.history() ?: return
        if (previous.epoch != latest.epoch || latest.head < previous.head) return
        val anchor = latest.entries.firstOrNull() ?: return
        val overlap = previous.entries.indexOfFirst { it.seq == anchor.seq && it.id == anchor.id }
        if (overlap <= 0) return
        val updated = latest.entries.mapTo(hashSetOf()) { it.id }
        val prefix = previous.entries.take(overlap).filterNot { it.id in updated }
        fresh.restore(latest.copy(older = previous.older, entries = prefix + latest.entries))
    }

    fun live(payload: Json) {
        val event =
            json(
                "item" to (payload.optJSONObject("item") ?: return),
                "type" to "timeline",
            )
        val frame =
            json(
                "event" to event,
                "epoch" to payload.str("epoch"),
                "timestamp" to payload.str("timestamp"),
                "seq" to payload.optLong("seq", -1),
            )
        staging?.delta(frame)
        if (staging != null || !ready || needsRefresh || failure) return
        if (window.delta(frame)) generation++ else needsRefresh = true
    }
}

/**
 * Providers can close a session without emitting a final tool result. Stop the pending indicator
 * without claiming an outcome for unfinished tools or mutating live data.
 */
internal fun settledChildRows(rows: List<Entry>, child: Json?): List<Entry> {
    val status = child?.str("status")
    if (status !in setOf("completed", "failed", "canceled") || rows.isEmpty()) return rows
    val rendered =
        rows.mapTo(mutableListOf()) { row ->
            if (row.type == "tool_call" && row.item.str("status") == "running") {
                val copy =
                    Json().also { target ->
                        row.item.keys().forEach { key -> target.put(key, row.item.get(key)) }
                    }
                row.copy(item = copy.put("status", "unknown"))
            } else row
        }
    streamTurnEvent(rendered, json("type" to "turn_$status"), child?.str("updatedAt").orEmpty())
    return rendered
}
