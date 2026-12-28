package com.kevinzonda.paseo.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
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

internal data class HostProjects(val owner: HostSession, val projects: List<NavigationProject>)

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
    expanded: List<String>,
    toggle: (String) -> Unit,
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
            val collapsible = !filtered && w.id.isNotBlank() && section.agents.isNotEmpty()
            val showing = !collapsible || key in expanded
            if (w.id.isNotBlank()) item(key) {
                val name = if (project.nested) "${project.name}  ${w.title}" else project.name
                Box(Modifier.navigationRow(this)) {
                    // With multiple search results, leave the matching rows visible for explicit selection.
                    val match = section.agents.singleOrNull()
                    fun openWorkspace() = guard {
                        close()
                        if (filtered && match != null) {
                            m.openOnHost(host, w.id, match.id)
                        } else if (m.openOnHost(host, w.id) && !w.optBoolean("background")) {
                            val recent = section.agents.firstOrNull { !it.optBoolean("background") }
                            when {
                                !filtered && m.tabs.canResumeForeground(w.id) -> m.tabs.resume(w.id)
                                recent != null -> m.openOnHost(host, w.id, recent.id)
                                section.agents.isEmpty() && owner.daemon != null -> m.navigate(Page.NewChat)
                            }
                        }
                    }
                    Line(
                        I.FolderOpen, name, w.workspaceWaitingLabel().orEmpty(),
                        end = {
                            if (collapsible) Action(
                                if (showing) I.ExpandLess else I.ExpandMore,
                                if (showing) ui("收起") else ui("展开"), Modifier.size(44.dp), muted,
                            ) { toggle(key) }
                            else if (filtered) Hint(displayCount(section.agents.size))
                        },
                        click = if (filtered && section.agents.size > 1) null else ::openWorkspace,
                    )
                }
            }
            if (showing) items(section.agents, key = { "$prefix/agent/${it.id}" }) { agent ->
                NavigationSession(
                    agent, false, owner.daemon != null,
                    startPadding = 36.dp,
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

