package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray

internal data class WorkspaceArchiveRisk(val warnings: List<String>, val force: Boolean)

internal fun workspaceArchiveRisk(response: Json, workspace: String): WorkspaceArchiveRisk {
    response.problem()?.let { error(it) }
    val row = response.rows("results").singleOrNull { it.str("workspaceId") == workspace }
        ?: error("主机没有返回此工作区的检查结果")
    row.problem()?.let { error(it) }
    val warnings = row.getJSONArray("warnings")
    val messages = List(warnings.length()) { index ->
        val warning = warnings.getJSONObject(index)
        val params = warning.obj("params")
        val message = warning.getString("message")
        val plugin = warning.obj("plugin").str("name")
        if (plugin.isNotEmpty()) "插件 $plugin · $message"
        else when (warning.str("code")) {
            "agents.running" -> "${params.getInt("count")} 个正在运行的任务将被停止。"
            "worktree.unpushed_submodule_commits" -> "子模块中有 ${params.getInt("count")} 个未推送的提交可能丢失。"
            "directory.not_empty" -> "目录内的 ${params.getInt("entries")} 项内容将被永久删除。"
            "worktree.uncommitted_changes" ->
                "${params.getInt("files")} 个文件的未提交改动将丢失。" +
                    "（+${params.optInt("additions")} / −${params.optInt("deletions")}）"
            "check_failed" -> error("归档检查未通过 · $message")
            else -> message.ifBlank { error("无法识别主机风险提示") }
        }
    }
    return WorkspaceArchiveRisk(messages, messages.isNotEmpty())
}

internal fun legacyArchiveRisk(checkout: Json): WorkspaceArchiveRisk {
    checkout.problem()?.let { error(it) }
    val dirty = checkout.optBoolean("isDirty")
    val ahead = checkout.optInt("aheadOfOrigin")
    val messages = buildList {
        add("该主机不支持完整的归档检查，请先备份重要文件。")
        if (dirty) add("工作树含有未提交的改动，删除工作树会丢失这些改动。")
        if (ahead > 0) add("有 $ahead 个提交尚未推送。")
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
        check(w.cwd.isNotBlank()) { "工作树路径不可用" }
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
) {
    // The server rechecks on a normal archive. Recheck locally before sending force too.
    if (risk.force && inspectArchive(c, w, supported) != risk) error("归档风险已变化，请重新检查")
    if (c !== daemon) return
    val current = spaces.find { it.id == w.id }
    check(
        current?.cwd == w.cwd && current.str("archivingAt").isEmpty() &&
            workspaceRunningTasks(w.id, agents).map { it.id } == running.map { it.id } &&
            !sending && !uploading && !tabs.submitting
    ) { "工作区状态已变化，请重新检查" }
    val response = c.rpc(
        "archive_workspace_request",
        json("workspaceId" to w.id, "force" to risk.force),
        120000,
    )
    if (c !== daemon) return
    check(response.str("workspaceId") == w.id && response.str("archivedAt").isNotBlank()) {
        "主机未确认归档"
    }
    val left = response.optJSONObject("directoryLeftBehind")
    error = if (left != null) "已归档，目录未移除 · " + left.str("path") + " · " + left.str("reason")
        else "已归档工作区 · " + w.title
    refresh(c)
    // A workspace removal may arrive before or instead of the individual agent removals.
    if (c === daemon) {
        val live = agents.mapTo(hashSetOf()) { it.id }
        original.filterNot { it.id in live }.forEach { discardFiles("agent/" + it.id) }
    }
}

@Composable
internal fun ArchiveWorkspaceDialog(m: PaseoModel, w: Json, dismiss: () -> Unit) {
    val c = m.daemon ?: return
    val supported = m.info.obj("features").optBoolean("workspaceArchiveWarnings")
    val agents = m.agents.filter { it.str("workspaceId") == w.id }
    val running = workspaceRunningTasks(w.id, agents)
    val pending = agents.count { m.hasPendingFiles(it.id) }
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
            problem = e.message ?: "归档检查失败"
        }
    }
    Sheet("归档整个工作区？", dismiss) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("${c.host.name} · ${w.title}")
            Hint(w.cwd.ifBlank { w.id })
            Hint("将归档此工作区及其中的会话，并停止运行中的任务。主机可能执行清理脚本并删除不再使用的 Paseo 托管工作树或目录。恢复工作区无法找回已删除的文件。")
            Text("当前会话 ${agents.size} · 运行中 ${running.size}")
            running.forEach { Text("• " + it.title, color = palette.error) }
            if (pending > 0) Text("$pending 个会话的待发附件会被移除。", color = palette.error)
            val checked = risk
            when {
                busy -> Hint("正在归档…")
                problem.isNotEmpty() -> Line(I.Refresh, "重新检查", problem) {
                    risk = null
                    problem = ""
                    revision++
                }
                checked == null -> Hint("正在检查归档风险…")
                else -> {
                    checked.warnings.forEach { Text(it, color = palette.error) }
                    Cta(if (checked.force) "接受上述风险，强制归档" else "确认归档整个工作区") {
                        guard {
                            if (busy || c !== m.daemon) return@guard
                            busy = true
                            m.act {
                                try {
                                    m.archiveWorkspace(c, w, supported, checked, running, agents)
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    if (m.daemon === c) {
                                        problem = e.message ?: "无法归档工作区"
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
            Line(I.Close, if (busy) "关闭，归档将继续" else "取消", click = dismiss)
        }
    }
}
