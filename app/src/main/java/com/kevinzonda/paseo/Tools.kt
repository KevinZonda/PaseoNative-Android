package com.kevinzonda.paseo

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.outlined.*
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
    Screen(m, "查找消息") {
        Field(q, "搜索正文或工具调用", Modifier.padding(horizontal = 16.dp)) { q = it }
        val matches =
            remember(m.entries, q) {
                m.entries.filter { e ->
                    if (q.isBlank()) e.type == "user_message"
                    else e.text.contains(q, true) || e.item.str("name").contains(q, true)
                }
            }
        LazyColumn(Modifier.padding(horizontal = 12.dp)) {
            item { Section(if (q.isBlank()) "对话提纲" else "匹配 " + matches.size + " 条") }
            if (m.older && m.daemon != null)
                item { Line(I.History, if (m.paging) "加载中…" else "加载更早的消息") { m.more() } }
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
    Screen(m, "斜杠命令") {
        Request(
            m,
            m.agentId,
            load = { it.rpc("list_commands_request", json("agentId" to m.agentId)) },
        ) { data ->
            val commands = data.rows("commands")
            LazyColumn {
                if (commands.isEmpty()) item { Empty(I.Code, "暂无命令") }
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
    Screen(m, "已归档") {
        SelectRow("", listOf("会话", "工作区"), section) { section = it }
        Field(q, "搜索归档", Modifier.padding(horizontal = 16.dp)) { q = it }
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
                if (rows.isEmpty()) item { Empty(I.Archive, "暂无归档会话") }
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
    Confirm("恢复会话？", "${client.host.name} · ${a.title}", dismiss, "恢复") {
        if (m.daemon !== client || m.page != page) return@Confirm
        if (!m.info.workspaceAllows("workspace.write", hub = true)) {
            m.error = "当前账号没有恢复会话的权限"
            return@Confirm
        }
        m.act {
            val result = client.rpc("agent.unarchive.request", json("agentId" to a.id))
            check(result.str("agentId") == a.id) { "主机未确认恢复会话" }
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
    Screen(m, "工作区脚本", buttons = { Action(I.Refresh, "刷新") { refresh++ } }) {
        if (!m.info.workspaceAccess("read")) {
            Hint("主机未授予读取权限")
            return@Screen
        }
        if (root.isNotBlank() && !m.space?.str("projectId").isNullOrBlank())
            Line(I.Settings, "项目脚本配置", root) { editing = true }
        Request(
            m,
            id,
            m.daemon,
            refresh,
            load = { it.rpc("workspace.script.list.request", json("workspaceId" to id)) },
        ) { data ->
            val rows = data.rows("scripts")
            LazyColumn {
                if (rows.isEmpty()) item { Empty(I.PlayCircleOutline, "此工作区没有脚本") }
                items(rows) { s ->
                    Line(
                        if (s.str("lifecycle") == "running") I.StopCircle else I.PlayCircleOutline,
                        s.str("scriptName"),
                        s.str("lifecycle"),
                    ) {
                        if (m.info.workspaceAccess("write")) script = s
                        else m.error = "主机未授予工作区写入权限"
                    }
                }
            }
        }
    }
    script?.let { s ->
        val running = s.str("lifecycle") == "running"
        val client = m.daemon ?: return@let
        Confirm(if (running) "停止脚本？" else "在主机运行脚本？", s.str("scriptName"), { script = null }) {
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
fun Plugins(m: PaseoModel) {
    var refresh by remember { mutableIntStateOf(0) }
    var action by remember { mutableStateOf<Pair<Json, String>?>(null) }
    Screen(m, "插件", buttons = { Action(I.Refresh, "刷新") { refresh++ } }) {
        Request(m, refresh, load = { it.rpc("plugin.list.request") }) { data ->
            val plugins = data.rows("plugins")
            LazyColumn(
                Modifier.padding(horizontal = 15.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                item {
                    Hint(
                        "管理当前主机上的插件。React Native 插件界面不会在此客户端执行。",
                        Modifier.padding(vertical = 12.dp),
                    )
                }
                if (plugins.isEmpty()) item { Empty(I.Extension, "主机未安装插件") }
                items(plugins) { p ->
                    Panel {
                        val enabled = p.optBoolean("enabled")
                        Line(
                            I.Extension,
                            p.str("name", p.id),
                            p.str("status"),
                            end = {
                                Toggle(p.str("name", p.id), enabled, { action = p to if (it) "enable" else "disable" })
                            },
                        )
                        if (enabled)
                            LinkButton(onClick = { action = p to "reload" }) { Text("重新加载") }
                    }
                }
            }
        }
    }
    action?.let { (p, op) ->
        val label =
            when (op) {
                "enable" -> "启用"
                "disable" -> "停用"
                else -> "重新加载"
            }
        Confirm(label + "插件？", p.str("name", p.id) + " · 修改会影响连接到这台主机的所有客户端。", { action = null }) {
            m.act {
                m.client().rpc("plugin.$op.request", json("pluginId" to p.id))
                refresh++
            }
        }
    }
}

@Composable
fun Usage(m: PaseoModel) {
    var refresh by remember { mutableIntStateOf(0) }
    Screen(m, "用量", buttons = { Action(I.Refresh, "刷新") { refresh++ } }) {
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
                            I.DataUsage,
                            data.str("planLabel", data.str("status")),
                            r.str("fetchedAt"),
                        )
                        data.rows("windows").forEach { w ->
                            val pct =
                                w.optDouble("usedPct", 100.0 - w.optDouble("remainingPct", 100.0))
                            Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
                                Text(w.str("label") + " · 已用 " + pct.toInt() + "%")
                                UsageBar(
                                    progress = { pct.toFloat() / 100f },
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
                                )
                                if (w.has("resetsAt")) Hint(w.str("resetsAt"))
                            }
                        }
                    }
                }
                Section("最近一轮 · 各会话")
                val agents = m.agents.filter { it.optJSONObject("lastUsage") != null }
                if (agents.isEmpty()) Empty(I.DataUsage, "暂无用量记录")
                else
                    Panel {
                        agents.forEach { a ->
                            val u = a.obj("lastUsage")
                            Line(
                                I.ChatBubbleOutline,
                                a.title,
                                "输入 ${u.optLong("inputTokens")} · 输出 ${u.optLong("outputTokens")} tokens",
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
fun Schedules(m: PaseoModel) {
    var refresh by remember { mutableIntStateOf(0) }
    var new by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Json?>(null) }
    var op by remember { mutableStateOf("") }
    Screen(
        m,
        "计划任务",
        buttons = {
            Action(I.Refresh, "刷新") { refresh++ }
            Action(I.Add, "添加计划任务") { new = true }
        },
    ) {
        Request(m, refresh, load = { it.rpc("schedule/list") }) { data ->
            val list = data.rows("schedules")
            LazyColumn(
                Modifier.padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                item { OtherHostSchedules(m) }
                if (list.isEmpty()) item { Empty(I.Schedule, "暂无计划任务", "点右上角加号，为现有会话设置定时提示。") }
                items(list) { s ->
                    Panel {
                        Line(
                            I.Schedule,
                            s.str("name", s.str("prompt")),
                            s.str("nextRunAt", s.str("status")),
                            end = { Tag(s.str("status")) },
                        ) {
                            selected = s
                        }
                    }
                }
            }
        }
    }
    if (new) {
        var prompt by remember { mutableStateOf("") }
        var name by remember { mutableStateOf("") }
        var timing by remember { mutableStateOf("60") }
        var target by remember { mutableStateOf(m.agent ?: m.agents.firstOrNull()) }
        var cron by remember { mutableStateOf(false) }
        Sheet("新建计划任务", { new = false }) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (target == null) Hint("请先新建会话")
                else {
                    Field(name, "任务名称") { name = it }
                    Field(prompt, "定时发送的指令", multi = true) { prompt = it }
                    SelectRow("周期", listOf("间隔", "Cron"), if (cron) 1 else 0) {
                        cron = it == 1
                        timing = ""
                    }
                    Field(timing, if (cron) "例如 0 9 * * 1-5" else "间隔分钟") { timing = it }
                    Hint("在选中的主机会话中自动运行")
                    Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                        m.agents.forEach { a ->
                            Line(
                                if (target?.id == a.id) I.CheckCircle else I.RadioButtonUnchecked,
                                a.title,
                            ) {
                                target = a
                            }
                        }
                    }
                    val interval = timing.toLongOrNull() ?: 0
                    Cta(
                        "创建计划",
                        prompt.isNotBlank() &&
                            (if (cron) timing.isNotBlank() else interval in 1L..525600L),
                    ) {
                        val cadence =
                            if (cron)
                                json(
                                    "type" to "cron",
                                    "expression" to timing,
                                    "timezone" to java.util.TimeZone.getDefault().id,
                                )
                            else json("type" to "every", "everyMs" to interval * 60000)
                        m.act {
                            m.client()
                                .rpc(
                                    "schedule/create",
                                    json(
                                        "name" to name.ifBlank { null },
                                        "prompt" to prompt,
                                        "cadence" to cadence,
                                        "target" to
                                            json("type" to "agent", "agentId" to target!!.id),
                                        "runOnCreate" to false,
                                    ),
                                )
                            new = false
                            refresh++
                        }
                    }
                }
            }
        }
    }
    selected?.let { s ->
        if (op == "")
            Sheet(s.str("name", "计划任务"), { selected = null }) {
                SelectionContainer { Text(s.str("prompt"), Modifier.padding(18.dp)) }
                val cadence = s.obj("cadence")
                Hint(
                    cadence.str("expression", "每 ${cadence.optLong("everyMs")/60000} 分钟"),
                    Modifier.padding(horizontal = 18.dp),
                )
                Line(I.PlayArrow, "运行一次") { op = "run-once" }
                if (s.str("status") == "active") Line(I.Pause, "暂停") { op = "pause" }
                if (s.str("status") == "paused") Line(I.PlayCircle, "继续") { op = "resume" }
                Line(I.DeleteOutline, "删除", color = palette.error) { op = "delete" }
            }
        else {
            val action = op
            val label =
                mapOf("pause" to "暂停", "resume" to "继续", "delete" to "删除", "run-once" to "运行一次")[op]
            Confirm(
                "$label？",
                s.str("name", s.str("prompt")),
                {
                    op = ""
                    selected = null
                },
            ) {
                m.act {
                    m.client().rpc("schedule/$action", json("scheduleId" to s.id), 3600000)
                    refresh++
                }
            }
        }
    }
}
