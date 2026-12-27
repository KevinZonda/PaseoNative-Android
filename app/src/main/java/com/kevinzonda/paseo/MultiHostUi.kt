package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

internal fun HostSession.summary(): String {
    if (daemon == null) return status
    val running = agents.count { navigationStatus(it, true) == "running" }
    val waiting = agents.count { navigationStatus(it, true) == "approval" }
    return listOfNotNull(
        status,
        if (running > 0) "$running 个运行中" else null,
        if (waiting > 0) "$waiting 个待批准" else null,
    ).joinToString(" · ")
}

internal fun PaseoModel.hostStatus(host: Host) =
    listOfNotNull(
        connections.find { it.host.uid == host.uid }?.summary() ?: "未连接",
        host.endpoint.host,
    ).joinToString(" · ")

internal data class HostProjects(val owner: HostSession, val projects: List<NavigationProject>)

internal fun HostSession.projects(query: String, filter: NavigationFilter) =
    navigationProjects(
        spaces, agents, daemon != null, cachedIds,
        if (query.isNotBlank() && host.name.contains(query.trim(), true)) "" else query,
        filter,
    )

internal fun LazyListScope.otherHosts(
    m: PaseoModel,
    groups: List<HostProjects>,
    filtered: Boolean,
    guard: (() -> Unit) -> Unit,
    close: () -> Unit,
) {
    groups.forEach { (owner, projects) ->
        if (filtered && projects.isEmpty()) return@forEach
        val host = owner.host
        val prefix = "host/${host.uid}"
        item(prefix) {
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
        for (project in projects) for (section in project.workspaces) {
            val w = section.workspace
            if (w.id.isNotBlank()) item("$prefix/workspace/${w.id}") {
                val name = if (project.nested) "${project.name} · ${w.title}" else project.name
                Line(I.FolderOpen, name, end = { Hint(section.agents.size.toString()) }) {
                    guard {
                        close()
                        if (m.openOnHost(host, w.id)) {
                            if (m.tabs.size(w.id) > 0) m.tabs.resume(w.id)
                            else if (section.agents.isNotEmpty())
                                m.openOnHost(host, w.id, section.agents.first().id)
                            else if (owner.daemon != null) m.navigate(Page.NewChat)
                        }
                    }
                }
            }
            items(section.agents, key = { "$prefix/agent/${it.id}" }) { agent ->
                NavigationSession(
                    agent, false, owner.daemon != null, agent.id in owner.cachedIds,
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
        Section("其他主机的计划")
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
            val result = d.rpc("schedule/list").rows("schedules")
            if (owner.daemon === d) schedules = result
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val rows = schedules.orEmpty()
    val subtitle = when {
        d == null -> owner.status
        !allowed -> "没有计划任务权限"
        failed -> "无法读取计划，请重试"
        schedules == null -> "正在加载"
        rows.isEmpty() -> "暂无计划任务"
        else -> "${rows.size} 个计划 · " + if (expanded) "收起" else "展开"
    }
    fun manage() {
        if (d != null && d === owner.daemon && m.activateHost(owner.host)) m.navigate(Page.Schedules)
    }
    Panel {
        Line(I.Dns, owner.host.name, subtitle, end = {
            if (d != null && allowed) {
                Action(I.Refresh, "刷新计划") { retry++ }
                Action(I.ChevronRight, "切换主机管理计划") { manage() }
            }
        }) {
            if (rows.isNotEmpty()) expanded = !expanded
        }
        if (expanded) rows.forEach { schedule ->
            Line(
                I.Schedule,
                schedule.str("name", schedule.str("prompt", "计划任务")),
                listOf(schedule.str("status"), schedule.str("nextRunAt")).filter { it.isNotBlank() }.joinToString(" · "),
            ) { manage() }
        }
    }
}

