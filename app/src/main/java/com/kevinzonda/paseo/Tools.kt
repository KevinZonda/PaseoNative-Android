package com.kevinzonda.paseo

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

@Composable
fun Search(m: PaseoModel) {
    var q by rememberSaveable { mutableStateOf("") }
    Screen(m, ui("查找消息")) {
        SearchField(q, ui("搜索正文或工具调用")) { q = it }
        val matches =
            remember(m.entries, q) {
                m.entries.filter { e ->
                    if (q.isBlank()) e.type == "user_message"
                    else e.text.contains(q, true) || e.item.str("name").contains(q, true)
                }
            }
        LazyColumn(Modifier.padding(horizontal = 12.dp)) {
            item { Section(if (q.isBlank()) ui("对话提纲") else ui("匹配 ") + displayCount(matches.size) + ui(" 条")) }
            if (m.older && m.daemon != null)
                item { Line(I.History, if (m.paging) ui("加载中…") else ui("加载更早的消息")) { m.more() } }
            items(matches, key = { it.id }) { e ->
                Line(
                    if (e.type == "user_message") I.PersonOutline else I.AutoAwesome,
                    e.text.ifBlank { e.item.str("name", e.type) },
                ) {
                    m.jumpTo = e.id
                    m.back()
                }
            }
        }
    }
}

@Composable
fun Commands(m: PaseoModel) {
    Screen(m, ui("斜杠命令")) {
        Request(
            m,
            m.agentId,
            load = { it.rpc("list_commands_request", json("agentId" to m.agentId)) },
        ) { data ->
            val commands = data.rows("commands")
            LazyColumn {
                if (commands.isEmpty()) item { Empty(I.Code, ui("暂无命令")) }
                items(commands) { c ->
                    val name = "/" + c.str("name").trimStart('/')
                    Line(I.Code, name, c.str("description")) {
                        m.insertText = "$name "
                        m.back()
                    }
                }
            }
        }
    }
}

@Composable
fun Archive(m: PaseoModel) {
    var q by remember(m.active?.uid) { mutableStateOf("") }
    var section by remember(m.active?.uid) { mutableIntStateOf(0) }
    var selected by remember(m.daemon) { mutableStateOf<Json?>(null) }
    Screen(m, ui("已归档")) {
        SelectRow("", listOf(ui("会话"), ui("工作区")), section) { section = it }
        SearchField(q, ui("搜索归档")) { q = it }
        if (section == 1) {
            ArchivedWorkspaces(m, q.trim())
            return@Screen
        }
        Request(
            m,
            q,
            load = { c ->
                delay(240)
                c.rpc(
                    "fetch_agents_request",
                    json(
                        "filter" to
                            json(
                                "archivedOnly" to true,
                                "includeArchived" to true,
                                "query" to q.ifBlank { null },
                            ),
                        "page" to json("limit" to 200),
                    ),
                )
            },
        ) { data ->
            val rows =
                data
                    .rows("entries")
                    .map { it.obj("agent") }
                    .filter { it.str("archivedAt").isNotBlank() }
            LazyColumn {
                if (rows.isEmpty()) item { Empty(I.Archive, ui("暂无归档会话")) }
                items(rows) { a -> Line(I.Unarchive, a.title, a.cwd) { selected = a } }
            }
        }
    }
    selected?.let { RestoreAgentDialog(m, it) { selected = null } }
}

@Composable
internal fun RestoreAgentDialog(m: PaseoModel, a: Json, dismiss: () -> Unit) {
    val client = m.daemon ?: return
    val page = m.page
    Confirm(ui("恢复会话？"), "${client.host.name} · ${a.title}", dismiss, ui("恢复")) {
        if (m.daemon !== client || m.page != page) return@Confirm
        if (!m.info.workspaceAllows("workspace.write", hub = true)) {
            m.error = ui("当前账号没有恢复会话的权限")
            return@Confirm
        }
        m.act {
            val result = client.rpc("agent.unarchive.request", json("agentId" to a.id))
            check(result.str("agentId") == a.id) { ui("主机未确认恢复会话") }
            if (m.daemon !== client) return@act
            m.refresh(client)
            if (m.daemon !== client || m.page != page) return@act
            m.agents.find { it.id == a.id }?.let { m.open(it) } ?: m.back()
        }
    }
}

@Composable
fun Scripts(m: PaseoModel) {
    key(m.active?.uid, m.workspaceId, m.space?.str("projectRootPath")) {
        WorkspaceScripts(m)
    }
}

@Composable
private fun WorkspaceScripts(m: PaseoModel) {
    var refresh by remember { mutableIntStateOf(0) }
    var script by remember(m.daemon) { mutableStateOf<Json?>(null) }
    var editing by remember { mutableStateOf(false) }
    val root = m.space?.str("projectRootPath").orEmpty()
    if (editing) {
        ProjectScriptsEditor(m, root, { editing = false }) { refresh++ }
        return
    }
    val id = m.workspaceId
    Screen(m, ui("工作区脚本"), buttons = { Action(I.Refresh, ui("刷新")) { refresh++ } }) {
        if (!m.info.workspaceAccess("read")) {
            Hint(ui("主机未授予读取权限"), Modifier.padding(18.dp))
            return@Screen
        }
        if (root.isNotBlank() && !m.space?.str("projectId").isNullOrBlank())
            Line(I.Settings, ui("项目脚本配置"), root) { editing = true }
        Request(
            m,
            id,
            m.daemon,
            refresh,
            load = { it.rpc("workspace.script.list.request", json("workspaceId" to id)) },
        ) { data ->
            val rows = data.rows("scripts")
            LazyColumn {
                if (rows.isEmpty()) item { Empty(I.PlayCircleOutline, ui("此工作区没有脚本")) }
                items(rows) { s ->
                    Line(
                        if (s.str("lifecycle") == "running") I.StopCircle else I.PlayCircleOutline,
                        s.str("scriptName"),
                        s.str("lifecycle"),
                    ) {
                        if (m.info.workspaceAccess("write")) script = s
                        else m.error = ui("主机未授予工作区写入权限")
                    }
                }
            }
        }
    }
    script?.let { s ->
        val running = s.str("lifecycle") == "running"
        val client = m.daemon ?: return@let
        Confirm(if (running) ui("停止脚本？") else ui("在主机运行脚本？"), s.str("scriptName"), { script = null }) {
            m.act {
                if (m.daemon !== client || m.workspaceId != id) return@act
                client
                    .rpc(
                        "workspace.script." + if (running) "stop.request" else "start.request",
                        json("workspaceId" to id, "scriptName" to s.str("scriptName")),
                    )
                refresh++
            }
        }
    }
}

@Composable
fun Plugins(m: PaseoModel) = PluginGallery(m)

@Composable
fun Usage(m: PaseoModel) {
    var refresh by remember { mutableIntStateOf(0) }
    Screen(m, ui("用量"), buttons = { Action(I.Refresh, ui("刷新")) { refresh++ } }) {
        Request(
            m,
            refresh,
            load = {
                m.reports = emptyList()
                it.rpc("usage.list_reports.request", timeout = 90000)
            },
        ) {
            Form {
                m.reports.forEach { r ->
                    val data = r.obj("report")
                    Section(r.str("sourceLabel", r.id) + " " + r.obj("account").str("label"))
                    Panel {
                        Line(
                            providerVector(r.str("sourceId", r.str("sourceLabel"))) ?: I.DataUsage,
                            data.str("planLabel", data.str("status")),
                            r.str("fetchedAt"),
                        )
                        data.rows("windows").forEach { w ->
                            val pct =
                                w.optDouble("usedPct", 100.0 - w.optDouble("remainingPct", 100.0))
                            Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
                                Text(w.str("label") + ui(" · 已用 ") + pct.toInt() + "%")
                                UsageBar(
                                    progress = { pct.toFloat() / 100f },
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
                                )
                                if (w.has("resetsAt")) Hint(w.str("resetsAt"))
                            }
                        }
                    }
                }
                Section(ui("最近一轮 · 各会话"))
                val agents = m.agents.filter { it.optJSONObject("lastUsage") != null }
                if (agents.isEmpty()) Empty(I.DataUsage, ui("暂无用量记录"))
                else
                    Panel {
                        agents.forEach { a ->
                            val u = a.obj("lastUsage")
                            Line(
                                I.ChatBubbleOutline,
                                a.title,
                                ui(
                                    "输入 {0} · 输出 {1} tokens",
                                    displayCount(u.optLong("inputTokens")),
                                    displayCount(u.optLong("outputTokens")),
                                ),
                            ) {
                                m.open(a)
                            }
                        }
                    }
            }
        }
    }
}

@Composable
fun Schedules(m: PaseoModel) = key(m.active?.uid, m.daemon) { ScheduleScreen(m) }
