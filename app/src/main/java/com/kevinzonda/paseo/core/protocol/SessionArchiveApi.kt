package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.navigation.archivedSessionQuery
import com.kevinzonda.paseo.navigation.archivedSessions
import com.kevinzonda.paseo.navigation.archivedWorkspaceQuery
import com.kevinzonda.paseo.navigation.navigationStatus
import com.kevinzonda.paseo.ui
import org.json.JSONArray

internal fun Json.availableForArchive(workspace: String) =
    id.isNotBlank() && str("workspaceId") == workspace && str("archivedAt").isBlank() &&
        !optBoolean("internal") && !optBoolean("background") && !optBoolean("nextTurnPending") &&
        navigationStatus(this) in setOf("idle", "completed")

internal fun archiveSelection(workspace: String, selected: Set<String>, agents: List<Json>): Json {
    val known = agents.filter { it.availableForArchive(workspace) }.map { it.id }.toSet()
    check(selected.isNotEmpty() && known.containsAll(selected)) { ui("会话状态已变化，请重新选择") }
    return json("agentIds" to JSONArray(selected.toList()), "terminalIds" to JSONArray())
}

internal fun Json.archiveFailures(selected: Set<String>): Set<String> {
    val finished = rows("agents").filter { it.str("archivedAt").isNotBlank() }.map { it.str("agentId") }
    return (selected - finished) + rows("failedAgents").map { it.str("agentId") }.filter { it in selected }
}

internal suspend fun Daemon.archiveSelected(workspace: String, selected: Set<String>, agents: List<Json>): Set<String> {
    val body = archiveSelection(workspace, selected, agents)
    return rpc("close_items_request", body, 90000).archiveFailures(selected)
}

// Pre-list hosts only expose archives through agent history. Never infer a workspace
// archive from a single archived chat in an active workspace.
internal fun archivedFromHistory(entries: List<Json>, active: Set<String>): List<Json> =
    entries.groupBy { it.obj("agent").str("workspaceId") }.mapNotNull { (id, rows) ->
        if (id.isBlank() || id in active) return@mapNotNull null
        val agents = rows.map { it.obj("agent") }
        val latest = agents.maxOf { it.str("archivedAt") }
        if (latest.isBlank()) return@mapNotNull null
        val project = rows.first().obj("project")
        json(
            "workspaceId" to id,
            "name" to project.str("workspaceName", agents.first().cwd.ifBlank { id }),
            "projectName" to project.str("projectName"),
            "branch" to project.obj("checkout").str("currentBranch"),
            "agents" to JSONArray(agents),
            "archivedAt" to latest,
        )
    }.sortedByDescending { it.str("archivedAt") }

// The legacy view uses a larger, single page and updates its exclusions with the live directory.
internal suspend fun Daemon.archiveOverviewPage(query: String, listing: Boolean): Json =
    if (listing) rpc(
        "workspace.archive.list.request",
        json("limit" to 200, "query" to query.ifBlank { null }),
    )
    else rpc(
        "fetch_agent_history_request",
        json(
            "search" to query.ifBlank { null },
            "sort" to JSONArray().put(json("key" to "updated_at", "direction" to "desc")),
            "page" to json("limit" to 200),
        ),
    )

internal data class ArchivePage(val rows: List<Json>, val more: Boolean, val cursor: String? = null)

internal fun workspaceArchivePage(data: Json): ArchivePage {
    check(data.has("workspaces")) { ui("主机未返回归档工作区") }
    val rows = data.rows("workspaces").filter {
        it.str("workspaceId").isNotBlank() && it.str("archivedAt").isNotBlank()
    }
    return ArchivePage(rows, data.optBoolean("hasMore"))
}

internal suspend fun Daemon.workspaceArchives(query: String, last: Json?): ArchivePage {
    val before = last?.let {
        json("archivedAt" to it.str("archivedAt"), "workspaceId" to it.str("workspaceId"))
    }
    return workspaceArchivePage(rpc("workspace.archive.list.request", archivedWorkspaceQuery(query, before)))
}

internal fun sessionArchivePage(data: Json, workspace: String, cursor: String?): ArchivePage {
    check(data.has("entries")) { ui("主机未返回归档会话") }
    val page = data.obj("pageInfo")
    val next = page.str("nextCursor")
    val more = page.optBoolean("hasMore") && next.isNotBlank() && next != cursor
    return ArchivePage(archivedSessions(data, workspace), more, next)
}

internal suspend fun Daemon.sessionArchives(workspace: String, query: String, cursor: String?): ArchivePage {
    val data = rpc("fetch_agent_history_request", archivedSessionQuery(workspace, query, cursor))
    return sessionArchivePage(data, workspace, cursor)
}

internal fun workspaceRecoveryDescription(state: Json, id: String): String {
    check(id.isNotBlank() && state.str("workspaceId") == id) { ui("恢复目标与所选工作区不符") }
    check(state.str("kind") == "recoverable") { state.str("message", ui("此工作区无法恢复")) }
    return when (state.str("action")) {
        "restore" -> ui("将从分支重建工作树，可能执行项目配置的脚本。已删除的未提交改动无法恢复。")
        "recreate_directory" -> ui("将重建空目录，原目录中已删除的文件无法恢复。")
        "unarchive" -> ui("将重新启用该工作区并使用原有目录。")
        else -> error(ui("当前版本不支持此恢复方式"))
    }
}

internal fun Json.canUndoArchive() =
    obj("features").optBoolean("workspaceArchiveUndo") &&
        workspaceAllows("workspace.read", hub = true) && workspaceAllows("workspace.manage", hub = true)

internal suspend fun Daemon.verifyLatestArchive(archived: Json) {
    val id = archived.str("workspaceId")
    val latest = rpc(
        "workspace.archive.list.request",
        json("workspaceId" to id, "limit" to 1, "includeBackground" to true),
    ).rows("workspaces").singleOrNull()
    check(archived.str("archivedAt").isNotBlank() && latest?.str("workspaceId") == id &&
        latest.str("archivedAt") == archived.str("archivedAt")) { ui("归档记录已变化，请重新搜索") }
}

internal suspend fun Daemon.verifyRunningArchive(id: String, selected: Json) {
    val latest = fetchWorkspaceRecord(id)
    val stamp = selected.str("archivingAt")
    check(stamp.isNotBlank() && latest.id == id && latest.str("archivingAt") == stamp) {
        ui("归档记录已变化，请重新搜索")
    }
}

internal suspend fun Daemon.inspectWorkspaceRecovery(id: String): String {
    val state = rpc("workspace.recovery.inspect.request", json("workspaceId" to id)).obj("state")
    return workspaceRecoveryDescription(state, id)
}

internal suspend fun Daemon.undoWorkspaceArchive(id: String) {
    rpc("workspace.archive.undo.request", json("workspaceId" to id), 120000).verifyRecovery(id)
}

internal suspend fun Daemon.recoverWorkspace(id: String, current: () -> Boolean) {
    val response = rpc("workspace.recovery.restore.request", json("workspaceId" to id), 120000)
    if (current()) response.verifyRecovery(id)
}

private fun Json.verifyRecovery(id: String) {
    check(str("workspaceId") == id && optBoolean("accepted")) { ui("主机未确认恢复") }
}
