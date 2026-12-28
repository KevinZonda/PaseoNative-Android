package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.ui

internal suspend fun Daemon.archivedAgents(query: String): List<Json> =
    rpc("fetch_agents_request", json(
        "filter" to json(
            "archivedOnly" to true,
            "includeArchived" to true,
            "query" to query.ifBlank { null },
        ),
        "page" to json("limit" to 200),
    )).rows("entries").map { it.obj("agent") }.filter { it.str("archivedAt").isNotBlank() }

internal suspend fun Daemon.restoreArchivedAgent(id: String) {
    val result = rpc("agent.unarchive.request", json("agentId" to id))
    check(result.str("agentId") == id) { ui("主机未确认恢复会话") }
}

internal suspend fun Daemon.workspaceScripts(workspace: String): List<Json> =
    rpc("workspace.script.list.request", json("workspaceId" to workspace)).rows("scripts")

internal suspend fun Daemon.setWorkspaceScriptRunning(workspace: String, script: String, running: Boolean) {
    rpc(
        if (running) "workspace.script.start.request" else "workspace.script.stop.request",
        json("workspaceId" to workspace, "scriptName" to script),
    )
}
