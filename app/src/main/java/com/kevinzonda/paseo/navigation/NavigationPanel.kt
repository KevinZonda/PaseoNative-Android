package com.kevinzonda.paseo.navigation

import android.view.KeyEvent
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.*
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.core.protocol.hostUsageMode
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.host.loadHostUsage
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import com.kevinzonda.paseo.ui.keepPanelStill
import kotlinx.coroutines.*

// Horizontal slots are shared across the sidebar, independent of each row's height.
internal val NavigationLeadingWidth = 40.dp
internal val NavigationActionWidth = 48.dp

@Composable
fun NavigationDrawerContent(m: PaseoModel, visible: Boolean = true, close: () -> Unit) {
    Box(Modifier.fillMaxSize().background(palette.background)) {
        val host = m.active
        if (host != null && visible)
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
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var filter by LocalSessionFilter.current
    val split = LocalWorkspaceLayout.current.split
    val compact = split && WindowInsets.isImeVisible
    val dockVisible = !compact && (!searching || split)
    val dockSize = if (split) 48.dp else 52.dp
    val motion = LocalMotion.current && !split
    val tabletWarning = split && remember(m.reports) {
        navigationQuotas(m.reports).any { account -> account.labels.any { it.used >= 90 } }
    }
    // A previously offscreen project can enter at its final position as soon as
    // the preceding rows leave the lazy list. Fade those rows before removing them.
    val fades = remember(host.uid, LocalMotion.current) {
        mutableStateMapOf<String, AnimationState<Float, AnimationVector1D>>()
    }
    val foldScope = rememberCoroutineScope()
    val foldMotion = LocalMotion.current
    val folded = m.workspaceExpansion.foldedProjects(host.uid)
    var menu by remember(host.uid) { mutableStateOf("") }
    var target by remember(host.uid) { mutableStateOf<Json?>(null) }
    var draftKey by remember(host.uid) { mutableStateOf("") }
    val current =
        m.agentId.ifBlank {
            m.tabs.selected(m.workspaceId)?.takeIf { it.kind == TabKind.Agent }?.id.orEmpty()
        }
    val focus = LocalFocusManager.current
    // Search results have different item keys. Keep the unfiltered viewport intact.
    val browseList = key(filter) { rememberLazyListState() }
    val searchList = rememberLazyListState()
    val list = if (searching) searchList else browseList
    val searchFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var focusRequest by remember { mutableIntStateOf(0) }
    fun startSearch() {
        searching = true
        focusRequest++
    }
    val backdrop = rememberCouiBackdrop()
    val grouped = remember(m) {
        derivedStateOf { m.connections.map { HostProjects(it, it.projects(query, filter)) } }
    }.value
    val projects = grouped.firstOrNull { it.owner.host.uid == host.uid }?.projects.orEmpty()
    val others = grouped.filterNot { it.owner.host.uid == host.uid }
    val filtered = filter != NavigationFilter.All || query.isNotBlank()
    val total = grouped.sumOf { group -> group.projects.sumOf { it.count } }
    fun hideSearch() {
        query = ""
        searching = false
        focus.clearFocus()
    }
    fun end() {
        if (!split) hideSearch() else focus.clearFocus()
        close()
    }
    fun showPage(to: Page) {
        end()
        m.navigate(to)
    }
    fun create() = guard { showPage(Page.NewChat) }
    fun toggle(key: String) {
        val updated = m.workspaceExpansion.toggleProject(host.uid, key)
        if (key !in updated) fades.remove(key)
        else if (foldMotion) {
            val fade = AnimationState(1f)
            fades[key] = fade
            foldScope.launch {
                fade.animateTo(0f, tween(PaseoMotion.Fade / 2))
                if (fades[key] === fade) fades.remove(key)
            }
        }
    }
    fun open(a: Json) {
        if (m.agentId == a.id && drawer) end()
        else
            guard {
                end()
                m.open(a)
            }
    }
    fun workspaceActions(work: Json) {
        target = work
        menu = if (online) "workspace" else "connection"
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
    val active = LocalPageActive.current && menu.isEmpty()
    BackHandler(active && searching) { hideSearch() }
    if (split && active) {
        // Listen at the window's Compose view so the shortcut also works with chat focused.
        val view = LocalView.current
        DisposableEffect(view) {
            val shortcut = View.OnUnhandledKeyEventListener { _, event ->
                if (event.keyCode != KeyEvent.KEYCODE_F || !event.hasModifiers(KeyEvent.META_CTRL_ON)) {
                    false
                } else {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) startSearch()
                    true
                }
            }
            view.addOnUnhandledKeyEventListener(shortcut)
            onDispose { view.removeOnUnhandledKeyEventListener(shortcut) }
        }
    }
    LaunchedEffect(searching, filter, query) {
        if (searching) searchList.scrollToItem(0)
    }
    LaunchedEffect(m.daemon, m.info.hostUsageMode()) {
        if (!online && menu in listOf("workspace", "workspaceLabels", "renameWorkspace", "archive", "renameAgent")) {
            menu = ""
            target = null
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
        Column(
            Modifier.fillMaxSize()
                .couiBackdrop(backdrop)
                .background(palette.background)
                .padding(horizontal = 10.dp)
        ) {
            if (split && !compact) NavigationHeader(m, host) { menu = "hosts" }
            AnimatedContent(
                targetState = searching || split,
                transitionSpec = {
                    if (!motion) (EnterTransition.None togetherWith ExitTransition.None) using null
                    else {
                        val pivot = TransformOrigin(.85f, .5f)
                        (fadeIn(tween(170)) + scaleIn(tween(190), .94f, pivot)) togetherWith
                            (fadeOut(tween(105)) + scaleOut(tween(120), .94f, pivot)) using
                            SizeTransform(clip = false) { _, _ -> tween(190) }
                    }
                },
                label = "Navigation search",
            ) { showSearch ->
                if (showSearch) Column {
                    AnimatedVisibility(
                        visible = !split || searching,
                        enter = if (LocalMotion.current) expandVertically(tween(170)) + fadeIn(tween(130))
                            else EnterTransition.None,
                        exit = if (LocalMotion.current) shrinkVertically(tween(140)) + fadeOut(tween(100))
                            else ExitTransition.None,
                    ) {
                        Column(Modifier.focusRequester(searchFocus)) {
                            SearchField(
                                query, if (split) ui("搜索会话或项目") else ui("搜索会话、项目、标签或模型"),
                                Modifier.keepPanelStill(),
                                autoFocus = true, onCancel = ::hideSearch,
                            ) { query = it }
                            Spacer(Modifier.height(6.dp))
                        }
                        if (split && searching) LaunchedEffect(focusRequest) {
                            if (searchFocus.requestFocus()) keyboard?.show()
                        }
                    }
                    // Keep the search field mounted during IME transitions so it retains focus.
                    val counts by remember(m, query) {
                        derivedStateOf { navigationCounts(m.connections, query).toMap() }
                    }
                    SessionFilters(navigationShortcuts(m.connections, filter), counts, filter, if (compact) ::create else null) { filter = it }
                } else ControlSurface(Modifier) { header ->
                    PhoneNavigationHeader(m, host, header, filter, { menu = "filter" }, { menu = "hosts" })
                }
            }
            if (filter != NavigationFilter.All &&
                (!split && !searching || filter !in navigationShortcuts(m.connections, filter)))
                Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Hint(filter.label + " " + total, Modifier.weight(1f))
                    Action(I.Close, ui("取消筛选")) { filter = NavigationFilter.All }
                }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = list,
                contentPadding = PaddingValues(bottom = if (dockVisible) dockSize + 32.dp else 12.dp),
            ) {
                if (split && searching) item("commands") {
                    Line(I.ManageSearch, ui("搜索与命令")) {
                        guard {
                            end()
                            m.openCommands(query)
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
                                WorkspaceSummary(m, { menu = "filter" }) { filter = it }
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
                        if (query.isNotBlank() || filter != NavigationFilter.All)
                            Empty(I.SearchOff, ui("没有符合条件的会话"), ui("试试其他关键词或筛选条件。"))
                        else if (online) Empty(I.FolderOpen, ui("还没有工作区"), ui("新建会话时可浏览主机目录或输入项目路径。"))
                        else if (m.directoryTime != 0L) Empty(I.FolderOpen, ui("还没有工作区"))
                        else Line(I.Dns, host.name, m.status) { menu = "connection" }
                    }
                projects.forEach { project ->
                    val canFold = query.isBlank() && filter == NavigationFilter.All
                    val collapsed = canFold && project.key in folded
                    item("project/" + project.key) {
                        val single = project.workspaces.size == 1
                        NavigationHeading(
                            Modifier.navigationRow(this).fillMaxWidth()
                                .heightIn(min = 48.dp),
                            narrow = narrow,
                            tabs = 0,
                            resume = {},
                            actions = single && project.first.id.isNotEmpty(),
                            more = { workspaceActions(project.first) },
                            toggle = if (canFold) ({ toggle(project.key) }) else null,
                            create = { enterWorkspace(project.first, Page.NewChat) },
                        ) {
                            val angle by
                                animateFloatAsState(
                                    if (collapsed) -90f else 0f,
                                    animationSpec = if (LocalMotion.current) tween(PaseoMotion.Move) else snap(),
                                    label = "collapse",
                                )
                            Row(
                                Modifier.weight(1f)
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.width(NavigationLeadingWidth), contentAlignment = Alignment.Center) {
                                    NavigationLogo(project, m.daemon)
                                }
                                Column(Modifier.weight(1f, false).padding(end = 6.dp)) {
                                    Text(
                                        project.name,
                                        fontSize = 15.sp,
                                        color = ink.copy(alpha = .84f),
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = if (narrow) 1 else 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (!project.nested)
                                        project.first.workspaceWaitingLabel()?.let { Hint(it) }
                                }
                                if (project.first.str("pinnedAt").isNotBlank())
                                    Icon(I.PushPin, ui("已置顶"), Modifier.size(14.dp), tint = accent)
                                if (canFold)
                                    Icon(
                                        I.ExpandMore,
                                        if (collapsed) ui("展开") else ui("收起"),
                                        Modifier.size(17.dp).rotate(angle),
                                        tint = muted,
                                    )
                                val animate = LocalMotion.current
                                AnimatedVisibility(
                                    collapsed,
                                    enter = if (animate) expandHorizontally(tween(PaseoMotion.Move)) +
                                        fadeIn(tween(PaseoMotion.Fade)) else EnterTransition.None,
                                    exit = if (animate) shrinkHorizontally(tween(PaseoMotion.Move)) +
                                        fadeOut(tween(PaseoMotion.Fade)) else ExitTransition.None,
                                ) { Hint("  " + displayCount(project.count)) }
                            }
                        }
                    }
                    val closing = if (collapsed) fades[project.key] else null
                    if (!collapsed || closing != null)
                        project.workspaces.forEach spaces@{ section ->
                            val w = section.workspace
                            if (!filtered && w.id.isNotBlank()) {
                                val summary = workspaceSummary(section, m.tabs.groupFor(w.id), serverId)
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
                                    draftActions = { tab ->
                                        target = w
                                        draftKey = tab.key
                                        menu = "draft"
                                    },
                                    more = { agent ->
                                        target = agent ?: w
                                        menu = when {
                                            agent != null -> "agent"
                                            !online -> "connection"
                                            else -> "workspace"
                                        }
                                    },
                                    create = { enterWorkspace(w, Page.NewChat) },
                                )
                                return@spaces
                            }
                            if (project.nested)
                                item("workspace/" + w.id) {
                                    NavigationHeading(
                                        Modifier.navigationRow(this, closing).fillMaxWidth()
                                            .heightIn(min = 36.dp),
                                        narrow = narrow,
                                        tabs = if (filtered) 0 else m.tabs.size(w.id),
                                        resume = {
                                            guard {
                                                end()
                                                m.tabs.resume(w.id)
                                            }
                                        },
                                        actions = project.workspaces.size > 1,
                                        more = { workspaceActions(w) },
                                        create = { enterWorkspace(w, Page.NewChat) },
                                    ) {
                                        Box(Modifier.width(NavigationLeadingWidth), contentAlignment = Alignment.Center) {
                                            Icon(I.AccountTree, null, Modifier.size(16.dp), tint = muted)
                                        }
                                        Column(Modifier.weight(1f).padding(end = 9.dp)) {
                                            Text(
                                                w.title,
                                                fontSize = 13.sp,
                                                color = muted,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            w.workspaceWaitingLabel()?.let { Hint(it) }
                                        }
                                    }
                                }
                            if (w.values("labels").isNotEmpty())
                                item("labels/" + w.id) {
                                    Row(
                                        Modifier.navigationRow(this, closing).horizontalScroll(rememberScrollState())
                                            .padding(start = 14.dp, bottom = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        w.values("labels").forEach { Tag(it) }
                                    }
                                }
                            sessionRows(section, m.workspaceExpansion, host.uid, serverId, filtered,
                                prefix = "agent/", online = online) { a, indent, disclosure ->
                                NavigationSession(
                                    a,
                                    a.id == current,
                                    online,
                                    showProvider = m.sidebarProviderIcons,
                                    closing = closing,
                                    startPadding = indent, disclosure = disclosure,
                                    open = { open(a) },
                                    more = {
                                        target = a
                                        menu = "agent"
                                    },
                                )
                            }
                            if (section.agents.isEmpty() && w.id.isNotBlank() && !w.optBoolean("background"))
                                newChatRow("empty/" + w.id, closing) { enterWorkspace(w, Page.NewChat) }
                        }
                }
                otherHosts(m, others, filtered, guard, ::end)
            }
        }
        AnimatedVisibility(
            visible = dockVisible,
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
                        if (split) startSearch() else guard { showPage(Page.CommandCenter) }
                    },
                    settings = { guard { showPage(Page.Settings) } },
                    more = { menu = "more" },
                    create = ::create,
                )
            }
        }
    }
    NavigationMenus(
        m,
        menu,
        target,
        draftKey,
        filter,
        changeFilter = { filter = it },
        setMenu = {
            if (it == "search") {
                startSearch()
                menu = ""
            } else menu = it
        },
        go = ::showPage,
        close = ::end,
        open = ::open,
        enter = ::enterWorkspace,
        workspaceActions = ::workspaceActions,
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
            Action(I.Add, ui("在此新建会话"), Modifier.size(NavigationActionWidth), muted, create)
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
            if (row.childCount > 0) SessionDisclosure(row, row.tab.id in expanded, online) {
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
    val status = navigationStatus(a)
    val label = navigationStatusLabel(status, a)
    val split = LocalWorkspaceLayout.current.split
    Row(
        Modifier.navigationRow(this, closing).fillMaxWidth()
            .clip(com.itos.coui.shape.CouiShape(10.dp))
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
