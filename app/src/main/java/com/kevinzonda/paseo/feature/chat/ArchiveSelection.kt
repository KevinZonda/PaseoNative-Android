package com.kevinzonda.paseo.feature.chat

import androidx.compose.runtime.*
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.archiveSelected
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.QueueDraft
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.navigation.navigationGuard
import com.kevinzonda.paseo.navigation.navigationStatus
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui

internal fun Json.availableForArchive(workspace: String) =
    id.isNotBlank() && str("workspaceId") == workspace && str("archivedAt").isBlank() &&
        !optBoolean("internal") && !optBoolean("background") && !optBoolean("nextTurnPending") &&
        navigationStatus(this) in setOf("idle", "completed")

internal fun checkedArchiveIds(workspace: String, selected: Set<String>, agents: List<Json>): Set<String> {
    val known = agents.filter { it.availableForArchive(workspace) }.map { it.id }.toSet()
    check(selected.isNotEmpty() && known.containsAll(selected)) { ui("会话状态已变化，请重新选择") }
    return selected
}

internal fun archiveWarning(host: String, ids: Set<String>, drafts: Map<Conversation, QueueDraft>): String {
    val affected = mutableSetOf<String>()
    var files = 0
    for ((key, draft) in drafts) {
        if (key.host != host || key.agent !in ids) continue
        val outbox = draft.outbox
        if (draft.empty() && draft.recovered == null && !outbox.hasUnsent) continue
        affected += key.agent
        files += outbox.unsentFiles + draft.files.size + (draft.recovered?.rows("attachments")?.size ?: 0)
    }
    return when {
        affected.isEmpty() -> ""
        files == 0 -> ui("{0} 个会话有未发送的草稿，归档后部分内容可能丢失。", affected.size)
        else -> ui("{0} 个会话有未发送的草稿，归档会移除 {1} 个待发附件。", affected.size, files)
    }
}

@Composable
internal fun ArchiveConfirmation(
    m: PaseoModel,
    ids: Set<String>,
    title: String,
    detail: String,
    close: () -> Unit,
    submit: () -> Unit,
) {
    val client = remember { m.daemon }
    val guard = navigationGuard(m)
    val warning = m.archiveWarning(ids)
    Confirm(title, listOf(detail, warning).filter { it.isNotBlank() }.joinToString("\n"),
        close, ui("归档"), dangerous = true) {
        guard {
            if (m.withdrawingFrom(ids)) m.error = ui("正在处理上一条消息")
            else if (client == null || client !== m.daemon || m.archiveWarning(ids) != warning)
                m.error = ui("会话状态已变化，请重新选择")
            else submit()
        }
    }
}

// Closing a tab is always local. Only an explicit, confirmed archive sends close_items.
@Composable
internal fun ArchiveSelection(m: PaseoModel, workspace: Json, dismiss: () -> Unit) {
    val c = remember { m.daemon }
    val candidates = m.agents.filter { it.availableForArchive(workspace.id) }
    var selected by remember(c, workspace.id) { mutableStateOf(emptySet<String>()) }
    var confirm by remember { mutableStateOf(false) }
    if (c == null || m.daemon !== c || !m.info.workspaceAllows("workspace.manage")) {
        LaunchedEffect(Unit) { dismiss() }
        return
    }
    val ids = selected.intersect(candidates.map { it.id }.toSet())
    Sheet(ui("批量归档会话"), dismiss) {
        if (ids.isNotEmpty()) Line(I.Archive, ui("归档所选的 {0} 个会话", ids.size)) { confirm = true }
        Hint(ui("只列出空闲且无需处理的会话。归档不会关闭终端。"))
        candidates.forEach { a ->
            Line(if (a.id in ids) I.CheckCircle else I.RadioButtonUnchecked, a.title) {
                selected = if (a.id in ids) ids - a.id else ids + a.id
            }
        }
    }
    if (confirm) {
        val choice = remember { ids }
        ArchiveConfirmation(m, choice, ui("归档所选的 {0} 个会话", choice.size),
            c.host.name + "  " + workspace.title, { confirm = false }) {
            if (m.daemon !== c || !m.info.workspaceAllows("workspace.manage")) return@ArchiveConfirmation
            dismiss()
            m.act {
                if (m.daemon !== c) return@act
                val failed = c.archiveSelected(checkedArchiveIds(workspace.id, choice, m.agents))
                if (m.daemon !== c) return@act
                m.refresh(c)
                if (failed.isNotEmpty() && m.daemon === c)
                    m.error = ui("有 {0} 个会话未确认归档，请刷新后检查。", failed.size)
            }
        }
    }
}
