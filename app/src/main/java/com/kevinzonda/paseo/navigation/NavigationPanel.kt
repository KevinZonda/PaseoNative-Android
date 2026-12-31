package com.kevinzonda.paseo.navigation

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.*
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.hostUsageMode
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.host.loadHostUsage
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import com.kevinzonda.paseo.ui.LocalDrawerWarmup
import kotlinx.coroutines.CancellationException

// Horizontal slots are shared across the sidebar, independent of each row's height.
internal val NavigationLeadingWidth = 40.dp
internal val NavigationActionWidth = 48.dp

@Composable
fun NavigationDrawerContent(m: PaseoModel, close: () -> Unit) {
    Box(Modifier.fillMaxSize().background(palette.background)) {
        val host = m.active
        if (host != null)
            key(host.uid) { NavigationPanel(m, host, drawer = true, close) }
        else Spacer(Modifier.fillMaxSize())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NavigationPanel(m: PaseoModel, host: Host, drawer: Boolean, close: () -> Unit) {
    val online = m.daemon != null
    val serverId = m.info.str("serverId", host.endpoint.id)
    val guard = navigationGuard(m)
    val search = rememberNavigationSearch()
    val searching = search.searching
    var filter by LocalSessionFilter.current
    val split = LocalWorkspaceLayout.current.split
    val compact = split && WindowInsets.isImeVisible
    val dockVisible = !compact && (!searching || split)
    val dock = remember { MutableTransitionState(dockVisible) }
    dock.targetState = dockVisible
    // Keep sampling through exit, including a reversed entrance.
    val captureDock = dockVisible || dock.currentState || !dock.isIdle
    val dockSize = if (split) 48.dp else 52.dp
    val motion = LocalMotion.current && !split
    val tabletWarning = split && remember(m.reports) {
        navigationQuotas(m.reports).any { account -> account.labels.any { it.used >= 90 } }
    }
    val folds = rememberProjectFolds(m.workspaceExpansion, host.uid)
    var menu by remember(host.uid) { mutableStateOf<NavigationMenu?>(null) }
    val current =
        m.agentId.ifBlank {
            m.tabs.selected(m.workspaceId)?.takeIf { it.kind == TabKind.Agent }?.id.orEmpty()
        }
    val focus = LocalFocusManager.current
    val list = search.rememberList(filter, split, LocalPageActive.current && menu == null)
    val backdrop = key(split) { rememberCouiBackdrop() }
    val connections = m.connections
    val grouped = connections.map { rememberHostProjects(it, search.query, filter, split) }
    val tabletCounts = if (split) {
        val counts = NavigationCounts(connections.any { it.info.supportsBackgroundDirectory() })
        grouped.forEach { it.counts?.let(counts::add) }
        counts.options().toMap()
    } else null
    val projects = grouped.firstOrNull { it.owner.host.uid == host.uid }?.projects.orEmpty()
    val others = grouped.filterNot { it.owner.host.uid == host.uid }
    val filtered = filter != NavigationFilter.All || search.query.isNotBlank()
    val total = grouped.sumOf { group -> group.projects.sumOf { it.count } }
    fun end() {
        if (!split) search.hide()
        focus.clearFocus()
        close()
    }
    fun showPage(to: Page) {
        end()
        m.navigate(to)
    }
    fun create() = guard { showPage(Page.NewChat) }
    fun open(a: Json) {
        if (m.agentId == a.id && drawer) end()
        else
            guard {
                end()
                m.open(a)
            }
    }
    fun enterWorkspace(work: Json, to: Page) {
        val change = drawer && m.workspaceId != work.id
        val action = {
            end()
            if (change) m.home()
            m.workspaceId = work.id
            m.navigate(to)
        }
        if (change || to == Page.NewChat) guard(action) else action()
    }
    val warmup = LocalDrawerWarmup.current
    val parked = LocalActivityPaused.current
    LaunchedEffect(parked, m.daemon, m.info.hostUsageMode()) {
        if (parked) {
            menu = null
            return@LaunchedEffect
        }
        val client = m.daemon ?: return@LaunchedEffect
        // Optional, streamed capability. Never force a provider refresh from the sidebar.
        try {
            m.loadHostUsage(client)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            /* Hosts without usage support keep a plain sidebar. */
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        // The user may resize this pane independently of the window and of the other panes.
        val narrow = split && maxWidth < 280.dp
        val capture = rememberDockBackdrop(
            backdrop, captureDock && canRenderGlass(m.glass), constraints.maxHeight, dockSize,
        )
        Column(
            Modifier.fillMaxSize()
                .then(capture.body)
                .background(palette.background)
                .padding(horizontal = 10.dp)
        ) {
            if (split && !compact) NavigationHeader(m, host) { menu = NavigationMenu.Hosts }
            NavigationSearchHeader(
                search, connections, split, filter, total, tabletCounts,
                compactCreate = if (compact) ::create else null,
                changeFilter = { filter = it },
            ) {
                ControlSurface(Modifier, capture = canRenderGlass(m.glass)) { header ->
                    PhoneNavigationHeader(
                        m, host, header, filter,
                        filters = { menu = NavigationMenu.Filter },
                        hosts = { menu = NavigationMenu.Hosts },
                    )
                }
            }
            if (warmup == null || warmup.list) LazyColumn(
                Modifier.weight(1f).fillMaxWidth().then(warmup?.viewport ?: Modifier),
                state = list,
                contentPadding = PaddingValues(bottom = if (dockVisible) dockSize + 32.dp else 12.dp),
            ) {
                if (split && searching) item("commands") {
                    Line(I.ManageSearch, ui("搜索与命令")) {
                        guard {
                            end()
                            m.openCommands(search.query)
                        }
                    }
                }
                if (m.cacheError)
                    item("cacheWarning") {
                        Hint(ui("本机离线缓存不可用，请检查设备存储。"), Modifier.padding(12.dp))
                    }
                // Keep the label and async usage in one lazy item. A separate zero-height
                // item lets LazyColumn anchor the label above a late-arriving quota row.
                if (!searching && !split)
                    item("phone-summary") {
                        Column {
                            NavigationUsage(m, compact = true, close = ::end)
                            if (filter == NavigationFilter.All)
                                WorkspaceSummary(m, { menu = NavigationMenu.Filter }) { filter = it }
                        }
                    }
                else if (tabletWarning && !searching)
                    item("usage") { NavigationUsage(m, drawer, ::end) }
                if (!filtered && m.tabs.size("") > 0 && projects.none { it.first.id.isEmpty() })
                    item("new-project-tabs") {
                        Line(
                            I.EditNote,
                            ui("待选工作区的标签"),
                            end = {
                                TabCount(m.tabs.size(""), ui("打开标签")) {
                                    guard {
                                        end()
                                        m.tabs.resume("")
                                    }
                                }
                            },
                        ) {
                            guard {
                                end()
                                m.tabs.resume("")
                            }
                        }
                    }
                if (projects.isEmpty() && (!filtered || total == 0 && others.all { it.projects.isEmpty() }))
                    item("empty") {
                        if (filtered)
                            Empty(I.SearchOff, ui("没有符合条件的会话"), ui("试试其他关键词或筛选条件。"))
                        else if (online) Empty(I.FolderOpen, ui("还没有工作区"), ui("新建会话时可浏览主机目录或输入项目路径。"))
                        else if (m.directoryTime != 0L) Empty(I.FolderOpen, ui("还没有工作区"))
                        else Line(I.Dns, host.name, m.status) { menu = NavigationMenu.Connection }
                    }
                projects.forEach { project ->
                    fun projectAction(create: Boolean) {
                        if (project.workspaces.size > 1)
                            menu = NavigationMenu.Project(project.key, create)
                        else if (create) enterWorkspace(project.first, Page.NewChat)
                        else menu = workspaceMenu(project.first.id, online)
                    }
                    projectRows(
                        project, m.daemon, folds, canFold = !filtered, narrow = narrow,
                        more = { projectAction(create = false) },
                        create = { projectAction(create = true) },
                    ) { closing ->
                        project.workspaces.forEach spaces@{ section ->
                            val w = section.workspace
                            if (!filtered && w.id.isNotBlank()) {
                                val summary = section.summary(m.tabs.groupFor(w.id), serverId)
                                workspaceRows(
                                    section, summary, grouped = project.workspaces.size > 1,
                                    showProvider = m.sidebarProviderIcons,
                                    narrow = narrow,
                                    expanded = m.workspaceExpansion.isExpanded(host.uid, w.id),
                                    selected = w.id == m.workspaceId && drawer,
                                    online = online, closing = closing,
                                    toggle = { m.workspaceExpansion.toggle(host.uid, w.id) },
                                    expandedParents = m.workspaceExpansion.expandedParents(host.uid),
                                    toggleParent = { m.workspaceExpansion.toggleParent(host.uid, it) },
                                    switch = { tab ->
                                        guard {
                                            end()
                                            m.tabs.switch(w.id, tab)
                                        }
                                    },
                                    open = ::open,
                                    draftActions = { tab -> menu = NavigationMenu.Draft(w.id, tab.key) },
                                    more = { agent ->
                                        menu = if (agent == null) workspaceMenu(w.id, online)
                                            else NavigationMenu.Agent(agent.id)
                                    },
                                    create = { enterWorkspace(w, Page.NewChat) },
                                )
                                return@spaces
                            }
                            workspaceDetails(
                                project, w, narrow, closing,
                                tabs = if (filtered) 0 else m.tabs.size(w.id),
                                resume = {
                                    guard {
                                        end()
                                        m.tabs.resume(w.id)
                                    }
                                },
                                more = { menu = workspaceMenu(w.id, online) },
                                create = { enterWorkspace(w, Page.NewChat) },
                            )
                            sessionRows(section, m.workspaceExpansion, host.uid, serverId, filtered,
                                prefix = "agent/", online = online,
                                actions = { menu = NavigationMenu.Agent(it) }) { a, indent, disclosure ->
                                NavigationSession(
                                    a,
                                    a.id == current,
                                    online,
                                    showProvider = m.sidebarProviderIcons,
                                    closing = closing,
                                    startPadding = indent, disclosure = disclosure,
                                    open = { open(a) },
                                    more = { menu = NavigationMenu.Agent(a.id) },
                                )
                            }
                            if (section.agents.isEmpty() && w.id.isNotBlank() && !w.optBoolean("background"))
                                newChatRow("empty/" + w.id, closing) { enterWorkspace(w, Page.NewChat) }
                        }
                    }
                }
                otherHosts(m, others, filtered, guard, ::end) { menu = it }
            }
        }
        capture.strip?.let { Spacer(it.align(Alignment.BottomCenter)) }
        if (warmup == null || warmup.dock) AnimatedVisibility(
            visibleState = dock,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = if (motion) fadeIn(tween(170)) + slideInVertically(tween(190)) { it / 3 }
                else EnterTransition.None,
            exit = if (motion) fadeOut(tween(105)) + slideOutVertically(tween(120)) { it / 3 }
                else ExitTransition.None,
        ) {
            Box(contentAlignment = Alignment.BottomCenter) {
                Box(Modifier.fillMaxWidth().height(dockSize + 36.dp).background(
                    Brush.verticalGradient(
                        0f to palette.background.copy(0f),
                        .38f to palette.background.copy(.72f),
                        .9f to palette.background,
                    )
                ))
                NavigationDock(
                    backdrop = backdrop,
                    glass = m.glass,
                    size = dockSize,
                    search = {
                        if (split) search.start() else guard { showPage(Page.CommandCenter) }
                    },
                    settings = { guard { showPage(Page.Settings) } },
                    more = { menu = NavigationMenu.More },
                    create = ::create,
                )
            }
        }
    }
    if (!parked) NavigationMenus(
        m,
        menu,
        projects,
        filter,
        changeFilter = { filter = it },
        setMenu = { menu = it },
        search = search::start,
        go = ::showPage,
        close = ::end,
        open = ::open,
        enter = ::enterWorkspace,
        guard = guard,
    )
}

@Composable
internal fun NavigationHeading(
    modifier: Modifier,
    tabs: Int,
    resume: () -> Unit,
    actions: Boolean,
    more: () -> Unit,
    create: () -> Unit,
    narrow: Boolean = false,
    toggle: (() -> Unit)? = null,
    addLabel: String = ui("在此新建会话"),
    title: @Composable RowScope.() -> Unit,
) {
    val heading = when {
        actions -> Modifier.combinedClickable(
            onClick = toggle ?: more,
            onLongClickLabel = ui("工作区操作"),
            onLongClick = more,
        )
        toggle != null -> Modifier.clickable(onClick = toggle)
        else -> Modifier
    }
    val controls: @Composable RowScope.() -> Unit = {
        if (tabs > 0) TabCount(tabs, ui("恢复工作区标签"), resume)
        if (actions) {
            Action(I.Add, addLabel, Modifier.size(NavigationActionWidth), muted, create)
        }
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
        val buttons = (if (actions) NavigationActionWidth else 0.dp) + (if (tabs > 0) 40.dp else 0.dp)
        // Allow space for the logo, disclosure and at least five title characters.
        val minTitle = 64.dp + with(LocalDensity.current) { 15.sp.toDp() * 5 }
        val compactHeading = narrow && tabs == 0 && LocalDensity.current.fontScale <= 1.35f
        if (!compactHeading && buttons > 0.dp && maxWidth - buttons < minTitle) {
            Column {
                Row(Modifier.fillMaxWidth().then(heading), verticalAlignment = Alignment.CenterVertically, content = title)
                Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically, content = controls)
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).then(heading).heightIn(min = 44.dp),
                    verticalAlignment = Alignment.CenterVertically, content = title)
                controls()
            }
        }
    }
}

// Filtered results must remain reachable even when their parent is hidden.
internal fun LazyListScope.sessionRows(
    section: NavigationWorkspace, expansion: WorkspaceExpansion, host: String, serverId: String,
    filtered: Boolean, prefix: String, online: Boolean,
    actions: (String) -> Unit,
    render: @Composable LazyItemScope.(Json, Dp, @Composable () -> Unit) -> Unit,
) {
    if (filtered) {
        items(section.agents, key = { prefix + it.id }) { render(it, 0.dp) {} }
        return
    }
    val agents = section.agents.associateBy { it.id }
    val tabs = agents.keys.map { WorkspaceTab(TabKind.Agent, it) }
    val expanded = expansion.expandedParents(host)
    val rows = sessionTree(tabs, agents, serverId, expanded)
    items(rows, key = { prefix + it.tab.id }) { row ->
        render(agents.getValue(row.tab.id), sessionIndent(row.depth)) {
            if (row.childCount > 0) SessionDisclosure(row, row.tab.id in expanded, online, { actions(row.tab.id) }) {
                expansion.toggleParent(host, it)
            }
        }
    }
}

@Composable
internal fun LazyItemScope.NavigationSession(
    a: Json,
    selected: Boolean,
    online: Boolean,
    showProvider: Boolean,
    open: () -> Unit,
    more: (() -> Unit)? = null,
    closing: AnimationState<Float, AnimationVector1D>? = null,
    startPadding: Dp = 0.dp,
    disclosure: @Composable () -> Unit = {},
) {
    val status = sessionStatus(a)
    val label = navigationStatusLabel(status, a)
    val split = LocalWorkspaceLayout.current.split
    Row(
        Modifier.navigationRow(this, closing).fillMaxWidth()
            .clip(DrawerClips.session)
            .background(if (selected) ink.copy(.075f) else Color.Transparent)
            .combinedClickable(
                onClick = open,
                onLongClickLabel = if (more != null) ui("会话操作") else null,
                onLongClick = more,
            )
            .semantics {
                stateDescription = label
                this.selected = selected
            }
            .padding(start = startPadding)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(NavigationLeadingWidth), contentAlignment = Alignment.Center) {
            SidebarSessionIcon(a, status, online, showProvider)
        }
        Text(
            a.title,
            Modifier.weight(1f).padding(end = 4.dp),
            fontSize = if (split) 14.sp else 16.sp,
            fontWeight =
                if (selected || status == "unread") FontWeight.Medium else FontWeight.Normal,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (status == "error" || status == "approval" || status == "waiting")
            Text(
                label,
                fontSize = 11.sp,
                color =
                    when (status) {
                        "approval" ->
                            if (LocalDark.current) Color(0xfff7b862) else Color(0xff985100)
                        "error" -> palette.error
                        else -> muted
                    },
            )
        disclosure()
        Spacer(Modifier.width(14.dp))
    }
}
