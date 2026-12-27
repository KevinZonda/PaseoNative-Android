package com.kevinzonda.paseo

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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.*
import kotlinx.coroutines.*

@Composable
fun NavigationDrawerContent(m: PaseoModel, visible: Boolean = true, close: () -> Unit) {
    Box(Modifier.fillMaxSize().background(palette.background)) {
        val host = m.active
        if (host != null && visible)
            key(host.uid) { NavigationPanel(m, host, drawer = true, close) }
        else Spacer(Modifier.fillMaxSize())
    }
}

@Composable
internal fun NavigationPanel(m: PaseoModel, host: Host, drawer: Boolean, close: () -> Unit) {
    val online = m.daemon != null
    val guard = navigationGuard(m)
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var filter by LocalSessionFilter.current
    val split = LocalWorkspaceLayout.current.split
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
    var folded by remember(host.uid) { mutableStateOf(readNavigationFolds(m, host.uid)) }
    var menu by remember(m.daemon) { mutableStateOf("") }
    var target by remember(m.daemon) { mutableStateOf<Json?>(null) }
    val current =
        m.agentId.ifBlank {
            m.tabs.selected(m.workspaceId)?.takeIf { it.kind == TabKind.Agent }?.id.orEmpty()
        }
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    val backdrop = rememberCouiBackdrop()
    val grouped = remember(m) {
        derivedStateOf { m.connections.map { HostProjects(it, it.projects(query, filter)) } }
    }.value
    val projects = grouped.firstOrNull { it.owner.host.uid == host.uid }?.projects.orEmpty()
    val others = grouped.filterNot { it.owner.host.uid == host.uid }
    val anyOnline = grouped.any { it.owner.daemon != null }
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
    fun toggle(key: String) {
        folded = if (key in folded) folded - key else folded + key
        saveNavigationFolds(m, host.uid, folded)
        if (key !in folded) fades.remove(key)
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
    fun enterWorkspace(work: Json, to: Page) {
        val change = drawer && m.workspaceId != work.id
        val action = {
            end()
            if (change) m.home()
            m.workspaceId = work.id
            m.navigate(to)
        }
        if (change) guard(action) else action()
    }
    BackHandler(LocalPageActive.current && (searching || split && query.isNotEmpty())) { hideSearch() }
    LaunchedEffect(searching, filter, query) {
        if (searching || query.isNotEmpty() || filter != NavigationFilter.All) list.scrollToItem(0)
    }
    LaunchedEffect(m.daemon, anyOnline) {
        if (!online) {
            if (!anyOnline && filter !in listOf(NavigationFilter.All, NavigationFilter.Cached))
                filter = NavigationFilter.All
            if (menu in listOf("workspace", "renameWorkspace", "archive", "renameAgent")) {
                menu = ""
                target = null
            }
        }
        val client = m.daemon ?: return@LaunchedEffect
        if (m.reports.isNotEmpty()) return@LaunchedEffect
        // Optional, streamed capability. Never force a provider refresh from the sidebar.
        try {
            client.rpc("usage.list_reports.request", timeout = 90000)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            /* Hosts without usage support keep a plain sidebar. */
        }
    }
    Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Column(
            Modifier.fillMaxSize()
                .couiBackdrop(backdrop)
                .background(palette.background)
                .padding(horizontal = 10.dp)
                .padding(bottom = if (split) 74.dp else 0.dp)
        ) {
            if (split) NavigationHeader(m, host, { menu = "hosts" }, { menu = "more" })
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
                    SearchField(
                        query, if (split) ui("搜索会话或项目") else ui("搜索会话、项目、标签或模型"),
                        Modifier.keepPanelStill(),
                        autoFocus = searching, onCancel = ::hideSearch,
                    ) { query = it }
                    Spacer(Modifier.height(6.dp))
                    SessionFilters(m, filter) { filter = it }
                } else ControlSurface(Modifier) { header ->
                    PhoneNavigationHeader(m, host, header, filter, { menu = "filter" }, { menu = "hosts" })
                }
            }
            if (filter == NavigationFilter.Cached || filter == NavigationFilter.Attention ||
                (!split && !searching && filter != NavigationFilter.All))
                Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Hint(filter.label + " · " + total, Modifier.weight(1f))
                    Action(I.Close, ui("取消筛选")) { filter = NavigationFilter.All }
                }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = list,
                contentPadding = PaddingValues(bottom = if (split || searching) 12.dp else PhoneDockSize + 32.dp),
            ) {
                if (!online)
                    item("offline") {
                        Line(
                            I.CloudOff,
                            if (m.directoryTime != 0L) ui("离线浏览") else m.status,
                            if (m.directoryTime != 0L)
                                ui("上次同步 ") +
                                    cacheTime(m.directoryTime) +
                                    ui(" · 已缓存 ") +
                                    m.cachedIds.size +
                                    ui(" 个会话")
                            else ui("检查主机地址、配对信息或网络"),
                            end = {
                                Action(I.Refresh, ui("重新连接"), tint = accent) {
                                    guard {
                                        end()
                                        m.retry()
                                    }
                                }
                            },
                        ) {
                            menu = "hosts"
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
                            if (online) NavigationUsage(m, compact = true, close = ::end)
                            if (filter == NavigationFilter.All)
                                WorkspaceSummary(m, { menu = "filter" }) { filter = it }
                        }
                    }
                else if (online && tabletWarning && !searching)
                    item("usage") { NavigationUsage(m, drawer, ::end) }
                if (m.tabs.size("") > 0 && projects.none { it.first.id.isEmpty() })
                    item("new-project-tabs") {
                        Line(
                            I.EditNote,
                            ui("待选工作区的标签"),
                            end = {
                                TabCount(m.tabs.size(""), ui("打开标签")) {
                                    end()
                                    m.tabs.resume("")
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
                        else if (online) Empty(I.FolderOpen, ui("还没有工作区"), ui("新建会话时可输入主机上的项目路径。"))
                        else if (m.directoryTime != 0L) Empty(I.CloudOff, ui("没有可浏览的会话"))
                    }
                projects.forEach { project ->
                    val canFold = query.isBlank() && filter == NavigationFilter.All
                    val collapsed = canFold && project.key in folded
                    item("project/" + project.key) {
                        val single = project.workspaces.size == 1
                        Row(
                            Modifier.navigationRow(this).fillMaxWidth()
                                .padding(start = 6.dp)
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val angle by
                                animateFloatAsState(
                                    if (collapsed) -90f else 0f,
                                    animationSpec = if (LocalMotion.current) tween(PaseoMotion.Move) else snap(),
                                    label = "collapse",
                                )
                            Row(
                                Modifier.weight(1f)
                                    .clickable(enabled = canFold) { toggle(project.key) }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                NavigationLogo(project, m.daemon)
                                Text(
                                    project.name,
                                    Modifier.weight(1f, false).padding(start = 9.dp, end = 6.dp),
                                    fontSize = 15.sp,
                                    color = ink.copy(alpha = .84f),
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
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
                            if (!project.nested && m.tabs.size(project.first.id) > 0) {
                                TabCount(m.tabs.size(project.first.id), ui("恢复工作区标签")) {
                                    guard {
                                        end()
                                        m.tabs.resume(project.first.id)
                                    }
                                }
                            }
                            if (single && project.first.id.isNotEmpty() && online) {
                                Action(I.MoreHoriz, ui("工作区操作"), Modifier.size(48.dp), muted) {
                                    target = project.first
                                    menu = "workspace"
                                }
                                Action(I.Add, ui("在此新建会话"), Modifier.size(48.dp), muted) {
                                    enterWorkspace(project.first, Page.NewChat)
                                }
                            }
                        }
                    }
                    val closing = if (collapsed) fades[project.key] else null
                    if (!collapsed || closing != null)
                        project.workspaces.forEach { section ->
                            val w = section.workspace
                            if (project.nested)
                                item("workspace/" + w.id) {
                                    Row(
                                        Modifier.navigationRow(this, closing).fillMaxWidth()
                                            .padding(start = 14.dp)
                                            .heightIn(min = 36.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            I.AccountTree,
                                            null,
                                            Modifier.size(16.dp),
                                            tint = muted,
                                        )
                                        Text(
                                            w.title,
                                            Modifier.weight(1f).padding(horizontal = 9.dp),
                                            fontSize = 13.sp,
                                            color = muted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val count = m.tabs.size(w.id)
                                        if (count > 0)
                                            TabCount(count, ui("恢复工作区标签")) {
                                                guard {
                                                    end()
                                                    m.tabs.resume(w.id)
                                                }
                                            }
                                        if (online && project.workspaces.size > 1) {
                                            Action(
                                                I.MoreHoriz,
                                                ui("工作区操作"),
                                                Modifier.size(48.dp),
                                                muted,
                                            ) {
                                                target = w
                                                menu = "workspace"
                                            }
                                            Action(I.Add, ui("在此新建会话"), Modifier.size(48.dp), muted) {
                                                enterWorkspace(w, Page.NewChat)
                                            }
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
                            items(section.agents, key = { "agent/" + it.id }) { a ->
                                NavigationSession(
                                    a,
                                    a.id == current,
                                    online,
                                    a.id in m.cachedIds,
                                    closing = closing,
                                    open = { open(a) },
                                    more = {
                                        target = a
                                        menu = "agent"
                                    },
                                )
                            }
                            if (section.agents.isEmpty() && online && w.id.isNotBlank())
                                item("empty/" + w.id) {
                                    Row(
                                        Modifier.navigationRow(this, closing).fillMaxWidth()
                                            .clickable { enterWorkspace(w, Page.NewChat) }
                                            .padding(horizontal = 12.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(I.Add, null, Modifier.size(17.dp), tint = muted)
                                        Hint(ui("  新建会话"))
                                    }
                                }
                        }
                }
                otherHosts(m, others, filtered, guard, ::end)
            }
        }
        AnimatedVisibility(
            visible = !searching || split,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = if (motion) fadeIn(tween(170)) + slideInVertically(tween(190)) { it / 3 }
                else EnterTransition.None,
            exit = if (motion) fadeOut(tween(105)) + slideOutVertically(tween(120)) { it / 3 }
                else ExitTransition.None,
        ) {
            Box(contentAlignment = Alignment.BottomCenter) {
                if (!split) Box(Modifier.fillMaxWidth().height(88.dp).background(
                    Brush.verticalGradient(
                        0f to palette.background.copy(0f),
                        .38f to palette.background.copy(.72f),
                        .9f to palette.background,
                    )
                ))
                NavigationDock(
                    m,
                    backdrop,
                    search = { guard { showPage(Page.CommandCenter) } },
                    settings = { guard { showPage(Page.Settings) } },
                    more = { menu = "more" },
                    create = { showPage(Page.NewChat) },
                    retry = {
                        guard {
                            end()
                            m.retry()
                        }
                    },
                )
            }
        }
    }
    NavigationMenus(
        m,
        menu,
        target,
        filter,
        changeFilter = { filter = it },
        setMenu = {
            if (it == "search") {
                searching = true
                menu = ""
            } else menu = it
        },
        go = ::showPage,
        close = ::end,
        open = ::open,
        enter = ::enterWorkspace,
        guard = guard,
    )
}

@Composable
internal fun LazyItemScope.NavigationSession(
    a: Json,
    selected: Boolean,
    online: Boolean,
    cached: Boolean,
    open: () -> Unit,
    more: (() -> Unit)? = null,
    closing: AnimationState<Float, AnimationVector1D>? = null,
) {
    val status = navigationStatus(a, online)
    val label = navigationStatusLabel(status, cached)
    val split = LocalWorkspaceLayout.current.split
    Row(
        Modifier.navigationRow(this, closing).fillMaxWidth()
            .clip(com.itos.coui.shape.CouiShape(10.dp))
            .background(if (selected) ink.copy(.075f) else Color.Transparent)
            .clickable(onClick = open)
            .semantics {
                stateDescription = label
                this.selected = selected
            }
            .padding(start = 14.dp)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(status, size = 14.dp)
        Text(
            a.title,
            Modifier.weight(1f).padding(start = 12.dp, end = 4.dp),
            fontSize = if (split) 14.sp else 16.sp,
            fontWeight =
                if (selected || status == "unread") FontWeight.Medium else FontWeight.Normal,
            color = if (!online && !cached) muted else ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!online || status == "error" || status == "approval")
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
        if (more != null) Action(I.MoreVert, ui("会话操作"), Modifier.size(48.dp), muted, more)
        else Spacer(Modifier.width(14.dp))
    }
}
