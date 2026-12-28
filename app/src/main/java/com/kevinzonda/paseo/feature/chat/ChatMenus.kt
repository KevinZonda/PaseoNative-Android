package com.kevinzonda.paseo.feature.chat

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.TrackAccess
import com.kevinzonda.paseo.core.protocol.forkAttachment
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.LiveQueue
import com.kevinzonda.paseo.feature.composer.QueueSheet
import com.kevinzonda.paseo.feature.host.ConnectionSheet
import com.kevinzonda.paseo.navigation.LocalTabletPanels
import com.kevinzonda.paseo.navigation.TabletPaneKind

internal enum class ChatPanel {
    More, Connection, Info, Queue, Rename, Archive, Delete, Background, Heartbeats,
}

@Composable
internal fun ChatMenus(m: PaseoModel, a: Json, menu: MutableState<ChatPanel?>, queue: LiveQueue) {
    val panel = menu.value ?: return
    val close = { menu.value = null }
    val panels = LocalTabletPanels.current
    fun showSubagents() {
        close()
        m.subagents.showList()
        panels?.show(TabletPaneKind.Agents)
    }
    if (panel == ChatPanel.Connection) {
        ConnectionSheet(m, close)
        return
    }
    if (m.daemon == null && panel != ChatPanel.Info && panel != ChatPanel.Queue) {
        Sheet(ui("会话操作"), close) {
            Line(I.Search, ui("查找消息")) {
                close()
                m.navigate(Page.Search)
            }
            Line(I.AccountTree, ui("子代理")) { showSubagents() }
            Line(I.Queue, ui("消息队列")) { menu.value = ChatPanel.Queue }
            Line(I.Info, ui("会话详情")) { menu.value = ChatPanel.Info }
            Line(I.Cloud, ui("连接状态")) { menu.value = ChatPanel.Connection }
            Line(I.Settings, ui("设置")) {
                close()
                m.navigate(Page.Settings)
            }
        }
        return
    }
    when (panel) {
        // Connection is handled above. Task sheets live with their subscriptions.
        ChatPanel.Connection, ChatPanel.Background, ChatPanel.Heartbeats -> Unit
        ChatPanel.More ->
            Sheet(ui("会话操作"), close) {
                listOf(
                        Triple(I.EditNote, ui("新建会话"), Page.NewChat),
                        Triple(I.Search, ui("查找消息"), Page.Search),
                        Triple(I.Terminal, ui("终端"), Page.Terminal),
                        Triple(I.Difference, ui("Git 与改动"), Page.Git),
                        Triple(I.FolderOpen, ui("文件"), Page.Files),
                        Triple(I.PlayCircleOutline, ui("工作区脚本"), Page.Scripts),
                        Triple(I.Settings, ui("设置"), Page.Settings),
                    )
                    .forEach { (icon, label, page) ->
                        Line(icon, label) {
                            close()
                            m.navigate(page)
                        }
                    }
                val access = TrackAccess(m.info)
                if (access.canListBackgroundWork(a)) Line(I.Terminal, ui("后台任务")) { menu.value = ChatPanel.Background }
                if (access.schedules) Line(I.Schedule, ui("本会话定时任务")) { menu.value = ChatPanel.Heartbeats }
                Line(I.AccountTree, ui("子代理")) { showSubagents() }
                Line(I.Queue, ui("消息队列")) { menu.value = ChatPanel.Queue }
                Line(I.ForkRight, ui("从此会话派生"), ui("将对话历史作为新会话的附件")) {
                    close()
                    m.act {
                        val client = m.client()
                        val attachment = client.forkAttachment(a.id, Json())
                        if (m.daemon === client && m.page == Page.Chat && m.agentId == a.id) {
                            m.forkContext = attachment ?: error(ui("暂无可用历史"))
                            m.navigate(Page.NewChat)
                        }
                    }
                }
                Line(I.Edit, ui("重命名")) { menu.value = ChatPanel.Rename }
                Line(I.Sync, ui("重新同步")) {
                    close()
                    m.watch(a.id, true)
                    m.reloadAgent(a.id)
                }
                Line(I.Info, ui("会话详情")) { menu.value = ChatPanel.Info }
                Line(I.Cloud, ui("连接状态")) { menu.value = ChatPanel.Connection }
                Line(I.Archive, ui("归档会话"), dangerous = true) { menu.value = ChatPanel.Archive }
                if (m.info.workspaceAllows("workspace.write"))
                    Line(I.DeleteOutline, ui("永久删除会话"), dangerous = true) { menu.value = ChatPanel.Delete }
            }
        ChatPanel.Queue -> QueueSheet(m, a.id, queue, close)
        ChatPanel.Rename ->
            Prompt(ui("重命名"), a.title, close = close) {
                m.renameChat(it)
            }
        ChatPanel.Delete -> DeleteChatDialog(m, a, close)
        ChatPanel.Archive ->
            ArchiveConfirmation(m, setOf(a.id), ui("归档会话？"), a.title, close) {
                if (m.agentId == a.id) m.archiveChat()
            }
        ChatPanel.Info ->
            Sheet(a.title, close) {
                Line(I.SmartToy, ui("模型"), a.str("model", a.str("provider")))
                Line(I.FolderOpen, ui("工作目录"), a.cwd)
                Line(
                    I.ForkRight,
                    ui("分支"),
                    m.space?.obj("gitRuntime")?.str("currentBranch", "—").orEmpty(),
                )
                val usage = a.obj("lastUsage")
                if (usage.length() > 0)
                    Line(
                        I.DataUsage,
                        ui("上轮用量"),
                        ui("输入 ") +
                            displayCount(usage.optLong("inputTokens")) +
                            ui("  输出 ") +
                            displayCount(usage.optLong("outputTokens")) +
                            " tokens",
                    )
                SelectionContainer { Line(I.Fingerprint, ui("会话 ID"), a.id) }
                if (m.daemon != null)
                    Line(I.Refresh, ui("刷新会话")) {
                        close()
                        m.refreshChat()
                    }
            }
    }
}
