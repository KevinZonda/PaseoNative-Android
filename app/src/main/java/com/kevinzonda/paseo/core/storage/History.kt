package com.kevinzonda.paseo.core.storage

import com.kevinzonda.paseo.core.TailSnapshot
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.protocol.pluginRowId
import java.lang.ref.WeakReference
import org.json.JSONArray

// Nested message fields are immutable once published. Copy only the object whose
// top-level field changes, without serializing and reparsing images or tool output.
internal fun Entry.cacheItemWith(field: String, value: Any) = Json().also { copy ->
    item.keys().forEach { key -> if (key != field) copy.put(key, item.get(key)) }
    copy.put(field, value)
}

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
    private fun metadata() =
        json(
            "epoch" to epoch,
            "checkpoint" to checkpoint,
            "head" to head,
            "older" to older,
            "time" to savedAt,
        )

    private fun Entry.encodedRow(): Json {
        val data = if (item.optString("text", "") == text) item else cacheItemWith("text", text)
        return json("id" to id, "turn" to turn, "seq" to seq, "item" to data)
    }

    private fun encodeRows(rows: List<Entry>) = JSONArray().apply {
        for (row in rows) put(row.encodedRow())
    }

    fun encode(): Json = metadata().put("rows", encodeRows(entries))

    // Only the active disk writer holds this buffer. The list is the immutable prefix
    // shared by successive tail snapshots. A prepend, rewind or earlier edit replaces it.
    internal class Prefix(rows: List<Entry>, val bytes: ByteArray) {
        val source = WeakReference(rows)
    }

    internal fun prefix(previous: Prefix?): Prefix? {
        val rows = (entries as? TailSnapshot)?.prefixBeforeLast ?: return null
        if (rows.size < 128) return null
        if (previous?.source?.get() === rows) return previous
        // Retain the array up to (but excluding) its closing bracket. All values,
        // including the final row and metadata, are escaped by the JSON encoder.
        val bytes = encodeRows(rows).toString().dropLast(1).toByteArray()
        return Prefix(rows, bytes)
    }

    internal fun encodeParts(prefix: Prefix): Array<ByteArray> {
        val start = metadata().toString().dropLast(1) + ",\"rows\":"
        val end = "," + entries.last().encodedRow().toString() + "]}"
        return arrayOf(start.toByteArray(), prefix.bytes, end.toByteArray())
    }

    companion object {
        fun decode(j: Json) =
            History(
                j.getString("epoch"),
                j.getLong("checkpoint"),
                j.getLong("head"),
                j.optJSONObject("older"),
                decodeEntries(j.getJSONArray("rows")),
                j.getLong("time"),
            )

        // Older caches stored a separate sequence-keyed row per plugin update. Keep the first
        // anchor and the newest payload, just as we do for live updates.
        private fun decodeEntries(rows: JSONArray): List<Entry> {
            val entries = linkedMapOf<String, Entry>()
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val item = row.getJSONObject("item")
                val id = item.pluginRowId() ?: row.getString("id")
                val anchor = entries[id]?.seq ?: row.getLong("seq")
                entries[id] = Entry(id, item, row.getString("turn"), anchor)
            }
            return entries.values.toList()
        }
    }
}
