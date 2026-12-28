package com.kevinzonda.paseo.core.storage

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.protocol.pluginRowId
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
                decodeEntries(j.getJSONArray("rows")),
                j.getLong("time"),
            )

        // Older caches stored a separate sequence-keyed row per plugin update. Keep the first
        // anchor and the newest payload, just as we do for live updates.
        private fun decodeEntries(rows: JSONArray): List<Entry> {
            val entries = linkedMapOf<String, Entry>()
            for (row in rows.objects()) {
                val item = row.getJSONObject("item")
                val id = item.pluginRowId() ?: row.getString("id")
                val anchor = entries[id]?.seq ?: row.getLong("seq")
                entries[id] = Entry(id, item, row.getString("turn"), anchor)
            }
            return entries.values.toList()
        }
    }
}
