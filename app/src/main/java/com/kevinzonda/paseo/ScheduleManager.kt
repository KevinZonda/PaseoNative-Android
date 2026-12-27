package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun scheduleStamp(time: String) = runCatching {
    Instant.parse(time).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
}.getOrDefault(time)

private fun scheduleStatus(status: String) = when (status) {
    "active" -> ui("已启用")
    "paused" -> ui("已暂停")
    "completed" -> ui("已完成")
    "running" -> ui("运行中")
    "succeeded" -> ui("成功")
    "failed" -> ui("失败")
    else -> status
}

private fun ScheduleForm.description() = buildString {
    if (cron) append("$timing ($timezone)")
    else append(ui("每 {0} ", timing) + if (milliseconds) ui("毫秒") else ui("分钟"))
    if (limit.isNotBlank()) append(ui("，最多 {0} 次", limit))
}

@Composable
internal fun ScheduleScreen(m: PaseoModel) {
    val daemon = m.daemon
    val owner = m.activeSession
    val save = owner?.scheduleSave
    val result = save?.result
    val canEdit = save?.blocksSave != true
    val allowed = m.info.schedulePermission("automation.manage")
    var refresh by remember { mutableIntStateOf(0) }
    var creating by remember { mutableStateOf(false) }
    var resume by remember { mutableStateOf<ScheduleSave?>(null) }
    var selected by remember { mutableStateOf<Json?>(null) }
    var pending by remember { mutableStateOf(setOf<String>()) }
    val scope = rememberCoroutineScope()
    var schedules by remember(refresh, allowed, result) { mutableStateOf<List<Json>?>(null) }
    var failure by remember(refresh, allowed, result) { mutableStateOf("") }
    LaunchedEffect(daemon, refresh, allowed, result) {
        if (daemon == null || !allowed) return@LaunchedEffect
        try {
            val result = daemon.rpc("schedule/list").getJSONArray("schedules").objects()
            if (m.daemon === daemon) schedules = result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (m.daemon === daemon) failure = e.message ?: ui("无法加载计划任务")
        }
    }
    Screen(m, ui("计划任务"), buttons = {
        Action(I.Refresh, ui("刷新")) { refresh++ }
        if (daemon != null && allowed && canEdit) Action(I.Add, ui("添加计划任务")) { creating = true }
    }) {
        val list = schedules
        LazyColumn(
            Modifier.padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
        ) {
            item { OtherHostSchedules(m) }
            item { Section(m.active?.name.orEmpty()) }
            if (owner != null && save != null && allowed) item {
                ScheduleSaveStatus(save, daemon != null && list != null,
                    dismiss = { if (owner.scheduleSave === save) owner.scheduleSave = null },
                    resume = { resume = save })
            }
            when {
                daemon == null -> item { Hint(m.status) }
                !allowed -> item { Empty(I.Schedule, ui("当前设备没有管理计划任务的权限")) }
                failure.isNotBlank() -> item { Line(I.Refresh, ui("重试"), failure) { refresh++ } }
                list == null -> item { BusyLine(Modifier.fillMaxWidth()) }
                list.isEmpty() -> item {
                    if (canEdit)
                        Empty(I.Schedule, ui("暂无计划任务"), ui("点右上角加号，为项目或已有会话设置定时指令。"))
                    else if (result == ScheduleResult.Unconfirmed) Empty(I.Schedule, ui("暂无计划任务"))
                }
                else -> items(list, key = { it.id }) { s ->
                    val form = ScheduleForm.from(s)
                    val next = s.str("nextRunAt")
                    Panel {
                        Line(
                            if (form.project == null) I.ChatBubbleOutline else I.FolderOpen,
                            s.str("name", form.prompt),
                            form.description() + if (next.isBlank()) "" else ui("\n下次 ") + scheduleStamp(next),
                            end = { Tag(if (s.id in pending) ui("处理中") else scheduleStatus(s.str("status"))) },
                        ) { selected = s }
                    }
                }
            }
        }
    }
    if (daemon == null || !allowed) return
    if (creating) ScheduleEditor(m, daemon, null, { creating = false })
    resume?.let { ScheduleEditor(m, daemon, it.original, { resume = null }, it) }
    selected?.let { s ->
        ScheduleDetails(m, daemon, s, s.id in pending || (save?.original?.id == s.id && !canEdit),
            { selected = null }, canEdit) { action ->
            if (s.id in pending || m.daemon !== daemon) return@ScheduleDetails
            pending += s.id
            scope.launch {
                try {
                    val result = daemon.rpc("schedule/$action", json("scheduleId" to s.id),
                        if (action == "run-once") 3600000L else 30000L)
                    if (m.daemon !== daemon) return@launch
                    val id = if (action == "delete") result.str("scheduleId") else result.obj("schedule").id
                    check(id == s.id) { ui("主机未确认计划任务，请刷新") }
                    refresh++
                } catch (e: Exception) {
                    if (m.daemon === daemon) m.report(e)
                } finally {
                    pending -= s.id
                }
            }
        }
    }
}

@Composable
private fun ScheduleSaveStatus(save: ScheduleSave, loaded: Boolean, dismiss: () -> Unit, resume: () -> Unit) {
    val state = save.result
    val label = when (state) {
        ScheduleResult.Pending -> ui("正在等待主机确认…")
        ScheduleResult.Saved -> if (save.original == null) ui("计划任务已创建") else ui("已保存")
        ScheduleResult.Failed -> ui("保存失败")
        ScheduleResult.Unconfirmed -> ui("保存结果待确认，请先核对任务列表，避免重复提交。")
    }
    Panel {
        Line(I.Schedule, save.form.name.ifBlank { save.form.prompt },
            listOf(label, save.detail).filter { it.isNotBlank() }.joinToString("\n"), unlimitedSubtitle = true,
            end = {
                if (!save.blocksSave) Action(I.Close, ui("关闭"), click = dismiss)
            })
        when (state) {
            ScheduleResult.Pending -> BusyLine(Modifier.fillMaxWidth())
            ScheduleResult.Unconfirmed -> if (loaded) LinkButton(onClick = dismiss) { Text(ui("已核对列表")) }
            ScheduleResult.Failed -> if (loaded) LinkButton(onClick = resume) { Text(ui("继续编辑")) }
            ScheduleResult.Saved -> Unit
        }
    }
}

@Composable
private fun ScheduleDetails(
    m: PaseoModel, daemon: Daemon, s: Json, pending: Boolean,
    close: () -> Unit, canEdit: Boolean, perform: (String) -> Unit,
) {
    var action by remember(s.id) { mutableStateOf("") }
    val form = ScheduleForm.from(s)
    val project = form.project
    val title = form.name.ifBlank { form.prompt }
    when (action) {
        "edit" -> ScheduleEditor(m, daemon, s, close)
        "logs" -> ScheduleHistory(m, s, close)
        "" -> Sheet(form.name.ifBlank { ui("计划任务") }, close) {
            SelectionContainer { Text(form.prompt, Modifier.padding(18.dp)) }
            Line(I.Schedule, form.description(), scheduleStatus(s.str("status")))
            if (project != null) {
                val details = buildString {
                    append(listOf(project.provider, project.model, project.mode, project.thinking)
                        .filter { it.isNotBlank() }.joinToString("  "))
                    if (m.info.obj("features").optBoolean("workspaceMultiplicity")) {
                        if (isNotEmpty()) append('\n')
                        append(if (project.worktree) ui("独立工作树") else ui("本地目录"))
                        append(if (project.archive) ui("，完成后自动归档") else ui("，保留工作区"))
                    }
                }
                Line(I.FolderOpen, project.cwd, details, unlimitedSubtitle = true)
            } else Line(I.ChatBubbleOutline,
                m.agents.find { it.id == form.agentId }?.title ?: form.agentId)
            if (s.str("expiresAt").isNotEmpty())
                Line(I.Event, ui("到期时间"), scheduleStamp(s.str("expiresAt")))
            Line(I.History, ui("运行历史"), scheduleStamp(s.str("lastRunAt"))) { action = "logs" }
            if (pending) BusyLine(Modifier.fillMaxWidth())
            else {
                if (canEdit) Line(I.Edit, ui("编辑计划")) { action = "edit" }
                Line(I.PlayArrow, ui("运行一次")) { action = "run-once" }
                if (s.str("status") == "active") Line(I.Pause, ui("暂停")) { action = "pause" }
                if (s.str("status") == "paused") Line(I.PlayCircle, ui("继续")) { action = "resume" }
                Line(I.DeleteOutline, ui("删除"), color = palette.error) { action = "delete" }
            }
        }
        else -> {
            val op = action
            val label = mapOf("pause" to ui("暂停"), "resume" to ui("继续"), "delete" to ui("删除"), "run-once" to ui("运行一次"))[op]
            Confirm(
                ui("{0}？", label), daemon.host.name + "  " + title, close,
                ok = if (op == "delete") ui("删除") else ui("确认"),
                dangerous = op == "delete",
            ) { perform(op) }
        }
    }
}

@Composable
private fun ScheduleHistory(m: PaseoModel, s: Json, close: () -> Unit) {
    var version by remember { mutableIntStateOf(0) }
    val daemon = m.daemon
    PaseoSheet(close, ui("运行历史")) {
        Line(I.Refresh, ui("刷新"), s.str("name", s.str("prompt"))) { version++ }
        Request(m, daemon, s.id, version, load = { it.rpc("schedule/logs", json("scheduleId" to s.id)) }) { data ->
            val runs = scheduleRuns(data)
            if (runs.isEmpty()) Empty(I.History, ui("尚无运行记录"))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
                items(runs, key = { it.id }) { run ->
                    var open by remember { mutableStateOf(false) }
                    Line(I.Schedule, scheduleStatus(run.str("status")), scheduleStamp(run.str("startedAt")),
                        color = if (run.str("status") == "failed") palette.error else ink) { open = !open }
                    if (open) {
                        SelectionContainer {
                            Column(Modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Hint(ui("计划 ") + scheduleStamp(run.str("scheduledFor")))
                                if (run.str("endedAt").isNotEmpty()) Hint(ui("结束 ") + scheduleStamp(run.str("endedAt")))
                                if (run.str("agentId").isNotEmpty()) Hint(ui("会话 ") + run.str("agentId"))
                                if (run.str("workspaceId").isNotEmpty()) Hint(ui("工作区 ") + run.str("workspaceId"))
                                if (run.str("error").isNotEmpty()) Text(run.str("error"), color = palette.error)
                                if (run.str("output").isNotEmpty()) Text(run.str("output"))
                            }
                        }
                        scheduleRunAgent(run, m.agents)?.let { agent ->
                            Line(I.ChatBubbleOutline, ui("打开会话"), agent.title) {
                                if (m.daemon === daemon) { close(); m.open(agent) }
                            }
                        }
                    }
                }
            }
        }
    }
}
