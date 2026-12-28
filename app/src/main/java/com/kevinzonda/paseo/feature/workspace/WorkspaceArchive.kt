package com.kevinzonda.paseo.feature.workspace

import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.archiveWorkspace
import com.kevinzonda.paseo.core.protocol.checkoutStatus
import com.kevinzonda.paseo.core.protocol.inspectWorkspaceArchives
import com.kevinzonda.paseo.core.protocol.listTerminals
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.core.protocol.workspaceHasNoSessions
import com.kevinzonda.paseo.feature.chat.ArchiveUndo
import com.kevinzonda.paseo.feature.chat.supportsQuickUndo
import com.kevinzonda.paseo.feature.chat.workspaceArchivedAt
import com.kevinzonda.paseo.feature.terminal.terminalDirectory
import kotlinx.coroutines.*

internal data class WorkspaceArchiveRisk(
    val warnings: List<String>,
    val force: Boolean,
    val warnsAboutTasks: Boolean = false,
    val destructive: Boolean = false,
)

internal fun workspaceArchiveRisk(response: Json, workspace: String): WorkspaceArchiveRisk {
    response.problem()?.let { error(it) }
    val row = response.rows("results").singleOrNull { it.str("workspaceId") == workspace }
        ?: error(ui("主机没有返回此工作区的检查结果"))
    row.problem()?.let { error(it) }
    val warnings = row.getJSONArray("warnings")
    var warnsAboutTasks = false
    var destructive = false
    val messages = List(warnings.length()) { index ->
        val warning = warnings.getJSONObject(index)
        val params = warning.obj("params")
        val message = warning.getString("message")
        val plugin = warning.obj("plugin").str("name")
        val code = warning.str("code")
        if (code == "check_failed") error(ui("归档检查未通过 {0}", message))
        if (plugin.isEmpty() && code == "agents.running") warnsAboutTasks = true
        else destructive = true
        if (plugin.isNotEmpty()) ui("插件 {0}  {1}", plugin, message)
        else when (code) {
            "agents.running" -> ui("{0} 个正在运行的任务将被停止。", displayCount(params.getInt("count")))
            "worktree.unpushed_submodule_commits" -> ui("子模块中有 {0} 个未推送的提交可能丢失。", displayCount(params.getInt("count")))
            "directory.not_empty" -> ui("目录内的 {0} 项内容将被永久删除。", displayCount(params.getInt("entries")))
            "worktree.uncommitted_changes" ->
                ui("{0} 个文件的未提交改动将丢失。", displayCount(params.getInt("files"))) +
                    "（${gitLineCounts(params, " / ")}）"
            else -> message.ifBlank { error(ui("无法识别主机风险提示")) }
        }
    }
    return WorkspaceArchiveRisk(messages, messages.isNotEmpty(), warnsAboutTasks, destructive)
}

internal fun legacyArchiveRisk(checkout: Json): WorkspaceArchiveRisk {
    checkout.problem()?.let { error(it) }
    val dirty = checkout.optBoolean("isDirty")
    val ahead = checkout.optInt("aheadOfOrigin")
    val messages = buildList {
        if (dirty) add(ui("工作树含有未提交的改动，删除工作树会丢失这些改动。"))
        if (ahead > 0) add(ui("有 {0} 个提交尚未推送。", ahead))
        add(ui("该主机不支持完整的归档检查，请先备份重要文件。"))
    }
    return WorkspaceArchiveRisk(messages, dirty, destructive = dirty || ahead > 0)
}

private suspend fun Daemon.inspectWorkspaceArchive(workspace: Json, supported: Boolean): WorkspaceArchiveRisk {
    if (supported) return workspaceArchiveRisk(inspectWorkspaceArchives(listOf(workspace.id)), workspace.id)
    val checkout = if (workspace.str("workspaceKind") == "worktree") {
        check(workspace.cwd.isNotBlank()) { ui("工作树路径不可用") }
        checkoutStatus(workspace.cwd)
    } else Json()
    return legacyArchiveRisk(checkout)
}

internal fun workspaceRunningTasks(workspace: String, agents: List<Json>) = agents.filter {
    it.str("workspaceId") == workspace && it.str("archivedAt").isEmpty() &&
        (it.busy || it.obj("turn").str("phase", "idle") != "idle")
}

// Snapshot the affected IDs before inspection. A new chat or draft must invalidate an
// earlier decision, including a decision to skip the dialog.
internal data class ArchiveContents(
    val projectId: String,
    val kind: String,
    val local: Boolean,
    val sessions: Set<String>,
    val running: Map<String, String>,
    val draftWarning: String,
    val drafts: Set<String>,
    val activeServices: Boolean,
    val idle: Boolean,
)

internal fun Json.isLocalArchiveTarget() =
    cwd.isNotBlank() && str("projectId").isNotBlank() &&
        str("workspaceKind") in listOf("directory", "local_checkout", "checkout") &&
        str("worktreeSlug").isBlank() && !optBoolean("isPaseoOwnedDirectory") &&
        !optBoolean("isPaseoOwnedWorktree") && str("isolation", "local") == "local"

private fun PaseoModel.archiveContents(w: Json): ArchiveContents {
    val affected = agents.filter { it.str("workspaceId") == w.id && it.str("archivedAt").isEmpty() }
    val ids = affected.mapTo(mutableSetOf()) { it.id }
    val drafts = tabs.groupFor(w.id).tabs.filter { it.kind == TabKind.Draft && !tabs.isEmptyDraft(it) }
    return ArchiveContents(
        w.str("projectId"), w.str("workspaceKind"), w.isLocalArchiveTarget(), ids,
        workspaceRunningTasks(w.id, affected).associate { it.id to it.title },
        archiveWarning(ids), drafts.mapTo(mutableSetOf()) { it.id },
        w.str("setupStatus") == "running" || w.rows("scripts").any { it.str("lifecycle") == "running" },
        w.str("status") == "done" && w.optInt("waitingOn") == 0 && w.optInt("heartbeatCount") == 0,
    )
}

internal data class ArchiveReview(
    val contents: ArchiveContents,
    val supported: Boolean,
    val risk: WorkspaceArchiveRisk,
    val terminals: Int?,
    val verifiedEmpty: Boolean,
) {
    val confirmLoss get() = !contents.local || risk.destructive
    val immediate get() = supported && verifiedEmpty && terminals == 0 && !confirmLoss &&
        !risk.force && risk.warnings.isEmpty() && contents.idle && !contents.activeServices &&
        contents.sessions.isEmpty() && contents.running.isEmpty() &&
        contents.drafts.isEmpty() && contents.draftWarning.isBlank()
}

private fun PaseoModel.archiveChecksSupported() = info.obj("features").optBoolean("workspaceArchiveWarnings")

internal suspend fun PaseoModel.reviewArchive(c: Daemon, w: Json): ArchiveReview = coroutineScope {
    val contents = archiveContents(w)
    val supported = archiveChecksSupported()
    // Supplementary checks run alongside the host's required inspection. If either
    // is unavailable we can still ask for confirmation, but never fast-track it.
    val terminals = async {
        if (!supported) return@async null
        try {
            val reply = c.listTerminals(w.id)
            reply.terminalDirectory(w.id, "")?.size?.takeIf {
                reply.problem() == null && it == reply.getJSONArray("terminals").length()
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }
    val empty = async {
        if (!supported || !contents.local || contents.sessions.isNotEmpty()) return@async false
        try {
            c.workspaceHasNoSessions(w.id)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            false
        }
    }
    val risk = c.inspectWorkspaceArchive(w, supported)
    ArchiveReview(contents, supported, risk, terminals.await(), empty.await())
}

internal suspend fun PaseoModel.archiveWorkspace(
    c: Daemon,
    w: Json,
    review: ArchiveReview,
    dismiss: () -> Unit,
) {
    val risk = review.risk
    // The server rechecks on a normal archive. Recheck locally before sending force too.
    if (risk.force && c.inspectWorkspaceArchive(w, review.supported) != risk) error(ui("归档风险已变化，请重新检查"))
    if (c !== daemon) return
    val owner = activeSession ?: return
    val current = spaces.find { it.id == w.id }
    check(
        current?.cwd == w.cwd && current.str("archivingAt").isEmpty() &&
            !owner.refreshing && archiveChecksSupported() == review.supported &&
            archiveContents(current) == review.contents &&
            !sending && !uploading && !tabs.submitting && !tabs.creatingTerminal &&
            !withdrawingFrom(review.contents.sessions)
    ) { ui("工作区状态已变化，请重新检查") }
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
        val response = c.archiveWorkspace(w.id, risk.force)
        if (c !== daemon) return
        val time = response.workspaceArchivedAt(w.id)
        if (time == null) {
            undo?.valid = false
            if (undo == null) dismiss()
            error = ui("已撤销工作区归档")
            refresh(c)
            return
        }
        if (undo == null) dismiss()
        undo?.archivedAt = time
        val left = response.optJSONObject("directoryLeftBehind")
        val text = if (left != null) ui("已归档，未移除目录 ") + left.str("path") + ui("，") + left.str("reason")
            else ui("已归档工作区 ") + w.title
        if (undo == null || undo.valid && !undo.undoing) notice = AppNotice(text, undoArchive = undo)
        refresh(c)
        // A workspace removal may arrive before or instead of the individual agent removals.
        if (c === daemon) {
            val live = agents.mapTo(hashSetOf()) { it.id }
            (review.contents.sessions - live).forEach { discardFiles("agent/$it") }
        }
    } finally {
        if (undo != null && owner.pendingArchives[w.id] === undo) {
            if (undo.archivedAt.isBlank()) undo.valid = false
            owner.pendingArchives.remove(w.id)
        }
    }
}
