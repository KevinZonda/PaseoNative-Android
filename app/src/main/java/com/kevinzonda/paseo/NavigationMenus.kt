package com.kevinzonda.paseo

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.*
import kotlinx.coroutines.*

@Composable
internal fun NavigationMenus(
    m: PaseoModel,
    menu: String,
    target: Json?,
    filter: NavigationFilter,
    changeFilter: (NavigationFilter) -> Unit,
    setMenu: (String) -> Unit,
    go: (Page) -> Unit,
    close: () -> Unit,
    open: (Json) -> Unit,
    enter: (Json, Page) -> Unit,
    guard: (() -> Unit) -> Unit,
) {
    val dismiss = { setMenu("") }
    val online = m.daemon != null
    when (menu) {
        "filter" ->
            Sheet("筛选会话", dismiss) {
                NavigationFilter.entries
                    .filter { m.connections.any { host -> host.daemon != null } || it in setOf(NavigationFilter.All, NavigationFilter.Cached) }
                    .forEach { option ->
                        val count = m.connections.sumOf { owner ->
                            owner.agents.count { option.accepts(it, owner.daemon != null, owner.cachedIds) }
                        }
                        Line(
                            if (option == filter) I.CheckCircle else I.RadioButtonUnchecked,
                            option.label,
                            color = if (option == filter) accent else ink,
                            end = { Hint(count.toString()) },
                        ) {
                            changeFilter(option)
                            dismiss()
                        }
                    }
            }
        "hosts" ->
            Sheet("切换主机", dismiss) {
                m.hosts.forEach { h ->
                    val current = m.active?.uid == h.uid
                    Line(
                        if (current) I.CheckCircle else I.Dns,
                        h.name,
                        m.hostStatus(h),
                        color = if (current) accent else ink,
                    ) {
                        dismiss()
                        if (!current || !online)
                            guard {
                                close()
                                m.connect(h)
                            }
                    }
                }
                Line(I.Settings, "管理或添加主机") {
                    dismiss()
                    go(Page.Hosts)
                }
            }
        "more" ->
            Sheet("更多操作", dismiss) {
                if (online)
                    Line(I.Refresh, "刷新工作区") {
                        dismiss()
                        m.act { m.refresh() }
                    }
                if (online)
                    Line(I.History, "导入历史会话", "浏览当前主机上保存的会话") { setMenu("importHost") }
                Line(I.Dns, "切换主机") { setMenu("hosts") }
                Line(I.Tune, "筛选会话") { setMenu("filter") }
                if (online)
                    HostTools(m) {
                        dismiss()
                        close()
                    }
            }
        "importHost", "importWorkspace" -> {
            val workspace =
                if (menu == "importWorkspace") m.spaces.find { it.id == target?.id } else null
            val client = m.daemon
            if (client == null || (menu == "importWorkspace" && workspace == null))
                LaunchedEffect(Unit) { dismiss() }
            else key(client, workspace?.id, workspace?.cwd) {
                ImportSessions(m, client, workspace, dismiss) { agent ->
                    dismiss()
                    open(agent)
                }
            }
        }
        "workspace",
        "workspaceLabels",
        "archiveWorkspace",
        "renameWorkspace" ->
            if (online && target != null) {
                val w = m.spaces.firstOrNull { it.id == target.id }
                if (w == null) {
                    LaunchedEffect(target.id) { dismiss() }
                    return
                }
                if (menu == "workspaceLabels") WorkspaceLabels(m, w, dismiss)
                else if (menu == "archiveWorkspace") ArchiveWorkspaceDialog(m, w, dismiss)
                else if (menu == "workspace")
                    Sheet(w.title, dismiss) {
                        fun show(page: Page) {
                            dismiss()
                            enter(w, page)
                        }
                        val pinned = w.str("pinnedAt").isNotBlank()
                        Line(I.FolderOpen, "文件", w.cwd) { show(Page.Files) }
                        Line(I.History, "导入历史会话") { setMenu("importWorkspace") }
                        Line(I.Terminal, "终端") { show(Page.Terminal) }
                        Line(I.Difference, "Git 与改动") { show(Page.Git) }
                        Line(I.PlayCircleOutline, "工作区脚本") { show(Page.Scripts) }
                        WorkspaceReadAndLabelActions(m, w, setMenu)
                        if (!m.info.workspaceAllows("workspace.manage", hub = true)) return@Sheet
                        Line(I.Edit, "重命名工作区") { setMenu("renameWorkspace") }
                        if (m.info.workspaceAllows("workspace.manage"))
                            Line(I.PushPin, if (pinned) "取消置顶" else "置顶") {
                                dismiss()
                                m.act {
                                    m.client()
                                        .rpc(
                                            "workspace.pin.set.request",
                                            json("workspaceId" to w.id, "pinned" to !pinned),
                                        )
                                    m.refresh()
                                }
                            }
                        if (w.str("archivingAt").isBlank() && m.info.workspaceAllows("workspace.read", hub = true))
                            Line(I.Archive, "归档整个工作区", color = palette.error) {
                                guard { setMenu("archiveWorkspace") }
                            }
                    }
                else
                    Prompt("工作区名称", w.title, close = dismiss) { title ->
                        m.act {
                            m.client()
                                .rpc(
                                    "workspace.title.set.request",
                                    json("workspaceId" to w.id, "title" to title),
                                )
                            m.refresh()
                        }
                    }
            }
        "agent",
        "renameAgent",
        "archive" ->
            if (target != null) {
                val a = m.agents.firstOrNull { it.id == target.id } ?: return
                when (menu) {
                    "agent" ->
                        Sheet(a.title, dismiss) {
                            val status = navigationStatus(a, online)
                            val label = navigationStatusLabel(status, a.id in m.cachedIds)
                            Row(
                                Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ProviderIcon(a.str("provider"))
                                Text(
                                    a.str("model", a.str("provider")),
                                    Modifier.weight(1f).padding(horizontal = 9.dp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = 14.sp,
                                    color = muted,
                                )
                                StatusDot(status)
                                Hint(" " + label)
                            }
                            Line(
                                I.ChatBubbleOutline,
                                "打开会话",
                                listOf(a.cwd, stamp(a.str("updatedAt")))
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · "),
                            ) {
                                dismiss()
                                open(a)
                            }
                            if (online) {
                                Line(I.Edit, "重命名会话") { setMenu("renameAgent") }
                                Line(I.Archive, "归档会话", color = palette.error) {
                                    setMenu("archive")
                                }
                            }
                        }
                    "renameAgent" ->
                        if (online)
                            Prompt("会话名称", a.title, close = dismiss) { title ->
                                m.act {
                                    m.client()
                                        .rpc(
                                            "update_agent_request",
                                            json("agentId" to a.id, "name" to title),
                                        )
                                    m.reloadAgent(a.id)
                                }
                            }
                    "archive" ->
                        if (online)
                            Confirm(
                                "归档会话？",
                                if (m.hasPendingFiles(a.id) || (a.id == m.agentId && m.uploading))
                                    a.title + "\n归档会移除待发附件。"
                                else a.title,
                                dismiss,
                                "归档",
                            ) {
                                m.act {
                                    m.client()
                                        .rpc(
                                            "archive_agent_request",
                                            json("agentId" to a.id),
                                            90000,
                                        )
                                    m.refresh()
                                }
                            }
                }
            }
    }
}
