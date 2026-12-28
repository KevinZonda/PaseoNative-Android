package com.kevinzonda.paseo.feature.workspace

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.problem
import com.kevinzonda.paseo.core.protocol.ProjectConfigFailure
import com.kevinzonda.paseo.core.protocol.ProjectScriptSnapshot
import com.kevinzonda.paseo.core.protocol.ProjectScripts
import com.kevinzonda.paseo.core.protocol.ScriptEntry
import com.kevinzonda.paseo.core.protocol.readProjectScripts
import com.kevinzonda.paseo.core.protocol.writeProjectScripts
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ProjectScriptsEditor(m: PaseoModel, root: String, close: () -> Unit, saved: () -> Unit) {
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<ProjectScriptSnapshot?>(null) }
    var draft by remember { mutableStateOf<ProjectScripts?>(null) }
    var pending by remember { mutableStateOf(false) }
    var stale by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var dialog by remember { mutableStateOf("") }
    val data = snapshot
    val current = draft
    val original = data?.scripts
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
                check(m.daemon === client) { ui("主机连接已更改") }
                val result = if (write)
                    client.writeProjectScripts(data!!, current!!)
                else client.readProjectScripts(root)
                check(m.daemon === client) { ui("连接已更改，请重新加载确认主机状态") }
                snapshot = result
                draft = result.scripts
                stale = false
                if (write) {
                    saved()
                    if (!result.hasUncommittedSetup) close()
                    else error = ui("已保存，初始化命令仍有未提交的变更。")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is ProjectConfigFailure && e.code == "stale_project_config") stale = true
                error = e.message ?: ui("请求失败")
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
            Action(I.ArrowBack, ui("返回")) { back() }
            Text(ui("项目脚本配置"), Modifier.weight(1f), fontSize = 20.sp)
            if (!pending && client != null) Action(I.Refresh, ui("重新加载")) {
                if (dirty) dialog = "reload" else transfer(false)
            }
        }
        if (pending) BusyLine(Modifier.fillMaxWidth())
        Form {
            Hint("$root  paseo.json")
            if (!writable) Hint(if (client == null) ui("连接已断开，重连后可以继续") else ui("主机未授予写入权限"))
            if (!readable) Hint(ui("主机未授予读取权限"))
            if (error.isNotBlank() && (data == null || stale))
                Hint(error, Modifier.padding(vertical = 8.dp))
            if (pending || current == null || data == null) return@Form
            if (data.hasUncommittedSetup)
                Hint(ui("初始化命令尚有未提交的更改，新工作树可能使用已提交的版本。"))
            ProjectScriptFields(current) { draft = it }
            current.problem?.let { Hint(it) }
            if (stale || error.isNotBlank()) Hint(if (stale) ui("配置冲突，请重新加载后再保存。") else error)
            Cta(ui("保存项目配置"), writable && dirty && current.problem == null && !stale) {
                dialog = "save"
            }
        }
    }
    val dismiss = { dialog = "" }
    when (dialog) {
        "discard" -> Confirm(ui("放弃未保存的修改？"), root, dismiss, ui("放弃"), close)
        "reload" -> Confirm(ui("重新加载？"), ui("将丢弃本地修改，读取主机上的最新配置。"), dismiss, ui("重新加载")) {
            transfer(false)
        }
        "save" -> Confirm(ui("保存项目配置？"),
            ui("将更新 {0} 下的 paseo.json。初始化和清理命令会在工作树生命周期中自动执行，请仅保存受信任的命令。", root),
            dismiss, ui("保存")) { transfer(true) }
    }
}

@Composable
private fun ProjectScriptFields(draft: ProjectScripts, edit: (ProjectScripts) -> Unit) {
    var remove by remember { mutableStateOf<Int?>(null) }
    val gap = Modifier.padding(top = 8.dp)
    Section(ui("工作树初始化"))
    Field(draft.setup, ui("初始化命令（可选）"), multi = true) { edit(draft.copy(setup = it)) }
    Section(ui("工作树清理"))
    Field(draft.teardown, ui("清理命令（可选）"), multi = true) { edit(draft.copy(teardown = it)) }
    Section(ui("项目脚本"))
    draft.entries.forEachIndexed { index, row ->
        fun change(next: ScriptEntry) {
            val updated = draft.entries.toMutableList()
            updated[index] = next
            edit(draft.copy(entries = updated))
        }
        Panel(gap) {
            Line(I.Terminal, row.name.ifBlank { ui("新脚本") },
                end = { Action(I.DeleteOutline, ui("移除脚本")) { remove = index } })
            Field(row.name, ui("脚本名称")) { change(row.copy(name = it)) }
            Field(row.command, ui("命令"), gap, multi = true) { change(row.copy(command = it)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(row.type, ui("类型（可选）"), gap.weight(1f)) { change(row.copy(type = it)) }
                Field(row.port, ui("端口（可选）"), gap.weight(1f)) { change(row.copy(port = it)) }
            }
        }
    }
    Line(I.Add, ui("添加脚本")) { edit(draft.copy(entries = draft.entries + ScriptEntry())) }
    remove?.let { index ->
        Confirm(ui("移除脚本？"), draft.entries[index].name, { remove = null }, ui("移除")) {
            edit(draft.copy(entries = draft.entries.filterIndexed { i, _ -> i != index }))
        }
    }
}
