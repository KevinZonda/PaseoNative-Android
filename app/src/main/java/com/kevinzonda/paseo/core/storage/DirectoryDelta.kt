package com.kevinzonda.paseo.core.storage

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.id
import java.lang.ref.WeakReference
import org.json.JSONArray

// Both checkpoints and updates must omit capability tokens, approvals and provider configuration.
private val workFields = listOf(
    "id", "background", "internal", "title", "name", "projectDisplayName", "pinnedAt",
    "workspaceDirectory", "cwd",
)
private val agentFields = listOf(
    "id", "background", "internal", "title", "name", "workspaceId", "cwd", "model",
    "provider", "updatedAt",
)

private fun Json.project(fields: List<String>) =
    Json().also { out -> for (key in fields) if (!isNull(key)) out.put(key, get(key)) }

internal fun Directory.checkpoint(id: String) = json(
    "checkpoint" to id, "time" to time,
    "work" to JSONArray(work.map { it.project(workFields) }),
    "agents" to JSONArray(agents.map { it.project(agentFields) }),
)

// A single replaceable update always refers directly to the full encrypted index.
// HostSession replaces JSON snapshots. Never pin their live fields in the disk cache.
internal class DirectoryDelta(val checkpoint: String, data: Directory) {
    private class Row(val index: Int, row: Json) {
        val source = WeakReference(row)
        val workspace = row.str("workspaceId")
        var seen = 0L
    }

    private fun index(rows: List<Json>) =
        HashMap<String, Row>(rows.size).apply {
            rows.forEachIndexed { i, row -> put(row.id, Row(i, row)) }
        }

    private val work = index(data.work)
    private val agents = index(data.agents)
    private var pass = 0L

    fun encode(data: Directory): ByteArray? {
        pass++
        val patch = json(
            "checkpoint" to checkpoint, "time" to data.time,
            "work" to (runs(data.work, work, workFields) ?: return null),
            "agents" to (runs(data.agents, agents, agentFields) ?: return null),
        )
        return patch.toString().toByteArray().takeIf { it.size <= 128 * 1024 }
    }

    // Encode consecutive unchanged rows as [start, length]. Other rows carry the same
    // allow-listed fields as a full index. Additions, moves between workspaces and
    // removals must take the full path so old chat files and bookmarks are pruned.
    private fun runs(rows: List<Json>, base: Map<String, Row>, fields: List<String>): JSONArray? {
        if (rows.size != base.size) return null
        val result = JSONArray()
        var start = 0
        var count = 0
        for (row in rows) {
            val old = base[row.id] ?: return null
            if (old.seen == pass) return null
            old.seen = pass
            val same = old.source.get() === row
            if (count > 0 && (!same || old.index != start + count)) {
                result.put(JSONArray().put(start).put(count))
                count = 0
            }
            if (same) {
                if (count == 0) start = old.index
                count++
            } else {
                if (row.str("workspaceId") != old.workspace) return null
                result.put(row.project(fields))
            }
            if (result.length() > 128) return null
        }
        if (count > 0) result.put(JSONArray().put(start).put(count))
        return result
    }
}

internal fun Directory.updated(patch: Json): Directory {
    fun restore(base: List<Json>, runs: JSONArray) = buildList(base.size) {
        for (i in 0 until runs.length()) {
            val range = runs.optJSONArray(i)
            if (range == null) add(runs.getJSONObject(i))
            else {
                val start = range.getInt(0)
                val count = range.getInt(1)
                require(count in 1..(base.size - size) && start in 0..(base.size - count))
                addAll(base.subList(start, start + count))
            }
        }
        require(size == base.size)
    }
    return Directory(
        restore(work, patch.getJSONArray("work")), restore(agents, patch.getJSONArray("agents")),
        patch.getLong("time"),
    )
}
