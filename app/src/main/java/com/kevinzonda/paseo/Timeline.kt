package com.kevinzonda.paseo

import org.json.JSONArray

/**
 * Persist both the rendered rows and the last daemon-confirmed page cursor. Live deltas can be
 * displayed immediately offline, then reprojected authoritatively on reconnect.
 */
internal data class History(
    val epoch: String,
    val checkpoint: Long,
    val head: Long,
    val older: Json?,
    val entries: List<Entry>,
    val savedAt: Long = System.currentTimeMillis(),
) {
    fun encode() =
        json(
            "epoch" to epoch,
            "checkpoint" to checkpoint,
            "head" to head,
            "older" to older,
            "time" to savedAt,
            "rows" to
                JSONArray(
                    entries.map { row ->
                        val item =
                            if (row.item.optString("text", "") == row.text) row.item
                            else Json(row.item.toString()).put("text", row.text)
                        json("id" to row.id, "turn" to row.turn, "seq" to row.seq, "item" to item)
                    }
                ),
        )

    companion object {
        fun decode(j: Json) =
            History(
                j.getString("epoch"),
                j.getLong("checkpoint"),
                j.getLong("head"),
                j.optJSONObject("older"),
                j.getJSONArray("rows").objects().map {
                    Entry(
                        it.getString("id"),
                        it.getJSONObject("item"),
                        it.getString("turn"),
                        it.getLong("seq"),
                    )
                },
                j.getLong("time"),
            )
    }
}

data class Entry(
    val id: String,
    val item: Json,
    val turn: String,
    val seq: Long,
    val text: String = if (item.isNull("text")) "" else item.getString("text"),
) {
    val type = item.str("type")
    val callId = item.str("callId", item.str("toolCallId"))
}

/**
 * Join projected history and incoming stream deltas by epoch and sequence, including events which
 * raced the initial history request. Retain stable keys while a tool changes state.
 */
class Timeline {
    private val buffer = mutableListOf<Entry>()
    private val backlog = mutableListOf<Json>()
    private var epoch = ""
    private var last = 0L
    private var checkpoint = 0L
    private var loading = true
    var cursor: Json? = null
        private set

    fun snapshot() = buffer.toList()

    internal fun history(): History? =
        if (loading || epoch.isEmpty()) null
        else History(epoch, checkpoint, last, cursor, snapshot())

    internal fun restore(history: History) {
        epoch = history.epoch
        checkpoint = history.checkpoint
        last = history.head
        cursor = history.older
        buffer.clear()
        buffer.addAll(history.entries)
        loading = false
    }

    /**
     * The server returns fully projected rows, including anchors which started before our cursor.
     * Merge by stable identity (not by appending text). Stream packets arriving while fetching stay
     * queued until the last page is installed. Nothing is published on an incomplete catch-up.
     */
    internal fun catchUp(history: History, pages: List<Json>): Boolean {
        if (history.epoch.isEmpty() || pages.isEmpty()) return false
        var head = history.checkpoint
        val rows = history.entries.filter { it.seq <= head }.associateByTo(linkedMapOf()) { it.id }
        pages.forEachIndexed { index, page ->
            if (
                page.str("epoch") != history.epoch ||
                    page.optBoolean("reset") ||
                    page.optBoolean("gap") ||
                    page.optBoolean("staleCursor")
            )
                return false
            val first = page.optJSONObject("startCursor")?.optLong("seq")
            val end = page.optJSONObject("endCursor")?.optLong("seq") ?: head
            if (
                first != null && first != head + 1 ||
                    end < head ||
                    page.optBoolean("hasNewer") != (index < pages.lastIndex)
            )
                return false
            if (page.optBoolean("hasNewer") && end <= head) return false
            page.rows("retirements").forEach { retirement ->
                val range = retirement.getLong("retireFromSeq") until retirement.getLong("seq")
                rows.entries.removeAll { it.value.seq in range }
            }
            for (row in page.rows("entries")) {
                val next =
                    entry(
                        streamItem(row, epoch = page.str("epoch")),
                        row.str("turnId"),
                        row.getLong("seqStart"),
                    )
                rows[next.id] = next
            }
            head = end
        }
        if (head < history.head) return false
        buffer.clear()
        buffer.addAll(rows.values.sortedBy { it.seq })
        epoch = history.epoch
        last = head
        checkpoint = head
        cursor = history.older
        return replay()
    }

    fun replace(page: Json): Boolean {
        buffer.clear()
        epoch = page.str("epoch")
        last = page.obj("endCursor").optLong("seq", 0L)
        checkpoint = last
        install(page, false)
        return replay()
    }

    private fun replay(): Boolean {
        loading = false
        val waiting = backlog.toList()
        backlog.clear()
        return waiting.all { delta(it) }
    }

    fun prepend(page: Json): Boolean {
        if (
            epoch != page.str("epoch") ||
                page.optBoolean("reset") ||
                page.optBoolean("gap") ||
                page.optBoolean("staleCursor")
        )
            return false
        install(page, true)
        return true
    }

    private fun install(page: Json, prepend: Boolean) {
        val existing = buffer.mapTo(hashSetOf()) { it.id }
        val rows =
            page.rows("entries").mapNotNull { row ->
                if (row.optJSONObject("item") == null) return@mapNotNull null
                val seq = row.optLong("seqStart", row.optLong("seq", 0))
                val entry =
                    entry(streamItem(row, epoch = page.str("epoch")), row.str("turnId"), seq)
                if (existing.add(entry.id)) entry else null
            }
        if (prepend) buffer.addAll(0, rows) else buffer.addAll(rows)
        cursor = page.optJSONObject("startCursor")?.takeIf { page.optBoolean("hasOlder") }
    }

    private fun entry(item: Json, turn: String, seq: Long): Entry {
        val call = item.str("callId", item.str("toolCallId"))
        val id =
            if (item.str("type") == "tool_call" && call.isNotBlank()) "tool:$call" else "seq:$seq"
        return Entry(id, item, turn, seq)
    }

    fun delta(p: Json): Boolean {
        if (loading) {
            backlog.add(p)
            return true
        }
        val event = p.obj("event")
        val seq = p.optLong("seq", -1)
        if (p.str("epoch", epoch) != epoch || (seq > last + 1 && last > 0)) return false
        if (seq >= 0 && seq <= last) return true
        if (seq >= 0) last = seq
        if (event.str("type").startsWith("turn_"))
            streamTurnEvent(buffer, event, p.str("timestamp"))
        if (event.str("type") != "timeline") return true
        val item = event.optJSONObject("item") ?: return true
        if (seq < 0) return false
        val next =
            entry(streamItem(event, p.str("timestamp"), epoch, seq), event.str("turnId"), seq)
        val prev = buffer.lastOrNull()
        if (next.type == "tool_call") {
            val index = buffer.indexOfLast { it.id == next.id }
            if (index >= 0) {
                buffer[index] =
                    next.copy(
                        seq = buffer[index].seq,
                        item = streamMergedItem(buffer[index].item, next.item),
                    )
                return true
            }
        }
        val message = item.str("messageId")
        if (
            prev != null &&
                next.type == prev.type &&
                next.turn == prev.turn &&
                (next.type == "reasoning" ||
                    (next.type == "assistant_message" &&
                        (message.isBlank() || prev.item.str("messageId", message) == message)))
        ) {
            buffer[buffer.lastIndex] =
                prev.copy(
                    text = prev.text + next.text,
                    item = streamMergedItem(prev.item, next.item),
                )
        } else buffer.add(next)
        return true
    }
}
