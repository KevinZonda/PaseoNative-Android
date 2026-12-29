package com.kevinzonda.paseo.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.core.protocol.readHostSchedules
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.feature.host.description
import com.kevinzonda.paseo.feature.host.foregroundAgents
import kotlinx.coroutines.CancellationException

internal fun HostSession.summary(): String {
    if (daemon == null) return ui(status)
    val running = foregroundAgents.count { navigationStatus(it) == "running" }
    val waiting = foregroundAgents.count { navigationStatus(it) == "waiting" }
    val approvals = foregroundAgents.count { navigationStatus(it) == "approval" }
    return listOfNotNull(
        ui(status),
        if (running > 0) ui("{0} 个运行中", running) else null,
        if (waiting > 0) ui("{0} 个等待中", waiting) else null,
        if (approvals > 0) ui("{0} 个待批准", approvals) else null,
    ).joinToString(ui("，"))
}

internal fun PaseoModel.hostStatus(host: Host) =
    listOfNotNull(
        connections.find { it.host.uid == host.uid }?.summary() ?: ui("未连接"),
        host.endpoint.description,
    ).joinToString("  ")

internal data class HostProjects(
    val owner: HostSession,
    val projects: List<NavigationProject>,
    val counts: NavigationCounts? = null,
)

internal suspend fun prepareDrawerDirectory(m: PaseoModel, filter: NavigationFilter) {
    val owner = m.activeSession ?: return
    val folded = m.workspaceExpansion.prepare(owner)
    if (m.activeSession !== owner) return
    owner.navigationProjection.prepare(owner, filter, folded, { m.activeSession === owner }, m.tabs::groupFor)
}

@Composable
internal fun rememberHostProjects(
    owner: HostSession, query: String, filter: NavigationFilter, split: Boolean,
): HostProjects = key(owner) {
    val needle = owner.navigationNeedle(query)
    // Only tablet counts and the offline filter depend on changes to the cache index.
    val needCache = split || filter == NavigationFilter.Cached
    // A parked viewport never shows live updates. Sample once without
    // subscribing to directory traffic, then resume live reads on reveal.
    if (LocalActivityPaused.current) {
        remember(needle, filter, split, uiLocale) {
            Snapshot.withoutReadObservation {
                val cached = if (needCache) owner.cachedIds else emptySet()
                val projection = owner.navigationProjection.get(needle, filter, cached, split)
                val projects = projection.projects(owner.spaces, owner.agents, owner.hiddenWorkspaces)
                HostProjects(owner, projects, projection.counts)
            }
        }
    } else {
        val cached = if (needCache) owner.cachedIds else emptySet()
        val projection = remember(needle, filter, cached, split, uiLocale) {
            owner.navigationProjection.get(needle, filter, cached, split)
        }
        val spaces = owner.spaces
        val agents = owner.agents
        val hidden = owner.hiddenWorkspaces
        remember(projection, spaces, agents, hidden) {
            val projects = projection.projects(spaces, agents, hidden)
            HostProjects(owner, projects, projection.counts)
        }
    }
}

internal fun HostSession.projects(query: String, filter: NavigationFilter) =
    navigationProjects(
        spaces, agents, cachedIds,
        navigationNeedle(query),
        filter, hiddenWorkspaces,
    )

internal fun LazyListScope.otherHosts(
    m: PaseoModel,
    groups: List<HostProjects>,
    filtered: Boolean,
    guard: (() -> Unit) -> Unit,
    close: () -> Unit,
    more: (NavigationMenu.RemoteAgent) -> Unit,
) {
    groups.forEach { (owner, projects) ->
        if (filtered && projects.isEmpty()) return@forEach
        val host = owner.host
        val prefix = "host/${host.uid}"
        item(prefix) {
            Box(Modifier.navigationRow(this)) {
                Line(
                    if (owner.daemon != null) I.Dns else I.CloudOff,
                    host.name,
                    owner.summary(),
                    color = accent,
                ) {
                    guard {
                        close()
                        m.connect(host)
                    }
                }
            }
        }
        for (project in projects) for (section in project.workspaces) {
            val w = section.workspace
            val key = "$prefix/workspace/${w.id}"
            val collapsible = !filtered && w.id.isNotBlank()
            val showing = !collapsible || m.workspaceExpansion.isExpanded(host.uid, w.id)
            fun toggle() { m.workspaceExpansion.toggle(host.uid, w.id) }
            val canCreate = w.id.isNotBlank() && !w.optBoolean("background")
            fun create() = guard {
                if (m.openOnHost(host, w.id)) {
                    close()
                    m.navigate(Page.NewChat)
                }
            }
            if (w.id.isNotBlank()) item(key) {
                val name = if (project.nested) "${project.name}  ${w.title}" else project.name
                Box(Modifier.navigationRow(this)) {
                    Line(
                        I.FolderOpen, name, w.workspaceWaitingLabel().orEmpty(),
                        end = {
                            if (collapsible) Action(
                                if (showing) I.ExpandLess else I.ExpandMore,
                                if (showing) ui("收起") else ui("展开"), Modifier.size(44.dp), muted,
                            ) { toggle() }
                            else if (filtered) Hint(displayCount(section.agents.size))
                            if (canCreate) Action(I.Add, ui("在此新建会话"), Modifier.size(44.dp), muted, ::create)
                        },
                        click = if (collapsible) ::toggle else null,
                    )
                }
            }
            if (showing && section.agents.isEmpty() && canCreate) newChatRow("$key/new", create = ::create)
            if (showing) sessionRows(section, m.workspaceExpansion, host.uid, owner.info.str("serverId", host.endpoint.id),
                filtered, "$prefix/agent/", owner.daemon != null,
                actions = { more(NavigationMenu.RemoteAgent(host.uid, it)) }) { agent, indent, disclosure ->
                NavigationSession(
                    agent, false, owner.daemon != null,
                    showProvider = m.sidebarProviderIcons,
                    startPadding = 23.dp + indent,
                    disclosure = disclosure,
                    more = { more(NavigationMenu.RemoteAgent(host.uid, agent.id)) },
                    open = {
                        guard {
                            close()
                            m.openOnHost(host, agent.str("workspaceId"), agent.id)
                        }
                    },
                )
            }
        }
    }
}

internal fun allowsSchedules(info: Json) =
    !info.has("permissions") || "automation.manage" in info.values("permissions")

@Composable
internal fun OtherHostSchedules(m: PaseoModel) {
    val others = m.connections.filterNot { it.host.uid == m.active?.uid }
    if (others.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Section(ui("其他主机的计划"))
        others.forEach { owner ->
            key(owner.host.uid, owner.daemon) { ScheduleSummary(m, owner) }
        }
    }
}

@Composable
private fun ScheduleSummary(m: PaseoModel, owner: HostSession) {
    val d = owner.daemon
    val allowed = allowsSchedules(owner.info)
    var retry by remember { mutableIntStateOf(0) }
    var schedules by remember(retry) { mutableStateOf<List<Json>?>(null) }
    var failed by remember(retry) { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(d, allowed, retry) {
        if (d == null || !allowed) return@LaunchedEffect
        try {
            val result = d.readHostSchedules()
            if (owner.daemon === d) schedules = result
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val rows = schedules.orEmpty()
    val subtitle = when {
        d == null -> ui(owner.status)
        !allowed -> ui("没有计划任务权限")
        failed -> ui("无法读取计划，请重试")
        schedules == null -> ui("正在加载")
        rows.isEmpty() -> ui("暂无计划任务")
        else -> ui("{0} 个计划  ", rows.size) + if (expanded) ui("收起") else ui("展开")
    }
    fun manage() {
        if (d != null && d === owner.daemon && m.activateHost(owner.host)) m.navigate(Page.Schedules)
    }
    Panel {
        Line(I.Dns, owner.host.name, subtitle, end = {
            if (d != null && allowed) {
                Action(I.Refresh, ui("刷新计划")) { retry++ }
                Action(I.ChevronRight, ui("切换主机管理计划")) { manage() }
            }
        }) {
            if (rows.isNotEmpty()) expanded = !expanded
        }
        NavigationDetails(expanded) {
            rows.forEach { schedule ->
                Line(
                    I.Schedule,
                    schedule.str("name", schedule.str("prompt", ui("计划任务"))),
                    listOf(schedule.str("status"), schedule.str("nextRunAt")).filter { it.isNotBlank() }.joinToString("  "),
                ) { manage() }
            }
        }
    }
}

