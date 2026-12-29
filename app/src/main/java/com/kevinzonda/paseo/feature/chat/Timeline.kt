package com.kevinzonda.paseo.feature.chat

import com.kevinzonda.paseo.core.TailSnapshot
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.protocol.pluginRowId
import com.kevinzonda.paseo.core.storage.History
import com.kevinzonda.paseo.id

/**
 * Join projected history and incoming stream deltas by epoch and sequence, including events which
 * raced the initial history request. Retain stable keys while a tool changes state.
 */
class Timeline {
    private val buffer = mutableListOf<Entry>()
    // Merge metadata in wire order, but copy the growing text only once per publication.
    // A stream may interleave several anchors. Indices stay stable until a prepend or rewind.
    private val pendingText = mutableMapOf<Int, CharSequence>()
    // Invalidate on structural or earlier edits. Text deltas can reuse the prefix even
    // while an older snapshot is being rendered or written to disk.
    private var published: TailSnapshot<Entry>? = null
    private val backlog = mutableListOf<Json>()
    private var epoch = ""
    val currentEpoch get() = epoch
    private var last = 0L
    internal val currentHead get() = last
    private var checkpoint = 0L
    private var loading = true
    // A "before" page may have been read before a live rewind retired part of it.
    private var retiredBefore: Long? = null
    var cursor: Json? = null
        private set

    private fun appendText(index: Int, text: String) {
        if (text.isEmpty()) return
        // A single delta between frames needs no builder.
        when (val suffix = pendingText[index]) {
            null -> pendingText[index] = text
            is StringBuilder -> suffix.append(text)
            else -> pendingText[index] = StringBuilder(suffix).append(text)
        }
    }

    private fun flushText() {
        if (pendingText.isEmpty()) return
        for ((index, suffix) in pendingText) {
            val row = buffer[index]
            buffer[index] = row.copy(text = row.text + suffix.toString())
        }
        pendingText.clear()
    }

    private fun clearRows() {
        published = null
        pendingText.clear()
        buffer.clear()
    }

    fun snapshot(): List<Entry> {
        flushText()
        val tail = buffer.lastOrNull() ?: return emptyList()
        val previous = published
        if (previous != null && previous.last() === tail) return previous
        return TailSnapshot.replacingLast(previous ?: buffer, tail).also { published = it }
    }

    internal fun history(): History? =
        if (loading || epoch.isEmpty()) null
        else History(epoch, checkpoint, last, cursor, snapshot())

    internal fun restore(history: History) {
        clearRows()
        retiredBefore = null
        epoch = history.epoch
        checkpoint = history.checkpoint
        last = history.head
        cursor = history.older
        buffer.addAll(history.entries)
        loading = false
    }

    // A foreground check leaves the live subscription and scrollback active. Merge against
    // the rows at response time so an older page loaded in the meantime remains visible.
    internal fun resumeAfter(since: Long, pages: List<Json>): Boolean {
        val end = pages.lastOrNull()?.optJSONObject("endCursor")?.optLong("seq") ?: return false
        if (end <= last || since > last) return false
        val current = history() ?: return false
        return catchUp(current.copy(checkpoint = since), pages)
    }

    /**
     * The server returns fully projected rows, including anchors which started before our cursor.
     * Merge by stable identity (not by appending text). Stream packets arriving while fetching stay
     * queued until the last page is installed. Nothing is published on an incomplete catch-up.
     */
    internal fun catchUp(history: History, pages: List<Json>): Boolean {
        if (history.epoch.isEmpty() || pages.isEmpty()) return false
        var head = history.checkpoint
        var retired = retiredBefore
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
                val seq = retirement.optLong("seq", -1)
                val from = retirement.optLong("retireFromSeq", -1)
                if (seq <= head || seq > end || from !in 0..seq) return false
                val range = from until seq
                rows.entries.removeAll { it.value.seq in range }
                // A simultaneous "before" request can still return the pre-rewind projection.
                if (from < (history.older?.optLong("seq") ?: 0L))
                    retired = minOf(retired ?: from, from)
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
        clearRows()
        buffer.addAll(rows.values.sortedBy { it.seq })
        epoch = history.epoch
        last = head
        checkpoint = head
        cursor = history.older
        retiredBefore = retired
        return replay()
    }

    fun replace(page: Json): Boolean {
        clearRows()
        retiredBefore = null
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
        // A repeated cursor would otherwise trigger the same automatic request indefinitely.
        if (page.optBoolean("hasOlder")) {
            val next = page.optJSONObject("startCursor")?.optLong("seq", Long.MAX_VALUE) ?: Long.MAX_VALUE
            require(next < (cursor?.optLong("seq") ?: Long.MAX_VALUE)) { "History cursor did not advance" }
        }
        flushText()
        published = null
        install(page, true)
        return true
    }

    private fun install(page: Json, prepend: Boolean) {
        val existing = buffer.mapTo(hashSetOf()) { it.id }
        val rows =
            page.rows("entries").mapNotNull { row ->
                if (row.optJSONObject("item") == null) return@mapNotNull null
                val seq = row.optLong("seqStart", row.optLong("seq", 0))
                if (prepend && seq >= (retiredBefore ?: Long.MAX_VALUE)) return@mapNotNull null
                val entry =
                    entry(streamItem(row, epoch = page.str("epoch")), row.str("turnId"), seq)
                if (existing.add(entry.id)) entry else null
            }
        if (prepend) buffer.addAll(0, rows) else buffer.addAll(rows)
        cursor = page.optJSONObject("startCursor")?.takeIf { page.optBoolean("hasOlder") }
        retiredBefore = null
    }

    private fun entry(item: Json, turn: String, seq: Long): Entry {
        val call = item.str("callId", item.str("toolCallId"))
        val id =
            if (item.str("type") == "tool_call" && call.isNotBlank()) "tool:$call"
            else item.pluginRowId() ?: "seq:$seq"
        return Entry(id, item, turn, seq)
    }

    /** Preserve wire order with deltas that raced the initial snapshot or a cache catch-up. */
    fun rewind(p: Json): Boolean {
        val seq = p.optLong("seq", -1)
        val from = p.optLong("retireFromSeq", -1)
        if (p.str("epoch").isEmpty() || from !in 0..seq) return false
        return delta(
            json(
                "epoch" to p.str("epoch"),
                "seq" to seq,
                "event" to json("type" to "rewind", "retireFromSeq" to from),
            )
        )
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
        val type = event.str("type")
        if (type == "rewind") {
            val from = event.optLong("retireFromSeq", -1)
            if (seq != last + 1 || from !in 0..seq) return false
            flushText()
            if (buffer.removeAll { it.seq in from until seq }) published = null
            if (from < (cursor?.optLong("seq") ?: 0L))
                retiredBefore = minOf(retiredBefore ?: from, from)
            last = seq
            return true
        }
        if (seq >= 0) last = seq
        if (type.startsWith("turn_")) {
            flushText()
            published = null
            streamTurnEvent(buffer, event, p.str("timestamp"))
        }
        if (type != "timeline") return true
        val item = event.optJSONObject("item") ?: return true
        if (seq < 0) return false
        val anchor = p.optLong("seqStart", seq)
        val next =
            entry(streamItem(event, p.str("timestamp"), epoch, seq), event.str("turnId"), anchor)
        if (next.type == "tool_call" || next.type == "plugin") {
            val index = buffer.indexOfLast { it.id == next.id }
            if (index >= 0) {
                published = null
                buffer[index] =
                    next.copy(
                        seq = buffer[index].seq,
                        item = streamMergedItem(buffer[index].item, next.item),
                    )
                return true
            }
        }
        // New hosts name the stable row, even when another event split two text chunks.
        val index =
            if (p.isNull("seqStart")) buffer.lastIndex
            else buffer.indexOfLast { it.seq == anchor }
        val prev = buffer.getOrNull(index)
        val message = item.str("messageId")
        if (
            prev != null &&
                next.type == prev.type &&
                next.turn == prev.turn &&
                (next.type == "reasoning" ||
                    (next.type == "assistant_message" &&
                        (message.isBlank() || prev.item.str("messageId", message) == message)))
        ) {
            if (index != buffer.lastIndex) published = null
            buffer[index] = prev.copy(item = streamMergedItem(prev.item, next.item))
            appendText(index, next.text)
        } else {
            published = null
            if (prev != null && prev.id == next.id) {
                pendingText.remove(index)
                buffer[index] = next.copy(item = streamMergedItem(prev.item, next.item))
            } else buffer.add(next)
        }
        return true
    }
}
