package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.feature.workspace.WorkspaceArchiveRisk
import com.kevinzonda.paseo.feature.workspace.legacyArchiveRisk
import com.kevinzonda.paseo.feature.workspace.workspaceArchiveRisk
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import org.json.JSONArray

// server_info.permissions was absent on older hosts. An explicit empty list grants nothing.
internal fun Json.workspaceAllows(permission: String, hub: Boolean = false): Boolean =
    !has("permissions") || values("permissions").any { it == permission || (hub && it == "hub.execute") }

internal const val MARK_WORKSPACE_UNREAD = "workspace.mark_unread.request"

internal fun workspaceAttentionRequest(info: Json, status: String): String? =
    when {
        !info.workspaceAllows("workspace.write") -> null
        status == "attention" || status == "failed" -> "workspace.clear_attention.request"
        status == "done" && info.obj("features").optBoolean("workspaceMarkUnread") ->
            MARK_WORKSPACE_UNREAD
        else -> null
    }

internal suspend fun Daemon.setWorkspaceAttention(workspaceId: String, request: String): Boolean {
    val result = rpc(request, json("workspaceId" to workspaceId))
    return result.str("workspaceId") == workspaceId && result.optBoolean("success")
}

internal suspend fun Daemon.setWorkspacePinned(workspaceId: String, pinned: Boolean) {
    rpc("workspace.pin.set.request", json("workspaceId" to workspaceId, "pinned" to pinned))
}

internal suspend fun Daemon.renameWorkspace(workspaceId: String, title: String) {
    rpc("workspace.title.set.request", json("workspaceId" to workspaceId, "title" to title))
}

internal suspend fun Daemon.observeWorkspaceSetup(
    workspaceId: String,
    owned: Boolean,
    render: (Json?) -> Unit,
) = projects.observe(workspaceId, owned, { type, fields -> rpc(type, fields, timeout = 10000) }, this::release, render)

internal fun Json.requireSetupResult(workspaceId: String) {
    // Another client may have cleared the block. Both values require a fresh snapshot.
    check(str("workspaceId") == workspaceId && opt("started") is Boolean) {
        ui("工作区初始化响应无效")
    }
}

internal suspend fun Daemon.runWorkspaceSetup(workspaceId: String) {
    rpc("workspace.setup.run.request", json("workspaceId" to workspaceId)).requireSetupResult(workspaceId)
}

internal class WorkspaceLabel(private val source: Json) {
    constructor(name: String, color: String) : this(json("name" to name, "color" to color))

    val name = source.str("name")
    val color = source.str("color")

    // Keep any host-provided identity fields when assigning an existing label.
    fun assignment(workspaceId: String, assigned: Boolean) =
        json("workspaceId" to workspaceId, "label" to source, "assigned" to assigned)
}

internal suspend fun Daemon.listWorkspaceLabels() =
    rpc("workspace.label.list.request").rows("labels").map { WorkspaceLabel(it) }

internal suspend fun Daemon.assignWorkspaceLabel(workspaceId: String, label: WorkspaceLabel, assigned: Boolean) {
    rpc("workspace.label.assignment.set.request", label.assignment(workspaceId, assigned))
}

internal suspend fun Daemon.updateWorkspaceLabel(name: String, newName: String, color: String) {
    rpc("workspace.label.update.request", json("name" to name, "newName" to newName, "color" to color))
}

internal suspend fun Daemon.affectedWorkspaceCount(label: String) =
    rpc("workspace.label.delete.inspect.request", json("name" to label)).optInt("affectedWorkspaceCount", -1)

internal suspend fun Daemon.deleteWorkspaceLabel(name: String) {
    rpc("workspace.label.delete.request", json("name" to name))
}

internal suspend fun Daemon.inspectWorkspaceArchives(ids: Collection<String>) =
    rpc("workspace.archive.inspect.request", json("workspaceIds" to JSONArray(ids)))

// Archive inspection reports running tasks, but doesn't count idle or background sessions.
internal suspend fun Daemon.workspaceHasNoSessions(id: String): Boolean =
    rpc("fetch_agents_request", json(
        "scope" to "active",
        "includeBackground" to true,
        "filter" to json("workspaceId" to id, "includeBackground" to true),
        "page" to json("limit" to 1),
    )).confirmsEmptyWorkspace()

internal fun Json.confirmsEmptyWorkspace(): Boolean {
    val page = obj("pageInfo")
    return problem() == null && optJSONArray("entries")?.length() == 0 &&
        page.opt("hasMore") == false && page.isNull("nextCursor") && page.optInt("totalCount", 0) == 0
}

internal suspend fun Daemon.inspectWorkspaceArchive(workspace: Json, supported: Boolean): WorkspaceArchiveRisk {
    if (supported) return workspaceArchiveRisk(inspectWorkspaceArchives(listOf(workspace.id)), workspace.id)
    val checkout = if (workspace.str("workspaceKind") == "worktree") {
        check(workspace.cwd.isNotBlank()) { ui("工作树路径不可用") }
        checkoutStatus(workspace.cwd)
    } else Json()
    return legacyArchiveRisk(checkout)
}

internal suspend fun Daemon.archiveWorkspace(workspaceId: String, force: Boolean) =
    rpc("archive_workspace_request", json("workspaceId" to workspaceId, "force" to force), timeout = 120000)
