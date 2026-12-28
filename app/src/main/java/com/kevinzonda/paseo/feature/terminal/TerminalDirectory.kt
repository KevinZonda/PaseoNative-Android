package com.kevinzonda.paseo.feature.terminal

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.listTerminals
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel

internal fun Json.canWriteTerminal() =
    workspaceAllows("workspace.read") && workspaceAllows("workspace.write")

// Match the bundled screen.js theme for applications that query the PTY palette.
internal fun terminalDefaultColors() =
    json("background" to "#101216", "foreground" to "#e7e9f2", "cursor" to "#9cbcff")

internal fun Json.terminalDirectory(workspaceId: String, subscription: String): List<Json>? {
    if (str("workspaceId", workspaceId) != workspaceId || str("subscriptionId") != subscription ||
        optJSONArray("terminals") == null) return null
    return rows("terminals").filter {
        it.id.isNotBlank() && it.str("workspaceId", workspaceId) == workspaceId
    }
}

internal suspend fun Daemon.observeWorkspaceTerminals(workspace: Json, show: (List<Json>) -> Unit) {
    val updates = Channel<Json>(16, BufferOverflow.DROP_OLDEST)
    terminalDirectories.add(updates)
    var subscription: String? = null
    fun query() = json("workspaceId" to workspace.id, "cwd" to workspace.cwd)
    try {
        // The initial terminals_changed carries requestId. Register first so a rename
        // arriving immediately after that reply is not lost before the UI resumes.
        val first = try {
            withContext(NonCancellable) {
                rpc("subscribe_terminals_request", query()).also { subscription = it.str("subscriptionId") }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // A host without directory streaming can still serve individual lists.
            listTerminals(workspace.id, workspace.cwd)
        }
        currentCoroutineContext().ensureActive()
        show(checkNotNull(first.terminalDirectory(workspace.id, subscription.orEmpty())) {
            ui("未能获取终端列表")
        })
        val owner = subscription ?: return
        for (update in updates) update.terminalDirectory(workspace.id, owner)?.let(show)
    } finally {
        terminalDirectories.remove(updates)
        updates.cancel()
        if (subscription == "") runCatching { send("unsubscribe_terminals_request", query()) }
        else release(subscription)
    }
}

internal fun terminalRestoreOptions(cols: Int, rows: Int, writable: Boolean) =
    json("mode" to "visible-snapshot", "scrollbackLines" to 500).apply {
        if (writable) put("size", json("cols" to cols, "rows" to rows))
    }
