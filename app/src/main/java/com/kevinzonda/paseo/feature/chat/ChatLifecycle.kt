package com.kevinzonda.paseo.feature.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.protocol.confirmedResume
import com.kevinzonda.paseo.core.protocol.deleteChat
import com.kevinzonda.paseo.core.protocol.resumeChat
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.design.Confirm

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
            client.deleteChat(target, ::current)
            if (m.daemon !== client) return@act
            m.removeAgent(target.id)
            deleted()
            m.refresh(client)
        }
    }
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
            val reply = client.resumeChat(agent, ::valid) ?: return@act
            if (!valid()) return@act
            m.refresh(client)
            val resumed = reply.confirmedResume(agent)
            if (valid()) m.open(resumed)
        }
    }
}
