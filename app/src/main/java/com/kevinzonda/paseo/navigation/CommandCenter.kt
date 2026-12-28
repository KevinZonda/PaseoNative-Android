package com.kevinzonda.paseo.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.exceedsPreview
import com.kevinzonda.paseo.core.protocol.findWorkspaceFiles
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.RestoreWorkspaceDialog
import com.kevinzonda.paseo.feature.files.DownloadInstead
import com.kevinzonda.paseo.feature.files.FilesScreen
import com.kevinzonda.paseo.feature.host.foregroundAgents
import com.kevinzonda.paseo.feature.tools.RestoreAgentDialog
import com.kevinzonda.paseo.ui.Request
import com.kevinzonda.paseo.ui.Screen
import kotlinx.coroutines.delay

private enum class CenterTab(private val source: String) {
    All("全部"), Workspaces("工作区"), Archived("归档"), Actions("操作");

    val label get() = ui(source)
}

internal data class CommandRestoreTarget(val client: Daemon, val workspace: String?, val row: Json)

@Composable
internal fun CommandRestore(m: PaseoModel, target: CommandRestoreTarget, dismiss: () -> Unit) {
    if (target.client !== m.daemon || m.page != Page.CommandCenter ||
        (target.workspace != null && target.workspace != m.space?.id))
        LaunchedEffect(target) { dismiss() }
    else if (target.workspace == null)
        RestoreWorkspaceDialog(m, target.row, dismiss)
    else RestoreAgentDialog(m, target.row, dismiss)
}

@Composable
internal fun CommandCenter(m: PaseoModel, restore: (CommandRestoreTarget) -> Unit) {
    val guard = navigationGuard(m)
    val connections = m.connections
    val host = m.active
    val client = m.daemon
    val work = m.space
    val chat = m.agent
    var tab by rememberSaveable { mutableStateOf(CenterTab.All) }
    var query by rememberSaveable { mutableStateOf(m.commandQuery) }
    // A reconnect replaces the socket, not the file being edited.
    var files by rememberSaveable(host?.uid, work?.id, work?.cwd) { mutableStateOf(false) }
    if (files && work != null && host != null && !m.rich.refused && m.info.workspaceAllows("workspace.read")) {
        key(host.uid, work.id, work.cwd) { CommandFiles(m, client, work) { files = false } }
        return
    }
    val needle = query.trim()
    val words = remember(needle) { commandWords(needle) }
    val all = tab == CenterTab.All
    val results = if (all || tab == CenterTab.Workspaces)
        buildList {
            for (session in connections) key(session.host.uid) {
                val rows = remember(session.host, session.spaces, session.agents, session.daemon, session.cachedIds, words) {
                    commandWorkspaces(
                        session.host, session.spaces.foregroundSpaces(), session.foregroundAgents,
                        session.daemon == null, session.cachedIds, words,
                    )
                }
                addAll(rows)
            }
        } else emptyList<CommandWorkspace>()
    val (chats, spaces) = remember(results, words) { commandGroups(results, words) }
    val visibleChats = if (all) chats.take(if (spaces.isEmpty()) 5 else 4) else chats
    val visibleSpaces = if (all) spaces.take(5 - visibleChats.size) else spaces
    val actions = if (all || tab == CenterTab.Actions)
        centerActions(client != null, !work?.cwd.isNullOrBlank(), chat != null, m.info).filter {
            words.matchesCommand(listOf(it.label, it.page?.name.orEmpty(), it.aliases))
        } else emptyList()

    val archives = mutableListOf<CommandArchives>()
    val unavailable = mutableListOf<String>()
    if (tab == CenterTab.Archived || (needle.isNotEmpty() && tab != CenterTab.Actions)) {
        for (session in connections) key(session.host.uid) {
            val daemon = session.daemon
            val features = session.info.obj("features")
            val allowed = session.info.workspaceAllows("workspace.read", hub = true)
            if (daemon != null && features.optBoolean("workspaceArchiveList") && allowed)
                archives += commandArchives(daemon, null, needle, features.optBoolean("archiveHeads"))
            else if (tab == CenterTab.Archived)
                unavailable += session.host.name + when {
                    daemon == null -> ui("（离线）")
                    !allowed -> ui("（当前账号无权查看归档）")
                    else -> ui(" 不支持工作区归档列表")
                }
        }
        if (tab != CenterTab.Workspaces && client != null && work != null &&
            m.info.workspaceAllows("workspace.read") &&
            m.info.obj("features").optBoolean("archivedAgentsFilter"))
            archives += commandArchives(client, work.id, needle, m.info.obj("features").optBoolean("archiveHeads"))
    }

    Screen(m, ui("搜索与命令")) {
        SearchField(query, ui("工作区、会话或操作"), autoFocus = LocalPageActive.current) { query = it }
        FilterTabs(CenterTab.entries.map { it.label }, tab.ordinal) { tab = CenterTab.entries[it] }
        val scroll = rememberLazyListState()
        LaunchedEffect(tab, needle) { scroll.scrollToItem(0) }
        LazyColumn(Modifier.weight(1f), state = scroll, contentPadding = PaddingValues(bottom = 24.dp)) {
            itemsIndexed(visibleChats + visibleSpaces) { index, result ->
                if (index == 0 || index == visibleChats.size) {
                    val heading = if (result.agent == null) ui("工作区 {0}", displayCount(spaces.size))
                        else ui("会话 {0}", displayCount(chats.size))
                    PanelSection(heading, inset = LineInset)
                }
                val space = result.workspace
                val agent = result.agent
                val detail = listOf(
                    result.host.name,
                    space.str("projectDisplayName"), if (agent != null) space.title else "",
                    space.str("branch"), space.cwd,
                ).filter { it.isNotBlank() }.distinct().joinToString("  ")
                Line(if (agent == null) I.FolderOpen else I.ChatBubbleOutline, agent?.title ?: space.title, detail) {
                    guard {
                        if (m.openOnHost(result.host, space.id, agent?.id.orEmpty()) && agent == null) {
                            val agents = m.foregroundAgents.filter { it.str("workspaceId") == space.id }
                            val serverId = m.info.str("serverId", result.host.endpoint.id)
                            val roots = sessionRoots(agents.associateBy { it.id }, serverId)
                            val recent = agents.firstOrNull { it.id in roots }
                            when {
                                m.tabs.canResumeForeground(space.id) -> m.tabs.resume(space.id)
                                recent != null -> m.open(recent)
                                m.daemon != null && m.info.workspaceAllows("workspace.write", hub = true) ->
                                    m.navigate(Page.NewChat)
                                m.daemon != null && m.info.workspaceAllows("workspace.read") && space.cwd.isNotBlank() ->
                                    m.navigate(Page.Files)
                            }
                        }
                    }
                }
            }
            if (all && results.size > 5)
                item { Line(I.ExpandMore, ui("查看全部结果")) { tab = CenterTab.Workspaces } }

            if (actions.isNotEmpty()) item { PanelSection(ui("操作"), inset = LineInset) }
            items(if (all) actions.take(4) else actions) { action ->
                val page = action.page
                val context = when (page) {
                    Page.Commands, Page.Search -> chat?.title
                    null, Page.NewChat, Page.Git, Page.Files, Page.Terminal, Page.Scripts -> work?.title
                    else -> null
                }
                val detail = if (page == Page.Settings || page == Page.Hosts) ""
                    else listOfNotNull(host?.name, context).joinToString("  ")
                Line(I.Bolt, action.label, detail) {
                    guard {
                        if (m.active != host || m.daemon !== client || work?.id != m.space?.id ||
                            chat?.id != m.agent?.id || m.page != Page.CommandCenter)
                            m.error = ui("当前主机或工作区已变更")
                        else if (page == null) files = true
                        else {
                            m.back()
                            m.navigate(page)
                        }
                    }
                }
            }
            if (all && actions.size > 4)
                item { Line(I.ExpandMore, ui("查看全部操作")) { tab = CenterTab.Actions } }
            archives.forEach { source ->
                archiveSection(source, all, { tab = CenterTab.Archived }) { row ->
                    guard {
                        val owner = source.client.host
                        val live = m.connections.find { it.host.uid == owner.uid }
                        when {
                            live?.daemon !== source.client -> m.error = ui("主机连接已变更")
                            source.workspace == null && !live.info.obj("features").optBoolean("workspaceRecovery") ->
                                m.error = ui("主机不支持恢复归档工作区")
                            m.daemon !== source.client && !m.activateHost(owner) -> m.error = ui("主机已离线")
                            else -> {
                                // Activating another host returns to Home. Keep the confirmation
                                // on the command screen and bind it to the exact connection.
                                m.navigate(Page.CommandCenter)
                                restore(CommandRestoreTarget(source.client, source.workspace, row))
                            }
                        }
                    }
                }
            }
            if (results.isEmpty() && actions.isEmpty() &&
                archives.all { !it.loading && it.failure.isBlank() && it.rows.isEmpty() })
                item { Empty(I.SearchOff, if (tab == CenterTab.Archived && needle.isEmpty()) ui("暂无归档") else ui("没有匹配结果")) }
            items(unavailable) { Hint(it, Modifier.padding(16.dp)) }
        }
    }
}

@Composable
private fun CommandFiles(m: PaseoModel, client: Daemon?, work: Json, close: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var preview by rememberSaveable { mutableStateOf<String?>(null) }
    var oversized by remember(client, work.id, work.cwd) { mutableStateOf<String?>(null) }
    oversized?.let { DownloadInstead(m, work.cwd, it) { oversized = null } }
    FileNavigation(preview, { preview = null }, { file ->
        FilesScreen(m, file) { preview = null }
    }) {
        Column(Modifier.fillMaxSize().paneBack(true, close).statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Action(I.ArrowBack, ui("返回搜索"), click = close)
                SearchField(query, ui("搜索文件"), Modifier.weight(1f), autoFocus = LocalPageActive.current) { query = it }
            }
            PanelSection("${m.active?.name.orEmpty()}  ${work.title}", inset = LineInset)
            if (client == null) {
                Line(I.Refresh, ui("重新连接"), m.status) { m.retry() }
                return@Column
            }
            val needle = query.trim()
            Request(m, client, work.id, work.cwd, needle, load = { daemon ->
                delay(180)
                daemon.findWorkspaceFiles(work.cwd, needle, includeDirectories = false)
            }) { files ->
                LazyColumn {
                    if (files.isEmpty()) item { Empty(I.SearchOff, ui("未找到文件")) }
                    items(files, key = { it.path }) { file ->
                        Line(I.Description, file.name, file.path) {
                            if (m.daemon === client && m.space?.id == work.id && m.space?.cwd == work.cwd) {
                                if (exceedsPreview(file.size)) oversized = file.path
                                else preview = file.path
                            }
                        }
                    }
                }
            }
        }
    }
}
