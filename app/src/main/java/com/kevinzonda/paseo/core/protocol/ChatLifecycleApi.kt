package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.busy
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui

internal fun Json.canRestoreChat() =
    workspaceAllows("workspace.write", hub = true) && obj("features").optBoolean("unarchiveAgent")

internal fun Json.sameDeleteTarget(latest: Json): Boolean =
    id.isNotBlank() && id == latest.id &&
        str("workspaceId") == latest.str("workspaceId") &&
        str("archivedAt") == latest.str("archivedAt") &&
        str("provider") == latest.str("provider") && title == latest.title

// Resuming a provider process is separate from restoring the archive entry. The host may
// approve project resources, so only resume a freshly verified handle after explicit consent.
internal fun Json.resumableHandle(): Json? = optJSONObject("persistence")?.takeIf {
    id.isNotBlank() && str("archivedAt").isNotBlank() && !busy &&
        it.str("sessionId").isNotBlank() && it.str("provider").isNotBlank() &&
        it.str("provider") == str("provider")
}

internal fun Json.checkedResume(latest: Json): Json {
    val handle = resumableHandle()
    val refreshed = latest.resumableHandle()
    check(handle != null && refreshed != null && sameDeleteTarget(latest) &&
        cwd == latest.cwd && sameHostValue(handle, refreshed)) { ui("会话已更改，请重新选择") }
    return json("handle" to refreshed)
}

internal suspend fun Daemon.deleteChat(target: Json, valid: () -> Boolean) {
    // A restored chat may have resumed while an old archive result stayed on screen.
    val latest = fetchAgent(target.id)
    check(valid() && target.sameDeleteTarget(latest)) { ui("会话已更改，请重新选择") }
    val result = rpc("delete_agent_request", json("agentId" to target.id), 90000)
    check(result.str("agentId") == target.id) { ui("主机未确认删除会话") }
}

internal suspend fun Daemon.resumeChat(agent: Json, valid: () -> Boolean): Json? {
    val latest = fetchAgent(agent.id)
    if (!valid()) return null
    return rpc("resume_agent_request", agent.checkedResume(latest), 90000)
}

internal fun Json.confirmedResume(agent: Json): Json {
    val resumed = obj("agent")
    check(str("status") == "agent_resumed" && resumed.id.isNotBlank() &&
        resumed.id == str("agentId") && resumed.str("provider") == agent.str("provider") &&
        resumed.str("workspaceId") == agent.str("workspaceId")) { ui("主机未确认恢复会话") }
    return resumed
}
