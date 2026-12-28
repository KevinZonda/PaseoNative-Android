package com.kevinzonda.paseo.core.protocol

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui

internal fun Json.canEditMetadata(agent: Boolean) =
    obj("features").optBoolean("entityMetadata") &&
        workspaceAllows(if (agent) "workspace.write" else "workspace.manage")

internal fun Json.canSetBase(work: Json) =
    obj("features").optBoolean("workspaceBaseBranch") && workspaceAllows("workspace.write") &&
        work.str("workspaceKind") == "worktree" && work.str("archivingAt").isBlank()

internal fun metadataPatch(text: String): Json {
    val keys = mutableSetOf<String>()
    JsonReader(text.reader()).use { reader ->
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            require(key.isNotBlank() && keys.add(key))
            reader.skipValue()
        }
        reader.endObject()
        require(reader.peek() == JsonToken.END_DOCUMENT && keys.isNotEmpty())
    }
    // Preserve JSON null so the daemon can remove the corresponding top-level key.
    return Json(text)
}

internal fun validateEntityDetail(reply: Json, id: String, agent: Boolean): Json {
    val item = reply.obj(if (agent) "agent" else "workspace")
    check(id.isNotBlank() && item.id == id && item.str("archivedAt").isBlank()) {
        ui("工作区或会话已变更，请刷新")
    }
    return item
}

private suspend fun Daemon.entityReply(id: String, agent: Boolean): Json =
    if (agent) rpc("fetch_agent_request", json("agentId" to id))
    else rpc("fetch_workspace_request", json("workspaceId" to id))

internal suspend fun Daemon.fetchAgent(id: String): Json = entityReply(id, agent = true).obj("agent")

internal suspend fun Daemon.fetchWorkspaceRecord(id: String): Json = entityReply(id, agent = false).obj("workspace")

internal suspend fun Daemon.fetchDetails(id: String, agent: Boolean): Json =
    validateEntityDetail(entityReply(id, agent), id, agent)

internal suspend fun Daemon.updateEntityMetadata(id: String, agent: Boolean, change: Json) {
    val type = if (agent) "agent.metadata.update.request" else "workspace.metadata.update.request"
    val target = if (agent) "agentId" else "workspaceId"
    val reply = rpc(type, json(target to id, "patch" to change.getJSONObject("patch")))
    check(reply.optBoolean("accepted") && reply.str(target) == id) { ui("主机未确认更改") }
}

internal suspend fun Daemon.changeWorkspaceBase(id: String, ref: String) {
    val result = rpc("workspace.base_branch.set.request", json("workspaceId" to id, "baseRef" to ref))
    check(result.optBoolean("accepted") && result.str("workspaceId") == id &&
        result.str("baseRef").isNotBlank()) { ui("主机未确认更改") }
}
