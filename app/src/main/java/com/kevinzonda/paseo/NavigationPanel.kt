package com.kevinzonda.paseo

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.outlined.*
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
    var filter by remember { mutableStateOf(NavigationFilter.All) }
    var folded by remember(host.uid) { mutableStateOf(readNavigationFolds(m, host.uid)) }
    var menu by remember(m.daemon) { mutableStateOf("") }
    var target by remember(m.daemon) { mutableStateOf<Json?>(null) }
    val current =
        m.agentId.ifBlank {
            m.tabs.selected(m.workspaceId)?.takeIf { it.kind == TabKind.Agent }?.id.orEmpty()
        }
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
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
        hideSearch()
        close()
    }
    fun goHome() {
        guard {
            end()
            m.home()
        }
    }
    fun showPage(to: Page) {
        end()
        m.navigate(to)
    }
    fun toggle(key: String) {
        folded = if (key in folded) folded - key else folded + key
        saveNavigationFolds(m, host.uid, folded)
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
    BackHandler(searching) { hideSearch() }
    LaunchedEffect(searching, filter, query) {
        if (searching || filter != NavigationFilter.All) list.scrollToItem(0)
        if (searching && query.isEmpty()) requester.requestFocus()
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
        if (drawer || m.reports.isNotEmpty()) return@LaunchedEffect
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
        ) {
            if (searching) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Field(
                        query,
                        ui("搜索会话、项目、标签或模型"),
                        Modifier.weight(1f).keepPanelStill().focusRequester(requester),
                    ) {
                        query = it
                    }
                    Action(I.Close, ui("清除搜索")) { hideSearch() }
                }
            } else {
                NavigationHeader(
                    m,
                    host,
                    drawer,
                    filter != NavigationFilter.All,
                    { menu = "filter" },
                    { menu = "hosts" },
                    { goHome() },
                )
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = list,
                contentPadding = PaddingValues(bottom = 106.dp),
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
                if (online && !searching) item("usage") { NavigationUsage(m, drawer, ::end) }
                item("sections") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 42.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier.weight(1f, false).tactile { menu = "filter" }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (filter != NavigationFilter.All) filter.label
                                else if (others.isEmpty()) ui("工作区") else ui("{0} · 工作区", host.name),
                                Modifier.weight(1f, false),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (filter == NavigationFilter.All) muted else accent,
                            )
                            Icon(I.ExpandMore, null, Modifier.size(17.dp), tint = muted)
                        }
                        Spacer(Modifier.weight(1f))
                        if (!searching)
                            Action(I.ManageSearch, ui("筛选侧栏列表"), Modifier.size(40.dp), muted) {
                                searching = true
                            }
                        if (filter != NavigationFilter.All || query.isNotBlank()) {
                            Hint(ui("{0} 个会话", total))
                            if (filter != NavigationFilter.All)
                                Action(I.Close, ui("取消筛选"), Modifier.size(36.dp), muted) {
                                    filter = NavigationFilter.All
                                }
                        }
                    }
                }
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
                            Modifier.fillMaxWidth()
                                .padding(top = 6.dp, start = 8.dp)
                                .heightIn(min = 45.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val angle by
                                animateFloatAsState(
                                    if (collapsed) -90f else 0f,
                                    animationSpec = tween(if (LocalMotion.current) 185 else 0),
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
                                if (collapsed) Hint("  " + project.count)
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
                                Action(I.MoreHoriz, ui("工作区操作"), Modifier.size(40.dp), muted) {
                                    target = project.first
                                    menu = "workspace"
                                }
                                Action(I.Add, ui("在此新建会话"), Modifier.size(43.dp), muted) {
                                    enterWorkspace(project.first, Page.NewChat)
                                }
                            }
                        }
                    }
                    if (!collapsed)
                        project.workspaces.forEach { section ->
                            val w = section.workspace
                            if (project.nested)
                                item("workspace/" + w.id) {
                                    Row(
                                        Modifier.fillMaxWidth()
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
                                                Modifier.size(40.dp),
                                                muted,
                                            ) {
                                                target = w
                                                menu = "workspace"
                                            }
                                            Action(I.Add, ui("在此新建会话"), Modifier.size(43.dp), muted) {
                                                enterWorkspace(w, Page.NewChat)
                                            }
                                        }
                                    }
                                }
                            if (w.values("labels").isNotEmpty())
                                item("labels/" + w.id) {
                                    Row(
                                        Modifier.horizontalScroll(rememberScrollState())
                                            .padding(start = 14.dp, bottom = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        w.values("labels").forEach { Tag(it) }
                                    }
                                }
                            items(section.agents, key = { "agent/" + it.id }) { a ->
                                Row(if (LocalMotion.current) Modifier.animateItem() else Modifier) {
                                    NavigationSession(
                                        a,
                                        a.id == current,
                                        online,
                                        a.id in m.cachedIds,
                                        open = { open(a) },
                                        more = {
                                            target = a
                                            menu = "agent"
                                        },
                                    )
                                }
                            }
                            if (section.agents.isEmpty() && online && w.id.isNotBlank())
                                item("empty/" + w.id) {
                                    Row(
                                        Modifier.fillMaxWidth()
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
        if (!searching)
            Box(Modifier.align(Alignment.BottomCenter)) {
                NavigationDock(
                    m,
                    backdrop,
                    { guard { showPage(Page.CommandCenter) } },
                    { showPage(Page.Settings) },
                    { menu = "more" },
                    { showPage(Page.NewChat) },
                    {
                        guard {
                            end()
                            m.retry()
                        }
                    },
                )
            }
    }
    NavigationMenus(
        m,
        menu,
        target,
        filter,
        changeFilter = { filter = it },
        setMenu = { menu = it },
        go = ::showPage,
        close = ::end,
        open = ::open,
        enter = ::enterWorkspace,
        guard = guard,
    )
}

@Composable
internal fun NavigationSession(
    a: Json,
    selected: Boolean,
    online: Boolean,
    cached: Boolean,
    open: () -> Unit,
    more: (() -> Unit)? = null,
) {
    val status = navigationStatus(a, online)
    val label = navigationStatusLabel(status, cached)
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(if (selected) palette.surfaceVariant else Color.Transparent)
            .clickable(onClick = open)
            .semantics {
                stateDescription = label
                this.selected = selected
            }
            .padding(start = 14.dp)
            .heightIn(min = 49.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(status, size = 14.dp)
        Text(
            a.title,
            Modifier.weight(1f).padding(start = 12.dp, end = 4.dp),
            fontSize = 16.sp,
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
        if (more != null) Action(I.MoreVert, ui("会话操作"), Modifier.size(42.dp), muted, more)
        else Spacer(Modifier.width(14.dp))
    }
}
