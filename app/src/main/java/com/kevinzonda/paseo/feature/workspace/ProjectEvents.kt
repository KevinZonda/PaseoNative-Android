package com.kevinzonda.paseo.feature.workspace

import androidx.compose.runtime.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.ui
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel

// Workspace rows are independent of the project list. Only workspace_update can remove them.
// Project and workspace syncSeq values refer to different projections.
internal fun applyProjectUpdate(spaces: List<Json>, payload: Json): List<Json> {
    if (payload.str("kind") != "upsert") return spaces
    val project = payload.obj("project")
    val id = project.str("projectId")
    if (id.isBlank() || project.str("projectDisplayName").isBlank()) return spaces
    return spaces.map { workspace ->
        if (workspace.str("projectId") != id) workspace
        else Json(workspace.toString()).apply {
            for (key in listOf("projectDisplayName", "projectCustomName", "projectCustomIconRevision",
                "projectRootPath", "projectIconRevision", "projectKind", "projectKey")) {
                if (project.has(key)) put(key, project.get(key))
            }
        }
    }
}

// A null status means there is no setup. Older hosts omit the hint, even for blocked worktrees.
internal fun Json.hasWorkspaceSetup(): Boolean =
    if (has("setupStatus")) !isNull("setupStatus")
    else str("workspaceKind") == "worktree" || str("worktreeSlug").isNotBlank()

internal fun Json.canObserveSetup() = obj("features").let {
    it.optBoolean("workspaceSetupObservation") && it.optBoolean("ownedSubscriptions")
}

// The host only starts setup by clearing a block. It cannot rerun a failed script.
internal fun Json.canRunSetup(snapshot: Json?) =
    snapshot?.str("status") == "blocked" && obj("features").optBoolean("workspaceSetupRun") &&
        workspaceAllows("workspace.read") && workspaceAllows("workspace.write")

/** One instance per socket. Never forward logs or subscription IDs across reconnects. */
internal class ProjectEvents {
    var revision by mutableIntStateOf(0)
        private set

    fun changed(payload: Json) {
        // Also reload open pickers for projects with no workspace rows.
        if (payload.str("kind") in listOf("upsert", "remove")) revision++
    }

    private class Watch(val workspace: String) {
        // An earlier subscription may still be draining before the new ID is bound.
        val updates = Channel<Json>(8, BufferOverflow.DROP_OLDEST)
        @Volatile var subscription: String? = null
    }

    private val watches = CopyOnWriteArraySet<Watch>()

    fun progress(payload: Json) {
        for (watch in watches) {
            if (watch.workspace != payload.str("workspaceId")) continue
            val subscription = watch.subscription
            if (subscription == null || subscription == payload.str("subscriptionId"))
                watch.updates.trySend(payload)
        }
    }

    suspend fun observe(
        workspace: String,
        owned: Boolean,
        request: suspend (String, Json) -> Json,
        release: (String) -> Unit,
        render: (Json?) -> Unit,
    ) {
        val watch = Watch(workspace)
        watches.add(watch)
        try {
            val fields = json("workspaceId" to workspace)
            val reply = if (owned) {
                // Keep the ID even if the panel closes while the host is replying.
                withContext(NonCancellable) {
                    request("workspace.setup.subscribe.request", fields).also {
                        watch.subscription = it.str("subscriptionId").ifBlank { null }
                    }
                }
            } else request("workspace_setup_status_request", fields)
            currentCoroutineContext().ensureActive()
            check(reply.str("workspaceId") == workspace && (!owned || watch.subscription != null)) {
                ui("工作区初始化响应无效")
            }
            var snapshot = reply.optJSONObject("snapshot")
            render(snapshot)
            while (true) {
                // Legacy hosts may not push session-wide progress. Poll only during a run.
                val next = if (!owned && snapshot?.str("status") == "running")
                    withTimeoutOrNull(3000) { watch.updates.receive() }
                else watch.updates.receive()
                if (next == null) {
                    val status = request("workspace_setup_status_request", json("workspaceId" to workspace))
                    check(status.str("workspaceId") == workspace) { ui("工作区初始化响应无效") }
                    snapshot = status.optJSONObject("snapshot")
                } else {
                    if (next.str("subscriptionId") != watch.subscription.orEmpty()) continue
                    snapshot = next
                }
                render(snapshot)
            }
        } finally {
            watches.remove(watch)
            watch.updates.close()
            watch.subscription?.let(release)
        }
    }
}
