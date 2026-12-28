package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray

internal data class WorkspaceArchiveRisk(val warnings: List<String>, val force: Boolean)

internal fun workspaceArchiveRisk(response: Json, workspace: String): WorkspaceArchiveRisk {
    response.problem()?.let { error(it) }
    val row = response.rows("results").singleOrNull { it.str("workspaceId") == workspace }
        ?: error(ui("主机没有返回此工作区的检查结果"))
    row.problem()?.let { error(it) }
    val warnings = row.getJSONArray("warnings")
    val messages = List(warnings.length()) { index ->
        val warning = warnings.getJSONObject(index)
        val params = warning.obj("params")
        val message = warning.getString("message")
        val plugin = warning.obj("plugin").str("name")
        if (plugin.isNotEmpty()) ui("插件 {0}  {1}", plugin, message)
        else when (warning.str("code")) {
            "agents.running" -> ui("{0} 个正在运行的任务将被停止。", displayCount(params.getInt("count")))
            "worktree.unpushed_submodule_commits" -> ui("子模块中有 {0} 个未推送的提交可能丢失。", displayCount(params.getInt("count")))
            "directory.not_empty" -> ui("目录内的 {0} 项内容将被永久删除。", displayCount(params.getInt("entries")))
            "worktree.uncommitted_changes" ->
                ui("{0} 个文件的未提交改动将丢失。", displayCount(params.getInt("files"))) +
                    "（${gitLineCounts(params, " / ")}）"
            "check_failed" -> error(ui("归档检查未通过 {0}", message))
            else -> message.ifBlank { error(ui("无法识别主机风险提示")) }
        }
    }
    return WorkspaceArchiveRisk(messages, messages.isNotEmpty())
}

internal fun legacyArchiveRisk(checkout: Json): WorkspaceArchiveRisk {
    checkout.problem()?.let { error(it) }
    val dirty = checkout.optBoolean("isDirty")
    val ahead = checkout.optInt("aheadOfOrigin")
    val messages = buildList {
        add(ui("该主机不支持完整的归档检查，请先备份重要文件。"))
        if (dirty) add(ui("工作树含有未提交的改动，删除工作树会丢失这些改动。"))
        if (ahead > 0) add(ui("有 {0} 个提交尚未推送。", ahead))
    }
    return WorkspaceArchiveRisk(messages, dirty)
}

internal fun workspaceRunningTasks(workspace: String, agents: List<Json>) = agents.filter {
    it.str("workspaceId") == workspace && it.str("archivedAt").isEmpty() &&
        (it.busy || it.obj("turn").str("phase", "idle") != "idle")
}

private suspend fun inspectArchive(c: Daemon, w: Json, supported: Boolean): WorkspaceArchiveRisk {
    if (supported) {
        val result = c.rpc(
            "workspace.archive.inspect.request",
            json("workspaceIds" to JSONArray().put(w.id)),
        )
        return workspaceArchiveRisk(result, w.id)
    }
    val checkout = if (w.str("workspaceKind") == "worktree") {
        check(w.cwd.isNotBlank()) { ui("工作树路径不可用") }
        c.rpc("checkout_status_request", json("cwd" to w.cwd))
    } else Json()
    return legacyArchiveRisk(checkout)
}

private suspend fun PaseoModel.archiveWorkspace(
    c: Daemon,
    w: Json,
    supported: Boolean,
    risk: WorkspaceArchiveRisk,
    running: List<Json>,
    original: List<Json>,
    dismiss: () -> Unit,
) {
    // The server rechecks on a normal archive. Recheck locally before sending force too.
    if (risk.force && inspectArchive(c, w, supported) != risk) error(ui("归档风险已变化，请重新检查"))
    if (c !== daemon) return
    val current = spaces.find { it.id == w.id }
    check(
        current?.cwd == w.cwd && current.str("archivingAt").isEmpty() &&
            workspaceRunningTasks(w.id, agents).map { it.id } == running.map { it.id } &&
            !sending && !uploading && !tabs.submitting && !withdrawingFrom(original.map { it.id }.toSet())
    ) { ui("工作区状态已变化，请重新检查") }
    val owner = activeSession ?: return
    check(info.workspaceAllows("workspace.manage", hub = true) &&
        info.workspaceAllows("workspace.read", hub = true) && w.id !in owner.hiddenWorkspaces) {
        ui("数据或权限已变更，请刷新后重试")
    }
    val undo = if (info.supportsQuickUndo()) ArchiveUndo(c, w.id, w.title) else null
    try {
        if (undo != null) {
            owner.pendingArchives[w.id] = undo
            dismiss()
            notice = AppNotice(ui("正在归档工作区 {0}", w.title), undoArchive = undo)
        }
        val response = c.rpc(
            "archive_workspace_request",
            json("workspaceId" to w.id, "force" to risk.force),
            120000,
        )
        if (c !== daemon) return
        val time = response.workspaceArchivedAt(w.id)
        if (time == null) {
            undo?.valid = false
            if (undo == null) dismiss()
            error = ui("已撤销工作区归档")
            refresh(c)
            return
        }
        undo?.archivedAt = time
        val left = response.optJSONObject("directoryLeftBehind")
        val text = if (left != null) ui("已归档，未移除目录 ") + left.str("path") + ui("，") + left.str("reason")
            else ui("已归档工作区 ") + w.title
        if (undo == null || undo.valid && !undo.undoing) notice = AppNotice(text, undoArchive = undo)
        refresh(c)
        // A workspace removal may arrive before or instead of the individual agent removals.
        if (c === daemon) {
            val live = agents.mapTo(hashSetOf()) { it.id }
            original.filterNot { it.id in live }.forEach { discardFiles("agent/" + it.id) }
        }
    } finally {
        if (undo != null && owner.pendingArchives[w.id] === undo) {
            if (undo.archivedAt.isBlank()) undo.valid = false
            owner.pendingArchives.remove(w.id)
        }
    }
}

@Composable
internal fun ArchiveWorkspaceDialog(m: PaseoModel, w: Json, dismiss: () -> Unit) {
    val c = m.daemon ?: return
    val supported = m.info.obj("features").optBoolean("workspaceArchiveWarnings")
    val agents = m.agents.filter { it.str("workspaceId") == w.id }
    val running = workspaceRunningTasks(w.id, agents)
    val warning = m.archiveWarning(agents.map { it.id }.toSet())
    val guard = navigationGuard(m)
    var risk by remember(c, w.id, w.cwd) { mutableStateOf<WorkspaceArchiveRisk?>(null) }
    var problem by remember(c, w.id, w.cwd) { mutableStateOf("") }
    var revision by remember(c, w.id) { mutableIntStateOf(0) }
    var busy by remember(c, w.id) { mutableStateOf(false) }
    LaunchedEffect(c, w.id, w.cwd, revision) {
        try {
            risk = inspectArchive(c, w, supported)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            problem = e.message ?: ui("归档检查失败")
        }
    }
    Sheet(ui("归档整个工作区？"), dismiss) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("${c.host.name}  ${w.title}")
            Hint(w.cwd.ifBlank { w.id })
            Hint(ui("将归档此工作区及其中的会话，并停止运行中的任务。主机可能执行清理脚本并删除不再使用的 Paseo 托管工作树或目录。恢复工作区无法找回已删除的文件。"))
            Text(ui("当前有 {0} 个会话，{1} 个运行中", displayCount(agents.size), displayCount(running.size)))
            running.forEach { Text("• " + it.title, color = palette.error) }
            if (warning.isNotBlank()) Text(warning, color = palette.error)
            val checked = risk
            when {
                busy -> Hint(ui("正在归档…"))
                problem.isNotEmpty() -> Line(I.Refresh, ui("重新检查"), problem) {
                    risk = null
                    problem = ""
                    revision++
                }
                checked == null -> Hint(ui("正在检查归档风险…"))
                else -> {
                    checked.warnings.forEach { Text(it, color = palette.error) }
                    Cta(if (checked.force) ui("接受上述风险，强制归档") else ui("确认归档整个工作区")) {
                        guard {
                            if (busy || c !== m.daemon) return@guard
                            busy = true
                            m.act {
                                try {
                                    m.archiveWorkspace(c, w, supported, checked, running, agents, dismiss)
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    if (m.daemon === c) {
                                        problem = e.message ?: ui("无法归档工作区")
                                        m.error = problem
                                    }
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    }
                }
            }
            Line(I.Close, if (busy) ui("关闭，归档将继续") else ui("取消"), click = dismiss)
        }
    }
}
