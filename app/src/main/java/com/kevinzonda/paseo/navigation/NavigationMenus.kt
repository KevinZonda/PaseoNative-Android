package com.kevinzonda.paseo.navigation

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.menu.CouiMenuItem
import com.itos.coui.menu.Menu
import com.itos.coui.menu.couiMenuAnchor
import com.itos.coui.menu.rememberCouiMenuAnchor
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.*
import com.kevinzonda.paseo.feature.host.ConnectionSheet
import com.kevinzonda.paseo.feature.provider.ProviderIcon
import com.kevinzonda.paseo.feature.workspace.*
import kotlinx.coroutines.*

internal fun PaseoModel.filterCounts() = navigationCounts(connections)

@Composable
internal fun SessionFilterButton(
    counts: Map<NavigationFilter, Int>,
    filter: NavigationFilter,
    changeFilter: (NavigationFilter) -> Unit,
) {
    val anchor = rememberCouiMenuAnchor()
    var expanded by remember { mutableStateOf(false) }
    // Keep the previous snapshot during the exit animation. Avoid counting sessions on every frame.
    var choices by remember { mutableStateOf<List<Pair<NavigationFilter, Int>>>(emptyList()) }
    Box {
        Action(I.FilterList, ui("筛选会话"), Modifier.couiMenuAnchor(anchor),
            tint = if (filter != NavigationFilter.All) accent else ink) {
            choices = counts.toList()
            anchor.open { expanded = true }
        }
        if (choices.isNotEmpty()) {
            Menu(
                expanded = expanded,
                anchor = anchor,
                items = choices.map { (option, count) ->
                    CouiMenuItem(option, "${option.label} $count", selected = option == filter)
                },
                showSelectionCheckmark = true,
                onDismissRequest = { expanded = false },
                onItemClick = { choice ->
                    expanded = false
                    changeFilter(choice.value)
                },
            )
        }
    }
}

@Composable
internal fun DraftActions(
    m: PaseoModel,
    workspace: String,
    draftKey: String,
    dismiss: () -> Unit,
    workspaceActions: () -> Unit,
) {
    val group = m.tabs.groupFor(workspace)
    val tab = group.tabs.find { it.kind == TabKind.Draft && it.key == draftKey }
    if (tab == null) {
        LaunchedEffect(workspace, draftKey) { dismiss() }
        return
    }
    var action by remember(workspace, draftKey) { mutableStateOf("") }
    when (action) {
        "rename" -> Prompt(ui("重命名"), tab.title, ui("会话标题（可选）"), dismiss) {
            m.tabs.renameDraft(workspace, draftKey, it)
        }
        "discard" -> Confirm(
            ui("丢弃草稿？"),
            ui("将移除 {0} 个未发送的会话草稿。已有会话和终端会保留。", 1),
            dismiss, ui("丢弃并关闭"), dangerous = true,
        ) { m.tabs.closeDraft(workspace, tab, confirmed = true) }
        else -> Sheet(ui("草稿操作"), dismiss) {
            Line(I.Edit, ui("重命名")) { action = "rename" }
            Line(I.Close, ui("关闭草稿")) {
                if (m.tabs.isEmptyDraft(tab)) {
                    dismiss()
                    m.tabs.closeDraft(workspace, tab)
                } else action = "discard"
            }
            val count = group.tabs.count(m.tabs::isEmptyDraft)
            if (count > 0) {
                Line(I.DeleteOutline, ui("清理空白草稿"), ui("此工作区有 {0} 个空白草稿", count), color = palette.error) {
                    dismiss()
                    m.tabs.clearEmptyDrafts(workspace)
                }
            }
            Line(I.FolderOpen, ui("工作区操作"), click = workspaceActions)
        }
    }
}

@Composable
internal fun NavigationMenus(
    m: PaseoModel,
    menu: String,
    target: Json?,
    draftKey: String,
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
        "draft" -> if (target != null) {
            DraftActions(m, target.id, draftKey, dismiss) {
                setMenu(if (online) "workspace" else "connection")
            }
        }
        "filter" ->
            Sheet(ui("筛选会话"), dismiss) {
                m.filterCounts().forEach { (option, count) ->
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
        "connection" -> ConnectionSheet(m, dismiss)
        "hosts" ->
            Sheet(ui("切换主机"), dismiss) {
                m.hosts.forEach { h ->
                    val current = m.active?.uid == h.uid
                    Line(
                        if (current) I.CheckCircle else I.Dns,
                        h.name,
                        m.hostStatus(h),
                        color = if (current) accent else ink,
                        modifier = Modifier.semantics {
                            selected = current
                            onClick(label = if (current) ui("连接状态") else ui("切换主机"), action = null)
                        },
                    ) {
                        if (current) setMenu("connection")
                        else guard {
                            dismiss()
                            close()
                            m.connect(h)
                        }
                    }
                }
                Line(I.Cloud, ui("连接状态")) { setMenu("connection") }
                Line(I.Settings, ui("管理或添加主机")) {
                    dismiss()
                    go(Page.Hosts)
                }
            }
        "more" ->
            PaseoSheet(
                dismiss, title = ui("更多操作"), scrollable = true,
                trailing = if (online) workspaceRefreshAction(m.activeSession?.refreshing == true) {
                    m.act { if (m.activeSession?.refreshing == false) m.refresh() }
                } else null,
            ) {
                if (online)
                    Line(I.History, ui("导入历史会话"), ui("浏览当前主机上保存的会话")) { setMenu("importHost") }
                if (online && m.info.canOpenHostProject())
                    Line(I.FolderOpen, ui("打开项目目录")) { setMenu("openHostProject") }
                Line(I.Settings, ui("设置")) {
                    dismiss()
                    go(Page.Settings)
                }
                Line(I.Search, ui("搜索与命令")) {
                    dismiss()
                    guard { go(Page.CommandCenter) }
                }
                if (!LocalWorkspaceLayout.current.split)
                    Line(I.ManageSearch, ui("筛选侧栏列表")) { setMenu("search") }
                if (m.page == Page.Chat)
                    Line(I.GridView, ui("所有工作区")) {
                        dismiss()
                        guard { close(); m.home() }
                    }
                if (online)
                    HostTools(m) {
                        dismiss()
                        close()
                    }
            }
        "openHostProject" -> OpenHostProject(m, dismiss) { workspace ->
            dismiss()
            enter(workspace, Page.Files)
        }
        "bulkArchive" -> if (target != null) ArchiveSelection(m, target, dismiss)
        else LaunchedEffect(Unit) { dismiss() }
        "workspaceEditor" -> if (target != null && online && m.info.canUseRemoteEditor())
            RemoteEditorPicker(m, target.cwd, ".", dismiss)
        else LaunchedEffect(Unit) { dismiss() }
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
                        if (LocalWorkspaceLayout.current.split)
                            Line(I.Add, ui("在此新建会话")) { show(Page.NewChat) }
                        Line(I.FolderOpen, ui("文件"), w.cwd) { show(Page.Files) }
                        Line(I.History, ui("导入历史会话")) { setMenu("importWorkspace") }
                        Line(I.Terminal, ui("终端")) { show(Page.Terminal) }
                        Line(I.Difference, ui("Git 与改动")) { show(Page.Git) }
                        Line(I.PlayCircleOutline, ui("工作区脚本")) { show(Page.Scripts) }
                        if (m.info.canUseRemoteEditor())
                            Line(I.Computer, ui("在主机编辑器中打开")) { setMenu("workspaceEditor") }
                        if (m.info.workspaceAllows("workspace.manage") &&
                            m.agents.count { it.availableForArchive(w.id) } > 1)
                            Line(I.Archive, ui("批量归档会话")) { setMenu("bulkArchive") }
                        ProjectActions(m, w)
                        WorkspaceReadAndLabelActions(m, w, setMenu)
                        if (!m.info.workspaceAllows("workspace.manage", hub = true)) return@Sheet
                        Line(I.Edit, ui("重命名工作区")) { setMenu("renameWorkspace") }
                        if (m.info.workspaceAllows("workspace.manage"))
                            Line(I.PushPin, if (pinned) ui("取消置顶") else ui("置顶")) {
                                dismiss()
                                m.act {
                                    m.client().setWorkspacePinned(w.id, !pinned)
                                    m.refresh()
                                }
                            }
                        if (w.str("archivingAt").isBlank() && m.info.workspaceAllows("workspace.read", hub = true))
                            Line(I.Archive, ui("归档整个工作区"), color = palette.error) {
                                guard { setMenu("archiveWorkspace") }
                            }
                    }
                else
                    Prompt(ui("工作区名称"), w.title, close = dismiss) { title ->
                        m.act {
                            m.client().renameWorkspace(w.id, title)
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
                            val status = navigationStatus(a)
                            val label = navigationStatusLabel(status, a)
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
                                StatusDot(status, animate = online)
                                Hint(" " + label)
                            }
                            Line(
                                I.ChatBubbleOutline,
                                ui("打开会话"),
                                listOf(a.cwd, stamp(a.str("updatedAt")))
                                    .filter { it.isNotBlank() }
                                    .joinToString("  "),
                            ) {
                                dismiss()
                                open(a)
                            }
                            if (online) {
                                if (LocalWorkspaceLayout.current.split)
                                    m.spaces.firstOrNull { it.id == a.str("workspaceId") }?.let { w ->
                                        Line(I.Add, ui("在此新建会话"), w.title) {
                                            dismiss()
                                            enter(w, Page.NewChat)
                                        }
                                    }
                                Line(I.Edit, ui("重命名会话")) { setMenu("renameAgent") }
                                EntityDetailsEntry(m, a, agent = true)
                                Line(I.Archive, ui("归档会话"), color = palette.error) {
                                    setMenu("archive")
                                }
                            }
                        }
                    "renameAgent" ->
                        if (online)
                            Prompt(ui("会话名称"), a.title, close = dismiss) { title ->
                                m.act {
                                    m.client().renameAgent(a.id, title)
                                    m.reloadAgent(a.id)
                                }
                            }
                    "archive" ->
                        if (online)
                            ArchiveConfirmation(m, setOf(a.id), ui("归档会话？"), a.title, dismiss) {
                                m.act {
                                    m.client().archiveAgent(a.id)
                                    m.refresh()
                                }
                            }
                }
            }
    }
}
