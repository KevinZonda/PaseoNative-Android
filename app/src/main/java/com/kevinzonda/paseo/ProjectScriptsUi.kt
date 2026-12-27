package com.kevinzonda.paseo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ProjectScriptsEditor(m: PaseoModel, root: String, close: () -> Unit, saved: () -> Unit) {
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<Json?>(null) }
    var draft by remember { mutableStateOf<ProjectScripts?>(null) }
    var pending by remember { mutableStateOf(false) }
    var stale by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var dialog by remember { mutableStateOf("") }
    val data = snapshot
    val current = draft
    val original = remember(data) { data?.let { ProjectScripts.from(it.obj("config")) } }
    val dirty = original != current
    val client = m.daemon
    val readable = m.info.workspaceAccess("read")
    val writable = readable && client != null && m.info.workspaceAccess("write")

    fun transfer(write: Boolean) {
        if (pending || !readable || client == null || (write && (!writable || stale))) return
        pending = true
        error = ""
        scope.launch {
            try {
                check(m.daemon === client) { "主机连接已更改" }
                val result = if (write)
                    client.rpc("write_project_config_request", current!!.writeRequest(data!!))
                else client.rpc("read_project_config_request", json("repoRoot" to root))
                check(m.daemon === client) { "连接已更改，请重新加载确认主机状态" }
                snapshot = result
                draft = ProjectScripts.from(result.obj("config"))
                stale = false
                if (write) {
                    saved()
                    if (!result.optBoolean("hasUncommittedWorktreeSetupChanges")) close()
                    else error = "已保存，初始化命令仍有未提交的变更。"
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is ProjectConfigFailure && e.code == "stale_project_config") stale = true
                error = e.message ?: "请求失败"
            } finally {
                pending = false
            }
        }
    }

    LaunchedEffect(client) {
        if (snapshot == null && client != null) transfer(false)
    }
    fun back() {
        if (!pending) {
            if (dirty) dialog = "discard" else close()
        }
    }
    BackHandler { back() }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(60.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Action(I.ArrowBack, "返回") { back() }
            Text("项目脚本配置", Modifier.weight(1f), fontSize = 20.sp)
            if (!pending && client != null) Action(I.Refresh, "重新加载") {
                if (dirty) dialog = "reload" else transfer(false)
            }
        }
        if (pending) BusyLine(Modifier.fillMaxWidth())
        Form {
            Hint("$root · paseo.json")
            if (!writable) Hint(if (client == null) "连接已断开，重连后可以继续" else "主机未授予写入权限")
            if (!readable) Hint("主机未授予读取权限")
            if (error.isNotBlank() && (data == null || stale))
                Hint(error, Modifier.padding(vertical = 8.dp))
            if (pending || current == null || data == null) return@Form
            if (data.optBoolean("hasUncommittedWorktreeSetupChanges"))
                Hint("初始化命令尚有未提交的更改，新工作树可能使用已提交的版本。")
            ProjectScriptFields(current) { draft = it }
            current.problem?.let { Hint(it) }
            if (stale || error.isNotBlank()) Hint(if (stale) "配置冲突，请重新加载后再保存。" else error)
            Cta("保存项目配置", writable && dirty && current.problem == null && !stale) {
                dialog = "save"
            }
        }
    }
    val dismiss = { dialog = "" }
    when (dialog) {
        "discard" -> Confirm("放弃未保存的修改？", root, dismiss, "放弃", close)
        "reload" -> Confirm("重新加载？", "将丢弃本地修改，读取主机上的最新配置。", dismiss, "重新加载") {
            transfer(false)
        }
        "save" -> Confirm("保存项目配置？",
            "将更新 $root 下的 paseo.json。初始化和清理命令会在工作树生命周期中自动执行，请仅保存受信任的命令。",
            dismiss, "保存") { transfer(true) }
    }
}

@Composable
private fun ProjectScriptFields(draft: ProjectScripts, edit: (ProjectScripts) -> Unit) {
    var remove by remember { mutableStateOf<Int?>(null) }
    val gap = Modifier.padding(top = 8.dp)
    Section("工作树初始化")
    Field(draft.setup, "初始化命令（可选）", multi = true) { edit(draft.copy(setup = it)) }
    Section("工作树清理")
    Field(draft.teardown, "清理命令（可选）", multi = true) { edit(draft.copy(teardown = it)) }
    Section("项目脚本")
    draft.entries.forEachIndexed { index, row ->
        fun change(next: ScriptEntry) {
            val updated = draft.entries.toMutableList()
            updated[index] = next
            edit(draft.copy(entries = updated))
        }
        Panel(gap) {
            Line(I.Terminal, row.name.ifBlank { "新脚本" },
                end = { Action(I.DeleteOutline, "移除脚本") { remove = index } })
            Field(row.name, "脚本名称") { change(row.copy(name = it)) }
            Field(row.command, "命令", gap, multi = true) { change(row.copy(command = it)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(row.type, "类型（可选）", gap.weight(1f)) { change(row.copy(type = it)) }
                Field(row.port, "端口（可选）", gap.weight(1f)) { change(row.copy(port = it)) }
            }
        }
    }
    Line(I.Add, "添加脚本") { edit(draft.copy(entries = draft.entries + ScriptEntry())) }
    remove?.let { index ->
        Confirm("移除脚本？", draft.entries[index].name, { remove = null }, "移除") {
            edit(draft.copy(entries = draft.entries.filterIndexed { i, _ -> i != index }))
        }
    }
}
