package com.kevinzonda.paseo.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.semantics.*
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

private enum class DraftAction { Menu, Rename, Discard }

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
    var action by remember(workspace, draftKey) { mutableStateOf(DraftAction.Menu) }
    when (action) {
        DraftAction.Rename -> Prompt(ui("重命名"), tab.title, ui("会话标题（可选）"), dismiss) {
            m.tabs.renameDraft(workspace, draftKey, it)
        }
        DraftAction.Discard -> Confirm(
            ui("丢弃草稿？"),
            ui("将移除 {0} 个未发送的会话草稿。已有会话和终端会保留。", 1),
            dismiss, ui("丢弃并关闭"), dangerous = true,
        ) { m.tabs.closeDraft(workspace, tab, confirmed = true) }
        DraftAction.Menu -> Sheet(ui("草稿操作"), dismiss) {
            Line(I.Edit, ui("重命名")) { action = DraftAction.Rename }
            Line(I.Close, ui("关闭草稿")) {
                if (m.tabs.isEmptyDraft(tab)) {
                    dismiss()
                    m.tabs.closeDraft(workspace, tab)
                } else action = DraftAction.Discard
            }
            val count = group.tabs.count(m.tabs::isEmptyDraft)
            if (count > 0) {
                Line(I.DeleteOutline, ui("清理空白草稿"), ui("此工作区有 {0} 个空白草稿", count), dangerous = true) {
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
    menu: NavigationMenu?,
    projects: List<NavigationProject>,
    filter: NavigationFilter,
    changeFilter: (NavigationFilter) -> Unit,
    setMenu: (NavigationMenu?) -> Unit,
    search: () -> Unit,
    go: (Page) -> Unit,
    close: () -> Unit,
    open: (Json) -> Unit,
    enter: (Json, Page) -> Unit,
    guard: (() -> Unit) -> Unit,
) {
    if (menu == null) return
    val dismiss = { setMenu(null) }
    val online = m.daemon != null
    if (!online && menu.requiresConnection()) {
        LaunchedEffect(menu) { dismiss() }
        return
    }
    when (menu) {
        is NavigationMenu.Project -> {
            val project = projects.firstOrNull { it.key == menu.key }
            if (project == null) {
                LaunchedEffect(menu) { dismiss() }
                return
            }
            Sheet(if (menu.create) ui("选择工作区") else project.name, dismiss) {
                if (!menu.create) ProjectActions(m, project.first)
                project.workspaces.forEach { section ->
                    val w = section.workspace
                    val hint = section.agents.singleOrNull()?.title ?: w.cwd
                    Line(if (menu.create) I.Add else I.FolderOpen, workspaceIdentity(w), hint) {
                        if (menu.create) {
                            dismiss()
                            enter(w, Page.NewChat)
                        } else setMenu(workspaceMenu(w.id, online))
                    }
                }
            }
        }
        is NavigationMenu.RemoteAgent -> {
            // Host-local IDs can collide. Don't activate the host merely to inspect a row.
            val owner = m.pool[menu.hostId]
            val agent = owner?.agents?.firstOrNull { it.id == menu.agentId }
            if (owner == null || agent == null) {
                LaunchedEffect(menu) { dismiss() }
                return
            }
            Sheet(agent.title, dismiss) {
                val workspace = agent.str("workspaceId")
                fun visit(newChat: Boolean) = guard {
                    if (m.openOnHost(owner.host, workspace, if (newChat) "" else agent.id)) {
                        dismiss()
                        close()
                        if (newChat) m.navigate(Page.NewChat)
                    }
                }
                Line(I.ChatBubbleOutline, ui("打开会话"), owner.host.name) { visit(false) }
                owner.spaces.firstOrNull { it.id == workspace && it.id.isNotBlank() && !it.optBoolean("background") }
                    ?.let { w -> Line(I.Add, ui("在此新建会话"), w.title) { visit(true) } }
            }
        }
        is NavigationMenu.Draft ->
            DraftActions(m, menu.workspaceId, menu.draftKey, dismiss) {
                setMenu(workspaceMenu(menu.workspaceId, online))
            }
        NavigationMenu.Filter ->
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
        NavigationMenu.Connection -> ConnectionSheet(m, dismiss)
        NavigationMenu.Hosts ->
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
                        if (current) setMenu(NavigationMenu.Connection)
                        else guard {
                            dismiss()
                            close()
                            m.connect(h)
                        }
                    }
                }
                Line(I.Cloud, ui("连接状态")) { setMenu(NavigationMenu.Connection) }
                Line(I.Settings, ui("管理或添加主机")) {
                    dismiss()
                    go(Page.Hosts)
                }
            }
        NavigationMenu.More ->
            PaseoSheet(
                dismiss, title = ui("更多操作"), scrollable = true,
                trailing = if (online) workspaceRefreshAction(m.activeSession?.refreshing == true) {
                    m.act { if (m.activeSession?.refreshing == false) m.refresh() }
                } else null,
            ) {
                if (online)
                    Line(I.History, ui("导入历史会话"), ui("浏览当前主机上保存的会话")) { setMenu(NavigationMenu.ImportHost) }
                if (online && m.info.canOpenHostProject())
                    Line(I.FolderOpen, ui("打开项目目录")) { setMenu(NavigationMenu.OpenHostProject) }
                Line(I.Settings, ui("设置")) {
                    dismiss()
                    go(Page.Settings)
                }
                Line(I.Search, ui("搜索与命令")) {
                    dismiss()
                    guard { go(Page.CommandCenter) }
                }
                if (!LocalWorkspaceLayout.current.split)
                    Line(I.ManageSearch, ui("筛选侧栏列表")) {
                        dismiss()
                        search()
                    }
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
        NavigationMenu.OpenHostProject -> OpenHostProject(m, dismiss) { workspace ->
            dismiss()
            enter(workspace, Page.Files)
        }
        NavigationMenu.ImportHost -> NavigationImport(m, null, dismiss, open)
        is NavigationMenu.Workspace -> NavigationWorkspaceMenu(m, menu, setMenu, dismiss, enter, open, guard)
        is NavigationMenu.Agent -> NavigationAgentMenu(m, menu, setMenu, dismiss, enter, open)
    }
}

@Composable
private fun NavigationImport(m: PaseoModel, workspace: Json?, dismiss: () -> Unit, open: (Json) -> Unit) {
    val client = m.daemon ?: return
    key(client, workspace?.id, workspace?.cwd) {
        ImportSessions(m, client, workspace, dismiss) { agent ->
            dismiss()
            open(agent)
        }
    }
}

@Composable
private fun NavigationWorkspaceMenu(
    m: PaseoModel,
    menu: NavigationMenu.Workspace,
    setMenu: (NavigationMenu) -> Unit,
    dismiss: () -> Unit,
    enter: (Json, Page) -> Unit,
    open: (Json) -> Unit,
    guard: (() -> Unit) -> Unit,
) {
    val w = m.spaces.firstOrNull { it.id == menu.id }
    if (w == null) {
        LaunchedEffect(menu) { dismiss() }
        return
    }
    fun select(action: WorkspaceAction) = setMenu(menu.copy(action = action))
    when (menu.action) {
        WorkspaceAction.Labels -> WorkspaceLabels(m, w, dismiss)
        WorkspaceAction.Import -> NavigationImport(m, w, dismiss, open)
        WorkspaceAction.BulkArchive -> ArchiveSelection(m, w, dismiss)
        WorkspaceAction.Editor ->
            if (m.info.canUseRemoteEditor()) RemoteEditorPicker(m, w.cwd, ".", dismiss)
            else LaunchedEffect(menu) { dismiss() }
        WorkspaceAction.Rename ->
            Prompt(ui("工作区名称"), w.title, close = dismiss) { title ->
                m.act {
                    m.client().renameWorkspace(w.id, title)
                    m.refresh()
                }
            }
        WorkspaceAction.Menu -> Sheet(w.title, dismiss) {
            fun show(page: Page) {
                dismiss()
                enter(w, page)
            }
            val pinned = w.str("pinnedAt").isNotBlank()
            if (LocalWorkspaceLayout.current.split)
                Line(I.Add, ui("在此新建会话")) { show(Page.NewChat) }
            Line(I.FolderOpen, ui("文件"), w.cwd) { show(Page.Files) }
            Line(I.History, ui("导入历史会话")) { select(WorkspaceAction.Import) }
            Line(I.Terminal, ui("终端")) { show(Page.Terminal) }
            Line(I.Difference, ui("Git 与改动")) { show(Page.Git) }
            Line(I.PlayCircleOutline, ui("工作区脚本")) { show(Page.Scripts) }
            if (m.info.canUseRemoteEditor())
                Line(I.Computer, ui("在主机编辑器中打开")) { select(WorkspaceAction.Editor) }
            if (m.info.workspaceAllows("workspace.manage") &&
                m.agents.count { it.availableForArchive(w.id) } > 1)
                Line(I.Archive, ui("批量归档会话")) { select(WorkspaceAction.BulkArchive) }
            ProjectActions(m, w)
            WorkspaceReadAndLabelActions(m, w, dismiss) { select(WorkspaceAction.Labels) }
            if (!m.info.workspaceAllows("workspace.manage", hub = true)) return@Sheet
            Line(I.Edit, ui("重命名工作区")) { select(WorkspaceAction.Rename) }
            if (m.info.workspaceAllows("workspace.manage"))
                Line(I.PushPin, if (pinned) ui("取消置顶") else ui("置顶")) {
                    dismiss()
                    m.act {
                        m.client().setWorkspacePinned(w.id, !pinned)
                        m.refresh()
                    }
                }
            if (w.str("archivingAt").isBlank() && m.info.workspaceAllows("workspace.read", hub = true))
                key(m.daemon, w.id, w.cwd) { WorkspaceArchiveAction(m, w, guard, dismiss) }
        }
    }
}

@Composable
private fun NavigationAgentMenu(
    m: PaseoModel,
    menu: NavigationMenu.Agent,
    setMenu: (NavigationMenu) -> Unit,
    dismiss: () -> Unit,
    enter: (Json, Page) -> Unit,
    open: (Json) -> Unit,
) {
    val online = m.daemon != null
    val a = m.agents.firstOrNull { it.id == menu.id }
    if (a == null) {
        LaunchedEffect(menu) { dismiss() }
        return
    }
    when (menu.action) {
        AgentAction.Menu -> Sheet(a.title, dismiss) {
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
            m.spaces.firstOrNull { it.id == a.str("workspaceId") }?.let { w ->
                if (online && LocalWorkspaceLayout.current.split)
                    Line(I.Add, ui("在此新建会话"), w.title) {
                        dismiss()
                        enter(w, Page.NewChat)
                    }
                Line(I.FolderOpen, ui("工作区操作"), w.title) { setMenu(workspaceMenu(w.id, online)) }
            }
            if (online) {
                Line(I.Edit, ui("重命名会话")) { setMenu(menu.copy(action = AgentAction.Rename)) }
                EntityDetailsEntry(m, a, agent = true)
                Line(I.Archive, ui("归档会话"), dangerous = true) {
                    setMenu(menu.copy(action = AgentAction.Archive))
                }
            }
        }
        AgentAction.Rename ->
            Prompt(ui("会话名称"), a.title, close = dismiss) { title ->
                m.act {
                    m.client().renameAgent(a.id, title)
                    m.reloadAgent(a.id)
                }
            }
        AgentAction.Archive ->
            ArchiveConfirmation(m, setOf(a.id), ui("归档会话？"), a.title, dismiss) {
                m.act {
                    m.client().archiveAgent(a.id)
                    m.refresh()
                }
            }
    }
}
