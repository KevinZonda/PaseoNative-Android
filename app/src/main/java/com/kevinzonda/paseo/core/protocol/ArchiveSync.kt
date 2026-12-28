package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.id
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** A socket may serve overlapping archive views. Register before requesting the snapshot. */
internal class ArchiveEvents {
    private val listeners = mutableSetOf<ArchiveListener>()

    fun accept(type: String, payload: Json) {
        listeners.toList().forEach { it.accept(type, payload) }
    }

    suspend fun watch(client: Daemon, workspace: String?, render: suspend (ArchiveHead) -> Unit) {
        val prefix = if (workspace == null) "workspace.archive" else "agent.archive"
        val args = if (workspace == null) Json() else json("workspaceId" to workspace)
        while (currentCoroutineContext().isActive) {
            val listener = ArchiveListener("$prefix.update")
            listeners.add(listener)
            try {
                // Owned subscriptions reject caller-provided IDs. Capture a late reply even
                // on cancellation so its server-assigned subscription can always be released.
                val reply = withContext(NonCancellable) {
                    client.rpc("$prefix.sync.request", json("args" to args, "subscribe" to Json()))
                        .also { listener.bind(it.str("subscriptionId")) }
                }
                currentCoroutineContext().ensureActive()
                val head = ArchiveHead(workspace, reply)
                render(head)
                for (update in listener.updates) {
                    if (!head.applyUpdate(update)) break
                    render(head)
                }
            } finally {
                listeners.remove(listener)
                listener.updates.close()
                client.release(listener.id)
            }
        }
    }
}

internal class ArchiveListener(private val type: String) {
    // A dropped update creates a sequence gap. Resnapshot instead of applying stale deltas.
    val updates = Channel<Json>(Channel.CONFLATED)
    private val early = mutableMapOf<String, Json>()
    var id: String = ""
        private set

    fun accept(kind: String, payload: Json) {
        val subscription = payload.str("subscriptionId")
        if (kind != type || subscription.isBlank()) return
        if (id.isBlank()) early[subscription] = payload
        else if (subscription == id) updates.trySend(payload)
    }

    fun bind(subscription: String) {
        require(subscription.isNotBlank())
        id = subscription
        early[id]?.let { updates.trySend(it) }
        early.clear()
    }
}

internal class ArchiveHead(private val workspace: String?, reply: Json) {
    private val epoch = reply.obj("sync").str("epoch")
    private var seq = reply.obj("sync").optLong("headSeq", -1)
    private val entries = mutableMapOf<String, Json>()
    private var meta = reply.obj("snapshot").obj("meta")

    init {
        require(epoch.isNotBlank() && seq >= 0 && reply.obj("sync").str("mode") == "snapshot")
        require(reply.obj("snapshot").has("items") && meta.has("hasOlder"))
        merge(reply.obj("snapshot").rows("items"))
    }

    private fun merge(upserts: List<Json>) {
        for (entry in upserts) {
            val value = entry.obj("value")
            val id = if (workspace == null) value.str("workspaceId") else value.id
            require(id.isNotBlank() && value.str("archivedAt").isNotBlank())
            if (workspace == null && value.optBoolean("background")) entries.remove(id)
            else entries[id] = if (workspace == null) value
                else Json(value.toString()).put("workspaceId", workspace)
        }
    }

    fun applyUpdate(update: Json): Boolean {
        if (update.str("epoch") != epoch) return false
        val next = update.optLong("seq", -1)
        if (next < 0) return false
        if (next <= seq) return true
        if (update.optLong("prevSeq", -1) != seq) return false
        val delta = update.obj("event")
        if (!delta.has("upserts") || !delta.has("removals")) return false
        delta.rows("removals").forEach { entries.remove(it.id) }
        merge(delta.rows("upserts"))
        meta = delta.optJSONObject("meta") ?: meta
        seq = next
        return true
    }

    // Older archives need host pagination, and searches must use the host's full text index.
    fun rowsOrNull(query: String): List<Json>? =
        if (query.isNotBlank() || meta.optBoolean("hasOlder")) null
        else entries.entries.sortedWith(
            compareByDescending<Map.Entry<String, Json>> { it.value.str("archivedAt") }.thenBy { it.key },
        ).map { it.value }
}
