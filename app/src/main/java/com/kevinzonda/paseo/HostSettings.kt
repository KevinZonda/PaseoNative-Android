package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray

private enum class HostSection(private val source: String) {
    Tools("Agent 工具与指令"), Skills("Paseo Skills"), Terminal("终端配置"), Runtime("Daemon 与任务恢复");

    val heading get() = ui(source)
}

internal fun Json.hostAllows(permission: String) =
    !has("permissions") || permission in values("permissions")

// Hosts may re-serialize object keys in schema order. Argument and profile order do matter.
internal fun sameHostValue(a: Any?, b: Any?): Boolean = when {
    a is Json && b is Json -> a.length() == b.length() && a.keys().asSequence().all {
        b.has(it) && sameHostValue(a.opt(it), b.opt(it))
    }
    a is JSONArray && b is JSONArray -> a.length() == b.length() &&
        (0 until a.length()).all { sameHostValue(a.opt(it), b.opt(it)) }
    else -> a == b
}

/** Only send indicated patch keys. Arrays, particularly profiles, are replaced as a unit. */
internal fun matchesHostPatch(before: Json, current: Json, patch: Json): Boolean =
    patch.keys().asSequence().all { k ->
        val nested = patch.optJSONObject(k)
        if (nested != null) matchesHostPatch(before.obj(k), current.obj(k), nested)
        else sameHostValue(before.opt(k), current.opt(k))
    }

internal suspend fun Daemon.readHostSettings(): Json =
    rpc("get_daemon_config_request").getJSONObject("config")

private data class Decision(val title: String, val detail: String, val apply: () -> Unit)

/** Keep the original snapshot for conflict checks even if another save returns newer settings. */
internal class HostInstructionDrafts {
    data class Draft(val before: Json, val text: String)

    private val drafts = mutableStateMapOf<String, Draft>()

    operator fun get(name: String) = drafts[name]

    fun edit(name: String, config: Json, initial: String, text: String) {
        if (text == initial) drafts.remove(name)
        else drafts[name] = Draft(drafts[name]?.before ?: config, text)
    }

    fun accept(config: Json, patch: Json? = null) {
        if (patch == null) drafts.clear() // Explicit refresh discards all edits.
        else drafts.keys.toList().forEach { name ->
            if (patch.has(name) || config.opt(name) == drafts[name]?.text) drafts.remove(name)
        }
    }
}

/** Owned by the sheet for exactly one host, socket and permission set. */
internal class HostEdits(
    private val model: PaseoModel,
    val client: Daemon,
    private val scope: CoroutineScope,
) {
    private var decision by mutableStateOf<Decision?>(null)
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    var config by mutableStateOf<Json?>(null)
        private set
    val instructionDrafts = HostInstructionDrafts()
    val info get() = model.info
    val features get() = info.obj("features")
    val editable get() = !busy && info.hostAllows("daemon.manage")

    fun verify(write: Boolean = true) {
        check(model.active?.uid == client.host.uid && model.daemon === client && !client.closed.isCompleted) {
            ui("连接已变化，请重新打开设置")
        }
        check(info.hostAllows("daemon.read") && (!write || info.hostAllows("daemon.manage"))) {
            ui("此设备没有所需的主机权限")
        }
    }

    fun run(write: Boolean = true, operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                verify(write)
                operation()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                error = e.message ?: ui("操作失败，请重新读取主机设置")
            } finally {
                busy = false
            }
        }
    }

    fun confirm(title: String, detail: String, apply: () -> Unit) {
        decision = Decision(title, client.host.name + "\n" + detail, apply)
    }

    @Composable
    fun Feedback() {
        if (busy) BusyLine(Modifier.fillMaxWidth().padding(horizontal = 12.dp))
        if (error.isNotEmpty()) Text(error, Modifier.padding(12.dp), color = palette.error)
        decision?.let { Confirm(it.title, it.detail, { decision = null }, submit = it.apply) }
    }

    fun refresh() = run(write = false) {
        val result = client.readHostSettings()
        instructionDrafts.accept(result)
        config = result
    }

    fun save(patch: Json, before: Json? = config) {
        if (before == null) return
        run {
            val current = client.readHostSettings()
            check(matchesHostPatch(before, current, patch)) { ui("该设置已在其他设备修改，请刷新后重试。") }
            verify()
            val result = client.rpc("set_daemon_config_request", json("config" to patch))
                .getJSONObject("config")
            check(matchesHostPatch(patch, result, patch)) { ui("主机未确认全部更改，请刷新查看实际设置。") }
            instructionDrafts.accept(result, patch)
            config = result
            if (patch.has("usage")) {
                client.hostUsage.invalidate()
                if (model.daemon === client) model.reports = emptyList()
            }
        }
    }
}

@Composable
internal fun HostSettings(m: PaseoModel, host: Host) {
    var section by remember { mutableStateOf<HostSection?>(null) }
    val c = m.daemon
    Section(ui("主机设置 ") + host.name)
    Panel {
        when {
            c == null -> Line(I.Dns, ui("连接主机后可管理"), m.status)
            !m.info.hostAllows("daemon.read") -> Line(I.Lock, ui("此设备没有主机设置读取权限"))
            else -> {
                Line(I.Build, HostSection.Tools.heading) { section = HostSection.Tools }
                Line(I.Extension, HostSection.Skills.heading) { section = HostSection.Skills }
                Line(I.Terminal, HostSection.Terminal.heading) { section = HostSection.Terminal }
                Line(I.Dns, HostSection.Runtime.heading, m.info.str("version")) { section = HostSection.Runtime }
            }
        }
    }
    val selected = section ?: return
    Sheet(selected.heading, { section = null }) {
        Hint(host.name + "  " + host.endpoint.host, Modifier.padding(12.dp))
        val read = m.info.hostAllows("daemon.read")
        val manage = m.info.hostAllows("daemon.manage")
        when {
            c == null -> Hint(m.status, Modifier.padding(12.dp))
            !read -> Hint(ui("此设备没有主机设置读取权限"), Modifier.padding(12.dp))
            else -> key(c, manage, selected) {
                val scope = rememberCoroutineScope()
                val edits = remember { HostEdits(m, c, scope) }
                if (!manage) Hint(ui("当前设备没有主机管理权限，仅可查看"), Modifier.padding(12.dp))
                if (selected == HostSection.Skills) {
                    HostSkills(edits)
                } else {
                    LaunchedEffect(edits) { edits.refresh() }
                    if (!edits.busy) Line(I.Refresh, ui("刷新设置"), ui("将放弃未保存的编辑")) { edits.refresh() }
                    edits.Feedback()
                    edits.config?.let { config ->
                        key(config) {
                            when (selected) {
                                HostSection.Terminal -> HostTerminalSettings(edits, config)
                                HostSection.Tools -> HostToolSettings(edits, config)
                                HostSection.Runtime -> HostRuntimeSettings(edits, config)
                            }
                        }
                    }
                }
            }
        }
        // Survives the expected socket replacement, unlike editable config and drafts.
        if (selected == HostSection.Runtime) DaemonLifecycle(m, host)
    }
}

@Composable
internal fun HostEdits.setting(
    label: String,
    hint: String,
    checked: Boolean,
    patch: (Boolean) -> Json,
) {
    Line(I.Tune, label, hint, end = {
        if (editable) Toggle(label, checked) { next ->
            val change = patch(next)
            confirm(if (next) ui("开启「{0}」？", label) else ui("关闭「{0}」？", label), hint) { save(change) }
        } else Tag(if (checked) ui("开") else ui("关"))
    })
}

@Composable
private fun HostEdits.instructions(label: String, name: String, initial: String, allowBlank: Boolean) {
    Section(label)
    if (!info.hostAllows("daemon.manage")) {
        Hint(initial.ifBlank { ui("未设置") }, Modifier.padding(12.dp))
        return
    }
    val current = config ?: return
    val draft = instructionDrafts[name]
    val text = draft?.text ?: initial
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Field(text, label, multi = true) { if (!busy) instructionDrafts.edit(name, current, initial, it) }
        LinkButton(enabled = editable && draft != null && (allowBlank || text.isNotBlank()), onClick = {
            confirm(ui("保存{0}？", label), ui("修改会影响此主机上的会话。")) { save(json(name to text), draft?.before) }
        }) { Text(ui("保存{0}", label)) }
    }
}

@Composable
private fun HostToolSettings(edits: HostEdits, config: Json) = with(edits) {
    val modern = features.optBoolean("daemonToolsConfig")
    val tools = config.obj("tools")
    val enabled = tools.optBoolean("enabled", config.obj("mcp").optBoolean("injectIntoAgents", true))
    setting(ui("启用 Paseo 工具"), ui("允许 Agent 使用主机提供的工具。"), enabled) {
        if (modern) json("tools" to json("enabled" to it))
        else json("mcp" to json("injectIntoAgents" to it))
    }
    if (enabled) {
        val groups = mapOf(
            "orchestration" to ui("编排会话与工作区"),
            "schedules" to ui("管理计划任务"),
            "changeRequests" to ui("管理变更请求"),
            "browser" to ui("操作主机浏览器"),
        )
        for ((name, label) in groups) {
            if (!modern && name != "browser") continue
            val default = name != "browser" || config.obj("browserTools").optBoolean("enabled")
            setting(label, ui("控制 Agent 是否可使用该组工具。"), tools.obj("groups").optBoolean(name, default)) {
                if (modern) json("tools" to json("groups" to json(name to it)))
                else json("browserTools" to json("enabled" to it))
            }
        }
    }
    instructions(ui("附加系统指令"), "appendSystemPrompt", config.str("appendSystemPrompt"), true)
}

@Composable
private fun HostRuntimeSettings(edits: HostEdits, config: Json) = with(edits) {
    if (features.optBoolean("idleRuntimeCleanupSetting"))
        setting(ui("清理空闲进程"), ui("空闲一小时后停止符合条件的进程，保留会话。发送消息可恢复。"), config.optBoolean("idleRuntimeCleanup", true)) {
            json("idleRuntimeCleanup" to it)
        }
    if (features.optBoolean("resumeOnStartupSetting")) {
        val resume = config.optBoolean("resumeOnStartup")
        setting(ui("重启后恢复任务"), ui("自动向中断的 Agent 发送恢复指令，可能继续执行命令并产生费用。"), resume) {
            json("resumeOnStartup" to it)
        }
        if (resume) instructions(ui("恢复指令"), "resumePrompt", config.str("resumePrompt", "Resume working."), false)
    }
    if (features.optBoolean("usageSetting"))
        setting(ui("用量统计"), ui("主机读取各提供方的用量数据。"), config.obj("usage").optBoolean("enabled", true)) {
            json("usage" to json("enabled" to it))
        }
    if (config.has("autoArchiveAfterMerge"))
        setting(ui("合并后自动归档"), ui("PR 合并后自动归档没有未提交改动的工作区，影响此主机的所有项目。"), config.optBoolean("autoArchiveAfterMerge")) {
            json("autoArchiveAfterMerge" to it)
        }
}
