package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ScheduleEditor(
    m: PaseoModel, daemon: Daemon, original: Json?, close: () -> Unit, saved: () -> Unit,
) {
    val initial = remember(original) {
        original?.let { ScheduleForm.from(it) } ?: ScheduleForm(
            agentId = (m.agent ?: m.agents.firstOrNull())?.id.orEmpty(),
            project = if (m.agents.isEmpty()) ScheduleProject() else null,
        )
    }
    var form by remember { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val lifecycle = m.info.obj("features").optBoolean("workspaceMultiplicity")
    val create = original == null
    val project = form.project
    Sheet(if (create) ui("新建计划任务") else ui("编辑计划任务"), close) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Hint(ui("主机 · ") + daemon.host.name)
            if (saving) {
                BusyLine(Modifier.fillMaxWidth())
                Hint(ui("正在等待主机确认…"))
                return@Column
            }
            Field(form.name, ui("任务名称（可选）")) { form = form.copy(name = it) }
            Field(form.prompt, ui("定时发送的指令"), multi = true) { form = form.copy(prompt = it) }
            SelectRow(ui("周期"), listOf(ui("间隔"), "Cron"), if (form.cron) 1 else 0) { index ->
                val cron = index == 1
                if (cron != form.cron) form = form.copy(
                    cron = cron,
                    timing = if (cron == initial.cron) initial.timing else if (cron) "0 9 * * 1-5" else "60",
                    milliseconds = !cron && initial.milliseconds,
                )
            }
            Hint(when {
                form.cron -> ui("分 时 日 月 星期 · ") + form.timezone
                form.milliseconds -> ui("间隔（毫秒）")
                else -> ui("间隔（分钟，1 至 525600）")
            })
            Field(form.timing, if (form.cron) ui("例如 0 9 * * 1-5") else ui("间隔")) { form = form.copy(timing = it) }
            if (!form.validTiming) Hint(if (form.cron) ui("Cron 需要五个字段") else ui("请输入有效间隔"))
            Hint(ui("最多运行次数 · 留空不限"))
            Field(form.limit, ui("不限")) { form = form.copy(limit = it.trim()) }
            if (!form.validLimit) Hint(ui("请输入正整数，或留空取消限制"))
            if (create) SelectRow(ui("目标"), listOf(ui("已有会话"), ui("项目新会话")), if (project == null) 0 else 1) {
                form = form.copy(project = if (it == 0) null else project ?: ScheduleProject())
            }

            @Composable
            fun Save(valid: Boolean) {
                if (error.isNotBlank()) Text(error, color = palette.error)
                val enabled = valid && form.prompt.isNotBlank() && form.validTiming && form.validLimit &&
                    (create || form != initial)
                Cta(if (create) ui("创建计划") else ui("保存修改"), enabled) {
                    if (saving || m.daemon !== daemon || !m.info.schedulePermission("automation.manage")) return@Cta
                    saving = true
                    error = ""
                    val draft = form
                    scope.launch {
                        try {
                            val args = draft.request(original, lifecycle)
                            val reply = daemon.rpc(if (create) "schedule/create" else "schedule/update", args)
                            if (m.daemon !== daemon) return@launch
                            if (!scheduleConfirmed(args, reply.obj("schedule")))
                                m.error = ui("主机未确认全部计划设置，请核对刷新后的任务")
                            saved()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: ui("保存失败")
                        } finally {
                            saving = false
                        }
                    }
                }
            }

            if (project == null) {
                val target = m.agents.find { it.id == form.agentId }
                if (create) {
                    if (m.agents.isEmpty()) Hint(ui("暂无可选会话，可切换到项目新会话"))
                    else ScheduleChoice(ui("会话"), form.agentId, m.agents.map { it.id to it.title }) {
                        form = form.copy(agentId = it)
                    }
                } else Line(I.ChatBubbleOutline, target?.title ?: form.agentId, ui("会话目标不可更换"))
                Save(if (create) target != null else form.agentId.isNotBlank())
            } else {
                if (lifecycle) Line(I.Archive, ui("完成后自动归档"), ui("归档本次运行创建的工作区"), end = {
                    Toggle(ui("完成后自动归档"), project.archive) {
                        form = form.copy(project = project.copy(archive = it))
                    }
                })
                ProjectOptions(m, project, if (create) null else initial.project, lifecycle,
                    change = { form = form.copy(project = it) }) { valid -> Save(valid) }
            }
        }
    }
}

@Composable
private fun ProjectOptions(
    m: PaseoModel, project: ScheduleProject, initial: ScheduleProject?, lifecycle: Boolean,
    change: (ScheduleProject) -> Unit, save: @Composable (Boolean) -> Unit,
) {
    val cwd = project.cwd
    var configure by remember { mutableStateOf(initial == null) }
    if (!configure) {
        Line(I.FolderOpen, ui("更改项目与模型"), cwd + "\n" +
            listOf(project.provider, project.model, project.mode, project.thinking)
                .filter { it.isNotBlank() }.joinToString(" · ")) { configure = true }
        save(cwd.isNotBlank() && project.provider.isNotBlank())
        return
    }
    if (initial != null) Line(I.Close, ui("取消项目修改")) {
        change(initial.copy(archive = project.archive))
        configure = false
    }
    if (!m.info.schedulePermission("workspace.read", "hub.execute") ||
        !m.info.schedulePermission("daemon.read", "hub.execute")) {
        Hint(ui("当前设备无权读取项目或模型"))
        return
    }
    Request(m, m.daemon, resultSpacing = 10.dp, load = { it.rpc("project.list.request") }) { data ->
        val roots = scheduleRoots(data.rows("projects"))
        val options = roots.map {
            val path = it.str("projectRootPath").trim()
            path to (it.str("projectCustomName", it.str("projectDisplayName")) + "\n" + path)
        }
        if (roots.isEmpty()) Hint(ui("主机上没有可选项目"))
        else ScheduleChoice(ui("项目"), cwd, options) { path ->
            if (path != cwd) change(ScheduleProject(cwd = path, archive = project.archive))
        }
        if (cwd.isBlank()) return@Request
        Hint(ui("每次运行会在选定项目中新建会话"))
        val root = roots.find { it.str("projectRootPath").trim() == cwd }
        if (root == null) Hint(ui("保留主机上原有的目录 · {0}", cwd))
        if (lifecycle && root?.str("projectKind") == "git")
            SelectRow(ui("运行目录"), listOf(ui("本地目录"), ui("独立工作树")), if (project.worktree) 1 else 0) {
                change(project.copy(worktree = it == 1))
            }
        var revision by remember(cwd) { mutableIntStateOf(0) }
        Request(m, m.daemon, cwd, revision, resultSpacing = 10.dp, load = {
            it.rpc("get_providers_snapshot_request", json("cwd" to cwd))
        }) { snapshot ->
            val providers = snapshot.rows("entries").filter {
                it.optBoolean("enabled", true) && it.str("status") == "ready"
            }
            val provider = providers.find { it.str("provider") == project.provider }
            ScheduleChoice(ui("提供方"), project.provider, providers.map {
                it.str("provider") to it.str("label", it.str("provider"))
            }) { id ->
                if (id != project.provider) change(project.copy(provider = id, model = "", mode = "", thinking = ""))
            }
            if (provider == null) Line(I.Refresh, ui("刷新提供方"), if (providers.isEmpty()) ui("暂无可用提供方") else "") { revision++ }
            else {
                val models = provider.rows("models").filter { it.optBoolean("isSelectable", true) }
                val selected = findComposerModel(models, project.model)
                val modes = provider.rows("modes")
                val thinking = selected?.rows("thinkingOptions").orEmpty()
                fun options(rows: List<Json>) = listOf("" to ui("主机默认")) + rows.map { it.id to it.str("label", it.id) }
                ScheduleChoice(ui("模型"), selected?.id ?: project.model, options(models)) {
                    if (it != project.model) change(project.copy(model = it, thinking = ""))
                }
                if (modes.isNotEmpty() || project.mode.isNotBlank())
                    ScheduleChoice(ui("权限模式"), project.mode, options(modes)) { change(project.copy(mode = it)) }
                if (thinking.isNotEmpty() || project.thinking.isNotBlank())
                    ScheduleChoice(ui("思考"), project.thinking, options(thinking)) { change(project.copy(thinking = it)) }
                save(project.model.isBlank() || selected != null)
            }
        }
    }
}

@Composable
private fun ScheduleChoice(
    label: String, selected: String, options: List<Pair<String, String>>, choose: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val title = options.find { it.first == selected }?.second ?: selected.ifBlank { ui("请选择") }
    Line(if (open) I.ExpandLess else I.ExpandMore, label, title, end = {}) { open = !open }
    if (open) {
        var search by remember { mutableStateOf("") }
        if (options.size > 7) SearchField(search, ui("查找{0}", label)) { search = it }
        val matches = options.filter { it.second.contains(search, true) || it.first.contains(search, true) }
        LazyColumn(Modifier.heightIn(max = 240.dp)) {
            items(matches) { (id, value) ->
                Line(if (id == selected) I.CheckCircle else I.RadioButtonUnchecked, value, end = {}) {
                    choose(id)
                    open = false
                }
            }
        }
    }
}
