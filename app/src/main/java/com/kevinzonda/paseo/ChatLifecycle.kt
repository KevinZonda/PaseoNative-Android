package com.kevinzonda.paseo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

internal fun Json.canRestoreChat() =
    workspaceAllows("workspace.write", hub = true) && obj("features").optBoolean("unarchiveAgent")

internal fun Json.sameDeleteTarget(latest: Json): Boolean =
    id.isNotBlank() && id == latest.id &&
        str("workspaceId") == latest.str("workspaceId") &&
        str("archivedAt") == latest.str("archivedAt") &&
        str("provider") == latest.str("provider") && title == latest.title

@Composable
internal fun DeleteChatDialog(m: PaseoModel, a: Json, close: () -> Unit, deleted: () -> Unit = {}) {
    val client = remember { m.daemon } ?: return
    val target = remember { a }
    val page = remember { m.page }
    fun current() = m.daemon === client && m.page == page &&
        (page != Page.Chat || m.agentId == target.id) && m.info.workspaceAllows("workspace.write")
    Confirm(
        ui("永久删除会话？"),
        ui("将停止并永久删除「{0}」上的会话「{1}」和全部聊天记录。删除后无法恢复。", client.host.name, target.title),
        close, ui("永久删除"), dangerous = true,
    ) {
        if (!current()) {
            m.error = ui("会话或连接已变更，请重试")
            return@Confirm
        }
        m.act {
            // A restored chat may have resumed while an old archive result stayed on screen.
            val args = json("agentId" to target.id)
            val latest = client.rpc("fetch_agent_request", args).obj("agent")
            check(current() && target.sameDeleteTarget(latest)) { ui("会话已更改，请重新选择") }
            val result = client.rpc("delete_agent_request", json("agentId" to target.id), 90000)
            check(result.str("agentId") == target.id) { ui("主机未确认删除会话") }
            if (m.daemon !== client) return@act
            m.removeAgent(target.id)
            deleted()
            m.refresh(client)
        }
    }
}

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

@Composable
internal fun ResumeSession(m: PaseoModel, agent: Json, dismiss: () -> Unit) {
    val client = remember { m.daemon } ?: return
    fun valid() = client === m.daemon && m.page == Page.Archive &&
        m.info.workspaceAllows("workspace.write") && m.info.workspaceAllows("workspace.read")
    Confirm(
        ui("恢复并启动会话？"),
        ui("将在主机 {0} 上启动 {1}，并允许提供方使用该项目的资源。请确认你信任此目录。", client.host.name, agent.title) +
            "\n" + agent.cwd,
        dismiss, ui("恢复并启动"), dangerous = true,
    ) {
        if (!valid()) return@Confirm
        m.act {
            val latest = client.rpc("fetch_agent_request", json("agentId" to agent.id)).obj("agent")
            if (!valid()) return@act
            val reply = client.rpc("resume_agent_request", agent.checkedResume(latest), 90000)
            if (!valid()) return@act
            m.refresh(client)
            val resumed = reply.obj("agent")
            check(reply.str("status") == "agent_resumed" && resumed.id.isNotBlank() &&
                resumed.id == reply.str("agentId") && resumed.str("provider") == agent.str("provider") &&
                resumed.str("workspaceId") == agent.str("workspaceId")) { ui("主机未确认恢复会话") }
            if (valid()) m.open(resumed)
        }
    }
}
