package com.kevinzonda.paseo.feature.workspace

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.dialog.CouiDialogAction
import com.itos.coui.dialog.Dialog
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.design.*
import kotlinx.coroutines.*

@Composable
internal fun WorkspaceArchiveAction(m: PaseoModel, w: Json, guard: (() -> Unit) -> Unit, dismiss: () -> Unit) {
    val c = m.daemon ?: return
    val scope = rememberCoroutineScope()
    var review by remember { mutableStateOf<ArchiveReview?>(null) }
    var checking by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }

    fun submit(checked: ArchiveReview) {
        if (submitting || m.daemon !== c) return
        submitting = true
        review = null
        // The actual request outlives the menu so an optimistic hide can be undone.
        m.act {
            try {
                m.archiveWorkspace(c, w, checked, dismiss)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (m.daemon === c) {
                    problem = e.message ?: ui("无法归档工作区")
                    m.error = problem
                }
            } finally {
                submitting = false
            }
        }
    }

    when {
        checking -> Line(I.Archive, ui("正在检查归档风险…"), color = muted)
        submitting -> Line(I.Archive, ui("正在归档…"), color = muted)
        else -> Line(
            if (problem.isBlank()) I.Archive else I.Refresh,
            if (problem.isBlank()) ui("归档整个工作区") else ui("重新检查"),
            problem, color = palette.error,
        ) {
            guard {
                if (checking || submitting || review != null || m.daemon !== c) return@guard
                checking = true
                problem = ""
                // Only an explicit tap can trigger a direct archive. Leaving the menu cancels inspection.
                scope.launch {
                    try {
                        val checked = m.reviewArchive(c, w)
                        ensureActive()
                        if (m.daemon !== c) return@launch
                        if (checked.immediate) submit(checked) else review = checked
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        problem = e.message ?: ui("归档检查失败")
                    } finally {
                        checking = false
                    }
                }
            }
        }
    }
    review?.let { checked ->
        ArchiveWorkspaceDialog(c.host.name, w, checked, close = { review = null }) {
            guard { submit(checked) }
        }
    }
}

internal fun archivePath(path: String): String {
    if (path.length <= 28) return path
    val end = path.trimEnd('/', '\\')
    val last = end.lastIndexOfAny(charArrayOf('/', '\\'))
    if (last <= 0) return path
    val root = path.indexOfAny(charArrayOf('/', '\\'))
    return if (root < last) path.take(root + 1) + "…" + end.substring(last) else path
}

internal fun ArchiveReview.warnings(): List<String> = buildList {
    addAll(risk.warnings)
    if (!contents.local && !risk.destructive) add(ui("主机可能执行清理脚本并删除托管的工作树或目录。"))
    if (contents.running.isNotEmpty()) {
        if (!risk.warnsAboutTasks)
            add(ui("{0} 个正在运行的任务将被停止。", displayCount(contents.running.size)))
        add(contents.running.values.joinToString("\n") { "• $it" })
    }
    if (contents.activeServices) add(ui("工作区仍有脚本在运行。"))
    if (terminals != null && terminals > 0) add(ui("将关闭 {0} 个终端。", displayCount(terminals)))
    if (contents.draftWarning.isNotBlank()) add(contents.draftWarning)
    if (contents.drafts.isNotEmpty())
        add(ui("有 {0} 份新会话草稿尚未发送，归档后可能丢失。", displayCount(contents.drafts.size)))
    if (supported && (terminals == null || contents.local && contents.sessions.isEmpty() && !verifiedEmpty))
        add(ui("未能确认工作区为空，归档会同时归档其中的会话并关闭终端。"))
}

@Composable
internal fun ArchiveWorkspaceDialog(host: String, w: Json, review: ArchiveReview, close: () -> Unit, submit: () -> Unit) {
    var finalStep by remember(review) { mutableStateOf(false) }
    val next = review.confirmLoss && !finalStep
    val confirm = when {
        next -> ui("继续归档")
        review.risk.force -> ui("强制归档")
        else -> ui("归档")
    }
    Dialog(
        onDismissRequest = close,
        title = if (finalStep) ui("仍要归档？") else ui("归档工作区？"),
        confirmAction = CouiDialogAction(
            confirm, { if (next) finalStep = true else submit() },
            style = CouiButtonStyle.Primary,
            colors = actionColors().copy(surface = palette.error, content = palette.onError),
        ),
        dismissAction = CouiDialogAction(ui("取消"), close),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)
                .heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val project = w.str("projectDisplayName")
            val name = listOf(project, w.title).filter(String::isNotBlank).distinct().joinToString(" / ")
            val path = w.cwd.ifBlank { w.id }
            var expanded by remember(path) { mutableStateOf(false) }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp)
                Text(
                    host + " · " + if (expanded) path.replace("\\", "\\\u200B").replace("/", "/\u200B") else archivePath(path),
                    Modifier.fillMaxWidth().clickable { expanded = !expanded },
                    color = muted, fontSize = 13.sp, lineHeight = 19.sp,
                    maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (finalStep) {
                if (!review.contents.local && review.risk.destructive)
                    Text(ui("主机可能执行清理脚本并删除托管的工作树或目录。"), fontSize = 14.sp, lineHeight = 21.sp)
                Text(ui("恢复工作区无法找回已删除的文件。"), color = palette.error, fontSize = 15.sp, lineHeight = 22.sp)
            } else {
                val count = review.contents.sessions.size
                review.warnings().forEach { Text(it, color = palette.error, fontSize = 14.sp, lineHeight = 21.sp) }
                if (count > 0) Text(ui("将一并归档 {0} 个会话。", displayCount(count)), fontSize = 15.sp, lineHeight = 22.sp)
            }
        }
    }
}
